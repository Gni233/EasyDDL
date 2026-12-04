package app.luohui.android;

import android.content.Context;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.widget.HorizontalScrollView;
import app.luohui.core.TimelineDetent;

import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** Keeps an Android drag or momentum burst on the same side of the Today stop. */
final class TimelineScrollView extends HorizontalScrollView {
    private static final int WHEEL_BURST_MILLIS = 180;

    private final IntSupplier today;
    private final IntSupplier dayWidth;
    private final Runnable holdHeight;
    private final Runnable settleHeight;
    private final IntConsumer measured;
    private final Runnable layoutReady;
    private final TimelineDetent detent = new TimelineDetent();
    private boolean guarded;
    private boolean touching;
    private long wheelAt;
    private int wheelTarget;

    TimelineScrollView(Context context, IntSupplier today, IntSupplier dayWidth, Runnable holdHeight,
                       Runnable settleHeight, IntConsumer measured, Runnable layoutReady) {
        super(context);
        this.today = today;
        this.dayWidth = dayWidth;
        this.holdHeight = holdHeight;
        this.settleHeight = settleHeight;
        this.measured = measured;
        this.layoutReady = layoutReady;
    }

    @Override protected void onMeasure(int width, int height) {
        measured.accept(MeasureSpec.getSize(width));
        super.onMeasure(width, height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        layoutReady.run();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touching = true;
            wheelAt = 0;
            beginGesture();
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || !handled) {
            touching = false;
            settleHeight.run();
        }
        return handled;
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_SCROLL || touching) return super.onGenericMotionEvent(event);
        float movement = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
        if (movement == 0 && (event.getMetaState() & KeyEvent.META_SHIFT_ON) != 0) {
            movement = -event.getAxisValue(MotionEvent.AXIS_VSCROLL);
        }
        if (movement == 0) return super.onGenericMotionEvent(event);
        long now = event.getEventTime();
        boolean newBurst = wheelAt == 0 || now - wheelAt > WHEEL_BURST_MILLIS;
        if (newBurst) {
            beginGesture();
            wheelTarget = getScrollX();
        }
        wheelAt = now;
        long requested = wheelTarget + Math.round((double) movement * dayWidth.getAsInt());
        wheelTarget = limited((int) Math.max(0, Math.min(maxPosition(), requested)));
        // Android settles an isolated step and merges rapid requests into the current burst.
        smoothScrollTo(wheelTarget, 0);
        settleHeight.run();
        return true;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            if (key == KeyEvent.KEYCODE_MOVE_HOME && today.getAsInt() >= 0) {
                position(today.getAsInt());
                settleHeight.run();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) beginGesture();
        }
        boolean handled = super.dispatchKeyEvent(event);
        if (handled) settleHeight.run();
        return handled;
    }

    @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
        if (action != AccessibilityAction.ACTION_SCROLL_BACKWARD.getId()
                && action != AccessibilityAction.ACTION_SCROLL_FORWARD.getId()
                && action != AccessibilityAction.ACTION_SCROLL_LEFT.getId()
                && action != AccessibilityAction.ACTION_SCROLL_RIGHT.getId()) {
            return super.performAccessibilityAction(action, arguments);
        }
        beginGesture();
        boolean handled = super.performAccessibilityAction(action, arguments);
        settleHeight.run();
        return handled;
    }

    @Override protected void onOverScrolled(int x, int y, boolean clampedX, boolean clampedY) {
        int next = limited(x);
        super.onOverScrolled(next, y, clampedX || next != x, clampedY);
    }

    @Override public void scrollTo(int x, int y) {
        super.scrollTo(limited(x), y);
    }

    @Override public void fling(int velocityX) {
        if (velocityX < 0 && limited(getScrollX() - 1) == getScrollX()) return;
        super.fling(velocityX);
    }

    boolean touching() { return touching; }

    void position(int x) {
        guarded = false;
        wheelAt = 0;
        detent.reset();
        super.scrollTo(x, 0);
    }

    int maxPosition() {
        if (getChildCount() == 0) return 0;
        return Math.max(0, getChildAt(0).getWidth() - (getWidth() - getPaddingLeft() - getPaddingRight()));
    }

    private void beginGesture() {
        guarded = true;
        detent.begin(getScrollX(), today.getAsInt());
        holdHeight.run();
    }

    private int limited(int requested) {
        return guarded ? detent.limit(getScrollX(), requested, today.getAsInt()) : requested;
    }
}
