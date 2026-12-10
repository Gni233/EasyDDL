package app.easyddl.android;

import app.easyddl.core.PaperColors;
import app.easyddl.core.InterfaceStyle;
import app.easyddl.core.Timeline;
import app.easyddl.core.DeadlinePresentation;
import app.easyddl.core.VisualMetrics;

import android.animation.ValueAnimator;
import android.app.AlertDialog;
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
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import static app.easyddl.core.VisualMetrics.*;

final class Paper {
    private static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    // API 26/27 only expose normal/medium here; API 28+ can carry the shared 600/650 weights.
    private static final Typeface EMPHASIS = android.os.Build.VERSION.SDK_INT >= 28 ? Typeface.create(REGULAR, 600, false) : MEDIUM;
    private static final Typeface STRONG = android.os.Build.VERSION.SDK_INT >= 28 ? Typeface.create(REGULAR, 650, false) : MEDIUM;

    private final Context context;
    final PaperColors.Palette colors;
    final InterfaceStyle style;
    private final ColorStateList touch;

    Paper(Context context) {
        this.context = context;
        style = InterfaceStyle.read(context.getFilesDir().toPath());
        colors = style.palette(basePalette(context));
        touch = ColorStateList.valueOf(Color.argb(22, Color.red(colors.accent()), Color.green(colors.accent()), Color.blue(colors.accent())));
    }

