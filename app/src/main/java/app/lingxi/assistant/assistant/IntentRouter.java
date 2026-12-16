package app.lingxi.assistant.assistant;

import java.util.Map;

import app.lingxi.assistant.safety.CommandSafety;

/**
 * Pure-Java local intent classification shared by the wake fast path, the Sharjeck
 * fallback policy, and the visual/single-action tool gates.
 *
 * <p>Every method is conservative in the same direction: uncertain text is routed to the
 * model (or refused), never fast-pathed into a device command. The fast path returns the
 * canonical command text but callers must still send it through
 * {@link app.lingxi.assistant.sharjeck.SharjeckClient}, which enforces
 * {@link CommandSafety} a second time.
 */
final class IntentRouter {
    private IntentRouter() { }

    private static final String[] CONNECTIVITY_TERMS = {
            "wifi", "wlan", "无线网络", "蓝牙", "断网", "上网", "网络设置"
    };

    // Information-seeking markers only. Polite request forms such as "能不能帮我点一下"
    // are commands, not questions, and must keep their visual/native routing.
    private static final String[] INFORMATION_QUESTION_TERMS = {
            "吗", "什么", "为什么", "为啥", "怎么", "怎样", "如何", "什么意思", "是什么",
            "哪里", "哪个", "哪些", "是谁", "什么原因", "有什么区别"
    };

    /** Whole-utterance cancel phrases; never substring-matched ("取消静音" is a command). */
    private static final String[] CANCEL_TERMS = {
            "算了", "不用了", "不要了", "不弄了", "不看了", "取消", "停", "停止", "停下",
            "停一下", "别说了", "别念了", "别读了", "闭嘴", "安静", "我说错了", "说错了"
    };

    /** A negation anywhere keeps the utterance off the fast path ("不要暂停"). */
    private static final String[] NEGATION_TERMS = {"不要", "别", "不用", "不想", "禁止"};

    /** Compound-intent markers; a multi-step request belongs to the model, never the fast path. */
    private static final String[] COMPOUND_TERMS = {
            "然后", "接着", "之后", "并且", "再点", "再按", "再滑", "再换", "还要",
            "顺便", "下一步", "两个", "三个"
    };

    private static final String[] WEATHER_LOCATION_NOISE = {
            "请帮我", "帮我", "麻烦你", "麻烦", "请你", "请", "查一下", "查询一下", "查询",
            "查查", "查", "看看", "看一下", "告诉我", "说一下", "报一下", "播报", "说说",
            "今天", "明天", "后天", "现在", "目前", "我们这里", "咱们这里", "当前位置",
            "这里", "本地", "当地", "外面", "一下", "的"
    };

    private static final String[] WEATHER_UNSUPPORTED_TERMS = {
            "空气质量", "穿衣", "紫外线", "风向", "风力"
    };

    private static final String[] NEWS_MEDIA_TERMS = {
            "新闻台", "新闻频道", "新闻联播", "频道", "换台", "直播", "回看", "播放",
            "打开", "电视", "电视台", "中央台"
    };

    private static final String[] NEWS_UNSUPPORTED_TERMS = {
            "科技", "体育", "娱乐", "军事", "国内", "本地", "地区"
    };

    private static final String[] NEWS_REQUEST_TERMS = {
            "查", "最近", "最新", "今日", "今天", "播报", "念", "读", "告诉我", "有什么",
            "有哪些", "头条", "重要", "社会", "财经", "国际", "世界", "怎么", "如何",
            "吗", "呢"
    };

    /** One explicit, locally detectable information request that can be prefetched. */
    static final class InformationRequest {
        enum Kind { WEATHER, NEWS }

        final Kind kind;
        final String argument;

        InformationRequest(Kind kind, String argument) {
            this.kind = kind;
            this.argument = argument;
        }

        String label() {
            return kind == Kind.WEATHER ? "天气" : "新闻";
        }
    }

    /**
     * Positive native allow list for the raw Sharjeck fallback and the model's
     * sharjeck_execute gate. Anything not matching a known native category stays with
     * the model or is refused; the list never widens via screen or MCP wording.
     */
    private static final String[] NATIVE_TERMS = {
            // 系统与导航
            "打开", "启动", "进入", "退出", "返回", "主页", "首页", "桌面", "菜单", "确定",
            "上一页", "下一页", "上一集", "下一集", "上一首", "下一首", "上一个", "下一个",
            "播放", "暂停", "继续", "停止", "快进", "快退", "重播", "全屏", "换台", "频道",
            "调台", "音量", "静音", "声音",
            // 媒体点播
            "我想看", "我要看", "想看", "要看", "我想听", "我要听", "想听", "要听", "点歌",
            "我想唱", "唱歌", "电影", "电视剧", "音乐", "歌曲", "直播", "回看", "戏曲",
            // 信息与生活服务
            "天气", "翻译", "股票", "新闻", "百科", "搜索", "故事", "菜谱", "日历", "提醒"
    };

