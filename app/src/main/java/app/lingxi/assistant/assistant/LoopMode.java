package app.lingxi.assistant.assistant;

/** Engine diagnostics only. Manuals are available independently of the feedback mode. */
enum LoopMode {
    BASELINE, SHADOW, GUARDED;

    static LoopMode parse(String value) {
        if (value == null) return BASELINE;
        try {
            return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return BASELINE;
        }
    }

    boolean observes() {
        return this != BASELINE;
    }

    boolean guardsActions() {
        return this == GUARDED;
    }
}
