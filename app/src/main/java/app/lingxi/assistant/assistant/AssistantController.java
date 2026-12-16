package app.lingxi.assistant.assistant;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import java.io.IOException;
import java.util.ArrayList;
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
import app.lingxi.assistant.info.InformationServices;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.prompt.PromptAssets;
import app.lingxi.assistant.screen.ScreenController;
import app.lingxi.assistant.sharjeck.SharjeckClient;
import app.lingxi.assistant.util.Json;

/** Android lifecycle and side-effect boundary. TaskRunner owns the routing policy. */
public final class AssistantController {
    public interface StatusListener {
        void onStatus(String status);
    }

    private static final String TAG = "LingxiController";
    private final TaskGate gate = new TaskGate();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final StatusListener listener;
    private final Context context;
    private final AppSettings settings;
    private final SharjeckClient nativeClient;
    private final ConversationHistory history = new ConversationHistory();
    private final RemoteTools tools = new RemoteTools();
    private final InformationServices information;
    private final Map<String, String> directCommands;
    private String scope = "";
    private long lastTurn;
    private String template, capabilities;
    private TaskSession current;
    private AndroidPort port;
    private boolean closed;

    public AssistantController(Context context, StatusListener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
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
        current = new TaskSession(generation, settings.snapshot(), SystemClock::elapsedRealtime);
        nativeClient.stopSpeech();
        return generation;
    }

    public synchronized void handleText(long generation, String text) {
        if (!active(generation) || current.budget != null || text == null || text.trim().isEmpty()) {
            return;
        }
        TaskSession task = current;
        task.budget = new TaskBudget(task.clock.getAsLong());
        AndroidPort device = new AndroidPort(task);
        port = device;
        status(task, "正在处理");
        scheduleExpiry(task);
        task.reminder = scheduler.schedule(() -> remind(task), 5, TimeUnit.SECONDS);
        task.worker = worker.submit(() -> run(task, device, text.trim()));
    }

    public synchronized void finish(long generation) {
        if (active(generation)) terminate(true);
    }

    public synchronized void recognitionFailed(long generation) {
        if (!active(generation)) return;
        terminate(true);
        nativeClient.speak("没听清，请再叫我一次。");
    }

    public synchronized void close() {
        closed = true;
        if (current != null) terminate(true);
        gate.begin();
        nativeClient.stopSpeech();
        worker.shutdownNow();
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
        if (interrupt && current.worker != null) current.worker.cancel(true);
        if (port != null) port.screen.cancel();
        port = null;
        current = null;
    }

    private void run(TaskSession task, AndroidPort device, String user) {
        TaskRunner runner = new TaskRunner(task, device, user, directCommands);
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
        if (delivered && task.effect != TaskSession.Effect.REJECTED && !IntentRouter.isCancel(user)) {
            prepareHistory(task);
            task.transcript.add(Messages.text("assistant",
                    reply.isEmpty() ? "指令已发送，结果未核实" : reply));
            history.add(task.transcript);
            lastTurn = task.clock.getAsLong();
        }
        status(task, delivered ? "正在等待唤醒" : "播报不可用，请检查语音服务");
        terminate(false);
    }

    private void prepareHistory(TaskSession task) {
        if (!scope.equals(task.settings.scope) || task.clock.getAsLong() - lastTurn > 120_000L) {
            history.clear();
            scope = task.settings.scope;
        }
    }

    private synchronized void remind(TaskSession task) {
        if (current == task && task.remaining() > 0 && task.effect == TaskSession.Effect.NONE) {
            nativeClient.speak("正在处理，请稍等。");
        }
    }

    private void scheduleExpiry(TaskSession task) {
        task.timeout = scheduler.schedule(() -> expire(task), task.remaining(), TimeUnit.MILLISECONDS);
    }

