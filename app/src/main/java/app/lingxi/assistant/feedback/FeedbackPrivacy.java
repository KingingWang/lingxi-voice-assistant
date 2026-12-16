package app.lingxi.assistant.feedback;

import java.util.Locale;
import java.util.regex.Pattern;

/** Conservative display filter. The complete value is checked before any truncation. */
public final class FeedbackPrivacy {
    public static final String RECEIVED = "已收到";
    public static final String MANUAL = "请您手动处理";
    public static final int MAX_ECHO_CHARS = 24;

    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern LONG_DIGITS = Pattern.compile("\\d{6,}");
    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");
    private static final Pattern URL = Pattern.compile("(?i)(https?://|www\\.|data:image|base64)");
    private static final String[] SENSITIVE_TERMS = {
            "验证码", "短信码", "校验码", "动态码", "密码", "口令", "密钥", "令牌", "token",
            "secret", "api key", "apikey", "银行卡", "身份证", "完整住址", "详细地址",
            "登录", "登陆", "授权", "支付", "转账", "收款", "付款", "二维码", "扫码",
            "credential", "password", "otp"
    };

    private FeedbackPrivacy() { }

    /** Empty means the complete value must not be displayed or repeated. */
    public static String answer(String value) {
        if (isSensitive(value)) {
            return "";
        }
        return value.trim();
    }

    /** Final-utterance echo: inspect first, then keep at most one short line. */
    public static String echo(String value) {
        if (isSensitive(value)) {
            return "";
        }
        String singleLine = value.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s+", " ").trim();
        int count = singleLine.codePointCount(0, singleLine.length());
        if (count <= MAX_ECHO_CHARS) {
            return singleLine;
        }
        return singleLine.substring(0, singleLine.offsetByCodePoints(0, MAX_ECHO_CHARS));
    }

    public static boolean isSensitive(String value) {
        if (value == null || value.trim().isEmpty()) {
            return true;
        }
        for (int index = 0; index < value.length(); index++) {
            if (Character.isISOControl(value.charAt(index))) {
                return true;
            }
        }
        String normalized = value.toLowerCase(Locale.ROOT);
        for (String term : SENSITIVE_TERMS) {
            if (normalized.contains(term)) {
                return true;
            }
        }
        return PHONE.matcher(value).find() || LONG_DIGITS.matcher(value).find()
                || EMAIL.matcher(value).find() || URL.matcher(value).find();
    }
}