    private static final String[] POLITE_PREFIXES = {
            "麻烦你", "麻烦", "请帮我", "帮我", "帮忙", "请你", "请", "能不能", "可不可以",
            "可以", "给我", "你先", "你"
    };

    private static final String TRAILING_PARTICLES = "吧啊呗呀";

    /** True when the utterance asks for information instead of commanding the device. */
    static boolean isQuestion(String text) {
        return CommandSafety.isQuestion(text);
    }

    /** True for information-seeking questions; excludes polite request forms. */
    static boolean isInformationQuestion(String text) {
        return containsAny(CommandSafety.normalize(text), INFORMATION_QUESTION_TERMS);
    }

    /**
     * Conservative prefilter for obvious weather/news requests. A miss is intentional: the
     * model keeps both tools and may still decide that an implicit request needs them.
     */
    static InformationRequest informationRequest(String text) {
        String value = CommandSafety.normalize(text);
        if (value.isEmpty() || isCancel(value) || containsAny(value, NEGATION_TERMS)
                || containsAny(value, COMPOUND_TERMS) || wantsMemory(value)
                || needsInitialVisual(value) || ContentRouting.isOperaRequest(value)) {
            return null;
        }
        boolean weather = value.contains("天气");
        boolean news = value.contains("新闻") || value.contains("头条");
        if (weather == news) {
            return null;
        }
        if (weather) {
            if (containsAny(value, WEATHER_UNSUPPORTED_TERMS)
                    || hasExplicitWeatherLocation(value)) {
                return null;
            }
            return new InformationRequest(InformationRequest.Kind.WEATHER, weatherDay(value));
        }
        if (containsAny(value, NEWS_MEDIA_TERMS)
                || containsAny(value, NEWS_UNSUPPORTED_TERMS)
                || !containsAny(value, NEWS_REQUEST_TERMS)) {
            return null;
        }
        return new InformationRequest(InformationRequest.Kind.NEWS, newsCategory(value));
    }

