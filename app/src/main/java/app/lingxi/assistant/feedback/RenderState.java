package app.lingxi.assistant.feedback;

/** One latest desired visual. No task, image, node tree or tool payload is retained. */
public final class RenderState {
    public enum Mode { NONE, CAPSULE, SUBTITLE, CARD }

    public static final RenderState NONE = new RenderState(Mode.NONE, "", "", null,
            -1L, 0L, 0L, false);

    public final Mode mode;
    public final String primary;
    public final String secondary;
    public final FeedbackEvent.WeatherCard weather;
    public final long generation;
    public final long revision;
    public final long speechId;
    public final boolean terminal;

    public RenderState(Mode mode, String primary, String secondary,
                       FeedbackEvent.WeatherCard weather, long generation, long revision,
                       long speechId, boolean terminal) {
        this.mode = mode;
        this.primary = primary == null ? "" : primary;
        this.secondary = secondary == null ? "" : secondary;
        this.weather = weather;
        this.generation = generation;
        this.revision = revision;
        this.speechId = speechId;
        this.terminal = terminal;
    }

    public boolean visible() {
        return mode != Mode.NONE;
    }
}
