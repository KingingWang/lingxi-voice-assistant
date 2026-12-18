package app.lingxi.assistant.assistant;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.lingxi.assistant.safety.CommandSafety;

/**
 * Pure-Java local intent classification shared by the wake fast path, the Sharjeck
 * fallback policy, and the single-action confirmation policy.
 *
 * <p>Every method is conservative in the same direction: uncertain text is routed to the
 * model (or refused), never fast-pathed into a device command. The fast path returns the
 * canonical command text but callers must still send it through
 * {@link app.lingxi.assistant.sharjeck.SharjeckClient}, which enforces
 * {@link CommandSafety} a second time.
 */
final class IntentRouter {
    enum FrameMode { OFF, TEXT_INFO, LATEST_FRAME }

    private IntentRouter() { }

    /** Read-only local intents. Matching is whole-utterance only; nothing here re-executes. */
    enum RepeatKind { REPEAT_SPEECH, REDISPLAY }

    private static final String[] REPEAT_SPEECH_TERMS = {
            "再说一遍", "再念一遍", "刚才说什么", "我没听清"
    };

    private static final String[] REDISPLAY_TERMS = {
            "刚才那个再显示一下", "再显示一下", "再看一下刚才的回答"
    };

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
            "查询一下", "查一下", "查询", "查查", "查", "看看", "看一下", "一下",
            "最近", "最新", "今日", "今天", "播报", "念", "读", "告诉我", "有什么",
            "有哪些", "头条", "重要", "社会", "财经", "国际", "世界", "怎么", "如何",
            "吗", "呢", "怎么样"
    };

    private static final String[] SIMPLE_INFORMATION_SUFFIXES = {
            "怎么样", "如何", "好吗", "好不好", "吗", "呢"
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

    /** Verbs that may be inherited by a later list item, e.g. “打开日历、时钟”. */
    private static final String[] NATIVE_COMMAND_PREFIXES = {
            "我想看电视剧", "我想看电影", "我要看电视剧", "我要看电影",
            "我想听", "我要听", "想听", "要听", "我想看", "我要看", "想看", "要看",
            "播放", "打开", "启动", "进入", "搜索", "查找", "找", "点歌", "切换到", "换到",
            "返回", "退出", "暂停", "继续", "停止", "快进", "快退", "重播", "全屏",
            "换台", "调台", "上一首", "下一首", "上一集", "下一集", "上一页", "下一页"
    };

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
                || explicitlyTargetsScreen(value) || ContentRouting.isOperaRequest(value)) {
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

    /** Declaration visibility is independent from this per-task frame-upload strategy. */
    static FrameMode frameMode(String text, boolean authorized) {
        if (!authorized) return FrameMode.OFF;
        return isSimpleInformation(text) ? FrameMode.TEXT_INFO : FrameMode.LATEST_FRAME;
    }

    /**
     * Only a whole-utterance, directly answerable weather/news request may skip the frame.
     * Prefetch classification remains broader; uncertain or implicit wording keeps pixels.
     */
    private static boolean isSimpleInformation(String text) {
        InformationRequest information = informationRequest(text);
        if (information == null) return false;
        String core = stripPolite(CommandSafety.normalize(text));
        if (information.kind == InformationRequest.Kind.WEATHER) {
            core = removeTerms(core, WEATHER_LOCATION_NOISE);
            core = core.replace("天气", "");
        } else {
            core = removeTerms(core, NEWS_REQUEST_TERMS);
            core = core.replace("新闻", "").replace("头条", "");
        }
        core = removeTerms(core, SIMPLE_INFORMATION_SUFFIXES);
        return core.replace("的", "").trim().isEmpty();
    }

    /** Require a user-authorized target, including when the model infers a playback app. */
    static boolean allowsNativeSubcommand(String user, String command, boolean visual) {
        if (user == null || command == null || !allowsNative(command)) return false;
        if (CommandSafety.isUnrequestedVolumeChange(user, command)) return false;
        String normalizedUser = CommandSafety.normalize(user);
        String normalizedCommand = CommandSafety.normalize(command);
        if (normalizedCommand.isEmpty()) return false;
        if (containsAny(normalizedUser, NEGATION_TERMS)) return false;
        if (normalizedUser.contains(normalizedCommand)) return true;
        // An implicit app launch for opera playback requires visual follow-up. A manual
        // or a mere mention of a genre does not authorize launching an application.
        if (visual && ContentRouting.isOperaAppLaunchOnly(command)
                && ContentRouting.isOperaRequest(user)
                && normalizedUser.matches(".*(听|看|放|播|找|搜|来一段).*")) return true;
        if (isVolumeCommand(normalizedCommand)
                && !CommandSafety.isUnrequestedVolumeChange(user, command)) {
            return true;
        }

        // Canonical media commands may add a category verb ("我想看电视剧西游记") while
        // the user used a shorter form ("播放西游记"). The target itself must still be
        // present in the current utterance; a model cannot substitute another app/title.
        String core = stripCommandPrefix(stripPolite(normalizedCommand));
        return !core.isEmpty() && normalizedUser.contains(core);
    }

    /**
     * True when the current utterance still contains an explicit native sub-goal that has
     * not been dispatched. This only decides whether a native hand-off may end the task;
     * every later command still passes {@link #allowsNativeSubcommand(String, String, boolean)}.
     */
    static boolean hasOtherExplicitNativeGoal(String user, Collection<String> submitted) {
        if (user == null || user.trim().isEmpty()) return false;
        Set<String> completed = new LinkedHashSet<>();
        if (submitted != null) {
            for (String command : submitted) {
                String normalized = CommandSafety.normalize(command);
                if (!normalized.isEmpty()) completed.add(nativeCore(normalized));
            }
        }
        String[] parts = user.split("(?:然后|接着|之后|并且|顺便|再|和|及|[,，、;；。！？!?])");
        String inheritedPrefix = "";
        List<String> candidates = new ArrayList<>();
        for (String part : parts) {
            String normalized = CommandSafety.normalize(part);
            if (normalized.isEmpty()) continue;
            String candidate = normalized;
            if (!allowsNative(candidate) && !inheritedPrefix.isEmpty()) {
                candidate = inheritedPrefix + candidate;
            }
            if (!allowsNative(candidate)) continue;
            candidates.add(candidate);
            inheritedPrefix = leadingNativePrefix(candidate);
        }
        for (String candidate : candidates) {
            if (!completed.contains(nativeCore(candidate))) return true;
        }
        return false;
    }

    private static String nativeCore(String value) {
        return stripCommandPrefix(stripPolite(value));
    }

    private static String leadingNativePrefix(String value) {
        for (String prefix : NATIVE_COMMAND_PREFIXES) {
            if (value.startsWith(prefix) && value.length() > prefix.length()) return prefix;
        }
        return "";
    }

    /** Seeing an MCP declaration never grants use; the current words must name extensions. */
    static boolean allowsMcp(String user, String endpoint) {
        return allowsMcp(user, endpoint, java.util.Collections.<String>emptyList());
    }

    /** A named endpoint restricts calls to that endpoint; a generic extension request may choose. */
    static boolean allowsMcp(String user, String endpoint, Collection<String> configuredEndpoints) {
        if (user == null) return false;
        String normalized = CommandSafety.normalize(user);
        boolean generic = normalized.contains("扩展") || normalized.contains("mcp");
        String selected = endpoint == null ? "" : CommandSafety.normalize(endpoint);
        if (!generic && (selected.isEmpty() || !normalized.contains(selected))) return false;
        boolean named = false;
        boolean selectedIsNamed = false;
        if (configuredEndpoints != null) {
            for (String configured : configuredEndpoints) {
                String name = configured == null ? "" : CommandSafety.normalize(configured);
                if (name.isEmpty() || !normalized.contains(name)) continue;
                named = true;
                if (name.equals(selected)) selectedIsNamed = true;
            }
        }
        if (named) return selectedIsNamed;
        return true;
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
     * Strict read-back matcher. A negation, compound marker or extra wording keeps the
     * utterance on its normal route; "再来一遍" is a new action and is deliberately absent.
     */
    static RepeatKind repeatRequest(String text) {
        String normalized = CommandSafety.normalize(text);
        if (normalized.isEmpty() || containsAny(normalized, NEGATION_TERMS)
                || containsAny(normalized, COMPOUND_TERMS)) {
            return null;
        }
        String core = stripPolite(normalized);
        for (String term : REPEAT_SPEECH_TERMS) {
            if (core.equals(term)) return RepeatKind.REPEAT_SPEECH;
        }
        for (String term : REDISPLAY_TERMS) {
            if (core.equals(term)) return RepeatKind.REDISPLAY;
        }
        return null;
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
                || explicitlyTargetsScreen(value)) {
            return false;
        }
        // "电视无法上网怎么办" is a help question; only weather questions stay native.
        if (isInformationQuestion(value) && !normalized.contains("天气")) {
            return false;
        }
        return containsAny(normalized, NATIVE_TERMS);
    }

    /** Excludes UI commands from native fallback and local information prefetch, not capture. */
    private static boolean explicitlyTargetsScreen(String value) {
        return value.matches(".*(屏幕|画面|图标|按钮|点击|点一下|点下|选第|点第|按一下|按第|滑动|滑一下).*");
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

    private static String stripCommandPrefix(String value) {
        String result = value == null ? "" : value;
        String[] prefixes = {
                "我想看电视剧", "我想看电影", "我要看电视剧", "我要看电影",
                "我想听", "我要听", "想听", "要听", "我想看", "我要看", "想看", "要看",
                "播放", "打开", "启动", "进入", "搜索", "查找", "找", "点歌", "切换到", "换到"
        };
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String prefix : prefixes) {
                if (result.length() > prefix.length() && result.startsWith(prefix)) {
                    result = result.substring(prefix.length());
                    changed = true;
                    break;
                }
            }
        }
        return result;
    }

    private static boolean isVolumeCommand(String value) {
        return value.contains("音量") || value.contains("声音") || value.contains("静音");
    }

    private static boolean containsAny(String value, String... needles) {
        for (String needle : needles) {
            if (value.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String removeTerms(String value, String... terms) {
        String result = value;
        for (String term : terms) {
            result = result.replace(term, "");
        }
        return result;
    }
}