    /** True for standalone stop/cancel phrases such as "算了" or "请取消". */
    static boolean isCancel(String text) {
        String core = stripPolite(CommandSafety.normalize(text));
        if (core.isEmpty()) {
            return false;
        }
        for (String term : CANCEL_TERMS) {
            if (core.equals(term)) {
                return true;
            }
            if (core.length() == term.length() + 1 && core.startsWith(term)
                    && TRAILING_PARTICLES.indexOf(core.charAt(core.length() - 1)) >= 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Strict basic fast path (pause / resume / back / home / configured favorites).
     * Returns the canonical Sharjeck command, or an empty string when the utterance is
     * not an exact, negation-free, question-free match.
     */
    static String fastCommand(String text, Map<String, String> favorites,
                              Map<String, String> directCommands) {
        String raw = CommandSafety.normalize(text);
        if (raw.isEmpty() || isInformationQuestion(text) || isCancel(text)) {
            return "";
        }
        if (containsAny(raw, NEGATION_TERMS)) {
            return "";
        }
        String core = stripPolite(raw);
        if (directCommands != null) {
            String direct = directCommands.get(core);
            if (direct != null) {
                return direct;
            }
        }
        if (favorites != null) {
            for (Map.Entry<String, String> entry : favorites.entrySet()) {
                String alias = CommandSafety.normalize(entry.getKey());
                String command = entry.getValue() == null ? "" : entry.getValue().trim();
                if (alias.isEmpty() || command.isEmpty()) {
                    continue;
                }
                if (matchesFavorite(core, alias)) {
                    return command;
                }
            }
        }
        return "";
    }

    /** True only when the raw utterance may be handed to Sharjeck as a native fallback. */
    static boolean mayFallback(String text) {
        return allowsNative(text) && !text.contains("扩展")
                && !CommandSafety.normalize(text).contains("mcp");
    }

    /**
     * Positive-allow-list gate shared by the fallback policy and the model's
     * {@code sharjeck_execute} tool. Blocks negation, compound intents, cancelled and
     * locally blocked commands, opera control, memory, screen-operation wording, and
     * every information question except native weather.
     */
    static boolean allowsNative(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String value = text.trim();
        String normalized = CommandSafety.normalize(value);
        if (normalized.isEmpty() || isCancel(value) || CommandSafety.isBlocked(value)) {
            return false;
        }
        if (containsAny(normalized, NEGATION_TERMS) || containsAny(normalized, COMPOUND_TERMS)) {
            return false;
        }
        if (containsAny(normalized, CONNECTIVITY_TERMS)) return false;
        if (ContentRouting.isOperaRequest(value) || wantsMemory(value)
                || needsInitialVisual(value)) {
            return false;
        }
        // "电视无法上网怎么办" is a help question; only weather questions stay native.
        if (isInformationQuestion(value) && !normalized.contains("天气")) {
            return false;
        }
        return containsAny(normalized, NATIVE_TERMS);
    }

    /** True when the task must see the screen before the first model turn. */
    static boolean needsInitialVisual(String text) {
        // Knowledge/help questions that merely mention the screen ("关于电视屏幕如何维修")
        // are answered from context and must not start the screenshot flow.
        if (wantsMemory(text) || containsAny(CommandSafety.normalize(text), NEGATION_TERMS)) {
            return false;
        }
        if (isInformationQuestion(text) && !CommandSafety.normalize(text).matches(
                ".*(看看|读一下|看一下|读出|帮我看|告诉我)(屏幕|画面).*")) {
            return false;
        }
        String value = text == null ? "" : text;
        return value.matches(".*(屏幕|画面|图标|按钮|点击|点一下|点下|选第|点第|按一下|按第|滑动|滑一下).*");
    }

    /** True when visual tools may be offered: screen wording, opera flow, or video search. */
    static boolean isVisualRequest(String text) {
        if (needsInitialVisual(text) || ContentRouting.isOperaRequest(text)) {
            return true;
        }
        if (isInformationQuestion(text) || wantsMemory(text)
                || containsAny(CommandSafety.normalize(text), NEGATION_TERMS)) return false;
        String core = stripPolite(CommandSafety.normalize(text));
        if (core.matches(".*(电影|电视剧|连续剧|纪录片|动画片|全屏).*")) {
            return true;
        }
        return !core.contains("听")
                && core.matches("(我想看|我要看|想看|要看|帮我找|找一下|找个|找部|找一个|找一部|"
                + "搜索|搜一下|搜个|放个|放一个|放部|来一个|来一部|点播|我要点播).+");
    }

    /** Permission to describe a frame is not permission to interact with it. */
    static boolean mayActOnScreen(String text) {
        if (!isVisualRequest(text)) return false;
        if (!needsInitialVisual(text)) return true;
        String value = CommandSafety.normalize(text);
        return !isInformationQuestion(text)
                && value.matches(".*(点击|点一下|点下|点第|按|滑|选|打开|播放|关闭|全屏|返回|切换).*");
    }

    /** True for a single tap/swipe request, tolerant of polite prefixes ("帮我点一下右上角"). */
    static boolean isSingleAction(String text) {
        String value = stripPolite(CommandSafety.normalize(text));
        if (value.isEmpty()) {
            return false;
        }
        if (!value.matches("^(点击|点一下|点下|点|按一下|按下|按|滑动|滑一下|滑).*")) {
            return false;
        }
        return !value.matches(".*(然后|接着|之后|并且|再点|再按|再滑|下一步).*");
    }

    /** True when the user explicitly asks to remember a long-term preference. */
    static boolean wantsMemory(String text) {
        String value = CommandSafety.normalize(text);
        if (value.matches(".*(不要|别|不用|不能|不许)(再)?(记住|保存|记下来|记).*")) return false;
        return value.matches(".*(记住|记一下|记下来|别忘了|以后都|以后要|以后请|"
                + "我习惯|我平时|我喜欢|我爱|我常看|我常听|我的偏好).*");
    }

    private static boolean hasExplicitWeatherLocation(String value) {
        int weather = value.indexOf("天气");
        if (weather < 0) {
            return false;
        }
        String prefix = value.substring(0, weather);
        for (String term : WEATHER_LOCATION_NOISE) {
            prefix = prefix.replace(term, "");
        }
        return !prefix.isEmpty();
    }

    private static String weatherDay(String value) {
        if (value.contains("后天")) return "day_after_tomorrow";
        if (value.contains("明天")) return "tomorrow";
        return "today";
    }

    private static String newsCategory(String value) {
        if (value.contains("财经")) return "finance";
        if (value.contains("国际") || value.contains("世界")) return "world";
        if (value.contains("社会")) return "society";
        if (value.contains("重要") || value.contains("头条")) return "important";
        return "latest";
    }

    private static boolean matchesFavorite(String core, String alias) {
        return core.equals(alias)
                || core.equals("打开" + alias)
                || core.equals("我要看" + alias)
                || core.equals("我想看" + alias)
                || core.equals("看" + alias)
                || core.equals("播放" + alias)
                || core.equals("放" + alias)
                || core.equals("我要听" + alias)
                || core.equals("我想听" + alias)
                || core.equals("听" + alias)
                || core.equals("换到" + alias)
                || core.equals("切换到" + alias)
                || core.equals("放个" + alias)
                || core.equals("来个" + alias);
    }

    private static String stripPolite(String value) {
        String result = value == null ? "" : value.trim();
        boolean changed = true;
        while (changed && !result.isEmpty()) {
            changed = false;
            for (String prefix : POLITE_PREFIXES) {
                if (result.length() > prefix.length() && result.startsWith(prefix)) {
                    result = result.substring(prefix.length());
                    changed = true;
                    break;
                }
            }
        }
        return result;
    }

    private static boolean containsAny(String value, String... needles) {
        for (String needle : needles) {
            if (value.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
