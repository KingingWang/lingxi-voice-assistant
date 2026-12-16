package app.lingxi.assistant.assistant;

import app.lingxi.assistant.safety.CommandSafety;

/** Local media routing that cannot be overridden by a model's tool choice. */
final class ContentRouting {
    private static final String OPERA_APP_LAUNCH_PATTERN =
            "^(?:麻烦你|麻烦|请帮我|帮我|帮忙|请你|请|能不能|可不可以|可以|给我|你先|你|"
            + "我想|我要|我想要)*(?:打开|启动|进入)(?:一下)?戏曲多多(?:一下|吧|啊|呗|呀)?$";

    private ContentRouting() { }

    static boolean isOperaAppLaunchOnly(String text) {
        return CommandSafety.normalize(text).matches(OPERA_APP_LAUNCH_PATTERN);
    }

    static boolean isOperaRequest(String text) {
        String value = CommandSafety.normalize(text);
        // Launching the app is ordinary native navigation, including polite ASR variants.
        // Only additional opera playback/search intent belongs to the visual flow.
        if (isOperaAppLaunchOnly(value)) return false;
        if (!value.matches(".*(戏曲|坠子|豫剧|京剧|黄梅戏|越剧|川剧|评剧|昆曲|秦腔|粤剧|二人转).*")) {
            return false;
        }
        // Opera knowledge questions ("豫剧起源于哪里") are answered from model context;
        // only playback/control requests may enter the forced visual screen flow.
        return !IntentRouter.isInformationQuestion(value) && !IntentRouter.wantsMemory(value)
                && !value.matches(".*(别|不要|不想|不用)(再)?(听|看|放|播|找|搜).*");
    }
}
