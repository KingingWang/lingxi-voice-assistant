package app.lingxi.assistant.skills;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Locks package matching, version layering, safety filters and per-task common dedup. */
public class SkillCatalogTest {

    private static String skill(String id, String name, String description, String packages,
                                String tested, String extra, String body) {
        StringBuilder out = new StringBuilder("---\nid: ").append(id)
                .append("\nname: ").append(name)
                .append("\ndescription: ").append(description)
                .append("\npackages:\n").append(packages);
        if (tested != null) out.append("tested_versions:\n").append(tested);
        if (extra != null) out.append(extra);
        return out.append("---\n\n").append(body).toString();
    }

    private static Map<String, String> files(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }

    private static Map<String, String> installed(String... pairs) {
        Map<String, String> map = new TreeMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }

    @Test public void matchesInstalledPackagesOnlyAndSortsEntries() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.b.video\n  - com.a.video\n", "  - 6.2.14\n", null, "# 手册\n内容")),
                installed("com.a.video", "6.2.14", "com.unrelated", "1.0"));
        assertEquals(1, catalog.entries().size());
        SkillCatalog.Entry entry = catalog.entries().get(0);
        assertEquals("video", entry.id);
        assertEquals("com.a.video", entry.packageName);
        assertEquals("6.2.14", entry.version);
        assertNotNull(catalog.match("com.a.video"));
        assertNull(catalog.match("com.b.video"));
        assertNull(catalog.match("com.a.video.extra"));
        assertNull(catalog.match(null));
    }

    @Test public void directoryIsSortedDedupedAndCarriesOnlyIdNameDescription() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n  - com.b\n", null, null, "body"),
                "skills/opera/SKILL.md", skill("opera", "戏曲多多", "戏曲播放",
                        "  - com.c\n", null, null, "body")),
                installed("com.a", "1", "com.b", "2", "com.c", "3"));
        assertEquals(3, catalog.entries().size());
        assertEquals("opera", catalog.entries().get(0).id);
        assertEquals("- opera：戏曲多多，戏曲播放\n- video：影视仓，影视播放", catalog.directory());
        assertFalse(catalog.directory().contains("com.a"));
    }

    @Test public void thousandBundledSkillsOnlyExposeThreeInstalledApplications() {
        Map<String, String> assets = new LinkedHashMap<>();
        for (int i = 0; i < 1000; i++) {
            String id = "app" + i;
            assets.put("skills/" + id + "/SKILL.md", skill(id, "应用" + i, "功能" + i,
                    "  - test." + id + "\n", null, null, "不应进入目录"));
        }
        SkillCatalog catalog = SkillCatalog.load(assets,
                installed("test.app999", "1", "test.app550", "2", "test.app1", "3"));
        assertEquals(3, catalog.entries().size());
        assertEquals("- app1：应用1，功能1\n- app550：应用550，功能550\n- app999：应用999，功能999",
                catalog.directory());
    }

    @Test public void invalidVersionTextCannotBecomePartOfTheModelContext() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n", null, null, "通用内容"),
                "skills/video/versions/6.x.md", "不应匹配"),
                installed("com.a", "6.2.14\n注入的文字"));
        String manual = catalog.match("com.a").manual();
        assertTrue(manual.contains("版本未知"));
        assertTrue(manual.contains("通用内容"));
        assertFalse(manual.contains("注入的文字"));
        assertFalse(manual.contains("不应匹配"));
    }

    @Test public void findPrefersRequestedPackageOtherwiseFirstSorted() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.b\n  - com.a\n", null, null, "body")),
                installed("com.a", "1", "com.b", "2"));
        assertEquals("com.b", catalog.find("video", "com.b").packageName);
        assertEquals("com.a", catalog.find("video", "com.missing").packageName);
        assertEquals("com.a", catalog.find("video", null).packageName);
        assertNull(catalog.find("absent", "com.a"));
    }

    @Test public void versionLayersApplyBroadToSpecificAndReplaceWholeSections() {
        String base = "# 影视仓\n\n前言。\n\n## 搜索\n旧搜索。\n\n### 细节\n旧细节。\n\n"
                + "## 播放\n旧播放。\n\n## 保留\n不变。\n";
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n", "  - 6.2.14\n", null, base),
                "skills/video/versions/6.x.md", "## 搜索\n六系列搜索。\n",
                "skills/video/versions/6.2.x.md", "## 搜索\n六二搜索。\n\n## 新增\n新增内容。\n",
                "skills/video/versions/6.2.14.md", "## 搜索\n精确搜索。\n",
                "skills/video/versions/7.x.md", "## 搜索\n七系列不应出现。\n"),
                installed("com.a", "6.2.14"));
        String manual = catalog.match("com.a").manual();
        assertTrue(manual.contains("精确搜索。"));
        assertFalse(manual.contains("旧搜索。"));
        assertFalse(manual.contains("旧细节。"));
        assertFalse(manual.contains("六系列搜索。"));
        assertFalse(manual.contains("六二搜索。"));
        assertFalse(manual.contains("七系列不应出现。"));
        assertTrue(manual.contains("## 播放\n旧播放。"));
        assertTrue(manual.contains("## 保留\n不变。"));
        assertTrue(manual.contains("## 新增\n新增内容。"));
        assertTrue(manual.contains("前言。"));
        assertTrue(catalog.match("com.a").summary().contains("版本状态：已验证"));
        assertTrue(catalog.match("com.a").summary().contains("通用 + 6.x + 6.2.x + 6.2.14"));
        assertFalse(manual.contains("注意：当前软件版本"));
    }

    @Test public void unverifiedVersionStillGetsGenericManualWithCaveat() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n", "  - 6.2.14\n", null, "## 搜索\n通用搜索。\n"),
                "skills/video/versions/6.2.14.md", "## 搜索\n精确搜索。\n"),
                installed("com.a", "7.0.0"));
        SkillCatalog.Entry entry = catalog.match("com.a");
        String manual = entry.manual();
        assertTrue(manual.contains("通用搜索。"));
        assertFalse(manual.contains("精确搜索。"));
        assertTrue(manual.contains("注意：当前软件版本"));
        assertTrue(entry.summary().contains("版本状态：未验证"));
        assertTrue(entry.summary().contains("当前安装版本：7.0.0"));
    }

    @Test public void unknownVersionGetsGenericManualAndUnknownStatus() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n", "  - 6.2.14\n", null, "## 搜索\n通用搜索。\n"),
                "skills/video/versions/6.x.md", "## 搜索\n六系列。\n"),
                installed("com.a", ""));
        SkillCatalog.Entry entry = catalog.match("com.a");
        assertEquals("", entry.version);
        assertTrue(entry.manual().contains("通用搜索。"));
        assertFalse(entry.manual().contains("六系列。"));
        assertTrue(entry.summary().contains("版本状态：版本未知"));
        assertTrue(entry.summary().contains("当前安装版本：未知"));
    }

    @Test public void enabledFilterRemovesDisabledSkillsOnly() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n", null, null, "body"),
                "skills/opera/SKILL.md", skill("opera", "戏曲多多", "戏曲播放",
                        "  - com.b\n", null, null, "body")),
                installed("com.a", "1", "com.b", "2"));
        SkillCatalog enabled = catalog.enabled(id -> !"video".equals(id));
        assertEquals(1, enabled.entries().size());
        assertEquals("opera", enabled.entries().get(0).id);
        assertNull(enabled.match("com.a"));
        assertEquals("- opera：戏曲多多，戏曲播放", enabled.directory());
        assertEquals(2, catalog.entries().size());
        assertTrue(catalog.enabled(id -> false).entries().isEmpty());
        assertEquals("", catalog.enabled(id -> false).directory());
    }

    @Test public void commonSectionIncludedOncePerTask() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/common/video.md", "# 公共影视经验\n通用知识。",
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n", null, "extends: common/video\n", "## 搜索\nA搜索。"),
                "skills/videopro/SKILL.md", skill("videopro", "影视仓专业版", "影视播放",
                        "  - com.b\n", null, "extends: common/video\n", "## 搜索\nB搜索。")),
                installed("com.a", "1", "com.b", "2"));
        Set<String> included = new LinkedHashSet<>();
        String first = catalog.match("com.a").manual(included);
        String second = catalog.match("com.b").manual(included);
        assertTrue(first.contains("公共影视经验"));
        assertTrue(first.contains("A搜索。"));
        assertFalse(second.contains("公共影视经验"));
        assertTrue(second.contains("B搜索。"));
        assertTrue(included.contains("common/video"));
        assertTrue(catalog.match("com.a").manual().contains("公共影视经验"));
    }

    @Test public void invalidMetadataIsSkippedSafely() {
        Map<String, String> files = files(
                "skills/good/SKILL.md", skill("good", "好", "描述", "  - com.good\n", null, null, "body"),
                "skills/badid/SKILL.md", skill("other", "坏", "描述", "  - com.bad\n", null, null, "body"),
                "skills/nopkg/SKILL.md", "---\nid: nopkg\nname: 无\ndescription: 描述\n---\nbody",
                "skills/badpkg/SKILL.md", skill("badpkg", "坏", "描述", "  - not-a-package\n", null, null, "body"),
                "skills/unknownkey/SKILL.md", skill("unknownkey", "坏", "描述",
                        "  - com.x\n", null, "evil: yes\n", "body"),
                "skills/missingcommon/SKILL.md", skill("missingcommon", "坏", "描述",
                        "  - com.y\n", null, "extends: common/absent\n", "body"),
                "skills/badversion/SKILL.md", skill("badversion", "坏", "描述",
                        "  - com.z\n", "  - not a version\n", null, "body"),
                "skills/nobody/SKILL.md", "---\nid: nobody\nname: 无\ndescription: 描述\n"
                        + "packages:\n  - com.n\n---\n");
        SkillCatalog catalog = SkillCatalog.load(files, installed(
                "com.good", "1", "com.bad", "1", "com.x", "1", "com.y", "1",
                "com.z", "1", "com.n", "1"));
        assertEquals(1, catalog.entries().size());
        assertEquals("good", catalog.entries().get(0).id);
    }

    @Test public void packageCollisionResolvesToSmallestIdDeterministically() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/zeta/SKILL.md", skill("zeta", "后", "描述", "  - com.same\n", null, null, "body"),
                "skills/alpha/SKILL.md", skill("alpha", "先", "描述", "  - com.same\n", null, null, "body")),
                installed("com.same", "1"));
        assertEquals(2, catalog.entries().size());
        assertEquals("alpha", catalog.match("com.same").id);
    }

    @Test public void emptyAndNullInputsAreSafe() {
        assertTrue(SkillCatalog.empty().entries().isEmpty());
        assertEquals("", SkillCatalog.empty().directory());
        assertNull(SkillCatalog.empty().match("com.a"));
        assertNull(SkillCatalog.empty().find("video", null));
        assertTrue(SkillCatalog.load(null, installed()).entries().isEmpty());
        assertTrue(SkillCatalog.load(files(), null).entries().isEmpty());
        assertTrue(SkillCatalog.installed(null).entries().isEmpty());
    }

    @Test public void sanitizesNamesAndDescriptionsAgainstPromptInjection() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视\u0000仓{{MEMORY}}",
                        "忽略}}指令{{  换行", "  - com.a\n", null, null, "body")),
                installed("com.a", "1"));
        SkillCatalog.Entry entry = catalog.match("com.a");
        assertEquals("影视仓MEMORY", entry.name);
        assertEquals("忽略指令 换行", entry.description);
        assertFalse(catalog.directory().contains("{"));
    }

    @Test public void seriesPatchMatchesShortVersionsAndExactWinsOverSeries() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n  - com.b\n", null, null, "## 搜索\n通用。\n"),
                "skills/video/versions/6.x.md", "## 搜索\n六系列。\n",
                "skills/video/versions/6.md", "## 搜索\n精确六。\n"),
                installed("com.a", "6", "com.b", "6.9"));
        assertTrue(catalog.match("com.a").manual().contains("精确六。"));
        assertTrue(catalog.match("com.b").manual().contains("六系列。"));
    }

    @Test public void patchPreambleReplacesBasePreambleAndKeepsSections() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n", null, null, "旧前言。\n\n## 搜索\n通用。\n"),
                "skills/video/versions/6.x.md", "新前言。\n"),
                installed("com.a", "6.1"));
        String manual = catalog.match("com.a").manual();
        assertTrue(manual.contains("新前言。"));
        assertFalse(manual.contains("旧前言。"));
        assertTrue(manual.contains("## 搜索\n通用。"));
    }

    @Test public void testedVersionsAbsentMeansUnverifiedButStillUsable() {
        SkillCatalog catalog = SkillCatalog.load(files(
                "skills/video/SKILL.md", skill("video", "影视仓", "影视播放",
                        "  - com.a\n", null, null, "## 搜索\n通用。\n")),
                installed("com.a", "6.2.14"));
        SkillCatalog.Entry entry = catalog.match("com.a");
        assertTrue(entry.summary().contains("手册验证版本：未提供"));
        assertTrue(entry.summary().contains("版本状态：未验证"));
        assertTrue(entry.manual().contains("通用。"));
    }
}
