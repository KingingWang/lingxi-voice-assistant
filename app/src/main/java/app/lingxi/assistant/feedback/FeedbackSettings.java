package app.lingxi.assistant.feedback;

import java.util.Map;

/** Immutable, non-secret feedback preferences. Body text is never persisted here. */
public final class FeedbackSettings {
    public static final String KEY_ENABLED = "feedback_enabled";
    public static final String KEY_STATUS = "feedback_status";
    public static final String KEY_SUBTITLES = "feedback_subtitles";
    public static final String KEY_ECHO = "feedback_echo";
    public static final String KEY_SIZE = "feedback_size";
    public static final String KEY_POSITION = "feedback_position";
    public static final String KEY_DURATION = "feedback_duration";
    public static final String KEY_STATUS_ONLY_MIGRATION = "feedback_status_only_v1";

    public static final String SIZE_STANDARD = "standard";
    public static final String SIZE_LARGE = "large";
    public static final String SIZE_XLARGE = "xlarge";
    public static final String POSITION_BOTTOM = "bottom";
    public static final String POSITION_TOP = "top";
    public static final String DURATION_STANDARD = "standard";
    public static final String DURATION_EXTENDED = "extended";

    public final boolean enabled;
    public final boolean status;
    public final boolean subtitles;
    public final boolean echo;
    public final String size;
    public final String position;
    public final String duration;

    public FeedbackSettings(boolean enabled, boolean status, boolean subtitles, boolean echo,
                            String size, String position, String duration) {
        this.enabled = enabled;
        this.status = status;
        this.subtitles = subtitles;
        this.echo = echo;
        this.size = valid(size, SIZE_STANDARD, SIZE_LARGE, SIZE_XLARGE);
        this.position = valid(position, POSITION_BOTTOM, POSITION_TOP);
        this.duration = valid(duration, DURATION_STANDARD, DURATION_EXTENDED);
    }

    public static FeedbackSettings defaults() {
        // Subtitles and echo stay off by default: the status capsule alone gives the
        // family a visible cue, and on-demand overlay hiding no longer competes with
        // screen capture for the accessibility window.
        return new FeedbackSettings(false, true, false, false,
                SIZE_STANDARD, POSITION_BOTTOM, DURATION_STANDARD);
    }

    /** Reads only the documented preference keys; malformed values fall back conservatively. */
    public static FeedbackSettings from(Map<String, ?> values) {
        FeedbackSettings defaults = defaults();
        if (values == null) {
            return defaults;
        }
        return new FeedbackSettings(
                Boolean.TRUE.equals(values.get(KEY_ENABLED)),
                booleanValue(values.get(KEY_STATUS), defaults.status),
                booleanValue(values.get(KEY_SUBTITLES), defaults.subtitles),
                Boolean.TRUE.equals(values.get(KEY_ECHO)),
                stringValue(values.get(KEY_SIZE), defaults.size),
                stringValue(values.get(KEY_POSITION), defaults.position),
                stringValue(values.get(KEY_DURATION), defaults.duration));
    }

    public int subtitleSp() {
        if (SIZE_XLARGE.equals(size)) return 46;
        if (SIZE_LARGE.equals(size)) return 40;
        return 34;
    }

    public boolean isTop() {
        return POSITION_TOP.equals(position);
    }

    public boolean isExtended() {
        return DURATION_EXTENDED.equals(duration);
    }

    public boolean showsAnything() {
        return enabled && (status || subtitles);
    }

    public boolean showsSubtitles() {
        return enabled && subtitles;
    }

    /** One-time upgrade path for existing installs that persisted the old subtitle defaults. */
    public FeedbackSettings statusOnly() {
        return new FeedbackSettings(enabled, status, false, false, size, position, duration);
    }

    private static boolean booleanValue(Object value, boolean fallback) {
        return value instanceof Boolean ? (Boolean) value : fallback;
    }

    private static String stringValue(Object value, String fallback) {
        return value instanceof String ? (String) value : fallback;
    }

    private static String valid(String value, String... allowed) {
        if (value != null) {
            for (String candidate : allowed) {
                if (candidate.equals(value)) return candidate;
            }
        }
        return allowed[0];
    }
}
