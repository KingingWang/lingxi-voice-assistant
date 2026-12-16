package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import app.lingxi.assistant.screen.NodeIndex;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.screen.VideoProfile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class HuaweiMovieVideoProfileTest {
    private final HuaweiMovieVideoProfile profile = new HuaweiMovieVideoProfile();

    private static NodeIndex.Node node(int id, String text, String resource,
                                       boolean clickable, int left, int top, int right, int bottom) {
        return new NodeIndex.Node(id, text, "", text, "", clickable,
                false, false, true, true, left, top, right, bottom,
                resource.isEmpty() ? "" : HuaweiMovieVideoProfile.PACKAGE + ":id/" + resource);
    }

    private static ScreenFacts facts(List<NodeIndex.Node> nodes) {
        return ScreenFacts.from(new NodeIndex(nodes, true, false, new ArrayList<int[]>()),
                HuaweiMovieVideoProfile.PACKAGE, 1, 1920, 1200);
    }

    private static NodeIndex.Node rawNode(int id, String text, String resourceId) {
        return new NodeIndex.Node(id, text, "", text, "", false,
                false, false, true, true, 0, 0, 800, 400, resourceId);
    }

    private static List<NodeIndex.Node> searchNodes() {
        List<NodeIndex.Node> nodes = new ArrayList<>();
        nodes.add(node(0, "搜索(9/20)", "mSearchTitle", false, 0, 15, 270, 90));
        nodes.add(node(1, "", "mGridViewFilter", false, 270, 105, 1920, 1200));
        return nodes;
    }

    private static void addResult(List<NodeIndex.Node> nodes, int id, String title,
                                  int left, int top) {
        addResult(nodes, id, title, "HD国语", left, top);
    }

    private static void addResult(List<NodeIndex.Node> nodes, int id, String title, String note,
                                  int left, int top) {
        nodes.add(node(id, title + " HD国语", "", true, left, top, left + 321, top + 332));
        nodes.add(node(id + 1, title, "tvName", false,
                left + 1, top + 274, left + 320, top + 331));
        nodes.add(node(id + 1000, note, "tvNote", false,
                left + 1, top + 225, left + 180, top + 260));
    }

    private static List<NodeIndex.Node> detailNodes(String title, String type) {
        return new ArrayList<>(Arrays.asList(
                node(0, title, "tvName", false, 825, 15, 1845, 72),
                node(1, "类型：" + type, "tvType", false, 1177, 80, 1327, 121),
                node(2, "", "previewPlayerBlock", true, 75, 15, 795, 495),
                node(3, "", "previewPlayer", false, 75, 15, 795, 495),
                node(4, "", "mVideoView", false, 75, 15, 795, 495),
                new NodeIndex.Node(5, "", "", "", "", false,
                        false, false, true, false, 75, 15, 795, 495,
                        HuaweiMovieVideoProfile.PACKAGE + ":id/previewPlayerPlace")));
    }

    private static List<NodeIndex.Node> detailBeforePlayer(String title, String type) {
        List<NodeIndex.Node> nodes = detailNodes(title, type);
        nodes.removeIf(candidate -> {
            String id = candidate.getResourceId();
            return id.endsWith("/previewPlayerBlock") || id.endsWith("/previewPlayer")
                    || id.endsWith("/mVideoView");
        });
        return nodes;
    }

    @Test public void firstExactTitleCardWinsOverDuplicateAndLookalikeTitles() {
        List<NodeIndex.Node> nodes = searchNodes();
        addResult(nodes, 2, "红楼梦", 300, 105);
        addResult(nodes, 4, "红楼梦", 625, 105);
        addResult(nodes, 6, "红楼梦第六部：宝玉化石", 950, 105);
        addResult(nodes, 8, "红楼梦87版", 1275, 105);
        ScreenFacts facts = facts(nodes);

        assertTrue(profile.isVerifiedResultsPage(facts));
        ScreenFacts.Candidate selected = profile.uniqueResult(facts, "红楼梦", "TV_SERIES");
        assertNotNull(selected);
        assertEquals(2, selected.nodeId());
        assertNull(profile.uniqueResult(facts, "西游记", "TV_SERIES"));
    }

    @Test public void realResultListKeepsFirstExactTitleInsteadOfLaterTypeNote() {
        List<NodeIndex.Node> nodes = new ArrayList<>();
        nodes.add(node(0, "搜索(9/20)", "mSearchTitle", false, 0, 15, 270, 90));
        nodes.add(node(1, "", "mGridView", false, 270, 105, 1920, 1200));
        addResult(nodes, 2, "红楼梦", "1962年01月01日上映", 300, 105);
        addResult(nodes, 4, "红楼梦", "完结", 625, 105);
        addResult(nodes, 6, "红楼梦1987", 950, 105);
        addResult(nodes, 8, "红楼梦第六部", 1275, 105);
        ScreenFacts facts = facts(nodes);

        assertTrue(profile.isVerifiedResultsPage(facts));
        assertFalse(profile.isSearchPending(facts));
        ScreenFacts.Candidate selected = profile.uniqueResult(facts, "红楼梦", "TV_SERIES");
        assertNotNull(selected);
        assertEquals(2, selected.nodeId());
    }

    @Test public void explicitSeriesNoteCanDisambiguateAGenericHdDuplicate() {
        List<NodeIndex.Node> nodes = searchNodes();
        addResult(nodes, 2, "红楼梦", "HD国语", 300, 105);
        addResult(nodes, 4, "红楼梦", "完结", 625, 105);
        addResult(nodes, 6, "红楼梦1987", "已完结", 950, 105);
        ScreenFacts.Candidate selected = profile.uniqueResult(
                facts(nodes), "红楼梦", "TV_SERIES");
        assertNotNull(selected);
        assertEquals(4, selected.nodeId());

        List<NodeIndex.Node> explicitFirst = searchNodes();
        addResult(explicitFirst, 2, "红楼梦", "1987 · 剧集", 300, 105);
        addResult(explicitFirst, 4, "红楼梦", "完结", 625, 105);
        selected = profile.uniqueResult(facts(explicitFirst), "红楼梦", "TV_SERIES");
        assertNotNull(selected);
        assertEquals(2, selected.nodeId());
    }

    @Test public void searchGridAndTitleAreBothRequiredAndEmptyGridWaits() {
        List<NodeIndex.Node> loading = new ArrayList<>();
        loading.add(node(0, "搜索", "mSearchTitle", false, 0, 15, 270, 90));
        loading.add(node(1, "", "mGridView", false, 270, 105, 1920, 1200));
        assertTrue(profile.isSearchPending(facts(loading)));
        assertFalse(profile.isVerifiedResultsPage(facts(loading)));

        loading.remove(0);
        assertFalse(profile.isSearchPending(facts(loading)));
        addResult(loading, 2, "红楼梦", 300, 105);
        assertFalse(profile.isVerifiedResultsPage(facts(loading)));
        assertNull(profile.uniqueResult(facts(loading), "红楼梦", "TV_SERIES"));

        List<NodeIndex.Node> noGrid = new ArrayList<>();
        noGrid.add(node(0, "搜索", "mSearchTitle", false, 0, 15, 270, 90));
        addResult(noGrid, 2, "红楼梦", 300, 105);
        assertFalse(profile.isVerifiedResultsPage(facts(noGrid)));
    }

    @Test public void onlyTheExactReviewedNoticeCanBeDismissedWithBack() {
        List<NodeIndex.Node> nodes = new ArrayList<>();
        nodes.add(rawNode(0, "", "android:id/parentPanel"));
        nodes.add(rawNode(1, "4.点击空白区域关闭公告", ""));
        ScreenFacts notice = facts(nodes);

        assertTrue(profile.isDismissibleNotice(notice));
        VideoSkill.Decision decision = new VideoSkill(profile).next(
                GoalSpec.fromUser("播放电视剧西游记"), notice, new TaskNotebook(1L));
        assertEquals(VideoSkill.Decision.Kind.KEY_BACK, decision.kind);
        assertEquals("DISMISS_NOTICE", decision.actionType);

        nodes.remove(1);
        assertFalse(profile.isDismissibleNotice(facts(nodes)));
        ScreenFacts wrongPackage = ScreenFacts.from(new NodeIndex(nodes), "other.app",
                1, 1920, 1200);
        assertFalse(profile.isDismissibleNotice(wrongPackage));
    }

    @Test public void noticeCanBeRecognizedWhenAccessibilityOmitsParentPanel() {
        List<NodeIndex.Node> nodes = new ArrayList<>();
        nodes.add(rawNode(0, "1.配置地址 4.点击空白区域关闭公告 QQ群", ""));
        nodes.add(new NodeIndex.Node(1, "更多接口", "", "更多接口", "", true,
                false, false, true, true, 1251, 726, 1371, 807, "android:id/button2"));
        nodes.add(new NodeIndex.Node(2, "【进入QQ群】", "", "【进入QQ群】", "", true,
                false, false, true, true, 1371, 726, 1542, 807, "android:id/button1"));

        assertTrue(profile.isDismissibleNotice(facts(nodes)));
        assertEquals(VideoSkill.Decision.Kind.KEY_BACK, new VideoSkill(profile).next(
                GoalSpec.fromUser("播放电视剧西游记"), facts(nodes), new TaskNotebook(1L)).kind);

        nodes.remove(2);
        assertFalse("one familiar button is not enough to dismiss a dialog",
                profile.isDismissibleNotice(facts(nodes)));
        nodes.add(new NodeIndex.Node(2, "【进入QQ群】", "", "【进入QQ群】", "", true,
                false, false, true, true, 1371, 726, 1542, 807, "android:id/button1"));
        nodes.remove(0);
        assertFalse("familiar buttons without the dismiss instruction stay untouched",
                profile.isDismissibleNotice(facts(nodes)));
    }

    @Test public void verifiedHomeToleratesLateTabsButRejectsSearchAndFilter() {
        List<NodeIndex.Node> nodes = new ArrayList<>();
        nodes.add(node(0, "", "mGridView", false, 0, 98, 1920, 165));
        nodes.add(node(2, "", "mViewPager", false, 0, 165, 1920, 1200));
        assertTrue(profile.isVerifiedHomePage(facts(nodes)));
        assertEquals("ready", profile.homePageState(facts(nodes)));

        nodes.add(node(1, "", "home_tab_container", false, 45, 180, 1874, 315));
        assertTrue(profile.isVerifiedHomePage(facts(nodes)));
        nodes.removeIf(candidate -> candidate.getResourceId().endsWith("/mViewPager"));
        assertFalse(profile.isVerifiedHomePage(facts(nodes)));
        assertEquals("missing_pager", profile.homePageState(facts(nodes)));
        nodes.add(node(2, "", "mViewPager", false, 0, 165, 1920, 1200));
        nodes.add(node(5, "搜索", "mSearchTitle", false, 0, 15, 270, 90));
        assertEquals("search_present", profile.homePageState(facts(nodes)));
        nodes.removeIf(candidate -> candidate.getResourceId().endsWith("/mSearchTitle"));
        nodes.add(node(3, "", "mGridViewFilter", false, 270, 315, 1920, 1200));
        assertEquals("filter_present", profile.homePageState(facts(nodes)));
    }

    @Test public void numericEditionIsOnlyFallbackWhenNoExactTitleExists() {
        List<NodeIndex.Node> nodes = searchNodes();
        addResult(nodes, 2, "红楼梦后传", 300, 105);
        addResult(nodes, 4, "红楼梦87版", 625, 105);
        addResult(nodes, 6, "红楼梦第六部", 950, 105);
        ScreenFacts.Candidate selected = profile.uniqueResult(
                facts(nodes), "红楼梦", "TV_SERIES");
        assertNotNull(selected);
        assertEquals(4, selected.nodeId());

        List<NodeIndex.Node> onlyWrong = searchNodes();
        addResult(onlyWrong, 2, "红楼梦后传", 300, 105);
        addResult(onlyWrong, 4, "红楼梦第六部", 625, 105);
        assertNull(profile.uniqueResult(facts(onlyWrong), "红楼梦", "TV_SERIES"));
    }

    @Test public void missingVisibleTitleOffersOnlyOneVerifiedResultsScroll() {
        List<NodeIndex.Node> nodes = searchNodes();
        addResult(nodes, 2, "新西游记第五季", 300, 105);
        addResult(nodes, 4, "天真派：西游记", 625, 105);
        ScreenFacts firstPage = facts(nodes);
        TaskNotebook notebook = new TaskNotebook(1L);
        VideoSkill skill = new VideoSkill(profile);
        GoalSpec goal = GoalSpec.fromUser("播放电视剧西游记");

        VideoSkill.Decision scroll = skill.next(goal, firstPage, notebook);
        assertEquals("SCROLL_RESULTS", scroll.actionType);
        assertEquals(1, scroll.nodeId);
        assertTrue(notebook.recordAction(scroll.pageKey, scroll.targetKey,
                scroll.actionType, ""));

        VideoSkill.Decision repeated = skill.next(goal, firstPage, notebook);
        assertEquals(VideoSkill.Decision.Kind.HANDOFF, repeated.kind);
    }

    @Test public void exactResultFirstRevealsEarlierRowsHiddenByRetainedGridOffset() {
        List<NodeIndex.Node> nodes = searchNodes();
        addResult(nodes, 2, "红楼梦", "完结", 300, 105);
        ScreenFacts results = facts(nodes);
        TaskNotebook notebook = new TaskNotebook(1L);
        VideoSkill skill = new VideoSkill(profile);
        GoalSpec goal = GoalSpec.fromUser("播放电视剧红楼梦");

        VideoSkill.Decision earlier = skill.next(goal, results, notebook);
        assertEquals(VideoSkill.Decision.Kind.SWIPE, earlier.kind);
        assertEquals("SCROLL_RESULTS_EARLIER", earlier.actionType);
        assertTrue(notebook.recordAction(earlier.pageKey, earlier.targetKey,
                earlier.actionType, ""));

        VideoSkill.Decision selected = skill.next(goal, results, notebook);
        assertEquals(VideoSkill.Decision.Kind.TAP_NODE, selected.kind);
        assertEquals("TAP_RESULT", selected.actionType);
        assertEquals(2, selected.nodeId);

        TaskNotebook afterForwardScroll = new TaskNotebook(1L);
        assertTrue(afterForwardScroll.recordAction(results.pageKey(), "results",
                "SCROLL_RESULTS", ""));
        VideoSkill.Decision afterForward = skill.next(goal, results, afterForwardScroll);
        assertEquals(VideoSkill.Decision.Kind.TAP_NODE, afterForward.kind);
        assertEquals("TAP_RESULT", afterForward.actionType);
    }

    @Test public void verifiedPlayerPreviewIsNotAStaticCover() {
        ScreenFacts detail = facts(detailNodes("红楼梦87版", "电视"));
        ScreenFacts.Candidate preview = profile.previewNode(detail);
        assertNotNull(preview);
        assertTrue(profile.isVerifiedDetailPage(detail));
        assertTrue(profile.isPreviewPlaying(detail, preview));
        assertEquals(VideoProfile.TargetEvidence.YES,
                profile.targetEvidence(detail, "红楼梦", "TV_SERIES"));
        assertEquals(VideoProfile.TargetEvidence.NO,
                profile.targetEvidence(detail, "红楼梦", "MOVIE"));

        List<NodeIndex.Node> cover = detailNodes("红楼梦87版", "电视");
        cover.removeIf(candidate -> candidate.getResourceId().endsWith("/mVideoView"));
        ScreenFacts staticCover = facts(cover);
        assertTrue(profile.isVerifiedDetailPage(staticCover));
        assertFalse(profile.isPreviewPlaying(staticCover, profile.previewNode(staticCover)));

        ScreenFacts genreDetail = facts(detailNodes(
                "红楼梦", "剧情,家庭,古装,国产,国产剧"));
        assertEquals(VideoProfile.TargetEvidence.YES,
                profile.targetEvidence(genreDetail, "红楼梦", "TV_SERIES"));
        assertEquals(VideoProfile.TargetEvidence.NO,
                profile.targetEvidence(genreDetail, "红楼梦", "MOVIE"));
    }

    @Test public void reviewedSeriesDescriptionSupportsDetailWithoutTypeNode() {
        List<NodeIndex.Node> nodes = detailNodes("红楼梦", "国产剧");
        nodes.removeIf(candidate -> candidate.getResourceId().endsWith("/tvType"));
        nodes.add(node(6, "内容简介：国产剧/剧情/爱情/古装/内地/国产", "tvDes",
                false, 825, 170, 1845, 211));
        nodes.add(node(7, "第1集", "tvSeries", false, 75, 592, 358, 667));
        nodes.add(new NodeIndex.Node(8, "第1集", "", "第1集", "", true,
                true, true, true, true, 75, 592, 358, 667, ""));
        ScreenFacts detail = facts(nodes);

        assertTrue(profile.isVerifiedDetailPage(detail));
        assertEquals(VideoProfile.TargetEvidence.YES,
                profile.targetEvidence(detail, "红楼梦", "TV_SERIES"));
        assertEquals(VideoProfile.TargetEvidence.NO,
                profile.targetEvidence(detail, "红楼梦", "MOVIE"));
        VideoSkill.Decision decision = new VideoSkill(profile).next(
                GoalSpec.fromUser("播放电视剧红楼梦"), detail, new TaskNotebook(1L));
        assertEquals(VideoSkill.Decision.Kind.TAP_NODE, decision.kind);
        assertEquals("TAP_PREVIEW", decision.actionType);

        nodes.removeIf(candidate -> candidate.getResourceId().endsWith("/tvDes"));
        ScreenFacts withoutDescription = facts(nodes);
        assertFalse(profile.isVerifiedDetailPage(withoutDescription));
        assertEquals(VideoProfile.TargetEvidence.UNKNOWN,
                profile.targetEvidence(withoutDescription, "红楼梦", "TV_SERIES"));
    }

    @Test public void fullScreenVideoBoundsProveLayoutButNotAdvancingPlayback() {
        List<NodeIndex.Node> nodes = detailNodes("红楼梦87版", "电视");
        nodes.removeIf(candidate -> {
            String id = candidate.getResourceId();
            return id.endsWith("/previewPlayerBlock") || id.endsWith("/previewPlayer")
                    || id.endsWith("/mVideoView");
        });
        nodes.add(node(5, "", "previewPlayer", false, 0, 0, 1920, 1200));
        nodes.add(node(6, "", "mVideoView", false, 0, 0, 1920, 1200));
        ScreenFacts fullscreen = facts(nodes);

        assertTrue(profile.isVerifiedFullscreen(fullscreen));
        assertFalse(profile.isVerifiedDetailPage(fullscreen));
        assertEquals(VideoProfile.TargetEvidence.YES,
                profile.targetEvidence(fullscreen, "红楼梦", "TV_SERIES"));
        assertEquals(VideoProfile.PlaybackEvidence.UNKNOWN,
                profile.playbackEvidence(fullscreen));
        assertNull(profile.previewNode(fullscreen));
    }

    @Test public void fullScreenPlayerContainersMayReportInvisibleAndDisabledOnTheReviewedTvBox() {
        List<NodeIndex.Node> nodes = detailBeforePlayer(
                "西游记", "古装,神话,内地,奇幻,冒险,情,国产");
        nodes.add(node(7, "", "mNumberClassification", false,
                75, 525, 1845, 592));
        nodes.add(new NodeIndex.Node(8, "", "", "", "", false,
                false, false, false, false, 0, 0, 1920, 1200,
                HuaweiMovieVideoProfile.PACKAGE + ":id/previewPlayer"));
        nodes.add(new NodeIndex.Node(9, "", "", "", "", false,
                false, false, false, false, 0, 0, 1920, 1200,
                HuaweiMovieVideoProfile.PACKAGE + ":id/mVideoView"));
        ScreenFacts fullscreen = facts(nodes);

        assertTrue(profile.isVerifiedFullscreen(fullscreen));
        assertEquals(VideoProfile.TargetEvidence.YES,
                profile.targetEvidence(fullscreen, "西游记", "TV_SERIES"));
        assertEquals(VideoProfile.PlaybackEvidence.UNKNOWN,
                profile.playbackEvidence(fullscreen));
        VideoSkill.Decision decision = new VideoSkill(profile).next(
                GoalSpec.fromUser("播放电视剧西游记"), fullscreen, new TaskNotebook(1L));
        assertEquals(VideoSkill.Decision.Kind.REVIEW, decision.kind);
        assertTrue(decision.message.contains("已经进入全屏"));
    }

    @Test public void fullScreenLoadingIsPlaybackFailureEvidenceNotASearchPage() {
        List<NodeIndex.Node> nodes = detailNodes("红楼梦", "国产剧");
        nodes.removeIf(candidate -> {
            String id = candidate.getResourceId();
            return id.endsWith("/previewPlayerBlock") || id.endsWith("/previewPlayer")
                    || id.endsWith("/mVideoView");
        });
        nodes.add(node(5, "", "previewPlayer", false, 0, 0, 1920, 1200));
        nodes.add(node(6, "", "mVideoView", false, 0, 0, 1920, 1200));
        nodes.add(node(7, "正在获取播放信息", "play_load_tip", false,
                291, 305, 579, 354));
        ScreenFacts fullscreen = ScreenFacts.from(new NodeIndex(nodes, true, false,
                new ArrayList<int[]>(), -1, true, false, true),
                HuaweiMovieVideoProfile.PACKAGE, 1, 1920, 1200);

        assertTrue(profile.isVerifiedFullscreen(fullscreen));
        assertEquals(VideoProfile.PlaybackEvidence.NO, profile.playbackEvidence(fullscreen));
        VideoSkill.Decision decision = new VideoSkill(profile).next(
                GoalSpec.fromUser("播放电视剧红楼梦"), fullscreen, new TaskNotebook(1L));
        assertEquals(VideoSkill.Decision.Kind.REVIEW, decision.kind);
        assertTrue(decision.message.contains("已经进入全屏"));
    }

    @Test public void wrongPackageAndUnrelatedBlankPreviewFailClosed() {
        List<NodeIndex.Node> nodes = detailNodes("红楼梦87版", "电视");
        ScreenFacts wrongPackage = ScreenFacts.from(new NodeIndex(nodes), "other.app",
                1, 1920, 1200);
        assertFalse(profile.isVerifiedDetailPage(wrongPackage));
        assertNull(profile.uniqueResult(wrongPackage, "红楼梦", "TV_SERIES"));

        ScreenFacts blank = facts(new ArrayList<>(java.util.Collections.singletonList(
                node(0, "", "", true, 75, 15, 795, 495))));
        assertNull(profile.previewNode(blank));
        assertFalse(profile.isPreviewPlaying(blank, blank.candidates().get(0)));
    }

    @Test public void focusedFirstEpisodeCanStartBeforeThePreviewPlayerIsAttached() {
        List<NodeIndex.Node> nodes = detailBeforePlayer("红楼梦", "国产剧");
        nodes.add(node(6, "第1集", "tvSeries", false, 75, 674, 358, 749));
        nodes.add(new NodeIndex.Node(7, "第1集", "", "第1集", "", true,
                true, true, true, true, 75, 674, 358, 749, ""));
        ScreenFacts detail = facts(nodes);

        assertTrue(profile.isVerifiedDetailPage(detail));
        assertNull(profile.previewNode(detail));
        ScreenFacts.Candidate episode = profile.firstEpisode(detail);
        assertNotNull(episode);
        assertEquals(7, episode.nodeId());
        assertEquals(VideoProfile.TargetEvidence.YES,
                profile.targetEvidence(detail, "红楼梦", "TV_SERIES"));
        VideoSkill.Decision decision = new VideoSkill(profile).next(
                GoalSpec.fromUser("播放电视剧红楼梦"), detail, new TaskNotebook(1L));
        assertEquals(VideoSkill.Decision.Kind.TAP_NODE, decision.kind);
        assertEquals("ACTIVATE_FIRST_EPISODE", decision.actionType);
        assertEquals(7, decision.nodeId);

        nodes.removeIf(candidate -> candidate.getResourceId().endsWith("/previewPlayerPlace"));
        assertTrue(profile.isVerifiedDetailPage(facts(nodes)));
        assertNotNull(profile.firstEpisode(facts(nodes)));
    }

    @Test public void episodeStructureVerifiesSeriesWhenGenreOmitsTheWordTelevision() {
        List<NodeIndex.Node> nodes = detailBeforePlayer("西游记", "古装,神话,内地,奇幻,冒险,情,国产");
        nodes.add(node(6, "第1集", "tvSeries", false, 75, 674, 358, 749));
        nodes.add(new NodeIndex.Node(7, "第1集", "", "第1集", "", true,
                true, true, true, true, 75, 674, 358, 749, ""));
        ScreenFacts detail = facts(nodes);

        assertEquals(VideoProfile.TargetEvidence.YES,
                profile.targetEvidence(detail, "西游记", "TV_SERIES"));
        assertEquals(VideoProfile.TargetEvidence.NO,
                profile.targetEvidence(detail, "西游记", "MOVIE"));
        VideoSkill.Decision decision = new VideoSkill(profile).next(
                GoalSpec.fromUser("播放电视剧西游记"), detail, new TaskNotebook(1L));
        assertEquals("ACTIVATE_FIRST_EPISODE", decision.actionType);
    }

    @Test public void movieQualityLabelsAreNotEpisodeStructure() {
        List<NodeIndex.Node> nodes = detailNodes("红楼梦", "剧情片");
        nodes.add(node(6, "HD国语", "tvSeries", false, 75, 592, 358, 667));
        nodes.add(new NodeIndex.Node(7, "HD国语", "", "HD国语", "", true,
                true, true, true, true, 75, 592, 358, 667, ""));
        ScreenFacts movie = facts(nodes);

        assertTrue(profile.isVerifiedDetailPage(movie));
        assertEquals(VideoProfile.TargetEvidence.NO,
                profile.targetEvidence(movie, "红楼梦", "TV_SERIES"));
        VideoSkill.Decision decision = new VideoSkill(profile).next(
                GoalSpec.fromUser("播放电视剧红楼梦"), movie, new TaskNotebook(1L));
        assertEquals(VideoSkill.Decision.Kind.HANDOFF, decision.kind);
        assertEquals("detail target mismatch", decision.message);
    }

    @Test public void incompleteGenreAllowsOnlyTheExactTitlePlayingPreview() {
        List<NodeIndex.Node> nodes = detailNodes("红楼梦", "爱情,古装,家庭,情,国产");
        nodes.add(node(6, "HD国语", "tvSeries", false, 75, 592, 358, 667));
        nodes.add(node(8, "HD国语", "tvSeries", false, 372, 592, 655, 667));
        ScreenFacts detail = facts(nodes);
        GoalSpec goal = GoalSpec.fromUser("播放电视剧红楼梦");

        assertEquals(VideoProfile.TargetEvidence.UNKNOWN,
                profile.targetEvidence(detail, "红楼梦", "TV_SERIES"));
        assertTrue(profile.hasTargetTitle(detail, "红楼梦"));
        assertNull(profile.firstEpisode(detail));
        VideoSkill.Decision decision = new VideoSkill(profile).next(
                goal, detail, new TaskNotebook(1L));
        assertEquals(VideoSkill.Decision.Kind.TAP_NODE, decision.kind);
        assertEquals("TAP_PREVIEW", decision.actionType);

        List<NodeIndex.Node> wrongTitleNodes = detailNodes("红楼梦后传", "爱情,古装,家庭");
        ScreenFacts wrongTitle = facts(wrongTitleNodes);
        assertEquals(VideoProfile.TargetEvidence.NO,
                profile.targetEvidence(wrongTitle, "红楼梦", "TV_SERIES"));
        assertEquals(VideoSkill.Decision.Kind.HANDOFF, new VideoSkill(profile).next(
                goal, wrongTitle, new TaskNotebook(1L)).kind);
    }

    @Test public void unfocusedFirstEpisodeNeedsConfirmationAndLaterEpisodeIsRejected() {
        List<NodeIndex.Node> nodes = detailBeforePlayer("红楼梦", "国产剧");
        nodes.add(node(6, "1", "tvSeries", false, 75, 674, 358, 749));
        nodes.add(new NodeIndex.Node(7, "1", "", "1", "", true,
                false, false, true, true, 75, 674, 358, 749, ""));
        ScreenFacts.Candidate episode = profile.firstEpisode(facts(nodes));
        assertNotNull(episode);
        VideoSkill.Decision decision = new VideoSkill(profile).next(
                GoalSpec.fromUser("播放电视剧红楼梦"), facts(nodes), new TaskNotebook(1L));
        assertEquals("TAP_FIRST_EPISODE", decision.actionType);

        nodes.remove(nodes.size() - 1);
        nodes.remove(nodes.size() - 1);
        nodes.add(node(6, "第2集", "tvSeries", false, 75, 674, 358, 749));
        nodes.add(new NodeIndex.Node(7, "第2集", "", "第2集", "", true,
                true, true, true, true, 75, 674, 358, 749, ""));
        assertNull(profile.firstEpisode(facts(nodes)));
    }
}
