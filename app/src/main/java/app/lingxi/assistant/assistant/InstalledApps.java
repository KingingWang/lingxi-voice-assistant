package app.lingxi.assistant.assistant;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Small, process-cached app inventory so model routing does not guess package names. */
final class InstalledApps {
    private static final long CACHE_MS = 60_000L;
    private static String cached = "";
    private static long loadedAt;

    private InstalledApps() { }

    static synchronized String prompt(Context context) {
        long now = System.currentTimeMillis();
        if (now - loadedAt < CACHE_MS) return cached;
        PackageManager manager = context.getPackageManager();
        List<String> labels = new ArrayList<>();
        try {
            List<ApplicationInfo> apps = manager.getInstalledApplications(0);
            for (ApplicationInfo app : apps) {
                if (!app.enabled || manager.getLaunchIntentForPackage(app.packageName) == null) continue;
                CharSequence label = manager.getApplicationLabel(app);
                String name = label == null ? "" : label.toString().trim().replaceAll("\\s+", " ");
                if (!name.isEmpty() && !labels.contains(name)) labels.add(name);
            }
            Collections.sort(labels, String.CASE_INSENSITIVE_ORDER);
        } catch (RuntimeException ignored) {
            // An empty inventory is safer than failing the voice task.
        }
        StringBuilder result = new StringBuilder();
        for (String label : labels) {
            if (result.length() > 1_400) break;
            if (result.length() > 0) result.append("、");
            result.append(label);
        }
        cached = result.toString();
        loadedAt = now;
        return cached;
    }
}
