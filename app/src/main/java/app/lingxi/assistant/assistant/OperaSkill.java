package app.lingxi.assistant.assistant;

import app.lingxi.assistant.feedback.FeedbackEvent;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.screen.ActionFeedback;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.screen.ScreenSafety;
import app.lingxi.assistant.util.Json;

import java.util.Locale;

/** Deterministic first-launch path for the verified opera category app. */
final class OperaSkill {
    static final String PACKAGE = "com.duoduo.opreatv";
    static final int COMPLETED_ACTIONS = 2;
    private static final long WAIT_MS = 450L;
    private static final long HOME_WAIT_MS = 6_000L;
    private static final long OBSERVE_WINDOW_MS = 1_800L;
    private static final long OBSERVE_RETRY_MS = 250L;
    private static final long MIN_REMAINING_MS = 4_000L + WAIT_MS + OBSERVE_WINDOW_MS;

    private final TaskSession task;
    private final TaskRunner.Port port;
    private final String category;
    private ScreenSafety.ScreenSafetyException lastBlocked;

    private OperaSkill(TaskSession task, TaskRunner.Port port, String category) {
        this.task = task;
        this.port = port;
        this.category = category;
    }

    static String play(TaskRunner.Port port, String user, TaskSession task) {
        String category = category(user);
        if (category.isEmpty()) return "这个戏曲分类还没有适配，请换个具体分类再试。";
        String result = new OperaSkill(task, port, category).run();
        if (result.isEmpty()) task.result(TaskSession.Effect.SENT,
                "已打开戏曲多多，点击" + category + "分类和第一个视频；结果未核实。");
        return result;
    }

    private String run() {
        ScreenFacts home = observeHome();
        if (home == null) return "戏曲应用还没有准备好，请稍后再试。";
        ScreenFacts.Candidate categoryNode = uniqueCategory(home);
        if (categoryNode == null) return "没有在戏曲多多找到" + category + "，请换个说法再试。";
        if (!act(categoryNode.nodeId(), home, "TAP_CATEGORY")) {
            return "没能安全点击" + category + "，请再试一次。";
        }
        ScreenFacts categoryPage = observeCategoryPage(home);
        if (categoryPage == null || !PACKAGE.equals(categoryPage.packageName())
                || !categoryPage.isCoverageComplete()
                || categoryPage.contentKey().equals(home.contentKey())
                        && categorySelected(home)) {
            return "点击" + category + "后没能确认画面变化，请再试一次。";
        }
        ScreenFacts.Candidate video = firstVideo(categoryPage);
        if (video == null) return "没能确认" + category + "下方的视频，请再试一次。";
        if (!act(video.nodeId(), categoryPage, "TAP_VIDEO")) {
            return "这次没能完成视频点击。";
        }
        return "";
    }

    private ScreenFacts observeHome() {
        long deadline = task.clock.getAsLong() + HOME_WAIT_MS;
        ScreenFacts latest = null;
        while (true) {
            task.check();
            try {
                ScreenFacts probed = probeFacts();
                if (uniqueCategory(probed) != null) {
                    port.observe();
                    latest = port.currentFacts(null);
                    if (probed.windowId() == latest.windowId()
                            && uniqueCategory(latest) != null) {
                        return latest;
                    }
                }
            } catch (ScreenSafety.ScreenSafetyException | SecurityException blocked) {
                throw blocked;
            } catch (CancelToken.CancelledException | TaskSession.Expired stopped) {
                throw stopped;
            } catch (RuntimeException unavailable) {
                latest = null;
                port.trace("opera home capture unavailable");
            }
            long remaining = deadline - task.clock.getAsLong();
            port.trace("opera home retryMs=" + Math.max(0L, remaining));
            if (remaining <= 0) {
                if (lastBlocked != null) throw lastBlocked;
                return latest;
            }
            port.releaseFrame(false);
            port.awaitChange(Math.min(OBSERVE_RETRY_MS, remaining));
        }
    }

    private ScreenFacts observeCategoryPage(ScreenFacts home) {
        long retryDeadline = -1L;
        ScreenFacts latest = null;
        while (true) {
            task.check();
            ScreenFacts probed = probeFacts();
            if (categoryPageReady(home, probed)) {
                latest = captureFacts();
                if (categoryPageReady(home, latest)) return latest;
            }
            if (retryDeadline < 0) retryDeadline = task.clock.getAsLong() + OBSERVE_WINDOW_MS;
            long remaining = retryDeadline - task.clock.getAsLong();
            if (remaining <= 0) {
                if (lastBlocked != null) throw lastBlocked;
                return latest;
            }
            port.releaseFrame(false);
            port.awaitChange(Math.min(OBSERVE_RETRY_MS, remaining));
        }
    }

    private boolean categoryPageReady(ScreenFacts home, ScreenFacts facts) {
        if (facts == null || !PACKAGE.equals(facts.packageName())
                || !facts.isCoverageComplete()) {
            return false;
        }
        boolean selectionChanged = categorySelected(facts) && !categorySelected(home);
        return (selectionChanged || !facts.contentKey().equals(home.contentKey()))
                && firstVideo(facts) != null;
    }

