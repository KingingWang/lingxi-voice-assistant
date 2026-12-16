package app.lingxi.assistant.assistant;

import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.util.Json;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

final class ToolSchemas {
    private ToolSchemas() { }

    static List<ToolSpec> baseTools() {
        ArrayList<ToolSpec> tools = new ArrayList<>();
        Map<String, Object> sharjeckProps = Json.obj();
        sharjeckProps.put("text", schema("string", "交给夏杰识别并执行的完整中文指令"));
        sharjeckProps.put("observe_after", schema("boolean",
                "仅在影视搜索后需要继续看图选片时为 true，其他指令省略或 false"));
        tools.add(new ToolSpec("sharjeck_execute",
                "调用夏杰原生能力。戏曲搜索和播放禁止使用；返回只代表已发送，不代表执行成功。",
                object(sharjeckProps, "text"), true));

        Map<String, Object> tapProps = Json.obj();
        tapProps.put("node_id", schema("string", "优先使用本次截图中的节点编号"));
        tapProps.put("x", schema("number", "无节点时使用的0-999横坐标"));
        tapProps.put("y", schema("number", "无节点时使用的0-999纵坐标"));
        tools.add(new ToolSpec("screen_tap",
                "短点击。node_id与x/y二选一，优先node_id。",
                object(tapProps), true));

        Map<String, Object> swipeProps = Json.obj();
        swipeProps.put("x1", schema("number", "起点0-999横坐标"));
        swipeProps.put("y1", schema("number", "起点0-999纵坐标"));
        swipeProps.put("x2", schema("number", "终点0-999横坐标"));
        swipeProps.put("y2", schema("number", "终点0-999纵坐标"));
        tools.add(new ToolSpec("screen_swipe", "一次短滑动。",
                object(swipeProps, "x1", "y1", "x2", "y2"), true));

        Map<String, Object> keyProps = Json.obj();
        Map<String, Object> key = schema("string", "遥控器兜底按键");
        key.put("enum", Arrays.asList("up", "down", "left", "right", "enter", "back",
                "home", "menu", "play_pause", "play", "pause", "next", "previous",
                "fast_forward", "rewind"));
        keyProps.put("key", key);
        tools.add(new ToolSpec("screen_key", "仅焦点导航或点击无效时使用。",
                object(keyProps, "key"), true));

        Map<String, Object> memoryProps = Json.obj();
        memoryProps.put("text", schema("string", "用户明确表达的长期稳定偏好，80字以内"));
        tools.add(new ToolSpec("memory_save",
                "仅保存长期偏好；一次性请求、密码和敏感信息不得保存。",
                object(memoryProps, "text")));

        Map<String, Object> weatherProps = Json.obj();
        Map<String, Object> weatherDay = schema("string",
                "要查询的日期；省略表示今天。只查询当前定位，不支持指定城市");
        weatherDay.put("enum", Arrays.asList("today", "tomorrow", "day_after_tomorrow"));
        weatherProps.put("day", weatherDay);
        tools.add(new ToolSpec("weather_query",
                "直接查询当前定位的天气并返回可播报的中文文字。用户明确指定其他城市时不要使用。",
                object(weatherProps)));

        Map<String, Object> newsProps = Json.obj();
        Map<String, Object> newsCategory = schema("string", "新闻类别；省略表示最近新闻");
        newsCategory.put("enum", Arrays.asList("latest", "important", "society",
                "finance", "world"));
        newsProps.put("category", newsCategory);
        tools.add(new ToolSpec("news_query",
                "直接查询中新网最新新闻，返回三到五条标题、发布时间和链接。",
                object(newsProps)));
        return tools;
    }

    static ToolSpec videoNavigation() {
        Map<String, Object> properties = Json.obj();
        Map<String, Object> goal = schema("string", "唯一支持的影视目标");
        goal.put("enum", Collections.singletonList("PLAY_FULLSCREEN"));
        Map<String, Object> type = schema("string", "用户原话明确给出的内容类型");
        type.put("enum", Arrays.asList("TV_SERIES", "MOVIE"));
        properties.put("goal", goal);
        properties.put("title", schema("string", "当前用户原话中的精确片名，1到60个字符"));
        properties.put("content_type", type);
        return new ToolSpec("screen_navigate",
                "在已适配的精确片名结果或详情页执行受控短流程；不接受脚本或自定义步骤。",
                object(properties, "goal", "title", "content_type"), true);
    }

    private static Map<String, Object> schema(String type, String description) {
        return Json.obj("type", type, "description", description);
    }

    private static Map<String, Object> object(Map<String, Object> properties,
                                               String... required) {
        Map<String, Object> object = Json.obj("type", "object", "properties", properties);
        object.put("additionalProperties", false);
        if (required.length > 0) object.put("required", Arrays.asList(required));
        return object;
    }
}
