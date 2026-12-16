package app.lingxi.assistant.assistant;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.safety.CommandSafety;
import app.lingxi.assistant.util.Json;

import static app.lingxi.assistant.assistant.TaskSession.Effect;

/** The same loop runs on Android and against a deterministic, recording test device. */
final class TaskRunner {
    interface Port {
        boolean send(String command);
        boolean remember(String preference);
        void extend();
        List<Map<String, Object>> initial(String user);
        Map<String, McpTool> discover(String user);
        ChatResponse ask(List<Map<String, Object>> messages, List<ToolSpec> offered) throws IOException;
        void observe(List<Map<String, Object>> messages);
        void awaitChange(long limitMs);
        String act(ToolCall call);
        String weather(String day) throws IOException;
        String news(String category) throws IOException;
    }

    private static final int MAX_HISTORY_TOOL_CHARS = 3_000;
    private final TaskSession task;
    private final Port port;
    private final String user;
    private final Map<String, String> directCommands;
    private final boolean opera, single, visualAllowed;

    TaskRunner(TaskSession task, Port port, String user,
               Map<String, String> directCommands) {
        this.task = task;
        this.port = port;
        this.user = user;
        this.directCommands = directCommands == null
                ? Collections.emptyMap() : directCommands;
        opera = ContentRouting.isOperaRequest(user);
        single = IntentRouter.isSingleAction(user);
        visualAllowed = task.settings.screenEnabled && IntentRouter.isVisualRequest(user);
    }

    String run() {
        task.transcript.add(Messages.text("user", user));
        task.check();
        if (IntentRouter.isCancel(user)) return "好的，已停止。";
        if (CommandSafety.isBlocked(user)) return "这个操作我不能执行。";
        String fast = IntentRouter.fastCommand(user, task.settings.favorites, directCommands);
        if (!fast.isEmpty()) return sendOnce(fast);
        if (!task.settings.configured()) return unavailable();
        task.visual = opera || IntentRouter.needsInitialVisual(user);
        if (task.visual && !visualAllowed) return "请先让家人在设置中开启看图功能。";
        if (opera) port.extend();
        try {
            return modelLoop();
        } catch (ChatClient.ProtocolException e) {
            return incomplete();
        } catch (IOException e) {
            task.check();
            return unavailable();
        }
    }

    private String modelLoop() throws IOException {
        IntentRouter.InformationRequest information = IntentRouter.informationRequest(user);
        ToolCall prefetched = null;
        String prefetchedResult = "";
        if (information != null) {
            prefetched = informationCall(information);
            try {
                prefetchedResult = prefetch(information);
            } catch (IOException error) {
                task.check();
                String fallback = informationFallback(information.label());
                if (fallback == null) {
                    task.transcript.add(Messages.assistant(response(prefetched)));
                    task.transcript.add(Messages.tool(prefetched, nativeToolResult()));
                    return "";
                }
                return fallback;
            }
        }
        List<Map<String, Object>> messages = port.initial(user);
        if (prefetched != null) {
            messages.add(Messages.assistant(response(prefetched)));
            messages.add(Messages.tool(prefetched, prefetchedResult));
            task.transcript.add(Messages.assistant(response(prefetched)));
            task.transcript.add(Messages.tool(prefetched, historyResult(prefetchedResult)));
        }
        Map<String, McpTool> remote = visualAllowed || IntentRouter.wantsMemory(user)
                ? Collections.emptyMap() : port.discover(user);
        for (int turn = 0; turn < 8; turn++) {
            task.check();
            if (task.visual) port.observe(messages);
            List<ToolSpec> offered = tools(remote);
            task.check();
            ChatResponse response = port.ask(messages, offered);
            task.check();
            if (!response.hasToolCalls()) {
                String answer = ExecutionPolicy.speech(response.getContent());
                return answer.isEmpty() ? incomplete() : answer;
            }
            if (!ExecutionPolicy.valid(response, offered)) return incomplete();
            ToolCall call = response.getToolCalls().get(0);
            messages.add(Messages.assistant(response));
            task.nativeToolNote = "";
            String result = execute(call, remote.get(call.getName()));
            if (task.effect != Effect.REJECTED) {
                task.transcript.add(Messages.assistant(response));
                task.transcript.add(Messages.tool(call, result == null
                        ? nativeToolResult() : historyResult(result)));
            }
            if (result == null) return ""; // native app owns speech
            if (task.effect == Effect.REJECTED) return result;
            messages.add(Messages.tool(call, result));
        }
        return incomplete();
    }

    private ToolCall informationCall(IntentRouter.InformationRequest information) {
        boolean weather = information.kind == IntentRouter.InformationRequest.Kind.WEATHER;
        return new ToolCall(weather ? "prefetch-weather" : "prefetch-news",
                weather ? "weather_query" : "news_query",
                weather ? Json.obj("day", information.argument)
                        : Json.obj("category", information.argument));
    }

    private ChatResponse response(ToolCall call) {
        return new ChatResponse("", Collections.singletonList(call), "tool_calls");
    }

    private String prefetch(IntentRouter.InformationRequest information) throws IOException {
        task.check();
        String result = information.kind == IntentRouter.InformationRequest.Kind.WEATHER
                ? port.weather(information.argument) : port.news(information.argument);
        task.effect = Effect.INFO;
        task.informationSpeech = ExecutionPolicy.speech(result);
        return result;
    }

