package app.lingxi.assistant.feedback;

/** Immutable in-process event. Object.toString() is deliberately not overridden. */
public final class FeedbackEvent {
    public enum Type {
        WAKING, READY, LISTENING, ASR_RETRY, ECHO, PROCESSING,
        QUERY_WEATHER, QUERY_NEWS, QUERY_DONE, WEATHER_READY,
        NATIVE_SENT, WAIT_SCREEN, CHECK_SCREEN, SLOW,
        ANSWER, VOICE_UNAVAILABLE, REPEAT,
        NO_SPEECH, ASR_FAILED, FAILED, REJECTED, TIMEOUT, UNCONFIRMED,
        TASK_FINISHED, DISMISS
    }

    /** Display-only weather fields copied from one WeatherResult; no tool text is retained. */
    public static final class WeatherCard {
        public final String day;
        public final String city;
        public final String condition;
        public final String lowText;
        public final String highText;
        public final boolean hasTemperature;
        public final Integer precipitationPercent;

        public WeatherCard(String day, String city, String condition, boolean hasTemperature,
                           String lowText, String highText, Integer precipitationPercent) {
            this.day = safe(day);
            this.city = safe(city);
            this.condition = safe(condition);
            this.hasTemperature = hasTemperature && !safe(lowText).isEmpty()
                    && !safe(highText).isEmpty();
            this.lowText = this.hasTemperature ? safe(lowText) : "";
            this.highText = this.hasTemperature ? safe(highText) : "";
            this.precipitationPercent = precipitationPercent != null
                    && precipitationPercent >= 0 && precipitationPercent <= 100
                    ? precipitationPercent : null;
        }

        private static String safe(String value) {
            if (value == null || FeedbackPrivacy.isSensitive(value)) return "";
            return value.trim();
        }
    }

    public final long sessionId;
    public final long generation;
    public final long sequence;
    public final Type type;
    public final long occurredAtMs;
    public final String payload;
    public final WeatherCard weather;
    public final long speechId;

    FeedbackEvent(long sessionId, long generation, long sequence, Type type,
                  long occurredAtMs, String payload, WeatherCard weather, long speechId) {
        this.sessionId = sessionId;
        this.generation = generation;
        this.sequence = sequence;
        this.type = type;
        this.occurredAtMs = occurredAtMs;
        this.payload = payload == null ? "" : payload;
        this.weather = weather;
        this.speechId = speechId;
    }
}
