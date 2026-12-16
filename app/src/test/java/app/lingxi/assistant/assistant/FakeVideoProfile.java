package app.lingxi.assistant.assistant;

import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.screen.VideoProfile;

/** Synthetic-only adapter. It is never referenced by production Android code. */
final class FakeVideoProfile implements VideoProfile {
    @Override public boolean supports(String packageName) {
        return "test.video".equals(packageName);
    }

    @Override public boolean isVerifiedResultsPage(ScreenFacts facts) {
        return facts.page() == ScreenFacts.Page.SEARCH_RESULTS;
    }

    @Override public boolean isVerifiedHomePage(ScreenFacts facts) {
        return facts.page() == ScreenFacts.Page.UNKNOWN && hasLabel(facts, "影视首页");
    }

    @Override public boolean isVerifiedDetailPage(ScreenFacts facts) {
        return facts.page() == ScreenFacts.Page.VIDEO_DETAIL;
    }

    @Override public boolean isVerifiedFullscreen(ScreenFacts facts) {
        return facts.page() == ScreenFacts.Page.FULLSCREEN;
    }

    @Override public boolean isPreviewPlaying(ScreenFacts facts, ScreenFacts.Candidate preview) {
        return preview != null && preview.nodeId() == 7 && hasLabel(facts, "预览播放中");
    }

    @Override public ScreenFacts.Candidate uniqueResult(
            ScreenFacts facts, String targetTitle, String contentType) {
        ScreenFacts.Candidate match = null;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (!candidate.clickable() || !candidate.enabled() || !candidate.visible()
                    || !GoalSpec.sameTitle(candidate.text(), targetTitle)
                    || !contentType.equals(candidate.contentType())) continue;
            if (match != null) return null;
            match = candidate;
        }
        return match;
    }

    @Override public ScreenFacts.Candidate previewNode(ScreenFacts facts) {
        ScreenFacts.Candidate preview = null;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (!candidate.clickable() || !candidate.enabled() || !candidate.visible()
                    || candidate.nodeId() != 7) continue;
            if (preview != null) return null;
            preview = candidate;
        }
        return preview;
    }

    @Override public PlaybackEvidence playbackEvidence(ScreenFacts facts) {
        if (hasLabel(facts, "缓冲") || hasLabel(facts, "播放失败")) return PlaybackEvidence.NO;
        return isVerifiedFullscreen(facts) && hasLabel(facts, "播放中")
                ? PlaybackEvidence.YES : PlaybackEvidence.UNKNOWN;
    }

    @Override public TargetEvidence targetEvidence(
            ScreenFacts facts, String targetTitle, String contentType) {
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (GoalSpec.sameTitle(candidate.text(), targetTitle)
                    && contentType.equals(candidate.contentType())) return TargetEvidence.YES;
        }
        return TargetEvidence.UNKNOWN;
    }

    private static boolean hasLabel(ScreenFacts facts, String label) {
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (candidate.containsLabel(label)) return true;
        }
        return false;
    }
}
