package app.lingxi.assistant.feedback;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.StaticLayout;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.lingxi.assistant.R;
import app.lingxi.assistant.ui.TvUi;

/** Pure renderer for capsule, subtitle and weather card. It never interprets intent. */
public final class FeedbackView extends LinearLayout {
    private static final int BACKGROUND = 0xD9101418;
    private static final int TEXT = TvUi.COLOR_TEXT;
    private static final int ACCENT = TvUi.COLOR_ACCENT;
    private static final int WARNING = TvUi.COLOR_WARN;
    private final TextView measurement;
    private boolean capsule;

    public FeedbackView(Context context) {
        super(context);
        measurement = TvUi.text(context, "", 34f, TEXT);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setSaveEnabled(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        setBackground(background(12f));
    }

    public void clearContent() {
        removeAllViews();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (capsule) {
            int limit = (int) (getResources().getDisplayMetrics().widthPixels * 0.60f);
            if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                    || MeasureSpec.getSize(widthMeasureSpec) > limit) {
                widthMeasureSpec = MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST);
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    public void renderCapsule(String primary, String secondary) {
        capsule = true;
        removeAllViews();
        setBackground(background(24f));
        int paddingH = TvUi.dp(getContext(), 16);
        int paddingV = TvUi.dp(getContext(), 8);
        setPadding(paddingH, paddingV, paddingH, paddingV);
        LinearLayout row = TvUi.row(getContext());
        ImageView icon = new ImageView(getContext());
        icon.setImageResource(R.drawable.ic_microphone);
        icon.setColorFilter(ACCENT);
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(icon, new LinearLayout.LayoutParams(TvUi.dp(getContext(), 32),
                TvUi.dp(getContext(), 32)));
        LinearLayout text = TvUi.column(getContext());
        text.setPadding(TvUi.dp(getContext(), 12), 0, 0, 0);
        text.addView(label(primary, 24f, TEXT));
        if (secondary != null && !secondary.isEmpty()) {
            text.addView(label(secondary, 20f, TvUi.COLOR_MUTED));
        }
        row.addView(text, TvUi.weighted(1f));
        addView(row, TvUi.fill());
    }

    public void renderSubtitle(String primary, String secondary, int textSp) {
        capsule = false;
        removeAllViews();
        setBackground(background(12f));
        int paddingH = TvUi.dp(getContext(), 24);
        int paddingV = TvUi.dp(getContext(), 12);
        setPadding(paddingH, paddingV, paddingH, paddingV);
        if (secondary != null && !secondary.isEmpty()) {
            addView(label(secondary, 20f, ACCENT));
        }
        TextView body = label(primary, textSp, TEXT);
        body.setMaxLines(secondary == null || secondary.isEmpty() ? 3 : 2);
        body.setEllipsize(null);
        addView(body, TvUi.fill());
    }

    public void renderWeather(FeedbackEvent.WeatherCard card) {
        capsule = false;
        removeAllViews();
        setBackground(background(12f));
        int paddingH = TvUi.dp(getContext(), 24);
        int paddingV = TvUi.dp(getContext(), 12);
        setPadding(paddingH, paddingV, paddingH, paddingV);
        StringBuilder title = new StringBuilder();
        if (!card.city.isEmpty()) {
            title.append(card.city).append(" · ");
        }
        title.append(card.day);
        if (!card.condition.isEmpty()) {
            title.append(" · ").append(card.condition);
        }
        addView(label(title.toString(), 34f, TEXT));
        if (card.hasTemperature) {
            addView(label(card.lowText + "–" + card.highText + "℃", 34f, ACCENT));
        }
        if (card.precipitationPercent != null) {
            addView(label("降水概率 " + card.precipitationPercent + "%", 22f, WARNING));
        }
    }

    /** Same TextPaint/StaticLayout measurement used by the subtitle pager. */
    public int lineCount(String text, int widthPx, int textSp) {
        measurement.setTextSize(textSp);
        StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(),
                        measurement.getPaint(), widthPx)
                .setAlignment(android.text.Layout.Alignment.ALIGN_NORMAL)
                .setBreakStrategy(measurement.getBreakStrategy())
                .setHyphenationFrequency(measurement.getHyphenationFrequency())
                .setIncludePad(false)
                .setLineSpacing(0f, 1f)
                .build();
        return layout.getLineCount();
    }

    private TextView label(String value, float sp, int color) {
        TextView view = TvUi.text(getContext(), value, sp, color);
        view.setSaveEnabled(false);
        view.setFocusable(false);
        view.setClickable(false);
        view.setMaxLines(1);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private GradientDrawable background(float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(BACKGROUND);
        drawable.setCornerRadius(TvUi.dp(getContext(), radiusDp));
        return drawable;
    }
}
