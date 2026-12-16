package app.lingxi.assistant.assistant;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import app.lingxi.assistant.llm.ToolSpec;

public class ToolSchemasTest {
    @Test public void exposesOnlyBoundedToolsAndNeverShell() {
        StringBuilder names = new StringBuilder();
        for (ToolSpec tool : ToolSchemas.baseTools()) {
            names.append(tool.getName()).append(' ');
            assertFalse(tool.getName().toLowerCase().contains("shell"));
        }
        assertTrue(names.toString().contains("sharjeck_execute"));
        assertTrue(names.toString().contains("screen_tap"));
        assertFalse(names.toString().contains("screen_observe"));
        assertTrue(names.toString().contains("memory_save"));
        assertTrue(names.toString().contains("weather_query"));
        assertTrue(names.toString().contains("news_query"));
        assertFalse(names.toString().contains("wifi"));
        assertFalse(names.toString().contains("bluetooth"));
    }

    @Test public void videoGoalIsSeparateAndRejectsArbitraryStepsBySchema() {
        ToolSpec goal = ToolSchemas.videoNavigation();
        assertTrue(goal.getName().equals("screen_navigate"));
        String schema = app.lingxi.assistant.util.Json.write(goal.getParameters());
        assertTrue(schema.contains("PLAY_FULLSCREEN"));
        assertTrue(schema.contains("TV_SERIES"));
        assertTrue(schema.contains("MOVIE"));
        assertTrue(schema.contains("\"additionalProperties\":false"));
        Object properties = goal.getParameters().get("properties");
        assertTrue(properties instanceof java.util.Map);
        java.util.Map<?, ?> fields = (java.util.Map<?, ?>) properties;
        assertFalse(fields.containsKey("steps"));
        assertFalse(fields.containsKey("script"));
        assertFalse(fields.containsKey("max_actions"));
        for (ToolSpec tool : ToolSchemas.baseTools()) {
            assertFalse(tool.getName().equals("screen_navigate"));
        }
    }
}
