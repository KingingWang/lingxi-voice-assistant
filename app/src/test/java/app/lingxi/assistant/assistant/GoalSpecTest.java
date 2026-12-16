package app.lingxi.assistant.assistant;

import org.junit.Test;

import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

public final class GoalSpecTest {
    @Test public void extractsOnlyExplicitFullscreenMovieOrSeriesGoal() {
        GoalSpec goal = GoalSpec.fromUser("帮我找电视剧《西游记》，全屏播放");
        assertNotNull(goal);
        assertEquals("西游记", goal.title);
        assertEquals(GoalSpec.ContentType.TV_SERIES, goal.contentType);
        assertEquals(GoalSpec.ContentType.MOVIE,
                GoalSpec.fromUser("我想看电影《西游记》并全屏").contentType);
        for (String invalid : new String[]{"这部电视剧好看吗", "找电视剧西游记，不要播放",
                "找电视剧西游记全屏，然后关闭蓝牙", "找电视剧西游记第十集全屏", "我想听河南坠子全屏"}) {
            assertNull(invalid, GoalSpec.fromUser(invalid));
        }
    }

    @Test public void modelCannotForgeOrBroadenTheTarget() {
        String user = "帮我找电视剧《西游记》，全屏播放";
        ToolCall valid = new ToolCall("id", "screen_navigate", Json.obj(
                "goal", "PLAY_FULLSCREEN", "title", "西游记", "content_type", "TV_SERIES"));
        assertNotNull(GoalSpec.fromCall(valid, user, "我想看电视剧西游记"));
        for (ToolCall invalid : new ToolCall[]{
                new ToolCall("id", "screen_navigate", Json.obj("goal", "PLAY_FULLSCREEN",
                        "title", "西游记后传", "content_type", "TV_SERIES")),
                new ToolCall("id", "screen_navigate", Json.obj("goal", "PLAY_FULLSCREEN",
                        "title", "西游记", "content_type", "MOVIE")),
                new ToolCall("id", "screen_navigate", Json.obj("goal", "PLAY_FULLSCREEN",
                        "title", "西游记", "content_type", "TV_SERIES", "steps", "tap"))}) {
            assertNull(GoalSpec.fromCall(invalid, user, "我想看电视剧西游记"));
        }
        assertNull(GoalSpec.fromCall(valid, user, "我想看电视剧西游记后传"));
    }
}
