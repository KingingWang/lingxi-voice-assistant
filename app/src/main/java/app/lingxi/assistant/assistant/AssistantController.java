package app.lingxi.assistant.assistant;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.config.ConversationHistory;
import app.lingxi.assistant.config.MemoryStore;
import app.lingxi.assistant.feedback.FeedbackEvent;
import app.lingxi.assistant.feedback.FeedbackPrivacy;
import app.lingxi.assistant.feedback.FeedbackRuntime;
import app.lingxi.assistant.feedback.FeedbackSink;
import app.lingxi.assistant.info.InformationServices;
import app.lingxi.assistant.info.WeatherResult;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.prompt.PromptAssets;
import app.lingxi.assistant.safety.CommandSafety;
import app.lingxi.assistant.screen.FrameCaptureException;
import app.lingxi.assistant.screen.ScreenController;
import app.lingxi.assistant.skills.SkillCatalog;
import app.lingxi.assistant.sharjeck.SharjeckClient;

/** Android lifecycle and side-effect boundary. TaskRunner owns the routing policy. */
public final class AssistantController {
    public interface StatusListener {
        void onStatus(String status);
    }

    private static final String TAG = "LingxiController";
    /** ASR preview has its own short budget; the command's 60-second window has not started. */
    private static final long PREVIEW_CAPTURE_BUDGET_MS = 6_000L;
    private final TaskGate gate = new TaskGate();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService finalizer = Executors.newSingleThreadExecutor();
    private final ExecutorService captures = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final StatusListener listener;
    private final Context context;
    private final AppSettings settings;
    private final SharjeckClient nativeClient;
    private final NativeSearchGate nativeSearches = new NativeSearchGate(SystemClock::elapsedRealtime);
    private final RecentConversation history = new RecentConversation();
    private final RemoteTools tools = new RemoteTools();
    private final InformationServices information;
    private final Map<String, String> directCommands;
    private final FeedbackSink feedback;
    private long speechSequence;
    private String template, capabilities, guardedPrompt, skillsPrompt;
    private TaskSession current;
    private AndroidPort port;
    private StreamingSpeech speech;
    private boolean closed;

    public AssistantController(Context context, StatusListener listener) {
        this(context, listener, FeedbackSink.NONE);
    }

