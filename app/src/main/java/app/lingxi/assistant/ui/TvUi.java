package app.lingxi.assistant.ui;

import android.content.Context;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.lingxi.assistant.R;

/**
 * Shared TV-oriented view factories: large text, high contrast, strong focus state.
 *
 * <p>DESIGN.md sets the starting scale (32sp titles, 24sp actions, 20sp helper text, 8dp
 * grid) and the dark palette. Every focusable view uses a selector background so focus is
 * visible from three meters away without relying on color alone.
 */
public final class TvUi {
    public static final int COLOR_TEXT = 0xFFF5F7F8;
    public static final int COLOR_MUTED = 0xFFA7B4BC;
    public static final int COLOR_ACCENT = 0xFF80CBC4;
    public static final int COLOR_OK = 0xFF81C784;
    public static final int COLOR_WARN = 0xFFFFD54F;
    public static final int COLOR_DANGER = 0xFFFF8A80;
    public static final int COLOR_BG = 0xFF101418;

    private TvUi() { }

    public static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    public static TextView text(Context context, String value, float sp, int color) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        return view;
    }

    public static TextView section(Context context, String title) {
        TextView view = text(context, title, 24f, COLOR_ACCENT);
        view.setPadding(0, dp(context, 20), 0, dp(context, 8));
        return view;
    }

    public static Button button(Context context, String label) {
        Button button = new Button(context);
        button.setText(label);
        button.setTextSize(20f);
        button.setTextColor(COLOR_TEXT);
        button.setAllCaps(false);
        button.setBackgroundResource(R.drawable.bg_button);
        button.setFocusable(true);
        button.setFocusableInTouchMode(false);
        int padH = dp(context, 20);
        int padV = dp(context, 10);
        button.setPadding(padH, padV, padH, padV);
        button.setMinHeight(dp(context, 52));
        return button;
    }

    public static EditText field(Context context, String hint, String value, boolean password) {
        EditText field = new EditText(context);
        field.setHint(hint);
        field.setHintTextColor(COLOR_MUTED);
        field.setTextColor(COLOR_TEXT);
        field.setTextSize(18f);
        field.setBackgroundResource(R.drawable.bg_input);
        int padH = dp(context, 14);
        int padV = dp(context, 10);
        field.setPadding(padH, padV, padH, padV);
        field.setFocusable(true);
        field.setFocusableInTouchMode(true);
        field.setSingleLine(true);
        field.setInputType(password
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setText(value);
        return field;
    }

    public static LinearLayout column(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    public static LinearLayout row(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    public static LinearLayout.LayoutParams fill() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams fillMargin(Context context, int bottomDp) {
        LinearLayout.LayoutParams params = fill();
        params.bottomMargin = dp(context, bottomDp);
        return params;
    }

    public static LinearLayout.LayoutParams weighted(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    public static String textOf(EditText field) {
        return field.getText() == null ? "" : field.getText().toString();
    }
}
