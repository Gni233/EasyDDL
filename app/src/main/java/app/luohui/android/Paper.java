package app.luohui.android;

import app.luohui.core.PaperColors;
import app.luohui.core.Timeline;
import app.luohui.core.DeadlinePresentation;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Paper {
    private static final PathInterpolator REVEAL = new PathInterpolator(.18f, .75f, .25f, 1);

    private final Context context;
    final PaperColors.Palette colors;
    private final ColorStateList touch;

    Paper(Context context) {
        this.context = context;
        int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        colors = mode == Configuration.UI_MODE_NIGHT_YES ? PaperColors.DARK : PaperColors.LIGHT;
        touch = ColorStateList.valueOf(Color.argb(22, Color.red(colors.accent()), Color.green(colors.accent()), Color.blue(colors.accent())));
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    TextView text(CharSequence value, int size, int color, boolean bold) {
        return styleText(new TextView(context), value, size, color, bold);
    }

    TextView deadlineText(CharSequence value, int size, Timeline.DeadlineStatus status, boolean bold) {
        float radius = dp(6) / 2f;
        TextView text = new TextView(context) {
            private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(Canvas canvas) {
                var layout = getLayout();
                if (layout != null && layout.getLineCount() > 0) {
                    var metrics = getPaint().getFontMetrics();
                    float x = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? getWidth() - radius : radius;
                    float y = getTotalPaddingTop() + layout.getLineBaseline(0) + (metrics.ascent + metrics.descent) / 2;
                    deadlineDot(canvas, marker, x, y, radius, status);
                }
                super.onDraw(canvas);
            }
        };
        text.setPaddingRelative(dp(11), 0, 0, 0);
        return styleText(text, value, size, status == Timeline.DeadlineStatus.PAST ? colors.pastText() : colors.muted(), bold);
    }

    final class DeadlineCard extends LinearLayout {
        private final TextView time = text("", 19, colors.ink(), true);
        private final TextView remaining = text("", 12, colors.urgentText(), true);
        private final LinearLayout warning = column();

        DeadlineCard(boolean original) {
            super(context);
            boolean stacked = getResources().getConfiguration().screenWidthDp < 360
                    || getResources().getConfiguration().fontScale >= 1.3f;
            setOrientation(stacked ? VERTICAL : HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(13), dp(9), dp(13), dp(9));
            LinearLayout term = column();
            addView(term, stacked ? new LayoutParams(-1, -2) : new LayoutParams(0, -2, 1));
            add(term, text(original ? "原截止时间" : "截止时间", 11, colors.muted(), false), 0);
            add(term, time, 1);
            int alignment = stacked ? Gravity.START : Gravity.END;
            warning.setGravity(alignment);
            var within = text("24 小时内截止", 11, colors.urgentText(), true);
            remaining.setGravity(alignment);
            within.setGravity(alignment);
            add(warning, remaining, 0);
            add(warning, within, 0);
            var warningLayout = new LayoutParams(-2, -2);
            if (stacked) warningLayout.topMargin = dp(6);
            else warningLayout.leftMargin = dp(8);
            addView(warning, warningLayout);
        }

        void refresh(DeadlinePresentation.Card card) {
            time.setText(card.time());
            remaining.setText(card.remaining());
            boolean urgent = !card.remaining().isEmpty();
            warning.setVisibility(urgent ? VISIBLE : GONE);
            int fill = urgent ? colors.urgentSurface() : colors.rail();
            setBackground(shape(fill, fill, 13));
        }
    }

    void deadlineDot(Canvas canvas, Paint paint, float x, float y, float radius, Timeline.DeadlineStatus status) {
        paint.setColor(colors.deadlineMark(status));
        canvas.drawCircle(x, y, radius, paint);
        if (status == Timeline.DeadlineStatus.FUTURE && colors == PaperColors.LIGHT) {
            float stroke = Math.max(1, dp(1));
            paint.setColor(colors.axis());
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            canvas.drawCircle(x, y, radius - stroke / 2, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private TextView styleText(TextView text, CharSequence value, int size, int color, boolean bold) {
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
        button.setTextColor(primary ? colors.onAccent() : colors.ink());
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        button.setStateListAnimator(null);
        var ripple = primary ? ColorStateList.valueOf((colors.onAccent() & 0x00ffffff) | 0x25000000) : touch;
        button.setBackground(new RippleDrawable(ripple, shape(primary ? colors.accent() : colors.surface(),
                primary ? colors.accent() : colors.edge(), 10), null));
        button.setOnClickListener(click);
        return button;
    }

    Button tab(String label, boolean active, Runnable click) {
        Button tab = button(label, false, click);
        tab.setSelected(active);
        tab.setTextColor(active ? colors.accentText() : colors.muted());
        Drawable surface = shape(colors.surface(), colors.surface(), 0);
        if (active) {
            var selected = new LayerDrawable(new Drawable[]{surface, shape(colors.accentText(), colors.accentText(), 2)});
            selected.setLayerSize(1, dp(20), dp(2));
            selected.setLayerGravity(1, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            selected.setLayerInsetBottom(1, dp(4));
            surface = selected;
        }
        tab.setBackground(new RippleDrawable(touch, surface, null));
        return tab;
    }

    final class PhoneNav extends LinearLayout {
        private final String label;
        private final TextView badge = text("", 10, colors.onAccent(), true);

        PhoneNav(String label, int icon, boolean active, Runnable click) {
            super(context);
            this.label = label;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setMinimumHeight(dp(54));
            setPadding(dp(4), dp(4), dp(4), dp(4));
            setBackground(touchSurface(colors.surface(), 9));
            setSelected(active);
            setFocusable(true);
            setOnClickListener(view -> click.run());
            int color = active ? colors.ink() : colors.muted();
            var iconArea = new FrameLayout(context);
            iconArea.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            var glyph = new ImageView(context);
            glyph.setImageResource(icon);
            glyph.setColorFilter(color);
            iconArea.addView(glyph, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
            badge.setGravity(Gravity.CENTER);
            badge.setIncludeFontPadding(false);
            badge.setPadding(dp(4), 0, dp(4), 0);
            badge.setMinWidth(dp(16));
            badge.setMinHeight(dp(16));
            badge.setBackground(shape(colors.accent(), colors.accent(), 20));
            iconArea.addView(badge, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
            addView(iconArea, new LayoutParams(dp(48), dp(24)));
            var name = text(label, 12, color, active);
            name.setGravity(Gravity.CENTER);
            name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(name);
            count(0);
        }

        void count(int count) {
            badge.setText(count > 99 ? "99+" : Integer.toString(count));
            badge.setVisibility(count > 0 ? VISIBLE : GONE);
            setContentDescription(count > 0 ? label + "，未读 " + count + " 项" : label);
        }

        @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
    }

    RippleDrawable touchSurface(int fill, int radius) {
        return new RippleDrawable(touch, shape(fill, fill, radius), shape(Color.WHITE, Color.WHITE, radius));
    }

    void disclosure(Button button, boolean expanded) {
        var marker = new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();

            {
                paint.setColor(colors.muted());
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
        view.setBackground(shape(color, colors.edge(), 14));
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
        line.setBackgroundColor(colors.edge());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(1));
        params.topMargin = dp(top);
        parent.addView(line, params);
    }
}
