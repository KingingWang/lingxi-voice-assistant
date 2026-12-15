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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.config.ConversationHistory;
import app.lingxi.assistant.config.MemoryStore;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpClient;
import app.lingxi.assistant.mcp.McpConfig;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.prompt.PromptAssets;
import app.lingxi.assistant.safety.CommandSafety;
import app.lingxi.assistant.screen.ScreenController;
import app.lingxi.assistant.sharjeck.SharjeckClient;
import app.lingxi.assistant.util.Json;

/** Single-owner, cancellable short-task loop shared by wake, tools, MCP and TTS. */
public final class AssistantController {
    public interface StatusListener {
        void onStatus(String status);
    }

    private static final String TAG = "LingxiController";
    private static final int MAX_MODEL_TURNS = 8;
    private static final int MAX_MCP_TOOLS = 12;
    private static final int MAX_TOOL_RESULT_CHARS = 5_000;

    private static final class Task {
        final long generation;
        final CancelToken token = new CancelToken();
        volatile TaskBudget budget;
        volatile Future<?> future;
        volatile ScheduledFuture<?> timeout;
        volatile boolean deviceSideEffect;
        volatile boolean visualTask;
        volatile boolean singleActionRequest;
        volatile boolean confirmationOnly;

        Task(long generation) {
            this.generation = generation;
        }
    }

    private static final class ToolResult {
        final String text;
        final boolean finishWithoutSpeech;

        ToolResult(String text) {
            this(text, false);
        }

        ToolResult(String text, boolean finishWithoutSpeech) {
            this.text = text;
            this.finishWithoutSpeech = finishWithoutSpeech;
        }
    }

    private static final class TaskExpiredException extends RuntimeException {
        TaskExpiredException() {
            super("task time budget exhausted", null, false, false);
        }
    }

    private final Object lock = new Object();
    private final TaskGate gate = new TaskGate();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final StatusListener statusListener;
    private final AppSettings settings;
    private final MemoryStore memoryStore;
    private final ConversationHistory history = new ConversationHistory();
    private final SharjeckClient sharjeck;
    private final ScreenController screen;
    private final Context context;
    private final String systemPromptTemplate;
    private final String sharjeckCapabilities;
    private final String promptLoadError;

    private volatile Task current;
    private volatile boolean closed;

    public AssistantController(Context context, StatusListener statusListener) {
        this.context = context.getApplicationContext();
        this.statusListener = statusListener;
        this.settings = new AppSettings(context);
        this.memoryStore = new MemoryStore(context);
        this.sharjeck = new SharjeckClient(context);
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (windows != null) {
            windows.getDefaultDisplay().getRealMetrics(metrics);
        }
        int width = metrics.widthPixels > 0 ? metrics.widthPixels : 1_280;
        int height = metrics.heightPixels > 0 ? metrics.heightPixels : 800;
        this.screen = new ScreenController(width, height);
        String template = "";
        String capabilities = "";
        String loadError = null;
        try {
            template = PromptAssets.read(context.getAssets(), PromptAssets.SYSTEM_PROMPT);
            capabilities = PromptAssets.read(context.getAssets(),
                    PromptAssets.SHARJECK_CAPABILITIES);
        } catch (IOException e) {
            loadError = e.getClass().getSimpleName() + ": " + safeToolError(e);
            Log.e(TAG, "prompt assets unavailable: " + loadError);
        }
        this.systemPromptTemplate = template;
        this.sharjeckCapabilities = capabilities;
        this.promptLoadError = loadError;
    }

    /** Invalidates the previous generation before starting another ASR session. */
    public long beginWake() {
        synchronized (lock) {
            if (closed) return gate.current();
            long generation = gate.begin();
            Task old = current;
            Task next = new Task(generation);
            current = next;
            if (old != null) cancelTaskLocked(old);
            screen.cancel();
            sharjeck.stopSpeech();
            return generation;
        }
    }

    public void handleText(long generation, String text) {
        Task task;
        synchronized (lock) {
            task = current;
            if (closed || task == null || task.generation != generation
                    || !gate.isActive(generation) || text == null || text.trim().isEmpty()) {
                return;
            }
            task.budget = new TaskBudget(SystemClock.elapsedRealtime());
            screen.beginTask(task.token);
            statusLocked(generation, "正在思考：" + text.trim());
            task.future = worker.submit(() -> runTask(task, text.trim()));
            task.timeout = scheduler.schedule(() -> expire(task),
                    TaskBudget.DURATION_MS, TimeUnit.MILLISECONDS);
        }
    }

