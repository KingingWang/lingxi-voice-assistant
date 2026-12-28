package app.lingxi.assistant.screen;

import java.util.Locale;

/**
 * Blocks screen action targets that could disable Wi-Fi/Bluetooth or enter destructive flows.
 *
 * <p>Page text and package names never block capture or the whole task. Text and node
 * descriptions are untrusted, so this target policy is enforced immediately before every
 * tap, swipe, or key injection.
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

    private static final String[] TARGET_ONLY_TERMS = {
            "登录", "登陆", "注册", "扫码", "扫一扫", "二维码", "qrcode", "qr码"
    };

    /** Targets that must never receive a tap or swipe endpoint; not a window-level block. */
    public static boolean isSensitiveTarget(String text) {
        return isForbiddenTarget(text) || containsAny(normalize(text), TARGET_ONLY_TERMS);
    }

    /**
     * Target-level gate for a resolved node: QR/login/payment/authorization targets are
     * never approved, even inside an otherwise allowed window.
     */
    public static void checkTargetText(String text) {
        if (isSensitiveTarget(text)) {
            throw new ScreenSafetyException(
                    "目标是登录、扫码、支付或授权内容，已拒绝点击；请停止并告知用户");
        }
    }

    private static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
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
