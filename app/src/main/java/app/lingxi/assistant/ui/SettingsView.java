package app.lingxi.assistant.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.config.MemoryStore;
import app.lingxi.assistant.feedback.FeedbackRuntime;
import app.lingxi.assistant.feedback.FeedbackSettings;
import app.lingxi.assistant.feedback.FeedbackView;
import app.lingxi.assistant.feedback.SubtitlePolicy;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.mcp.McpConfig;
import app.lingxi.assistant.skills.SkillCatalog;
import app.lingxi.assistant.util.Json;
import app.lingxi.assistant.wake.WakeService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Family settings screen: model, screen opt-in, favorites, MCP endpoints and memory.
 *
 * <p>Secret handling rules from DESIGN.md and the optimization plan: saved credentials are
 * never echoed into any field. Leaving the model key field empty keeps the current key only
 * while the base URL is unchanged; changing the base URL requires typing a new key, so an
 * old credential can never be sent to a new endpoint by save or by the connection test.
 * MCP endpoints are edited as structured rows; a saved token is marked present,
 * is kept while the endpoint URL is unchanged, and is dropped as soon as
 * the URL changes. Save and validation run off the main thread; status text shows at most a
 * numeric HTTP code and never credentials.
 */
public final class SettingsView extends ScrollView {
    private static final int MAX_FAVORITES = 3;
    private static final int MAX_MCP_ENDPOINTS = 3;
    private static final long VALIDATE_TIMEOUT_MS = 15_000L;
    private static final String FEEDBACK_PREVIEW_TEXT = "今天晴，适合出门走走。";

    private final AppSettings settings;
    private MemoryStore memoryStore;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final TextView statusText;
    private final EditText baseUrlInput;
    private final EditText modelInput;
    private final EditText apiKeyInput;
    private final EditText ttsModelInput;
    private final EditText ttsBaseUrlInput;
    private final EditText ttsApiKeyInput;
    private final Button clearKeyButton;
    private final Button validateButton;
    private final CheckBox screenEnabledBox;
    private final LinearLayout skillsContainer;
    private final Map<String, CheckBox> skillBoxes = new LinkedHashMap<>();
    private final CheckBox feedbackEnabledBox;
    private final CheckBox feedbackStatusBox;
    private final CheckBox feedbackSubtitlesBox;
    private final CheckBox feedbackEchoBox;
    private final Button feedbackSizeButton;
    private final Button feedbackPositionButton;
    private final Button feedbackDurationButton;
    private final Button feedbackPreviewButton;
    private final Button feedbackSaveButton;
    private final FrameLayout feedbackPreviewContainer;
    private final EditText[] favoriteAlias = new EditText[MAX_FAVORITES];
    private final EditText[] favoriteCommand = new EditText[MAX_FAVORITES];
    private final EditText[] mcpName = new EditText[MAX_MCP_ENDPOINTS];
    private final EditText[] mcpUrl = new EditText[MAX_MCP_ENDPOINTS];
    private final EditText[] mcpToken = new EditText[MAX_MCP_ENDPOINTS];
    private final TextView[] mcpTokenState = new TextView[MAX_MCP_ENDPOINTS];
    private final EditText[] mcpTools = new EditText[MAX_MCP_ENDPOINTS];
    private final List<McpConfig> savedMcp = new ArrayList<>();
    private final LinearLayout memoryContainer;
    private final Button saveButton;

    private boolean clearKeyRequested;
    private String feedbackSize = FeedbackSettings.SIZE_STANDARD;
    private String feedbackPosition = FeedbackSettings.POSITION_BOTTOM;
    private String feedbackDuration = FeedbackSettings.DURATION_STANDARD;
    private Runnable feedbackPreviewHide;

