package app.lingxi.assistant.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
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

    private static Map<String, String> directCommands() {
        return DirectCommandWhitelist.parse(PromptTestFiles.read(DirectCommandWhitelist.ASSET));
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
        Map<String, String> direct = directCommands();
        assertEquals("暂停", IntentRouter.fastCommand("暂停", favorites(), direct));
        assertEquals("暂停", IntentRouter.fastCommand("帮我暂停一下", favorites(), direct));
        assertEquals("暂停", IntentRouter.fastCommand("能不能暂停", favorites(), direct));
        assertEquals("继续播放", IntentRouter.fastCommand("继续播放", favorites(), direct));
        assertEquals("返回", IntentRouter.fastCommand("返回", favorites(), direct));
        assertEquals("主页", IntentRouter.fastCommand("回主页", favorites(), direct));
        assertEquals("", IntentRouter.fastCommand("不要暂停", favorites(), direct));
        assertEquals("", IntentRouter.fastCommand("暂停吗", favorites(), direct));
        assertEquals("", IntentRouter.fastCommand("怎么返回", favorites(), direct));
        assertEquals("", IntentRouter.fastCommand("暂停然后换台", favorites(), direct));
        assertEquals("", IntentRouter.fastCommand("播放西游记", favorites(), direct));
    }

    @Test public void editableWhitelistAddsMediaAndVolumeControls() {
        Map<String, String> direct = directCommands();
        for (String command : new String[]{"上一首", "下一首", "暂停", "继续放", "继续播放"}) {
            assertEquals(command, IntentRouter.fastCommand(command, favorites(), direct));
        }
        assertEquals("音量大一点", IntentRouter.fastCommand("音量调大", favorites(), direct));
        assertEquals("音量小一点", IntentRouter.fastCommand("音量调小", favorites(), direct));
        assertEquals("音量大一点", IntentRouter.fastCommand("音量大一点", favorites(), direct));
        assertEquals("音量小一点", IntentRouter.fastCommand("音量小一点", favorites(), direct));
        assertEquals("上一首", IntentRouter.fastCommand("帮我上一首", favorites(), direct));
        assertEquals("", IntentRouter.fastCommand("上一首吗", favorites(), direct));
        assertEquals("", IntentRouter.fastCommand("不要上一首", favorites(), direct));
    }

    @Test public void fastCommandUsesConfiguredFavorites() {
        Map<String, String> direct = directCommands();
        assertEquals("播放中央一台",
                IntentRouter.fastCommand("打开新闻台", favorites(), direct));
        assertEquals("播放中央一台", IntentRouter.fastCommand("新闻台", favorites(), direct));
        assertEquals("播放中央一台",
                IntentRouter.fastCommand("我想看新闻台", favorites(), direct));
        assertEquals("", IntentRouter.fastCommand("打开新闻台", null, direct));
        assertEquals("", IntentRouter.fastCommand("别打开新闻台", favorites(), direct));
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

    @Test public void nativeSubcommandAllowsModelCorrectionWithoutVerbatimAsrMatch() {
        assertTrue(IntentRouter.allowsNativeSubcommand(
                "给我放一首借我谢成花的借我", "我想听谢春花的借我", true));
        assertTrue(IntentRouter.allowsNativeSubcommand(
                "我想看电剧西游记", "我想看电视剧西游记", true));
        assertTrue(IntentRouter.allowsNativeSubcommand(
                "打开影视苍", "打开影视仓", true));

        assertFalse(IntentRouter.allowsNativeSubcommand(
                "不要播放谢春花的借我", "我想听谢春花的借我", true));
        assertFalse(IntentRouter.allowsNativeSubcommand(
                "播放谢春花的借我", "关闭蓝牙", true));
        assertFalse(IntentRouter.allowsNativeSubcommand(
                "我想听河南坠子", "打开戏曲多多", false));
        assertTrue(IntentRouter.allowsNativeSubcommand(
                "我想听河南坠子", "打开戏曲多多", true));
    }

    @Test public void neverForwardsScreenActionsVerbatimToNativeService() {
        assertFalse(IntentRouter.mayFallback("按一下确定"));
        assertFalse(IntentRouter.mayFallback("点击播放按钮"));
        assertFalse(IntentRouter.mayFallback("帮我看看屏幕上是什么"));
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
        assertFalse(IntentRouter.wantsMemory("不要记住我的偏好"));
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

    @Test public void readBackMatchesOnlyWholeReadOnlyPhrases() {
        for (String text : new String[]{"再说一遍", "再念一遍", "刚才说什么", "我没听清",
                "请再说一遍", "帮我再念一遍"}) {
            assertEquals(text, IntentRouter.RepeatKind.REPEAT_SPEECH,
                    IntentRouter.repeatRequest(text));
        }
        for (String text : new String[]{"刚才那个再显示一下", "再显示一下",
                "再看一下刚才的回答", "帮我再显示一下"}) {
            assertEquals(text, IntentRouter.RepeatKind.REDISPLAY,
                    IntentRouter.repeatRequest(text));
        }
    }

    @Test public void readBackNeverCapturesNewActionsNegationsOrCompoundRequests() {
        for (String text : new String[]{"再来一遍", "再播放一遍", "再点一次", "重新查天气",
                "别再说一遍", "再说一遍然后打开日历", "再说一遍然后打开日历和天气",
                "再显示一下然后打开日历", "不说一遍", "", null}) {
            assertNull(text, IntentRouter.repeatRequest(text));
        }
    }

    @Test public void prefetchesOnlyObviousCurrentLocationWeather() {
        assertEquals("today", IntentRouter.informationRequest("今天天气怎么样").argument);
        assertEquals("tomorrow", IntentRouter.informationRequest("帮我查一下明天天气").argument);
        assertEquals("day_after_tomorrow",
                IntentRouter.informationRequest("后天天气如何").argument);
        assertEquals(IntentRouter.InformationRequest.Kind.WEATHER,
                IntentRouter.informationRequest("我们这里天气怎么样").kind);
        assertEquals(null, IntentRouter.informationRequest("北京天气怎么样"));
        assertEquals(null, IntentRouter.informationRequest("成都明天天气"));
        assertEquals(null, IntentRouter.informationRequest("今天空气质量怎么样"));
        assertEquals(null, IntentRouter.informationRequest("不要查天气"));
        assertEquals(null, IntentRouter.informationRequest("查天气然后打开日历"));
    }

    @Test public void prefetchesOnlyInformationNewsRequests() {
        assertEquals("latest", IntentRouter.informationRequest("查新闻").argument);
        assertEquals("latest", IntentRouter.informationRequest("最近新闻").argument);
        assertEquals("important", IntentRouter.informationRequest("今天有什么头条").argument);
        assertEquals("finance", IntentRouter.informationRequest("播报财经新闻").argument);
        assertEquals("world", IntentRouter.informationRequest("最近国际新闻").argument);
        assertEquals("society", IntentRouter.informationRequest("今天社会新闻").argument);
        assertEquals(null, IntentRouter.informationRequest("打开新闻台"));
        assertEquals(null, IntentRouter.informationRequest("播放新闻联播"));
        assertEquals(null, IntentRouter.informationRequest("看新闻"));
        assertEquals(null, IntentRouter.informationRequest("查科技新闻"));
        assertEquals(null, IntentRouter.informationRequest("查天气和新闻"));
    }
}
