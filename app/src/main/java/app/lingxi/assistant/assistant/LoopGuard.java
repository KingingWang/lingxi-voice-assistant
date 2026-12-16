package app.lingxi.assistant.assistant;

/**
 * Loop and repeat guard: checks action keys against the per-task notebook before
 * any bridge command. Repeats are blocked before budget consumption.
 */
final class LoopGuard {
    private final TaskNotebook notebook;

    LoopGuard(TaskNotebook notebook) {
        this.notebook = notebook;
    }

    TaskNotebook.Gate beforeAction(String pageKey, String targetKey, String actionType) {
        return notebook.beforeAction(pageKey, targetKey, actionType);
    }

    /** True when this action key was already submitted and must not be resent. */
    boolean shouldBlockRepeat(String actionKey) {
        return notebook.hasSubmitted(actionKey);
    }

    /** True when consecutive no-progress actions have triggered review-only mode. */
    boolean shouldReviewOnly() {
        return notebook.hasConsecutiveNoProgress();
    }

    /** True when the stable page alternation ABAB was detected and no new milestone exists. */
    boolean isAbabTrap() {
        return notebook.isAbabTrap();
    }
}
