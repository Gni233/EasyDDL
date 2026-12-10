package app.easyddl.android;

import app.easyddl.core.SpotlightGeometry;
import app.easyddl.core.SpotlightGeometry.Layout;
import app.easyddl.core.SpotlightGeometry.Rect;
import app.easyddl.core.VisualMetrics;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Supplier;

/**
 * Android first-use spotlight.
 *
 * <p>Visual language: a themed ink scrim at ~50%, a soft halo around one real control with a
 * rounded contour and 6–10dp breathing room, and a borderless paper card (radius 14, light
 * elevation) with text actions. Motion is 200ms ease-out: the scrim fades in, the hole contracts
 * from slightly outside the target, step changes lerp the hole and fade the new copy in, and a
 * target press briefly tints the hole. All hit testing uses the final hole from the first frame and
 * the card's final bounds, so a fast first tap is never queued behind the animation.
 */
final class OnboardingSpotlight extends FrameLayout {
    interface Callbacks {
        void back();

        void skip();

        void primary();

        /** Called just before the lit control runs, so a dialog/picker can pause the layer. */
        default void beforeTarget() {}
    }

    private static final int MOTION_MILLIS = 200;

    private final Paper ui;
    private final Callbacks callbacks;
    private final LinearLayout card;
    private final LinearLayout content;
    private final TextView title;
    private final TextView body;
    private final Button backButton;
    private final Button skipButton;
    private final Button primaryButton;
    private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint inside = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint feather = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint press = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path holeClip = new Path();
    private final Path shade = new Path();
    private final RectF paintShape = new RectF();
    private View target;
    private Supplier<Rect> rectSupplier;
    private Rect hitHole;
    private Rect fromHole;
    private Rect toHole;
    private Rect paintHole;
    private float entry = 1f;
    private float step = 1f;
    private float pressAmount;
    private boolean contentChanged;
    private boolean featherWithStep;
    private ValueAnimator entryAnimator;
    private ValueAnimator stepAnimator;
    private ValueAnimator pressAnimator;
    private int safeLeft;
    private int safeTop;
    private int safeRight;
    private int safeBottom;

    OnboardingSpotlight(Context context, Paper ui, Callbacks callbacks) {
        super(context);
        this.ui = ui;
        this.callbacks = callbacks;
        setWillNotDraw(false);
        setClickable(true);
        setFocusable(true);
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        setContentDescription("首次使用引导");

        int ink = ui.colors.ink();
        double luminance = (0.2126 * Color.red(ink) + 0.7152 * Color.green(ink) + 0.0722 * Color.blue(ink)) / 255.0;
        scrim.setColor(luminance > 0.45 ? ui.colors.paper() : ink);
        inside.setColor(scrim.getColor());
        halo.setStyle(Paint.Style.STROKE);
        halo.setStrokeWidth(ui.dp(10));
        halo.setColor(ui.colors.accent());
        halo.setMaskFilter(new BlurMaskFilter(ui.dp(8), BlurMaskFilter.Blur.NORMAL));
        feather.setStyle(Paint.Style.STROKE);
        feather.setStrokeWidth(ui.dp(1.6f));
        feather.setColor(scrim.getColor());
        press.setColor(ui.colors.accent());

        card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(12));
        var surface = ui.shape(ui.colors.surface(), ui.colors.surface(), 14);
        card.setBackground(surface);
        card.setElevation(ui.dp(8));
        card.setFocusable(true);

