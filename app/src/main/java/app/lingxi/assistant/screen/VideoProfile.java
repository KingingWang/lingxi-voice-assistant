package app.lingxi.assistant.screen;

/**
 * Adapter interface for a verified video app. Production construction also checks the exact
 * application version; tests inject a synthetic profile.
 */
public interface VideoProfile {
    boolean supports(String packageName);

    /**
     * Exact app/version evidence also reviewed for model-free outer search/navigation.
     * Unreviewed adapters keep the model-driven fallback and never inherit this fast path.
     */
    default boolean allowsDeterministicOuterLoop() { return false; }

    /** Explicitly verified home-only landing after a native search; default is no retry. */
    default boolean isVerifiedHomePage(ScreenFacts facts) { return false; }

    /** Fixed diagnostic categories only; never includes visible text or resource values. */
    default String homePageState(ScreenFacts facts) {
        return isVerifiedHomePage(facts) ? "ready" : "structure_mismatch";
    }

    /** A recognized search page whose result cards have not become readable yet. */
    default boolean isSearchPending(ScreenFacts facts) { return false; }

    /** Only an exact, device-reviewed dismissible notice may return true. */
    default boolean isDismissibleNotice(ScreenFacts facts) { return false; }

    boolean isVerifiedResultsPage(ScreenFacts facts);

    boolean isVerifiedDetailPage(ScreenFacts facts);

    boolean isVerifiedFullscreen(ScreenFacts facts);

    /** Only an adapter with verified playback evidence may return YES. */
    boolean isPreviewPlaying(ScreenFacts facts, ScreenFacts.Candidate preview);

    /** One deterministic, verified result; exact duplicate cards may be treated as equivalent. */
    ScreenFacts.Candidate uniqueResult(ScreenFacts facts, String targetTitle, String contentType);

    /** A verified scrollable results grid; coordinates are derived locally, never by the model. */
    default ScreenFacts.Candidate resultsScroll(ScreenFacts facts) { return null; }

    /** Whether one upward page reveals earlier results hidden by a retained grid offset. */
    default boolean shouldRevealEarlierResults(ScreenFacts facts) { return false; }

    /** Unique preview node; static covers and ambiguous blank areas must return null. */
    ScreenFacts.Candidate previewNode(ScreenFacts facts);

    /** A unique first episode can start playback before the preview is attached. */
    default ScreenFacts.Candidate firstEpisode(ScreenFacts facts) { return null; }

    PlaybackEvidence playbackEvidence(ScreenFacts facts);

    default TargetEvidence targetEvidence(ScreenFacts facts, String targetTitle, String contentType) {
        return TargetEvidence.UNKNOWN;
    }

    /** Exact/numeric-edition title evidence, independent of incomplete genre metadata. */
    default boolean hasTargetTitle(ScreenFacts facts, String targetTitle) { return false; }

    /** Fixed, text-free adapter diagnostics; never includes screen or target content. */
    default String unrecognizedPageState(ScreenFacts facts) {
        return "unrecognized page";
    }

    enum PlaybackEvidence { YES, NO, UNKNOWN }
    enum TargetEvidence { YES, NO, UNKNOWN }
}
