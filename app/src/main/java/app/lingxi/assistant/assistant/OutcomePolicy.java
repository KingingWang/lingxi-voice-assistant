package app.lingxi.assistant.assistant;

/** Converts task-local evidence into honest, bounded receipts; it never performs speech. */
final class OutcomePolicy {
    enum TriState { YES, NO, UNKNOWN }

    static final class Evidence {
        static final Evidence UNKNOWN_ALL = new Evidence(
                TriState.UNKNOWN, TriState.UNKNOWN, TriState.UNKNOWN, TriState.UNKNOWN);
        final TriState target, detail, fullscreen, playing;

        Evidence(TriState target, TriState detail, TriState fullscreen, TriState playing) {
            this.target = target;
            this.detail = detail;
            this.fullscreen = fullscreen;
            this.playing = playing;
        }
    }

    private OutcomePolicy() { }

    static String finalReply(TaskSession task, String proposed) {
        if (!task.skillEntered && !task.goalAttempted) return proposed;
        if (task.dispatchUnknown) return "没能确认指令是否发出。";
        Evidence value = task.evidence;
        if (value.target == TriState.YES && value.fullscreen == TriState.YES) {
            return value.playing == TriState.YES ? "已经为您全屏播放。"
                    : "已经进入全屏，还没确认开始播放。";
        }
        if (value.target == TriState.YES && value.detail == TriState.YES) {
            return "已打开节目详情，还没确认播放。";
        }
        if ((task.loopMode.guardsActions() && task.submitted)
                || task.effect == TaskSession.Effect.SENT) {
            return "指令已发出，没能确认结果。";
        }
        if (!task.informationSpeech().isEmpty()) return task.informationSpeech();
        if (task.blockedAny) return "这次没能完成，请换个说法再试。";
        return "这次没能完成，请换个说法再试。";
    }

    static String incomplete(TaskSession task) {
        if (task.dispatchUnknown) {
            return withInformation(task, "没能确认指令是否发出。");
        }
        if (task.loopMode.guardsActions() && task.skillEntered) return finalReply(task, "");
        if (!task.informationSpeech().isEmpty()) {
            if ((task.loopMode.guardsActions() && task.submitted)
                    || task.effect == TaskSession.Effect.SENT) {
                return withInformation(task, "另有指令已发出，但没能确认结果。");
            }
            if (task.blockedAny) return withInformation(task, "另有操作未执行。");
            return task.informationSpeech();
        }
        if ((task.loopMode.guardsActions() && task.submitted)
                || task.effect == TaskSession.Effect.SENT) {
            return "指令已发出，但没能确认结果。";
        }
        if (task.effect == TaskSession.Effect.VERIFIED) return "已记住您的偏好。";
        if (task.effect == TaskSession.Effect.INFO) return "信息已经查到，但没能整理成播报。";
        task.outcome = app.lingxi.assistant.feedback.FeedbackEvent.Type.FAILED;
        return "这次没能完成，请换个说法再试。";
    }

    static String expiry(TaskSession task) {
        if (task.dispatchUnknown) {
            return withInformation(task, "没能确认指令是否发出。");
        }
        if (!task.informationSpeech().isEmpty()) {
            if ((task.loopMode.guardsActions() && task.submitted)
                    || task.effect == TaskSession.Effect.SENT) {
                return withInformation(task, "另有指令已发出，但我还没法确认结果。");
            }
            return task.informationSpeech();
        }
        return (task.loopMode.guardsActions() && task.submitted)
                || task.effect == TaskSession.Effect.SENT
                ? "时间到了，指令已经发出，但我还没法确认结果。"
                : "这次没能在一分钟内完成，请稍后再试。";
    }

    private static String withInformation(TaskSession task, String status) {
        String information = task.informationSpeech();
        if (information.isEmpty()) return status;
        String combined = information + "；" + status;
        return combined.length() <= 240 ? combined : combined.substring(0, 240) + "……";
    }
}
