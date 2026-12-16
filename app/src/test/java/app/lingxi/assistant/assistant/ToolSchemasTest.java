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
}
