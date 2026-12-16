package app.lingxi.assistant.assistant;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Small, process-cached app inventory so model routing does not guess package names.
 *
 * <p>Every task embeds the rendered list in the system prompt (see {@code AssistantPrompt}),
 * so labels are treated as untrusted input: control characters and prompt-placeholder braces
 * are stripped, reverse-domain package names are filtered out, and the rendered text is
 * strictly capped at {@value #MAX_RENDERED_CHARS} characters.
 */
final class InstalledApps {
    private static final long CACHE_MS = 60_000L;
    /** LEANBACK_LAUNCHER category: TV boxes often expose only this, not the phone launcher. */
    private static final String CATEGORY_LEANBACK_LAUNCHER =
            "android.intent.category.LEANBACK_LAUNCHER";
    static final int MAX_RENDERED_CHARS = 1_400;
    private static final int MAX_LABEL_CHARS = 64;
    private static final String SEPARATOR = "、";

    private static String cached = "";
    // Monotonic clock baseline; the negative offset makes the first prompt() always load.
    private static long loadedAt = -CACHE_MS;

    private InstalledApps() { }

    static synchronized String prompt(Context context) {
        // elapsedRealtime is monotonic: a wall-clock jump can never serve a stale or
        // prematurely expired inventory.
        long now = SystemClock.elapsedRealtime();
        if (now - loadedAt < CACHE_MS) return cached;
        List<String> labels = new ArrayList<>();
        try {
            PackageManager manager = context.getPackageManager();
            Set<String> leanback = leanbackPackages(manager);
            List<ApplicationInfo> apps = manager.getInstalledApplications(0);
            for (ApplicationInfo app : apps) {
                if (!app.enabled) continue;
                // Launchable through the phone launcher OR the TV leanback launcher.
                if (manager.getLaunchIntentForPackage(app.packageName) == null
                        && !leanback.contains(app.packageName)) {
                    continue;
                }
                CharSequence label = manager.getApplicationLabel(app);
                String raw = label == null ? null : label.toString();
                // Some packages report their own (possibly two-part) package name as the
                // display label; the prompt must never carry package names.
                if (raw == null || raw.trim().equals(app.packageName)) continue;
                labels.add(raw);
            }
        } catch (RuntimeException ignored) {
            // An empty inventory is safer than failing the voice task.
            labels.clear();
        }
        cached = render(labels);
        loadedAt = now;
        return cached;
    }

    private static Set<String> leanbackPackages(PackageManager manager) {
        Set<String> packages = new HashSet<>();
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN)
                    .addCategory(CATEGORY_LEANBACK_LAUNCHER);
            for (ResolveInfo info : manager.queryIntentActivities(intent, 0)) {
                if (info != null && info.activityInfo != null) {
                    packages.add(info.activityInfo.packageName);
                }
            }
        } catch (RuntimeException ignored) {
            // Without the leanback list the phone-launcher filter still applies.
        }
        return packages;
    }

    /**
     * Sanitizes, dedupes, sorts and joins raw labels. Kept package-private and Android-free
     * so unit tests lock the injection and size guarantees without a PackageManager.
     */
    static String render(List<String> rawLabels) {
        // One case-insensitive pass for dedupe and stable ordering: labels differing only
        // in case are the same app, and the first inserted spelling wins.
        Set<String> labels = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (rawLabels != null) {
            for (String raw : rawLabels) {
                String name = sanitize(raw);
                if (!name.isEmpty()) labels.add(name);
            }
        }
        StringBuilder result = new StringBuilder();
        for (String label : labels) {
            int added = (result.length() == 0 ? 0 : SEPARATOR.length()) + label.length();
            // Strict cap: the previous check could overshoot by one full label.
            if (result.length() + added > MAX_RENDERED_CHARS) break;
            if (result.length() > 0) result.append(SEPARATOR);
            result.append(label);
        }
        return result.toString();
    }

    /**
     * One label from an untrusted source: collapse whitespace, drop control characters and
     * placeholder braces (a label containing {@code {{MEMORY}}} would otherwise forge or
     * duplicate a system-prompt section), reject reverse-domain package names, and clamp
     * the length so one long label cannot empty the whole inventory under the strict cap.
     */
    private static String sanitize(String raw) {
        if (raw == null) return "";
        StringBuilder value = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                    || c == '{' || c == '}') {
                continue;
            }
            value.append(c);
        }
        String name = value.toString().trim().replaceAll("\\s+", " ");
        if (name.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+){2,}")) {
            // The prompt must carry display names only, never package names.
            return "";
        }
        if (name.codePointCount(0, name.length()) > MAX_LABEL_CHARS) {
            name = name.substring(0, name.offsetByCodePoints(0, MAX_LABEL_CHARS));
        }
        return name;
    }
}