        // Only this content fades between steps; the card surface and its shadow stay opaque.
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        card.addView(content, new LinearLayout.LayoutParams(-1, -2));
        title = ui.text("", 15, ui.colors.ink(), true);
        content.addView(title, new LinearLayout.LayoutParams(-1, -2));
        body = ui.text("", 13, ui.colors.body(), false);
        body.setMaxLines(2);
        body.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, -2);
        bodyParams.topMargin = ui.dp(7);
        content.addView(body, bodyParams);

        backButton = action("上一步", ui.colors.muted(), false);
        skipButton = action("跳过", ui.colors.muted(), false);
        primaryButton = action("完成", ui.colors.accent(), true);
        primaryButton.setVisibility(GONE);
        LinearLayout actions = ui.actionRow(backButton, skipButton, primaryButton);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(-1, -2);
        actionsParams.topMargin = ui.dp(12);
        content.addView(actions, actionsParams);
        backButton.setOnClickListener(view -> callbacks.back());
        skipButton.setOnClickListener(view -> callbacks.skip());
        primaryButton.setOnClickListener(view -> callbacks.primary());

        addView(card, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    private Button action(String label, int color, boolean strong) {
        Button button = new Button(getContext());
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTypeface(strong ? Typeface.create("sans-serif-medium", Typeface.NORMAL)
                : Typeface.create("sans-serif", Typeface.NORMAL));
        button.setTextColor(color);
        button.setBackground(null);
        button.setStateListAnimator(null);
        button.setMinHeight(ui.dp(VisualMetrics.MIN_TOUCH_TARGET_DP));
        button.setMinimumHeight(ui.dp(VisualMetrics.MIN_TOUCH_TARGET_DP));
        button.setMinimumWidth(ui.dp(56));
        button.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
        return button;
    }

    /** System-bar safe inset passed from the activity; the card never covers these bars. */
    void setSafeInsets(int left, int top, int right, int bottom) {
        safeLeft = left;
        safeTop = top;
        safeRight = right;
        safeBottom = bottom;
        remeasure();
    }

    void stage(String heading, String copy, View target, Supplier<Rect> rect,
               boolean showBack, String primaryLabel) {
        this.target = target;
        this.rectSupplier = rect;
        contentChanged = true;
        if (toHole != null && motionEnabled()) {
            // A real step change: stop the previous animator from writing the new copy and
            // start the new content at the same alpha the new step animation will use.
            if (stepAnimator != null) stepAnimator.cancel();
            content.setAlpha(0.2f);
        }
        title.setText(heading);
        body.setText(copy);
        backButton.setVisibility(showBack ? VISIBLE : GONE);
        boolean primaryVisible = primaryLabel != null && !primaryLabel.isBlank();
        primaryButton.setVisibility(primaryVisible ? VISIBLE : GONE);
        if (primaryVisible) primaryButton.setText(primaryLabel);
        card.setContentDescription(heading + "。" + copy.replace('\n', ' '));
        if (android.os.Build.VERSION.SDK_INT >= 28) card.setAccessibilityPaneTitle(heading);
        announceForAccessibility(heading + "。" + copy.replace('\n', ' '));
        remeasure();
    }

    /** Re-points the hole at the current real control after a re-render without re-announcing. */
    void setTarget(View view) {
        target = view;
        rectSupplier = null;
        remeasure();
    }

    void remeasure() {
        requestLayout();
        invalidate();
    }

    void start() {
        setVisibility(VISIBLE);
        cancelAnimations();
        content.setAlpha(1f);
        if (!motionEnabled()) {
            entry = 1f;
            step = 1f;
            content.setAlpha(1f);
            remeasure();
            return;
        }
        entry = 0f;
        entryAnimator = ValueAnimator.ofFloat(0f, 1f).setDuration(MOTION_MILLIS);
        entryAnimator.addUpdateListener(animation -> {
            entry = (float) animation.getAnimatedValue();
            invalidate();
        });
        entryAnimator.start();
        remeasure();
    }

    void pause() {
        cancelAnimations();
        setVisibility(GONE);
    }

    void resume() {
        setVisibility(VISIBLE);
        entry = 1f;
        step = 1f;
        content.setAlpha(1f);
        remeasure();
    }

    void dispose() {
        cancelAnimations();
        if (getParent() instanceof ViewGroup parent) parent.removeView(this);
    }

    private boolean motionEnabled() {
        return ui.style.motion() && ValueAnimator.areAnimatorsEnabled();
    }

    private void cancelAnimations() {
        for (ValueAnimator animator : new ValueAnimator[]{entryAnimator, stepAnimator, pressAnimator}) {
            if (animator != null) animator.cancel();
        }
        entryAnimator = null;
        stepAnimator = null;
        pressAnimator = null;
    }

    private Rect targetRect() {
        if (rectSupplier != null) return rectSupplier.get();
        if (target == null || !target.isShown()) return null;
        android.graphics.Rect visible = new android.graphics.Rect();
        if (!target.getGlobalVisibleRect(visible)) return null;
        int[] origin = new int[2];
        getLocationOnScreen(origin);
        return new Rect(visible.left - origin[0], visible.top - origin[1], visible.width(), visible.height());
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = MeasureSpec.getSize(heightSpec);
        int cardWidth = Math.min(ui.dp(360), Math.max(ui.dp(200), width - ui.dp(32)));
        card.measure(MeasureSpec.makeMeasureSpec(cardWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        setMeasuredDimension(width, height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        Rect readyTarget = targetRect();
        Rect fallback = new Rect(width / 2 - ui.dp(30), height / 2 - ui.dp(30), ui.dp(60), ui.dp(60));
        Rect placementTarget = readyTarget != null ? readyTarget : toHole != null ? toHole : fallback;
        Rect safe = new Rect(safeLeft + ui.dp(12), safeTop + ui.dp(12),
                Math.max(0, width - safeLeft - safeRight - ui.dp(24)),
                Math.max(0, height - safeTop - safeBottom - ui.dp(24)));
        if (readyTarget != null) {
            Rect finalHole = SpotlightGeometry.hole(readyTarget, width, height);
            boolean moved = toHole == null || !finalHole.equals(toHole);
            boolean animate = (moved && contentChanged) || toHole == null;
            if (moved) {
                boolean firstEntry = toHole == null;
                fromHole = firstEntry ? expanded(finalHole, ui.dp(18)) : toHole;
                toHole = finalHole;
                if (animate && motionEnabled()) {
                    // On the first entry the feather keeps its full entry strength; only a step
                    // change fades the ten-ring edge with the hole.
                    featherWithStep = !firstEntry;
                    step = 0f;
                    startStepAnimation();
                } else {
                    featherWithStep = false;
                    step = 1f;
                }
            }
            if (!animate || !motionEnabled()) content.setAlpha(1f);
            hitHole = finalHole;
            paintHole = SpotlightGeometry.lerp(fromHole, toHole, easeOut(step));
            // Cleared only after the new paintHole exists; onDraw never cuts the stale/fallback
            // hole between stage() and a layout pass where the real target is visible.
            contentChanged = false;
        }
        Layout layout = SpotlightGeometry.place(placementTarget, width, height, safe,
                card.getMeasuredWidth(), card.getMeasuredHeight());
        card.layout(layout.card().x(), layout.card().y(),
                layout.card().x() + card.getMeasuredWidth(), layout.card().y() + card.getMeasuredHeight());
    }

    private void startStepAnimation() {
        if (stepAnimator != null) stepAnimator.cancel();
        content.setAlpha(0.2f);
        stepAnimator = ValueAnimator.ofFloat(0f, 1f).setDuration(MOTION_MILLIS);
        stepAnimator.addUpdateListener(animation -> {
            step = (float) animation.getAnimatedValue();
            float eased = (float) easeOut(step);
            content.setAlpha(0.2f + 0.8f * eased);
            paintHole = SpotlightGeometry.lerp(fromHole, toHole, eased);
            invalidate();
        });
        stepAnimator.start();
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static double easeOut(double t) {
        double clamped = Math.max(0, Math.min(1, t));
        double remaining = 1 - clamped;
        return 1 - remaining * remaining * remaining;
    }

    private static Rect expanded(Rect rect, int amount) {
        return new Rect(rect.x() - amount, rect.y() - amount,
                rect.width() + amount * 2, rect.height() + amount * 2);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        Rect hole = paintHole;
        int width = getWidth();
        int height = getHeight();
        // Real step changes arrive only in the last 55%. Before arrival begins, draw a full,
        // uniform scrim with no cut at all: the moving hole cannot reveal any stale/settings
        // content or a dark edge while it travels over non-target controls. Entry is unchanged.
        float arrival = featherWithStep ? clamp01((step - 0.45f) / 0.55f) : 0f;
        boolean cutHole = hole != null && !contentChanged && (!featherWithStep || arrival > 0f);
        shade.reset();
        shade.setFillType(Path.FillType.EVEN_ODD);
        shade.addRect(0, 0, width, height, Path.Direction.CW);
        if (cutHole) {
            paintShape.set(hole.x(), hole.y(), hole.right(), hole.bottom());
            float radius = Math.min(ui.dp(SpotlightGeometry.RADIUS), hole.height() / 2f);
            shade.addRoundRect(paintShape, radius, radius, Path.Direction.CW);
        }
        scrim.setAlpha((int) (0.50f * 255 * entry));
        canvas.drawPath(shade, scrim);
        if (cutHole) {
            float radius = Math.min(ui.dp(SpotlightGeometry.RADIUS), hole.height() / 2f);
            // inside/feather/halo cross over together near the destination. The first entry
            // keeps its approved (1-step)/full-feather behavior unchanged.
            float insideFade = featherWithStep ? 1f - arrival : 1f - step;
            float haloFade = featherWithStep ? arrival : step;
            if (insideFade > 0f) {
                paintShape.set(hole.x(), hole.y(), hole.right(), hole.bottom());
                inside.setAlpha((int) (0.50f * 255 * entry * insideFade));
                canvas.drawRoundRect(paintShape, radius, radius, inside);
            }
            // Feather the cut edge inward over ~8dp so the clear breathing room reads as a
            // gradient instead of a sharp white frame around the control.
            paintShape.set(hole.x(), hole.y(), hole.right(), hole.bottom());
            holeClip.reset();
            holeClip.addRoundRect(paintShape, radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(holeClip);
            float featherFade = featherWithStep ? arrival : 1f;
            for (int index = 0; index < 10; index++) {
                float inset = index + 0.8f;
                int alpha = (int) (0.50f * 0.90f * (1 - index / 10f) * entry * featherFade * 255);
                feather.setAlpha(alpha);
                paintShape.set(hole.x() + ui.dp(inset), hole.y() + ui.dp(inset),
                        hole.right() - ui.dp(inset), hole.bottom() - ui.dp(inset));
                canvas.drawRoundRect(paintShape, Math.max(0, radius - ui.dp(inset)),
                        Math.max(0, radius - ui.dp(inset)), feather);
            }
            canvas.restore();
            paintShape.set(hole.x() - ui.dp(2), hole.y() - ui.dp(2),
                    hole.right() + ui.dp(2), hole.bottom() + ui.dp(2));
            halo.setAlpha((int) (38 * entry * haloFade));
            canvas.drawRoundRect(paintShape, radius + ui.dp(2), radius + ui.dp(2), halo);
            if (pressAmount > 0) {
                press.setAlpha((int) (26 * pressAmount));
                canvas.drawRoundRect(paintShape, radius + ui.dp(2), radius + ui.dp(2), press);
            }
        }
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return false;
        float x = event.getX();
        float y = event.getY();
        // Hit testing always uses the final hole, never the animated paint hole.
        if (hitHole != null && hitHole.contains((int) x, (int) y)) {
            flashPress();
            callbacks.beforeTarget();
            if (target != null && target.isShown()) target.performClick();
            return true;
        }
        float cardTop = card.getTop() + card.getTranslationY();
        float cardBottom = card.getBottom() + card.getTranslationY();
        return !(x >= card.getLeft() && x < card.getRight() && y >= cardTop && y < cardBottom);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        return true;
    }

    private void flashPress() {
        if (!motionEnabled()) return;
        if (pressAnimator != null) pressAnimator.cancel();
        pressAnimator = ValueAnimator.ofFloat(0f, 1f, 0f).setDuration(160);
        pressAnimator.addUpdateListener(animation -> {
            pressAmount = (float) animation.getAnimatedValue();
            invalidate();
        });
        pressAnimator.start();
    }
}
