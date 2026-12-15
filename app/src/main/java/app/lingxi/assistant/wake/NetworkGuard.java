package app.lingxi.assistant.wake;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiManager;
import android.os.Handler;

/** Application-side guard. The independent root watchdog remains the final shield. */
final class NetworkGuard extends BroadcastReceiver {
    private final Context context;
    private final Handler handler;
    private boolean registered;

    private final Runnable check = new Runnable() {
        @Override public void run() {
            ensureEnabled();
            handler.postDelayed(this, 2_000L);
        }
    };

    NetworkGuard(Context context, Handler handler) {
        this.context = context;
        this.handler = handler;
    }

    void start() {
        if (registered) return;
        registered = true;
        IntentFilter filter = new IntentFilter();
        filter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        context.registerReceiver(this, filter);
        handler.post(check);
    }

    void stop() {
        handler.removeCallbacks(check);
        if (registered) {
            context.unregisterReceiver(this);
            registered = false;
        }
    }

    @Override public void onReceive(Context context, Intent intent) {
        handler.removeCallbacks(check);
        handler.post(check);
    }

    @SuppressLint("MissingPermission") // Legacy target 28 path; the target box runs Android 9.
    private void ensureEnabled() {
        try {
            WifiManager wifi = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi != null && !wifi.isWifiEnabled()) {
                wifi.setWifiEnabled(true);
            }
        } catch (Exception ignored) {
        }
        try {
            BluetoothAdapter bluetooth = BluetoothAdapter.getDefaultAdapter();
            if (bluetooth != null && !bluetooth.isEnabled()) {
                bluetooth.enable();
            }
        } catch (Exception ignored) {
        }
    }
}
