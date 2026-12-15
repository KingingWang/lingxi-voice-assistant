package app.lingxi.assistant.screen;

import java.util.Locale;

/**
 * Blocks screen actions that could disable Wi-Fi/Bluetooth or enter destructive system flows.
 *
 * <p>The model is never offered these targets, but text and node descriptions are untrusted, so
 * this local policy is enforced again immediately before every tap, swipe, or key injection.
 */
public final class ScreenSafety {
    private ScreenSafety() {
    }

    public static boolean isForbiddenTarget(String text) {
        if (text == null) {
            return false;
        }
        String value = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        if (value.isEmpty()) {
            return false;
        }
        return containsAny(value,
                "wifi", "wi-fi", "wlan", "无线网络", "无线局域网",
                "bluetooth", "蓝牙", "个人热点", "网络共享",
                "关闭网络", "断开网络", "网络断开", "关闭蓝牙", "禁用蓝牙", "关闭蓝牙",
                "蓝牙关闭", "关闭无线", "飞行模式", "恢复出厂", "系统重置", "factoryreset",
                "清除数据", "卸载", "格式化", "支付", "验证码", "密码");
    }

    /** Sensitive system windows are blocked as a whole, including coordinate taps and swipes. */
    public static void checkPackageName(String packageName) {
        String value = packageName == null ? "" : packageName.toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.contains("settings") || value.contains("systemui")
                || value.contains("packageinstaller") || value.contains("permissioncontroller")
                || value.contains("recovery") || value.contains("factory")
                || value.equals("app.lingxi.assistant")) {
            throw new ScreenSafetyException("screen automation is not allowed in this window");
        }
    }

    public static void checkNodeText(String text) {
        if (isForbiddenTarget(text)) {
            throw new ScreenSafetyException("screen target is not allowed");
        }
    }

    public static void checkKey(String key) {
        if (key == null) {
            throw new ScreenSafetyException("missing key");
        }
        switch (key) {
            case "up":
            case "down":
            case "left":
            case "right":
            case "enter":
            case "back":
            case "home":
            case "menu":
            case "play_pause":
            case "play":
            case "pause":
            case "next":
            case "previous":
            case "fast_forward":
            case "rewind":
                return;
            default:
                throw new ScreenSafetyException("key not allowed: " + key);
        }
    }

    private static boolean containsAny(String value, String... needles) {
        for (String needle : needles) {
            if (value.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    public static final class ScreenSafetyException extends RuntimeException {
        public ScreenSafetyException(String message) {
            super(message, null, false, false);
        }
    }
}
