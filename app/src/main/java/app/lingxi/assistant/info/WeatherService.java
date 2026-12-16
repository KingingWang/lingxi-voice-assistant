package app.lingxi.assistant.info;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.util.Json;

/** Open-Meteo first, wttr.in second; results are short Chinese text cached in memory. */
public final class WeatherService {
    static final long CACHE_MS = TimeUnit.MINUTES.toMillis(15);
    private static final String OPEN_METEO = "https://api.open-meteo.com/v1/forecast";
    private static final String WTTR = "https://wttr.in/";

    private static final class Cached {
        final String text;
        final String source;
        final long expires;

        Cached(String text, String source, long expires) {
            this.text = text;
            this.source = source;
            this.expires = expires;
        }
    }

    private final TextFetcher fetcher;
    private final LongSupplier clock;
    private final Map<String, Cached> cache = new LinkedHashMap<>();
    private volatile String lastSource = "";

    WeatherService(TextFetcher fetcher, LongSupplier clock) {
        this.fetcher = fetcher;
        this.clock = clock;
    }

    public String query(LocationResolver.GeoPoint point, String day,
                        CancelToken token, long timeoutMs) throws IOException {
        int index = dayIndex(day);
        String key = (point == null ? "ip" : point.latitude + "," + point.longitude) + "|" + index;
        long now = clock.getAsLong();
        synchronized (cache) {
            Cached cached = cache.get(key);
            if (cached != null && now < cached.expires) {
                lastSource = cached.source;
                return cached.text;
            }
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
        String text;
        String source;
        if (point == null) {
            text = queryWttr(null, index, token, remaining(deadline));
            source = "wttr-ip";
        } else {
            try {
                text = queryOpenMeteo(point, index, token, remaining(deadline));
                source = "open-meteo";
            } catch (IOException openMeteoFailure) {
                if (token != null) token.check();
                text = queryWttr(point, index, token, remaining(deadline));
                source = "wttr-coordinates";
            }
        }
        lastSource = source;
        synchronized (cache) {
            cache.put(key, new Cached(text, source, clock.getAsLong() + CACHE_MS));
            if (cache.size() > 12) {
                String oldest = cache.keySet().iterator().next();
                cache.remove(oldest);
            }
        }
        return text;
    }

    String lastSource() {
        return lastSource;
    }

    private String queryOpenMeteo(LocationResolver.GeoPoint point, int index,
                                  CancelToken token, long timeoutMs) throws IOException {
        String url = OPEN_METEO + "?latitude=" + coordinate(point.latitude)
                + "&longitude=" + coordinate(point.longitude)
                + "&current=temperature_2m,apparent_temperature,relative_humidity_2m,"
                + "weather_code,wind_speed_10m"
                + "&daily=weather_code,temperature_2m_max,temperature_2m_min,"
                + "precipitation_probability_max"
                + "&timezone=auto&forecast_days=3";
        return parseOpenMeteo(fetcher.get(url, token, timeoutMs), point.city, index);
    }

    private String queryWttr(LocationResolver.GeoPoint point, int index,
                             CancelToken token, long timeoutMs) throws IOException {
        String location = point == null ? "" : coordinate(point.latitude) + ","
                + coordinate(point.longitude);
        String url = WTTR + location + "?format=j1&lang=zh";
        return parseWttr(fetcher.get(url, token, timeoutMs), point == null ? "" : point.city,
                index);
    }

    static String parseOpenMeteo(String body, String city, int index) throws IOException {
        Map<String, Object> root = object(body);
        Map<String, Object> daily = object(root.get("daily"));
        List<Object> codes = list(daily.get("weather_code"));
        List<Object> highs = list(daily.get("temperature_2m_max"));
        List<Object> lows = list(daily.get("temperature_2m_min"));
        List<Object> rain = list(daily.get("precipitation_probability_max"));
        if (index >= codes.size() || index >= highs.size() || index >= lows.size()) {
            throw new IOException("weather provider returned no forecast for the requested day");
        }
        StringBuilder text = new StringBuilder(prefix(city, index))
                .append(wmo(number(codes.get(index))))
                .append("，最高").append(temperature(number(highs.get(index))))
                .append("℃，最低").append(temperature(number(lows.get(index)))).append('℃');
        if (index < rain.size() && rain.get(index) != null) {
            text.append("，降水概率").append(integer(number(rain.get(index)))).append('%');
        }
        if (index == 0) {
            Object currentValue = root.get("current");
            if (currentValue instanceof Map) {
                Map<?, ?> current = (Map<?, ?>) currentValue;
                text.append("，当前").append(temperature(number(current.get("temperature_2m"))))
                        .append("℃，体感").append(temperature(number(
                                current.get("apparent_temperature")))).append("℃");
                Object humidity = current.get("relative_humidity_2m");
                if (humidity != null) {
                    text.append("，湿度").append(integer(number(humidity))).append('%');
                }
            }
        }
        return text.append('。').toString();
    }

    static String parseWttr(String body, String city, int index) throws IOException {
        Map<String, Object> root = object(body);
        String place = city;
        List<Object> areas = list(root.get("nearest_area"));
        if (place.isEmpty() && !areas.isEmpty()) {
            Map<?, ?> area = map(areas.get(0));
            List<Object> names = list(area.get("areaName"));
            if (!names.isEmpty()) place = string(map(names.get(0)).get("value"));
        }
        List<Object> days = list(root.get("weather"));
        if (index >= days.size()) {
            throw new IOException("weather fallback returned no forecast for the requested day");
        }
        Map<?, ?> day = map(days.get(index));
        List<Object> hourly = list(day.get("hourly"));
        Map<?, ?> noon = hourly.isEmpty() ? null : map(hourly.get(Math.min(4, hourly.size() - 1)));
        String condition = noon == null ? "天气未知" : wttrCondition(noon);
        StringBuilder text = new StringBuilder(prefix(place, index)).append(condition)
                .append("，最高").append(integer(number(day.get("maxtempC"))))
                .append("℃，最低").append(integer(number(day.get("mintempC")))).append('℃');
        if (index == 0) {
            List<Object> currentValues = list(root.get("current_condition"));
            if (!currentValues.isEmpty()) {
                Map<?, ?> current = map(currentValues.get(0));
                text.append("，当前").append(integer(number(current.get("temp_C"))))
                        .append("℃，体感").append(integer(number(current.get("FeelsLikeC"))))
                        .append("℃，湿度").append(integer(number(current.get("humidity"))))
                        .append('%');
            }
        }
        return text.append('。').toString();
    }

    private static String prefix(String city, int index) {
        String place = city == null || city.trim().isEmpty() ? "当前位置" : city.trim();
        return place + new String[]{"今天", "明天", "后天"}[index];
    }

    private static String wttrCondition(Map<?, ?> value) throws IOException {
        Object code = value.get("weatherCode");
        if (code != null) {
            String translated = wttrCode((int) Math.round(number(code)));
            if (!translated.isEmpty()) return translated;
        }
        List<Object> descriptions = list(value.get("weatherDesc"));
        if (!descriptions.isEmpty()) {
            String description = string(map(descriptions.get(0)).get("value")).trim();
            if (!description.isEmpty()) return description;
        }
        return "天气未知";
    }

    private static int dayIndex(String day) {
        if ("tomorrow".equals(day)) return 1;
        if ("day_after_tomorrow".equals(day)) return 2;
        return 0;
    }

    private static long remaining(long deadline) {
        return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
    }

    private static String coordinate(double value) {
        return String.format(Locale.US, "%.2f", value);
    }

    private static Map<String, Object> object(Object value) throws IOException {
        if (!(value instanceof Map)) throw new IOException("weather provider returned invalid JSON");
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) value;
        return map;
    }

