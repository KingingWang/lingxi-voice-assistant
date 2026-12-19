package app.lingxi.assistant.config;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import app.lingxi.assistant.feedback.FeedbackSettings;
import app.lingxi.assistant.mcp.McpConfig;
import app.lingxi.assistant.safety.CommandSafety;
import app.lingxi.assistant.util.Json;

/** Local-only application settings. Secrets are never written to logs. */
public final class AppSettings {
    public static final String DEFAULT_BASE_URL = "";
    public static final String DEFAULT_MODEL = "ds-v4f";
    public static final String DEFAULT_TTS_MODEL = "";

    private static final String PREFS = "assistant_settings";
    private static final String KEY_BASE_URL = "api_base_url";
    private static final String KEY_API_KEY = "api_key";
    private static final String KEY_MODEL = "model";
    private static final String KEY_TTS_BASE_URL = "tts_base_url";
    private static final String KEY_TTS_API_KEY = "tts_api_key";
    private static final String KEY_TTS_MODEL = "tts_model";
    private static final String KEY_MCP = "mcp_json";
    private static final String KEY_SCOPE = "memory_scope";
    // The legacy opt-in covered only selected tasks, not pre-capture and every model request.
    private static final String KEY_SCREEN = "screen_all_requests";
    private static final String KEY_FAVORITES = "favorites";
    // Manuals default on, independent of screen permission and application version.
    private static final String SKILL_PREFIX = "skill_";
    private static final String SKILL_SUFFIX = "_enabled";

    /** Capture all settings together at wake time, before any recognition/network delay. */
    public static final class Snapshot {
        public final String url, key, model, ttsUrl, ttsKey, ttsModel, mcp, scope;
        public final boolean screenEnabled;
        public final Map<String, String> favorites;
        private final Set<String> disabledSkills;

        public Snapshot(Map<String, ?> data) {
            url = value(data, KEY_BASE_URL, DEFAULT_BASE_URL);
            key = value(data, KEY_API_KEY, "");
            model = value(data, KEY_MODEL, DEFAULT_MODEL);
            ttsUrl = value(data, KEY_TTS_BASE_URL, DEFAULT_BASE_URL);
            ttsKey = value(data, KEY_TTS_API_KEY, "");
            ttsModel = value(data, KEY_TTS_MODEL, DEFAULT_TTS_MODEL);
            mcp = value(data, KEY_MCP, "");
            scope = value(data, KEY_SCOPE, "");
            screenEnabled = Boolean.TRUE.equals(data.get(KEY_SCREEN));
            Set<String> disabled = new LinkedHashSet<>();
            for (String name : data.keySet()) {
                if (name != null && name.length() > SKILL_PREFIX.length() + SKILL_SUFFIX.length()
                        && name.startsWith(SKILL_PREFIX) && name.endsWith(SKILL_SUFFIX)
                        && Boolean.FALSE.equals(data.get(name))) {
                    disabled.add(name.substring(SKILL_PREFIX.length(), name.length() - SKILL_SUFFIX.length()));
                }
            }
            disabledSkills = Collections.unmodifiableSet(disabled);
            Map<String, String> entries = new LinkedHashMap<>();
            try {
                for (Map.Entry<String, Object> item : Json.parseObject(
                        value(data, KEY_FAVORITES, "{}")).entrySet()) {
                    if (item.getValue() instanceof String) {
                        entries.put(item.getKey(), (String) item.getValue());
                    }
                }
            } catch (IllegalArgumentException ignored) {
                entries.clear();
            }
            favorites = Collections.unmodifiableMap(entries);
        }

        /** A registered skill is enabled unless the family explicitly turned it off. */
        public boolean skillEnabled(String id) {
            return !disabledSkills.contains(skillId(id));
        }

        public boolean configured() {
            return !url.isEmpty() && validationError(url, key, model, "",
                    Collections.emptyMap()).isEmpty();
        }

        /** A blank TTS address inherits the model endpoint; a blank model selects Sharjeck. */
        public String speechUrl() {
            return ttsUrl.isEmpty() ? url : ttsUrl;
        }

        /** Never forward the model credential to an explicitly different TTS endpoint. */
        public String speechKey() {
            if (!ttsKey.isEmpty()) return ttsKey;
            return ttsUrl.isEmpty() || sameBase(ttsUrl, url) ? key : "";
        }

        public boolean speechConfigured() {
            return !ttsModel.isEmpty() && secureAddress(speechUrl()) && !speechKey().isEmpty();
        }

        private static String value(Map<String, ?> data, String key, String fallback) {
            Object value = data.get(key);
            return value instanceof String ? ((String) value).trim() : fallback;
        }
    }

    private final SharedPreferences preferences;

