package app.lingxi.assistant.feedback;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Conservative display filter. The complete value is checked before any truncation. */
public final class FeedbackPrivacy {
    public static final String RECEIVED = "已收到";
    public static final String MANUAL = "请您手动处理";
    public static final int MAX_ECHO_CHARS = 24;

    private static final Pattern LONG_DIGITS = Pattern.compile("\\p{Nd}{6,}|[零〇一二三四五六七八九幺]{7,}");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\p{Z}_()\\p{Pd}]+");
    private static final Pattern ADDRESS = Pattern.compile(
            "(?:路|街|巷|弄|小区|花园|公寓|单元|栋|幢)\\S{0,12}[号室楼栋幢]");
    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");
    private static final Pattern URL = Pattern.compile("(?i)(://|www\\.|data:image|base64|/9j/|iVBORw0KGgo)");
    private static final String[] SENSITIVE_TERMS = {
            "验证码", "短信码", "校验码", "动态码", "密码", "口令", "密钥", "令牌", "token",
            "secret", "apikey", "银行卡", "身份证", "住址", "详细地址", "收货地址", "家庭地址",
            "手机号", "电话号码", "卡号", "bearer", "accesskey", "privatekey",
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
        if (value == null || value.length() > 4096 || value.trim().isEmpty()) {
            return true;
        }
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                    || c == '\u2028' || c == '\u2029') {
                return true;
            }
        }
        String normalized = SEPARATORS.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)).replaceAll("");
        for (String term : SENSITIVE_TERMS) {
            if (normalized.contains(term)) {
                return true;
            }
        }
        return LONG_DIGITS.matcher(normalized).find() || ADDRESS.matcher(normalized).find()
                || (normalized.contains("@") && EMAIL.matcher(normalized).find())
                || URL.matcher(normalized).find() || normalized.matches(".*sk[a-z0-9]{16,}.*");
    }
}
