package app.lingxi.assistant.mcp;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class McpConfigTest {
    @Test
    public void emptyAllowListBlocksEveryTool() {
        McpConfig config = new McpConfig("srv", "https://m/mcp", "", null);
        assertFalse(config.isToolAllowed("anything"));
    }

    @Test
    public void parsesEndpointList() {
        List<McpConfig> configs = McpConfig.parseList(
                "[{\"name\":\"home\",\"url\":\"https://m/mcp\",\"token\":\"t\",\"allow\":[\"light_on\"]}]");
        assertEquals(1, configs.size());
        assertEquals("home", configs.get(0).getName());
        assertTrue(configs.get(0).isToolAllowed("light_on"));
        assertFalse(configs.get(0).isToolAllowed("light_off"));
    }
}