    public AssistantController(Context context, StatusListener listener, FeedbackSink feedback) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.feedback = feedback == null ? FeedbackSink.NONE : feedback;
        settings = new AppSettings(context);
        nativeClient = new SharjeckClient(context);
        information = new InformationServices(context);
        Map<String, String> commands = Collections.emptyMap();
        try {
            commands = DirectCommandWhitelist.load(context.getAssets());
        } catch (IOException | IllegalArgumentException error) {
            Log.e(TAG, "direct command whitelist unavailable: "
                    + error.getClass().getSimpleName());
        }
        directCommands = commands;
    }

    public synchronized long beginWake() {
        if (closed) return gate.current();
        long generation = gate.begin();
        if (current != null) terminate(true);
        else if (speech != null) {
            speech.cancel();
            speech = null;
        }
        current = new TaskSession(generation, settings.snapshot(), SystemClock::elapsedRealtime,
                nativeSearches);
        speech = new StreamingSpeech(current.settings, nativeClient);
        nativeClient.stopSpeech();
        return generation;
    }

    /** Only the stock wake path, never the microphone check or a text injection. */
    public synchronized void prefetch(long generation) {
        if (!active(generation) || current.budget != null || port != null
                || !current.visual || !current.settings.configured()) return;
        port = new AndroidPort(current);
        port.frames.start();
    }

    public synchronized void handleText(long generation, String text) {
        if (!active(generation) || current.budget != null) return;
        if (text == null || text.trim().isEmpty()) {
            terminate(true);
            return;
        }
        TaskSession task = current;
        String utterance = text.trim();
        if (!IntentRouter.isCancel(utterance) && !CommandSafety.isBlocked(utterance)) {
            IntentRouter.RepeatKind repeat = IntentRouter.repeatRequest(utterance);
            if (repeat != null) {
                handleRepeat(task, repeat);
                return;
            }
        }
        history.blockRepeat();
        task.budget = new TaskBudget(task.clock.getAsLong());
        task.user = utterance;
        AndroidPort device = port != null ? port : new AndroidPort(task);
        port = device;
        task.runner = new TaskRunner(task, device, utterance, directCommands);
        status(task, "正在处理");
        feedback.emit(generation, FeedbackEvent.Type.PROCESSING, "");
        scheduleExpiry(task);
        task.reminder = scheduler.schedule(() -> remind(task), 5, TimeUnit.SECONDS);
        task.worker = worker.submit(() -> run(task, device, utterance));
    }

    /** Local read-back path: no model, tool, MCP, information request, action or history write. */
    private void handleRepeat(TaskSession task, IntentRouter.RepeatKind kind) {
        if (port != null) port.closeScreen();
        String text = history.readBack(task);
        long speechId = ++speechSequence;
        if (kind == IntentRouter.RepeatKind.REDISPLAY) {
            if (FeedbackRuntime.canShowSubtitles(task.generation)) {
                feedback.emitSpeech(task.generation, FeedbackEvent.Type.REPEAT, text, speechId);
            } else {
                String notice = "现在不能显示字幕，您可以说再说一遍。";
                nativeClient.speak(notice);
                feedback.emitSpeech(task.generation, FeedbackEvent.Type.REPEAT, notice, speechId);
            }
        } else {
            boolean delivered = nativeClient.speak(text);
            feedback.emitSpeech(task.generation,
                    delivered ? FeedbackEvent.Type.REPEAT
                            : FeedbackEvent.Type.VOICE_UNAVAILABLE, text, speechId);
        }
        feedback.emit(task.generation, FeedbackEvent.Type.TASK_FINISHED, "");
        status(task, "正在等待唤醒");
        terminate(false);
    }

    /** Family memory reset also invalidates the local read-back source. */
    public synchronized void clearHistory() {
        history.clear();
        if (current != null) terminate(true);
        FeedbackRuntime.dismiss();
    }

    public synchronized void finish(long generation) {
        if (active(generation)) {
            feedback.emit(generation, FeedbackEvent.Type.DISMISS, "");
            terminate(true);
        }
    }

    public synchronized void recognitionFailed(long generation) {
        if (!active(generation)) return;
        history.blockRepeat();
        terminate(true);
        nativeClient.speak("没听清，请再叫我一次。");
    }

    public synchronized void close() {
        closed = true;
        if (current != null) terminate(true);
        if (speech != null) {
            speech.cancel();
            speech = null;
        }
        gate.begin();
        nativeClient.stopSpeech();
        worker.shutdownNow();
        finalizer.shutdownNow();
        captures.shutdownNow();
        scheduler.shutdownNow();
    }

    private boolean active(long generation) {
        return !closed && current != null && gate.isActive(generation);
    }

    private void terminate(boolean interrupt) {
        gate.finish(current.generation);
        if (current.timeout != null) current.timeout.cancel(false);
        if (current.reminder != null) current.reminder.cancel(false);
        if (current.finalWork != null) current.finalWork.cancel(true);
        current.cancel();
        if (speech != null && (interrupt || !speech.isFinished())) {
            speech.cancel();
            speech = null;
        }
        if (interrupt && current.worker != null) current.worker.cancel(true);
        if (port != null) port.closeScreen();
        port = null;
        current = null;
    }

    private void run(TaskSession task, AndroidPort device, String user) {
        TaskRunner runner = task.runner;
        String reply;
        try {
            reply = runner.run();
        } catch (CancelToken.CancelledException ignored) {
            return;
        } catch (TaskSession.Expired e) {
            beginFinalization(task);
            return;
        } catch (RuntimeException e) {
            Log.w(TAG, "task stopped: " + e.getClass().getSimpleName());
            reply = runner.incomplete();
        } finally {
            device.closeScreen();
            // Only this worker mutates the notebook; clear it after the runner has stopped.
            if (task.phase() != TaskSession.Phase.FINALIZING) {
                task.notebook.clear();
            }
        }
        if (task.phase() == TaskSession.Phase.FINALIZING) return;
        task.metrics.executionMs = task.clock.getAsLong() - task.budget.startedAtMs();
        complete(task, user, reply);
    }

    private synchronized void complete(TaskSession task, String user, String reply) {
        if (current != task) return;
        if (task.remaining() == 0) {
            beginFinalization(task);
            return;
        }
        if (!task.completeRunning()) return;
        deliver(task, user, reply);
    }

    private void deliver(TaskSession task, String user, String reply) {
        Log.i(TAG, "task metrics " + task.metrics.summary());
        boolean delivered = reply.isEmpty()
                || speech != null && speech.complete(reply)
                || speech == null && nativeClient.speak(reply);
        long speechId = ++speechSequence;
        if (task.outcome != null) {
            feedback.emit(task.generation, task.outcome, "");
        } else if (!reply.isEmpty()) {
            feedback.emitSpeech(task.generation,
                    delivered ? FeedbackEvent.Type.ANSWER
                            : FeedbackEvent.Type.VOICE_UNAVAILABLE,
                    task.privateReply ? "" : FeedbackPrivacy.answer(reply), speechId);
        }
        history.complete(task, user, reply, delivered);
        feedback.emit(task.generation, FeedbackEvent.Type.TASK_FINISHED, "");
        status(task, delivered ? "正在等待唤醒" : "播报不可用，请检查语音服务");
        terminate(false);
    }

    private synchronized void remind(TaskSession task) {
        if (current == task && task.remaining() > 0 && task.effect == TaskSession.Effect.NONE) {
            // Sharjeck has one media player: a late progress prompt can interrupt the final
            // answer and crash its playback path. Progress stays visual as documented.
            feedback.emit(task.generation, FeedbackEvent.Type.SLOW, "");
        }
    }

    private void scheduleExpiry(TaskSession task) {
        task.timeout = scheduler.schedule(() -> beginFinalization(task),
                task.remaining(), TimeUnit.MILLISECONDS);
    }

    private synchronized void beginFinalization(TaskSession task) {
        if (current != task || !task.beginFinalization()) return;
        task.metrics.executionMs = task.clock.getAsLong() - task.budget.startedAtMs();
        history.blockRepeat();
        if (task.reminder != null) task.reminder.cancel(false);
        task.finalWork = finalizer.submit(() -> runFinal(task));
        task.timeout = scheduler.schedule(() -> forceFinalDeadline(task),
                task.finalRemaining(), TimeUnit.MILLISECONDS);
    }

    private synchronized void forceFinalDeadline(TaskSession task) {
        if (current != task || task.phase() != TaskSession.Phase.FINALIZING) return;
        task.finalToken.cancel();
        if (task.finalWork != null) task.finalWork.cancel(true);
        completeFinal(task, OutcomePolicy.expiry(task));
    }

    private void runFinal(TaskSession task) {
        AndroidPort device = new AndroidPort(task, true);
        long started = task.clock.getAsLong();
        String reply;
        try {
            reply = task.runner.finishTimedOut(device);
        } catch (CancelToken.CancelledException | TaskSession.Expired stopped) {
            return;
        } catch (RuntimeException error) {
            Log.w(TAG, "finalization stopped: " + error.getClass().getSimpleName());
            reply = OutcomePolicy.expiry(task);
        } finally {
            task.metrics.finalizationMs = task.clock.getAsLong() - started;
            device.closeScreen();
            task.notebook.clear();
        }
        completeFinal(task, reply);
    }

    private synchronized void completeFinal(TaskSession task, String reply) {
        if (current != task || !task.completeFinal()) return;
        if (task.metrics.finalizationMs == 0L) {
            task.metrics.finalizationMs = Math.max(0L,
                    task.clock.getAsLong() - task.budget.deadlineMs());
        }
        boolean submitted = task.submitted || task.dispatchUnknown
                || task.effect == TaskSession.Effect.SENT;
        feedback.emit(task.generation, submitted ? FeedbackEvent.Type.UNCONFIRMED
                : FeedbackEvent.Type.TIMEOUT, "");
        deliver(task, task.user, reply);
    }

    private void status(TaskSession task, String text) {
        if (listener != null) main.post(() -> {
            if (gate.current() == task.generation) listener.onStatus(text);
        });
    }

    private final class AndroidPort implements TaskRunner.Port {
        final TaskSession task;
        final MemoryStore memory;
        final ScreenController screen;
        final FrameSlot<ScreenController.Observation> frames;
        final CancelToken ioToken;
        final boolean finalIo;
        ChatClient client;
        private boolean screenClosed;
        private long frameWaitMs;

        AndroidPort(TaskSession task) {
            this(task, false);
        }

        AndroidPort(TaskSession task, boolean finalIo) {
            this.task = task;
            this.finalIo = finalIo;
            ioToken = finalIo ? task.finalToken : task.token;
            memory = new MemoryStore(context, task.settings.scope);
            DisplayMetrics metrics = new DisplayMetrics();
            WindowManager windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (windows != null) windows.getDefaultDisplay().getRealMetrics(metrics);
            screen = new ScreenController(metrics.widthPixels, metrics.heightPixels);
            screen.beginTask(ioToken, this::remainingIo,
                    () -> !finalIo && task.budget.tryScreenAction(task.clock.getAsLong()),
                    () -> settings.mayShareScreen(task.settings),
                    () -> feedback.emit(task.generation, FeedbackEvent.Type.DISMISS, ""));
            frames = new FrameSlot<>(captures,
                    () -> !ioToken.isCancelled() && gate.isActive(task.generation),
                    timeout -> {
                        if (!settings.mayShareScreen(task.settings)) throw new SecurityException("revoked");
                        return screen.observe(timeout);
                    }, screen::canReuseObservation, screen::clearObservation);
        }

        private long remainingIo() {
            if (finalIo) return task.finalRemaining();
            // A null budget is the ASR prefetch phase, not an expired command. Once final
            // text arrives, handleText() replaces this with the normal shared task deadline.
            return task.budget == null ? PREVIEW_CAPTURE_BUDGET_MS : task.remaining();
        }

        private void checkIo() {
            if (finalIo) task.checkFinal();
            else task.check();
        }

        @Override public boolean usesExternalFinalizer() { return true; }

        synchronized void closeScreen() {
            if (screenClosed) return;
            screenClosed = true;
            frames.close();
            screen.cancel();
        }

        @Override public boolean send(String command) {
            return send(command, true);
        }

        @Override public boolean sendForVisualTask(String command) {
            return send(command, false);
        }

        private boolean send(String command, boolean discardUnobservedPreview) {
            synchronized (AssistantController.this) {
                checkIo();
                if (client == null && discardUnobservedPreview) {
                    closeScreen(); // Local fast path: discard the ASR preview now.
                }
                boolean delivered = nativeClient.execute(command);
                if (delivered) {
                    feedback.emit(task.generation, FeedbackEvent.Type.NATIVE_SENT,
                            "暂停".equals(command) ? "已发送暂停指令" : "指令已交给夏杰");
                }
                return delivered;
            }
        }

        @Override public boolean remember(String preference) {
            synchronized (AssistantController.this) {
                checkIo();
                return memory.save(preference);
            }
        }

        @Override public List<Map<String, Object>> initial(String user) {
            try {
                if (template == null) template = PromptAssets.read(context.getAssets(), PromptAssets.SYSTEM_PROMPT);
                if (capabilities == null) capabilities = PromptAssets.read(context.getAssets(),
                        PromptAssets.SHARJECK_CAPABILITIES);
                if (task.loopMode.guardsActions() && guardedPrompt == null) {
                    guardedPrompt = PromptAssets.read(context.getAssets(), "prompts/loop_guarded.md");
                }
                if (task.loopMode.guardsActions() && skillsPrompt == null) {
                    skillsPrompt = PromptAssets.read(context.getAssets(), "prompts/loop_skills.md");
                }
            } catch (IOException e) {
                throw new IllegalStateException("Prompt assets unavailable", e);
            }
            client = new ChatClient(task.settings.url, task.settings.key, finalRequest -> {
                task.metrics.httpAttempts++;
                if (finalRequest) task.metrics.finalHttpAttempts++;
            });
            List<ConversationHistory.Turn> previous;
            long snapshotNow;
            synchronized (AssistantController.this) {
                checkIo();
                previous = history.snapshot(task);
                snapshotNow = task.clock.getAsLong();
            }
            String activeTemplate = template;
            if (task.loopMode.guardsActions()) {
                activeTemplate += "\n\n" + guardedPrompt + "\n\n" + skillsPrompt;
            }
            return Messages.initial(activeTemplate, capabilities, () -> InstalledApps.prompt(context),
                    memory.prompt(), previous, user, snapshotNow);
        }

        @Override public Map<String, McpTool> discover() {
            String summaryBefore = tools.lastSummary();
            long started = task.clock.getAsLong();
            Map<String, McpTool> discovered = tools.discover(task);
            task.metrics.mcpDiscoveryMs += task.clock.getAsLong() - started;
            if (!summaryBefore.equals(tools.lastSummary())) {
                Log.i(TAG, tools.lastSummary());
            }
            return discovered;
        }

        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            checkIo();
            long start = task.clock.getAsLong();
            frameWaitMs = 0;
            ChatResponse response;
            StreamingSpeech.Turn speechTurn = speech == null ? null : speech.beginTurn();
            try {
                response = client.stream(source, task.settings.model, ioToken, remainingIo(),
                        speechTurn == null ? null : speechTurn::append);
            } catch (ChatClient.HttpStatusException error) {
                if (speechTurn != null) speechTurn.discard();
                // Status only: response bodies may echo prompts, credentials or image data.
                Log.w(TAG, "model HTTP status=" + error.getStatus());
                throw error;
            } catch (ChatClient.ProtocolException error) {
                if (speechTurn != null) speechTurn.discard();
                Log.w(TAG, "model stream protocol error");
                throw error;
            } catch (IOException error) {
                if (speechTurn != null) speechTurn.discard();
                // Exception class only: messages may contain a configured host or other data.
                Log.w(TAG, "model I/O error=" + error.getClass().getSimpleName());
                throw error;
            } catch (RuntimeException error) {
                if (speechTurn != null) speechTurn.discard();
                throw error;
            }
            if (speechTurn != null) {
                String finish = response.getFinishReason();
                if (!response.hasToolCalls() && (finish.isEmpty() || "stop".equals(finish))
                        && !ExecutionPolicy.containsImageData(response)) {
                    speechTurn.seal();
                } else {
                    speechTurn.discard();
                }
            }
            Log.i(TAG, "model ms=" + (task.clock.getAsLong() - start - frameWaitMs)
                    + "; frameWaitMs=" + frameWaitMs
                    + "; promptTokens=" + response.getPromptTokens()
                    + "; cacheHit=" + response.getPromptCacheHitTokens()
                    + "; cacheMiss=" + response.getPromptCacheMissTokens()
                    + "; toolCalls=" + response.getToolCalls().size()
                    + "; nativeCalls=" + task.nativeCalls
                    + "; finish=" + response.getFinishReason()
                    + "; contentChars=" + (response.getContent() == null
                    ? 0 : response.getContent().length()));
            task.metrics.frameWaitMs += frameWaitMs;
            return response;
        }

        @Override public ChatResponse askFinal(ChatClient.RequestSource source) throws IOException {
            checkIo();
            frameWaitMs = 0;
            if (client == null) {
                client = new ChatClient(task.settings.url, task.settings.key, finalRequest -> {
                    task.metrics.httpAttempts++;
                    if (finalRequest) task.metrics.finalHttpAttempts++;
                });
            }
            try {
                return client.streamFinal(source, task.settings.model, ioToken, remainingIo());
            } finally {
                task.metrics.frameWaitMs += frameWaitMs;
            }
        }

        @Override public void checkConfiguration() {
            AppSettings.Snapshot live = settings.snapshot();
            if (!live.url.equals(task.settings.url) || !live.key.equals(task.settings.key)
                    || !live.model.equals(task.settings.model) || !live.scope.equals(task.settings.scope)
                    || !live.ttsUrl.equals(task.settings.ttsUrl)
                    || !live.ttsKey.equals(task.settings.ttsKey)
                    || !live.ttsModel.equals(task.settings.ttsModel)
                    || !live.mcp.equals(task.settings.mcp)
                    || !AppSettings.skillsUnchanged(task.settings, live)) {
                task.cancel();
                throw new CancelToken.CancelledException();
            }
        }

        @Override public SkillCatalog manuals() {
            return SkillCatalog.installed(context);
        }

        @Override public void describeApp(String packageName, Map<String, Object> metadata) {
            try {
                PackageManager manager = context.getPackageManager();
                PackageInfo info = manager.getPackageInfo(packageName, 0);
                if (info.versionName != null && info.versionName.matches("[a-zA-Z0-9._-]{1,32}")) {
                    metadata.put("app_version", info.versionName);
                }
                if (info.applicationInfo == null) return;
                CharSequence label = manager.getApplicationLabel(info.applicationInfo);
                if (label == null || packageName.equals(label.toString().trim())) return;
                String name = InstalledApps.render(Collections.singletonList(label.toString()));
                if (!name.isEmpty()) metadata.put("app_name", name);
            } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
                // Optional display metadata must not invalidate a safe screenshot.
            }
        }

        @Override public Map<String, Object> observe() {
            checkIo();
            if (!settings.mayShareScreen(task.settings)
                    || !finalIo && task.remaining() < 1800L) {
                frames.close();
                if (!settings.mayShareScreen(task.settings)) {
                    throw new SecurityException("screen permission revoked");
                }
                throw FrameCaptureException.of(FrameCaptureException.Reason.DEADLINE_REACHED,
                        "capture deadline reached");
            }
            if (task.review && !task.reviewAnnounced) {
                task.reviewAnnounced = true;
                feedback.emit(task.generation, FeedbackEvent.Type.CHECK_SCREEN, "");
            }
            long start = task.clock.getAsLong();
            try {
                long limit = finalIo ? Math.max(0L,
                        Math.min(1500L, task.finalRemaining() - 3000L))
                        : Math.min(7000L, task.remaining() - 1500L);
                if (limit <= 0L) {
                    throw FrameCaptureException.of(
                            FrameCaptureException.Reason.DEADLINE_REACHED,
                            "capture deadline reached");
                }
                return frames.take(limit).toMap();
            } finally {
                frameWaitMs += task.clock.getAsLong() - start;
            }
        }

        @Override public void checkFrame() {
            if (!settings.mayShareScreen(task.settings)) throw new SecurityException("revoked");
            screen.assertObservationAllowed();
        }

        @Override public void releaseFrame(boolean retainBinding) {
            if (retainBinding) screen.releaseImage();
            else frames.invalidate();
        }

        @Override public void awaitChange(long limitMs) {
            screen.awaitChange(Math.min(limitMs, remainingIo()));
        }

        @Override public app.lingxi.assistant.screen.ScreenFacts currentFacts() {
            checkIo();
            return screen.currentFacts();
        }

        @Override public int usedActions() {
            return task.budget.usedActions();
        }

        @Override public long remainingMs() {
            return remainingIo();
        }

        @Override public long markBeforeAction() {
            checkIo();
            screen.markExternalAction();
            return screen.lastActionSequence();
        }

        @Override public void awaitOutcome(long beforeSequence, long limitMs, boolean searchProbe) {
            // Guarded actions refresh the marker immediately before dispatch; native search
            // keeps the marker captured by markBeforeAction(). Use the later monotonic value.
            long marker = Math.max(beforeSequence, screen.lastActionSequence());
            screen.awaitChangeSince(marker, Math.min(limitMs, remainingIo()));
        }

        @Override public String act(ToolCall call) {
            checkConfiguration();
            if (!settings.mayShareScreen(task.settings)) throw new SecurityException("revoked");
            checkIo();
            String result;
            switch (call.getName()) {
                case "screen_key":
                    result = screen.key(call.argumentString("key"));
                    break;
                case "screen_tap":
                    String id = call.argumentString("node_id");
                    result = id == null ? screen.tap(number(call, "x"), number(call, "y"))
                            : screen.tapNode(id);
                    break;
                case "screen_swipe":
                    result = screen.swipe(number(call, "x1"), number(call, "y1"),
                            number(call, "x2"), number(call, "y2"));
                    break;
                default:
                    throw new IllegalArgumentException("Unsupported action");
            }
            return result;
        }

        @Override public String weather(String day) throws IOException {
            checkIo();
            feedback.emit(task.generation, FeedbackEvent.Type.QUERY_WEATHER, "");
            try {
                WeatherResult result = information.weatherResult(day, ioToken,
                        Math.min(8_000L, remainingIo()));
                Log.i(TAG, "direct weather source=" + information.lastWeatherSource()
                        + "; resultChars=" + result.text().length());
                feedback.emitWeather(task.generation, new FeedbackEvent.WeatherCard(
                        result.dayLabel(), result.city(), result.condition(),
                        result.hasTemperature(), result.lowText(), result.highText(),
                        result.hasPrecipitation() ? result.precipitationPercent() : null));
                return result.text();
            } catch (IOException error) {
                Log.w(TAG, "direct weather unavailable: " + error.getClass().getSimpleName());
                feedback.emit(task.generation, FeedbackEvent.Type.QUERY_DONE, "");
                throw error;
            }
        }

        @Override public String news(String category) throws IOException {
            checkIo();
            feedback.emit(task.generation, FeedbackEvent.Type.QUERY_NEWS, "");
            try {
                String result = information.news(category, ioToken,
                        Math.min(6_000L, remainingIo()));
                Log.i(TAG, "direct news resultChars=" + result.length());
                feedback.emit(task.generation, FeedbackEvent.Type.QUERY_DONE, "");
                return result;
            } catch (IOException error) {
                Log.w(TAG, "direct news unavailable: " + error.getClass().getSimpleName());
                feedback.emit(task.generation, FeedbackEvent.Type.QUERY_DONE, "");
                throw error;
            }
        }

        @Override public void progress(FeedbackEvent.Type type, String payload) {
            feedback.emit(task.generation, type, payload);
        }

        @Override public void trace(String message) {
            Log.i(TAG, message);
        }

        private double number(ToolCall call, String name) {
            return ((Number) call.getArguments().get(name)).doubleValue();
        }
    }
}
