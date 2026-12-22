#!/usr/bin/env bash
# Tests the actual production transition helper with lightweight properties/animation doubles.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cd "$work"
mkdir -p android/{animation,view/animation} app/easyddl/android
cat > android/animation/ValueAnimator.java <<'JAVA'
package android.animation;
public class ValueAnimator {
    public static boolean enabled = true;
    public static boolean areAnimatorsEnabled() { return enabled; }
}
JAVA
cat > android/view/animation/DecelerateInterpolator.java <<'JAVA'
package android.view.animation;
public class DecelerateInterpolator {}
JAVA
cat > android/view/View.java <<'JAVA'
package android.view;
import android.view.animation.DecelerateInterpolator;
public class View {
    public boolean shown = true;
    public boolean actionable = true;
    public float opacity = 1f, translation = 0f;
    public int starts, cancels;
    public long duration;
    public float targetOpacity, targetTranslation;
    public boolean isShown() { return shown; }
    public void setAlpha(float value) { opacity = value; }
    public void setTranslationY(float value) { translation = value; }
    public Animator animate() { return new Animator(); }
    public final class Animator {
        public void cancel() { cancels++; }
        public Animator alpha(float value) { targetOpacity = value; return this; }
        public Animator translationY(float value) { targetTranslation = value; return this; }
        public Animator setDuration(long value) { duration = value; return this; }
        public Animator setInterpolator(DecelerateInterpolator value) { return this; }
        public void start() { starts++; }
    }
}
JAVA
cat > app/easyddl/android/TimelineDetailMotionTest.java <<'JAVA'
package app.easyddl.android;
import android.animation.ValueAnimator;
import android.view.View;
public class TimelineDetailMotionTest {
    static void check(boolean val, String message) {
        if (!val) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        var motion = new TimelineDetailMotion();
        var first = new View();
        motion.enter(10, 480, true, first, true, 8);
        check(first.starts == 1 && first.actionable && first.opacity == .84f && first.translation == 8,
                "entry starts immediately without hiding the view or deferring actions");
        check(first.duration == 160 && first.targetOpacity == 1f && first.targetTranslation == 0,
                "animate only opacity and the small supplied displacement");
        var second = new View();
        motion.enter(11, 620, true, second, true, 8);
        check(first.cancels == 1 && first.opacity == 1f && first.translation == 0f && second.starts == 1,
                "rapid replacement settles the previous view before starting the next");
        motion.cancelAnimation(); // normal re-render or navigating back
        check(second.cancels == 1 && second.opacity == 1f && second.translation == 0f,
                "normal render cancels motion without retaining a transformed view");
        var origin = motion.takeReturn(11);
        check(origin != null && origin.scrollY() == 620 && motion.takeReturn(11) == null,
                "return restores only the latest originating row and consumes its state");
        check(origin.restoreFocus(false, true) && !origin.restoreFocus(true, true)
                && !origin.restoreFocus(false, false), "keyboard focus does not steal touch or focus an offscreen row");

        var reduced = new View();
        motion.enter(12, 20, false, reduced, false, 8);
        check(reduced.starts == 0 && reduced.opacity == 1f && reduced.translation == 0f,
                "the app reduced-motion setting skips the first frame as well as the animation");
        var touch = motion.takeReturn(12);
        check(touch.scrollY() == 20 && !touch.restoreFocus(false, true),
                "touch-origin navigation preserves position without claiming keyboard focus");

        ValueAnimator.enabled = false;
        var systemDisabled = new View();
        motion.enter(15, 150, true, systemDisabled, true, 8);
        check(systemDisabled.starts == 0 && systemDisabled.opacity == 1f && systemDisabled.translation == 0f,
                "system animator off must use the fully settled state with zero delay");
        check(motion.takeReturn(99) == null && motion.takeReturn(15) == null, "a different destination consumes stale origin");

        ValueAnimator.enabled = true;
        var hidden = new View();
        hidden.shown = false;
        motion.enter(17, 0, true, hidden, true, 8);
        check(hidden.starts == 0, "hidden native/detail surfaces are not animated");
        motion.clear();
        check(motion.takeReturn(17) == null, "direct navigation can clear old timeline origin");
        System.out.println("Android timeline detail motion host regression passed");
    }
}
JAVA
compiler=(javac)
if ! command -v javac >/dev/null 2>&1; then
    compiler=(java -m jdk.compiler/com.sun.tools.javac.Main)
fi
mapfile -t fixtures < <(find android app -name '*.java' | sort)
"${compiler[@]}" -source 17 -target 17 -d classes \
  "$root/app/src/main/java/app/easyddl/android/TimelineDetailMotion.java" "${fixtures[@]}"
java -ea -cp classes app.easyddl.android.TimelineDetailMotionTest
