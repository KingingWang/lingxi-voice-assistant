package app.lingxi.assistant.info;

import android.content.Context;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import app.lingxi.assistant.llm.CancelToken;

/** Facade used by the assistant tools; all caches stay in process memory only. */
public final class InformationServices {
    private static final long LOCATION_TIMEOUT_MS = 5_000L;

    private final LocationResolver locations;
    private final WeatherService weather;
    private final NewsService news;

    public InformationServices(Context context) {
        this(new HttpsTextFetcher(), context, System::currentTimeMillis);
    }

    private InformationServices(TextFetcher fetcher, Context context,
                                java.util.function.LongSupplier clock) {
        this(fetcher, LocationResolver.create(context, fetcher), clock);
    }

    InformationServices(TextFetcher fetcher, LocationResolver locations,
                        java.util.function.LongSupplier clock) {
        this.locations = locations;
        this.weather = new WeatherService(fetcher, clock);
        this.news = new NewsService(fetcher, clock);
    }

    public WeatherResult weatherResult(String day, CancelToken token, long timeoutMs)
            throws IOException {
        long deadline = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
        LocationResolver.GeoPoint point = null;
        try {
            point = locations.resolve(token, Math.min(LOCATION_TIMEOUT_MS, remaining(deadline)));
        } catch (IOException locationFailure) {
            if (token != null) token.check();
            // wttr.in can infer a coarse location from the caller IP when no point is known.
        }
        return weather.query(point, day, token, remaining(deadline));
    }

    /** Text adapter for the model tool; the card reads {@link #weatherResult} directly. */
    public String weather(String day, CancelToken token, long timeoutMs) throws IOException {
        return weatherResult(day, token, timeoutMs).text();
    }

    public String news(String category, CancelToken token, long timeoutMs) throws IOException {
        return news.query(category, token, Math.max(1L, timeoutMs));
    }

    public String lastWeatherSource() {
        return weather.lastSource();
    }

    private static long remaining(long deadline) {
        return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
    }
}
