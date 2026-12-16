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

    // Imperative cut-off phrases only. State descriptions such as "无法上网"/"网络断开"
    // belong to help questions ("电视无法上网怎么办") and must stay answerable.
    private static final String[] STANDALONE_CUT_OFF_TERMS = {"断网", "切断网络"};

    private static final String[] DESTRUCTIVE_TERMS = {
            "恢复出厂", "恢复出厂设置", "系统重置", "重置手机", "清除所有数据", "清除全部数据",
            "格式化", " factoryreset", "factoryreset", "卸载系统应用", "删除系统应用",
            "飞行模式", "恢复原始", "抹掉所有", "关机", "重启", "断电", "卸载", "清除数据"
    };

    private static final String[] VOLUME_CHANGE_TERMS = {
            "音量加", "音量减", "音量大一点", "音量小一点", "音量大点", "音量小点",
            "音量调大", "音量调小", "增大音量", "增加音量", "减小音量", "调高音量", "调低音量",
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

    // "呢" is deliberately absent: as a modal particle it would misclassify playback
    // requests ("我想听豫剧呢") and break the hard opera routing rule.
    private static final String[] QUESTION_TERMS = {
            "吗", "为什么", "为啥", "怎么", "怎样", "如何", "什么意思", "是什么",
            "哪里", "哪个", "哪些", "多少", "几点", "是否", "能不能", "可不可以",
            "有没有", "要不要", "是谁", "什么原因", "有什么区别"
    };

    /** True when the utterance asks for information instead of commanding the device. */
    public static boolean isQuestion(String text) {
        return containsAny(normalize(text), QUESTION_TERMS);
    }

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
        if (containsAny(normalized, DESTRUCTIVE_TERMS)) {
            throw new BlockedCommandException("destructive system command");
        }
        // A descriptive question mentions the problem before the question word
        // ("网络断开了是怎么回事"); a how-to asks first ("怎么关闭wifi") and stays blocked.
        boolean descriptiveQuestion = isDescriptiveQuestion(normalized);
        // Standalone cut-off phrases that carry no connectivity noun ("断网", "切断网络连接").
        if (!descriptiveQuestion && containsAny(normalized, STANDALONE_CUT_OFF_TERMS)) {
            throw new BlockedCommandException("connectivity may be disabled");
        }
        // Negation exempts only the connectivity-disable rule below; destructive and
        // cut-off checks above run first so "不要关蓝牙，然后恢复出厂设置" stays blocked.
        if (isNegatedEnable(normalized)) {
            return;
        }
        // Order-independent: block whenever a disable verb and a connectivity noun appear in
        // the same short command, regardless of Chinese word order ("把wifi关掉" vs "关闭wifi").
        boolean mentionsConnectivity = containsAny(normalized, CONNECTIVITY_TERMS);
        if (mentionsConnectivity && !descriptiveQuestion
                && containsAny(normalized, DISABLE_TERMS)) {
            throw new BlockedCommandException("connectivity may be disabled");
        }
    }

    private static boolean isDescriptiveQuestion(String normalized) {
        int danger = firstIndexOfAny(normalized, DISABLE_TERMS);
        int standalone = firstIndexOfAny(normalized, STANDALONE_CUT_OFF_TERMS);
        if (standalone >= 0 && (danger < 0 || standalone < danger)) {
            danger = standalone;
        }
        if (danger < 0) {
            return false;
        }
        int question = firstIndexOfAny(normalized, QUESTION_TERMS);
        return question > danger;
    }

    /** True when the command only asks to keep connectivity on, e.g. "不要关闭wifi". */
    private static boolean isNegatedEnable(String normalized) {
        String radio = "(wifi|无线网络|蓝牙|网络|wlan)";
        String verb = "(关闭|关掉|关了|断开|禁用|关)";
        return normalized.matches("(请)?(不要|别|不许|不能|不准)(把)?("
                + radio + verb + "|" + verb + radio + ")");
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
