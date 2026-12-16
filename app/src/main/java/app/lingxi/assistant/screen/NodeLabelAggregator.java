package app.lingxi.assistant.screen;

import java.util.ArrayList;
import java.util.List;

/**
 * Bounded label aggregation for clickable containers whose visible text lives on descendants.
 *
 * <p>The same accumulator is used while scanning and while re-resolving a node before a tap,
 * so a parent offered as "河南坠子" is matched by the exact same effective label later. It
 * never holds screen pixels and never grows beyond the fixed caps below.
 */
final class NodeLabelAggregator {
    private static final int MAX_TEXT_LABELS = 4;
    private static final int MAX_DESCRIPTION_LABELS = 2;
    private static final int MAX_TEXT_CHARS = 80;
    private static final int MAX_DESCRIPTION_CHARS = 60;
    private static final int MAX_LABEL_CHARS = 20;

    private final List<String> texts = new ArrayList<>();
    private final List<String> descriptions = new ArrayList<>();
    private int textChars;
    private int descriptionChars;

    static NodeLabelAggregator fromOwn(String text, String description) {
        NodeLabelAggregator labels = new NodeLabelAggregator();
        labels.add(text, description);
        return labels;
    }

    void add(String text, String description) {
        addOne(texts, text, MAX_TEXT_LABELS, MAX_TEXT_CHARS, true);
        addOne(descriptions, description, MAX_DESCRIPTION_LABELS, MAX_DESCRIPTION_CHARS, false);
    }

    void addAll(NodeLabelAggregator other) {
        for (String value : other.texts) {
            addOne(texts, value, MAX_TEXT_LABELS, MAX_TEXT_CHARS, true);
        }
        for (String value : other.descriptions) {
            addOne(descriptions, value, MAX_DESCRIPTION_LABELS, MAX_DESCRIPTION_CHARS, false);
        }
    }

    String text() {
        return join(texts);
    }

    String description() {
        return join(descriptions);
    }

    /** True when the live node's own label can be the prefix of the scanned effective label. */
    static boolean canExtend(String own, String effective) {
        return own.isEmpty() || effective.startsWith(own);
    }

    private void addOne(List<String> values, String value, int maxValues, int maxChars,
                        boolean text) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty() || values.size() >= maxValues || values.contains(normalized)) {
            return;
        }
        if (normalized.length() > MAX_LABEL_CHARS) {
            normalized = normalized.substring(0, MAX_LABEL_CHARS);
        }
        int used = text ? textChars : descriptionChars;
        int remaining = maxChars - used;
        if (remaining <= 0) return;
        if (normalized.length() > remaining) {
            normalized = normalized.substring(0, remaining);
        }
        values.add(normalized);
        if (text) textChars += normalized.length();
        else descriptionChars += normalized.length();
    }

    private static String join(List<String> values) {
        if (values.isEmpty()) return "";
        StringBuilder joined = new StringBuilder();
        for (String value : values) {
            if (joined.length() > 0) joined.append(' ');
            joined.append(value);
        }
        return joined.toString();
    }
}
