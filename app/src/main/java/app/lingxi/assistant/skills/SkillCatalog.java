package app.lingxi.assistant.skills;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Asset-backed manual index for installed applications.
 *
 * <p>Skills are Markdown knowledge files bundled in the APK under {@code skills/}. The
 * bundled index is parsed once and cached; each call to {@link #installed(Context)} only
 * re-matches installed packages and versions. A skill is matched by package name, never by
 * version: an unverified or unknown version still receives the generic manual plus a caveat.
 * Version patches under {@code skills/<id>/versions/} layer broad to specific and replace
 * same-heading sections. Nothing here executes code or grants permissions.
 */
public final class SkillCatalog {
    private static final String ROOT = "skills";
    private static final int MAX_FILE_CHARS = 64 * 1024;
    private static final int MAX_FILES = 4096;
    private static final int MAX_PACKAGES = 16;
    private static final int MAX_PATCHES = 64;
    private static final int MAX_NAME_CHARS = 64;
    private static final int MAX_DESCRIPTION_CHARS = 200;
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");
    private static final Pattern PACKAGE =
            Pattern.compile("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+");
    private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z][0-9A-Za-z.\\-_]{0,31}");
    private static final Pattern EXTENDS = Pattern.compile("common/[a-z0-9][a-z0-9_-]{0,31}");

    /** Parsed, immutable bundled content; shared across tasks because APK assets never change. */
    private static final class Index {
        final Map<String, Skill> skills = new TreeMap<>();
        final Map<String, String> commons = new TreeMap<>();
        final Set<String> packages = new TreeSet<>();
    }

    private static final class Skill {
        final String id, name, description, extendsKey, body;
        final List<String> packages, testedVersions;
        final Map<String, String> patches;

        Skill(String id, String name, String description, String extendsKey, String body,
              List<String> packages, List<String> testedVersions, Map<String, String> patches) {
            this.id = id;
            this.name = name;
            this.description = description;
            this.extendsKey = extendsKey;
            this.body = body;
            this.packages = packages;
            this.testedVersions = testedVersions;
            this.patches = patches;
        }
    }

    private static volatile Index cachedIndex;

    private final List<Entry> entries;

    private SkillCatalog(List<Entry> entries) {
        this.entries = Collections.unmodifiableList(entries);
    }

    public static SkillCatalog empty() {
        return new SkillCatalog(Collections.<Entry>emptyList());
    }

    /** All installed matches, including skills the user disabled; filtering is a separate view. */
    public static SkillCatalog installed(Context context) {
        if (context == null) return empty();
        Index index;
        try {
            index = bundled(context.getAssets());
        } catch (RuntimeException unavailable) {
            return empty();
        }
        Map<String, String> versions = new TreeMap<>();
        PackageManager manager = context.getPackageManager();
        for (String pkg : index.packages) {
            try {
                PackageInfo info = manager.getPackageInfo(pkg, 0);
                versions.put(pkg, info.versionName == null ? "" : info.versionName);
            } catch (PackageManager.NameNotFoundException absent) {
                // Not installed: no entry.
            } catch (RuntimeException unavailable) {
                // No reliable version evidence: treat as absent rather than guessing.
            }
        }
        return fromIndex(index, versions);
    }

    /**
     * JVM-friendly factory. {@code files} maps asset-relative paths (for example
     * {@code skills/video/SKILL.md}) to file contents; {@code installedVersions} maps package
     * names to installed version names (empty string means installed but version unknown).
     */
    public static SkillCatalog load(Map<String, String> files, Map<String, String> installedVersions) {
        if (files == null || installedVersions == null) return empty();
        Index index = parse(files);
        Map<String, String> present = new TreeMap<>();
        for (Map.Entry<String, String> item : installedVersions.entrySet()) {
            if (item.getKey() != null && index.packages.contains(item.getKey())) {
                present.put(item.getKey(), item.getValue() == null ? "" : item.getValue());
            }
        }
        return fromIndex(index, present);
    }

    /** Returns a view keeping only skills whose id passes the predicate (user switches). */
    public SkillCatalog enabled(Predicate<String> enabledById) {
        if (enabledById == null) return this;
        List<Entry> kept = new ArrayList<>();
        for (Entry entry : entries) {
            if (enabledById.test(entry.id)) kept.add(entry);
        }
        return new SkillCatalog(kept);
    }

    /** One entry per skill/package, sorted by id then package name. */
    public List<Entry> entries() {
        return entries;
    }

    /** Sorted, id-deduplicated directory lines carrying only id, name and description. */
    public String directory() {
        StringBuilder out = new StringBuilder();
        Set<String> seen = new LinkedHashSet<>();
        for (Entry entry : entries) {
            if (!seen.add(entry.id)) continue;
            if (out.length() > 0) out.append('\n');
            out.append("- ").append(entry.id).append('：').append(entry.name)
                    .append('，').append(entry.description);
        }
        return out.toString();
    }

    /** Exact package match only; deterministic smallest id when several skills claim a package. */
    public Entry match(String packageName) {
        if (packageName == null) return null;
        for (Entry entry : entries) {
            if (entry.packageName.equals(packageName)) return entry;
        }
        return null;
    }

    /** Prefers the requested package among entries of one id; otherwise the first sorted entry. */
    public Entry find(String id, String preferredPackage) {
        if (id == null) return null;
        Entry first = null;
        for (Entry entry : entries) {
            if (!entry.id.equals(id)) continue;
            if (entry.packageName.equals(preferredPackage)) return entry;
            if (first == null) first = entry;
        }
        return first;
    }

    private static Index bundled(AssetManager assets) {
        Index local = cachedIndex;
        if (local != null) return local;
        synchronized (SkillCatalog.class) {
            if (cachedIndex == null) {
                cachedIndex = parse(readAssets(assets));
            }
            return cachedIndex;
        }
    }

    private static Map<String, String> readAssets(AssetManager assets) {
        Map<String, String> files = new TreeMap<>();
        if (assets == null) return files;
        try {
            String[] children = assets.list(ROOT);
            if (children == null) return files;
            Arrays.sort(children);
            for (String child : children) {
                if (files.size() >= MAX_FILES) break;
                String base = ROOT + "/" + child;
                String[] inner = assets.list(base);
                if (inner == null) continue;
                Arrays.sort(inner);
                if ("common".equals(child)) {
                    for (String name : inner) {
                        if (name.endsWith(".md")) readInto(assets, base + "/" + name, files);
                    }
                    continue;
                }
                boolean hasSkill = false;
                boolean hasVersions = false;
                for (String name : inner) {
                    if ("SKILL.md".equals(name)) hasSkill = true;
                    if ("versions".equals(name)) hasVersions = true;
                }
                if (hasSkill) readInto(assets, base + "/SKILL.md", files);
                if (hasVersions) {
                    String[] patches = assets.list(base + "/versions");
                    if (patches != null) {
                        Arrays.sort(patches);
                        for (String name : patches) {
                            if (name.endsWith(".md")) {
                                readInto(assets, base + "/versions/" + name, files);
                            }
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException unavailable) {
            // Partial or unreadable assets degrade to whatever was collected safely.
        }
        return files;
    }

    private static void readInto(AssetManager assets, String path, Map<String, String> files) {
        if (files.size() >= MAX_FILES) return;
        try (InputStream input = assets.open(path)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            int total = 0;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_FILE_CHARS * 4) return; // Oversized file is skipped entirely.
                output.write(buffer, 0, count);
            }
            String text = new String(output.toByteArray(), StandardCharsets.UTF_8);
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
            if (text.length() <= MAX_FILE_CHARS) files.put(path, text);
        } catch (IOException | RuntimeException skipped) {
            // A missing or unreadable file never breaks the rest of the catalog.
        }
    }

    private static Index parse(Map<String, String> files) {
        Index index = new Index();
        SortedMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> file : files.entrySet()) {
            if (file.getKey() != null && file.getValue() != null
                    && file.getValue().length() <= MAX_FILE_CHARS) {
                sorted.put(file.getKey(), file.getValue());
            }
        }
        for (Map.Entry<String, String> file : sorted.entrySet()) {
            String path = file.getKey();
            if (path.startsWith(ROOT + "/common/") && path.endsWith(".md")) {
                String key = path.substring(ROOT.length() + 1, path.length() - 3);
                String body = file.getValue().trim();
                if (!body.isEmpty() && body.length() <= MAX_FILE_CHARS) {
                    index.commons.put(key, body);
                }
            }
        }
        for (Map.Entry<String, String> file : sorted.entrySet()) {
            String path = file.getKey();
            if (!path.startsWith(ROOT + "/") || !path.endsWith("/SKILL.md")) continue;
            if (path.length() <= ROOT.length() + 1 + "/SKILL.md".length()) continue;
            String dir = path.substring(ROOT.length() + 1, path.length() - "/SKILL.md".length());
            if ("common".equals(dir) || dir.indexOf('/') >= 0) continue;
            Skill skill = parseSkill(dir, file.getValue(), sorted, index.commons.keySet());
            if (skill != null) {
                index.skills.put(skill.id, skill);
                index.packages.addAll(skill.packages);
            }
        }
        return index;
    }

    private static Skill parseSkill(String dir, String text, SortedMap<String, String> files,
                                    Set<String> commonKeys) {
        if (!ID.matcher(dir).matches() || text.length() > MAX_FILE_CHARS) return null;
        String normalized = text.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n")) return null;
        int end = normalized.indexOf("\n---\n", 4);
        if (end < 0) return null;
        String header = normalized.substring(4, end);
        String body = normalized.substring(end + 5).trim();
        if (body.isEmpty()) return null;

        Map<String, String> scalars = new LinkedHashMap<>();
        Map<String, List<String>> lists = new LinkedHashMap<>();
        String currentList = null;
        for (String rawLine : header.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("- ")) {
                if (currentList == null) return null;
                String item = line.substring(2).trim();
                if (item.isEmpty()) return null;
                lists.get(currentList).add(item);
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) return null;
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            currentList = null;
            if ("packages".equals(key) || "tested_versions".equals(key)) {
                if (!value.isEmpty() || lists.containsKey(key)) return null;
                lists.put(key, new ArrayList<String>());
                currentList = key;
            } else if ("id".equals(key) || "name".equals(key) || "description".equals(key)
                    || "extends".equals(key) || "skill_version".equals(key)) {
                if (value.isEmpty() || scalars.containsKey(key)) return null;
                scalars.put(key, value);
            } else {
                return null; // Unknown metadata keys fail closed.
            }
        }

        String id = scalars.get("id");
        if (id == null || !id.equals(dir) || !ID.matcher(id).matches()) return null;
        String name = sanitize(scalars.get("name"), MAX_NAME_CHARS);
        String description = sanitize(scalars.get("description"), MAX_DESCRIPTION_CHARS);
        if (name.isEmpty() || description.isEmpty()) return null;
        List<String> packages = lists.get("packages");
        if (packages == null || packages.isEmpty() || packages.size() > MAX_PACKAGES) return null;
        Set<String> uniquePackages = new LinkedHashSet<>();
        for (String pkg : packages) {
            if (!PACKAGE.matcher(pkg).matches() || !uniquePackages.add(pkg)) return null;
        }
        List<String> tested = lists.get("tested_versions");
        if (tested == null) tested = Collections.emptyList();
        for (String version : tested) {
            if (!VERSION.matcher(version).matches()) return null;
        }
        String extendsKey = scalars.get("extends");
        if (extendsKey != null) {
            if (!EXTENDS.matcher(extendsKey).matches()) return null;
            if (!commonKeys.contains(extendsKey)) return null;
        }
        String skillVersion = scalars.get("skill_version");
        if (skillVersion != null && !VERSION.matcher(skillVersion).matches()) return null;

        Map<String, String> patches = new TreeMap<>();
        String prefix = ROOT + "/" + dir + "/versions/";
        for (Map.Entry<String, String> file : files.tailMap(prefix).entrySet()) {
            String path = file.getKey();
            if (!path.startsWith(prefix)) break;
            if (!path.endsWith(".md")) continue;
            if (patches.size() >= MAX_PATCHES) break;
            String stem = path.substring(prefix.length(), path.length() - 3);
            String content = file.getValue().trim();
            if (content.isEmpty() || !VERSION.matcher(stem).matches() || "x".equals(stem)) continue;
            patches.put(stem, content);
        }
        return new Skill(id, name, description, extendsKey, body,
                new ArrayList<>(uniquePackages), tested, patches);
    }

    private static String sanitize(String value, int maxChars) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder();
        boolean lastSpace = false;
        for (int i = 0; i < value.length() && out.length() < maxChars; i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '{' || c == '}') continue;
            if (Character.isWhitespace(c)) {
                if (!lastSpace && out.length() > 0) out.append(' ');
                lastSpace = true;
            } else {
                out.append(c);
                lastSpace = false;
            }
        }
        return out.toString().trim();
    }

    private static SkillCatalog fromIndex(Index index, Map<String, String> installedVersions) {
        List<Entry> entries = new ArrayList<>();
        for (Skill skill : index.skills.values()) {
            List<String> packages = new ArrayList<>(skill.packages);
            Collections.sort(packages);
            for (String pkg : packages) {
                if (!installedVersions.containsKey(pkg)) continue;
                String version = installedVersions.get(pkg);
                entries.add(new Entry(skill, index.commons, pkg, version != null
                        && VERSION.matcher(version).matches() ? version : ""));
            }
        }
        // index.skills is a TreeMap and the package list above is sorted.
        return new SkillCatalog(entries);
    }

    /** One installed application matched to one skill, with its resolved manual layers. */
    public static final class Entry {
        public final String id, name, description, packageName, version;
        private final String commonKey, commonBody, manualBody, layers, status, testedLabel;

        private Entry(Skill skill, Map<String, String> commons, String packageName, String version) {
            this.id = skill.id;
            this.name = skill.name;
            this.description = skill.description;
            this.packageName = packageName;
            this.version = version;
            this.commonKey = skill.extendsKey;
            this.commonBody = skill.extendsKey == null ? null : commons.get(skill.extendsKey);

            List<String> applied = new ArrayList<>();
            String body = skill.body;
            if (!version.isEmpty()) {
                List<String> stems = new ArrayList<>();
                for (String stem : skill.patches.keySet()) {
                    if (patchMatches(stem, version)) stems.add(stem);
                }
                stems.sort((a, b) -> Integer.compare(specificity(a, version), specificity(b, version)));
                for (String stem : stems) {
                    body = applyPatch(body, skill.patches.get(stem));
                    applied.add(stem);
                }
            }
            this.manualBody = body;

            boolean verified = !version.isEmpty() && skill.testedVersions.contains(version);
            this.status = version.isEmpty() ? "版本未知" : verified ? "已验证" : "未验证";
            this.testedLabel = skill.testedVersions.isEmpty()
                    ? "未提供" : join(skill.testedVersions, "、");
            StringBuilder layerText = new StringBuilder();
            if (commonKey != null && commonBody != null) layerText.append("公共经验 + ");
            layerText.append("通用");
            for (String stem : applied) layerText.append(" + ").append(stem);
            this.layers = layerText.toString();
        }

        /** Chinese status block for the settings UI: versions, verification and layers. */
        public String summary() {
            return name + "（" + id + "）\n"
                    + "当前安装版本：" + (version.isEmpty() ? "未知" : version) + "\n"
                    + "手册验证版本：" + testedLabel + "\n"
                    + "版本状态：" + status + "\n"
                    + "匹配手册：" + layers;
        }

        public String manual() {
            return manual(new LinkedHashSet<String>());
        }

        /**
         * Full manual for one task. A shared common section is included only once per task:
         * its key is added to {@code alreadyIncludedCommon} when emitted and skipped later.
         */
        public String manual(Set<String> alreadyIncludedCommon) {
            StringBuilder out = new StringBuilder(summary());
            if (!"已验证".equals(status)) {
                out.append("\n\n注意：当前软件版本与手册验证版本不同或无法确认。")
                        .append("以下使用手册仍可作为操作参考，但界面和功能可能存在差异。")
                        .append("请以最新截图和实际可操作节点为准；当实际界面与手册不一致时，")
                        .append("应根据实际情况自主判断，不要盲目执行手册中的操作。");
            }
            if (commonKey != null && commonBody != null
                    && alreadyIncludedCommon.add(commonKey)) {
                out.append("\n\n---\n\n").append(commonBody);
            }
            out.append("\n\n---\n\n").append(manualBody);
            return out.toString();
        }
    }

    private static boolean patchMatches(String stem, String version) {
        if (stem.equals(version)) return true;
        String[] parts = stem.split("\\.");
        if (!"x".equals(parts[parts.length - 1])) return false;
        String[] actual = version.split("\\.");
        if (actual.length < parts.length - 1) return false;
        for (int i = 0; i < parts.length - 1; i++) {
            if (!parts[i].equals(actual[i])) return false;
        }
        return true;
    }

    private static int specificity(String stem, String version) {
        if (stem.equals(version)) return Integer.MAX_VALUE;
        return stem.split("\\.").length - 1;
    }

    /** Replaces same-heading sections (including their subheadings) and appends new ones. */
    private static String applyPatch(String base, String patch) {
        LinkedHashMap<String, String> baseSections = sections(base);
        LinkedHashMap<String, String> patchSections = sections(patch);
        for (Map.Entry<String, String> section : patchSections.entrySet()) {
            if (section.getKey().isEmpty()) {
                if (!section.getValue().trim().isEmpty()) {
                    baseSections.put("", section.getValue());
                }
            } else {
                baseSections.put(section.getKey(), section.getValue());
            }
        }
        StringBuilder out = new StringBuilder();
        for (String chunk : baseSections.values()) {
            String trimmed = chunk.trim();
            if (trimmed.isEmpty()) continue;
            if (out.length() > 0) out.append("\n\n");
            out.append(trimmed);
        }
        return out.toString();
    }

    private static LinkedHashMap<String, String> sections(String markdown) {
        LinkedHashMap<String, String> sections = new LinkedHashMap<>();
        StringBuilder preamble = new StringBuilder();
        String heading = null;
        StringBuilder current = new StringBuilder();
        for (String line : markdown.split("\n")) {
            if (line.startsWith("## ")) {
                if (heading == null) {
                    sections.put("", preamble.toString());
                } else {
                    sections.put(heading, current.toString());
                }
                heading = line.substring(3).trim();
                current = new StringBuilder(line);
            } else if (heading == null) {
                if (preamble.length() > 0) preamble.append('\n');
                preamble.append(line);
            } else {
                current.append('\n').append(line);
            }
        }
        if (heading == null) {
            sections.put("", preamble.toString());
        } else {
            sections.put(heading, current.toString());
        }
        return sections;
    }

    private static String join(List<String> values, String separator) {
        StringBuilder out = new StringBuilder();
        for (String value : values) {
            if (out.length() > 0) out.append(separator);
            out.append(value);
        }
        return out.toString();
    }
}
