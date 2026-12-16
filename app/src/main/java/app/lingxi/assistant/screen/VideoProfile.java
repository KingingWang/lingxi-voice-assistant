package app.lingxi.assistant.screen;

/**
 * Adapter interface for a verified video app. Production implementations are empty until
 * target-device verification. Tests inject a synthetic profile.
 */
public interface VideoProfile {
    boolean supports(String packageName);

    /** Explicitly verified home-only landing after a native search; default is no retry. */
    default boolean isVerifiedHomePage(ScreenFacts facts) { return false; }

    boolean isVerifiedResultsPage(ScreenFacts facts);

    boolean isVerifiedDetailPage(ScreenFacts facts);

    boolean isVerifiedFullscreen(ScreenFacts facts);

    /** Only an adapter with verified playback evidence may return YES. */
    boolean isPreviewPlaying(ScreenFacts facts, ScreenFacts.Candidate preview);

    /** Exact title + content-type match; null when zero or multiple candidates match. */
    ScreenFacts.Candidate uniqueResult(ScreenFacts facts, String targetTitle, String contentType);

    /** Unique preview node; static covers and ambiguous blank areas must return null. */
    ScreenFacts.Candidate previewNode(ScreenFacts facts);

    PlaybackEvidence playbackEvidence(ScreenFacts facts);

    default TargetEvidence targetEvidence(ScreenFacts facts, String targetTitle, String contentType) {
        return TargetEvidence.UNKNOWN;
    }

    enum PlaybackEvidence { YES, NO, UNKNOWN }
    enum TargetEvidence { YES, NO, UNKNOWN }
}
