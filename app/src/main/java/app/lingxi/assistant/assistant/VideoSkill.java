package app.lingxi.assistant.assistant;

import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.screen.VideoProfile;

/**
 * Pure decision skill for the first verified video path: search result → detail → fullscreen.
 * No screen access, no model calls, no side effects. Returns at most one next action and
 * always requires a verified application profile for every automatic step.
 */
final class VideoSkill {
    static final String MILESTONE_MATCHED = "target_matched";
    static final String MILESTONE_DETAIL = "detail_confirmed";
    static final String MILESTONE_FULLSCREEN = "fullscreen_confirmed";
    static final String MILESTONE_PLAYBACK = "playback_confirmed";

    private final VideoProfile profile;

    VideoSkill(VideoProfile profile) {
        this.profile = profile;
    }

    boolean canRepeatSearch(ScreenFacts facts) {
        return profile != null && facts != null && facts.isCoverageComplete()
                && !facts.hasError() && profile.supports(facts.packageName())
                && profile.isVerifiedHomePage(facts);
    }

    String homeRetryState(ScreenFacts facts) {
        if (profile == null) return "no_adapter";
        if (facts == null) return "no_facts";
        if (!facts.isCoverageComplete()) return "partial";
        if (facts.hasError()) return "page_error";
        if (!profile.supports(facts.packageName())) return "unsupported_app";
        return profile.homePageState(facts);
    }

    boolean isUnverifiedPage(ScreenFacts facts) {
        return facts != null && profile != null && profile.supports(facts.packageName())
                && !profile.isVerifiedHomePage(facts)
                && !profile.isVerifiedResultsPage(facts)
                && !profile.isVerifiedDetailPage(facts)
                && !profile.isVerifiedFullscreen(facts);
    }

    /** Only a search/result/detail/player page proves that the native search was consumed. */
    boolean hasSearchEvidence(ScreenFacts facts) {
        if (profile == null || facts == null || !facts.isCoverageComplete()
                || !profile.supports(facts.packageName()) || profile.isVerifiedHomePage(facts)) {
            return false;
        }
        return profile.isSearchPending(facts) || profile.isVerifiedResultsPage(facts);
    }

    Decision next(GoalSpec goal, ScreenFacts facts, TaskNotebook notebook) {
        if (goal == null || facts == null || notebook == null || profile == null) {
            return Decision.handoff("missing context");
        }
        if (!facts.isCoverageComplete()) return Decision.handoff("incomplete scan");
        if (!profile.supports(facts.packageName())) return Decision.handoff("unsupported app");
        if (profile.isDismissibleNotice(facts)) {
            return Decision.back(facts.pageKey(), "startup_notice", "DISMISS_NOTICE");
        }
        if (facts.hasError()) return Decision.handoff("page error");
        if (profile.isVerifiedFullscreen(facts)) {
            if (profile.targetEvidence(facts, goal.title, goal.contentType.name())
                    != VideoProfile.TargetEvidence.YES) {
                return Decision.review("还不能确认是当前节目");
            }
            if (profile.playbackEvidence(facts) == VideoProfile.PlaybackEvidence.YES) {
                return Decision.completed("已经为您全屏播放。");
            }
            return Decision.review("已经进入全屏，还没确认开始播放。");
        }

        if (facts.page() == ScreenFacts.Page.SEARCH_LOADING
                || profile.isSearchPending(facts)) return Decision.waitForChange();

        if (profile.isVerifiedDetailPage(facts)) {
            VideoProfile.TargetEvidence targetEvidence = profile.targetEvidence(
                    facts, goal.title, goal.contentType.name());
            if (targetEvidence == VideoProfile.TargetEvidence.NO) {
                return Decision.handoff("detail target mismatch");
            }
            ScreenFacts.Candidate preview = profile.previewNode(facts);
            boolean previewReady = actionable(preview)
                    && profile.isPreviewPlaying(facts, preview);
            if (targetEvidence == VideoProfile.TargetEvidence.UNKNOWN
                    && !(previewReady && profile.hasTargetTitle(facts, goal.title))) {
                return Decision.handoff("detail target unverified");
            }
            ScreenFacts.Candidate episode = previewReady
                    ? null : profile.firstEpisode(facts);
            if (!previewReady && !actionable(episode)) {
                return Decision.handoff("no verified playback entry");
            }
            String page = facts.pageKey();
            String actionType = previewReady ? "TAP_PREVIEW"
                    : episode.focused() || episode.selected()
                    ? "ACTIVATE_FIRST_EPISODE" : "TAP_FIRST_EPISODE";
            String target = (previewReady ? "preview:" : "first_episode:") + Integer.toHexString(
                    GoalSpec.normalizeTitle(goal.title).hashCode());
            if (notebook.beforeAction(page, target, actionType) != TaskNotebook.Gate.ALLOW) {
                return Decision.review("已停止重复操作。");
            }
            ScreenFacts.Candidate playback = previewReady ? preview : episode;
            return Decision.tapNode(playback.nodeId(), page, target, actionType);
        }

        if (profile.isVerifiedResultsPage(facts)) {
            ScreenFacts.Candidate result = profile.uniqueResult(
                    facts, goal.title, goal.contentType.name());
            if (actionable(result) && profile.shouldRevealEarlierResults(facts)
                    && !notebook.hasActionType("SCROLL_RESULTS_EARLIER")
                    && !notebook.hasActionType("SCROLL_RESULTS")) {
                ScreenFacts.Candidate grid = profile.resultsScroll(facts);
                if (scrollable(grid)) {
                    String page = facts.pageKey();
                    String target = "results_earlier";
                    String actionType = "SCROLL_RESULTS_EARLIER";
                    if (notebook.beforeAction(page, target, actionType)
                            != TaskNotebook.Gate.ALLOW) {
                        return Decision.review("已停止重复操作。");
                    }
                    return Decision.swipe(grid.nodeId(), page, target, actionType);
                }
            }
            if (!actionable(result)) {
                ScreenFacts.Candidate grid = notebook.hasActionType("SCROLL_RESULTS")
                        ? null : profile.resultsScroll(facts);
                if (!scrollable(grid)) {
                    return Decision.handoff("ambiguous or missing result");
                }
                String page = facts.pageKey();
                String target = "results";
                String actionType = "SCROLL_RESULTS";
                if (notebook.beforeAction(page, target, actionType)
                        != TaskNotebook.Gate.ALLOW) {
                    return Decision.review("已停止重复操作。");
                }
                return Decision.swipe(grid.nodeId(), page, target, actionType);
            }
            String page = facts.pageKey();
            String target = "result:" + Integer.toHexString(
                    GoalSpec.normalizeTitle(goal.title).hashCode());
            String actionType = result.focused() || result.selected()
                    ? "ACTIVATE_RESULT" : "TAP_RESULT";
            if (notebook.beforeAction(page, target, actionType) != TaskNotebook.Gate.ALLOW) {
                return Decision.review("已停止重复操作。");
            }
            return Decision.tapNode(result.nodeId(), page, target, actionType);
        }

        return Decision.handoff(profile.unrecognizedPageState(facts));
    }

