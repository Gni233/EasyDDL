package app.luohui.android;

import app.luohui.core.Intake;
import app.luohui.core.PaperColors;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Paper {
    static final int BACKGROUND = PaperColors.PAPER;
    static final int SIDEBAR = PaperColors.RAIL;
    static final int SURFACE = PaperColors.SURFACE;
    static final int PANEL = PaperColors.PANEL;
    static final int SELECTED = PaperColors.SELECTED;
    static final int BORDER = PaperColors.EDGE;
    static final int AXIS_LINE = PaperColors.AXIS;
    static final int HISTORY_LINE = PaperColors.PAST;
    static final int HISTORY_TEXT = PaperColors.PAST_TEXT;
    static final int INK = PaperColors.INK;
    static final int MUTED = PaperColors.MUTED;
    static final int PEACH = PaperColors.ACCENT;
    static final int MAROON = PaperColors.ACCENT_DARK;
    static final int OCHRE = PaperColors.OCHRE;
    static final int GREEN = PaperColors.GREEN;
    static final int TEAL = PaperColors.TEAL;
    static final int MAUVE = PaperColors.MAUVE;
    private static final int TOUCH = 0x168c4434;
    private static final PathInterpolator REVEAL = new PathInterpolator(.18f, .75f, .25f, 1);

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
        button.setTextColor(primary ? SURFACE : INK);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x25ffffff : TOUCH),
                shape(primary ? PEACH : SURFACE, primary ? PEACH : BORDER, 10), null));
        button.setOnClickListener(click);
        return button;
    }

    Button tab(String label, boolean active, Runnable click) {
        Button tab = button(label, false, click);
        tab.setSelected(active);
        tab.setTextColor(active ? MAROON : MUTED);
        Drawable surface = shape(SURFACE, SURFACE, 0);
        if (active) {
            var selected = new LayerDrawable(new Drawable[]{surface, shape(PEACH, PEACH, 2)});
            selected.setLayerSize(1, dp(20), dp(2));
            selected.setLayerGravity(1, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            selected.setLayerInsetBottom(1, dp(4));
            surface = selected;
        }
        tab.setBackground(new RippleDrawable(ColorStateList.valueOf(TOUCH), surface, null));
        return tab;
    }

    RippleDrawable touchSurface(int fill, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(TOUCH), shape(fill, fill, radius),
                shape(0xffffffff, 0xffffffff, radius));
    }

    void disclosure(Button button, boolean expanded) {
        var marker = new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();

            {
                paint.setColor(MUTED);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setStrokeWidth(1.4f);
                if (expanded) { path.moveTo(3, 4.5f); path.lineTo(6, 7.5f); path.lineTo(9, 4.5f); }
                else { path.moveTo(4.5f, 3); path.lineTo(7.5f, 6); path.lineTo(4.5f, 9); }
            }

            @Override public void draw(Canvas canvas) {
                var bounds = getBounds();
                canvas.save();
                canvas.translate(bounds.left, bounds.top);
                canvas.scale(bounds.width() / 12f, bounds.height() / 12f);
                canvas.drawPath(path, paint);
                canvas.restore();
            }

            @Override public int getIntrinsicWidth() { return dp(12); }
            @Override public int getIntrinsicHeight() { return dp(12); }
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
            @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
            @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        };
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, marker, null);
        button.setCompoundDrawablePadding(dp(8));
    }

    void reveal(View view, int offset) {
        settle(view);
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        view.setAlpha(.8f);
        view.setTranslationY(dp(offset));
        view.animate().alpha(1).translationY(0).setDuration(155).setInterpolator(REVEAL).start();
    }

    void settle(View view) {
        view.animate().cancel();
        view.setAlpha(1);
        view.setTranslationY(0);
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
