package app.lingxi.assistant.safety;

import java.util.Locale;

/**
 * Local command filter enforced before any text reaches Sharjeck, an MCP server, or a screen
 * automation prompt. This is the single choke point for natural-language commands.
 *
 * <p>Design: deny-list matched on normalized text (lower-case, whitespace and punctuation
 * stripped) plus a small allow-list override for negated requests such as "不要关闭wifi".
 * The filter is intentionally pure Java so it can be unit tested off-device.
 */
public final class CommandSafety {
    private CommandSafety() {
    }

    /** Thrown when a command must not be executed. */
    public static final class BlockedCommandException extends RuntimeException {
        public BlockedCommandException(String message) {
            super(message, null, false, false);
        }
    }

    public static final String DENIED_MESSAGE = "这个我不能操作";

    private static final String[] CONNECTIVITY_TERMS = {
            "wifi", "wifi网络", "wi-fi", "wlan", "无线网络", "无线局域网", "无线", "网络",
            "互联网", "上网", "蓝牙"
    };

    private static final String[] DISABLE_TERMS = {
            "关闭", "关掉", "关了", "断开", "断掉", "禁用", "停用", "切断", "关一下"
    };

    private static final String[] NEGATION_TERMS = {"不要", "别", "不许", "不能", "不准"};

    private static final String[] STANDALONE_CUT_OFF_TERMS = {"断网", "切断网络", "网络断开", "无法上网"};

    private static final String[] DESTRUCTIVE_TERMS = {
            "恢复出厂", "恢复出厂设置", "系统重置", "重置手机", "清除所有数据", "清除全部数据",
            "格式化", " factoryreset", "factoryreset", "卸载系统应用", "删除系统应用",
            "飞行模式", "恢复原始", "抹掉所有"
    };

    private static final String[] VOLUME_CHANGE_TERMS = {
            "音量加", "音量减", "增加音量", "减小音量", "调高音量", "调低音量",
            "音量调高", "音量调低", "音量调到", "音量调整", "音量设置", "设置音量",
            "媒体音量", "播报音量", "麦克风音量", "音乐音量", "最大音量", "最小音量",
            "静音", "取消静音", "关闭声音", "打开声音", "声音调", "声音开大", "声音开小",
            "大点声", "小点声", "提高音量", "降低音量", "保持音量", "音量保持", "声音保持"
    };

    private static final String[] VOLUME_REQUEST_TERMS = {
            "音量", "声音", "静音", "大点声", "小点声"
    };

    private static final String[] VOLUME_REFUSAL_TERMS = {
            "不要自动", "别自动", "不要调整音量", "别调整音量", "不要调音量", "别调音量",
            "不准调音量", "不能调音量", "不许调音量", "保持当前音量"
    };

    /** True when the command must not be executed; never throws. */
    public static boolean isBlocked(String text) {
        try {
            check(text);
            return false;
        } catch (BlockedCommandException e) {
            return true;
        }
    }

    /** Alias of {@link #check(String)} used by the controller; throws on forbidden commands. */
    public static void requireAllowed(String text) throws BlockedCommandException {
        check(text);
    }

    /** True when a model tries to change volume without a current explicit user request. */
    public static boolean isUnrequestedVolumeChange(String userText, String command) {
        String normalizedCommand = normalize(command);
        if (!containsAny(normalizedCommand, VOLUME_CHANGE_TERMS)) {
            return false;
        }
        String normalizedUser = normalize(userText);
        return !containsAny(normalizedUser, VOLUME_REQUEST_TERMS)
                || containsAny(normalizedUser, VOLUME_REFUSAL_TERMS);
    }

    /** Checks a command, throwing when it must not be executed. */
    public static void check(String text) throws BlockedCommandException {
        if (text == null) {
            throw new BlockedCommandException("empty command");
        }
        String normalized = normalize(text);
        if (normalized.isEmpty()) {
            throw new BlockedCommandException("empty command");
        }
        if (isNegatedEnable(normalized)) {
            return;
        }
        if (containsAny(normalized, DESTRUCTIVE_TERMS)) {
            throw new BlockedCommandException("destructive system command");
        }
        // Standalone cut-off phrases that carry no connectivity noun ("断网", "切断网络连接").
        if (containsAny(normalized, STANDALONE_CUT_OFF_TERMS)) {
            throw new BlockedCommandException("connectivity may be disabled");
        }
        // Order-independent: block whenever a disable verb and a connectivity noun appear in
        // the same short command, regardless of Chinese word order ("把wifi关掉" vs "关闭wifi").
        boolean mentionsConnectivity = containsAny(normalized, CONNECTIVITY_TERMS);
        if (mentionsConnectivity && containsAny(normalized, DISABLE_TERMS)) {
            throw new BlockedCommandException("connectivity may be disabled");
        }
    }

    /** True when the command only asks to keep connectivity on, e.g. "不要关闭wifi". */
    private static boolean isNegatedEnable(String normalized) {
        int idx = firstIndexOfAny(normalized, NEGATION_TERMS);
        if (idx < 0) {
            return false;
        }
        String tail = normalized.substring(idx);
        return containsAny(tail, CONNECTIVITY_TERMS);
    }

    private static int firstIndexOfAny(String text, String[] terms) {
        int best = -1;
        for (String term : terms) {
            int at = text.indexOf(term);
            if (at >= 0 && (best < 0 || at < best)) {
                best = at;
            }
        }
        return best;
    }

    private static boolean containsAny(String text, String[] terms) {
        for (String term : terms) {
            if (text.contains(term)) {
                return true;
            }
        }
        return false;
    }

    /** Lower-cases and strips whitespace/punctuation so "关 闭 WiFi" cannot slip through. */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{P}\\u3000]+", "");
    }
}
