package app.lingxi.assistant.feedback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public final class FeedbackControllerTest {
    private static final class Task {
        final long due;
        final Runnable action;
        boolean cancelled;

        Task(long due, Runnable action) {
            this.due = due;
            this.action = action;
        }
    }

    private static final class FakeScheduler implements FeedbackController.Scheduler {
        final List<Task> tasks = new ArrayList<>();
        long now;

        @Override public FeedbackController.Cancellable schedule(Runnable action, long delayMs) {
            Task task = new Task(now + delayMs, action);
            tasks.add(task);
            return () -> task.cancelled = true;
        }

        void advance(long millis) {
            now += millis;
            List<Task> due = new ArrayList<>();
            Iterator<Task> iterator = tasks.iterator();
            while (iterator.hasNext()) {
                Task task = iterator.next();
                if (task.cancelled) {
                    iterator.remove();
                } else if (task.due <= now) {
                    due.add(task);
                    iterator.remove();
                }
            }
            due.sort((first, second) -> Long.compare(first.due, second.due));
            for (Task task : due) {
                if (!task.cancelled) task.action.run();
            }
        }
    }

    private static final class Harness {
        final FakeScheduler scheduler = new FakeScheduler();
        final List<RenderState> renders = new ArrayList<>();
        FeedbackSettings settings = new FeedbackSettings(true, true, true, true,
                FeedbackSettings.SIZE_STANDARD, FeedbackSettings.POSITION_BOTTOM,
                FeedbackSettings.DURATION_STANDARD);
        final FeedbackController controller = new FeedbackController(7L,
                () -> scheduler.now, scheduler, () -> settings, renders::add);

        RenderState latest() {
            return renders.get(renders.size() - 1);
        }
    }

    @Test public void phasesNeverRegressAndLateProgressCannotReplaceAFinalAnswer() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emit(1L, FeedbackEvent.Type.WAKING, "");
        harness.controller.emit(1L, FeedbackEvent.Type.READY, "");
        harness.controller.emit(1L, FeedbackEvent.Type.LISTENING, "");
        harness.controller.emit(1L, FeedbackEvent.Type.READY, "");
        assertEquals("正在听", harness.latest().primary);
        harness.controller.emit(1L, FeedbackEvent.Type.PROCESSING, "");
        harness.scheduler.advance(399L);
        assertEquals("正在听", harness.latest().primary);
        harness.scheduler.advance(1L);
        assertEquals("正在处理", harness.latest().primary);
        harness.controller.emitSpeech(1L, FeedbackEvent.Type.ANSWER, "明天有小雨。", 9L);
        harness.controller.emit(1L, FeedbackEvent.Type.TASK_FINISHED, "");
        harness.controller.emit(1L, FeedbackEvent.Type.QUERY_WEATHER, "");
        assertEquals(RenderState.Mode.SUBTITLE, harness.latest().mode);
        assertEquals("明天有小雨。", harness.latest().primary);
        assertTrue(harness.latest().terminal);
    }

    @Test public void lateRecognizerEventsCannotMoveProcessingBackToListening() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emit(1L, FeedbackEvent.Type.WAKING, "");
        harness.controller.emit(1L, FeedbackEvent.Type.READY, "");
        harness.controller.emit(1L, FeedbackEvent.Type.LISTENING, "");
        harness.controller.emit(1L, FeedbackEvent.Type.ECHO, "明天天气怎么样");
        harness.controller.emit(1L, FeedbackEvent.Type.PROCESSING, "");
        harness.scheduler.advance(400L);
        assertEquals("正在处理", harness.latest().primary);

        harness.controller.emit(1L, FeedbackEvent.Type.READY, "");
        harness.controller.emit(1L, FeedbackEvent.Type.LISTENING, "");
        harness.controller.emit(1L, FeedbackEvent.Type.ASR_RETRY, "");
        assertEquals("正在处理", harness.latest().primary);
    }

    @Test public void repeatedScreenReviewCyclesAndLaterQueriesRemainVisible() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emit(1L, FeedbackEvent.Type.ECHO, "帮我找电视剧");
        harness.controller.emit(1L, FeedbackEvent.Type.WAIT_SCREEN, "");
        harness.controller.emit(1L, FeedbackEvent.Type.CHECK_SCREEN, "");
        harness.controller.emit(1L, FeedbackEvent.Type.WAIT_SCREEN, "");
        assertEquals("正在等待画面变化", harness.latest().primary);
        harness.controller.emit(1L, FeedbackEvent.Type.SLOW, "");
        harness.controller.emit(1L, FeedbackEvent.Type.QUERY_WEATHER, "");
        harness.scheduler.advance(150L);
        assertEquals("正在查天气", harness.latest().primary);
    }

    @Test public void newWakeRemovesOldContentAndOldCallbacksCannotReviveIt() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emitSpeech(1L, FeedbackEvent.Type.ANSWER, "旧回答", 1L);
        harness.controller.begin(2L);
        assertEquals(RenderState.Mode.NONE, harness.latest().mode);
        harness.scheduler.advance(10_000L);
        harness.controller.emit(1L, FeedbackEvent.Type.ANSWER, "迟到旧回答");
        harness.controller.emit(2L, FeedbackEvent.Type.WAKING, "");
        assertEquals("已唤醒", harness.latest().primary);
        assertEquals(2L, harness.latest().generation);
    }

    @Test public void fastTasksDoNotFlashProcessingAndTerminalStatesAreBounded() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emit(1L, FeedbackEvent.Type.PROCESSING, "");
        harness.controller.emitSpeech(1L, FeedbackEvent.Type.ANSWER, "好的", 2L);
        harness.scheduler.advance(1_000L);
        assertEquals("好的", harness.latest().primary);

        harness.controller.begin(2L);
        harness.controller.emit(2L, FeedbackEvent.Type.NATIVE_SENT, "已发送暂停指令");
        assertEquals("已发送暂停指令", harness.latest().primary);
        harness.scheduler.advance(1_499L);
        assertEquals("已发送暂停指令", harness.latest().primary);
        harness.scheduler.advance(1L);
        assertEquals(RenderState.Mode.NONE, harness.latest().mode);

        harness.controller.begin(3L);
        harness.controller.emit(3L, FeedbackEvent.Type.TIMEOUT, "");
        harness.scheduler.advance(3_999L);
        assertEquals("等待时间太长，已停止", harness.latest().primary);
        harness.scheduler.advance(1L);
        assertEquals(RenderState.Mode.NONE, harness.latest().mode);
    }

    @Test public void echoIsPrivateBoundedAndNeverSurvivesAStateChange() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emit(1L, FeedbackEvent.Type.LISTENING, "");
        harness.controller.emit(1L, FeedbackEvent.Type.ECHO,
                "明天天气怎么样".repeat(10));
        assertEquals(24, harness.latest().secondary.codePointCount(0,
                harness.latest().secondary.length()));
        harness.scheduler.advance(2_500L);
        assertEquals("", harness.latest().secondary);

        harness.controller.emit(1L, FeedbackEvent.Type.ECHO, "验证码 123456");
        assertEquals("", harness.latest().secondary);
    }

    @Test public void settingsSeparateStatusSubtitlesAndEcho() {
        Harness harness = new Harness();
        harness.settings = new FeedbackSettings(true, false, true, false,
                FeedbackSettings.SIZE_STANDARD, FeedbackSettings.POSITION_BOTTOM,
                FeedbackSettings.DURATION_STANDARD);
        harness.controller.begin(1L);
        harness.controller.emit(1L, FeedbackEvent.Type.WAKING, "");
        assertEquals(RenderState.Mode.NONE, harness.latest().mode);
        harness.controller.emitSpeech(1L, FeedbackEvent.Type.ANSWER, "答案", 1L);
        assertEquals(RenderState.Mode.SUBTITLE, harness.latest().mode);

        harness.settings = new FeedbackSettings(true, true, false, false,
                FeedbackSettings.SIZE_STANDARD, FeedbackSettings.POSITION_BOTTOM,
                FeedbackSettings.DURATION_STANDARD);
        harness.controller.begin(2L);
        harness.controller.emitSpeech(2L, FeedbackEvent.Type.ANSWER, "答案", 2L);
        assertEquals(RenderState.Mode.CAPSULE, harness.latest().mode);
        assertEquals("灵犀回答", harness.latest().primary);

        harness.settings = FeedbackSettings.defaults();
        harness.controller.begin(3L);
        harness.controller.emit(3L, FeedbackEvent.Type.WAKING, "");
        assertFalse(harness.latest().visible());
    }

    @Test public void sensitiveAnswerUsesOnlyAFixedReceipt() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emitSpeech(1L, FeedbackEvent.Type.ANSWER,
                "登录密码是 123456，地址 https://user:pass@example.org", 1L);
        assertEquals(FeedbackPrivacy.RECEIVED, harness.latest().primary);
    }

    @Test public void retryReturnsToListeningAndErrorsNeverRetainEcho() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emit(1L, FeedbackEvent.Type.LISTENING, "");
        harness.controller.emit(1L, FeedbackEvent.Type.ASR_RETRY, "");
        harness.controller.emit(1L, FeedbackEvent.Type.READY, "");
        assertEquals("我在听，您说", harness.latest().primary);
        harness.controller.emit(1L, FeedbackEvent.Type.LISTENING, "");
        assertEquals("正在听", harness.latest().primary);
        harness.controller.emit(1L, FeedbackEvent.Type.ECHO, "家庭话题");
        harness.controller.emit(1L, FeedbackEvent.Type.REJECTED, "");
        assertEquals("", harness.latest().secondary);
    }

    @Test public void instantQueryNeverFlashesAndDetachedSessionCannotReplayAnAnswer() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emit(1L, FeedbackEvent.Type.QUERY_NEWS, "");
        harness.scheduler.advance(149L);
        assertFalse(harness.latest().visible());
        harness.controller.emit(1L, FeedbackEvent.Type.QUERY_DONE, "");
        harness.scheduler.advance(1L);
        assertEquals("正在整理回答", harness.latest().primary);
        harness.controller.dismiss();
        harness.controller.emit(1L, FeedbackEvent.Type.ANSWER, "迟到的回答");
        assertFalse(harness.controller.currentState().visible());
    }

    @Test public void dismissalClearsVisibleQueryAndRejectsLateResults() {
        Harness harness = new Harness();
        harness.controller.begin(2L);
        harness.controller.emit(2L, FeedbackEvent.Type.QUERY_WEATHER, "");
        harness.scheduler.advance(150L);
        assertEquals("正在查天气", harness.latest().primary);
        harness.controller.emit(2L, FeedbackEvent.Type.DISMISS, "");
        assertFalse(harness.controller.isActive(2L));
        harness.controller.emit(2L, FeedbackEvent.Type.QUERY_DONE, "");
        harness.controller.emit(2L, FeedbackEvent.Type.ANSWER, "迟到的回答");
        assertFalse(harness.latest().visible());
        harness.controller.begin(3L);
        harness.controller.emit(3L, FeedbackEvent.Type.READY, "");
        harness.controller.emit(2L, FeedbackEvent.Type.DISMISS, "");
        assertEquals("我在听，您说", harness.latest().primary);
    }

    @Test public void noPageCallbackStillClearsAnswerAtMaximumLifetime() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emit(1L, FeedbackEvent.Type.ANSWER, "不能常驻");
        harness.scheduler.advance(SubtitlePolicy.MAX_TOTAL_MS);
        assertFalse(harness.latest().visible());
        harness.controller.emit(1L, FeedbackEvent.Type.ANSWER, "不应复活");
        assertFalse(harness.latest().visible());
    }

    @Test public void unfinishedWeatherCardAndStatusOnlyAnswerAreBounded() {
        Harness harness = new Harness();
        harness.controller.begin(1L);
        harness.controller.emitWeather(1L, new FeedbackEvent.WeatherCard(
                "明天", "测试市", "小雨", true, "8", "15", 80));
        assertEquals(RenderState.Mode.CARD, harness.latest().mode);
        harness.controller.emit(1L, FeedbackEvent.Type.TASK_FINISHED, "");
        harness.scheduler.advance(3_999L);
        assertEquals(RenderState.Mode.CARD, harness.latest().mode);
        harness.scheduler.advance(1L);
        assertEquals(RenderState.Mode.NONE, harness.latest().mode);

        harness.settings = new FeedbackSettings(true, true, false, false,
                FeedbackSettings.SIZE_STANDARD, FeedbackSettings.POSITION_BOTTOM,
                FeedbackSettings.DURATION_STANDARD);
        harness.controller.begin(2L);
        harness.controller.emitSpeech(2L, FeedbackEvent.Type.ANSWER, "答案", 2L);
        assertEquals(RenderState.Mode.CAPSULE, harness.latest().mode);
        harness.scheduler.advance(4_000L);
        assertEquals(RenderState.Mode.NONE, harness.latest().mode);
    }
}
