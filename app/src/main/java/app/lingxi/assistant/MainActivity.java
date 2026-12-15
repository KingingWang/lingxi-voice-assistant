package app.lingxi.assistant;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.config.MemoryStore;
import app.lingxi.assistant.wake.WakeService;

/** Small maintenance screen; normal use never needs to open this activity. */
public final class MainActivity extends Activity {
    private static final int REQUEST_RECORD_AUDIO = 100;

    private AppSettings settings;
    private TextView statusText;
    private EditText baseUrlInput;
    private EditText modelInput;
    private EditText apiKeyInput;
    private EditText mcpInput;

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            updateStatus();
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = new AppSettings(this);
        buildContentView();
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
        if (statusText == null) return;
        updateStatus();
        startWithPermission();
    }

    @Override protected void onStop() {
        unregisterReceiver(statusReceiver);
        super.onStop();
    }

    @Override public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_RECORD_AUDIO) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            WakeService.start(this);
        } else {
            statusText.setText("未获得录音权限，无法使用夏杰识别");
        }
    }

    private void buildContentView() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(Color.rgb(16, 20, 24));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(48, 36, 48, 48);
        scrollView.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = text("灵犀 AI 助手", 32, Color.WHITE);
        content.addView(title);
        statusText = text("服务正在启动", 20, Color.rgb(128, 203, 196));
        statusText.setPadding(0, 20, 0, 24);
        content.addView(statusText);

        baseUrlInput = input("API 地址，例如 https://api.example.com/v1",
                settings.getBaseUrl(), false);
        modelInput = input("模型名称", settings.getModel(), false);
        apiKeyInput = input("API Key（仅保存在本机）", settings.getApiKey(), true);
        mcpInput = input("MCP 配置 JSON（可选）", settings.getMcpJson(), false);
        mcpInput.setMinLines(3);
        mcpInput.setGravity(android.view.Gravity.TOP);
        content.addView(baseUrlInput);
        content.addView(modelInput);
        content.addView(apiKeyInput);
        content.addView(mcpInput);

        Button save = button("保存配置");
        save.setOnClickListener(v -> {
            settings.save(textOf(baseUrlInput), textOf(apiKeyInput),
                    textOf(modelInput), textOf(mcpInput));
            statusText.setText("配置已保存，下次唤醒生效");
        });
        content.addView(save);

        Button accessibility = button("开启屏幕节点读取（无障碍）");
        accessibility.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        content.addView(accessibility);

        Button clearMemory = button("清空长期记忆");
        clearMemory.setOnClickListener(v -> {
            new MemoryStore(this).clear();
            statusText.setText("长期记忆已清空");
        });
        content.addView(clearMemory);
        setContentView(scrollView);
    }

    private EditText input(String hint, String value, boolean password) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setHintTextColor(Color.GRAY);
        input.setTextColor(Color.WHITE);
        input.setTextSize(18);
        input.setSingleLine(true);
        input.setText(value);
        if (password) {
            input.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        } else {
            input.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_URI);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = 12;
        input.setLayoutParams(params);
        return input;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private Button button(String value) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(18);
        button.setFocusable(true);
        return button;
    }

    private void startWithPermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            WakeService.start(this);
        } else {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_AUDIO);
        }
    }

    private void updateStatus() {
        if (statusText != null) statusText.setText(WakeService.getStatus());
    }

    private static String textOf(EditText input) {
        return input.getText().toString();
    }
}
