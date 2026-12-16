package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;

import app.lingxi.assistant.screen.NodeIndex;
import app.lingxi.assistant.screen.ScreenFacts;

import static org.junit.Assert.assertEquals;

public final class VideoSkillTest {
    private final GoalSpec goal = GoalSpec.fromUser("找电视剧西游记全屏播放");
    private final VideoSkill skill = new VideoSkill(new FakeVideoProfile());

    private static NodeIndex.Node node(int id, String text, String description) {
        return new NodeIndex.Node(id, text, description, true, 0, 0, 200, 100);
    }

    private static ScreenFacts facts(String pkg, NodeIndex.Node... nodes) {
        return ScreenFacts.from(new NodeIndex(Arrays.asList(nodes), true, false,
                new ArrayList<int[]>()), pkg, 1, 1000, 600);
    }

    @Test public void onlyUniqueExactTypeMatchCanOpenDetail() {
        ScreenFacts unique = facts("test.video", node(1, "搜索", ""),
                node(12, "西游记", "电视剧"));
        assertEquals(VideoSkill.Decision.Kind.TAP_NODE,
                skill.next(goal, unique, new TaskNotebook(1L)).kind);
        ScreenFacts ambiguous = facts("test.video", node(1, "搜索", ""),
                node(12, "西游记", ""), node(13, "西游记", ""));
        assertEquals(VideoSkill.Decision.Kind.HANDOFF,
                skill.next(goal, ambiguous, new TaskNotebook(1L)).kind);
        assertEquals(VideoSkill.Decision.Kind.HANDOFF,
                skill.next(goal, facts("unknown.app", node(12, "西游记", "电视剧")),
                        new TaskNotebook(1L)).kind);
    }

    @Test public void blankOrWrongTargetNeverBecomesPlaybackEvidence() {
        ScreenFacts blank = facts("test.video", node(7, "", ""),
                node(10, "西游记", "电视剧"));
        assertEquals(VideoSkill.Decision.Kind.HANDOFF,
                skill.next(goal, blank, new TaskNotebook(1L)).kind);
        ScreenFacts wrongFullscreen = facts("test.video", node(1, "退出全屏", ""),
                node(2, "播放中", ""), node(3, "别的节目", "电视剧"));
        assertEquals(VideoSkill.Decision.Kind.REVIEW,
                skill.next(goal, wrongFullscreen, new TaskNotebook(1L)).kind);
    }

    @Test public void disabledOrInvisibleResultCannotAuthorizeAnInnerLoopTap() {
        NodeIndex.Node disabled = new NodeIndex.Node(12, "西游记", "电视剧", true,
                false, false, false, true, 0, 0, 200, 100);
        NodeIndex.Node invisible = new NodeIndex.Node(13, "西游记", "电视剧", true,
                false, false, true, false, 0, 0, 200, 100);
        assertEquals(VideoSkill.Decision.Kind.HANDOFF,
                skill.next(goal, facts("test.video", node(1, "搜索", ""), disabled),
                        new TaskNotebook(1L)).kind);
        assertEquals(VideoSkill.Decision.Kind.HANDOFF,
                skill.next(goal, facts("test.video", node(1, "搜索", ""), invisible),
                        new TaskNotebook(1L)).kind);
    }
}
