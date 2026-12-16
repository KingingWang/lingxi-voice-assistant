package app.lingxi.assistant.feedback;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Confirms feedback-window events by package + window id; unknown events are never ignored. */
public final class FeedbackWindowRegistry {
    private static final long RETIRED_MS = 750L;
    private static final Map<Integer, String> ACTIVE = new HashMap<>();
    private static final Map<Integer, Retired> RETIRED = new HashMap<>();

    private static final class Retired {
        final String packageName;
        final long expiresAtMs;

        Retired(String packageName, long expiresAtMs) {
            this.packageName = packageName;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private FeedbackWindowRegistry() { }

    public static synchronized void register(String packageName, int windowId, long nowMs) {
        prune(nowMs);
        if (packageName == null || packageName.isEmpty() || windowId < 0) {
            return;
        }
        ACTIVE.put(windowId, packageName);
        RETIRED.remove(windowId);
    }

    public static synchronized void unregister(int windowId, long nowMs) {
        prune(nowMs);
        String packageName = ACTIVE.remove(windowId);
        if (packageName != null) {
            RETIRED.put(windowId, new Retired(packageName, nowMs + RETIRED_MS));
        }
    }

    public static synchronized boolean isFeedbackEvent(CharSequence packageName,
                                                       int windowId, long nowMs) {
        if (packageName == null || windowId < 0) {
            return false;
        }
        String value = packageName.toString();
        String active = ACTIVE.get(windowId);
        if (active != null) {
            return active.equals(value);
        }
        Retired retired = RETIRED.get(windowId);
        if (retired == null) {
            return false;
        }
        if (nowMs > retired.expiresAtMs) {
            RETIRED.remove(windowId);
            return false;
        }
        return retired.packageName.equals(value);
    }

    public static synchronized void clear() {
        ACTIVE.clear();
        RETIRED.clear();
    }

    static synchronized int activeCount() {
        return ACTIVE.size();
    }

    static synchronized void prune(long nowMs) {
        Iterator<Map.Entry<Integer, Retired>> iterator = RETIRED.entrySet().iterator();
        while (iterator.hasNext()) {
            if (nowMs > iterator.next().getValue().expiresAtMs) {
                iterator.remove();
            }
        }
    }
}
