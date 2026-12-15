package app.lingxi.assistant.config;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;

/** Bind memory to the configuration captured for this wake, never to a later endpoint. */
public final class MemoryStore {
    public static final int MAX_ITEMS = 8;
    public static final int MAX_ITEM_CHARS = 80;
    public static final int MAX_TOTAL_CHARS = 400;

    private static final String PREFS = "assistant_memory";
    private static final String KEY_ITEMS = "items";

    private final android.content.SharedPreferences preferences;
    private final String itemsKey;

    public MemoryStore(android.content.Context context) {
        this(context, new AppSettings(context).snapshot().scope);
    }

    public MemoryStore(android.content.Context context, String scope) {
        itemsKey = KEY_ITEMS + scope;
        preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE);
    }

    public synchronized List<String> items() {
        ArrayList<String> result = new ArrayList<>();
        String raw = preferences.getString(itemsKey, "[]");
        try {
            JSONArray array = new JSONArray(raw == null ? "[]" : raw);
            for (int i = 0; i < array.length(); i++) {
                String item = array.optString(i, "").trim();
                if (!item.isEmpty()) {
                    result.add(item);
                }
            }
        } catch (JSONException ignored) {
            preferences.edit().remove(itemsKey).apply();
        }
        return result;
    }

    public boolean save(String text) {
        if (!MemoryPolicy.acceptable(text)) return false;
        synchronized (preferences) {
            return persist(MemoryPolicy.append(items(), text));
        }
    }

    public boolean remove(String text) {
        synchronized (preferences) {
            List<String> existing = items();
            return existing.remove(text) && persist(existing);
        }
    }

    public void clear() {
        synchronized (preferences) {
            preferences.edit().clear().apply();
        }
    }

    public String prompt() {
        StringBuilder result = new StringBuilder();
        for (String item : items()) {
            if (result.length() > 0) {
                result.append('\n');
            }
            result.append("- ").append(item);
        }
        return result.toString();
    }

    private boolean persist(List<String> items) {
        JSONArray array = new JSONArray();
        for (String item : items) {
            array.put(item);
        }
        // Saves run on the assistant worker. A synchronous result prevents reporting a memory
        // as saved when the process is stopped before SharedPreferences.apply() reaches disk.
        return preferences.edit().putString(itemsKey, array.toString()).commit();
    }

    static int totalChars(List<String> items) {
        int count = 0;
        for (String item : items) {
            count += item.length();
        }
        return count;
    }
}
