package app.lingxi.assistant.info;

import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class WeatherServiceTest {
    private static final String OPEN_METEO = "{\"current\":{\"temperature_2m\":2.2,"
            + "\"apparent_temperature\":-0.1,\"relative_humidity_2m\":94},"
            + "\"daily\":{\"weather_code\":[1,3,61],\"temperature_2m_max\":[8.5,9,7],"
            + "\"temperature_2m_min\":[1.6,1,2],"
            + "\"precipitation_probability_max\":[20,30,80]}}";

    @Test public void formatsOpenMeteoAsShortChineseText() throws Exception {
        WeatherResult today = WeatherService.parseOpenMeteo(OPEN_METEO, "测试市", 0);
        assertEquals("测试市今天大部晴朗，最高8.5℃，最低1.6℃，降水概率20%，当前2.2℃，"
                + "体感-0.1℃，湿度94%。", today.text());
        assertEquals("今天", today.dayLabel());
        assertEquals("测试市", today.city());
        assertEquals("大部晴朗", today.condition());
        assertTrue(today.hasTemperature());
        assertEquals(1.6d, today.lowCelsius(), 0.0001d);
        assertEquals(8.5d, today.highCelsius(), 0.0001d);
        assertTrue(today.hasPrecipitation());
        assertEquals(20, today.precipitationPercent());

        WeatherResult tomorrow = WeatherService.parseOpenMeteo(OPEN_METEO, "测试市", 1);
        assertEquals("测试市明天阴，最高9℃，最低1℃，降水概率30%。", tomorrow.text());
        assertEquals("明天", tomorrow.dayLabel());
        assertEquals("阴", tomorrow.condition());
    }

    @Test public void zeroProbabilitiesAreRealDataWhileMissingOnesStayAbsent() throws Exception {
        String body = "{\"daily\":{\"weather_code\":[61],\"temperature_2m_max\":[7],"
                + "\"temperature_2m_min\":[-3],\"precipitation_probability_max\":[0]}}";
        WeatherResult zero = WeatherService.parseOpenMeteo(body, "测试市", 0);
        assertTrue(zero.hasPrecipitation());
        assertEquals(0, zero.precipitationPercent());
        assertTrue(zero.text().contains("降水概率0%"));
        assertEquals("-3", zero.lowText());

        WeatherResult missing = WeatherService.parseOpenMeteo(
                "{\"daily\":{\"weather_code\":[0],\"temperature_2m_max\":[5],"
                        + "\"temperature_2m_min\":[1]}}", "测试市", 0);
        assertFalse(missing.hasPrecipitation());
        assertFalse(missing.text().contains("降水概率"));
    }

    @Test public void invalidOrDangerousDisplayFieldsAreDroppedWithoutInventingData() throws Exception {
        // Invalid fields must not leak through the spoken/text fallback either.
        WeatherResult inverted = WeatherService.parseOpenMeteo(
                "{\"daily\":{\"weather_code\":[0],\"temperature_2m_max\":[-5],"
                        + "\"temperature_2m_min\":[3],\"precipitation_probability_max\":[140]}}",
                "测试市", 0);
        assertFalse(inverted.hasTemperature());
        assertFalse(inverted.hasPrecipitation());
        assertEquals("测试市今天晴。", inverted.text());

        // A city that is really an IP address or a coordinate pair is not a place name.
        WeatherResult geo = WeatherService.parseOpenMeteo(bodyWithNoCity(), "12.34, 56.78", 0);
        assertEquals("", geo.city());
        assertFalse(geo.text().contains("12.34"));
        WeatherResult ip = WeatherService.parseOpenMeteo(bodyWithNoCity(), "203.0.113.7", 0);
        assertEquals("", ip.city());
        assertFalse(ip.text().contains("203.0.113.7"));
        WeatherResult noCity = WeatherService.parseOpenMeteo(bodyWithNoCity(), null, 0);
        assertEquals("", noCity.city());
    }

    @Test public void missingTemperaturesDoNotEraseOtherValidFieldsOrBecomeZero() throws Exception {
        WeatherResult result = WeatherService.parseOpenMeteo(
                "{\"daily\":{\"weather_code\":[61],\"temperature_2m_max\":[null],"
                        + "\"temperature_2m_min\":[-3],\"precipitation_probability_max\":[0]}}",
                "测试市", 0);
        assertFalse(result.hasTemperature());
        assertEquals("测试市今天有小雨，降水概率0%。", result.text());
    }

    private static String bodyWithNoCity() {
        return "{\"daily\":{\"weather_code\":[0],\"temperature_2m_max\":[5],"
                + "\"temperature_2m_min\":[1]}}";
    }

    @Test public void cachesSuccessfulQueriesForFifteenMinutes() throws Exception {
        FakeTextFetcher fetcher = new FakeTextFetcher();
        fetcher.responses.put("api.open-meteo.com", OPEN_METEO);
        AtomicLong now = new AtomicLong(1_000L);
        WeatherService service = new WeatherService(fetcher, now::get);
        LocationResolver.GeoPoint point = new LocationResolver.GeoPoint("测试市", 12.35, 23.46);
        WeatherResult first = service.query(point, "today", null, 5_000L);
        assertTrue(first.text().contains("测试市今天"));
        assertEquals("测试市", first.city());
        assertEquals(8.5d, first.highCelsius(), 0.0001d);
        assertEquals("open-meteo", service.lastSource());
        now.addAndGet(WeatherService.CACHE_MS - 1);
        WeatherResult cached = service.query(point, "today", null, 5_000L);
        assertSame(first, cached);
        assertEquals(1, fetcher.requests.size());
        now.incrementAndGet();
        service.query(point, "today", null, 5_000L);
        assertEquals(2, fetcher.requests.size());
    }

    @Test public void fallsBackToWttrAndUsesIpLocationWhenNeeded() throws Exception {
        FakeTextFetcher fetcher = new FakeTextFetcher();
        fetcher.failures.add("api.open-meteo.com");
        fetcher.responses.put("wttr.in", "{\"nearest_area\":[{\"areaName\":[{\"value\":"
                + "\"测试市\"}]}],\"current_condition\":[{\"temp_C\":\"2\","
                + "\"FeelsLikeC\":\"0\",\"humidity\":\"94\"}],\"weather\":[{\"maxtempC\":"
                + "\"9\",\"mintempC\":\"1\",\"hourly\":[{\"weatherCode\":\"113\"}]},"
                + "{\"maxtempC\":\"8\",\"mintempC\":\"2\",\"hourly\":[{\"weatherCode\":\"119\"}]}]}");
        WeatherService service = new WeatherService(fetcher, () -> 1_000L);
        LocationResolver.GeoPoint point = new LocationResolver.GeoPoint("测试市", 12.35, 23.46);
        WeatherResult result = service.query(point, "today", null, 5_000L);
        assertEquals("测试市今天晴，最高9℃，最低1℃，当前2℃，体感0℃，湿度94%。",
                result.text());
        assertEquals("测试市", result.city());
        assertEquals("晴", result.condition());
        assertFalse("wttr does not provide a daily probability", result.hasPrecipitation());
        assertEquals("wttr-coordinates", service.lastSource());
        assertEquals("测试市明天阴，最高8℃，最低2℃。",
                service.query(null, "tomorrow", null, 5_000L).text());
        assertEquals("wttr-ip", service.lastSource());
    }

    @Test public void malformedWeatherResponsesFail() {
        WeatherService service = new WeatherService(new FakeTextFetcher(), () -> 1_000L);
        assertThrows(IOException.class, () -> WeatherService.parseOpenMeteo("{}", "测试市", 0));
        assertThrows(IOException.class, () -> WeatherService.parseWttr("{}", "测试市", 0));
    }
}
