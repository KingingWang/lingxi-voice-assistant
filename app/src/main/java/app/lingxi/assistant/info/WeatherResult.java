package app.lingxi.assistant.info;

import java.util.Locale;

/**
 * Immutable facts for exactly one weather query.
 *
 * <p>The same instance feeds the model/tool text and the family-facing card, so the two can
 * never disagree. Fields come straight from the provider JSON: the formatted Chinese text is
 * never parsed back for numbers. Every display field is optional and validated here; a field
 * that is missing or impossible is dropped instead of shown wrong. No coordinate, IP address
 * or detailed address is ever retained: only an optional coarse city name.
 */
public final class WeatherResult {
    /** Requested day, matching the index used for the provider's daily arrays. */
    public static final int TODAY = 0;
    public static final int TOMORROW = 1;
    public static final int DAY_AFTER_TOMORROW = 2;

    private static final String[] DAY_LABELS = {"今天", "明天", "后天"};
    private static final int MAX_CITY_CHARS = 40;
    private static final int MAX_CONDITION_CHARS = 20;
    /** Sanity range for a Celsius forecast; anything outside is provider noise. */
    private static final double MIN_CELSIUS = -90d;
    private static final double MAX_CELSIUS = 60d;

    private final String text;
    private final int dayIndex;
    private final String city;
    private final String condition;
    private final boolean hasTemperature;
    private final double lowCelsius;
    private final double highCelsius;
    private final boolean hasPrecipitation;
    private final int precipitationPercent;
    private final long dataTimeMs;
    private final String source;

    private WeatherResult(String text, int dayIndex, String city, String condition,
                          boolean hasTemperature, double lowCelsius, double highCelsius,
                          boolean hasPrecipitation, int precipitationPercent,
                          long dataTimeMs, String source) {
        this.text = text;
        this.dayIndex = dayIndex;
        this.city = city;
        this.condition = condition;
        this.hasTemperature = hasTemperature;
        this.lowCelsius = lowCelsius;
        this.highCelsius = highCelsius;
        this.hasPrecipitation = hasPrecipitation;
        this.precipitationPercent = precipitationPercent;
        this.dataTimeMs = dataTimeMs;
        this.source = source;
    }

    /**
     * Builds one result from raw provider values. {@code null} means "the provider did not
     * return this field"; invalid values are dropped the same way, so a card never shows a
     * temperature range that is inverted or a probability outside 0-100.
     */
    static WeatherResult create(String currentDetails, int dayIndex, String city, String condition,
                                Double lowCelsius, Double highCelsius, Double precipitation,
                                long dataTimeMs, String source) {
        if (dayIndex < TODAY || dayIndex > DAY_AFTER_TOMORROW) {
            throw new IllegalArgumentException("day index out of range: " + dayIndex);
        }
        boolean temperature = lowCelsius != null && highCelsius != null
                && Double.isFinite(lowCelsius) && Double.isFinite(highCelsius)
                && lowCelsius >= MIN_CELSIUS && highCelsius <= MAX_CELSIUS
                && lowCelsius <= highCelsius;
        boolean rain = precipitation != null && Double.isFinite(precipitation)
                && precipitation >= 0d && precipitation <= 100d;
        String place = displayCity(city);
        String description = displayCondition(condition);
        StringBuilder text = new StringBuilder(place.isEmpty() ? "当前位置" : place)
                .append(DAY_LABELS[dayIndex]).append(description);
        if (temperature) {
            text.append("，最高").append(formatTemperature(highCelsius))
                    .append("℃，最低").append(formatTemperature(lowCelsius)).append('℃');
        }
        if (rain) text.append("，降水概率").append(Math.round(precipitation)).append('%');
        text.append(currentDetails).append('。');
        return new WeatherResult(text.toString(), dayIndex, place, description, temperature,
                temperature ? lowCelsius : Double.NaN, temperature ? highCelsius : Double.NaN,
                rain, rain ? (int) Math.round(precipitation) : 0, dataTimeMs,
                source == null ? "" : source);
    }

    /** Text and card share the same validated forecast fields. */
    public String text() {
        return text;
    }

    public int dayIndex() {
        return dayIndex;
    }

    /** 今天 / 明天 / 后天, derived from the requested day rather than provider text. */
    public String dayLabel() {
        return DAY_LABELS[dayIndex];
    }

    /** Coarse city name, or {@code ""} when the location is uncertain. */
    public String city() {
        return city;
    }

    public String condition() {
        return condition;
    }

    public boolean hasTemperature() {
        return hasTemperature;
    }

    /** Valid only when {@link #hasTemperature()} is true. */
    public double lowCelsius() {
        return lowCelsius;
    }

    /** Valid only when {@link #hasTemperature()} is true. */
    public double highCelsius() {
        return highCelsius;
    }

    public boolean hasPrecipitation() {
        return hasPrecipitation;
    }

    /** Valid only when {@link #hasPrecipitation()} is true; {@code 0} means no rain expected. */
    public int precipitationPercent() {
        return precipitationPercent;
    }

    /** Wall-clock milliseconds of the query that produced this data. */
    public long dataTimeMs() {
        return dataTimeMs;
    }

    public String source() {
        return source;
    }

    /** Copy with the resolved provider label; display fields and text stay identical. */
    WeatherResult withSource(String value) {
        return new WeatherResult(text, dayIndex, city, condition, hasTemperature,
                lowCelsius, highCelsius, hasPrecipitation, precipitationPercent,
                dataTimeMs, value == null ? "" : value);
    }

    /** Signed, unit-less Celsius used by both the card and the spoken text. */
    public String lowText() {
        return formatTemperature(lowCelsius);
    }

    /** Signed, unit-less Celsius used by both the card and the spoken text. */
    public String highText() {
        return formatTemperature(highCelsius);
    }

    /** Shared by the tool text and the card so the two always render a value identically. */
    static String formatTemperature(double value) {
        return Math.abs(value - Math.rint(value)) < 0.05
                ? Long.toString(Math.round(value))
                : String.format(Locale.US, "%.1f", value);
    }

    private static String displayCity(String value) {
        // A provider sometimes echoes coordinates or an IP instead of a place name.
        if (value == null || !value.matches("[\\p{L}\\p{M} .·'’\\-]+")) {
            return "";
        }
        return clean(value, MAX_CITY_CHARS);
    }

    private static String displayCondition(String value) {
        return clean(value, MAX_CONDITION_CHARS);
    }

    private static String clean(String value, int maxChars) {
        if (value == null) return "";
        String cleaned = value.replaceAll("[\\p{Cntrl}]+", " ").replaceAll("\\s+", " ").trim();
        int length = cleaned.codePointCount(0, cleaned.length());
        return length <= maxChars ? cleaned
                : cleaned.substring(0, cleaned.offsetByCodePoints(0, maxChars));
    }
}
