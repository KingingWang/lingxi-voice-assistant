package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.screen.NodeIndex;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.skills.SkillCatalog;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/**
 * Reproducible synthetic measurements, not provider token/cache measurements or device timing.
 * Historical runs used the old video-only tool; compare the target and action sequence too.
 */
public final class RequestPerfHarnessTest {
    @Test public void printComparableSyntheticMeasurements() {
        Harness implicit = new Harness("implicit_information", LoopMode.BASELINE,
                Collections.<ScreenFacts>emptyList(), 0,
                call("weather_query", "day", "today"), answer("今天有雨，出门带伞。"));
        implicit.run("出门要不要带伞");

        Harness video = new Harness("video_fullscreen", LoopMode.GUARDED,
                standardFrames(), 0,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_tap", "node_id", "12"),
                call("screen_tap", "node_id", "7"),
                answer("已经为您全屏播放。"), answer("不应到达"));
        video.run("帮我找电视剧《西游记》，全屏播放");
        assertEquals("已经为您全屏播放。", video.reply);
        assertEquals(Collections.singletonList("我想看电视剧西游记"), video.sent);
        assertEquals(2, video.actions);
        assertEquals(4, video.requests);

        Harness simple = new Harness("simple_weather", LoopMode.BASELINE,
                Collections.<ScreenFacts>emptyList(), 0, answer("测试市今天晴。"));
        simple.run("今天天气");

        Harness single = new Harness("single_tap_review", LoopMode.BASELINE,
                Collections.<ScreenFacts>emptyList(), 0,
                call("screen_tap", "node_id", "1"), answer("已点击"));
        single.run("帮我点一下右上角");

        for (int failures = 0; failures <= 3; failures++) {
            Harness recovered = new Harness("capture_recovery_" + failures,
                    LoopMode.BASELINE, Collections.<ScreenFacts>emptyList(), failures,
                    answer("天空呈现蓝色与光的散射有关。"));
            recovered.run("天空为什么是蓝色");
        }
    }

    private static ChatResponse answer(String text) {
        return new ChatResponse(text, Collections.<ToolCall>emptyList(), "stop");
    }

    private static ChatResponse call(String name, Object... args) {
        return new ChatResponse("", Collections.singletonList(
                new ToolCall("id-" + name, name, Json.obj(args))), "tool_calls");
    }

    private static NodeIndex.Node node(int id, String text, String description) {
        return new NodeIndex.Node(id, text, description, true, false, false,
                0, 0, 200, 100);
    }

    private static ScreenFacts facts(NodeIndex.Node... nodes) {
        return ScreenFacts.from(new NodeIndex(Arrays.asList(nodes), true, false,
                new ArrayList<int[]>()), "test.video", 1, 1000, 600);
    }

