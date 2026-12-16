package app.lingxi.assistant.info;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.util.Json;

/**
 * Resolves a coarse city-level location without persisting it.
 *
 * <p>Order: fresh Android last-known location, in-process cache, then two credential-free
 * IP geolocation services. Coordinates are rounded to two decimals before they leave the app.
 */
public final class LocationResolver {
    static final long CACHE_MS = TimeUnit.HOURS.toMillis(24);
    static final long SYSTEM_MAX_AGE_MS = TimeUnit.HOURS.toMillis(24);
    private static final String IPWHO_URL = "https://ipwho.is/";
    private static final String GEOJS_URL = "https://get.geojs.io/v1/ip/geo.json";

    public interface SystemLocationSource {
        GeoPoint find();
    }

    public static final class GeoPoint {
        public final String city;
        public final double latitude;
        public final double longitude;

        GeoPoint(String city, double latitude, double longitude) {
            this.city = cleanCity(city);
            this.latitude = round(latitude);
            this.longitude = round(longitude);
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof GeoPoint)) return false;
            GeoPoint point = (GeoPoint) other;
            return Double.compare(point.latitude, latitude) == 0
                    && Double.compare(point.longitude, longitude) == 0
                    && Objects.equals(city, point.city);
        }

        @Override public int hashCode() {
            return Objects.hash(city, latitude, longitude);
        }
    }

    private final TextFetcher fetcher;
    private final SystemLocationSource system;
    private final LongSupplier clock;
    private volatile GeoPoint cached;
    private volatile long expires;

    LocationResolver(TextFetcher fetcher, SystemLocationSource system, LongSupplier clock) {
        this.fetcher = fetcher;
        this.system = system;
        this.clock = clock;
    }

    public static LocationResolver create(Context context, TextFetcher fetcher) {
        Context application = context.getApplicationContext();
        return new LocationResolver(fetcher, () -> findLastKnown(application),
                System::currentTimeMillis);
    }

    public GeoPoint resolve(CancelToken token, long timeoutMs) throws IOException {
        if (token != null) token.check();
        long now = clock.getAsLong();
        GeoPoint systemPoint = system.find();
        if (systemPoint != null) {
            remember(systemPoint, now);
            return systemPoint;
        }
        GeoPoint memory = cached;
        if (memory != null && now < expires) return memory;

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
        try {
            GeoPoint point = parseIpWho(fetcher.get(IPWHO_URL, token, remaining(deadline)));
            remember(point, clock.getAsLong());
            return point;
        } catch (IOException | IllegalArgumentException ignored) {
            if (token != null) token.check();
        }
        if (remainingOrZero(deadline) <= 0L) throw new IOException("location lookup timed out");
        try {
            GeoPoint point = parseGeoJs(fetcher.get(GEOJS_URL, token,
                    Math.max(1L, remainingOrZero(deadline))));
            remember(point, clock.getAsLong());
            return point;
        } catch (IOException | IllegalArgumentException ignored) {
            if (token != null) token.check();
        }
        throw new IOException("location lookup failed");
    }

    private void remember(GeoPoint point, long now) {
        cached = point;
        expires = now + CACHE_MS;
    }

    private static long remaining(long deadline) {
        return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
    }

    private static long remainingOrZero(long deadline) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
    }

    static GeoPoint parseIpWho(String body) throws IOException {
        Map<String, Object> root = Json.parseObject(body);
        if (Boolean.FALSE.equals(root.get("success"))) {
            throw new IOException("IP location provider rejected the request");
        }
        return point(text(root.get("city")), number(root.get("latitude")),
                number(root.get("longitude")));
    }

    static GeoPoint parseGeoJs(String body) throws IOException {
        Map<String, Object> root = Json.parseObject(body);
        return point(text(root.get("city")), number(root.get("latitude")),
                number(root.get("longitude")));
    }

    private static GeoPoint point(String city, double latitude, double longitude)
            throws IOException {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180) {
            throw new IOException("IP location provider returned invalid coordinates");
        }
        return new GeoPoint(city, latitude, longitude);
    }

    private static double number(Object value) throws IOException {
        if (value instanceof Number) return ((Number) value).doubleValue();
        if (value instanceof String) {
            try {
                return Double.parseDouble(((String) value).trim());
            } catch (NumberFormatException ignored) {
                // Fall through to the shared protocol error.
            }
        }
        throw new IOException("IP location provider returned no coordinates");
    }

    private static String text(Object value) {
        return value instanceof String ? (String) value : "";
    }

    private static String cleanCity(String value) {
        String city = value == null ? "" : value.replaceAll("[\\r\\n\\t]+", " ").trim();
        return city.length() <= 40 ? city : city.substring(0, 40);
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static GeoPoint findLastKnown(Context context) {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        LocationManager manager = (LocationManager) context.getSystemService(
                Context.LOCATION_SERVICE);
        if (manager == null) return null;
        Location newest = null;
        for (String provider : new String[]{LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER}) {
            try {
                Location location = manager.getLastKnownLocation(provider);
                if (location != null && (newest == null
                        || location.getTime() > newest.getTime())) {
                    newest = location;
                }
            } catch (SecurityException | IllegalArgumentException ignored) {
                // A provider can disappear or be unavailable on this firmware.
            }
        }
        long now = System.currentTimeMillis();
        if (newest == null || newest.getTime() <= 0L
                || now - newest.getTime() > SYSTEM_MAX_AGE_MS
                || newest.getTime() - now > TimeUnit.MINUTES.toMillis(5)) {
            return null;
        }
        return new GeoPoint("当前位置", newest.getLatitude(), newest.getLongitude());
    }
}