    private static Map<String, Object> object(String body) throws IOException {
        try {
            return Json.parseObject(body);
        } catch (IllegalArgumentException error) {
            throw new IOException("weather provider returned invalid JSON", error);
        }
    }

    private static Map<?, ?> map(Object value) throws IOException {
        if (!(value instanceof Map)) throw new IOException("weather provider returned invalid JSON");
        return (Map<?, ?>) value;
    }

    private static List<Object> list(Object value) {
        if (value instanceof List) {
            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>) value;
            return list;
        }
        return java.util.Collections.emptyList();
    }

    private static String string(Object value) {
        return value instanceof String ? (String) value : "";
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
        throw new IOException("weather provider returned a missing number");
    }

    private static String temperature(double value) {
        return Math.abs(value - Math.rint(value)) < 0.05
                ? Long.toString(Math.round(value))
                : String.format(Locale.US, "%.1f", value);
    }

    private static String integer(double value) {
        return Long.toString(Math.round(value));
    }

    static String wmo(double code) {
        int value = (int) Math.round(code);
        switch (value) {
            case 0: return "晴";
            case 1: return "大部晴朗";
            case 2: return "多云";
            case 3: return "阴";
            case 45: case 48: return "有雾";
            case 51: case 53: case 55: return "有毛毛雨";
            case 56: case 57: return "有冻毛毛雨";
            case 61: return "有小雨";
            case 63: return "有中雨";
            case 65: return "有大雨";
            case 66: case 67: return "有冻雨";
            case 71: return "有小雪";
            case 73: return "有中雪";
            case 75: return "有大雪";
            case 77: return "有米雪";
            case 80: return "有阵雨";
            case 81: return "有强阵雨";
            case 82: return "有暴雨";
            case 85: return "有阵雪";
            case 86: return "有强阵雪";
            case 95: return "有雷阵雨";
            case 96: case 99: return "有雷暴并伴随冰雹";
            default: return "天气未知";
        }
    }

    private static String wttrCode(int code) {
        switch (code) {
            case 113: return "晴";
            case 116: return "多云";
            case 119: case 122: return "阴";
            case 143: case 248: case 260: return "有雾";
            case 176: case 353: return "有阵雨";
            case 179: case 323: case 326: return "有阵雪";
            case 182: case 185: case 317: case 320: case 362: case 365:
                return "有雨夹雪";
            case 200: case 386: case 389: return "有雷阵雨";
            case 227: case 230: return "有吹雪";
            case 263: case 266: return "有毛毛雨";
            case 281: case 284: return "有冻毛毛雨";
            case 293: case 296: return "有小雨";
            case 299: case 302: return "有中雨";
            case 305: case 308: return "有大雨";
            case 311: case 314: return "有冻雨";
            case 329: case 332: return "有中雪";
            case 335: case 338: return "有大雪";
            case 350: case 374: case 377: return "有冰粒";
            case 356: return "有中阵雨";
            case 359: return "有大阵雨";
            case 368: return "有小阵雪";
            case 371: return "有大阵雪";
            case 392: case 395: return "有雷雪";
            default: return "";
        }
    }
}
