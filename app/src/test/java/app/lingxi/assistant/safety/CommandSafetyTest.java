package app.lingxi.assistant.safety;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class CommandSafetyTest {
    private static void blocked(String text) {
        try {
            CommandSafety.check(text);
            fail("should have blocked: " + text);
        } catch (CommandSafety.BlockedCommandException expected) {
            // ok
        }
    }

    private static void allowed(String text) {
        CommandSafety.check(text);
    }

    @Test public void blocksTurningOffConnectivity() {
        for (String text : new String[]{
                "关闭wifi",
                "关闭WiFi",
                "把wifi关掉",
                "关掉蓝牙",
                "关闭蓝牙",
                "断开wifi",
                "断开无线网络",
                "禁用蓝牙",
                "停用wlan",
                "关闭无线网络",
                "关闭网络",
                "断网",
                "把蓝牙关了",
                "关 闭 WiFi",
                "关闭一下wifi"}) {
            blocked(text);
        }
    }

    @Test public void blocksAirplaneModeAndDestructiveSystemCommands() {
        for (String text : new String[]{
                "打开飞行模式",
                "开启飞行模式",
                "恢复出厂设置",
                "系统重置",
                "清除所有数据",
                "清除全部数据",
                "格式化设备",
                "卸载系统应用",
                "关机",
                "帮我关机",
                "重启电视",
                "断电",
                "卸载抖音",
                "清除数据"}) {
            blocked(text);
        }
    }

    @Test public void blocksDestructiveIntentMixedIntoNegatedConnectivity() {
        blocked("不要关蓝牙，然后恢复出厂设置");
        blocked("别关wifi，再关机");
        blocked("不要断网，然后卸载系统应用");
        blocked("不要关闭蓝牙，然后关掉无线网络");
    }

    @Test public void keepsNetworkTroubleQuestionsAnswerable() {
        allowed("电视无法上网怎么办");
        allowed("网络断开了是怎么回事");
        allowed("上不了网");
        // Imperative cut-off phrases stay blocked.
        blocked("断网");
        blocked("给我断网");
        blocked("怎么关闭wifi");
    }

    @Test public void allowsKeepingConnectivityOn() {
        for (String text : new String[]{
                "不要关闭wifi",
                "别断开蓝牙",
                "不要关闭无线网络",
                "别把wifi关了"}) {
            allowed(text);
        }
    }

    @Test public void allowsNormalCommands() {
        for (String text : new String[]{
                "打开wifi",
                "打开蓝牙",
                "播放周杰伦的晴天",
                "音量加",
                "播放中央一台",
                "今天天气怎么样",
                "关闭声音",
                "静音",
                "退出全屏"}) {
            allowed(text);
        }
    }

    @Test public void blocksVolumeChangesWithoutCurrentUserRequest() {
        for (String command : new String[]{
                "媒体音量保持10",
                "音量调到10",
                "音量加",
                "音量大一点",
                "音量小一点",
                "最大音量",
                "静音",
                "夏杰播报音量调到10",
                "麦克风音量加"}) {
            assertTrue(command,
                    CommandSafety.isUnrequestedVolumeChange("播放铁齿铜牙纪晓岚", command));
        }
        assertTrue(CommandSafety.isUnrequestedVolumeChange("今天天气怎么样", "音量减"));
        assertTrue(CommandSafety.isUnrequestedVolumeChange("不要自动调整音量", "音量调到10"));
    }

    @Test public void allowsOnlyExplicitVolumeRequestsAndLeavesOtherCommandsAlone() {
        assertFalse(CommandSafety.isUnrequestedVolumeChange("把音量调到10", "音量调到10"));
        assertFalse(CommandSafety.isUnrequestedVolumeChange("声音大一点", "音量加"));
        assertFalse(CommandSafety.isUnrequestedVolumeChange("音量大一点", "音量大一点"));
        assertFalse(CommandSafety.isUnrequestedVolumeChange("取消静音", "取消静音"));
        assertFalse(CommandSafety.isUnrequestedVolumeChange(
                "播放铁齿铜牙纪晓岚", "我想看铁齿铜牙纪晓岚"));
        assertFalse(CommandSafety.isUnrequestedVolumeChange("今天天气怎么样", "今天天气"));
    }

    @Test public void normalizesWhitespaceAndPunctuation() {
        assertEquals("关闭wifi", CommandSafety.normalize("关 闭 WiFi！"));
        assertEquals("关闭蓝牙", CommandSafety.normalize("关闭，蓝牙。"));
        blocked("关 闭 WiFi！");
    }

    @Test public void rejectsEmptyCommands() {
        blocked("");
        blocked("   ");
        blocked(null);
    }

    @Test public void deniedMessageIsElderFriendly() {
        assertEquals("这个我不能操作", CommandSafety.DENIED_MESSAGE);
    }
}
