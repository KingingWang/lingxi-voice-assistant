package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.assertTrue;

public final class TaskMetricsTest {
    @Test public void missingCacheUsageIsNotReportedAsZero() {
        TaskMetrics metrics = new TaskMetrics();
        metrics.usage(100L, -1L, -1L);
        assertTrue(metrics.summary().contains("cacheHit=-1"));
        assertTrue(metrics.summary().contains("cacheMiss=-1"));
    }

    @Test public void explicitZeroAndLaterCacheUsageRemainDistinctFromMissing() {
        TaskMetrics metrics = new TaskMetrics();
        metrics.usage(50L, -1L, -1L);
        metrics.usage(100L, 0L, 100L);
        metrics.usage(120L, 80L, 40L);
        assertTrue(metrics.summary().contains("cacheHit=80"));
        assertTrue(metrics.summary().contains("cacheMiss=140"));
    }
}