    private synchronized void expire(TaskSession task) {
        if (current != task || task.remaining() > 0) return;
        terminate(true);
        nativeClient.speak("这次操作时间太长，已经停止。");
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
        ChatClient client;

        AndroidPort(TaskSession task) {
            this.task = task;
            memory = new MemoryStore(context, task.settings.scope);
            DisplayMetrics metrics = new DisplayMetrics();
            WindowManager windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (windows != null) windows.getDefaultDisplay().getRealMetrics(metrics);
            screen = new ScreenController(metrics.widthPixels, metrics.heightPixels);
            screen.beginTask(task.token, task::remaining,
                    () -> task.budget.tryScreenAction(task.clock.getAsLong()));
        }

        @Override public boolean send(String command) {
            synchronized (AssistantController.this) {
                task.check();
                return nativeClient.execute(command);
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
            } catch (IOException e) {
                throw new IllegalStateException("Prompt assets unavailable", e);
            }
            client = new ChatClient(task.settings.url, task.settings.key);
            List<Map<String, Object>> messages = new ArrayList<>();
            String apps = user.matches(".*(应用|打开|启动|进入).*") ? InstalledApps.prompt(context) : "";
            messages.add(Messages.text("system",
                    AssistantPrompt.build(template, capabilities, apps, memory.prompt())));
            synchronized (AssistantController.this) {
                task.check();
                prepareHistory(task);
                int historyMessages = 0;
                int historyToolResults = 0;
                List<ConversationHistory.Turn> turns = history.snapshot();
                for (ConversationHistory.Turn turn : turns) {
                    messages.addAll(turn.messages);
                    historyMessages += turn.messages.size();
                    for (Map<String, Object> message : turn.messages) {
                        if ("tool".equals(message.get("role"))) historyToolResults++;
                    }
                }
                Log.i(TAG, "history turns=" + turns.size()
                        + "; messages=" + historyMessages
                        + "; toolResults=" + historyToolResults);
            }
            messages.add(Messages.text("user", user));
            return messages;
        }

        @Override public Map<String, McpTool> discover(String user) {
            return tools.discover(task, user);
        }

        @Override public ChatResponse ask(List<Map<String, Object>> messages, List<ToolSpec> offered)
                throws IOException {
            task.check();
            long start = task.clock.getAsLong();
            ChatResponse response = client.stream(messages, offered, task.settings.model,
                    task.token, task.remaining(), () -> {
                        task.check();
                        if (task.visual) {
                            if (!settings.isScreenEnabled()) throw new SecurityException("revoked");
                            screen.assertObservationAllowed();
                        }
                    });
            Log.i(TAG, "model ms=" + (task.clock.getAsLong() - start)
                    + "; promptTokens=" + response.getPromptTokens()
                    + "; cacheHit=" + response.getPromptCacheHitTokens()
                    + "; cacheMiss=" + response.getPromptCacheMissTokens());
            return response;
        }

        @Override public void observe(List<Map<String, Object>> messages) {
            if (!settings.isScreenEnabled()) throw new SecurityException("screen permission revoked");
            for (Map<String, Object> message : messages) {
                if ("user".equals(message.get("role")) && message.get("content") instanceof List) {
                    message.put("content", "较早的截图已省略，只参考最新画面。");
                }
            }
            Map<String, Object> metadata = screen.observe().toMap();
            String image = (String) metadata.remove("image");
            messages.add(Messages.screenshot("最新画面，节点仅本轮有效。操作后必须看图确认。\n"
                    + Json.write(metadata), image));
        }

        @Override public void awaitChange(long limitMs) {
            screen.awaitChange(Math.min(limitMs, task.remaining()));
        }

        @Override public String act(ToolCall call) {
            if (!settings.isScreenEnabled()) throw new SecurityException("screen permission revoked");
            task.check();
            switch (call.getName()) {
                case "screen_key":
                    return screen.key(call.argumentString("key"));
                case "screen_tap":
                    String id = call.argumentString("node_id");
                    return id == null ? screen.tap(number(call, "x"), number(call, "y"))
                            : screen.tapNode(id);
                case "screen_swipe":
                    return screen.swipe(number(call, "x1"), number(call, "y1"),
                            number(call, "x2"), number(call, "y2"));
                default:
                    throw new IllegalArgumentException("Unsupported action");
            }
        }

        @Override public String weather(String day) throws IOException {
            task.check();
            try {
                String result = information.weather(day, task.token,
                        Math.min(8_000L, task.remaining()));
                Log.i(TAG, "direct weather source=" + information.lastWeatherSource()
                        + "; resultChars=" + result.length());
                return result;
            } catch (IOException error) {
                Log.w(TAG, "direct weather unavailable: "
                        + error.getClass().getSimpleName() + "; reason=" + safeReason(error));
                throw error;
            }
        }

        @Override public String news(String category) throws IOException {
            task.check();
            try {
                String result = information.news(category, task.token,
                        Math.min(6_000L, task.remaining()));
                Log.i(TAG, "direct news category=" + (category == null ? "latest" : category)
                        + "; resultChars=" + result.length());
                return result;
            } catch (IOException error) {
                Log.w(TAG, "direct news unavailable: "
                        + error.getClass().getSimpleName() + "; reason=" + safeReason(error));
                throw error;
            }
        }

        private double number(ToolCall call, String name) {
            return ((Number) call.getArguments().get(name)).doubleValue();
        }
    }

    private static String safeReason(IOException error) {
        String reason = error.getMessage() == null ? "" : error.getMessage()
                .replaceAll("\\s+", " ").trim();
        return reason.length() <= 80 ? reason : reason.substring(0, 80);
    }
}
