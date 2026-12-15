package app.lingxi.assistant.screen;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the fixed allow-list of root shell commands used for screen automation.
 *
 * <p>No model-supplied text ever reaches a shell. Commands contain only integers and fixed
 * literals, so there is no injection surface and no way to run arbitrary device commands.
 */
public final class RootCommands {
    public static final int MAX_COORDINATE = 100_000;

    private RootCommands() {
    }

    public static String screenshot(String remotePath) {
        requireSafePath(remotePath);
        return "screencap -j " + remotePath;
    }

    public static String tap(int x, int y) {
        return "input tap " + coordinate(x) + " " + coordinate(y);
    }

    public static String swipe(int x1, int y1, int x2, int y2, int durationMs) {
        int duration = Math.max(100, Math.min(2_000, durationMs));
        return "input swipe " + coordinate(x1) + " " + coordinate(y1) + " "
                + coordinate(x2) + " " + coordinate(y2) + " " + duration;
    }

    /** Only navigation and media keys are ever allowed; every other key is rejected. */
    public static String key(String key) {
        return "input keyevent " + keyCode(key);
    }

    public static int keyCode(String key) {
        if (key == null) {
            throw new IllegalArgumentException("missing key");
        }
        switch (key) {
            case "up": return 19;
            case "down": return 20;
            case "left": return 21;
            case "right": return 22;
            case "enter": return 23;
            case "back": return 4;
            case "home": return 3;
            case "menu": return 82;
            case "play_pause": return 85;
            case "play": return 126;
            case "pause": return 127;
            case "next": return 87;
            case "previous": return 88;
            case "fast_forward": return 90;
            case "rewind": return 89;
            default: throw new IllegalArgumentException("key not allowed: " + key);
        }
    }

    /** Removes only our own screenshot file; the path is always app-generated and validated. */
    public static String deleteScreenshot(String remotePath) {
        requireSafePath(remotePath);
        return "rm -f " + remotePath;
    }

    public static String[] allowListedKeys() {
        List<String> keys = new ArrayList<>();
        keys.add("up");
        keys.add("down");
        keys.add("left");
        keys.add("right");
        keys.add("enter");
        keys.add("back");
        keys.add("home");
        keys.add("menu");
        keys.add("play_pause");
        keys.add("next");
        keys.add("previous");
        keys.add("fast_forward");
        keys.add("rewind");
        return keys.toArray(new String[0]);
    }

    private static int coordinate(int value) {
        if (value < 0 || value > MAX_COORDINATE) {
            throw new IllegalArgumentException("coordinate out of range: " + value);
        }
        return value;
    }

    private static void requireSafePath(String path) {
        if (path == null || !path.matches(
                "/data/local/tmp/lingxi_screen_bridge/screen_[a-zA-Z0-9_]+\\.jpg")) {
            throw new IllegalArgumentException("unsafe screenshot path");
        }
    }
}
