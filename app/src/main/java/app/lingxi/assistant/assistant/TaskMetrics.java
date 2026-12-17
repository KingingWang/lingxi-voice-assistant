package app.lingxi.assistant.assistant;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Content-free counters for one task; production logs may include only this summary. */
final class TaskMetrics {
    int modelTurns;
    int httpAttempts;
    int finalHttpAttempts;
    int toolCount;
    boolean toolSetChanged;
    int callsRequested;
    int callsExecuted;
    int callsSkipped;
    int frameAttempts;
    int frameUploadAttempts;
    int frameUploadSuccesses;
    long frameRetryMs;
    long frameWaitMs;
    long mcpDiscoveryMs;
    long executionMs;
    long finalizationMs;
    int postDeadlineDispatches;
    int lateResultsDiscarded;
    long promptTokens;
    long cacheHit = -1L;
    long cacheMiss = -1L;
    String frameMode = "";
    String frameResult = "";
    String finishReason = "";
    private byte[] firstTools;

    void tools(byte[] serialized) {
        if (serialized == null) return;
        if (firstTools == null) {
            firstTools = serialized.clone();
            toolCount = countTools(serialized);
            return;
        }
        if (!Arrays.equals(firstTools, serialized)) toolSetChanged = true;
    }

    void usage(long prompt, long hit, long miss) {
        if (prompt > 0) promptTokens += prompt;
        if (hit >= 0) cacheHit = cacheHit < 0 ? hit : cacheHit + hit;
        if (miss >= 0) cacheMiss = cacheMiss < 0 ? miss : cacheMiss + miss;
    }

    private static int countTools(byte[] serialized) {
        int count = 0;
        String value = new String(serialized, StandardCharsets.UTF_8);
        for (int i = 0; i < value.length(); i++) {
            if (value.startsWith("{\"type\":\"function\"", i)) count++;
        }
        return count;
    }

    String summary() {
        return "modelTurns=" + modelTurns
                + "; httpAttempts=" + httpAttempts
                + "; finalHttpAttempts=" + finalHttpAttempts
                + "; toolCount=" + toolCount
                + "; toolSetChanged=" + (toolSetChanged ? 1 : 0)
                + "; callsRequested=" + callsRequested
                + "; callsExecuted=" + callsExecuted
                + "; callsSkipped=" + callsSkipped
                + "; frameMode=" + frameMode
                + "; frameAttempts=" + frameAttempts
                + "; frameUploadAttempts=" + frameUploadAttempts
                + "; frameUploadSuccesses=" + frameUploadSuccesses
                + "; frameResult=" + frameResult
                + "; frameRetryMs=" + frameRetryMs
                + "; frameWaitMs=" + frameWaitMs
                + "; mcpDiscoveryMs=" + mcpDiscoveryMs
                + "; executionMs=" + executionMs
                + "; finalizationMs=" + finalizationMs
                + "; finishReason=" + finishReason
                + "; postDeadlineDispatches=" + postDeadlineDispatches
                + "; lateResultsDiscarded=" + lateResultsDiscarded
                + "; promptTokens=" + promptTokens
                + "; cacheHit=" + cacheHit
                + "; cacheMiss=" + cacheMiss;
    }
}