    private static List<ScreenFacts> standardFrames() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts());
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        return frames;
    }

    private static final class Harness implements InvocationHandler {
        final String name;
        final TaskSession task;
        final List<ScreenFacts> frames;
        final Deque<ChatResponse> responses;
        final int transientFailures;
        final List<String> bodies = new ArrayList<>();
        final List<byte[]> toolBytes = new ArrayList<>();
        final List<String> sent = new ArrayList<>();
        final SkillCatalog manuals = videoCatalog();
        int now, requests, captures, observed = -1, actions, weatherCalls, waits;
        String reply = "";

        Harness(String name, LoopMode mode, List<ScreenFacts> frames,
                int transientFailures, ChatResponse... scripted) {
            this.name = name;
            this.frames = frames;
            this.transientFailures = transientFailures;
            responses = new ArrayDeque<>(Arrays.asList(scripted));
            AppSettings.Snapshot settings = new AppSettings.Snapshot(Json.obj(
                    "api_base_url", "https://example.org", "api_key", "test",
                    "screen_all_requests", true));
            task = new TaskSession(1L, settings, () -> now, mode);
            task.budget = new TaskBudget(0L);
        }

        void run(String user) {
            TaskRunner.Port port = (TaskRunner.Port) Proxy.newProxyInstance(
                    TaskRunner.Port.class.getClassLoader(),
                    new Class<?>[]{TaskRunner.Port.class}, this);
            reply = new TaskRunner(task, port, user, Collections.<String, String>emptyMap()).run();
            assertFalse(name, reply.isEmpty());
            report();
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args)
                throws Throwable {
            String methodName = method.getName();
            if ("initial".equals(methodName)) {
                List<Map<String, Object>> initial = new ArrayList<>();
                initial.add(Messages.text("system", "固定系统规则"));
                initial.add(Messages.text("user", String.valueOf(args[0])));
                return initial;
            }
            if ("discover".equals(methodName)) return Collections.emptyMap();
            if ("manuals".equals(methodName)) return manuals;
            if ("ask".equals(methodName)) return ask((ChatClient.RequestSource) args[0]);
            if ("observe".equals(methodName)) return observe();
            if ("currentFacts".equals(methodName)) return currentFacts();
            if ("weather".equals(methodName)) {
                weatherCalls++;
                return "测试市今天晴，最高8℃，最低1℃。";
            }
            if ("news".equals(methodName)) return "测试新闻";
            if ("send".equals(methodName) || "sendForVisualTask".equals(methodName)) {
                sent.add(String.valueOf(args[0]));
                return true;
            }
            if ("act".equals(methodName)) {
                actions++;
                task.budget.tryScreenAction(now);
                return "sent";
            }
            if ("awaitChange".equals(methodName)) {
                waits++;
                now += ((Number) args[0]).intValue();
                return null;
            }
            if ("awaitOutcome".equals(methodName)) {
                waits++;
                now += ((Number) args[1]).intValue();
                return null;
            }
            if ("usedActions".equals(methodName)) return task.budget.usedActions();
            if ("remainingMs".equals(methodName)) return task.remaining();
            if ("markBeforeAction".equals(methodName)) return 0L;
            if ("usesExternalFinalizer".equals(methodName)) return false;
            if ("toString".equals(methodName)) return name;
            if ("hashCode".equals(methodName)) return System.identityHashCode(this);
            if ("equals".equals(methodName)) return proxy == args[0];
            // checkConfiguration/checkFrame/releaseFrame/progress/trace and other defaults.
            Class<?> result = method.getReturnType();
            if (result == boolean.class) return false;
            if (result == int.class) return 0;
            if (result == long.class) return 0L;
            return null;
        }

        private ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            requests++;
            try {
                ChatClient.Request request = source.beforeUpload(source.prepare());
                List<Object> declarations = new ArrayList<>();
                for (ToolSpec tool : request.tools) declarations.add(tool.toOpenAi());
                toolBytes.add(Json.write(declarations).getBytes(StandardCharsets.UTF_8));
                bodies.add(Json.write(request.messages));
            } finally {
                source.release();
            }
            // Same synthetic model latency on baseline and optimized code.
            now += 1_000L;
            ChatResponse next = responses.pollFirst();
            if (next == null) throw new IOException("no scripted response");
            return next;
        }

        private Map<String, Object> observe() {
            observed = ++captures - 1;
            if (captures <= transientFailures) throw captureFailure();
            return Json.obj("image", "F" + captures,
                    "nodes", Collections.singletonList("node-" + captures),
                    "coverage", "complete", "action_hint", "hint-" + captures);
        }

        private ScreenFacts currentFacts() {
            return observed < 0 || frames.isEmpty() ? null
                    : frames.get(Math.min(observed, frames.size() - 1));
        }

        private RuntimeException captureFailure() {
            // The baseline has no typed failure and therefore follows its old no-retry path.
            try {
                Class<?> type = Class.forName(
                        "app.lingxi.assistant.screen.FrameCaptureException");
                Class<?> reasonType = Class.forName(
                        "app.lingxi.assistant.screen.FrameCaptureException$Reason");
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object reason = Enum.valueOf((Class<? extends Enum>) reasonType, "CAPTURE_TIMEOUT");
                return (RuntimeException) type.getMethod("of", reasonType, String.class)
                        .invoke(null, reason, "synthetic transient capture failure");
            } catch (ReflectiveOperationException absent) {
                return new IllegalStateException("synthetic transient capture failure");
            }
        }

        private void report() {
            int uploads = 0;
            int messageBytes = 0;
            int declarationBytes = 0;
            int toolChanges = 0;
            for (String body : bodies) {
                messageBytes += body.getBytes(StandardCharsets.UTF_8).length;
                if (body.contains("data:image/")) uploads++;
            }
            for (int i = 0; i < toolBytes.size(); i++) {
                declarationBytes += toolBytes.get(i).length;
                if (i > 0 && !Arrays.equals(toolBytes.get(0), toolBytes.get(i))) toolChanges++;
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("scenario", name);
            result.put("reply", reply);
            result.put("modelRequests", bodies.size());
            result.put("captureAttempts", captures);
            result.put("imageUploads", uploads);
            result.put("toolCalls", weatherCalls + actions + sent.size());
            result.put("waitCount", waits);
            result.put("simulatedElapsedMs", now);
            result.put("messageUtf8Bytes", messageBytes);
            result.put("toolDeclarationUtf8Bytes", declarationBytes);
            result.put("toolSetChanges", toolChanges);
            System.out.println("LINGXI_PERF " + Json.write(result));
        }
    }

    private static SkillCatalog videoCatalog() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("skills/video/SKILL.md", "---\nid: video\nname: 影视仓\n"
                + "description: 影视搜索与播放\npackages:\n  - test.video\n"
                + "tested_versions:\n  - 6.2.14\n---\n\nVIDEO_MANUAL_MARKER\n");
        Map<String, String> installed = new LinkedHashMap<>();
        installed.put("test.video", "6.2.14");
        return SkillCatalog.load(files, installed);
    }
}
