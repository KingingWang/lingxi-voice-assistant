package app.lingxi.assistant.feedback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public final class SubtitlePolicyTest {
    private static final SubtitlePolicy.LineMeasurer TEN_CHARS =
            (text, width) -> Math.max(1, (text.codePointCount(0, text.length()) + 9) / 10);

    @Test public void documentedExampleLastsSixPointNineSeconds() {
        assertEquals(6_900L, SubtitlePolicy.pageDuration("一二三四五六七八九十，甲乙丙丁戊己庚辛壬癸。", true,
                false));
    }

    @Test public void paginationNeverDropsOrDuplicatesText() {
        String text = "第一句很长很长很长很长很长很长很长很长很长很长。第二句也很长很长很长很长很长很长很长很长很长很长！"
                + "第三句包含12:30和80%以及−3℃，不能拆开。第四句结束。";
        List<SubtitlePolicy.Page> pages = SubtitlePolicy.paginate(text, 100, 2, false, TEN_CHARS);
        StringBuilder rebuilt = new StringBuilder();
        for (SubtitlePolicy.Page page : pages) {
            rebuilt.append(page.text);
        }
        assertEquals(text, rebuilt.toString());
        for (SubtitlePolicy.Page page : pages) {
            assertTrue(TEN_CHARS.lineCount(page.text, 100) <= 2);
        }
        assertTrue(pages.size() > 1);
    }

    @Test public void surrogatePairsAndAtomicValuesStayWhole() {
        String text = "天气😀😀😀😀😀😀😀😀😀😀😀😀，温度−3℃，时间12:30，概率80%。";
        List<SubtitlePolicy.Page> pages = SubtitlePolicy.paginate(text, 50, 1, false, TEN_CHARS);
        StringBuilder rebuilt = new StringBuilder();
        for (SubtitlePolicy.Page page : pages) {
            rebuilt.append(page.text);
            assertFalse(page.text.contains("\uD83D") && !page.text.contains("\uDE00"));
        }
        assertEquals(text, rebuilt.toString());
        assertTrue(rebuilt.toString().contains("−3℃"));
        assertTrue(rebuilt.toString().contains("12:30"));
        assertTrue(rebuilt.toString().contains("80%"));
    }

    @Test public void totalDisplayTimeIsCappedAtSixtySeconds() {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < 80; index++) {
            text.append("这是一句需要阅读的较长回答。");
        }
        List<SubtitlePolicy.Page> pages = SubtitlePolicy.paginate(
                text.toString(), 100, 2, true, TEN_CHARS);
        long total = 0L;
        for (SubtitlePolicy.Page page : pages) {
            total += page.durationMs;
        }
        assertTrue(total <= SubtitlePolicy.MAX_TOTAL_MS);
        assertEquals(SubtitlePolicy.LONG_NOTICE, pages.get(pages.size() - 1).text);
    }

    @Test public void aPageBoundaryCannotSeparateANumberFromItsSignOrUnit() {
        for (String value : new String[]{"−3℃", "12:30", "80%", "-12.5℃"}) {
            String text = "一二三四五六七八九" + value + "请注意";
            List<SubtitlePolicy.Page> pages = SubtitlePolicy.paginate(text, 50, 1, false, TEN_CHARS);
            assertEquals("一二三四五六七八九", pages.get(0).text);
            assertTrue(pages.get(1).text.startsWith(value));
        }
    }

    @Test public void compressingSeveralLongPagesNeverRoundsAboveTheBudget() {
        for (int n = 220; n <= 240; n++) {
            String text = String.join("", java.util.Collections.nCopies(n, "甲"));
            List<SubtitlePolicy.Page> pages = SubtitlePolicy.paginate(text, 100, 2, true, TEN_CHARS);
            long total = 0;
            for (SubtitlePolicy.Page page : pages) total += page.durationMs;
            assertTrue(total <= SubtitlePolicy.MAX_TOTAL_MS);
        }
    }
}
