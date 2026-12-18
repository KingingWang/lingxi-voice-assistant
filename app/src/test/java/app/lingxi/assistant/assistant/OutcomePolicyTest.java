package app.lingxi.assistant.assistant;

import org.junit.Test;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.assertEquals;

public final class OutcomePolicyTest {
    private static TaskSession task() {
        TaskSession task = new TaskSession(1L, new AppSettings.Snapshot(Json.obj(
                "api_base_url", "https://example.org", "api_key", "test")),
                () -> 0L, LoopMode.GUARDED);
        task.budget = new TaskBudget(0);
        return task;
    }

    @Test public void aDispatchAloneIsNeverProofOfPlayback() {
        TaskSession task = task();
        task.submitted = true;
        assertEquals("指令已发出，但没能确认结果。", OutcomePolicy.incomplete(task));
    }

    @Test public void informationCannotEraseAnEarlierSubmissionOrUnknownDispatch() {
        TaskSession task = task();
        task.submitted = true;
        task.result(TaskSession.Effect.INFO, "今天晴");
        assertEquals("今天晴；另有指令已发出，但没能确认结果。", OutcomePolicy.incomplete(task));
        task.dispatchUnknown = true;
        assertEquals("今天晴；没能确认指令是否发出。", OutcomePolicy.incomplete(task));
    }

    @Test public void memoryReceiptKeepsItsOriginalMeaning() {
        TaskSession task = task();
        task.effect = TaskSession.Effect.VERIFIED;
        assertEquals("已记住您的偏好。", OutcomePolicy.incomplete(task));
        task.submitted = true;
        assertEquals("指令已发出，但没能确认结果。", OutcomePolicy.incomplete(task));
    }
}
