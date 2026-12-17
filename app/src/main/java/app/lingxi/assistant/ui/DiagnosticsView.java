package app.lingxi.assistant.ui;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.speech.SpeechRecognizer;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import app.lingxi.assistant.R;
import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.feedback.FeedbackRuntime;
import app.lingxi.assistant.screen.ScreenAccessibilityService;
import app.lingxi.assistant.screen.ScreenController;
import app.lingxi.assistant.sharjeck.SharjeckCapabilities;
import app.lingxi.assistant.util.Json;
import app.lingxi.assistant.wake.WakeService;

import java.util.List;

/**
 * Family-facing self-check screen. Each row reports only what the app can verify locally;
 * nothing here sends personal data or performs a device action.
 */
public final class DiagnosticsView extends ScrollView {
    private final AppSettings settings;
    private final LinearLayout rows;

    public DiagnosticsView(Context context) {
        super(context);
        this.settings = new AppSettings(context);
        setBackgroundColor(TvUi.COLOR_BG);
        LinearLayout content = TvUi.column(context);
        int pad = TvUi.dp(context, 48);
        content.setPadding(pad, TvUi.dp(context, 32), pad, pad);
        content.addView(TvUi.text(context, "设备检查", 32f, TvUi.COLOR_TEXT));
        TextView hint = TvUi.text(context,
                "只显示检查结果，不会操作电视。绿色代表本机可以确认，黄色代表需要处理或实测。",
                18f, TvUi.COLOR_MUTED);
        hint.setPadding(0, TvUi.dp(context, 8), 0, TvUi.dp(context, 16));
        content.addView(hint);
        rows = TvUi.column(context);
        content.addView(rows, TvUi.fill());
        addView(content, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        refresh();
    }

    public void refresh() {
        Context context = getContext();
        rows.removeAllViews();
        boolean wake = WakeService.isWakeConnected();
        addRow("原厂语音唤醒", wake ? "已连接" : "未连接",
                wake ? TvUi.COLOR_OK : TvUi.COLOR_WARN, WakeService.getStatus());
        boolean mic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        boolean recognition = SpeechRecognizer.isRecognitionAvailable(context);
        addRow("麦克风与识别", !mic ? "未授权" : recognition ? "检测到识别服务" : "未发现识别服务",
                mic && recognition ? TvUi.COLOR_OK : TvUi.COLOR_WARN,
                mic ? "返回首页选择“试说一句”，只检查语音识别。" : "返回首页允许使用麦克风。");
        checkService("夏杰原生控制", new Intent().setComponent(ComponentName.unflattenFromString(
                SharjeckCapabilities.COMPONENT_ASR_RESULT)));
        checkService("夏杰语音播报", new Intent(SharjeckCapabilities.SHARJECK_PACKAGE
                + ".action.play_speech").setPackage(SharjeckCapabilities.SHARJECK_PACKAGE));
        boolean model = settings.isModelConfigured();
        addRow("AI 模型配置", model ? "已配置（未验证）" : "未配置",
                model ? TvUi.COLOR_OK : TvUi.COLOR_MUTED,
                model ? "已填写地址和密钥；请在家人设置中“验证连接”确认服务可用"
                        : "未配置时仅支持部分原生指令。");
        addRow("看图授权", settings.isScreenEnabled() ? "已允许" : "已关闭", TvUi.COLOR_MUTED,
                "开启后唤醒时会预采集；除明确的纯天气、纯新闻短问答外，每次助手模型请求都尝试发送当前画面和可点击节点。");
        FeedbackRuntime.Diagnostic feedback = FeedbackRuntime.diagnostic();
        if (feedback == FeedbackRuntime.Diagnostic.DISABLED
                && settings.getFeedbackSettings().showsAnything()) {
            feedback = FeedbackRuntime.Diagnostic.WAITING_FOR_ACCESSIBILITY;
        }
        String feedbackState;
        String feedbackDetail;
        int feedbackColor;
        switch (feedback) {
            case AVAILABLE:
                feedbackState = "可用";
                feedbackColor = TvUi.COLOR_OK;
                feedbackDetail = "仅表示反馈窗口已连接；不代表截图隔离或播报完成已验证。";
                break;
            case MOUNT_FAILED:
                feedbackState = "本次挂载失败";
                feedbackColor = TvUi.COLOR_WARN;
                feedbackDetail = "屏幕提示不可用，语音仍可用；不会自动调整音量。";
                break;
            case REMOVAL_FAILED:
                feedbackState = "无法确认提示已关闭";
                feedbackColor = TvUi.COLOR_WARN;
                feedbackDetail = "为保护隐私，已暂停屏幕提示、截图和屏幕操作。语音仍可用，请重启灵犀进程。";
                break;
            case WAITING_FOR_ACCESSIBILITY:
                feedbackState = "等待无障碍服务";
                feedbackColor = TvUi.COLOR_WARN;
                feedbackDetail = "未开启无障碍时不显示跨应用反馈，语音问答和本地控制继续可用。";
                break;
            default:
                feedbackState = "已关闭";
                feedbackColor = TvUi.COLOR_MUTED;
                feedbackDetail = "在家人设置中单独开启；不会改变看图授权。";
                break;
        }
        addRow("语音反馈", feedbackState, feedbackColor, feedbackDetail);
        boolean bridge = ScreenController.isBridgeAvailable();
        addRow("屏幕控制桥接", bridge ? "目录可访问（未验证）" : "不可用",
                bridge ? TvUi.COLOR_OK : TvUi.COLOR_MUTED,
                bridge ? "只能确认桥接目录存在；守护进程是否运行需在电视上实测"
                        : "不可用时仅保留语音问答和原生控制");
        boolean accessibility = ScreenAccessibilityService.get() != null;
        addRow("无障碍节点读取", accessibility ? "已开启" : "未开启",
                accessibility ? TvUi.COLOR_OK : TvUi.COLOR_WARN,
                accessibility ? "屏幕操作前会先做安全确认" : "未开启时已停用屏幕点击，请在家人设置中开启");
        String mcp = mcpStatus();
        addRow("MCP 扩展（可选）", mcp, TvUi.COLOR_MUTED,
                "每个助手任务固定声明显式允许的工具；实际调用仍须当前原话明确授权");
    }

    private String mcpStatus() {
        String json = settings.getMcpJson();
        if (json.isEmpty()) {
            return "未配置";
        }
        try {
            Object parsed = Json.parse(json);
            if (parsed instanceof List) {
                return "已配置 " + ((List<?>) parsed).size() + " 个端点";
            }
        } catch (RuntimeException ignored) {
            // Fall through to the invalid state.
        }
        return "配置无效";
    }

    private void checkService(String name, Intent intent) {
        boolean found = getContext().getPackageManager().resolveService(intent, 0) != null;
        addRow(name, found ? "检测到服务" : "未发现服务", found ? TvUi.COLOR_OK : TvUi.COLOR_WARN,
                found ? "实际效果未验证。" : "请检查是否安装了兼容的夏杰语音。");
    }

    private void addRow(String name, String state, int stateColor, String detail) {
        Context context = getContext();
        LinearLayout card = TvUi.column(context);
        card.setBackgroundResource(R.drawable.bg_card);
        int pad = TvUi.dp(context, 16);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout top = TvUi.row(context);
        top.addView(TvUi.text(context, name, 20f, TvUi.COLOR_TEXT), TvUi.weighted(1f));
        top.addView(TvUi.text(context, state, 20f, stateColor));
        card.addView(top, TvUi.fill());
        TextView detailView = TvUi.text(context, detail, 16f, TvUi.COLOR_MUTED);
        detailView.setPadding(0, TvUi.dp(context, 6), 0, 0);
        card.addView(detailView, TvUi.fill());
        rows.addView(card, TvUi.fillMargin(context, 12));
    }
}