    private List<ToolSpec> tools(Map<String, McpTool> remote) {
        if (task.confirmationOnly) return Collections.emptyList();
        List<ToolSpec> offered = new ArrayList<>();
        for (ToolSpec tool : ToolSchemas.baseTools()) {
            String name = tool.getName();
            if ("sharjeck_execute".equals(name)) {
                if (remote.isEmpty() && IntentRouter.allowsNative(user) && task.nativeCalls < 2
                        && (task.effect == Effect.NONE || !task.search.isEmpty())) offered.add(tool);
            } else if ("memory_save".equals(name)) {
                if (IntentRouter.wantsMemory(user) && task.effect == Effect.NONE) offered.add(tool);
            } else if (visualAllowed && ("screen_observe".equals(name)
                    || (task.visual && IntentRouter.mayActOnScreen(user)))) {
                offered.add(tool);
            } else if ("weather_query".equals(name) || "news_query".equals(name)) {
                offered.add(tool);
            }
        }
        for (McpTool tool : remote.values()) offered.add(tool.toToolSpec());
        return offered;
    }

    private String execute(ToolCall call, McpTool remote) throws IOException {
        task.check();
        String name = call.getName();
        String text = call.argumentString("text");
        if ("sharjeck_execute".equals(name)) {
            boolean observe = Boolean.TRUE.equals(call.getArguments().get("observe_after"));
            if (!IntentRouter.allowsNative(text)) return reject("我不能这样操作。");
            if (observe && !visualAllowed) return reject("看图功能暂时不可用。");
            if (task.nativeCalls > 0 && (!observe || !task.search.equals(text) || single)) {
                return reject("已停止重复操作。");
            }
            String result = sendOnce(text);
            if (!result.isEmpty()) return result;
            if (!observe) return null;
            task.search = text;
            port.extend();
            task.visual = true;
            port.awaitChange(3000L);
            return "已发送搜索，请根据新画面复核。";
        }
        if ("screen_observe".equals(name)) {
            if (task.visual) port.awaitChange(1200L);
            task.visual = true;
            return "下一轮将附带最新画面。";
        }
        if ("memory_save".equals(name)) {
            task.effect = Effect.UNKNOWN;
            if (!port.remember(text)) return reject("这条偏好没有保存。");
            task.effect = Effect.VERIFIED;
            task.confirmationOnly = true;
            return "已记住这条长期偏好。";
        }
        if ("weather_query".equals(name)) {
            try {
                String result = port.weather(call.argumentString("day"));
                task.effect = Effect.INFO;
                task.informationSpeech = ExecutionPolicy.speech(result);
                return result;
            } catch (IOException error) {
                task.check();
                return informationFallback("天气");
            }
        }
        if ("news_query".equals(name)) {
            try {
                String result = port.news(call.argumentString("category"));
                task.effect = Effect.INFO;
                task.informationSpeech = ExecutionPolicy.speech(result);
                return result;
            } catch (IOException error) {
                task.check();
                return informationFallback("新闻");
            }
        }
        if (remote != null) {
            if (!ToolSafety.areMcpArgumentsAllowed(Json.write(call.getArguments()))
                    || !task.budget.tryMcpCall(task.clock.getAsLong())) {
                return reject("这次不能再调用扩展服务。");
            }
            task.effect = Effect.UNKNOWN;
            String result = remote.getServer().callTool(remote.getRemoteName(), call.getArguments(),
                    task.token, Math.min(6000L, task.remaining()));
            task.effect = Effect.SENT;
            return result.length() > 5000 ? result.substring(0, 5000) : result;
        }
        task.effect = Effect.UNKNOWN;
        String result = port.act(call);
        task.effect = Effect.SENT;
        task.search = "";
        task.confirmationOnly = single;
        return result + "；请根据新画面复核，不能确认时不要声称完成。";
    }

    private String informationFallback(String label) {
        if (task.effect != Effect.NONE || task.nativeCalls > 0
                || !IntentRouter.allowsNative(user)) {
            return label + "服务暂不可用。";
        }
        String result = sendOnce(user);
        if (!result.isEmpty()) return result;
        task.nativeToolNote = "直接查询失败，已把用户原话交给夏杰处理。";
        return null;
    }

    private String nativeToolResult() {
        return task.nativeToolNote.isEmpty()
                ? "指令已发送给夏杰，执行结果未核实。" : task.nativeToolNote;
    }

    private static String historyResult(String result) {
        return result.length() <= MAX_HISTORY_TOOL_CHARS
                ? result : result.substring(0, MAX_HISTORY_TOOL_CHARS);
    }

    private String sendOnce(String command) {
        if (opera || command.length() > 400 || CommandSafety.isBlocked(command)
                || ContentRouting.isOperaRequest(command)
                || command.matches(".*(验证码|支付|密码|登录|授权确认|购买|转账).*")
                || CommandSafety.isUnrequestedVolumeChange(user, command)) {
            return reject("这个操作我不能执行。");
        }
        task.check();
        task.effect = Effect.UNKNOWN;
        task.nativeCalls++;
        if (!port.send(command)) return reject("指令没有发出，请检查语音服务。");
        task.effect = Effect.SENT;
        return "";
    }

    private String unavailable() {
        if (task.effect != Effect.NONE) return incomplete();
        if (!opera && !task.visual && IntentRouter.mayFallback(user)) return sendOnce(user);
        return opera ? "现在还不能帮您找戏曲，请检查智能服务。"
                : "智能服务暂不可用，您还可以用暂停、返回等基础指令。";
    }

    private String reject(String message) {
        task.effect = Effect.REJECTED;
        return message;
    }

    String incomplete() {
        if (task.effect == Effect.SENT) return "指令已发出，但没能确认结果。";
        if (task.effect == Effect.VERIFIED) return "已记住您的偏好。";
        if (task.effect == Effect.INFO && !task.informationSpeech.isEmpty()) {
            return task.informationSpeech;
        }
        if (task.effect == Effect.INFO) return "信息已经查到，但没能整理成播报。";
        return "这次没能完成，请换个说法再试。";
    }
}
