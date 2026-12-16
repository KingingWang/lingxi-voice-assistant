package app.lingxi.assistant.assistant;

import app.lingxi.assistant.feedback.FeedbackEvent;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.screen.ActionFeedback;
import app.lingxi.assistant.screen.ChangeKind;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.screen.ScreenSafety;
import app.lingxi.assistant.util.Json;

/** Runs at most four deterministic steps, including notice/result/episode confirmation. */
final class GoalExecutor {
    private static final long STEP_WAIT_MS = 450L;
    static final long MIN_STEP_REMAINING_MS = 4_000L + STEP_WAIT_MS + 1_800L;
    private static final long SEARCH_WAIT_MS = 3_000L;
    private static final long DETAIL_WAIT_MS = 6_000L;
    private static final long SEARCH_POLL_MS = 250L;
    private static final int MAX_SEARCH_PROBES = 2;
    private static final int MAX_DETAIL_PROBES = 24;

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
        return runFrom(goal, facts);
    }

    /** Rebind the page after the sole notice-recovery native search, then resume locally. */
    Result runAfterNativeSearch(GoalSpec goal) {
        try {
            port.captureFacts(goal);
        } catch (CancelToken.CancelledException | TaskSession.Expired cancelled) {
            throw cancelled;
        } catch (ScreenSafety.ScreenSafetyException | SecurityException blocked) {
            return Result.blocked(0);
        } catch (RuntimeException unavailable) {
            return Result.handoff(0, "补搜后的画面暂不可用");
        }
        return run(goal);
    }

    private Result runFrom(GoalSpec goal, ScreenFacts facts) {
        int submitted = 0;
        int searchProbes = 0;
        long searchDeadline = 0L;
        while (submitted < 4) {
            task.check();
            if (facts == null) return Result.handoff(submitted, "没有可核实的当前页面");
            VideoSkill.Decision decision = skill.next(goal, facts, task.notebook);
            Result terminal = terminalResult(goal, facts, submitted);
            if (terminal != null) return terminal;
            if (decision.kind == VideoSkill.Decision.Kind.COMPLETED) {
                return Result.review(submitted, decision.message, true);
            }
            if (decision.kind == VideoSkill.Decision.Kind.REVIEW) {
                return Result.review(submitted, decision.message, true);
            }
            if (decision.kind == VideoSkill.Decision.Kind.WAIT) {
                long now = task.clock.getAsLong();
                if (searchDeadline == 0L) searchDeadline = now + SEARCH_WAIT_MS;
                long remaining = Math.min(searchDeadline - now,
                        port.remainingMs() - MIN_STEP_REMAINING_MS);
                if (searchProbes >= MAX_SEARCH_PROBES || remaining <= 0L) {
                    return Result.review(submitted, "搜索结果还在加载", true);
                }
                port.progress(FeedbackEvent.Type.WAIT_SCREEN, "");
                port.awaitChange(Math.min(SEARCH_POLL_MS, remaining));
                task.check();
                try {
                    // Waiting probes never capture pixels. Capture only when a ready page
                    // needs a current node binding for an actual guarded action.
                    ScreenFacts probed = port.probeFacts(goal);
                    searchProbes++;
                    task.check();
                    VideoSkill.Decision next = skill.next(goal, probed, task.notebook);
                    facts = (next.kind == VideoSkill.Decision.Kind.TAP_NODE
                            || next.kind == VideoSkill.Decision.Kind.SWIPE
                            || next.kind == VideoSkill.Decision.Kind.KEY_BACK)
                            ? port.captureFacts(goal) : probed;
                } catch (CancelToken.CancelledException | TaskSession.Expired cancelled) {
                    throw cancelled;
                } catch (ScreenSafety.ScreenSafetyException | SecurityException blocked) {
                    return Result.blocked(submitted);
                } catch (RuntimeException unavailable) {
                    return Result.handoff(submitted, "本地搜索画面不可用");
                }
                continue;
            }
            if (decision.kind != VideoSkill.Decision.Kind.TAP_NODE
                    && decision.kind != VideoSkill.Decision.Kind.SWIPE
                    && decision.kind != VideoSkill.Decision.Kind.KEY_BACK) {
                if (submitted == 1 && task.notebook.hasActionType("DISMISS_NOTICE")
                        && skill.canRepeatSearch(facts)) {
                    return Result.noticeDismissed(submitted);
                }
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
            boolean keyBack = decision.kind == VideoSkill.Decision.Kind.KEY_BACK;
            boolean swipe = decision.kind == VideoSkill.Decision.Kind.SWIPE;
            ToolCall action;
            if (keyBack) {
                action = new ToolCall("local-" + stepId, "screen_key",
                        Json.obj("key", "back"));
            } else if (swipe) {
                ScreenFacts.Candidate grid = candidate(facts, decision.nodeId);
                if (grid == null) return Result.handoff(submitted, "结果列表已经变化");
                int x = (grid.left() + grid.right()) / 2;
                int height = grid.bottom() - grid.top();
                boolean earlier = isEarlierResultsScroll(decision.actionType);
                action = new ToolCall("local-" + stepId, "screen_swipe",
                        Json.obj("x1", x, "y1", grid.top() + height * (earlier ? 1 : 3) / 4,
                                "x2", x, "y2", grid.top() + height * (earlier ? 3 : 1) / 4));
            } else {
                action = new ToolCall("local-" + stepId, "screen_tap",
                        Json.obj("node_id", String.valueOf(decision.nodeId)));
            }
            long marker = port.markBeforeAction();
            try {
                port.act(action);
                task.submitted = true;
                submitted++;
                // A new action invalidates earlier detail/fullscreen evidence until a
                // post-action frame verifies it again, especially before the final review.
                task.evidence = OutcomePolicy.Evidence.UNKNOWN_ALL;
                task.notebook.markDispatch(stepId, TaskNotebook.Dispatch.SENT);
                if (isResultAction(decision.actionType)) {
                    // The adapter already proved this exact result before dispatch. Selection
                    // is the target-matched milestone even on adapters that expose title/type
                    // evidence only on detail pages; clear stale top/focus wait history so the
                    // one required activation cannot be mistaken for an A-B/no-progress loop.
                    task.notebook.recordMilestone(VideoSkill.MILESTONE_MATCHED);
                }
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
            task.notebook.pendingReview(stepId, facts, keyBack
                    ? ActionFeedback.ChangeType.KEY : swipe
                    ? ActionFeedback.ChangeType.SWIPE : ActionFeedback.ChangeType.TAP);
            port.awaitOutcome(marker, STEP_WAIT_MS, false);
            task.check();
            if (isPlaybackAction(decision.actionType)) {
                if ("ACTIVATE_FIRST_EPISODE".equals(decision.actionType)) {
                    try {
                        // Activation may open either the small preview or the full player.
                        // Wait without pixels until one is recognizable; the next fresh frame
                        // alone decides whether TAP_PREVIEW is still needed or review is done.
                        ScreenFacts settled = awaitFirstPlayback(goal, facts);
                        Result completed = terminalResult(goal, settled, submitted);
                        if (completed != null) return completed;
                        VideoSkill.Decision next = skill.next(goal, settled, task.notebook);
                        if (next.kind != VideoSkill.Decision.Kind.TAP_NODE
                                || !"TAP_PREVIEW".equals(next.actionType)) {
                            // This activation is already dispatched and needs no further safe
                            // local action. Let the player finish loading after the assistant
                            // returns, but never describe that pending state as fullscreen.
                            return Result.playbackPending(submitted);
                        }
                    } catch (CancelToken.CancelledException | TaskSession.Expired cancelled) {
                        throw cancelled;
                    } catch (ScreenSafety.ScreenSafetyException | SecurityException blocked) {
                        return Result.blocked(submitted);
                    } catch (RuntimeException unavailable) {
                        return Result.handoff(submitted, "本地播放画面不可用");
                    }
                }
                // The next outer request owns the final F4 capture; do not capture it twice.
                return Result.review(submitted, "已发送操作，等待最新画面复核", true);
            }
            ScreenFacts after;
            try {
                after = port.captureFacts(goal);
                if (after != null && facts.packageName().equals(after.packageName())
                        && isResultAction(decision.actionType) && isDetailTransition(after)
                        && (skill.next(goal, after, task.notebook).kind
                        == VideoSkill.Decision.Kind.HANDOFF
                        || skill.next(goal, after, task.notebook).kind
                        == VideoSkill.Decision.Kind.WAIT)) {
                    after = awaitDetail(goal, after);
                }
                    if (submitted >= 4 && "TAP_FIRST_EPISODE".equals(decision.actionType)
                            && after != null) {
                        // A fourth-step focus tap can precede player attachment, including a
                        // short page with no usable labels. Never spend the shared fifth action
                        // activating that episode again: wait without pixels for any verified
                        // terminal player or the one safe TAP_PREVIEW continuation.
                        after = awaitFirstPlayback(goal, after);
                    }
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
            if (after != null) {
                if (!after.isCoverageComplete()) {
                    return Result.handoff(submitted, "页面扫描不完整");
                }
                task.evidence = skill.evidence(goal, after);
                // Verified target/detail evidence is progress, not another A-B-A-B revisit.
                // Record it before the next gate so an old pattern cannot block the preview.
                task.notebook.recordEvidence(task.evidence);
                task.notebook.recordPage(after.pageKey());
            }
            VideoSkill.Decision next = skill.next(goal, after, task.notebook);
            Result completed = terminalResult(goal, after, submitted);
            if (completed != null) return completed;
            port.trace("goal_review page=" + (after == null ? "null" : after.page().name())
                    + " change=" + change + " next=" + next.kind
                    + " action=" + next.actionType);
            if ("DISMISS_NOTICE".equals(decision.actionType) && submitted == 1
                    && skill.canRepeatSearch(after)) {
                // A modal notice and the underlying home have unrelated page fingerprints.
                // The verified home structure, not CHANGE/MISMATCH, authorizes the sole retry.
                return Result.noticeDismissed(submitted);
            }
            if ("TAP_FIRST_EPISODE".equals(decision.actionType)
                    && !"ACTIVATE_FIRST_EPISODE".equals(next.actionType)) {
                // The first tap may either only move focus (then a verified second activation
                // is allowed) or open the player/loading surface. In the latter case the local
                // loop must stop here; the next outer frame owns the final playback review.
                return Result.review(submitted, "已发送操作，等待最新画面复核", true);
            }
            boolean samePackage = after != null
                    && facts.packageName().equals(after.packageName());
            boolean focusedResult = "TAP_RESULT".equals(decision.actionType)
                    && change == ChangeKind.FOCUS_CHANGED && samePackage
                    && next.kind == VideoSkill.Decision.Kind.TAP_NODE
                    && "ACTIVATE_RESULT".equals(next.actionType);
            boolean focusedEpisode = "TAP_FIRST_EPISODE".equals(decision.actionType)
                    && samePackage && next.kind == VideoSkill.Decision.Kind.TAP_NODE
                    && "ACTIVATE_FIRST_EPISODE".equals(next.actionType);
            boolean reachedDetail = ("TAP_RESULT".equals(decision.actionType)
                    || "ACTIVATE_RESULT".equals(decision.actionType)) && samePackage
                    && ((next.kind == VideoSkill.Decision.Kind.TAP_NODE
                    && isPlaybackEntryAction(next.actionType))
                    || next.kind == VideoSkill.Decision.Kind.WAIT);
            boolean earlierResultsSettled = isEarlierResultsScroll(decision.actionType)
                    && samePackage && (next.kind == VideoSkill.Decision.Kind.TAP_NODE
                    || next.kind == VideoSkill.Decision.Kind.SWIPE);
            if (after == null || change == ChangeKind.UNKNOWN || change == ChangeKind.NO_CHANGE
                    || change == ChangeKind.FOCUS_CHANGED || change == ChangeKind.MISMATCH
                    || change == ChangeKind.BOUNDARY) {
                if (!focusedResult && !focusedEpisode && !reachedDetail
                        && !earlierResultsSettled) {
                    task.notebook.recordFailure("NO_VERIFIED_PROGRESS");
                    return Result.handoff(submitted, "没有确认有效进展");
                }
            }
            facts = after;
        }
        return Result.review(submitted, "已发送操作，等待最新画面复核", true);
    }

    /** A result activation may expose an empty DetailActivity before its player is attached. */
    private ScreenFacts awaitDetail(GoalSpec goal, ScreenFacts transitional) {
        ScreenFacts current = transitional;
        long deadline = task.clock.getAsLong() + DETAIL_WAIT_MS;
        for (int probe = 0; probe < MAX_DETAIL_PROBES; probe++) {
            long remaining = Math.min(deadline - task.clock.getAsLong(),
                    port.remainingMs() - MIN_STEP_REMAINING_MS);
            if (remaining <= 0L) return current;
            port.progress(FeedbackEvent.Type.WAIT_SCREEN, "");
            port.awaitChange(Math.min(SEARCH_POLL_MS, remaining));
            task.check();
            ScreenFacts probed = port.probeFacts(goal);
            task.check();
            if (probed == null) return null;
            current = probed;
            if (!transitional.packageName().equals(probed.packageName())) return probed;
            VideoSkill.Decision next = skill.next(goal, probed, task.notebook);
            if (next.kind == VideoSkill.Decision.Kind.TAP_NODE
                    && isPlaybackEntryAction(next.actionType)) {
                return port.captureFacts(goal);
            }
            if (next.kind == VideoSkill.Decision.Kind.WAIT && isDetailTransition(probed)) {
                // Result search and detail/player loading have different meanings. The detail
                // transition owns this separate existing six-second no-pixels budget; do not
                // spend the earlier two search probes or hand a loading player to a read-only
                // model when the next fresh frame can safely authorize TAP_PREVIEW.
                continue;
            }
            if (next.kind != VideoSkill.Decision.Kind.HANDOFF
                    || !isDetailTransition(probed)) {
                return probed;
            }
        }
        return current;
    }

    /** A complete target/fullscreen fact set is already a safe final receipt; no model needed. */
    private Result terminalResult(GoalSpec goal, ScreenFacts facts, int submitted) {
        OutcomePolicy.Evidence evidence = skill.evidence(goal, facts);
        if (evidence.target != OutcomePolicy.TriState.YES
                || evidence.fullscreen != OutcomePolicy.TriState.YES) {
            return null;
        }
        task.evidence = evidence;
        task.notebook.recordEvidence(evidence);
        task.notebook.recordPage(facts.pageKey());
        return Result.completed(submitted, OutcomePolicy.finalReply(task, ""));
    }

    ScreenFacts awaitFirstPlayback(GoalSpec goal, ScreenFacts transitional) {
        return awaitFirstPlayback(goal, transitional, MIN_STEP_REMAINING_MS);
    }

    ScreenFacts awaitFirstPlayback(GoalSpec goal, ScreenFacts transitional, long reserveMs) {
        ScreenFacts current = transitional;
        if (current != null) {
            VideoSkill.Decision immediate = skill.next(goal, current, task.notebook);
            if (canConfirmFocusedFirstEpisode(immediate)) {
                // A focused first episode already has one deterministic confirmation left.
                // Waiting for playback here would strand a four-step run before that action.
                return current;
            }
        }
        long deadline = task.clock.getAsLong() + DETAIL_WAIT_MS;
        for (int probe = 0; probe < MAX_DETAIL_PROBES; probe++) {
            long remaining = Math.min(deadline - task.clock.getAsLong(),
                    port.remainingMs() - reserveMs);
            if (remaining <= 0L) return current;
            port.progress(FeedbackEvent.Type.WAIT_SCREEN, "");
            port.awaitChange(Math.min(SEARCH_POLL_MS, remaining));
            task.check();
            ScreenFacts probed = port.probeFacts(goal);
            task.check();
            if (probed == null) return null;
            current = probed;
            VideoSkill.Decision next = skill.next(goal, probed, task.notebook);
            OutcomePolicy.Evidence evidence = skill.evidence(goal, probed);
            if (next.kind == VideoSkill.Decision.Kind.COMPLETED
                    || next.kind == VideoSkill.Decision.Kind.REVIEW
                    && evidence.fullscreen == OutcomePolicy.TriState.YES
                    || next.kind == VideoSkill.Decision.Kind.TAP_NODE
                    && ("TAP_PREVIEW".equals(next.actionType)
                    || canConfirmFocusedFirstEpisode(next))) {
                return probed;
            }
            boolean stillTransitioning = next.kind == VideoSkill.Decision.Kind.WAIT
                    || next.kind == VideoSkill.Decision.Kind.REVIEW
                    && evidence.detail == OutcomePolicy.TriState.YES
                    || next.kind == VideoSkill.Decision.Kind.TAP_NODE
                    && "ACTIVATE_FIRST_EPISODE".equals(next.actionType)
                    || next.kind == VideoSkill.Decision.Kind.HANDOFF
                    && skill.isUnverifiedPage(probed);
            if (!stillTransitioning) {
                return probed;
            }
        }
        return current;
    }

    private boolean canConfirmFocusedFirstEpisode(VideoSkill.Decision decision) {
        return decision.kind == VideoSkill.Decision.Kind.TAP_NODE
                && "ACTIVATE_FIRST_EPISODE".equals(decision.actionType)
                && task.notebook.hasActionType("TAP_FIRST_EPISODE")
                && !task.notebook.hasActionType("ACTIVATE_FIRST_EPISODE");
    }

    private static ScreenFacts.Candidate candidate(ScreenFacts facts, int nodeId) {
        if (facts == null) return null;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (candidate.nodeId() == nodeId) return candidate;
        }
        return null;
    }

    private static boolean isDetailTransition(ScreenFacts facts) {
        return facts.page() == ScreenFacts.Page.UNKNOWN
                || facts.page() == ScreenFacts.Page.VIDEO_DETAIL
                || facts.page() == ScreenFacts.Page.SEARCH_RESULTS;
    }

    private static boolean isResultAction(String actionType) {
        return "TAP_RESULT".equals(actionType) || "ACTIVATE_RESULT".equals(actionType);
    }

    private static boolean isEarlierResultsScroll(String actionType) {
        return "SCROLL_RESULTS_EARLIER".equals(actionType);
    }

    private static boolean isPlaybackAction(String actionType) {
        return "TAP_PREVIEW".equals(actionType) || "ACTIVATE_FIRST_EPISODE".equals(actionType);
    }

    private static boolean isPlaybackEntryAction(String actionType) {
        return "TAP_FIRST_EPISODE".equals(actionType) || isPlaybackAction(actionType);
    }

    static final class Result {
        enum Kind { REVIEW, HANDOFF, BLOCKED, UNKNOWN, COMPLETED, PLAYBACK_PENDING }

        final Kind kind;
        final int submitted;
        final String message;
        final boolean reviewOnly;
        final boolean noticeOnly;

        private Result(Kind kind, int submitted, String message, boolean reviewOnly) {
            this(kind, submitted, message, reviewOnly, false);
        }

        private Result(Kind kind, int submitted, String message, boolean reviewOnly,
                       boolean noticeOnly) {
            this.kind = kind;
            this.submitted = submitted;
            this.message = message == null ? "" : message;
            this.reviewOnly = reviewOnly;
            this.noticeOnly = noticeOnly;
        }

        static Result review(int submitted, String message, boolean reviewOnly) {
            return new Result(Kind.REVIEW, submitted, message, reviewOnly);
        }

        static Result completed(int submitted, String message) {
            return new Result(Kind.COMPLETED, submitted, message, true);
        }

        static Result playbackPending(int submitted) {
            return new Result(Kind.PLAYBACK_PENDING, submitted, "播放指令已发出，请稍等。", true);
        }

        static Result handoff(int submitted, String message) {
            return new Result(Kind.HANDOFF, submitted, message, false);
        }

        static Result noticeDismissed(int submitted) {
            return new Result(Kind.HANDOFF, submitted,
                    "公告已关闭，请在已核实首页原样补搜一次", false, true);
        }

        static Result blocked(int submitted) {
            return new Result(Kind.BLOCKED, submitted, "这一步需要您手动处理", true);
        }

        static Result unknown(int submitted) {
            return new Result(Kind.UNKNOWN, submitted, "没能确认指令是否发出", true);
        }

        String toolReply() {
            if (kind == Kind.BLOCKED || kind == Kind.UNKNOWN || kind == Kind.COMPLETED
                    || kind == Kind.PLAYBACK_PENDING) {
                return message;
            }
            if (noticeOnly) return message;
            if (submitted == 0) return message.isEmpty() ? "没有可自动执行的安全步骤" : message;
            return "已发送" + submitted + "次操作，等待最新画面复核";
        }
    }
}
