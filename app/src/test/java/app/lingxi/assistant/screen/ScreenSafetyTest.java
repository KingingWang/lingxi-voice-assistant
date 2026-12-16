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

    @Test public void credentialPromptsAreHardSensitiveWindowLevel() {
        assertTrue(ScreenSafety.isHardSensitive("请输入密码"));
        assertTrue(ScreenSafety.isHardSensitive("验证码"));
        assertTrue(ScreenSafety.isHardSensitive("OTP"));
        assertTrue(ScreenSafety.isHardSensitive("扫码登录"));
        assertTrue(ScreenSafety.isHardSensitive("登录二维码"));
        assertTrue(ScreenSafety.isHardSensitive("刷新二维码"));
        assertTrue(ScreenSafety.isHardSensitive("请使用手机扫码"));
        assertTrue(ScreenSafety.isHardSensitive("账号登录"));
        assertTrue(ScreenSafety.isHardSensitive("QR Code"));
        assertTrue(ScreenSafety.isHardSensitive("立即支付"));
        assertTrue(ScreenSafety.isHardSensitive("授权确认"));
        assertFalse("a bare login tab must not block the whole window",
                ScreenSafety.isHardSensitive("登录"));
        assertFalse(ScreenSafety.isHardSensitive("我不需要"));
        assertFalse(ScreenSafety.isHardSensitive("关闭"));
        assertFalse(ScreenSafety.isHardSensitive("播放"));
        assertFalse(ScreenSafety.isHardSensitive(null));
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
