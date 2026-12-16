package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ContentRoutingTest {
    @Test public void operaContentUsesScreenInsteadOfSharjeck() {
        assertTrue(ContentRouting.isOperaRequest("播放河南坠子并全屏播放"));
        assertTrue(ContentRouting.isOperaRequest("我想听豫剧"));
        assertTrue(ContentRouting.isOperaRequest("找一个京剧看看"));
    }

    @Test public void musicVideoAndWeatherKeepExistingRouting() {
        assertFalse(ContentRouting.isOperaRequest("播放周杰伦的晴天"));
        assertFalse(ContentRouting.isOperaRequest("我想看西游记"));
        assertFalse(ContentRouting.isOperaRequest("今天天气怎么样"));
    }

    @Test public void openingOperaAppAloneCanStillUseSharjeckNavigation() {
        assertFalse(ContentRouting.isOperaRequest("打开戏曲多多"));
        assertFalse(ContentRouting.isOperaRequest("请帮我打开戏曲多多"));
        assertFalse(ContentRouting.isOperaRequest("麻烦启动一下戏曲多多吧"));
        assertFalse(ContentRouting.isOperaRequest("我想进入戏曲多多"));
        assertTrue(ContentRouting.isOperaRequest("打开戏曲多多播放河南坠子"));
        assertTrue(ContentRouting.isOperaRequest("请帮我打开戏曲多多播放河南坠子"));
        assertTrue(ContentRouting.isOperaAppLaunchOnly("请帮我打开戏曲多多"));
        assertFalse(ContentRouting.isOperaAppLaunchOnly("打开戏曲多多播放河南坠子"));
        assertFalse(ContentRouting.isOperaAppLaunchOnly("播放河南坠子"));
    }

    @Test public void operaKnowledgeQuestionsDoNotForceTheVisualFlow() {
        assertFalse(ContentRouting.isOperaRequest("豫剧起源于哪里"));
        assertFalse(ContentRouting.isOperaRequest("京剧和豫剧有什么区别"));
        assertFalse(ContentRouting.isOperaRequest("什么是黄梅戏"));
    }

    @Test public void politeOperaPlaybackRequestsStayOperaRouted() {
        assertTrue(ContentRouting.isOperaRequest("能不能播放豫剧"));
        assertTrue(ContentRouting.isOperaRequest("请帮我找一个京剧看看"));
        assertTrue(ContentRouting.isOperaRequest("我想听豫剧呢"));
    }
}
