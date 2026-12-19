package app.lingxi.assistant.assistant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Splits model deltas into short spoken units without exposing incomplete markdown as audio. */
final class SpeechTextSegmenter {
    private static final int HARD_FLUSH_CHARS = 48;
    private static final int SOFT_FLUSH_MIN_CHARS = 16;
    private static final int MAX_SPEECH_CHARS = 240;

    private final StringBuilder pending = new StringBuilder();
    private final StringBuilder emitted = new StringBuilder();
    private boolean overflow;

    List<String> append(String delta) {
        if (overflow || delta == null || delta.isEmpty()) return Collections.emptyList();
        pending.append(delta);
        if (ExecutionPolicy.containsImageData(pending.toString())) {
            overflow = true;
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        int boundary;
        while (!overflow && (boundary = boundary(pending)) > 0) {
            String raw = pending.substring(0, boundary);
            pending.delete(0, boundary);
            String spoken = ExecutionPolicy.speech(raw);
            if (spoken.isEmpty()) continue;
            if (emitted.length() + spoken.length() > MAX_SPEECH_CHARS) {
                overflow = true;
                break;
            }
            emitted.append(spoken);
            result.add(spoken);
        }
        return result;
    }

    String emittedText() {
        return emitted.toString();
    }

    boolean overflowed() {
        return overflow;
    }

    private static int boundary(CharSequence text) {
        for (int i = 0; i < text.length(); i++) {
            char value = text.charAt(i);
            if (isHardBoundary(value)) return i + 1;
            if (i + 1 >= SOFT_FLUSH_MIN_CHARS && isSoftBoundary(value)) return i + 1;
            if (i + 1 >= HARD_FLUSH_CHARS) return safeSplit(text, i + 1);
        }
        return -1;
    }

    private static int safeSplit(CharSequence text, int end) {
        if (end > 0 && end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))
                && Character.isLowSurrogate(text.charAt(end))) {
            return end - 1;
        }
        return end;
    }

    private static boolean isHardBoundary(char value) {
        return value == '\n' || value == '。' || value == '！' || value == '？'
                || value == '!' || value == '?' || value == '；' || value == ';';
    }

    private static boolean isSoftBoundary(char value) {
        return value == '，' || value == ',' || value == '、' || value == '：' || value == ':';
    }
}
