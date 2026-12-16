package app.lingxi.assistant.assistant;

/** Compile-time rollout level. A new level is selected only when a new task starts. */
enum LoopMode {
    BASELINE, SHADOW, GUARDED, VIDEO;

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
        return this == GUARDED || this == VIDEO;
    }

    boolean offersVideoGoal() {
        return this == VIDEO;
    }
}
