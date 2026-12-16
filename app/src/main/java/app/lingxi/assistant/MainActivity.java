package app.lingxi.assistant;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.ui.DiagnosticsView;
import app.lingxi.assistant.ui.SettingsView;
import app.lingxi.assistant.ui.TvUi;
import app.lingxi.assistant.wake.WakeService;

/**
 * TV home for the assistant, per DESIGN.md information architecture.
 *
 * <p>Three screens share one activity: the daily home (status, wake phrase, examples,
 * try-speech), family diagnostics, and family settings. Normal use never requires opening
 * this activity; the home screen answers "can I use it, how, and what is broken" without
 * exposing keys, JSON, or wake counters.
 */
public final class MainActivity extends Activity {
    private static final int REQUEST_RECORD_AUDIO = 100;
    private static final int REQUEST_COARSE_LOCATION = 101;

    private AppSettings settings;

    private View homeScreen;
    private DiagnosticsView diagnosticsView;
    private SettingsView settingsView;

    private TextView homeStatus;
    private Button microphoneButton;
    private Button trySpeechButton;
    private Button diagnosticsButton;
    private Button settingsButton;
    private boolean permissionAsked;
    private boolean locationPermissionAsked;
    private int lastFocusedId = View.NO_ID;

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            updateHomeStatus();
            if (diagnosticsView != null && diagnosticsView.getVisibility() == View.VISIBLE) {
                diagnosticsView.refresh();
            }
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Family screens can expose configuration state; keep them out of screenshots.
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE);
        settings = new AppSettings(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(TvUi.COLOR_BG);

        homeScreen = buildHome();
        diagnosticsView = new DiagnosticsView(this);
        settingsView = new SettingsView(this);

        root.addView(homeScreen, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(diagnosticsView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(settingsView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        showHome();
    }

    @Override protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(WakeService.ACTION_STATUS);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusReceiver, filter);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        updateHomeStatus();
        if (hasMicrophonePermission()) {
            WakeService.start(this);
            requestLocationIfNeeded();
        } else if (!permissionAsked) {
            permissionAsked = true;
            requestPermissions(
                    new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_AUDIO);
        }
    }

    @Override protected void onStop() {
        settingsView.closeFeedbackPreview();
        unregisterReceiver(statusReceiver);
        super.onStop();
    }

    @Override public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_RECORD_AUDIO) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            WakeService.start(this);
            requestLocationIfNeeded();
        }
        updateHomeStatus();
    }

    private void requestLocationIfNeeded() {
        if (locationPermissionAsked || hasLocationPermission()) return;
        locationPermissionAsked = true;
        requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION},
                REQUEST_COARSE_LOCATION);
    }

    @Override public void onBackPressed() {
        if (homeScreen.getVisibility() != View.VISIBLE) {
            showHome();
            return;
        }
        super.onBackPressed();
    }

    private View buildHome() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(TvUi.COLOR_BG);
        LinearLayout content = TvUi.column(this);
        int padH = TvUi.dp(this, 40);
        int padV = TvUi.dp(this, 24);
        content.setPadding(padH, padV, padH, padV);
        content.setGravity(android.view.Gravity.CENTER);
        scroll.setFillViewport(true);

        content.addView(TvUi.text(this, "灵犀 · 语音助手", 34f, TvUi.COLOR_TEXT));

        homeStatus = TvUi.text(this, "服务正在启动", 24f, TvUi.COLOR_ACCENT);
        homeStatus.setPadding(0, TvUi.dp(this, 16), 0, TvUi.dp(this, 8));
        content.addView(homeStatus);

        microphoneButton = TvUi.button(this, "允许使用麦克风");
        microphoneButton.setVisibility(View.GONE);
        microphoneButton.setOnClickListener(v -> {
            permissionAsked = true;
            requestPermissions(
                    new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_AUDIO);
        });
        content.addView(microphoneButton, TvUi.fillMargin(this, 8));

        TextView wakeHint = TvUi.text(this, "请说：“你好灵犀”", 28f, TvUi.COLOR_TEXT);
        wakeHint.setPadding(0, TvUi.dp(this, 24), 0, TvUi.dp(this, 8));
        content.addView(wakeHint);

        TextView examples = TvUi.text(this, "试试说：“帮我暂停”  或  “回到主页”",
                20f, TvUi.COLOR_MUTED);
        examples.setGravity(android.view.Gravity.CENTER);
        content.addView(examples, TvUi.fillMargin(this, 24));
        LinearLayout actions = TvUi.row(this);
        content.addView(actions, TvUi.fill());

        trySpeechButton = TvUi.button(this, "试说一句");
        trySpeechButton.setId(R.id.button_try_speech);
        trySpeechButton.setOnClickListener(v -> {
            if (!hasMicrophonePermission()) {
                homeStatus.setText("需要麦克风权限才能使用语音");
                homeStatus.setTextColor(TvUi.COLOR_WARN);
                microphoneButton.setVisibility(View.VISIBLE);
                return;
            }
            startService(new Intent(this, WakeService.class)
                    .setAction(WakeService.ACTION_TRY_SPEECH));
            homeStatus.setText("请说：“今天真好”");
            homeStatus.setTextColor(TvUi.COLOR_ACCENT);
        });
        actions.addView(trySpeechButton, TvUi.weighted(1));

        diagnosticsButton = TvUi.button(this, "检查设备");
        diagnosticsButton.setId(R.id.button_diagnostics);
        diagnosticsButton.setOnClickListener(v -> show(diagnosticsView));
        LinearLayout.LayoutParams middle = TvUi.weighted(1);
        middle.leftMargin = middle.rightMargin = TvUi.dp(this, 12);
        actions.addView(diagnosticsButton, middle);

        settingsButton = TvUi.button(this, "家人设置");
        settingsButton.setId(R.id.button_settings);
        settingsButton.setOnClickListener(v -> show(settingsView));
        actions.addView(settingsButton, TvUi.weighted(1));

        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private void showHome() {
        settingsView.closeFeedbackPreview();
        homeScreen.setVisibility(View.VISIBLE);
        diagnosticsView.setVisibility(View.GONE);
        settingsView.setVisibility(View.GONE);
        updateHomeStatus();
        View restored = lastFocusedId == View.NO_ID
                ? null : findViewById(lastFocusedId);
        if (restored != null && restored.getVisibility() == View.VISIBLE) {
            restored.requestFocus();
        } else {
            (hasMicrophonePermission() ? trySpeechButton : microphoneButton).requestFocus();
        }
    }

    private void show(View screen) {
        if (screen != settingsView) {
            settingsView.closeFeedbackPreview();
        }
        View focused = getCurrentFocus();
        if (focused == trySpeechButton || focused == diagnosticsButton
                || focused == settingsButton) {
            lastFocusedId = focused.getId();
        }
        homeScreen.setVisibility(View.GONE);
        diagnosticsView.setVisibility(screen == diagnosticsView ? View.VISIBLE : View.GONE);
        settingsView.setVisibility(screen == settingsView ? View.VISIBLE : View.GONE);
        if (screen == diagnosticsView) {
            diagnosticsView.refresh();
            diagnosticsView.requestFocus();
        } else if (screen == settingsView) {
            settingsView.refreshMemory();
            settingsView.focusFirst();
        }
    }

    private void updateHomeStatus() {
        if (homeStatus == null) return;
        if (!hasMicrophonePermission()) {
            homeStatus.setText("需要麦克风权限才能使用语音");
            homeStatus.setTextColor(TvUi.COLOR_WARN);
            microphoneButton.setVisibility(View.VISIBLE);
            trySpeechButton.setEnabled(false);
            return;
        }
        microphoneButton.setVisibility(View.GONE);
        trySpeechButton.setEnabled(true);
        String state = WakeService.getStatus();
        if (state.startsWith("正在监听") || state.equals("正在等待唤醒")) {
            state = !WakeService.isWakeConnected() ? "语音唤醒未连接，请检查设备"
                    : settings.isModelConfigured() ? "可以叫我了" : "基础控制已就绪";
        }
        homeStatus.setText(state);
        homeStatus.setTextColor(TvUi.COLOR_ACCENT);
    }

    private boolean hasMicrophonePermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }
}