    private ScreenFacts.Candidate uniqueCategory(ScreenFacts facts) {
        if (facts == null || !PACKAGE.equals(facts.packageName()) || !facts.isCoverageComplete()) {
            return null;
        }
        ScreenFacts.Candidate match = null;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (actionable(candidate) && category.equals(normalize(candidate.text()))) {
                if (match != null) return null;
                match = candidate;
            }
        }
        return match;
    }

    private ScreenFacts.Candidate firstVideo(ScreenFacts facts) {
        if (facts == null || !PACKAGE.equals(facts.packageName()) || !facts.isCoverageComplete()
                || facts.isLoading() || facts.hasError()) {
            return null;
        }
        ScreenFacts.Candidate selectedCategory = selectedCategory(facts);
        if (selectedCategory == null) return null;
        ScreenFacts.Candidate video = null;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            String label = candidate.text() + " " + candidate.description();
            if (!actionable(candidate) || candidate.nodeId() == selectedCategory.nodeId()
                    || candidate.top() < selectedCategory.bottom()) {
                continue;
            }
            if (label.contains(category) || label.contains("豫剧") || label.contains("戏曲")
                    || label.matches(".*(剧|戏|坠子|曲艺|选段|唱段|专辑|演唱会).*")
                    || label.matches(".*第\\s*[0-9一二三四五六七八九十百]+\\s*[集场折].*")
                    || label.matches(".*\\d{1,2}:\\d{2}.*")) {
                video = candidate;
                break;
            }
        }
        return video;
    }

    private ScreenFacts.Candidate selectedCategory(ScreenFacts facts) {
        if (facts == null) return null;
        for (ScreenFacts.Candidate candidate : facts.candidates()) {
            if (actionable(candidate) && candidate.selected()
                    && category.equals(normalize(candidate.text()))) {
                return candidate;
            }
        }
        return null;
    }

    private boolean categorySelected(ScreenFacts facts) {
        return selectedCategory(facts) != null;
    }

    private boolean act(int nodeId, ScreenFacts facts, String actionType) {
        task.check();
        if (facts == null
                || port.remainingMs() <= MIN_REMAINING_MS) {
            return false;
        }
        LoopGuard guard = new LoopGuard(task.notebook);
        String page = facts.pageKey();
        String target = "opera:" + category + ":" + actionType;
        if (guard.beforeAction(page, target, actionType) != TaskNotebook.Gate.ALLOW) {
            return false;
        }
        int stepId = task.notebook.nextStepId();
        if (!task.notebook.recordAction(page, target, actionType, "")) return false;
        task.notebook.markDispatch(stepId, TaskNotebook.Dispatch.IN_FLIGHT);
        long marker = port.markBeforeAction();
        task.beginSideEffect();
        try {
            port.act(new ToolCall("local-opera-" + stepId, "screen_tap",
                    Json.obj("node_id", String.valueOf(nodeId))));
            task.endSideEffect(true);
            task.check();
            task.notebook.markDispatch(stepId, TaskNotebook.Dispatch.SENT);
        } catch (CancelToken.CancelledException | TaskSession.Expired stopped) {
            if (stopped instanceof TaskSession.Expired) task.unknown();
            task.endSideEffect(false);
            throw stopped;
        } catch (ScreenSafety.ScreenSafetyException | SecurityException blocked) {
            task.endSideEffect(false);
            task.notebook.markDispatch(stepId, TaskNotebook.Dispatch.REJECTED);
            throw blocked;
        } catch (RuntimeException uncertain) {
            task.endSideEffect(false);
            task.notebook.markDispatch(stepId, TaskNotebook.Dispatch.UNKNOWN);
            task.unknown();
            port.trace("opera action " + actionType + " stopped");
            throw uncertain;
        } finally {
            port.releaseFrame(false);
        }
        task.notebook.pendingReview(stepId, facts, ActionFeedback.ChangeType.TAP);
        port.progress(FeedbackEvent.Type.WAIT_SCREEN, "");
        port.awaitOutcome(marker, WAIT_MS, false);
        task.check();
        return true;
    }

    private ScreenFacts captureFacts() {
        try {
            return port.captureFacts(null);
        } catch (ScreenSafety.ScreenSafetyException | SecurityException blocked) {
            throw blocked;
        } catch (CancelToken.CancelledException | TaskSession.Expired stopped) {
            throw stopped;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private ScreenFacts probeFacts() {
        try {
            ScreenFacts facts = port.probeFacts(null);
            lastBlocked = null;
            return facts;
        } catch (ScreenSafety.ScreenSafetyException blocked) {
            // A splash/login/overlay transition is never captured or acted on. Only wait
            // for a later safe scan; a persistent block is rethrown at the bounded deadline.
            lastBlocked = blocked;
            return null;
        } catch (SecurityException blocked) {
            throw blocked;
        } catch (CancelToken.CancelledException | TaskSession.Expired stopped) {
            throw stopped;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean actionable(ScreenFacts.Candidate candidate) {
        return candidate != null && candidate.clickable() && candidate.enabled() && candidate.visible();
    }

    private static String normalize(String value) {
        if (value == null) return "";
        return value.replaceAll("[\\s《》「」『』]+", "").toLowerCase(Locale.ROOT);
    }

    /** Only explicit category names supported by the verified app are accepted. */
    static String category(String user) {
        String value = GoalSpec.normalizeTitle(user);
        for (String candidate : new String[]{"河南坠子", "黄梅戏", "京剧", "越剧",
                "川剧", "评剧", "秦腔", "粤剧", "豫剧", "二人转"}) {
            if (value.contains(candidate.toLowerCase(Locale.ROOT))) return candidate;
        }
        return "";
    }
}