    static PaperColors.Palette basePalette(Context context) {
        int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return context.getSharedPreferences("appearance", Context.MODE_PRIVATE).getBoolean("lime", false)
                ? PaperColors.LIME : mode == Configuration.UI_MODE_NIGHT_YES ? PaperColors.DARK : PaperColors.LIGHT;
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    TextView text(CharSequence value, int size, int color, boolean bold) {
        return styleText(new TextView(context), value, size, color, bold);
    }

    /** Shared reading roles use explicit CSS-style weights; API 26/27 fall back to medium. */
    TextView text(CharSequence value, int size, int color, int weight) {
        return styleText(new TextView(context), value, size, color, weight);
    }

    private static Typeface typeface(int weight) {
        if (weight >= DETAIL_TITLE_WEIGHT) return STRONG;
        if (weight >= ITEM_TITLE_WEIGHT) return EMPHASIS;
        return REGULAR;
    }

    TextView deadlineText(CharSequence value, int size, Timeline.DeadlineStatus status,
                          boolean historical, boolean bold) {
        float radius = dp(6) / 2f;
        TextView text = new TextView(context) {
            private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(Canvas canvas) {
                var layout = getLayout();
                if (layout != null && layout.getLineCount() > 0) {
                    var metrics = getPaint().getFontMetrics();
                    float x = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? getWidth() - radius : radius;
                    float y = getTotalPaddingTop() + layout.getLineBaseline(0) + (metrics.ascent + metrics.descent) / 2;
                    deadlineDot(canvas, marker, x, y, radius, status, historical);
                }
                super.onDraw(canvas);
            }
        };
        text.setPaddingRelative(dp(11), 0, 0, 0);
        return styleText(text, value, size, colors.deadlineText(status, historical), bold);
    }

    final class DeadlineCard extends LinearLayout {
        private final TextView time = text("", DEADLINE_TIME_SIZE, colors.ink(), DEADLINE_TIME_WEIGHT);
        private final TextView remaining = text("", CAPTION_SIZE, colors.urgentText(), true);
        private final LinearLayout warning = column();

        DeadlineCard(boolean original) {
            super(context);
            boolean stacked = getResources().getConfiguration().screenWidthDp < 360
                    || getResources().getConfiguration().fontScale >= 1.3f;
            setOrientation(stacked ? VERTICAL : HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(DEADLINE_PADDING_HORIZONTAL), dp(DEADLINE_PADDING_VERTICAL), dp(DEADLINE_PADDING_HORIZONTAL), dp(DEADLINE_PADDING_VERTICAL));
            LinearLayout term = column();
            addView(term, stacked ? new LayoutParams(-1, -2) : new LayoutParams(0, -2, 1));
            add(term, text(original ? "原截止时间" : "截止时间", CAPTION_SIZE, colors.muted(), false), 0);
            time.setFontFeatureSettings("tnum");
            add(term, time, 2);
            int alignment = stacked ? Gravity.START : Gravity.END;
            warning.setGravity(alignment);
            var within = text("24 小时内截止", CAPTION_SIZE, colors.urgentText(), false);
            remaining.setGravity(alignment);
            within.setGravity(alignment);
            add(warning, remaining, 0);
            add(warning, within, 0);
            var warningLayout = new LayoutParams(-2, -2);
            if (stacked) warningLayout.topMargin = dp(6);
            else warningLayout.setMarginStart(dp(SPACING_SMALL));
            addView(warning, warningLayout);
        }

        void refresh(DeadlinePresentation.Card card) {
            time.setText(card.time());
            remaining.setText(card.remaining());
            boolean urgent = !card.remaining().isEmpty();
            warning.setVisibility(urgent ? VISIBLE : GONE);
            int fill = urgent ? colors.urgentSurface() : colors.rail();
            setBackground(shape(fill, fill, DEADLINE_CARD_RADIUS));
        }
    }

    void deadlineDot(Canvas canvas, Paint paint, float x, float y, float radius,
                     Timeline.DeadlineStatus status, boolean historical) {
        paint.setColor(colors.deadlineMark(status, historical));
        canvas.drawCircle(x, y, radius, paint);
        int outline = colors.deadlineMarkOutline(status);
        if (outline != 0) {
            float stroke = Math.max(1, dp(1));
            paint.setColor(outline);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            canvas.drawCircle(x, y, radius - stroke / 2, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private TextView styleText(TextView text, CharSequence value, int size, int color, boolean bold) {
        return styleText(text, value, size, color, bold ? ITEM_TITLE_WEIGHT : 400);
    }

    private TextView styleText(TextView text, CharSequence value, int size, int color, int weight) {
        text.setText(value);
        text.setTextSize(style.font(size));
        text.setTextColor(color);
        text.setTypeface(typeface(weight));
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
        return action(label, primary ? Action.PRIMARY : Action.OUTLINE, click);
    }

    Button quietButton(String label, Runnable click) {
        return quietButton(label, view -> click.run());
    }

    Button quietButton(String label, View.OnClickListener click) {
        return action(label, Action.QUIET, click);
    }

    private enum Action { PRIMARY, OUTLINE, QUIET }

    private Button action(String label, Action style, View.OnClickListener click) {
        boolean primary = style == Action.PRIMARY;
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(this.style.font(SECTION_SIZE));
        button.setTypeface(MEDIUM);
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{colors.muted(), primary ? colors.onAccent() : colors.ink()}));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        button.setPadding(dp(SPACING_MEDIUM), dp(4), dp(SPACING_MEDIUM), dp(4));
        button.setStateListAnimator(null);
        var ripple = primary ? ColorStateList.valueOf((colors.onAccent() & 0x00ffffff) | 0x25000000) : touch;
        int fill = primary ? colors.accent() : style == Action.OUTLINE ? colors.surface() : Color.TRANSPARENT;
        int edge = style == Action.OUTLINE ? colors.edge() : fill;
        var backgrounds = new StateListDrawable();
        int disabledFill = primary ? colors.rail() : fill;
        int disabledEdge = primary ? disabledFill : edge;
        backgrounds.addState(new int[]{-android.R.attr.state_enabled}, shape(disabledFill, disabledEdge, BUTTON_RADIUS));
        backgrounds.addState(new int[]{android.R.attr.state_focused}, shape(fill, colors.axis(), BUTTON_RADIUS));
        backgrounds.addState(new int[0], shape(fill, edge, BUTTON_RADIUS));
        button.setBackground(new RippleDrawable(ripple, backgrounds, shape(Color.WHITE, Color.WHITE, BUTTON_RADIUS)));
        button.setOnClickListener(click);
        return button;
    }

    Drawable fieldSurface(int fill, int radius) {
        var backgrounds = new StateListDrawable();
        backgrounds.addState(new int[]{android.R.attr.state_focused}, shape(fill, colors.axis(), radius));
        backgrounds.addState(new int[0], shape(fill, colors.edge(), radius));
        return backgrounds;
    }

    void heading(View view) {
        if (android.os.Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
    }

    LinearLayout actionRow(Button... buttons) {
        var row = new LinearLayout(context) {
            @Override protected void onMeasure(int width, int height) {
                int needed = 0;
                int count = 0;
                int wrap = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                for (int index = 0; index < getChildCount(); index++) {
                    var child = getChildAt(index);
                    if (child.getVisibility() == GONE) continue;
                    child.measure(wrap, wrap);
                    needed += child.getMeasuredWidth();
                    count++;
                }
                boolean fits = MeasureSpec.getMode(width) == MeasureSpec.UNSPECIFIED
                        || needed + dp(Math.max(0, count - 1) * SPACING_SMALL) <= MeasureSpec.getSize(width);
                setOrientation(fits ? HORIZONTAL : VERTICAL);
                int visible = 0;
                for (int index = 0; index < getChildCount(); index++) {
                    var child = getChildAt(index);
                    if (child.getVisibility() == GONE) continue;
                    var bounds = (LayoutParams) child.getLayoutParams();
                    bounds.setMarginStart(fits && visible > 0 ? dp(SPACING_SMALL) : 0);
                    bounds.topMargin = !fits && visible > 0 ? dp(4) : 0;
                    visible++;
                }
                super.onMeasure(width, height);
            }
        };
        row.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        for (var button : buttons) row.addView(button, new LinearLayout.LayoutParams(-2, -2));
        return row;
    }

    void formField(LinearLayout parent, String label, EditText input, int top) {
        var caption = text(label, SECTION_SIZE, colors.ink(), true);
        if (input.getId() == View.NO_ID) input.setId(View.generateViewId());
        caption.setLabelFor(input.getId());
        add(parent, caption, top);
        input.setTypeface(REGULAR);
        input.setTextColor(colors.ink());
        input.setHintTextColor(colors.muted());
        input.setMinHeight(dp(48));
        input.setBackground(fieldSurface(colors.paper(), BUTTON_RADIUS));
        input.setPaddingRelative(dp(SPACING_MEDIUM), dp(SPACING_SMALL), dp(SPACING_MEDIUM), dp(SPACING_SMALL));
        add(parent, input, 5);
    }

    void styleSettingsDialog(AlertDialog dialog) {
        var window = dialog.getWindow();
        if (window != null) {
            int width = context.getResources().getConfiguration().screenWidthDp;
            window.setBackgroundDrawable(shape(colors.surface(), colors.edge(), COMPOSER_RADIUS));
            if (width > 40) window.setLayout(dp(Math.min(560, width - 24)), WindowManager.LayoutParams.WRAP_CONTENT);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        for (int code : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL}) {
            var button = dialog.getButton(code);
            if (button == null) continue;
            button.setAllCaps(false);
            button.setMinHeight(dp(48));
            button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                    new int[]{colors.muted(), code == AlertDialog.BUTTON_POSITIVE ? colors.ink() : colors.muted()}));
        }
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
        private final View indicator = new View(context);
        private final TextView badge = text("", SUPPORTING_TEXT_SIZE, colors.onAccent(), true);

        PhoneNav(String label, int icon, boolean active, Runnable click) {
            super(context);
            this.label = label;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setMinimumHeight(dp(54));
            setPadding(dp(4), dp(4), dp(4), dp(4));
            setBackground(touchSurface(Color.TRANSPARENT, BUTTON_RADIUS));
            setSelected(active);
            setFocusable(true);
            setOnClickListener(view -> click.run());
            int color = active ? colors.ink() : colors.muted();
            var iconArea = new FrameLayout(context);
            iconArea.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            var glyph = new ImageView(context);
            glyph.setImageResource(icon);
            glyph.setColorFilter(color);
            if (active) {
                indicator.setBackground(shape(colors.selected(), colors.selected(), 14));
                iconArea.addView(indicator, new FrameLayout.LayoutParams(dp(50), dp(36), Gravity.CENTER));
            }
            iconArea.addView(glyph, new FrameLayout.LayoutParams(dp(27), dp(27), Gravity.CENTER));
            badge.setGravity(Gravity.CENTER);
            badge.setIncludeFontPadding(false);
            badge.setPadding(dp(5), 0, dp(5), 0);
            badge.setMinWidth(dp(20));
            badge.setMinHeight(dp(20));
            badge.setBackground(shape(colors.accent(), colors.accent(), 20));
            iconArea.addView(badge, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
            addView(iconArea, new LayoutParams(dp(59), dp(38)));
            count(0);
        }

        void count(int count) {
            badge.setText(count > 99 ? "99+" : Integer.toString(count));
            badge.setVisibility(count > 0 ? VISIBLE : GONE);
            setContentDescription(count > 0 ? label + "，未读 " + count + " 项" : label);
        }

        boolean sameDestination(PhoneNav other) { return other != null && label.equals(other.label); }

        void arrive() { reveal(indicator, 0); }

        @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
    }

    RippleDrawable touchSurface(int fill, int radius) {
        return touchSurface(fill, fill, radius);
    }

    RippleDrawable touchSurface(int fill, int stroke, int radius) {
        return new RippleDrawable(touch, shape(fill, stroke, radius), shape(Color.WHITE, Color.WHITE, radius));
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
        if (!style.motion() || !ValueAnimator.areAnimatorsEnabled()) return;
        view.setAlpha(.8f);
        view.setTranslationY(dp(offset));
        view.animate().alpha(1).translationY(0).setDuration(MOTION_MILLIS)
                .setInterpolator(elapsed -> (float) VisualMetrics.revealProgress(elapsed)).start();
    }

    void settle(View view) {
        view.animate().cancel();
        view.setAlpha(1);
        view.setTranslationY(0);
    }

    LinearLayout panel(int color) {
        LinearLayout view = column();
        view.setBackground(shape(color, colors.edge(), CARD_RADIUS));
        int side = dp(style.gap(SPACING_LARGE));
        int vertical = dp(style.gap(SPACING_MEDIUM));
        view.setPadding(side, vertical, side, vertical);
        return view;
    }

    GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(style.radius(radius)));
        if (stroke != fill) background.setStroke(dp(1), stroke);
        return background;
    }

    void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(style.gap(top));
        parent.addView(child, params);
    }

    void weight(LinearLayout row, View view) {
        row.addView(view, new LinearLayout.LayoutParams(0, -2, 1));
    }

    void marginButton(LinearLayout row, View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMarginStart(dp(SPACING_SMALL));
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
