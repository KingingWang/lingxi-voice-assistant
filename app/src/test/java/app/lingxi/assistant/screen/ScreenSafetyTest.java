package app.lingxi.assistant.screen;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class ScreenSafetyTest {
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

    @Test public void qrAndLoginTargetsAreNeverApproved() {
        assertTrue(ScreenSafety.isSensitiveTarget("登录"));
        assertTrue(ScreenSafety.isSensitiveTarget("二维码"));
        assertTrue(ScreenSafety.isSensitiveTarget("刷新二维码"));
        assertTrue(ScreenSafety.isSensitiveTarget("支付"));
        assertFalse(ScreenSafety.isSensitiveTarget("我不需要"));
        assertFalse(ScreenSafety.isSensitiveTarget("关闭"));
        for (String target : new String[] {"登录", "登录二维码", "刷新二维码", "扫码", "支付"}) {
            try {
                ScreenSafety.checkTargetText(target);
                fail("QR/login/payment target must be rejected: " + target);
            } catch (ScreenSafety.ScreenSafetyException expected) {
                // required
            }
        }
        ScreenSafety.checkTargetText("我不需要");
        ScreenSafety.checkTargetText("第03集");
    }
}
