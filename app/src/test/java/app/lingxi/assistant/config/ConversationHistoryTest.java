package app.lingxi.assistant.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;
import java.util.List;

public class ConversationHistoryTest {
    @Test public void retainsUpToTenCompletedTurns() {
        ConversationHistory history = new ConversationHistory();
        for (int i = 1; i <= 12; i++) {
            history.add("用户" + i, "助手" + i);
        }
        List<ConversationHistory.Turn> snapshot = history.snapshot();
        assertEquals(10, snapshot.size());
        assertEquals("用户3", snapshot.get(0).user);
        assertEquals("助手3", snapshot.get(0).assistant);
        assertEquals("用户12", snapshot.get(9).user);
        assertEquals("助手12", snapshot.get(9).assistant);
    }

    @Test public void truncatesEachMessageOfAPairWithoutDroppingThePair() {
        ConversationHistory history = new ConversationHistory();
        history.add(repeat("啊", 250), repeat("好", 300));
        ConversationHistory.Turn turn = history.snapshot().get(0);
        assertEquals(200, turn.user.codePointCount(0, turn.user.length()));
        assertEquals(240, turn.assistant.codePointCount(0, turn.assistant.length()));
    }

    @Test public void truncationCountsCodePointsNotUtf16Units() {
        ConversationHistory history = new ConversationHistory();
        // U+1F600 is one code point but two UTF-16 units; 210 of them exceed the cap.
        history.add(repeat("\uD83D\uDE00", 210), "ok");
        String user = history.snapshot().get(0).user;
        assertEquals(200, user.codePointCount(0, user.length()));
        assertEquals(400, user.length());
        assertTrue(user.endsWith("\uD83D\uDE00"));
    }

    @Test public void evictsOldestWholePairsAboveTotalCharBudget() {
        ConversationHistory history = new ConversationHistory();
        // Each pair holds exactly 200 + 240 = 440 code points; ten pairs are 4400 > 4000.
        for (int i = 1; i <= 10; i++) {
            history.add(i + repeat("啊", 199), i + repeat("好", 239));
        }
        List<ConversationHistory.Turn> snapshot = history.snapshot();
        // 9 pairs (3960) fit the 4000 budget; the oldest complete pair is evicted.
        assertEquals(9, snapshot.size());
        assertEquals("2" + repeat("啊", 199), snapshot.get(0).user);
        int total = 0;
        for (ConversationHistory.Turn turn : snapshot) {
            total += turn.user.codePointCount(0, turn.user.length())
                    + turn.assistant.codePointCount(0, turn.assistant.length());
        }
        assertTrue(total <= 4000);
    }

    @Test public void rejectsNullAndBlankInputOnEitherSide() {
        ConversationHistory history = new ConversationHistory();
        history.add(null, "助手");
        history.add("用户", null);
        history.add("   ", "助手");
        history.add("用户", "");
        history.add("用户", "   ");
        assertEquals(0, history.snapshot().size());
        history.add("用户", "助手");
        assertEquals(1, history.snapshot().size());
    }

    @Test public void clearEmptiesHistory() {
        ConversationHistory history = new ConversationHistory();
        history.add("用户", "助手");
        history.clear();
        assertEquals(Collections.emptyList(), history.snapshot());
    }

    @Test public void latestReturnsOnlyTheNewestTurnAndKeepsItsLocalSource() {
        ConversationHistory history = new ConversationHistory();
        assertEquals(null, history.latest());
        history.add("查天气", "明天小雨。", ConversationHistory.Source.LOCAL_INFO);
        history.add("打开日历", "指令已发出。", ConversationHistory.Source.ACTION_RECEIPT);
        ConversationHistory.Turn latest = history.latest();
        assertEquals("打开日历", latest.user);
        assertEquals("指令已发出。", latest.assistant);
        assertEquals(ConversationHistory.Source.ACTION_RECEIPT, latest.source);
        history.clear();
        assertEquals(null, history.latest());
    }

    @Test public void sourceStaysLocalAndModelSnapshotStillHoldsPlainText() {
        ConversationHistory history = new ConversationHistory();
        history.add("用户", "助手");
        ConversationHistory.Turn turn = history.snapshot().get(0);
        assertEquals(ConversationHistory.Source.ANSWER, turn.source);
        List<ConversationHistory.Turn> snapshot = history.snapshot();
        assertEquals(1, snapshot.size());
        assertEquals("用户", snapshot.get(0).user);
        assertEquals("助手", snapshot.get(0).assistant);
    }

    private static String repeat(String unit, int times) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < times; i++) {
            builder.append(unit);
        }
        return builder.toString();
    }

    @Test public void snapshotIsIndependentOfLaterChanges() {
        ConversationHistory history = new ConversationHistory();
        history.add("查新闻", "好的");
        List<ConversationHistory.Turn> snapshot = history.snapshot();
        history.clear();
        assertEquals("查新闻", snapshot.get(0).user);
        assertEquals("好的", snapshot.get(0).assistant);
    }

    @Test public void truncatesContextNoteAndCountsItTowardTotalBudget() {
        ConversationHistory history = new ConversationHistory();
        history.add("用户", "助手", ConversationHistory.Source.ANSWER, 1_000L, repeat("摘", 200));
        ConversationHistory.Turn turn = history.snapshot().get(0);
        assertEquals(1_000L, turn.timestampMs);
        assertEquals(160, turn.contextNote.codePointCount(0, turn.contextNote.length()));
        history.clear();
        // Each pair uses 200 + 240 + 160 = 600 code points; 7 pairs = 4200 > 4000, so 6 remain.
        for (int i = 1; i <= 7; i++) {
            history.add(i + repeat("啊", 199), i + repeat("好", 239),
                    ConversationHistory.Source.ANSWER, i * 100L, i + repeat("摘", 159));
        }
        List<ConversationHistory.Turn> snapshot = history.snapshot();
        assertEquals(6, snapshot.size());
        assertEquals("2" + repeat("啊", 199), snapshot.get(0).user);
    }
}
