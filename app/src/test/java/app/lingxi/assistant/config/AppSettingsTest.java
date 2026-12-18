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

    @Test public void registeredSkillsDefaultOnWhileScreenConsentStaysOff() {
        AppSettings.Snapshot fresh = new AppSettings.Snapshot(Json.obj());
        assertTrue(fresh.skillEnabled("video"));
        assertTrue(fresh.skillEnabled("opera"));
        assertTrue(fresh.skillEnabled("video.play"));
        assertTrue(fresh.skillEnabled("any.future"));
        assertFalse(fresh.screenEnabled);
    }

    @Test public void legacySkillKeysRemainValidAndIndependent() {
        AppSettings.Snapshot videoOff = new AppSettings.Snapshot(Json.obj("skill_video_enabled", false));
        assertFalse(videoOff.skillEnabled("video"));
        assertFalse(videoOff.skillEnabled("video.play"));
        assertTrue(videoOff.skillEnabled("opera"));
        AppSettings.Snapshot operaOff = new AppSettings.Snapshot(Json.obj("skill_opera_enabled", false));
        assertTrue(operaOff.skillEnabled("video"));
        assertFalse(operaOff.skillEnabled("opera"));
        assertFalse(operaOff.skillEnabled("opera.play"));
        AppSettings.Snapshot bothOff = new AppSettings.Snapshot(
                Json.obj("skill_video_enabled", false, "skill_opera_enabled", false));
        assertFalse(bothOff.skillEnabled("video"));
        assertFalse(bothOff.skillEnabled("opera"));
    }

    @Test public void generalSkillIdFormatIsParsedNotHardcoded() {
        AppSettings.Snapshot musicOff = new AppSettings.Snapshot(Json.obj("skill_music_enabled", false));
        assertFalse(musicOff.skillEnabled("music"));
        assertFalse(musicOff.skillEnabled("music.play"));
        assertTrue(musicOff.skillEnabled("video"));
        assertEquals("video", AppSettings.skillId("video.play"));
        assertEquals("opera", AppSettings.skillId("opera"));
    }

    @Test public void liveSkillToggleChangeInvalidatesRunningTask() {
        AppSettings.Snapshot owner = new AppSettings.Snapshot(Json.obj());
        assertTrue(AppSettings.skillsUnchanged(owner, new AppSettings.Snapshot(Json.obj())));
        assertFalse(AppSettings.skillsUnchanged(owner,
                new AppSettings.Snapshot(Json.obj("skill_video_enabled", false))));
        assertFalse(AppSettings.skillsUnchanged(owner,
                new AppSettings.Snapshot(Json.obj("skill_opera_enabled", false))));
        assertFalse(AppSettings.skillsUnchanged(owner,
                new AppSettings.Snapshot(Json.obj("skill_music_enabled", false))));
        AppSettings.Snapshot bothOff = new AppSettings.Snapshot(
                Json.obj("skill_video_enabled", false, "skill_opera_enabled", false));
        assertTrue(AppSettings.skillsUnchanged(bothOff, new AppSettings.Snapshot(
                Json.obj("skill_video_enabled", false, "skill_opera_enabled", false))));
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
