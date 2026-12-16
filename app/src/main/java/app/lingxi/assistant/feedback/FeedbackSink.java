package app.lingxi.assistant.feedback;

/** Narrow business boundary. Implementations may drop events; they never execute actions. */
public interface FeedbackSink {
    FeedbackSink NONE = new FeedbackSink() {
        @Override public void emit(long generation, FeedbackEvent.Type type, String payload) { }
        @Override public void emitWeather(long generation, FeedbackEvent.WeatherCard card) { }
        @Override public void emitSpeech(long generation, FeedbackEvent.Type type,
                                         String payload, long speechId) { }
    };

    void emit(long generation, FeedbackEvent.Type type, String payload);

    void emitWeather(long generation, FeedbackEvent.WeatherCard card);

    void emitSpeech(long generation, FeedbackEvent.Type type, String payload, long speechId);
}
