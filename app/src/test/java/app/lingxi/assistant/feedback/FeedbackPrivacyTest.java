package app.lingxi.assistant.feedback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public final class FeedbackPrivacyTest {
    @Test public void filteringHappensBeforeEchoTruncation() {
        String value = "前面是普通文字验证码123456后面还有很长的内容".repeat(4);
        assertEquals("", FeedbackPrivacy.echo(value));
        assertTrue(FeedbackPrivacy.isSensitive(value));
    }

    @Test public void rejectsCredentialsUrlsPhonesCardsAndControlCharacters() {
        for (String value : new String[]{
                "密码是abc", "token=abc", "手机号13800138000", "银行卡6222021234567890123",
                "https://user:pass@example.org", "data:image/jpeg;base64,AAAA",
                "138 0013 8000", "１３８-００１３-８０００", "一三八零零一三八零零零",
                "API_Key: demo", "请送到测试路12号", "验 证 码", "安全\u202E文字",
                "ftp://example:demo@host", "iVBORw0KGgoAAA",
                "第一行\n第二行"}) {
            assertTrue(value, FeedbackPrivacy.isSensitive(value));
        }
        assertFalse(FeedbackPrivacy.isSensitive("明天小雨，8到15℃，降水概率80%。"));
    }

    @Test public void settingsDefaultOffAndMalformedValuesFallBack() {
        FeedbackSettings defaults = FeedbackSettings.from(new HashMap<>());
        assertFalse(defaults.enabled);
        assertTrue(defaults.status);
        assertFalse(defaults.subtitles);
        assertFalse(defaults.echo);
        assertEquals(34, defaults.subtitleSp());
        assertFalse(defaults.showsSubtitles());
        assertFalse(defaults.showsAnything());

        Map<String, Object> values = new HashMap<>();
        values.put(FeedbackSettings.KEY_ENABLED, true);
        values.put(FeedbackSettings.KEY_SIZE, "huge");
        values.put(FeedbackSettings.KEY_POSITION, "middle");
        values.put(FeedbackSettings.KEY_DURATION, "forever");
        FeedbackSettings parsed = FeedbackSettings.from(values);
        assertTrue(parsed.enabled);
        assertEquals(FeedbackSettings.SIZE_STANDARD, parsed.size);
        assertEquals(FeedbackSettings.POSITION_BOTTOM, parsed.position);
        assertEquals(FeedbackSettings.DURATION_STANDARD, parsed.duration);
    }

    @Test public void enabledSettingsShowOnlyTheStatusCapsuleByDefault() {
        Map<String, Object> values = new HashMap<>();
        values.put(FeedbackSettings.KEY_ENABLED, true);
        FeedbackSettings parsed = FeedbackSettings.from(values);

        assertTrue(parsed.showsAnything());
        assertFalse(parsed.showsSubtitles());
        assertFalse(parsed.echo);
    }

    @Test public void oldPersistedTextSettingsCanMigrateWithoutChangingOtherPreferences() {
        FeedbackSettings old = new FeedbackSettings(true, true, true, true,
                FeedbackSettings.SIZE_LARGE, FeedbackSettings.POSITION_TOP,
                FeedbackSettings.DURATION_EXTENDED);
        FeedbackSettings migrated = old.statusOnly();

        assertTrue(migrated.enabled);
        assertTrue(migrated.status);
        assertFalse(migrated.subtitles);
        assertFalse(migrated.echo);
        assertEquals(FeedbackSettings.SIZE_LARGE, migrated.size);
        assertEquals(FeedbackSettings.POSITION_TOP, migrated.position);
        assertEquals(FeedbackSettings.DURATION_EXTENDED, migrated.duration);
    }
}
