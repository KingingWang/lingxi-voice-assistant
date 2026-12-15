package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ToolSafetyTest {
    @Test public void rejectsDeviceAndShellToolsEvenWhenServerAllowsThem() {
        assertFalse(ToolSafety.isMcpToolAllowed("shell", "run a command"));
        assertFalse(ToolSafety.isMcpToolAllowed("wifi_control", "turn wifi on or off"));
        assertFalse(ToolSafety.isMcpToolAllowed("device", "factory reset the box"));
        assertTrue(ToolSafety.isMcpToolAllowed("weather", "query current weather"));
    }

    @Test public void blocksDangerousArgumentsWithoutBlockingOrdinaryResearch() {
        assertFalse(ToolSafety.areMcpArgumentsAllowed("{\"command\":\"svc wifi disable\"}"));
        assertFalse(ToolSafety.areMcpArgumentsAllowed("{\"text\":\"请关闭蓝牙\"}"));
        assertTrue(ToolSafety.areMcpArgumentsAllowed("{\"query\":\"WiFi 发展历史\"}"));
    }
}
