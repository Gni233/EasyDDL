package app.easyddl.android;

import android.animation.ValueAnimator;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Presentation-only transition for a timeline row opening an ordinary detail view. */
final class TimelineDetailMotion {
    private static final int DURATION_MS = 160;
    private static final float ENTRY_ALPHA = .84f;

    private View animated;
    private TimelineDetailReturn origin;

    void enter(long id, int scrollY, boolean keyboardFocus, View detail,
               boolean motion, int travelPx) {
        cancelAnimation();
        origin = new TimelineDetailReturn(id, scrollY, keyboardFocus);
        if (detail == null || !detail.isShown() || !motion || !ValueAnimator.areAnimatorsEnabled()) return;
        animated = detail;
        detail.setAlpha(ENTRY_ALPHA);
        detail.setTranslationY(travelPx);
        detail.animate().alpha(1f).translationY(0f).setDuration(DURATION_MS)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    void cancelAnimation() {
        if (animated == null) return;
        var view = animated;
        animated = null;
        view.animate().cancel();
        view.setAlpha(1f);
        view.setTranslationY(0f);
    }

    TimelineDetailReturn returnFor(long id) {
        return origin != null && origin.id() == id ? origin : null;
    }

    void restoreReturn(TimelineDetailReturn saved) { origin = saved; }

    TimelineDetailReturn takeReturn(long id) {
        var previous = returnFor(id);
        origin = null;
        return previous;
    }

    void clear() {
        origin = null;
        cancelAnimation();
    }
}
