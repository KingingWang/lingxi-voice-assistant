package app.lingxi.assistant.assistant;

import android.content.Context;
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
import app.lingxi.assistant.screen.ScreenController;
import app.lingxi.assistant.sharjeck.SharjeckClient;

/** Android lifecycle and side-effect boundary. TaskRunner owns the routing policy. */
public final class AssistantController {
    public interface StatusListener {
        void onStatus(String status);
    }

    private static final String TAG = "LingxiController";
    private final TaskGate gate = new TaskGate();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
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
    private String template, capabilities, guardedPrompt, videoPrompt;
    private TaskSession current;
    private AndroidPort port;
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
        current = new TaskSession(generation, settings.snapshot(), SystemClock::elapsedRealtime,
                nativeSearches);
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
        AndroidPort device = port != null ? port : new AndroidPort(task);
        port = device;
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
        gate.begin();
        nativeClient.stopSpeech();
        worker.shutdownNow();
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
        current.token.cancel();
        current.nativeSearches.cancel(current.generation);
        if (interrupt && current.worker != null) current.worker.cancel(true);
        if (port != null) port.closeScreen();
        port = null;
        current = null;
    }

    private void run(TaskSession task, AndroidPort device, String user) {
        TaskRunner runner = new TaskRunner(task, device, user, directCommands,
                VideoProfiles.production(context));
        String reply;
        try {
            reply = runner.run();
        } catch (CancelToken.CancelledException ignored) {
            return;
        } catch (TaskSession.Expired e) {
            expire(task);
            return;
        } catch (RuntimeException e) {
            Log.w(TAG, "task stopped: " + e.getClass().getSimpleName());
            reply = runner.incomplete();
        } finally {
            device.closeScreen();
            // Only this worker mutates the notebook; clear it after the runner has stopped.
            task.notebook.clear();
            task.goal = null;
        }
        complete(task, user, reply);
    }

    private synchronized void complete(TaskSession task, String user, String reply) {
        if (current != task) return;
        if (task.remaining() == 0) {
            expire(task);
            return;
        }
        boolean delivered = reply.isEmpty() || nativeClient.speak(reply);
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
            nativeClient.speak("正在处理，请稍等。");
            feedback.emit(task.generation, FeedbackEvent.Type.SLOW, "");
        }
    }

    private void scheduleExpiry(TaskSession task) {
        task.timeout = scheduler.schedule(() -> expire(task), task.remaining(), TimeUnit.MILLISECONDS);
    }

    private synchronized void expire(TaskSession task) {
        if (current != task || task.remaining() > 0) return;
        history.blockRepeat();
        boolean submitted = task.submitted || task.dispatchUnknown
                || task.effect == TaskSession.Effect.SENT;
        feedback.emit(task.generation, submitted ? FeedbackEvent.Type.UNCONFIRMED
                : FeedbackEvent.Type.TIMEOUT, "");
        terminate(true);
        nativeClient.speak(OutcomePolicy.expiry(task));
        status(task, "操作超时，正在等待唤醒");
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
        ChatClient client;
        private boolean screenClosed;
        private long frameWaitMs;

        AndroidPort(TaskSession task) {
            this.task = task;
            memory = new MemoryStore(context, task.settings.scope);
            DisplayMetrics metrics = new DisplayMetrics();
            WindowManager windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (windows != null) windows.getDefaultDisplay().getRealMetrics(metrics);
            screen = new ScreenController(metrics.widthPixels, metrics.heightPixels);
            screen.beginTask(task.token, () -> task.budget == null ? 6000L : task.remaining(),
                    () -> task.budget.tryScreenAction(task.clock.getAsLong()),
                    () -> settings.mayShareScreen(task.settings),
                    () -> feedback.emit(task.generation, FeedbackEvent.Type.DISMISS, ""));
            frames = new FrameSlot<>(captures,
                    () -> !task.token.isCancelled() && gate.isActive(task.generation),
                    () -> {
                        if (!settings.mayShareScreen(task.settings)) throw new SecurityException("revoked");
                        return screen.observe();
                    }, screen::canReuseObservation, screen::clearObservation);
        }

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
                task.check();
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
                task.check();
                return memory.save(preference);
            }
        }

        @Override public void extend() {
            synchronized (AssistantController.this) {
                task.check();
                task.budget.extendForVideo();
                task.timeout.cancel(false);
                scheduleExpiry(task);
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
                if (task.loopMode.offersVideoGoal() && videoPrompt == null) {
                    videoPrompt = PromptAssets.read(context.getAssets(), "prompts/loop_video.md");
                }
            } catch (IOException e) {
                throw new IllegalStateException("Prompt assets unavailable", e);
            }
            client = new ChatClient(task.settings.url, task.settings.key);
            List<ConversationHistory.Turn> previous;
            synchronized (AssistantController.this) {
                task.check();
                previous = history.snapshot(task);
            }
            String activeTemplate = template;
            if (task.loopMode.guardsActions()) activeTemplate += "\n\n" + guardedPrompt;
            if (task.loopMode.offersVideoGoal()) activeTemplate += "\n\n" + videoPrompt;
            return Messages.initial(activeTemplate, capabilities, () -> InstalledApps.prompt(context),
                    memory.prompt(), previous, user);
        }

        @Override public Map<String, McpTool> discover(String user) {
            return tools.discover(task, user);
        }

        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            task.check();
            long start = task.clock.getAsLong();
            frameWaitMs = 0;
            ChatResponse response;
            try {
                response = client.stream(source, task.settings.model, task.token,
                        task.remaining());
            } catch (ChatClient.HttpStatusException error) {
                // Status only: response bodies may echo prompts, credentials or image data.
                Log.w(TAG, "model HTTP status=" + error.getStatus());
                throw error;
            } catch (ChatClient.ProtocolException error) {
                Log.w(TAG, "model stream protocol error");
                throw error;
            } catch (IOException error) {
                // Exception class only: messages may contain a configured host or other data.
                Log.w(TAG, "model I/O error=" + error.getClass().getSimpleName());
                throw error;
            }
            Log.i(TAG, "model ms=" + (task.clock.getAsLong() - start - frameWaitMs)
                    + "; frameWaitMs=" + frameWaitMs
                    + "; promptTokens=" + response.getPromptTokens()
                    + "; cacheHit=" + response.getPromptCacheHitTokens()
                    + "; cacheMiss=" + response.getPromptCacheMissTokens()
                    + "; toolCalls=" + response.getToolCalls().size()
                    + "; nativeCalls=" + task.nativeCalls
                    + "; skill=" + task.skillEntered
                    + "; finish=" + response.getFinishReason()
                    + "; contentChars=" + (response.getContent() == null
                    ? 0 : response.getContent().length()));
            return response;
        }

        @Override public Map<String, Object> observe() {
            task.check();
            if (!settings.mayShareScreen(task.settings) || task.remaining() < 1800L) {
                frames.close();
                throw new IllegalStateException("capture unavailable");
            }
            if (task.review && !task.reviewAnnounced) {
                task.reviewAnnounced = true;
                feedback.emit(task.generation, FeedbackEvent.Type.CHECK_SCREEN, "");
            }
            long start = task.clock.getAsLong();
            try {
                return frames.take(Math.min(7000L, task.remaining() - 1500L)).toMap();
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
            screen.awaitChange(Math.min(limitMs, task.remaining()));
        }

        @Override public app.lingxi.assistant.screen.ScreenFacts currentFacts(GoalSpec goal) {
            task.check();
            return screen.currentFacts();
        }

        @Override public app.lingxi.assistant.screen.ScreenFacts probeFacts(GoalSpec goal) {
            task.check();
            return screen.probeFacts();
        }

        @Override public app.lingxi.assistant.screen.ScreenFacts captureFacts(GoalSpec goal) {
            task.check();
            if (!settings.mayShareScreen(task.settings) || task.remaining() < 1800L) {
                throw new IllegalStateException("capture unavailable");
            }
            try {
                frames.take(Math.min(7000L, task.remaining() - 1500L));
                return screen.currentFacts();
            } finally {
                // The deterministic inner loop may immediately tap a node from this exact
                // capture. Drop only the pixels; guarded actions still re-check the live
                // package/window and re-resolve the node before dispatch.
                screen.releaseImage();
            }
        }

        @Override public int usedActions() {
            return task.budget.usedActions();
        }

        @Override public long remainingMs() {
            return task.remaining();
        }

        @Override public long markBeforeAction() {
            task.check();
            screen.markExternalAction();
            return screen.lastActionSequence();
        }

        @Override public void awaitOutcome(long beforeSequence, long limitMs, boolean searchProbe) {
            // Guarded actions refresh the marker immediately before dispatch; native search
            // keeps the marker captured by markBeforeAction(). Use the later monotonic value.
            long marker = Math.max(beforeSequence, screen.lastActionSequence());
            screen.awaitChangeSince(marker, Math.min(limitMs, task.remaining()));
        }

        @Override public String act(ToolCall call) {
            if (!settings.mayShareScreen(task.settings)) throw new SecurityException("revoked");
            task.check();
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
            task.check();
            feedback.emit(task.generation, FeedbackEvent.Type.QUERY_WEATHER, "");
            try {
                WeatherResult result = information.weatherResult(day, task.token,
                        Math.min(8_000L, task.remaining()));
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
            task.check();
            feedback.emit(task.generation, FeedbackEvent.Type.QUERY_NEWS, "");
            try {
                String result = information.news(category, task.token,
                        Math.min(6_000L, task.remaining()));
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
