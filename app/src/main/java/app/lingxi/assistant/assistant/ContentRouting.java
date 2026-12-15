package app.lingxi.assistant.assistant;

/** Local media routing that cannot be overridden by a model's tool choice. */
final class ContentRouting {
    private ContentRouting() { }

    static boolean isOperaRequest(String text) {
        String value = text == null ? "" : text.trim();
        if (value.matches("^(打开|启动|进入)戏曲多多$")) return false;
        if (!value.matches(".*(戏曲|坠子|豫剧|京剧|黄梅戏|越剧|川剧|评剧|昆曲|秦腔|粤剧|二人转).*")) {
            return false;
        }
        // Opera knowledge questions ("豫剧起源于哪里") are answered from model context;
        // only playback/control requests may enter the forced visual screen flow.
        return !IntentRouter.isInformationQuestion(value) && !IntentRouter.wantsMemory(value)
                && !value.matches(".*(别|不要|不想|不用)(再)?(听|看|放|播|找|搜).*");
    }
}
