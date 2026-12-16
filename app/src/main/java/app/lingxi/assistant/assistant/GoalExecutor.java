package app.lingxi.assistant.assistant;

import app.lingxi.assistant.feedback.FeedbackEvent;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.screen.ActionFeedback;
import app.lingxi.assistant.screen.ChangeKind;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.screen.ScreenSafety;
import app.lingxi.assistant.util.Json;

/** Runs at most two deterministic video steps on the same worker as the outer loop. */
final class GoalExecutor {
    private static final long STEP_WAIT_MS = 450L;
    private static final long MIN_STEP_REMAINING_MS = 4_000L + STEP_WAIT_MS + 1_800L;

    private final TaskSession task;
    private final TaskRunner.Port port;
    private final VideoSkill skill;
    private final LoopGuard loopGuard;

    GoalExecutor(TaskSession task, TaskRunner.Port port, VideoSkill skill) {
        this.task = task;
        this.port = port;
        this.skill = skill;
        this.loopGuard = new LoopGuard(task.notebook);
    }

    Result run(GoalSpec goal) {
        ScreenFacts facts = port.currentFacts(goal);
        int submitted = 0;
        while (submitted < 2) {
            task.check();
            if (facts == null) return Result.handoff(submitted, "没有可核实的当前页面");
            VideoSkill.Decision decision = skill.next(goal, facts, task.notebook);
            if (decision.kind == VideoSkill.Decision.Kind.COMPLETED) {
                return Result.review(submitted, decision.message, true);
            }
            if (decision.kind == VideoSkill.Decision.Kind.REVIEW) {
                return Result.review(submitted, decision.message, true);
            }
            if (decision.kind == VideoSkill.Decision.Kind.WAIT) {
                return Result.review(submitted, "正在等待搜索结果", true);
            }
            if (decision.kind != VideoSkill.Decision.Kind.TAP_NODE) {
                return Result.handoff(submitted, decision.message);
            }
            if (port.usedActions() >= TaskBudget.MAX_SCREEN_ACTIONS
                    || port.remainingMs() <= MIN_STEP_REMAINING_MS) {
                return Result.review(submitted, "剩余时间不足，已停止后续操作", true);
            }
            if (loopGuard.beforeAction(decision.pageKey, decision.targetKey,
                    decision.actionType) != TaskNotebook.Gate.ALLOW) {
                return Result.review(submitted, "已停止重复操作", true);
            }
            int stepId = task.notebook.nextStepId();
            if (!task.notebook.recordAction(decision.pageKey, decision.targetKey,
                    decision.actionType, "")) {
                return Result.review(submitted, "已停止重复操作", true);
            }
            task.notebook.markDispatch(stepId, TaskNotebook.Dispatch.IN_FLIGHT);
            ToolCall tap = new ToolCall("local-" + stepId, "screen_tap",
                    Json.obj("node_id", String.valueOf(decision.nodeId)));
            long marker = port.markBeforeAction();
            try {
                port.act(tap);
                task.submitted = true;
                submitted++;
                // A new action invalidates earlier detail/fullscreen evidence until a
                // post-action frame verifies it again, especially before the final review.
                task.evidence = OutcomePolicy.Evidence.UNKNOWN_ALL;
                task.notebook.markDispatch(stepId, TaskNotebook.Dispatch.SENT);
            } catch (CancelToken.CancelledException | TaskSession.Expired cancelled) {
                throw cancelled;
            } catch (ScreenSafety.ScreenSafetyException | SecurityException blocked) {
                task.notebook.markDispatch(stepId, TaskNotebook.Dispatch.REJECTED);
                return Result.blocked(submitted);
            } catch (RuntimeException uncertain) {
                task.notebook.markDispatch(stepId, TaskNotebook.Dispatch.UNKNOWN);
                task.dispatchUnknown = true;
                return Result.unknown(submitted);
            } finally {
                port.releaseFrame(false);
            }
            port.progress(FeedbackEvent.Type.WAIT_SCREEN, "");
            task.notebook.pendingReview(stepId, facts, ActionFeedback.ChangeType.TAP);
            port.awaitOutcome(marker, STEP_WAIT_MS, false);
            task.check();
            if (submitted >= 2 || "TAP_PREVIEW".equals(decision.actionType)) {
                // The next outer request owns the final F4 capture; do not capture it twice.
                return Result.review(submitted, "已发送操作，等待最新画面复核", true);
            }
            ScreenFacts after;
            try {
                after = port.captureFacts(goal);
            } catch (CancelToken.CancelledException | TaskSession.Expired cancelled) {
                throw cancelled;
            } catch (ScreenSafety.ScreenSafetyException | SecurityException blocked) {
                return Result.blocked(submitted);
            } catch (RuntimeException unavailable) {
                return Result.handoff(submitted, "本地中间画面不可用");
            }
            task.check();
            TaskNotebook.ReviewCandidate review = task.notebook.prepareReview(after);
            ChangeKind change = review == null ? ChangeKind.UNKNOWN : review.change();
            task.notebook.commitReview(review);
            task.notebook.recordPage(after == null ? "" : after.pageKey());
            if (after == null || change == ChangeKind.UNKNOWN || change == ChangeKind.NO_CHANGE
                    || change == ChangeKind.FOCUS_CHANGED || change == ChangeKind.MISMATCH
                    || change == ChangeKind.BOUNDARY) {
                task.notebook.recordFailure("NO_VERIFIED_PROGRESS");
                return Result.handoff(submitted, "没有确认有效进展");
            }
            if (!after.isCoverageComplete()) return Result.handoff(submitted, "页面扫描不完整");
            task.evidence = skill.evidence(goal, after);
            task.notebook.recordEvidence(task.evidence);
            // A new milestone clears old oscillation history; retain the new page as origin.
            task.notebook.recordPage(after.pageKey());
            facts = after;
        }
        return Result.review(submitted, "已发送操作，等待最新画面复核", true);
    }

    static final class Result {
        enum Kind { REVIEW, HANDOFF, BLOCKED, UNKNOWN }

        final Kind kind;
        final int submitted;
        final String message;
        final boolean reviewOnly;

        private Result(Kind kind, int submitted, String message, boolean reviewOnly) {
            this.kind = kind;
            this.submitted = submitted;
            this.message = message == null ? "" : message;
            this.reviewOnly = reviewOnly;
        }

        static Result review(int submitted, String message, boolean reviewOnly) {
            return new Result(Kind.REVIEW, submitted, message, reviewOnly);
        }

        static Result handoff(int submitted, String message) {
            return new Result(Kind.HANDOFF, submitted, message, false);
        }

        static Result blocked(int submitted) {
            return new Result(Kind.BLOCKED, submitted, "这一步需要您手动处理", true);
        }

        static Result unknown(int submitted) {
            return new Result(Kind.UNKNOWN, submitted, "没能确认指令是否发出", true);
        }

        String toolReply() {
            if (kind == Kind.BLOCKED || kind == Kind.UNKNOWN) return message;
            if (submitted == 0) return message.isEmpty() ? "没有可自动执行的安全步骤" : message;
            return "已发送" + submitted + "次操作，等待最新画面复核";
        }
    }
}
