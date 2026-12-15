package app.lingxi.assistant.config;

import android.content.Context;
import android.content.SharedPreferences;

/** Local-only application settings. Secrets are never written to logs. */
public final class AppSettings {
    public static final String DEFAULT_BASE_URL = "";
    public static final String DEFAULT_MODEL = "ds-v4f";

    private static final String PREFS = "assistant_settings";
    private static final String KEY_BASE_URL = "api_base_url";
    private static final String KEY_API_KEY = "api_key";
    private static final String KEY_MODEL = "model";
    private static final String KEY_MCP = "mcp_json";

    private final SharedPreferences preferences;

    public AppSettings(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public String getBaseUrl() {
        return value(KEY_BASE_URL, DEFAULT_BASE_URL);
    }

    public String getModel() {
        return value(KEY_MODEL, DEFAULT_MODEL);
    }

    public String getApiKey() {
        return value(KEY_API_KEY, "");
    }

    public String getMcpJson() {
        return value(KEY_MCP, "");
    }

    public boolean isModelConfigured() {
        return !getBaseUrl().isEmpty() && !getApiKey().isEmpty() && !getModel().isEmpty();
    }

    public void save(String baseUrl, String apiKey, String model, String mcpJson) {
        preferences.edit()
                .putString(KEY_BASE_URL, baseUrl.trim())
                .putString(KEY_API_KEY, apiKey.trim())
                .putString(KEY_MODEL, model.trim())
                .putString(KEY_MCP, mcpJson == null ? "" : mcpJson.trim())
                .apply();
    }

    private String value(String key, String fallback) {
        String value = preferences.getString(key, fallback);
        return value == null ? fallback : value.trim();
    }
}
