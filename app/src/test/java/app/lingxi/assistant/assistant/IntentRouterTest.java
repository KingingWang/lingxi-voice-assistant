package app.lingxi.assistant.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

public final class IntentRouterTest {
    private static Map<String, String> favorites() {
        Map<String, String> favorites = new LinkedHashMap<>();
        favorites.put("新闻台", "播放中央一台");
        return favorites;
    }

    @Test public void recognizesStandaloneCancelPhrasesOnly() {
        assertTrue(IntentRouter.isCancel("算了"));
        assertTrue(IntentRouter.isCancel("算了吧"));
        assertTrue(IntentRouter.isCancel("请取消"));
        assertTrue(IntentRouter.isCancel("不用了"));
        assertTrue(IntentRouter.isCancel("停"));
        assertFalse(IntentRouter.isCancel("取消静音"));
        assertFalse(IntentRouter.isCancel("取消收藏"));
        assertFalse(IntentRouter.isCancel("退出全屏"));
        assertFalse(IntentRouter.isCancel("停止播放西游记"));
    }

    @Test public void fastCommandCoversOnlyBasicControls() {
        assertEquals("暂停", IntentRouter.fastCommand("暂停", favorites()));
        assertEquals("暂停", IntentRouter.fastCommand("帮我暂停一下", favorites()));
        assertEquals("暂停", IntentRouter.fastCommand("能不能暂停", favorites()));
        assertEquals("继续播放", IntentRouter.fastCommand("继续播放", favorites()));
        assertEquals("返回", IntentRouter.fastCommand("返回", favorites()));
        assertEquals("主页", IntentRouter.fastCommand("回主页", favorites()));
        assertEquals("", IntentRouter.fastCommand("不要暂停", favorites()));
        assertEquals("", IntentRouter.fastCommand("暂停吗", favorites()));
        assertEquals("", IntentRouter.fastCommand("怎么返回", favorites()));
        assertEquals("", IntentRouter.fastCommand("暂停然后换台", favorites()));
        assertEquals("", IntentRouter.fastCommand("播放西游记", favorites()));
    }

    @Test public void fastCommandUsesConfiguredFavorites() {
        assertEquals("播放中央一台", IntentRouter.fastCommand("打开新闻台", favorites()));
        assertEquals("播放中央一台", IntentRouter.fastCommand("新闻台", favorites()));
        assertEquals("播放中央一台", IntentRouter.fastCommand("我想看新闻台", favorites()));
        assertEquals("", IntentRouter.fastCommand("打开新闻台", null));
        assertEquals("", IntentRouter.fastCommand("别打开新闻台", favorites()));
    }

    @Test public void allowsNativeUsesPositiveListAndRejectsQuestions() {
        assertTrue(IntentRouter.allowsNative("打开戏曲多多"));
        assertTrue(IntentRouter.allowsNative("播放西游记"));
        assertTrue(IntentRouter.allowsNative("我想听周杰伦的歌"));
        assertTrue(IntentRouter.allowsNative("今天天气怎么样"));
        assertTrue(IntentRouter.allowsNative("能不能打开电视"));
        assertTrue(IntentRouter.allowsNative("音量加"));
        assertFalse(IntentRouter.allowsNative("怎么返回"));
        assertFalse(IntentRouter.allowsNative("不要暂停"));
        assertFalse(IntentRouter.allowsNative("豫剧起源于哪里"));
        assertFalse(IntentRouter.allowsNative("电视无法上网怎么办"));
        assertFalse(IntentRouter.allowsNative("关于电视屏幕如何维修"));
        assertFalse(IntentRouter.allowsNative("讲个笑话"));
        assertFalse(IntentRouter.allowsNative("关闭wifi"));
        assertFalse(IntentRouter.allowsNative("打开电视然后换台"));
        assertFalse(IntentRouter.allowsNative("播放河南坠子并全屏播放"));
        assertFalse(IntentRouter.allowsNative("记住我喜欢京剧"));
        assertFalse(IntentRouter.allowsNative("点击屏幕左上角"));
        assertFalse(IntentRouter.allowsNative("算了"));
        assertFalse(IntentRouter.allowsNative(""));
        assertFalse(IntentRouter.allowsNative(null));
        assertEquals(IntentRouter.allowsNative("播放西游记"),
                IntentRouter.mayFallback("播放西游记"));
    }

    @Test public void questionsAboutTheScreenDoNotStartTheVisualFlow() {
        assertFalse(IntentRouter.needsInitialVisual("关于电视屏幕如何维修"));
        assertFalse(IntentRouter.needsInitialVisual("电视画面闪烁是怎么回事"));
        assertTrue(IntentRouter.needsInitialVisual("按一下确定"));
        assertTrue(IntentRouter.needsInitialVisual("帮我点一下右上角"));
        assertTrue(IntentRouter.needsInitialVisual("能不能帮我点一下屏幕"));
        assertFalse(IntentRouter.needsInitialVisual("今天天气怎么样"));
    }

    @Test public void visualRequestsCoverOperaAndVideoSearch() {
        assertTrue(IntentRouter.isVisualRequest("我想看西游记"));
        assertTrue(IntentRouter.isVisualRequest("播放电影少林寺"));
        assertTrue(IntentRouter.isVisualRequest("播放河南坠子并全屏播放"));
        assertTrue(IntentRouter.isVisualRequest("点击屏幕左上角"));
        assertFalse(IntentRouter.isVisualRequest("我想听周杰伦的歌"));
        assertFalse(IntentRouter.isVisualRequest("今天天气怎么样"));
    }

    @Test public void politeSingleActionsStaySingleActions() {
        assertTrue(IntentRouter.isSingleAction("帮我点一下右上角"));
        assertTrue(IntentRouter.isSingleAction("请按一下确定"));
        assertTrue(IntentRouter.isSingleAction("点一下搜索"));
        assertFalse(IntentRouter.isSingleAction("点一下搜索然后再点第一个"));
        assertFalse(IntentRouter.isSingleAction("我想看京剧"));
        assertFalse(IntentRouter.isSingleAction(""));
    }

    @Test public void detectsExplicitMemoryRequests() {
        assertTrue(IntentRouter.wantsMemory("记住我喜欢京剧"));
        assertFalse(IntentRouter.isVisualRequest("记住我喜欢京剧"));
        assertFalse(IntentRouter.wantsMemory("不要记住我的偏好"));
        assertFalse(IntentRouter.isVisualRequest("不要点一下按钮"));
        assertFalse(IntentRouter.isVisualRequest("这部电影讲的是什么"));
        assertTrue(IntentRouter.needsInitialVisual("帮我看看屏幕上是什么"));
        assertTrue(IntentRouter.isCancel("我说错了"));
        assertTrue(IntentRouter.wantsMemory("以后都给我放中央一台"));
        assertFalse(IntentRouter.wantsMemory("播放京剧"));
    }

    @Test public void distinguishesQuestionsFromPoliteCommands() {
        assertTrue(IntentRouter.isInformationQuestion("豫剧起源于哪里"));
        assertTrue(IntentRouter.isInformationQuestion("电视无法上网怎么办"));
        assertFalse(IntentRouter.isInformationQuestion("能不能播放豫剧"));
        assertFalse(IntentRouter.isInformationQuestion("帮我点一下屏幕"));
        assertTrue(IntentRouter.isQuestion("今天几点了"));
    }
}