    private static boolean actionable(ScreenFacts.Candidate candidate) {
        return candidate != null && candidate.clickable() && candidate.enabled()
                && candidate.visible() && candidate.nodeId() >= 0;
    }

    private static boolean scrollable(ScreenFacts.Candidate candidate) {
        return candidate != null && candidate.enabled() && candidate.visible()
                && candidate.nodeId() >= 0;
    }

    OutcomePolicy.Evidence evidence(GoalSpec goal, ScreenFacts facts) {
        if (goal == null || facts == null || profile == null
                || !profile.supports(facts.packageName())) {
            return OutcomePolicy.Evidence.UNKNOWN_ALL;
        }
        OutcomePolicy.TriState target = state(profile.targetEvidence(
                facts, goal.title, goal.contentType.name()));
        OutcomePolicy.TriState detail = target == OutcomePolicy.TriState.YES
                && profile.isVerifiedDetailPage(facts)
                ? OutcomePolicy.TriState.YES : OutcomePolicy.TriState.UNKNOWN;
        OutcomePolicy.TriState fullscreen = target == OutcomePolicy.TriState.YES
                && profile.isVerifiedFullscreen(facts)
                ? OutcomePolicy.TriState.YES : OutcomePolicy.TriState.UNKNOWN;
        OutcomePolicy.TriState playing = fullscreen == OutcomePolicy.TriState.YES
                ? state(profile.playbackEvidence(facts)) : OutcomePolicy.TriState.UNKNOWN;
        return new OutcomePolicy.Evidence(target, detail, fullscreen, playing);
    }

    private static OutcomePolicy.TriState state(VideoProfile.TargetEvidence value) {
        return value == VideoProfile.TargetEvidence.YES ? OutcomePolicy.TriState.YES
                : value == VideoProfile.TargetEvidence.NO ? OutcomePolicy.TriState.NO
                : OutcomePolicy.TriState.UNKNOWN;
    }

    private static OutcomePolicy.TriState state(VideoProfile.PlaybackEvidence value) {
        return value == VideoProfile.PlaybackEvidence.YES ? OutcomePolicy.TriState.YES
                : value == VideoProfile.PlaybackEvidence.NO ? OutcomePolicy.TriState.NO
                : OutcomePolicy.TriState.UNKNOWN;
    }

    static final class Decision {
        enum Kind { TAP_NODE, SWIPE, KEY_BACK, WAIT, REVIEW, HANDOFF, COMPLETED }

        final Kind kind;
        final int nodeId;
        final String pageKey;
        final String targetKey;
        final String actionType;
        final String message;

        private Decision(Kind kind, int nodeId, String pageKey, String targetKey,
                         String actionType, String message) {
            this.kind = kind;
            this.nodeId = nodeId;
            this.pageKey = pageKey == null ? "" : pageKey;
            this.targetKey = targetKey == null ? "" : targetKey;
            this.actionType = actionType == null ? "" : actionType;
            this.message = message == null ? "" : message;
        }

        static Decision tapNode(int nodeId, String pageKey, String targetKey, String actionType) {
            return new Decision(Kind.TAP_NODE, nodeId, pageKey, targetKey, actionType, "");
        }

        static Decision swipe(int nodeId, String pageKey, String targetKey, String actionType) {
            return new Decision(Kind.SWIPE, nodeId, pageKey, targetKey, actionType, "");
        }

        static Decision back(String pageKey, String targetKey, String actionType) {
            return new Decision(Kind.KEY_BACK, -1, pageKey, targetKey, actionType, "");
        }

        static Decision waitForChange() {
            return new Decision(Kind.WAIT, -1, "", "", "", "");
        }

        static Decision review(String message) {
            return new Decision(Kind.REVIEW, -1, "", "", "", message);
        }

        static Decision handoff(String message) {
            return new Decision(Kind.HANDOFF, -1, "", "", "", message);
        }

        static Decision completed(String message) {
            return new Decision(Kind.COMPLETED, -1, "", "", "", message);
        }
    }
}
