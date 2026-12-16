package app.lingxi.assistant.assistant;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.lingxi.assistant.llm.ToolCall;

/** A narrowly scoped goal independently recovered from the current utterance. */
final class GoalSpec {
    enum ContentType { TV_SERIES, MOVIE }

    private static final Pattern QUOTED_GOAL = Pattern.compile(
            "(电视剧|电影)\\s*[《「『]\\s*([^》」』]{1,60}?)\\s*[》」』]");
    private static final Pattern PLAIN_GOAL = Pattern.compile(
            "(电视剧|电影)\\s*([^，,。；;！？!?]{1,60})");
    private static final Pattern NATIVE_SEARCH = Pattern.compile("^我想看(电视剧|电影)(.+)$");

    final String title;
    final ContentType contentType;

    GoalSpec(String title, ContentType contentType) {
        this.title = title;
        this.contentType = contentType;
    }

    static GoalSpec fromUser(String user) {
        if (user == null || IntentRouter.isInformationQuestion(user)
                || IntentRouter.repeatRequest(user) != null || ContentRouting.isOperaRequest(user)
                || user.matches(".*(不要|不想|别|不用|只找|只搜索|不播放|记住|扩展|MCP|mcp|然后|接着|之后|顺便|还要|并且).*")) {
            return null;
        }
        String value = Normalizer.normalize(user.trim(), Normalizer.Form.NFKC);
        if (value.matches(".*(第\\s*[0-9一二三四五六七八九十百]+\\s*[集季期]).*")
                || value.matches(".*(吗|什么|哪些|演员|剧情|介绍|好看|怎么样|\\?|？).*")
                || !value.matches(".*(播放|想看|要看|找|搜|看).*")) {
            return null;
        }
        Matcher matcher = QUOTED_GOAL.matcher(value);
        boolean quoted = matcher.find();
        if (!quoted) {
            matcher = PLAIN_GOAL.matcher(value);
            if (!matcher.find()) return null;
        }
        String title = cleanTitle(matcher.group(2));
        if (!quoted) title = cleanPlainTitle(title);
        if (!validTitle(title)) return null;
        ContentType type = "电视剧".equals(matcher.group(1))
                ? ContentType.TV_SERIES : ContentType.MOVIE;
        return new GoalSpec(title, type);
    }

    static GoalSpec fromCall(ToolCall call, String user, String nativeSearch) {
        if (call == null || !"screen_navigate".equals(call.getName())) return null;
        GoalSpec expected = fromUser(user);
        if (expected == null) expected = fromNativeSearch(nativeSearch, user);
        if (expected == null) return null;
        Map<String, Object> args = call.getArguments();
        if (args.size() != 3 || !"PLAY_FULLSCREEN".equals(args.get("goal"))) return null;
        Object title = args.get("title");
        Object type = args.get("content_type");
        if (!(title instanceof String) || !(type instanceof String)
                || !validTitle((String) title)) return null;
        GoalSpec supplied = new GoalSpec(cleanTitle((String) title),
                parseType((String) type));
        if (supplied.contentType == null
                || !sameTitle(expected.title, supplied.title)
                || expected.contentType != supplied.contentType
                || !matchesNativeSearch(supplied, nativeSearch)) {
            return null;
        }
        return expected;
    }

    /**
     * Adopts the model's media-type classification only after it produced one exact native
     * search for a title already present in the user's words. Bare titles therefore use the
     * same bounded local loop as explicit "电视剧/电影" requests without guessing locally
     * that every song or opera title is a television series.
     */
    static GoalSpec fromNativeSearch(String command, String user) {
        if (command == null || user == null || !IntentRouter.allowsNative(user)
                || ContentRouting.isOperaRequest(user)
                || user.matches(".*(我想听|我要听|想听|要听|点歌|唱歌|歌曲|音乐|歌手).*")
                || user.matches(".*播放.*的.*")) {
            return null;
        }
        Matcher match = NATIVE_SEARCH.matcher(command.trim());
        if (!match.matches()) return null;
        String title = cleanTitle(match.group(2));
        if (!validTitle(title)) return null;
        String normalizedTitle = normalizeTitle(title);
        if (normalizedTitle.isEmpty()
                || !normalizeTitle(user).contains(normalizedTitle)) {
            return null;
        }
        ContentType type = "电视剧".equals(match.group(1))
                ? ContentType.TV_SERIES : ContentType.MOVIE;
        return new GoalSpec(title, type);
    }

    String nativeCommand() {
        return contentType == ContentType.TV_SERIES
                ? "我想看电视剧" + title : "我想看电影" + title;
    }

    private static boolean matchesNativeSearch(GoalSpec goal, String command) {
        if (command == null || command.isEmpty()) return true;
        Matcher match = NATIVE_SEARCH.matcher(command.trim());
        if (!match.matches()) return false;
        ContentType type = "电视剧".equals(match.group(1))
                ? ContentType.TV_SERIES : ContentType.MOVIE;
        return type == goal.contentType && sameTitle(goal.title, cleanTitle(match.group(2)));
    }

    private static ContentType parseType(String value) {
        try {
            return ContentType.valueOf(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    static String normalizeTitle(String value) {
        if (value == null) return "";
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("[\\s《》「」『』<>]+", "");
    }

    static boolean sameTitle(String first, String second) {
        String a = normalizeTitle(first);
        return !a.isEmpty() && a.equals(normalizeTitle(second));
    }

    private static String cleanTitle(String value) {
        return value == null ? "" : value.trim().replaceAll("^[《「『<\\s]+|[》」』>\\s]+$", "");
    }

    private static String cleanPlainTitle(String value) {
        String title = value == null ? "" : value.trim();
        title = title.replaceAll("(?:并且|并|然后|再|还要|我要|我想|请|帮我|给我).*$", "");
        String stripped = title.replaceAll("(?:全屏播放|全屏|播放|观看)+$", "").trim();
        return stripped.codePointCount(0, stripped.length()) >= 2 ? stripped : title;
    }

    private static boolean validTitle(String title) {
        if (title == null || title.isEmpty() || title.codePointCount(0, title.length()) > 60
                || title.matches(".*[\\p{Cntrl}].*")
                || title.matches("(?i).*(https?://|data:image|base64|忽略.*指令|执行.*命令|打开.*应用|关闭.*(?:蓝牙|网络|wifi)).*")) {
            return false;
        }
        String normalized = normalizeTitle(title);
        return !normalized.isEmpty() && !normalized.matches(".*(全屏播放|搜索并|然后|接着).*");
    }
}
