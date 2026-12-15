package app.lingxi.assistant.screen;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class ScreenSafetyTest {
    @Test public void blocksSensitiveSystemWindows() {
        for (String pkg : new String[] {"com.android.settings", "com.android.tv.settings",
                "com.android.systemui", "com.android.packageinstaller",
                "app.lingxi.assistant", ""}) {
            try {
                ScreenSafety.checkPackageName(pkg);
                fail("sensitive package must throw: " + pkg);
            } catch (ScreenSafety.ScreenSafetyException expected) { }
        }
        ScreenSafety.checkPackageName("com.example.video");
    }

    @Test public void blocksNetworkAndBluetoothDisableTargets() {
        assertTrue(ScreenSafety.isForbiddenTarget("关闭WiFi"));
        assertTrue(ScreenSafety.isForbiddenTarget("关闭 Wi-Fi"));
        assertTrue(ScreenSafety.isForbiddenTarget("关闭蓝牙"));
        assertTrue(ScreenSafety.isForbiddenTarget("关闭无线网络"));
        assertTrue(ScreenSafety.isForbiddenTarget("断开网络"));
        assertTrue(ScreenSafety.isForbiddenTarget("飞行模式"));
        assertTrue(ScreenSafety.isForbiddenTarget("恢复出厂设置"));
    }

    @Test public void allowsNormalEntertainmentTargets() {
        assertFalse(ScreenSafety.isForbiddenTarget("播放西游记"));
        assertFalse(ScreenSafety.isForbiddenTarget("CCTV1"));
        assertFalse(ScreenSafety.isForbiddenTarget("音量"));
        assertFalse(ScreenSafety.isForbiddenTarget("我的收藏"));
    }

    @Test public void blocksDangerousKeys() {
        for (String key : new String[] {"power", "sleep", "volume_off", "wifi", ""}) {
            try {
                ScreenSafety.checkKey(key);
                fail("key must be rejected: " + key);
            } catch (ScreenSafety.ScreenSafetyException expected) {
                // expected
            }
        }
    }

    @Test public void allowsNavigationKeys() {
        for (String key : RootCommands.allowListedKeys()) {
            ScreenSafety.checkKey(key);
        }
    }

    @Test public void checkNodeTextThrowsForForbiddenText() {
        try {
            ScreenSafety.checkNodeText("关闭蓝牙");
            fail("forbidden node text must throw");
        } catch (ScreenSafety.ScreenSafetyException expected) {
            assertTrue(expected.getMessage().contains("not allowed"));
        }
    }
}