    public SettingsView(Context context) {
        super(context);
        this.settings = new AppSettings(context);
        setBackgroundColor(TvUi.COLOR_BG);

        LinearLayout content = TvUi.column(context);
        int pad = TvUi.dp(context, 48);
        content.setPadding(pad, TvUi.dp(context, 32), pad, pad);

        content.addView(TvUi.text(context, "家人设置", 32f, TvUi.COLOR_TEXT));
        statusText = TvUi.text(context, "修改后请点击页面底部的“保存配置”。", 18f, TvUi.COLOR_MUTED);
        statusText.setPadding(0, TvUi.dp(context, 8), 0, TvUi.dp(context, 8));
        content.addView(statusText);

        content.addView(TvUi.section(context, "AI 模型"));
        content.addView(TvUi.text(context, "服务地址", 18, TvUi.COLOR_TEXT));
        baseUrlInput = TvUi.field(context, "API 地址（https://…）", settings.getBaseUrl(), false);
        content.addView(baseUrlInput, TvUi.fillMargin(context, 8));
        content.addView(TvUi.text(context, "模型名称", 18, TvUi.COLOR_TEXT));
        modelInput = TvUi.field(context, "模型名称", settings.getModel(), false);
        content.addView(modelInput, TvUi.fillMargin(context, 8));
        content.addView(TvUi.text(context, "服务密钥", 18, TvUi.COLOR_TEXT));
        apiKeyInput = TvUi.field(context,
                settings.getApiKey().isEmpty() ? "API Key" : "API Key（已保存，留空表示不修改）",
                "", true);
        content.addView(apiKeyInput, TvUi.fillMargin(context, 8));
        LinearLayout keyRow = TvUi.row(context);
        clearKeyButton = TvUi.button(context, "清除已保存的 Key");
        keyRow.addView(clearKeyButton, TvUi.weighted(1f));
        validateButton = TvUi.button(context, "验证连接");
        validateButton.setOnClickListener(v -> validateConnection());
        LinearLayout.LayoutParams validateParams = TvUi.weighted(1f);
        validateParams.leftMargin = TvUi.dp(context, 8);
        keyRow.addView(validateButton, validateParams);
        content.addView(keyRow, TvUi.fillMargin(context, 8));

        content.addView(TvUi.section(context, "云端 TTS（可选）"));
        content.addView(TvUi.text(context, "TTS 模型", 18, TvUi.COLOR_TEXT));
        ttsModelInput = TvUi.field(context, "留空使用夏杰 TTS", settings.getTtsModel(), false);
        content.addView(ttsModelInput, TvUi.fillMargin(context, 8));
        content.addView(TvUi.text(context, "TTS 服务地址", 18, TvUi.COLOR_TEXT));
        ttsBaseUrlInput = TvUi.field(context, "留空沿用 AI 地址",
                settings.getTtsBaseUrl(), false);
        content.addView(ttsBaseUrlInput, TvUi.fillMargin(context, 8));
        content.addView(TvUi.text(context, "TTS 服务密钥", 18, TvUi.COLOR_TEXT));
        ttsApiKeyInput = TvUi.field(context,
                settings.getTtsApiKey().isEmpty()
                        ? "同一地址可留空沿用 AI Key" : "TTS Key（已保存，留空表示不修改）",
                "", true);
        content.addView(ttsApiKeyInput, TvUi.fillMargin(context, 8));
        clearKeyButton.setOnClickListener(v -> {
            clearKeyRequested = true;
            apiKeyInput.setText("");
            baseUrlInput.setText("");
            ttsModelInput.setText("");
            ttsBaseUrlInput.setText("");
            ttsApiKeyInput.setText("");
            status("保存后清除模型地址和密钥，改用基础控制。", TvUi.COLOR_WARN);
        });
        content.addView(TvUi.text(context,
                "回答生成期间会按句并行合成。云端不可用或播放失败时自动回退夏杰；"
                        + "更换 TTS 地址不会复用其他地址的密钥。",
                16f, TvUi.COLOR_MUTED), TvUi.fillMargin(context, 12));

        content.addView(TvUi.section(context, "屏幕控制"));
        screenEnabledBox = new CheckBox(context);
        screenEnabledBox.setText("允许每次助手模型请求都发送最新截图和可点击节点，并控制电视（默认关闭）");
        screenEnabledBox.setTextSize(18f);
        screenEnabledBox.setTextColor(TvUi.COLOR_TEXT);
        screenEnabledBox.setFocusable(true);
        screenEnabledBox.setChecked(settings.isScreenEnabled());
        content.addView(screenEnabledBox, TvUi.fillMargin(context, 8));
        content.addView(TvUi.text(context, "唤醒后可在识别期间预先截图。除明确的纯天气、纯新闻短问答外，"
                + "普通问答也会发送画面给所选模型。页面内容不会中止任务；截图不可用时不发送画面，"
                + "也不操作屏幕。"
                + "试说、验证连接不发图。",
                18f, TvUi.COLOR_MUTED), TvUi.fillMargin(context, 12));
        Button accessibilityButton = TvUi.button(context, "开启屏幕节点读取（无障碍）");
        accessibilityButton.setOnClickListener(v ->
                context.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        content.addView(accessibilityButton, TvUi.fillMargin(context, 8));

        content.addView(TvUi.section(context, "应用技能"));
        content.addView(TvUi.text(context,
                context.getString(app.lingxi.assistant.R.string.skill_note),
                16f, TvUi.COLOR_MUTED), TvUi.fillMargin(context, 8));
        skillsContainer = TvUi.column(context);
        content.addView(skillsContainer, TvUi.fillMargin(context, 12));

        content.addView(TvUi.section(context, "语音反馈"));
        feedbackEnabledBox = feedbackCheckBox(context,
                "在其他应用上方显示语音反馈（默认关闭）");
        content.addView(feedbackEnabledBox, TvUi.fillMargin(context, 8));
        feedbackStatusBox = feedbackCheckBox(context, "显示正在听和处理进度");
        content.addView(feedbackStatusBox, TvUi.fillMargin(context, 8));
        feedbackSubtitlesBox = feedbackCheckBox(context, "显示回答字幕和信息卡片");
        content.addView(feedbackSubtitlesBox, TvUi.fillMargin(context, 8));
        feedbackEchoBox = feedbackCheckBox(context, "显示我刚说的话（同屋的人也能看到）");
        content.addView(feedbackEchoBox, TvUi.fillMargin(context, 8));
        LinearLayout feedbackOptions = TvUi.row(context);
        feedbackSizeButton = TvUi.button(context, "");
        feedbackSizeButton.setOnClickListener(v -> cycleFeedbackSize());
        feedbackOptions.addView(feedbackSizeButton, TvUi.weighted(1f));
        feedbackPositionButton = TvUi.button(context, "");
        feedbackPositionButton.setOnClickListener(v -> cycleFeedbackPosition());
        LinearLayout.LayoutParams positionParams = TvUi.weighted(1f);
        positionParams.leftMargin = TvUi.dp(context, 8);
        feedbackOptions.addView(feedbackPositionButton, positionParams);
        feedbackDurationButton = TvUi.button(context, "");
        feedbackDurationButton.setOnClickListener(v -> cycleFeedbackDuration());
        LinearLayout.LayoutParams durationParams = TvUi.weighted(1f);
        durationParams.leftMargin = TvUi.dp(context, 8);
        feedbackOptions.addView(feedbackDurationButton, durationParams);
        content.addView(feedbackOptions, TvUi.fillMargin(context, 8));
        content.addView(TvUi.text(context,
                "只显示提示和字幕，不会因此向模型发送屏幕。跨应用显示需要启用灵犀无障碍服务；"
                        + "不开启也能说话。", 16f, TvUi.COLOR_MUTED),
                TvUi.fillMargin(context, 8));
        feedbackPreviewContainer = new FrameLayout(context);
        feedbackPreviewContainer.setVisibility(GONE);
        feedbackPreviewContainer.setBackgroundColor(TvUi.COLOR_BG);
        content.addView(feedbackPreviewContainer, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, TvUi.dp(context, 180)));
        LinearLayout feedbackActions = TvUi.row(context);
        feedbackPreviewButton = TvUi.button(context, "预览字幕效果");
        feedbackPreviewButton.setOnClickListener(v -> previewFeedback());
        feedbackActions.addView(feedbackPreviewButton, TvUi.weighted(1f));
        feedbackSaveButton = TvUi.button(context, "保存语音反馈");
        feedbackSaveButton.setOnClickListener(v -> saveFeedback());
        LinearLayout.LayoutParams feedbackSaveParams = TvUi.weighted(1f);
        feedbackSaveParams.leftMargin = TvUi.dp(context, 8);
        feedbackActions.addView(feedbackSaveButton, feedbackSaveParams);
        content.addView(feedbackActions, TvUi.fillMargin(context, 16));

        content.addView(TvUi.section(context, "常用说法（最多 " + MAX_FAVORITES + " 条）"));
        content.addView(TvUi.text(context,
                "把老人常说的别名映射为完整指令，例如“新闻台”→“播放中央一台频道”。"
                        + "指令需以“打开”“切换到”或“播放…频道”开头。",
                16f, TvUi.COLOR_MUTED), TvUi.fillMargin(context, 8));
        for (int i = 0; i < MAX_FAVORITES; i++) {
            LinearLayout row = TvUi.row(context);
            favoriteAlias[i] = TvUi.field(context, "常说的话", "", false);
            row.addView(favoriteAlias[i], TvUi.weighted(1f));
            favoriteCommand[i] = TvUi.field(context, "对应指令", "", false);
            LinearLayout.LayoutParams commandParams = TvUi.weighted(2f);
            commandParams.leftMargin = TvUi.dp(context, 8);
            row.addView(favoriteCommand[i], commandParams);
            content.addView(row, TvUi.fillMargin(context, 8));
        }

        content.addView(TvUi.section(context, "MCP 扩展（可选）"));
        Button importMcp = TvUi.button(context, "高级：导入扩展 JSON");
        importMcp.setOnClickListener(v -> importEndpoints());
        content.addView(importMcp, TvUi.fillMargin(context, 8));
        content.addView(TvUi.text(context,
                "每个扩展填写名称、HTTPS 地址和允许的工具名（逗号分隔）。允许列表为空时，"
                        + "该扩展的任何工具都不会执行。已保存的令牌不会显示；地址不变时保留，"
                        + "修改地址后必须重新输入。每个助手任务都会发现并固定已允许的工具定义，"
                        + "但只有当前原话明确点名扩展或泛称“扩展/MCP”时才允许实际调用。",
                16f, TvUi.COLOR_MUTED), TvUi.fillMargin(context, 8));
        for (int i = 0; i < MAX_MCP_ENDPOINTS; i++) {
            final int index = i;
            LinearLayout card = TvUi.column(context);
            card.setBackgroundResource(app.lingxi.assistant.R.drawable.bg_card);
            int cardPad = TvUi.dp(context, 14);
            card.setPadding(cardPad, cardPad, cardPad, cardPad);
            card.addView(TvUi.text(context, "扩展 " + (i + 1), 18f, TvUi.COLOR_ACCENT),
                    TvUi.fillMargin(context, 8));
            LinearLayout nameRow = TvUi.row(context);
            mcpName[i] = TvUi.field(context, "名称（字母或数字）", "", false);
            nameRow.addView(mcpName[i], TvUi.weighted(1f));
            mcpTokenState[i] = TvUi.text(context, "", 16f, TvUi.COLOR_MUTED);
            mcpTokenState[i].setPadding(TvUi.dp(context, 12), 0, 0, 0);
            nameRow.addView(mcpTokenState[i]);
            card.addView(nameRow, TvUi.fillMargin(context, 8));
            mcpUrl[i] = TvUi.field(context, "地址（https://…）", "", false);
            card.addView(mcpUrl[i], TvUi.fillMargin(context, 8));
            mcpToken[i] = TvUi.field(context, "令牌（可选，留空表示不修改）", "", true);
            mcpToken[i].setOnFocusChangeListener((v, focused) -> {
                if (focused) mcpToken[index].setHint("令牌（可选，留空表示不修改）");
            });
            card.addView(mcpToken[i], TvUi.fillMargin(context, 8));
            mcpTools[i] = TvUi.field(context, "允许的工具名，逗号分隔", "", false);
            card.addView(mcpTools[i], TvUi.fill());
            content.addView(card, TvUi.fillMargin(context, 12));
        }

        content.addView(TvUi.section(context, "长期记忆"));
        memoryContainer = TvUi.column(context);
        content.addView(memoryContainer, TvUi.fillMargin(context, 8));
        Button clearMemoryButton = TvUi.button(context, "清空全部记忆");
        clearMemoryButton.setOnClickListener(v -> confirmClearMemory());
        content.addView(clearMemoryButton, TvUi.fillMargin(context, 8));

        saveButton = TvUi.button(context, "保存配置");
        saveButton.setOnClickListener(v -> save());
        content.addView(saveButton, TvUi.fillMargin(context, 16));

        addView(content, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        refresh();
    }

    /** Reloads persisted values; called whenever the screen becomes visible. */
    public void refresh() {
        baseUrlInput.setText(settings.getBaseUrl());
        modelInput.setText(settings.getModel());
        ttsModelInput.setText(settings.getTtsModel());
        ttsBaseUrlInput.setText(settings.getTtsBaseUrl());
        ttsApiKeyInput.setText("");
        ttsApiKeyInput.setHint(settings.getTtsApiKey().isEmpty()
                ? "同一地址可留空沿用 AI Key" : "TTS Key（已保存，留空表示不修改）");
        apiKeyInput.setText("");
        apiKeyInput.setHint(settings.getApiKey().isEmpty()
                ? "API Key" : "API Key（已保存，留空表示不修改）");
        clearKeyRequested = false;
        screenEnabledBox.setChecked(settings.isScreenEnabled());
        rebuildSkills();
        refreshFeedback();
        Map<String, String> favorites = settings.getFavorites();
        int index = 0;
        for (Map.Entry<String, String> entry : favorites.entrySet()) {
            if (index >= MAX_FAVORITES) break;
            favoriteAlias[index].setText(entry.getKey());
            favoriteCommand[index].setText(entry.getValue());
            index++;
        }
        for (; index < MAX_FAVORITES; index++) {
            favoriteAlias[index].setText("");
            favoriteCommand[index].setText("");
        }
        reloadMcpRows();
        refreshMemory();
    }

    public void refreshMemory() {
        memoryStore = new MemoryStore(getContext());
        rebuildMemoryList();
    }

    public void focusFirst() {
        baseUrlInput.requestFocus();
    }

    /** Rebuilds the dynamic skill list from the installed catalog; one toggle per skill id. */
    private void rebuildSkills() {
        Context context = getContext();
        skillsContainer.removeAllViews();
        skillBoxes.clear();
        List<SkillCatalog.Entry> entries = SkillCatalog.installed(context).entries();
        if (entries.isEmpty()) {
            skillsContainer.addView(TvUi.text(context,
                    context.getString(app.lingxi.assistant.R.string.skill_empty),
                    18f, TvUi.COLOR_MUTED), TvUi.fillMargin(context, 8));
            return;
        }
        String lastId = null;
        for (SkillCatalog.Entry entry : entries) {
            String id = AppSettings.skillId(entry.id);
            if (!id.equals(lastId)) {
                lastId = id;
                CheckBox box = feedbackCheckBox(context, entry.name);
                box.setChecked(settings.isSkillEnabled(entry.id));
                TextView state = TvUi.text(context, "", 16f, TvUi.COLOR_MUTED);
                updateSkillState(state, box.isChecked());
                box.setOnCheckedChangeListener((button, checked) -> updateSkillState(state, checked));
                skillBoxes.put(id, box);
                skillsContainer.addView(box, TvUi.fillMargin(context, 4));
                skillsContainer.addView(state, TvUi.fillMargin(context, 4));
            }
            skillsContainer.addView(TvUi.text(context, entry.summary() + "\n" + entry.packageName,
                    16f, TvUi.COLOR_MUTED),
                    TvUi.fillMargin(context, 4));
            Button manual = TvUi.button(context,
                    context.getString(app.lingxi.assistant.R.string.skill_view_manual));
            manual.setOnClickListener(v -> showManual(entry));
            skillsContainer.addView(manual, TvUi.fillMargin(context, 8));
        }
    }

    private void updateSkillState(TextView state, boolean enabled) {
        Context context = getContext();
        state.setText(context.getString(enabled
                ? app.lingxi.assistant.R.string.skill_enabled
                : app.lingxi.assistant.R.string.skill_disabled));
        state.setTextColor(enabled ? TvUi.COLOR_OK : TvUi.COLOR_WARN);
    }

    /** Reading a manual is knowledge only: a secure, remote-scrollable dialog, no app action. */
    private void showManual(SkillCatalog.Entry entry) {
        Context context = getContext();
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setFocusable(true);
        TextView body = TvUi.text(context, entry.manual(), 18f, TvUi.COLOR_TEXT);
        int pad = TvUi.dp(context, 16);
        body.setPadding(pad, pad, pad, pad);
        scroll.addView(body, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        LinearLayout panel = TvUi.column(context);
        panel.setBackgroundColor(TvUi.COLOR_BG);
        panel.addView(scroll, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f));
        Button close = TvUi.button(context,
                context.getString(app.lingxi.assistant.R.string.skill_manual_close));
        panel.addView(close, TvUi.fillMargin(context, 8));
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(context.getString(
                        app.lingxi.assistant.R.string.skill_manual_title, entry.name))
                .setView(panel)
                .setCancelable(true)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE,
                    WindowManager.LayoutParams.FLAG_SECURE);
        }
        close.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(LayoutParams.MATCH_PARENT,
                    (int) (getResources().getDisplayMetrics().heightPixels * 0.85f));
        }
        scroll.requestFocus();
    }

    private CheckBox feedbackCheckBox(Context context, String label) {
        CheckBox box = new CheckBox(context);
        box.setText(label);
        box.setTextSize(18f);
        box.setTextColor(TvUi.COLOR_TEXT);
        box.setFocusable(true);
        return box;
    }

    private void refreshFeedback() {
        FeedbackSettings feedback = settings.getFeedbackSettings();
        feedbackEnabledBox.setChecked(feedback.enabled);
        feedbackStatusBox.setChecked(feedback.status);
        feedbackSubtitlesBox.setChecked(feedback.subtitles);
        feedbackEchoBox.setChecked(feedback.echo);
        feedbackSize = feedback.size;
        feedbackPosition = feedback.position;
        feedbackDuration = feedback.duration;
        updateFeedbackOptionLabels();
    }

    private FeedbackSettings draftFeedback() {
        return new FeedbackSettings(feedbackEnabledBox.isChecked(),
                feedbackStatusBox.isChecked(), feedbackSubtitlesBox.isChecked(),
                feedbackEchoBox.isChecked(), feedbackSize, feedbackPosition, feedbackDuration);
    }

    private void cycleFeedbackSize() {
        feedbackSize = FeedbackSettings.SIZE_STANDARD.equals(feedbackSize)
                ? FeedbackSettings.SIZE_LARGE
                : FeedbackSettings.SIZE_LARGE.equals(feedbackSize)
                ? FeedbackSettings.SIZE_XLARGE : FeedbackSettings.SIZE_STANDARD;
        updateFeedbackOptionLabels();
    }

    private void cycleFeedbackPosition() {
        feedbackPosition = FeedbackSettings.POSITION_BOTTOM.equals(feedbackPosition)
                ? FeedbackSettings.POSITION_TOP : FeedbackSettings.POSITION_BOTTOM;
        updateFeedbackOptionLabels();
    }

    private void cycleFeedbackDuration() {
        feedbackDuration = FeedbackSettings.DURATION_STANDARD.equals(feedbackDuration)
                ? FeedbackSettings.DURATION_EXTENDED : FeedbackSettings.DURATION_STANDARD;
        updateFeedbackOptionLabels();
    }

    private void updateFeedbackOptionLabels() {
        feedbackSizeButton.setText(getContext().getString(
                app.lingxi.assistant.R.string.feedback_size_format, sizeLabel(feedbackSize)));
        feedbackPositionButton.setText(getContext().getString(
                app.lingxi.assistant.R.string.feedback_position_format,
                FeedbackSettings.POSITION_TOP.equals(feedbackPosition) ? "顶部" : "底部"));
        feedbackDurationButton.setText(getContext().getString(
                app.lingxi.assistant.R.string.feedback_duration_format,
                FeedbackSettings.DURATION_EXTENDED.equals(feedbackDuration) ? "延长" : "标准"));
    }

    private static String sizeLabel(String size) {
        if (FeedbackSettings.SIZE_XLARGE.equals(size)) return "特大";
        if (FeedbackSettings.SIZE_LARGE.equals(size)) return "大字";
        return "标准";
    }

    private void previewFeedback() {
        FeedbackSettings draft = draftFeedback();
        FeedbackView preview = new FeedbackView(getContext());
        preview.renderSubtitle(FEEDBACK_PREVIEW_TEXT, "预览", draft.subtitleSp());
        closeFeedbackPreview();
        feedbackPreviewContainer.removeAllViews();
        FrameLayout.LayoutParams previewParams = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                draft.isTop() ? Gravity.TOP | Gravity.CENTER_HORIZONTAL
                        : Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        feedbackPreviewContainer.addView(preview, previewParams);
        feedbackPreviewContainer.setVisibility(VISIBLE);
        feedbackPreviewHide = this::closeFeedbackPreview;
        mainHandler.postDelayed(feedbackPreviewHide,
                SubtitlePolicy.pageDuration(FEEDBACK_PREVIEW_TEXT, true, draft.isExtended()));
        status("预览按未保存的位置和阅读时间显示；不会调用模型、语音或屏幕工具。",
                TvUi.COLOR_MUTED);
    }

    private void saveFeedback() {
        final FeedbackSettings draft = draftFeedback();
        feedbackSaveButton.setEnabled(false);
        status("正在保存语音反馈…", TvUi.COLOR_MUTED);
        new Thread(() -> {
            final boolean saved = settings.saveFeedback(draft);
            mainHandler.post(() -> {
                feedbackSaveButton.setEnabled(true);
                if (!saved) {
                    refreshFeedback();
                    status("没有保存，请再试一次。", TvUi.COLOR_DANGER);
                    return;
                }
                FeedbackRuntime.settingsChanged();
                status("语音反馈已保存。", TvUi.COLOR_OK);
                refreshFeedback();
            });
        }, "lingxi-feedback-save").start();
    }

    @Override protected void onDetachedFromWindow() {
        closeFeedbackPreview();
        super.onDetachedFromWindow();
    }

    /** Leaving the settings page immediately removes the in-page preview. */
    public void closeFeedbackPreview() {
        if (feedbackPreviewHide != null) {
            mainHandler.removeCallbacks(feedbackPreviewHide);
            feedbackPreviewHide = null;
        }
        feedbackPreviewContainer.removeAllViews();
        feedbackPreviewContainer.setVisibility(GONE);
    }

    private void save() {
        final String baseUrl = TvUi.textOf(baseUrlInput).trim();
        final String model = TvUi.textOf(modelInput).trim();
        final String apiKey = effectiveApiKey();
        final String ttsModel = TvUi.textOf(ttsModelInput).trim();
        final String ttsBaseUrl = TvUi.textOf(ttsBaseUrlInput).trim();
        final String ttsApiKey = effectiveTtsApiKey();
        final String mcpJson;
        final Map<String, String> favorites;
        try {
            mcpJson = buildMcpJson();
            favorites = collectFavorites();
        } catch (IllegalArgumentException e) {
            status(e.getMessage(), TvUi.COLOR_DANGER);
            return;
        }
        final boolean screenEnabled = screenEnabledBox.isChecked();
        final Map<String, Boolean> skillToggles = new LinkedHashMap<>();
        for (Map.Entry<String, CheckBox> toggle : skillBoxes.entrySet()) {
            skillToggles.put(toggle.getKey(), toggle.getValue().isChecked());
        }
        String error = AppSettings.validationError(baseUrl, apiKey, model,
                ttsBaseUrl, ttsApiKey, ttsModel, mcpJson, favorites);
        if (!error.isEmpty()) {
            status(error, TvUi.COLOR_DANGER);
            return;
        }
        saveButton.setEnabled(false);
        status("正在保存…", TvUi.COLOR_MUTED);
        // AppSettings.save commits synchronously; keep the main thread free on slow storage.
        new Thread(() -> {
            final boolean saved = settings.save(
                    baseUrl, apiKey, model, ttsBaseUrl, ttsApiKey, ttsModel, mcpJson, screenEnabled,
                    skillToggles, favorites);
            mainHandler.post(() -> {
                saveButton.setEnabled(true);
                if (saved) {
                    status("配置已保存，下次唤醒生效。", TvUi.COLOR_OK);
                    refresh();
                } else {
                    status("保存失败，请重试。", TvUi.COLOR_DANGER);
                }
            });
        }, "lingxi-settings-save").start();
    }

    private void validateConnection() {
        if (!AppSettings.secureAddress(TvUi.textOf(baseUrlInput).trim())) {
            status("请先填写有效的 HTTPS 模型地址。", TvUi.COLOR_WARN);
            return;
        }
        String baseUrl = TvUi.textOf(baseUrlInput).trim();
        String model = TvUi.textOf(modelInput).trim();
        String apiKey = effectiveApiKey();
        if (baseUrlChanged() && TvUi.textOf(apiKeyInput).trim().isEmpty() && !clearKeyRequested) {
            status("更换服务地址后必须输入新的 API Key，旧 Key 不会发送到新地址。",
                    TvUi.COLOR_WARN);
            return;
        }
        if (baseUrl.isEmpty() || model.isEmpty() || apiKey.isEmpty()) {
            status("请先填写 API 地址、模型名称和 API Key。", TvUi.COLOR_WARN);
            return;
        }
        final String url = baseUrl;
        final String key = apiKey;
        final String modelName = model;
        validateButton.setEnabled(false);
        status("正在验证连接…", TvUi.COLOR_MUTED);
        new Thread(() -> {
            String resultMessage;
            int color;
            try {
                ChatClient client = new ChatClient(url, key);
                List<Map<String, Object>> messages = new ArrayList<>();
                Map<String, Object> message = new LinkedHashMap<>();
                message.put("role", "user");
                message.put("content", "连接测试");
                messages.add(message);
                client.stream(messages, Collections.emptyList(), modelName, null,
                        VALIDATE_TIMEOUT_MS);
                resultMessage = "连接成功，模型可以响应。";
                color = TvUi.COLOR_OK;
            } catch (ChatClient.HttpStatusException e) {
                resultMessage = "服务返回错误代码：" + e.getStatus();
                color = TvUi.COLOR_DANGER;
            } catch (Exception e) {
                resultMessage = "无法连接服务，请检查地址和网络。";
                color = TvUi.COLOR_DANGER;
            }
            final String result = resultMessage;
            final int resultColor = color;
            mainHandler.post(() -> {
                validateButton.setEnabled(true);
                status(result, resultColor);
            });
        }, "lingxi-config-validate").start();
    }

    /**
     * Key to persist or test with: explicit input wins; an empty field keeps the saved key
     * only while the base URL is unchanged. A changed URL never reuses the old key.
     */
    private String effectiveApiKey() {
        String typed = TvUi.textOf(apiKeyInput).trim();
        if (!typed.isEmpty()) {
            return typed;
        }
        if (clearKeyRequested || baseUrlChanged()) {
            return "";
        }
        return settings.getApiKey();
    }

    private boolean baseUrlChanged() {
        return !TvUi.textOf(baseUrlInput).trim().equals(settings.getBaseUrl());
    }

    /** A changed TTS endpoint must never inherit the previously saved TTS credential. */
    private String effectiveTtsApiKey() {
        String typed = TvUi.textOf(ttsApiKeyInput).trim();
        if (!typed.isEmpty()) return typed;
        String url = TvUi.textOf(ttsBaseUrlInput).trim();
        if (url.isEmpty() || !url.equals(settings.getTtsBaseUrl())) return "";
        return settings.getTtsApiKey();
    }

    private Map<String, String> collectFavorites() {
        Map<String, String> favorites = new LinkedHashMap<>();
        for (int i = 0; i < MAX_FAVORITES; i++) {
            String alias = TvUi.textOf(favoriteAlias[i]).trim();
            String command = TvUi.textOf(favoriteCommand[i]).trim();
            if (alias.isEmpty() && command.isEmpty()) continue;
            if (alias.isEmpty() || command.isEmpty() || favorites.put(alias, command) != null) {
                favoriteAlias[i].requestFocus();
                throw new IllegalArgumentException("请检查第 " + (i + 1) + " 条常用说法，需填写完整且不能重复");
            }
        }
        return favorites;
    }

    private void rebuildMemoryList() {
        Context context = getContext();
        memoryContainer.removeAllViews();
        List<String> items = memoryStore.items();
        if (items.isEmpty()) {
            memoryContainer.addView(TvUi.text(context, "暂无长期记忆。", 18f, TvUi.COLOR_MUTED));
            return;
        }
        for (final String item : items) {
            LinearLayout row = TvUi.row(context);
            row.setBackgroundResource(app.lingxi.assistant.R.drawable.bg_card);
            int rowPad = TvUi.dp(context, 12);
            row.setPadding(rowPad, rowPad, rowPad, rowPad);
            row.addView(TvUi.text(context, item, 18f, TvUi.COLOR_TEXT), TvUi.weighted(1f));
            Button delete = TvUi.button(context, "删除");
            delete.setOnClickListener(v -> {
                memoryStore.remove(item);
                rebuildMemoryList();
                status("已删除一条记忆。", TvUi.COLOR_OK);
            });
            row.addView(delete);
            memoryContainer.addView(row, TvUi.fillMargin(context, 8));
        }
    }

    private void confirmClearMemory() {
        AlertDialog dialog = new AlertDialog.Builder(getContext())
                .setTitle("清空长期记忆")
                .setMessage("确定要删除全部记忆吗？此操作不能撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    memoryStore.clear();
                    WakeService.clearConversationHistory();
                    rebuildMemoryList();
                    status("长期记忆已清空。", TvUi.COLOR_OK);
                })
                .create();
        dialog.show();
        // DESIGN.md: destructive confirmations default to cancel.
        Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (cancel != null) {
            cancel.requestFocus();
        }
    }

    private void status(String message, int color) {
        statusText.setText(message);
        statusText.setTextColor(color);
        if (isShown() && getScrollY() > statusText.getBottom()) {
            android.widget.Toast.makeText(getContext(), message, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    /** Restores the persisted MCP rows without displaying saved tokens. */
    private void reloadMcpRows() {
        try {
            displayEndpoints(McpConfig.parseList(settings.getMcpJson()));
        } catch (IllegalArgumentException ignored) {
            displayEndpoints(Collections.emptyList());
            status("旧扩展配置无法解析，请重新导入后再保存。", TvUi.COLOR_WARN);
        }
    }

    private void importEndpoints() {
        EditText input = TvUi.field(getContext(), "粘贴 JSON 数组（输入隐藏）", "", true);
        input.setTextColor(TvUi.COLOR_BG);
        input.setBackgroundColor(TvUi.COLOR_TEXT);
        input.setSaveEnabled(false);
        AlertDialog dialog = new AlertDialog.Builder(getContext())
                .setTitle("替换扩展草稿")
                .setMessage("导入后请检查名称、地址和允许的工具。点击保存配置后才会生效。")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("检查并导入", null)
                .create();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String json = TvUi.textOf(input).trim();
            String error = AppSettings.validationError("", "", "", json, Collections.emptyMap());
            if (json.isEmpty() || !error.isEmpty()) {
                input.setError(error.isEmpty() ? "请输入 JSON 数组" : error);
                return;
            }
            List<McpConfig> servers = McpConfig.parseList(json);
            if (servers.size() > MAX_MCP_ENDPOINTS) {
                input.setError("一次最多导入 3 个扩展");
                return;
            }
            displayEndpoints(servers);
            input.setText("");
            dialog.dismiss();
            status("已导入扩展草稿，请检查后保存。", TvUi.COLOR_OK);
        });
    }

    private void displayEndpoints(List<McpConfig> servers) {
        savedMcp.clear();
        savedMcp.addAll(servers);
        for (int i = 0; i < MAX_MCP_ENDPOINTS; i++) {
            McpConfig config = i < savedMcp.size() ? savedMcp.get(i) : null;
            mcpName[i].setText(config == null ? "" : config.getName());
            mcpUrl[i].setText(config == null ? "" : config.getUrl());
            mcpToken[i].setText("");
            mcpTools[i].setText(config == null
                    ? "" : join(config.getAllowedTools()));
            updateTokenState(i);
            final int index = i;
            mcpUrl[i].setOnFocusChangeListener((v, focused) -> {
                if (!focused) updateTokenState(index);
            });
        }
    }

    /**
     * Builds the MCP JSON for save. A blank token keeps the saved one only while that
     * endpoint's URL is unchanged; changing the URL drops the stored secret so it can
     * never be sent to a new endpoint.
     */
    private String buildMcpJson() {
        List<Object> endpoints = new ArrayList<>();
        for (int i = 0; i < MAX_MCP_ENDPOINTS; i++) {
            String name = TvUi.textOf(mcpName[i]).trim();
            String url = TvUi.textOf(mcpUrl[i]).trim();
            String token = TvUi.textOf(mcpToken[i]).trim();
            String tools = TvUi.textOf(mcpTools[i]).trim();
            boolean blank = name.isEmpty() && url.isEmpty() && token.isEmpty()
                    && tools.isEmpty();
            if (blank) continue;
            if (name.isEmpty() || url.isEmpty()) {
                throw new IllegalArgumentException("扩展 " + (i + 1) + "：名称和地址都需要填写");
            }
            McpConfig saved = i < savedMcp.size() ? savedMcp.get(i) : null;
            boolean urlUnchanged = saved != null && saved.getUrl().equals(url);
            if (token.isEmpty()) {
                if (urlUnchanged) {
                    token = saved.getBearerToken();
                } else if (saved != null && !saved.getBearerToken().isEmpty()) {
                    throw new IllegalArgumentException(
                            "扩展 " + (i + 1) + "：地址已修改，请输入新的令牌");
                }
            }
            List<Object> allow = new ArrayList<>();
            for (String tool : tools.split("[,，]")) {
                String trimmed = tool.trim();
                if (!trimmed.isEmpty()) allow.add(trimmed);
            }
            Map<String, Object> endpoint = new LinkedHashMap<>();
            endpoint.put("name", name);
            endpoint.put("url", url);
            if (!token.isEmpty()) endpoint.put("token", token);
            endpoint.put("allow", allow);
            endpoints.add(endpoint);
        }
        // Preserve endpoints from older configurations beyond the editable rows.
        for (int i = MAX_MCP_ENDPOINTS; i < savedMcp.size(); i++) {
            McpConfig extra = savedMcp.get(i);
            endpoints.add(Json.obj("name", extra.getName(), "url", extra.getUrl(),
                    "token", extra.getBearerToken(), "allow", new ArrayList<>(extra.getAllowedTools())));
        }
        return endpoints.isEmpty() ? "" : Json.write(endpoints);
    }

    private void updateTokenState(int index) {
        McpConfig saved = index < savedMcp.size() ? savedMcp.get(index) : null;
        String url = TvUi.textOf(mcpUrl[index]).trim();
        if (saved == null || saved.getBearerToken().isEmpty()) {
            mcpTokenState[index].setText("");
            mcpToken[index].setHint("令牌（可选）");
            return;
        }
        if (saved.getUrl().equals(url)) {
            mcpTokenState[index].setText("已保存令牌");
            mcpToken[index].setHint("令牌（已保存，留空表示不修改）");
        } else {
            mcpTokenState[index].setText("地址已修改，需重新输入令牌");
            mcpToken[index].setHint("令牌（必填，旧令牌已失效）");
        }
    }

    private static String join(java.util.Collection<String> values) {
        StringBuilder joined = new StringBuilder();
        for (String value : values) {
            if (joined.length() > 0) joined.append("，");
            joined.append(value);
        }
        return joined.toString();
    }
}
