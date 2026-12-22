#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
android=app/src/main/java/app/easyddl/android/OnboardingSpotlight.java
geometry=core/src/main/java/app/easyddl/core/SpotlightGeometry.java
python3 - "$android" "$work/SpotlightAnchorTest.java" <<'PY'
from pathlib import Path
import sys

source = Path(sys.argv[1]).read_text()
def method(start, end):
    offset = source.index(start)
    return source[offset: source.index(end, offset)]

# Compile the actual Android method bodies. The condensed doubles below supply
# visible bounds and observable View callbacks, not substitutes for hit logic.
anchor = method("    private Rect targetRect()", "    private void adaptStageActions(")
dispatch = source[source.index("    @Override public boolean onTouchEvent("):].rstrip().removesuffix("}")
Path(sys.argv[2]).write_text('''
import app.easyddl.core.SpotlightGeometry;
import app.easyddl.core.SpotlightGeometry.Rect;
import java.util.function.Supplier;

class Surface {
    public boolean onTouchEvent(MotionEvent e) { return false; }
    public boolean performClick() { return false; }
}

record MotionEvent(int action, int x, int y) {
    static final int ACTION_DOWN=0, ACTION_UP=1, ACTION_MOVE=2, ACTION_CANCEL=3;
    int getActionMasked() { return action; }
    float getX() { return x; }
    float getY() { return y; }
}

class SpotlightAnchorTest extends Surface {
    static class android { static class graphics { static class Rect {
        int left, top, right, bottom;
        int width() { return right-left; }
        int height() { return bottom-top; }
    } } }

    private final StringBuilder calls = new StringBuilder();
    private final Callbacks callbacks = new Callbacks();
    private class Callbacks {
        void beforeTarget() { calls.append("before "); }
    }
    private class View {
        boolean shown=true, visible=true, enabled=true, clickable=true;
        boolean isShown() { return shown; }
        boolean isEnabled() { return enabled; }
        boolean isClickable() { return clickable; }
        boolean getGlobalVisibleRect(android.graphics.Rect bounds) {
            bounds.left=132; bounds.right=212;
            bounds.top=260; bounds.bottom=306;
            return visible;
        }
        boolean performClick() { calls.append("target "); return true; }
    }

    private View target = new View();
    private Supplier<Rect> rectSupplier;
    private Rect hit;
    private boolean first, armed;
    private void getLocationOnScreen(int[] xy) { xy[0]=100; xy[1]=200; }

''' + anchor + dispatch + '''
    private void event(int action, int x, int y) {
        if (!onTouchEvent(new MotionEvent(action, x, y))) throw new AssertionError("outside touch leaked");
    }

    private void tap(int x, int y) {
        event(MotionEvent.ACTION_DOWN, x, y);
        event(MotionEvent.ACTION_UP, x, y);
    }

    private void expect(String expected, String scenario) {
        if (!calls.toString().equals(expected)) throw new AssertionError(scenario + ": " + calls);
        calls.setLength(0);
    }

    public static void main(String[] args) {
        var view = new SpotlightAnchorTest();
        view.hit = view.targetRect();
        if (!new Rect(32,60,80,46).equals(view.hit)) throw new AssertionError("visible bounds not in overlay space");

        Rect halo = SpotlightGeometry.hole(view.hit,320,600);
        if (!halo.contains(31,68)) throw new AssertionError("test point missing from visual halo");
        view.tap(31,68);
        view.tap(112,80);
        view.expect("", "halo and right edge are not the underlying hit");
        view.tap(32,60);
        view.expect("before target ", "real anchor delegates once after hiding veil");
        view.event(MotionEvent.ACTION_DOWN,70,80);
        view.event(MotionEvent.ACTION_MOVE,5,5);
        view.event(MotionEvent.ACTION_UP,70,80);
        view.expect("", "leaving the anchor disarms the press");
        view.event(MotionEvent.ACTION_DOWN,70,80);
        view.event(MotionEvent.ACTION_CANCEL,70,80);
        view.event(MotionEvent.ACTION_UP,70,80);
        view.expect("", "cancel does not forward a click");
        view.event(MotionEvent.ACTION_DOWN,70,80);
        view.target.enabled=false;
        view.event(MotionEvent.ACTION_UP,70,80);
        view.expect("", "target disabled between down and up");
        view.target.enabled=true;
        view.target.clickable=false;
        view.tap(70,80);
        view.expect("", "non-clickable target refused");
        view.target.clickable=true;
        view.target.shown=false;
        if (view.targetRect()!=null) throw new AssertionError("hidden target returned an anchor");
        view.tap(70,80);
        view.expect("", "stale hit cannot activate a hidden target");
        view.target.shown=true;
        view.target.visible=false;
        if (view.targetRect()!=null) throw new AssertionError("fully clipped target returned an anchor");
        view.first=true;
        view.tap(70,80);
        view.expect("", "welcome does not activate old stage anchor");
        System.out.println("Android spotlight: visible real bounds, halo rejection and click lifecycle passed");
    }
}
''')
PY
compiler=(javac)
if ! command -v javac >/dev/null 2>&1; then
    compiler=(java -m jdk.compiler/com.sun.tools.javac.Main)
fi
"${compiler[@]}" -source 17 -target 17 -d "$work" "$geometry" "$work/SpotlightAnchorTest.java"
java -cp "$work" SpotlightAnchorTest
