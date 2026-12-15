package app.lingxi.assistant.sharjeck;


/**
 * Public Intent and category constants for the box's Sharjeck voice app.
 *
 * <p>The model-facing capability inventory lives in
 * {@code app/src/main/assets/prompts/sharjeck_capabilities.md}. Keeping it outside Java makes the
 * prompt directly editable without touching the integration constants.</p>
 */
public final class SharjeckCapabilities {
    private SharjeckCapabilities() {
    }

    public static final String SHARJECK_PACKAGE = "com.peasun.aispeech";

    // ---- Public Intent surface ------------------------------------------------------------
    /** Explicit component that semantically executes an ASR result. */
    public static final String COMPONENT_ASR_RESULT =
            "com.peasun.aispeech/.analyze.SemanticAnalyzeService";
    /** Explicit component that synthesizes speech. */
    public static final String COMPONENT_SPEECH =
            "com.peasun.aispeech/.sharjeck.SpeechSynthesizerService";

    /** Extra carrying the Chinese command text into semantic execution. */
    public static final String EXTRA_ASR_RESULT = "asr.Result";
    /** Extra carrying the text to speak (public broadcast form). */
    public static final String EXTRA_SPEECH_TEXT = "speech_text";
    /** Extra carrying the text to speak (SpeechSynthesizerService form). */
    public static final String EXTRA_SPEECH_TEXT_ALT = "asr.audio.text";
    /** Extra instructing SpeechSynthesizerService to stop current speech. */
    public static final String EXTRA_SPEECH_CANCEL = "asr.audio.cancel.synthesizer";

    /** Dynamic app/category registration. */
    public static final String ACTION_APP_REGISTER = "com.peasun.aispeech.action.app.register";
    /** Sharjeck asks installed apps to (re-)register after boot or upgrade. */
    public static final String ACTION_REGISTER_REQUIRE =
            "com.peasun.aispeech.action.app.register.require";

    /** Registration categories actually handled by Sharjeck 4.6.1.0. */
    public static final long CATEGORY_LIVE = 4L;
    public static final long CATEGORY_VIDEO = 8L;
    public static final long CATEGORY_EDUCATION = 65_536L;
    public static final long CATEGORY_KTV = 64L;
    public static final long CATEGORY_MUSIC = 32L;
    public static final long CATEGORY_TRAINING = 1L << 30;
    public static final long CATEGORY_TOP_SCENE = 1L << 60;
    public static final long CATEGORY_DEVICE_SCENE = 1L << 59;

    /** SemanticCategory bit names as exposed by the public API. */
    public static final String[] SEMANTIC_CATEGORIES = {
            "SETTING", "APP", "LIVE", "VIDEO", "WEB", "MUSIC", "KTV", "STOCK", "WEATHER",
            "SHOPPING", "SPORTS", "ADVERTISE", "AIHOME", "COOKBOOK", "TRANSLATE", "CHAT",
            "COMMUNICATION", "SNACKS", "TICKET", "NAVIGATION", "MEDICAL", "VIDEO_PEASUN",
            "STORY", "CORPORATE", "APP_STORE", "LIVE_PLAYBACK", "NEWS", "UNIT", "IDIOM",
            "TRAINING", "GAME", "DEVICE_SCENE", "TOP_SCENE", "ALL_SCENE", "MASK", "NONE"
    };

    /** Categories whose executor exists but which depend on an installed/authorized app. */
    public static final String[] DEPENDENT_CATEGORIES = {
            "APP", "LIVE", "VIDEO", "MUSIC", "KTV", "SHOPPING", "SPORTS", "AIHOME", "COOKBOOK",
            "TRANSLATE", "COMMUNICATION", "SNACKS", "TICKET", "NAVIGATION", "VIDEO_PEASUN",
            "STORY", "CORPORATE", "APP_STORE", "LIVE_PLAYBACK", "NEWS", "TRAINING", "GAME",
            "DEVICE_SCENE", "TOP_SCENE"
    };

    /** Categories with no stable executor in this Sharjeck build; do not promise them. */
    public static final String[] UNAVAILABLE_CATEGORIES = {"ADVERTISE", "MEDICAL"};

    /**
     * Categories whose executor exists but whose behavior depends on version/dictionary; they
     * may be attempted but the model must not promise a specific result format.
     */
    public static final String[] TRY_ONLY_CATEGORIES = {"UNIT", "IDIOM"};

}
