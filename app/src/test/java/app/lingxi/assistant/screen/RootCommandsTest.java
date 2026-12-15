package app.lingxi.assistant.screen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class RootCommandsTest {
    @Test public void buildsFixedTapCommand() {
        assertEquals("input tap 100 200", RootCommands.tap(100, 200));
    }

    @Test public void buildsFixedSwipeAndClampsDuration() {
        assertEquals("input swipe 1 2 3 4 100",
                RootCommands.swipe(1, 2, 3, 4, 10));
        assertEquals("input swipe 1 2 3 4 2000",
                RootCommands.swipe(1, 2, 3, 4, 9_999));
    }

    @Test public void allowsOnlyNavigationAndMediaKeys() {
        assertEquals("input keyevent 4", RootCommands.key("back"));
        assertEquals("input keyevent 23", RootCommands.key("enter"));
        assertEquals("input keyevent 85", RootCommands.key("play_pause"));
        try {
            RootCommands.key("power");
            fail("power key must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("not allowed"));
        }
    }

    @Test public void rejectsModelSuppliedShellText() {
        try {
            RootCommands.key("back; svc wifi disable");
            fail("shell text must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("not allowed"));
        }
    }

    @Test public void rejectsUnsafeScreenshotPath() {
        try {
            RootCommands.screenshot("/data/local/tmp/../../etc/passwd");
            fail("unsafe path must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("unsafe"));
        }
        assertEquals("screencap -j /data/local/tmp/lingxi_screen_bridge/screen_1.jpg",
                RootCommands.screenshot("/data/local/tmp/lingxi_screen_bridge/screen_1.jpg"));
    }

    @Test public void rejectsNegativeAndHugeCoordinates() {
        try {
            RootCommands.tap(-1, 0);
            fail("negative coordinate must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("out of range"));
        }
    }
}
