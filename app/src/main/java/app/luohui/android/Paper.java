package app.luohui.android;

import app.luohui.core.Intake;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Paper {
    static final int BACKGROUND = 0xfff6f0e1;
    static final int SIDEBAR = 0xfff1ebda;
    static final int SURFACE = 0xfffcf8ed;
    static final int PANEL = 0xffede5d1;
    static final int SELECTED = 0xffe5dbc3;
    static final int BORDER = 0xffded2b8;
    static final int AXIS_LINE = 0xffac9b83;
    static final int HISTORY_LINE = 0xff8d877d;
    static final int HISTORY_TEXT = 0xff68635b;
    static final int INK = 0xff251e11;
    static final int MUTED = 0xff746951;
    static final int PEACH = 0xff96442b;
    static final int MAROON = 0xff7c3620;
    static final int OCHRE = 0xffa8751f;
    static final int GREEN = 0xff3e8153;
    static final int TEAL = 0xff3e6b58;
    static final int MAUVE = 0xff8c5f72;

    private final Context context;

    Paper(Context context) {
        this.context = context;
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    TextView text(CharSequence value, int size, int color, boolean bold) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setLineSpacing(dp(2), 1.0f);
        return text;
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    Button button(String label, boolean primary, Runnable click) {
        return button(label, primary, view -> click.run());
    }

    Button button(String label, boolean primary, View.OnClickListener click) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(13);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setTextColor(primary ? BACKGROUND : MAROON);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x25ffffff : 0x2096442b),
                shape(primary ? PEACH : SIDEBAR, primary ? PEACH : BORDER, 11), null));
        button.setOnClickListener(click);
        return button;
    }

    Button tab(String label, boolean active, Runnable click) {
        Button tab = button(label, false, click);
        tab.setSelected(active);
        tab.setTextColor(active ? MAROON : MUTED);
        tab.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2096442b),
                shape(active ? SURFACE : BACKGROUND, active ? BORDER : BACKGROUND, 12), null));
        return tab;
    }

    LinearLayout panel(int color) {
        LinearLayout view = column();
        view.setBackground(shape(color, BORDER, 14));
        view.setPadding(dp(14), dp(13), dp(14), dp(13));
        return view;
    }

    GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(radius));
        if (stroke != fill) background.setStroke(dp(1), stroke);
        return background;
    }

    void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    void weight(LinearLayout row, View view) {
        row.addView(view, new LinearLayout.LayoutParams(0, -2, 1));
    }

    void marginButton(LinearLayout row, View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.leftMargin = dp(8);
        row.addView(view, params);
    }

    void line(LinearLayout parent, int top) {
        View line = new View(context);
        line.setBackgroundColor(BORDER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(1));
        params.topMargin = dp(top);
        parent.addView(line, params);
    }

    static int category(Intake.Kind kind) {
        return switch (kind) {
            case HOMEWORK -> PEACH;
            case EVENT -> OCHRE;
            case REFERENCE -> TEAL;
            case OTHER, SCHEDULE -> MAUVE;
        };
    }
}
