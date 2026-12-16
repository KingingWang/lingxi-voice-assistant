package app.lingxi.assistant.info;

import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public final class LocationResolverTest {
    @Test public void parsesAndRoundsCredentialFreeIpLocations() throws Exception {
        LocationResolver.GeoPoint ipWho = LocationResolver.parseIpWho(
                "{\"success\":true,\"city\":\"测试市\",\"latitude\":12.345679,"
                        + "\"longitude\":23.456789}");
        assertEquals("测试市", ipWho.city);
        assertEquals(12.35, ipWho.latitude, 0.001);
        assertEquals(23.46, ipWho.longitude, 0.001);

        LocationResolver.GeoPoint geoJs = LocationResolver.parseGeoJs(
                "{\"city\":\"测试市\",\"latitude\":\"12.3457\",\"longitude\":\"23.4567\"}");
        assertEquals("测试市", geoJs.city);
        assertEquals(12.35, geoJs.latitude, 0.001);
    }

    @Test public void prefersFreshSystemLocationAndCachesIt() throws Exception {
        FakeTextFetcher fetcher = new FakeTextFetcher();
        AtomicLong now = new AtomicLong(1_000L);
        LocationResolver resolver = new LocationResolver(fetcher,
                () -> new LocationResolver.GeoPoint("当前位置", 12.345679, 23.456789),
                now::get);
        LocationResolver.GeoPoint point = resolver.resolve(null, 5_000L);
        assertEquals(12.35, point.latitude, 0.001);
        assertEquals(0, fetcher.requests.size());
        now.addAndGet(LocationResolver.CACHE_MS - 1);
        assertEquals(point, resolver.resolve(null, 5_000L));
        assertEquals(0, fetcher.requests.size());
    }

    @Test public void fallsBackAcrossIpProvidersAndCachesTheResult() throws Exception {
        FakeTextFetcher fetcher = new FakeTextFetcher();
        fetcher.failures.add("ipwho.is");
        fetcher.responses.put("geojs.io",
                "{\"city\":\"测试市\",\"latitude\":\"12.3457\",\"longitude\":\"23.4567\"}");
        AtomicLong now = new AtomicLong(1_000L);
        LocationResolver resolver = new LocationResolver(fetcher, () -> null, now::get);
        assertEquals("测试市", resolver.resolve(null, 5_000L).city);
        assertEquals(2, fetcher.requests.size());
        resolver.resolve(null, 5_000L);
        assertEquals(2, fetcher.requests.size());
    }

    @Test public void rejectsInvalidProviderPayloads() {
        assertThrows(IOException.class, () -> LocationResolver.parseIpWho(
                "{\"success\":false,\"message\":\"rate limited\"}"));
        assertThrows(IOException.class, () -> LocationResolver.parseGeoJs(
                "{\"city\":\"测试市\",\"latitude\":\"north\",\"longitude\":\"23\"}"));
    }
}
