package app.lingxi.assistant.sharjeck;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class SharjeckCapabilitiesTest {
    @Test public void everySemanticCategoryIsAccountedFor() {
        Set<String> all = new HashSet<>(Arrays.asList(SharjeckCapabilities.SEMANTIC_CATEGORIES));
        assertEquals(36, SharjeckCapabilities.SEMANTIC_CATEGORIES.length);

        Set<String> dependent = new HashSet<>(Arrays.asList(SharjeckCapabilities.DEPENDENT_CATEGORIES));
        Set<String> unavailable = new HashSet<>(Arrays.asList(SharjeckCapabilities.UNAVAILABLE_CATEGORIES));
        Set<String> tryOnly = new HashSet<>(Arrays.asList(SharjeckCapabilities.TRY_ONLY_CATEGORIES));
        Set<String> internal = new HashSet<>(Arrays.asList("ALL_SCENE", "MASK", "NONE"));

        Set<String> covered = new HashSet<>();
        covered.addAll(dependent);
        covered.addAll(unavailable);
        covered.addAll(tryOnly);
        covered.addAll(internal);
        covered.addAll(Arrays.asList(
                "SETTING", "WEB", "STOCK", "WEATHER", "TRANSLATE", "CHAT", "UNIT"));

        assertEquals(all, covered);
        assertFalse("dependent and unavailable must not overlap",
                dependent.removeAll(unavailable));
    }

    @Test public void dynamicRegistrationCategoriesMatchSharjeck() {
        assertEquals(4L, SharjeckCapabilities.CATEGORY_LIVE);
        assertEquals(8L, SharjeckCapabilities.CATEGORY_VIDEO);
        assertEquals(65_536L, SharjeckCapabilities.CATEGORY_EDUCATION);
        assertEquals(64L, SharjeckCapabilities.CATEGORY_KTV);
        assertEquals(32L, SharjeckCapabilities.CATEGORY_MUSIC);
        assertEquals(1L << 30, SharjeckCapabilities.CATEGORY_TRAINING);
        assertEquals(1L << 60, SharjeckCapabilities.CATEGORY_TOP_SCENE);
        assertEquals(1L << 59, SharjeckCapabilities.CATEGORY_DEVICE_SCENE);
    }

    @Test public void intentSurfaceConstantsAreExact() {
        assertEquals("com.peasun.aispeech", SharjeckCapabilities.SHARJECK_PACKAGE);
        assertEquals("com.peasun.aispeech/.analyze.SemanticAnalyzeService",
                SharjeckCapabilities.COMPONENT_ASR_RESULT);
        assertEquals("com.peasun.aispeech/.sharjeck.SpeechSynthesizerService",
                SharjeckCapabilities.COMPONENT_SPEECH);
        assertEquals("asr.Result", SharjeckCapabilities.EXTRA_ASR_RESULT);
        assertEquals("speech_text", SharjeckCapabilities.EXTRA_SPEECH_TEXT);
        assertEquals("asr.audio.text", SharjeckCapabilities.EXTRA_SPEECH_TEXT_ALT);
        assertEquals("asr.audio.cancel.synthesizer",
                SharjeckCapabilities.EXTRA_SPEECH_CANCEL);
        assertEquals("com.peasun.aispeech.action.app.register",
                SharjeckCapabilities.ACTION_APP_REGISTER);
    }
}
