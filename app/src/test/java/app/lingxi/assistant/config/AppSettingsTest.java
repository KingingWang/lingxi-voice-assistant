package app.lingxi.assistant.config;

import org.junit.Test;

import java.util.Collections;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

public class AppSettingsTest {
    @Test public void oldOnDemandConsentDoesNotAuthorizeEveryRequest() {
        assertFalse(new AppSettings.Snapshot(Json.obj()).screenEnabled);
        assertFalse(new AppSettings.Snapshot(Json.obj("screen_enabled", true)).screenEnabled);
        assertTrue(new AppSettings.Snapshot(Json.obj("screen_all_requests", true)).screenEnabled);
    }

    private static String validate(String url, String key, String mcp) {
        return AppSettings.validationError(url, key, "model", mcp, Collections.emptyMap());
    }

    @Test public void nativeOnlyIsValidButPartialOrInsecureConfigIsNot() {
        assertEquals("", validate("", "", ""));
        assertEquals("", validate("https://api.example.org/v1", "test", ""));
        assertFalse(validate("http://example.org", "test", "").isEmpty());
        assertFalse(validate("https://example.org", "", "").isEmpty());
        assertFalse(validate("https://user@example.org", "test", "").isEmpty());
        assertFalse(validate("https://example.org", "a\nb", "").isEmpty());
    }

    @Test public void validatesAllMcpEntriesAndExplicitAllowLists() {
        assertFalse(validate("", "", "[null]").isEmpty());
        assertFalse(validate("", "", "[{\"name\":\"x\",\"url\":\"https://h\"}]").isEmpty());
        assertEquals("", validate("", "", "[{\"name\":\"x\",\"url\":\"https://h\",\"allow\":[\"lookup\"]}]"));
    }

    @Test public void favoritesCannotStoreArbitraryCommands() {
        assertFalse(AppSettings.validationError("", "", "", "",
                Collections.singletonMap("客厅", "关机")).isEmpty());
        assertEquals("", AppSettings.validationError("", "", "", "",
                Collections.singletonMap("新闻台", "打开中央一台")));
    }
}
