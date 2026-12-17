package app.lingxi.assistant.assistant;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.lingxi.assistant.screen.ActionFeedback;
import app.lingxi.assistant.screen.ChangeKind;
import app.lingxi.assistant.screen.ScreenFacts;

/**
 * Bounded per-task execution notebook: submitted logical actions, stable page fingerprints,
 * first-time milestones and failure summaries. It never stores raw screen text, screenshots,
 * model messages or cross-task state, and it is not an authorization source.
 */
final class TaskNotebook {
    enum Gate { ALLOW, HANDOFF, REVIEW_ONLY, STOP }
    enum Dispatch { NOT_SENT, IN_FLIGHT, SENT, UNKNOWN, REJECTED }

    private static final int MAX_STEPS = 8;
    private static final int MAX_PAGES = 6;
    private static final int MAX_MILESTONES = 4;
    private static final int MAX_FAILURES = 2;
    private static final int MAX_CHANGES = 4;

    private final long generation;
    /** Exact task-local safety registry: rolling diagnostics may never authorize a replay. */
    private final java.util.Set<String> submittedKeys = new java.util.LinkedHashSet<>();
    /** Bounded diagnostic window; it is not consulted for repeat authorization. */
    private final List<String> recentSubmittedKeys = new ArrayList<>();
    private final List<Integer> settledSteps = new ArrayList<>();
    private final java.util.Set<Integer> settledStepIds = new java.util.HashSet<>();
    private final Deque<String> stablePages = new ArrayDeque<>(MAX_PAGES);
    private final List<String> milestones = new ArrayList<>();
    private final List<ChangeKind> recentChanges = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private final Map<Integer, Dispatch> dispatches = new LinkedHashMap<>();
    private final Map<Integer, PendingReview> pendingReviews = new LinkedHashMap<>();
    private int stepSequence;

    TaskNotebook(long generation) {
        this.generation = generation;
    }

    /** Diagnostic generation only; never used for authorization. */
    long generation() {
        return generation;
    }

    /** Page + logical target + action type. Node ids and tool call ids are excluded. */
    static String actionKey(String pageKey, String targetKey, String actionType) {
        if (pageKey == null || targetKey == null || actionType == null) return "";
        String key = pageKey + "|" + targetKey + "|" + actionType;
        return key.length() <= 160 ? key : key.substring(0, 160);
    }

    /** Pre-action gate: repeats, A-B-A-B traps and no-progress streaks fail closed. */
    Gate beforeAction(String pageKey, String targetKey, String actionType) {
        String key = actionKey(pageKey, targetKey, actionType);
        if (key.isEmpty() || pageKey.trim().isEmpty() || targetKey.trim().isEmpty()
                || actionType.trim().isEmpty()) {
            return Gate.STOP;
        }
        if (submittedKeys.contains(key)) return Gate.REVIEW_ONLY;
        // A result title must not be tapped again merely because its page fingerprint changed.
        if ("TAP_RESULT".equals(actionType) && hasTargetAction(targetKey, actionType)) {
            return Gate.REVIEW_ONLY;
        }
        if (isAbabTrap() || hasConsecutiveNoProgress()) return Gate.REVIEW_ONLY;
        return Gate.ALLOW;
    }

    /** Records one submission; a repeated logical action is rejected before budget spend. */
    boolean recordAction(String pageKey, String targetKey, String actionType,
                         String nextPageKey) {
        if (beforeAction(pageKey, targetKey, actionType) != Gate.ALLOW) return false;
        String key = actionKey(pageKey, targetKey, actionType);
        submittedKeys.add(key);
        recentSubmittedKeys.add(key);
        if (recentSubmittedKeys.size() > MAX_STEPS) recentSubmittedKeys.remove(0);
        recordPage(nextPageKey);
        return true;
    }

    void markDispatch(int stepId, Dispatch dispatch) {
        if (stepId <= 0 || dispatch == null || settledSteps.contains(stepId)) return;
        dispatches.put(stepId, dispatch);
        while (dispatches.size() > MAX_STEPS) {
            dispatches.remove(dispatches.keySet().iterator().next());
        }
    }

    /** Retain only bounded, text-free before-page facts until the next model response. */
    void pendingReview(int stepId, ScreenFacts before, ActionFeedback.ChangeType actionType) {
        if (stepId <= 0 || before == null || settledSteps.contains(stepId)) return;
        pendingReviews.put(stepId, new PendingReview(
                ActionFeedback.Summary.from(before), actionType));
        while (pendingReviews.size() > MAX_STEPS) {
            pendingReviews.remove(pendingReviews.keySet().iterator().next());
        }
    }

    ReviewCandidate prepareReview(ScreenFacts after) {
        if (pendingReviews.isEmpty() || after == null) return null;
        Map.Entry<Integer, PendingReview> pending = pendingReviews.entrySet().iterator().next();
        ActionFeedback.Summary end = ActionFeedback.Summary.from(after);
        ChangeKind change = ActionFeedback.classifySummaries(
                pending.getValue().actionType, pending.getValue().before, end);
        return new ReviewCandidate(pending.getKey(), change, end);
    }

    boolean commitReview(ReviewCandidate candidate) {
        if (candidate == null || !pendingReviews.containsKey(candidate.stepId)
                || !settleStep(candidate.stepId)) return false;
        pendingReviews.remove(candidate.stepId);
        recordChange(candidate.change);
        recordPage(candidate.after.pageKey());
        return true;
    }

