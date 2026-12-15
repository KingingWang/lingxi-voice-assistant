package app.lingxi.assistant.assistant;

import java.util.Locale;

/** Hard local policy for remotely discovered tools; server annotations are never authority. */
final class ToolSafety {
    private ToolSafety() { }

    static boolean isMcpToolAllowed(String name, String description) {
        String identity = ((name == null ? "" : name) + " " + (description == null ? "" : description))
                .toLowerCase(Locale.ROOT).replace('-', '_');
        String compact = identity.replaceAll("\\s+", "");
        return !containsAny(compact,
                "shell", "terminal", "adb", "ssh", "runcommand", "executecommand",
                "arbitrarycommand", "rootcommand", "su_c", "wifi", "bluetooth",
                "factoryreset", "恢复出厂", "系统重置", "关闭无线", "关闭蓝牙",
                "uninstall", "cleardata", "formatdisk", "bootloader", "airplanemode",
                "飞行模式", "packageinstaller", "permissioncontroller");
    }

    static boolean areMcpArgumentsAllowed(String serializedArguments) {
        String value = serializedArguments == null ? "" : serializedArguments
                .toLowerCase(Locale.ROOT).replaceAll("[\\s\"'\\-_]+", "");
        return !containsAny(value,
                "svcwifidisable", "svcbluetoothdisable", "settingputglobalwifion0",
                "settingputglobalbluetoothon0", "factoryreset", "恢复出厂", "系统重置",
                "关闭wifi", "关掉wifi", "关闭蓝牙", "关掉蓝牙", "断开网络",
                "pmclear", "pmuninstall", "rmrf", "reboot", "shutdown");
    }

    private static boolean containsAny(String value, String... needles) {
        for (String needle : needles) {
            if (value.contains(needle)) return true;
        }
        return false;
    }
}
