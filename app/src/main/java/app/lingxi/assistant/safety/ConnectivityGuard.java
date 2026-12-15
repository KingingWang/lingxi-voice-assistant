package app.lingxi.assistant.safety;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Log;

/**
 * Restores Wi-Fi/Bluetooth without ever exposing a way to turn them off.
 *
 * <p>This is the in-app half of the shield. The independent root watchdog
 * ({@code device/lingxi-network-guard}) is the final guarantee, because this process can be
 * killed. Neither component contains a disable path.
 */
public final class ConnectivityGuard {
    private static final String TAG = "LingxiConnectivity";

    private ConnectivityGuard() {
    }

    /** Returns true when both radios report enabled. */
    public static boolean isEnabled(Context context) {
        return wifiEnabled(context) && bluetoothEnabled();
    }

    /** Enables Wi-Fi/Bluetooth if needed; returns true when both are enabled afterwards. */
    public static boolean ensureEnabled(Context context) {
        enableWifi(context);
        enableBluetooth();
        return isEnabled(context);
    }

    private static boolean wifiEnabled(Context context) {
        try {
            WifiManager wifi = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            return wifi != null && wifi.isWifiEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean bluetoothEnabled() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            return adapter != null && adapter.isEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void enableWifi(Context context) {
        try {
            WifiManager wifi = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi != null && !wifi.isWifiEnabled()) {
                Log.w(TAG, "wi-fi was off; restoring");
                wifi.setWifiEnabled(true);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "wi-fi restore needs the root watchdog", e);
        }
    }

    @SuppressLint("MissingPermission") // Legacy target 28 path; Android 12+ runtime permission is not required.
    private static void enableBluetooth() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null && !adapter.isEnabled()) {
                Log.w(TAG, "bluetooth was off; restoring");
                adapter.enable();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "bluetooth restore needs the root watchdog", e);
        }
    }

    /** Human-readable radio state, used by the status UI. */
    public static String state(Context context) {
        return (wifiEnabled(context) ? "Wi-Fi 开" : "Wi-Fi 关")
                + "，" + (bluetoothEnabled() ? "蓝牙 开" : "蓝牙 关");
    }

    static boolean sdkAtLeast(int sdk) {
        return Build.VERSION.SDK_INT >= sdk;
    }
}