    /** Ends a generation when ASR produced no usable text. */
    public void finish(long generation) {
        synchronized (lock) {
            Task task = current;
            if (task == null || task.generation != generation) return;
            gate.finish(generation);
            cancelTaskLocked(task);
        }
    }

    public void close() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            gate.begin();
            if (current != null) cancelTaskLocked(current);
            screen.cancel();
            sharjeck.stopSpeech();
        }
        worker.shutdownNow();
        scheduler.shutdownNow();
    }

    private void runTask(Task task, String userText) {
        try {
            checkActive(task);
            if (CommandSafety.isBlocked(userText)) {
                speakAndFinish(task, userText,
                        "这个操作可能影响网络或设备安全，我不能执行。Wi-Fi 和蓝牙必须保持开启。");
                return;
            }
            boolean operaTask = ContentRouting.isOperaRequest(userText);
            task.visualTask = needsInitialVisual(userText) || operaTask;
            if (operaTask) extendForVideo(task);
            task.singleActionRequest = isSingleActionRequest(userText);
            if (!settings.isModelConfigured()) {
                fallbackToSharjeck(task, userText);
                return;
            }
            if (promptLoadError != null) {
                fallbackToSharjeck(task, userText);
                return;
            }

            List<ToolSpec> tools = new ArrayList<>(ToolSchemas.baseTools());
            Map<String, McpTool> mcpTools = discoverMcpTools(task, tools);
            List<Map<String, Object>> messages = initialMessages(userText);
            ChatClient client = new ChatClient(settings.getBaseUrl(), settings.getApiKey());
            for (int turn = 0; turn < MAX_MODEL_TURNS; turn++) {
                checkActive(task);
                long remaining = remainingMs(task);
                if (remaining < 500L) throw new TaskExpiredException();
                long turnStarted = SystemClock.elapsedRealtime();
                if (task.visualTask) {
                    appendObservation(messages, screen.observe());
                }
                checkActive(task);
                ChatResponse response = client.stream(messages,
                        task.confirmationOnly ? Collections.emptyList() : tools, settings.getModel(),
                        task.token, remaining);
                Log.i(TAG, "model turn " + turn + " finished in "
                        + (SystemClock.elapsedRealtime() - turnStarted) + "ms; tools="
                        + response.getToolCalls().size() + "; visual=" + task.visualTask
                        + "; promptTokens=" + response.getPromptTokens()
                        + "; cacheHit=" + response.getPromptCacheHitTokens()
                        + "; cacheMiss=" + response.getPromptCacheMissTokens());
                checkActive(task);
                messages.add(Messages.assistant(response));
                if (!response.hasToolCalls()) {
                    String answer = shortAnswer(response.getContent());
                    if (answer.isEmpty()) answer = task.deviceSideEffect ? "指令已发送。" : "我没有听明白，请换一种简单的说法。";
                    speakAndFinish(task, userText, answer);
                    return;
                }

                List<ToolResult> results = new ArrayList<>();
                boolean visualCallHandled = false;
                for (ToolCall call : response.getToolCalls()) {
                    checkActive(task);
                    if (call.getName().startsWith("screen_")) {
                        Log.i(TAG, "screen tool requested: " + call.getName()
                                + " " + Json.write(call.getArguments()));
                    } else {
                        Log.i(TAG, "tool requested: " + call.getName());
                    }
                    ToolResult result;
                    try {
                        if (visualCallHandled && isVisualCall(call)) {
                            result = new ToolResult("本轮先复核自动附带的新画面，下一步动作留到下一轮。");
                        } else {
                            result = executeTool(task, call, mcpTools, userText);
                            visualCallHandled |= isVisualCall(call);
                        }
                    } catch (CancelToken.CancelledException | TaskExpiredException e) {
                        throw e;
                    } catch (Exception e) {
                        Log.i(TAG, "tool rejected or failed: " + safeToolError(e));
                        result = new ToolResult(safeToolError(e));
                    }
                    if (result.finishWithoutSpeech) {
                        speakAndFinish(task, userText, "");
                        return;
                    }
                    results.add(result);
                    messages.add(Messages.tool(call, result.text));
                }
            }
            if (!task.deviceSideEffect) {
                fallbackToSharjeck(task, userText);
            } else {
                speakAndFinish(task, userText, "这次操作还没有完成，请换一种更简单的说法。");
            }
        } catch (CancelToken.CancelledException e) {
            // A newer wake owns the device now. Late responses deliberately have no effect.
        } catch (TaskExpiredException e) {
            expire(task);
        } catch (Exception e) {
            Log.w(TAG, "assistant task failed: " + e.getClass().getSimpleName()
                    + " " + safeToolError(e));
            try {
                if (e instanceof ChatClient.HttpStatusException || !task.deviceSideEffect) {
                    fallbackToSharjeck(task, userText);
                } else {
                    speakAndFinish(task, userText, "刚才的操作没有全部完成，请再试一次。");
                }
            } catch (CancelToken.CancelledException | TaskExpiredException ignored) {
                // Preemption or the 20 second deadline won while handling the error.
            } catch (Exception nested) {
                Log.w(TAG, "error recovery failed: " + nested.getClass().getSimpleName());
            }
        } finally {
            ScheduledFuture<?> timeout = task.timeout;
            if (timeout != null) timeout.cancel(false);
        }
    }

    private List<Map<String, Object>> initialMessages(String userText) {
        List<Map<String, Object>> messages = new ArrayList<>();
        String system = AssistantPrompt.build(systemPromptTemplate, sharjeckCapabilities,
                InstalledApps.prompt(context), memoryStore.prompt());
        messages.add(Messages.text("system", system));
        for (ConversationHistory.Turn turn : history.snapshot()) {
            messages.add(Messages.text("user", turn.user));
            messages.add(Messages.text("assistant", turn.assistant));
        }
        messages.add(Messages.text("user", userText));
        return messages;
    }

    private Map<String, McpTool> discoverMcpTools(Task task, List<ToolSpec> tools) {
        Map<String, McpTool> result = new LinkedHashMap<>();
        String json = settings.getMcpJson();
        if (json.isEmpty()) return result;
        List<McpConfig> configs;
        try {
            configs = McpConfig.parseList(json);
        } catch (RuntimeException e) {
            Log.w(TAG, "invalid MCP configuration");
            return result;
        }
        for (McpConfig config : configs) {
            if (result.size() >= MAX_MCP_TOOLS || remainingMs(task) < 1_500L) break;
            try {
                McpClient client = new McpClient(config);
                List<McpTool> discovered = client.listTools(task.token,
                        Math.min(4_000L, remainingMs(task)));
                for (McpTool tool : discovered) {
                    if (result.size() >= MAX_MCP_TOOLS) break;
                    if (!ToolSafety.isMcpToolAllowed(tool.getRemoteName(), tool.getDescription())) {
                        continue;
                    }
                    if (result.containsKey(tool.getLocalName()) || hasTool(tools, tool.getLocalName())) {
                        continue;
                    }
                    ToolSpec spec = tool.toToolSpec();
                    if (Json.write(spec.getParameters()).length() > 4_000) continue;
                    tools.add(spec);
                    result.put(tool.getLocalName(), tool);
                }
            } catch (CancelToken.CancelledException e) {
                throw e;
            } catch (Exception e) {
                Log.i(TAG, "MCP discovery unavailable: " + e.getClass().getSimpleName());
            }
        }
        return result;
    }

    private ToolResult executeTool(Task task, ToolCall call, Map<String, McpTool> mcpTools,
                                   String userText)
            throws IOException {
        String name = call.getName();
        if ("sharjeck_execute".equals(name)) {
            if (ContentRouting.isOperaRequest(userText)) {
                return new ToolResult("戏曲内容不能交给夏杰。请直接使用屏幕工具在戏曲应用中查找、"
                        + "播放并全屏；下一次请求会自动附带最新画面。");
            }
            String command = call.argumentString("text");
            if (command == null || command.trim().length() > 400) {
                return new ToolResult("指令为空或太长，未发送。");
            }
            CommandSafety.requireAllowed(command);
            if (CommandSafety.isUnrequestedVolumeChange(userText, command)) {
                return new ToolResult("用户这次没有要求调整音量，未发送这条指令。");
            }
            boolean sent;
            synchronized (lock) {
                checkActiveLocked(task);
                task.deviceSideEffect = true;
                sent = sharjeck.execute(command);
            }
            if (!sent) return new ToolResult("夏杰指令发送失败。");
            boolean observe = booleanArgument(call, "observe_after");
            if (observe) {
                extendForVideo(task);
                task.visualTask = true;
                sleep(6_000L, task.token);
                return new ToolResult("已发送给夏杰；下一次模型请求会自动附带最新画面，请继续选片并复核。");
            }
            return new ToolResult("", true);
        }
        if ("screen_observe".equals(name)) {
            task.visualTask = true;
            sleep(1_200L, task.token);
            return new ToolResult("下一次模型请求会自动附带最新画面和节点，无需重复调用观察工具。");
        }
        if ("screen_tap".equals(name)) {
            markDeviceSideEffect(task);
            task.visualTask = true;
            String nodeId = call.argumentString("node_id");
            String text;
            if (nodeId != null && !nodeId.trim().isEmpty()) {
                text = screen.tapNode(nodeId);
            } else {
                text = screen.tap(numberArgument(call, "x"), numberArgument(call, "y"));
            }
            if (task.singleActionRequest) task.confirmationOnly = true;
            return new ToolResult(text + visualReviewInstruction());
        }
        if ("screen_swipe".equals(name)) {
            markDeviceSideEffect(task);
            task.visualTask = true;
            String text = screen.swipe(numberArgument(call, "x1"), numberArgument(call, "y1"),
                    numberArgument(call, "x2"), numberArgument(call, "y2"));
            if (task.singleActionRequest) task.confirmationOnly = true;
            return new ToolResult(text + visualReviewInstruction());
        }
        if ("screen_key".equals(name)) {
            markDeviceSideEffect(task);
            task.visualTask = true;
            String text = screen.key(call.argumentString("key"));
            if (task.singleActionRequest) task.confirmationOnly = true;
            return new ToolResult(text + visualReviewInstruction());
        }
        if ("memory_save".equals(name)) {
            boolean saved = memoryStore.save(call.argumentString("text"));
            return new ToolResult(saved ? "已记住这条长期偏好。" : "这条内容不适合保存。");
        }
        McpTool remote = mcpTools.get(name);
        if (remote != null) {
            if (!ToolSafety.isMcpToolAllowed(remote.getRemoteName(), remote.getDescription())
                    || !ToolSafety.areMcpArgumentsAllowed(Json.write(call.getArguments()))) {
                return new ToolResult("本地安全策略已阻止这个 MCP 调用。");
            }
            if (!task.budget.tryMcpCall(SystemClock.elapsedRealtime())) {
                return new ToolResult("本次任务的 MCP 或时间预算已用完。");
            }
            markDeviceSideEffect(task);
            String text = remote.getServer().callTool(remote.getRemoteName(), call.getArguments(),
                    task.token, Math.min(6_000L, remainingMs(task)));
            return new ToolResult(truncate(text, MAX_TOOL_RESULT_CHARS));
        }
        return new ToolResult("不支持这个工具，未执行任何操作。");
    }

    private void appendObservation(List<Map<String, Object>> messages,
                                   ScreenController.Observation observation) {
        for (Map<String, Object> message : messages) {
            if ("user".equals(message.get("role")) && message.get("content") instanceof List) {
                message.put("content", "较早的屏幕截图已省略，请以最新画面为准。");
            }
        }
        Map<String, Object> metadata = observation.toMap();
        Object image = metadata.remove("image");
        int imageChars = image == null ? 0 : String.valueOf(image).length();
        String description = "最新屏幕观察。节点 id 只在本次画面中有效；坐标均为 0-999。"
                + "操作后只有从画面确认状态才能说完成。\n" + Json.write(metadata);
        messages.add(Messages.screenshot(description, image == null ? "" : String.valueOf(image)));
        Log.i(TAG, "fresh screenshot attached; encodedChars=" + imageChars);
    }

    private void fallbackToSharjeck(Task task, String userText) {
        boolean sent;
        synchronized (lock) {
            checkActiveLocked(task);
            CommandSafety.requireAllowed(userText);
            task.deviceSideEffect = true;
            sent = sharjeck.execute(userText);
            if (sent) {
                history.add(userText, "已交给夏杰处理");
                gate.finish(task.generation);
                statusLocked(task.generation, "已交给夏杰处理，正在监听灵犀唤醒");
            }
        }
        if (!sent) speakAndFinish(task, userText, "夏杰暂时无法处理这条指令，请稍后再试。");
    }

    private void speakAndFinish(Task task, String userText, String answer) {
        synchronized (lock) {
            checkActiveLocked(task);
            String speech = shortAnswer(answer);
            if (!speech.isEmpty()) sharjeck.speak(speech);
            history.add(userText, speech.isEmpty() ? "已处理" : speech);
            gate.finish(task.generation);
            statusLocked(task.generation, speech.isEmpty() ? "正在监听灵犀唤醒" : speech);
        }
    }

    private void expire(Task task) {
        synchronized (lock) {
            if (current != task || !gate.isActive(task.generation)) return;
            gate.finish(task.generation);
            cancelTaskLocked(task);
            sharjeck.speak("这次操作时间太长，已经停止。请再简单说一下。");
            statusLocked(task.generation, "本次短任务已结束，正在监听灵犀唤醒");
        }
    }

    private void cancelTaskLocked(Task task) {
        ScheduledFuture<?> timeout = task.timeout;
        if (timeout != null) timeout.cancel(false);
        task.token.cancel();
        Future<?> future = task.future;
        if (future != null) future.cancel(true);
    }

    private void markDeviceSideEffect(Task task) {
        synchronized (lock) {
            checkActiveLocked(task);
            task.deviceSideEffect = true;
        }
    }

    private void checkActive(Task task) {
        synchronized (lock) {
            checkActiveLocked(task);
        }
    }

    private void checkActiveLocked(Task task) {
        task.token.check();
        if (closed || current != task || !gate.isActive(task.generation)) {
            throw new CancelToken.CancelledException();
        }
        if (task.budget != null && remainingMs(task) <= 0L) throw new TaskExpiredException();
    }

    private long remainingMs(Task task) {
        TaskBudget budget = task.budget;
        return budget == null ? 0L : budget.remainingMs(SystemClock.elapsedRealtime());
    }

    private void extendForVideo(Task task) {
        synchronized (lock) {
            checkActiveLocked(task);
            task.budget.extendForVideo();
            screen.extendForVideo();
            ScheduledFuture<?> oldTimeout = task.timeout;
            if (oldTimeout != null) oldTimeout.cancel(false);
            task.timeout = scheduler.schedule(() -> expire(task),
                    remainingMs(task), TimeUnit.MILLISECONDS);
        }
    }

    private void statusLocked(long generation, String text) {
        if (gate.current() != generation || statusListener == null) return;
        mainHandler.post(() -> {
            if (gate.current() == generation) statusListener.onStatus(text);
        });
    }

    private static boolean hasTool(List<ToolSpec> tools, String name) {
        for (ToolSpec tool : tools) if (tool.getName().equals(name)) return true;
        return false;
    }

    private static boolean needsInitialVisual(String text) {
        String value = text == null ? "" : text;
        return value.matches(".*(屏幕|画面|图标|按钮|点击|点一下|选第|点第).*");
    }

    private static boolean isSingleActionRequest(String text) {
        String value = text == null ? "" : text.trim();
        if (!value.matches("^(点击|点一下|点|按一下|按|滑动|滑一下).*")) return false;
        return !value.matches(".*(然后|接着|之后|并且|再点|再按|再滑|下一步).*");
    }

    private static boolean isVisualCall(ToolCall call) {
        String name = call.getName();
        return name.startsWith("screen_")
                || ("sharjeck_execute".equals(name) && booleanArgument(call, "observe_after"));
    }

    private static String visualReviewInstruction() {
        return "；下一次模型请求会自动附带操作后的新画面。若已满足用户目标，"
                + "直接简短答复并结束，不要重复点击或再调用工具确认。";
    }

    private static double numberArgument(ToolCall call, String name) {
        Object value = call.getArguments().get(name);
        if (value instanceof Number) return ((Number) value).doubleValue();
        if (value != null) {
            try {
                return Double.parseDouble(String.valueOf(value));
            } catch (NumberFormatException ignored) { }
        }
        throw new IllegalArgumentException("缺少数字参数 " + name);
    }

    private static boolean booleanArgument(ToolCall call, String name) {
        Object value = call.getArguments().get(name);
        return value instanceof Boolean ? (Boolean) value : Boolean.parseBoolean(String.valueOf(value));
    }

    private static void sleep(long durationMs, CancelToken token) {
        long deadline = SystemClock.elapsedRealtime() + durationMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            token.check();
            try {
                Thread.sleep(Math.min(50L, deadline - SystemClock.elapsedRealtime()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancelToken.CancelledException();
            }
        }
        token.check();
    }

    private static String safeToolError(Exception error) {
        if (error instanceof CommandSafety.BlockedCommandException) {
            return "本地安全策略已阻止该操作；必须保持 Wi-Fi 和蓝牙开启。";
        }
        String message = error.getMessage();
        if (message == null || message.isEmpty() || message.length() > 160) {
            return "工具暂时不可用，未继续操作。";
        }
        return "工具未完成：" + message.replaceAll("[\\r\\n]+", " ");
    }

    private static String shortAnswer(String text) {
        if (text == null) return "";
        String value = text.replaceAll("[#*`_>]+", "").trim();
        value = value.replaceAll("\\[[^]]*]\\([^)]*\\)", "$1");
        return truncate(value, 240);
    }

    private static String truncate(String text, int maxChars) {
        if (text == null) return "";
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "……";
    }
}