    void discardReview(int stepId) {
        pendingReviews.remove(stepId);
    }

    boolean hasSubmitted(String actionKey) {
        return actionKey != null && submittedKeys.contains(actionKey);
    }

    /** Repeated result taps or searches stay blocked even when node ids change. */
    boolean hasActionType(String actionType) {
        if (actionType == null) return false;
        String suffix = "|" + actionType;
        for (String key : submittedKeys) {
            if (key.endsWith(suffix)) return true;
        }
        return false;
    }

    private boolean hasTargetAction(String targetKey, String actionType) {
        String suffix = "|" + targetKey + "|" + actionType;
        for (String key : submittedKeys) {
            if (key.endsWith(suffix)) return true;
        }
        return false;
    }

    void recordPage(String fingerprint) {
        if (fingerprint == null || fingerprint.isEmpty()) return;
        if (!stablePages.isEmpty() && stablePages.peekLast().equals(fingerprint)) return;
        stablePages.addLast(fingerprint);
        while (stablePages.size() > MAX_PAGES) stablePages.removeFirst();
    }

    /** Only first-time milestones count as progress; revisits do not. */
    void recordMilestone(String milestone) {
        if (milestone != null && !milestone.isEmpty() && !milestones.contains(milestone)
                && milestones.size() < MAX_MILESTONES) {
            milestones.add(milestone);
            // A new milestone is evidence of real progress; old oscillation history cannot
            // keep blocking the next verified step.
            stablePages.clear();
            recentChanges.clear();
        }
    }

    boolean hasMilestone(String milestone) {
        return milestone != null && milestones.contains(milestone);
    }

    void recordEvidence(OutcomePolicy.Evidence evidence) {
        if (evidence == null) return;
        if (evidence.target == OutcomePolicy.TriState.YES) {
            recordMilestone(VideoSkill.MILESTONE_MATCHED);
        }
        if (evidence.detail == OutcomePolicy.TriState.YES) {
            recordMilestone(VideoSkill.MILESTONE_DETAIL);
        }
        if (evidence.fullscreen == OutcomePolicy.TriState.YES) {
            recordMilestone(VideoSkill.MILESTONE_FULLSCREEN);
        }
        if (evidence.playing == OutcomePolicy.TriState.YES) {
            recordMilestone(VideoSkill.MILESTONE_PLAYBACK);
        }
    }

    void recordChange(ChangeKind kind) {
        if (kind == null) return;
        recentChanges.add(kind);
        if (recentChanges.size() > MAX_CHANGES) recentChanges.remove(0);
    }

    boolean hasConsecutiveNoProgress() {
        if (recentChanges.size() < 2) return false;
        int n = recentChanges.size();
        return noProgress(recentChanges.get(n - 1)) && noProgress(recentChanges.get(n - 2));
    }

    private static boolean noProgress(ChangeKind kind) {
        return kind == ChangeKind.NO_CHANGE || kind == ChangeKind.FOCUS_CHANGED
                || kind == ChangeKind.UNKNOWN || kind == ChangeKind.BOUNDARY;
    }

    /** A→B→A→B without a new milestone means the loop is oscillating, not progressing. */
    boolean isAbabTrap() {
        if (stablePages.size() < 4 || milestones.size() >= stablePages.size()) return false;
        List<String> pages = new ArrayList<>(stablePages);
        int n = pages.size();
        return pages.get(n - 4).equals(pages.get(n - 2))
                && pages.get(n - 3).equals(pages.get(n - 1))
                && !pages.get(n - 4).equals(pages.get(n - 3));
    }

    void recordFailure(String reason) {
        if (reason != null && !reason.isEmpty()) {
            failures.add(reason);
            if (failures.size() > MAX_FAILURES) failures.remove(0);
        }
    }

    boolean hasFailed(String reason) {
        return failures.contains(reason);
    }

    /** HTTP retries, repeated frame reads and late callbacks settle a step at most once. */
    boolean settleStep(int stepId) {
        if (stepId <= 0 || !settledStepIds.add(stepId)) return false;
        settledSteps.add(stepId);
        if (settledSteps.size() > MAX_STEPS) settledSteps.remove(0);
        return true;
    }

    int nextStepId() {
        return ++stepSequence;
    }

    int settledCount() {
        return settledSteps.size();
    }

    void clear() {
        submittedKeys.clear();
        recentSubmittedKeys.clear();
        settledSteps.clear();
        settledStepIds.clear();
        stablePages.clear();
        milestones.clear();
        recentChanges.clear();
        failures.clear();
        dispatches.clear();
        pendingReviews.clear();
        stepSequence = 0;
    }

    static final class ReviewCandidate {
        final int stepId;
        final ChangeKind change;
        private final ActionFeedback.Summary after;

        ReviewCandidate(int stepId, ChangeKind change, ActionFeedback.Summary after) {
            this.stepId = stepId;
            this.change = change;
            this.after = after;
        }

        ChangeKind change() { return change; }
        String pageKey() { return after.pageKey(); }
    }

    private static final class PendingReview {
        final ActionFeedback.Summary before;
        final ActionFeedback.ChangeType actionType;

        PendingReview(ActionFeedback.Summary before, ActionFeedback.ChangeType actionType) {
            this.before = before;
            this.actionType = actionType;
        }
    }
}