    public AppSettings(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!preferences.getBoolean(FeedbackSettings.KEY_STATUS_ONLY_MIGRATION, false)) {
            editFeedback(getFeedbackSettings().statusOnly())
                    .putBoolean(FeedbackSettings.KEY_STATUS_ONLY_MIGRATION, true)
                    .commit();
        }
    }

    public String getBaseUrl() {
        return value(KEY_BASE_URL, DEFAULT_BASE_URL);
    }

    public String getModel() {
        return value(KEY_MODEL, DEFAULT_MODEL);
    }

    public String getTtsBaseUrl() {
        return value(KEY_TTS_BASE_URL, DEFAULT_BASE_URL);
    }

    public String getTtsModel() {
        return value(KEY_TTS_MODEL, DEFAULT_TTS_MODEL);
    }

    public String getApiKey() {
        return value(KEY_API_KEY, "");
    }

    public String getTtsApiKey() {
        return value(KEY_TTS_API_KEY, "");
    }

    public String getMcpJson() {
        return value(KEY_MCP, "");
    }

    public boolean isModelConfigured() {
        return snapshot().configured();
    }

    public Snapshot snapshot() {
        return new Snapshot(preferences.getAll());
    }

    public boolean isScreenEnabled() {
        return preferences.getBoolean(KEY_SCREEN, false);
    }

    public boolean isSkillEnabled(String id) {
        return preferences.getBoolean(skillKey(id), true);
    }

    /**
     * Settings key for a skill id. The catalog id and the protocol capability id (for example
     * "video" and "video.play") resolve to the same legacy key skill_video_enabled.
     */
    public static String skillId(String id) {
        if (id == null) return "";
        int dot = id.indexOf('.');
        return dot < 0 ? id : id.substring(0, dot);
    }

    private static String skillKey(String id) {
        return SKILL_PREFIX + skillId(id) + SKILL_SUFFIX;
    }

    /**
     * A live skill-toggle change invalidates a running task exactly like other configuration
     * changes; the task captured its skill authorization at wake and must not keep using it.
     */
    public static boolean skillsUnchanged(Snapshot owner, Snapshot live) {
        return owner.disabledSkills.equals(live.disabledSkills);
    }

    public boolean mayShareScreen(Snapshot owner) {
        Map<String, ?> live = preferences.getAll();
        return owner.screenEnabled && Boolean.TRUE.equals(live.get(KEY_SCREEN))
                && owner.scope.equals(Snapshot.value(live, KEY_SCOPE, ""))
                && owner.model.equals(Snapshot.value(live, KEY_MODEL, DEFAULT_MODEL));
    }

    public Map<String, String> getFavorites() {
        return snapshot().favorites;
    }

    /** Independent visual preferences; changing them never rotates model or memory scope. */
    public FeedbackSettings getFeedbackSettings() {
        return FeedbackSettings.from(preferences.getAll());
    }

    public boolean saveFeedback(FeedbackSettings feedback) {
        if (feedback == null) return false;
        FeedbackSettings previous = getFeedbackSettings();
        if (editFeedback(feedback).commit()) return true;
        // commit() updates the process copy before disk I/O. Restore only feedback keys
        // on failure so an unsuccessful opt-in cannot enable echo in this process.
        editFeedback(previous).apply();
        return false;
    }

    private SharedPreferences.Editor editFeedback(FeedbackSettings feedback) {
        return preferences.edit()
                .putBoolean(FeedbackSettings.KEY_ENABLED, feedback.enabled)
                .putBoolean(FeedbackSettings.KEY_STATUS, feedback.status)
                .putBoolean(FeedbackSettings.KEY_SUBTITLES, feedback.subtitles)
                .putBoolean(FeedbackSettings.KEY_ECHO, feedback.echo)
                .putString(FeedbackSettings.KEY_SIZE, feedback.size)
                .putString(FeedbackSettings.KEY_POSITION, feedback.position)
                .putString(FeedbackSettings.KEY_DURATION, feedback.duration);
    }

    public boolean save(String baseUrl, String apiKey, String model,
                        String ttsBaseUrl, String ttsApiKey, String ttsModel, String mcpJson,
                        boolean screenEnabled, Map<String, Boolean> skillToggles,
                        Map<String, String> favorites) {
        if (!validationError(baseUrl, apiKey, model, ttsBaseUrl, ttsApiKey, ttsModel,
                mcpJson, favorites).isEmpty()) return false;
        Snapshot old = snapshot();
        boolean changed = !old.url.equals(baseUrl.trim()) || !old.key.equals(apiKey.trim());
        SharedPreferences.Editor editor = preferences.edit()
                .putString(KEY_BASE_URL, baseUrl.trim())
                .putString(KEY_API_KEY, apiKey.trim())
                .putString(KEY_MODEL, model.trim())
                .putString(KEY_TTS_BASE_URL, ttsBaseUrl.trim())
                .putString(KEY_TTS_API_KEY, ttsApiKey.trim())
                .putString(KEY_TTS_MODEL, ttsModel.trim())
                .putString(KEY_MCP, mcpJson.trim())
                .putBoolean(KEY_SCREEN, screenEnabled)
                .remove("screen_enabled")
                .putString(KEY_FAVORITES, Json.write(favorites))
                .putString(KEY_SCOPE, changed ? UUID.randomUUID().toString() : old.scope);
        // Skill toggles persist independently: they never rotate memory scope or credentials.
        if (skillToggles != null) {
            for (Map.Entry<String, Boolean> toggle : skillToggles.entrySet()) {
                if (toggle.getKey() != null && toggle.getValue() != null) {
                    editor.putBoolean(skillKey(toggle.getKey()), toggle.getValue());
                }
            }
        }
        return editor.commit();
    }

    public static String validationError(String baseUrl, String apiKey, String model, String mcpJson,
                                         Map<String, String> favorites) {
        return validationError(baseUrl, apiKey, model, "", "", "", mcpJson, favorites);
    }

    public static String validationError(String baseUrl, String apiKey, String model,
                                         String ttsBaseUrl, String ttsApiKey, String ttsModel,
                                         String mcpJson, Map<String, String> favorites) {
        if (!baseUrl.trim().isEmpty() || !apiKey.trim().isEmpty()) {
            if (!secureAddress(baseUrl.trim())) return "请填写有效的 HTTPS 模型地址";
            if (apiKey.trim().isEmpty() || !validToken(apiKey.trim())) return "请检查模型密钥";
            if (model.trim().isEmpty()) return "请填写模型名称";
        }
        if (!ttsBaseUrl.trim().isEmpty() && !secureAddress(ttsBaseUrl.trim())) {
            return "请填写有效的 HTTPS TTS 地址，或留空沿用模型地址";
        }
        if (!ttsApiKey.trim().isEmpty() && !validToken(ttsApiKey.trim())) {
            return "请检查 TTS 密钥";
        }
        if (!ttsModel.trim().isEmpty()) {
            String speechUrl = ttsBaseUrl.trim().isEmpty() ? baseUrl.trim() : ttsBaseUrl.trim();
            String speechKey = ttsApiKey.trim();
            if (speechKey.isEmpty() && (ttsBaseUrl.trim().isEmpty()
                    || sameBase(ttsBaseUrl.trim(), baseUrl.trim()))) {
                speechKey = apiKey.trim();
            }
            if (!secureAddress(speechUrl)) return "TTS 已启用，请填写有效的模型或 TTS 地址";
            if (speechKey.isEmpty()) return "不同的 TTS 地址需要填写独立密钥";
        }
        if (!mcpJson.trim().isEmpty()) {
            try {
                for (McpConfig server : McpConfig.parseList(mcpJson)) {
                    if (!secureAddress(server.getUrl()) || !validToken(server.getBearerToken())
                            || server.getName().isEmpty() || server.getAllowedTools().isEmpty()) {
                        return "请检查扩展名称、HTTPS 地址、令牌及允许的工具";
                    }
                }
            } catch (IllegalArgumentException e) {
                return "扩展配置格式有误";
            }
        }
        if (favorites.size() > 3) return "最多添加三个常用名称";
        for (Map.Entry<String, String> entry : favorites.entrySet()) {
            String command = entry.getValue();
            if (entry.getKey().trim().isEmpty() || entry.getKey().length() > 20
                    || !command.matches("((打开|切换到)[\\p{L}\\p{N} .+_-]{1,40}|播放[\\p{L}\\p{N} .+_-]{1,40}(频道|台))")
                    || command.matches(".*(然后|并且|接着|再|关闭|音量|静音|卸载|重置|蓝牙|无线网络|支付|登录).*")
                    || CommandSafety.isBlocked(command)) {
                return "常用名称仅支持打开应用或切换频道";
            }
        }
        return "";
    }

    private static boolean validToken(String value) {
        return value.matches("[!-~]{0,4096}");
    }

    public static boolean secureAddress(String address) {
        try {
            URI url = URI.create(address);
            return "https".equalsIgnoreCase(url.getScheme()) && url.getHost() != null
                    && url.getRawUserInfo() == null && url.getRawFragment() == null
                    && url.getRawQuery() == null && url.getPort() != 0 && url.getPort() <= 65535;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean sameBase(String first, String second) {
        return stripTrailingSlashes(first).equals(stripTrailingSlashes(second));
    }

    private static String stripTrailingSlashes(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }

    private String value(String key, String fallback) {
        String value = preferences.getString(key, fallback);
        return value == null ? fallback : value.trim();
    }
}
