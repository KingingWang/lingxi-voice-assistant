package app.lingxi.assistant.info;

import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class WeatherServiceTest {
    private static final String OPEN_METEO = "{\"current\":{\"temperature_2m\":2.2,"
            + "\"apparent_temperature\":-0.1,\"relative_humidity_2m\":94},"
            + "\"daily\":{\"weather_code\":[1,3,61],\"temperature_2m_max\":[8.5,9,7],"
            + "\"temperature_2m_min\":[1.6,1,2],"
            + "\"precipitation_probability_max\":[20,30,80]}}";

    @Test public void formatsOpenMeteoAsShortChineseText() throws Exception {
        String text = WeatherService.parseOpenMeteo(OPEN_METEO, "测试市", 0);
        assertEquals("测试市今天大部晴朗，最高8.5℃，最低1.6℃，降水概率20%，当前2.2℃，"
                + "体感-0.1℃，湿度94%。", text);
        assertEquals("测试市明天阴，最高9℃，最低1℃，降水概率30%。",
                WeatherService.parseOpenMeteo(OPEN_METEO, "测试市", 1));
    }

    @Test public void cachesSuccessfulQueriesForFifteenMinutes() throws Exception {
        FakeTextFetcher fetcher = new FakeTextFetcher();
        fetcher.responses.put("api.open-meteo.com", OPEN_METEO);
        AtomicLong now = new AtomicLong(1_000L);
        WeatherService service = new WeatherService(fetcher, now::get);
        LocationResolver.GeoPoint point = new LocationResolver.GeoPoint("测试市", 12.35, 23.46);
        assertTrue(service.query(point, "today", null, 5_000L).contains("测试市今天"));
        assertEquals("open-meteo", service.lastSource());
        now.addAndGet(WeatherService.CACHE_MS - 1);
        service.query(point, "today", null, 5_000L);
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
        assertEquals("测试市今天晴，最高9℃，最低1℃，当前2℃，体感0℃，湿度94%。",
                service.query(point, "today", null, 5_000L));
        assertEquals("wttr-coordinates", service.lastSource());
        assertEquals("测试市明天阴，最高8℃，最低2℃。",
                service.query(null, "tomorrow", null, 5_000L));
        assertEquals("wttr-ip", service.lastSource());
    }

    @Test public void malformedWeatherResponsesFail() {
        WeatherService service = new WeatherService(new FakeTextFetcher(), () -> 1_000L);
        assertThrows(IOException.class, () -> WeatherService.parseOpenMeteo("{}", "测试市", 0));
        assertThrows(IOException.class, () -> WeatherService.parseWttr("{}", "测试市", 0));
    }
}
