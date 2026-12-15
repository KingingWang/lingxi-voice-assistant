package app.lingxi.assistant.assistant;

/** Local media routing that cannot be overridden by a model's tool choice. */
final class ContentRouting {
    private ContentRouting() { }

    static boolean isOperaRequest(String text) {
        String value = text == null ? "" : text.trim();
        if (value.matches("^(打开|启动|进入)戏曲多多$")) return false;
        return value.matches(".*(戏曲|坠子|豫剧|京剧|黄梅戏|越剧|川剧|评剧|昆曲|秦腔|粤剧|二人转).*");
    }
}
