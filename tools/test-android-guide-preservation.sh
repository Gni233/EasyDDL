#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
path=app/src/main/java/app/easyddl/android
archive="${1:-04a9cb7}"
git show "$archive:$path/OnboardingSpotlight.java" > "$work/OnboardingSpotlight.before"
git show "$archive:$path/MainActivity.java" > "$work/MainActivity.before"
python3 - "$work/MainActivity.before" "$path/MainActivity.java" "$work/OnboardingSpotlight.before" "$path/OnboardingSpotlight.java" <<'PY'
from pathlib import Path
import sys, textwrap
before, after, original_spotlight, spotlight = (Path(n).read_text() for n in sys.argv[1:])
def section(text, start, end):
    i = text.index(start)
    return text[i:text.index(end, i)]
# The stage/action semantics, focus lifecycle and real target dispatch are invariants;
# card composition and measured action spacing are free to improve.
for start, end in (
        ('    void welcome(', '    private void adaptStageActions('),
        ('    @Override protected void onLayout(', '    // Bake the feathering once.')):
    old_end = '    @Override protected void onMeasure(' if 'adaptStageActions' in end else end
    assert section(spotlight, start, end) == section(original_spotlight, start, old_end)
draw = '    // Bake the feathering once.'
assert spotlight[spotlight.index(draw):] == original_spotlight[original_spotlight.index(draw):]
for action in ('callbacks::back', 'callbacks::primary', 'callbacks::demo', 'callbacks::skip',
               'callbacks.connect();', 'stageActions.addView(button', 'adaptStageActions(MeasureSpec.getSize(width))'):
    assert action in spotlight
assert section(before, '    private void attachGuideOverlay(', '    private String guidePrimaryLabel') == section(after, '    private void attachGuideOverlay(', '    private String guidePrimaryLabel')
settings = '        boolean lime = ui.colors == app.easyddl.core.PaperColors.LIME;'
classic_settings = section(before, settings, '        ui.add(body, updates.settings(ui)')
guide_settings = section(after, '        if (onboardingActive) {\n    ' + settings, '        } else addAppearanceSettings(body);')
assert textwrap.dedent(guide_settings.split('\n', 1)[1]) == textwrap.dedent(classic_settings)
classic_course = section(before, '    private void showFirstCourse(', '    private HomeworkDates.Date recoveredDate')
guide_course = section(after, '    private void showGuideFirstCourse(', '    private HomeworkDates.Date recoveredDate')
guide_course = guide_course.replace('showGuideFirstCourse(LinearLayout empty, CourseSync.FirstImport next) {',
        'showFirstCourse(LinearLayout empty) {\n        var next = courses.firstImport(preferences.rule());')
guide_course = guide_course.replace('        var copy = next.guideCopy();\n', '').replace('copy.detail()', 'next.detail()').replace('copy.action()', 'next.action()')
assert classic_course == guide_course
assert 'if (onboardingActive) {\n            showGuideFirstCourse(empty, next);\n            return;\n        }' in after
PY
cat > "$work/GuideCopyTest.java" <<'JAVA'
package app.easyddl.android;
import static app.easyddl.android.FirstImportCopy.State.*;
import java.awt.Font;
import java.awt.font.FontRenderContext;
final class GuideCopyTest {
    private static void expect(FirstImportCopy.State state, int read, int total, String action, String detail) {
        var copy = FirstImportCopy.forGuide(state, "国科大", read, total);
        if (!copy.action().equals(action + "国科大") || !copy.detail().equals(detail))
            throw new AssertionError(state + " " + read + "/" + total + ": " + copy);
    }
    private static int measured(Font face, int sp, String label) {
        if (face.canDisplayUpTo(label) != -1) throw new AssertionError("CJK font required: " + label);
        var font = face.deriveFont((float) sp);
        return (int) Math.ceil(font.getStringBounds(label, new FontRenderContext(null, true, true)).getWidth()) + 24;
    }
    public static void main(String[] args) {
        var font = new Font("Noto Sans CJK SC", Font.PLAIN, 14);
        int usable = 320 - 28 - 36;
        int normalBack = measured(font, 14, "上一步"), normalPrimary = measured(font, 14, "暂不开启");
        int largeBack = measured(font, 34, "上一步"), largePrimary = measured(font, 34, "暂不开启");
        if (SpotlightCardActions.stack(usable, normalBack, normalPrimary, 8))
            throw new AssertionError("regular 320dp actions should remain side-by-side");
        if (!SpotlightCardActions.stack(usable, largeBack, largePrimary, 8))
            throw new AssertionError("large CJK actions should stack rather than clip");
        if (SpotlightCardActions.stack(usable, largeBack, 0, 8)
                || SpotlightCardActions.stack(usable, 0, largePrimary, 8))
            throw new AssertionError("hidden buttons do not consume width");
        if (SpotlightCardActions.stack(largeBack + largePrimary + 8, largeBack, largePrimary, 8))
            throw new AssertionError("exact fit remains a horizontal row");
        expect(CONNECT, -1, -1, "连接", "");
        expect(CONTINUE, -1, -1, "继续连接", "");
        expect(LOGIN, -1, -1, "登录", "");
        expect(UNAVAILABLE, -1, -1, "重试", "课程页暂不可用");
        expect(PARTIAL, 1, 4, "重新检查", "已检查 1 / 4 门课，仍有课程待核对");
        expect(PARTIAL, -1, -1, "重新检查", "还有课程待核对");
        expect(CHECKED, 1, 4, "重新检查", "已检查 1 / 4 门课，仍有课程待核对");
        expect(CHECKED, 0, 0, "重新检查", "当前学期没有读到课程");
        expect(CHECKED, 4, 4, "重新检查", "上次检查了 4 门课，当前没有待处理作业");
        if (!FirstImportCopy.forState(PARTIAL, "国科大", 1, 4).action().equals("继续检查国科大"))
            throw new AssertionError("R5 non-guide text has been replaced");
    }
}
JAVA
compiler=(javac)
if ! command -v javac >/dev/null 2>&1; then compiler=(java -m jdk.compiler/com.sun.tools.javac.Main); fi
"${compiler[@]}" -source 17 -target 17 -d "$work" "$path/FirstImportCopy.java" "$path/SpotlightCardActions.java" "$work/GuideCopyTest.java"
java -Djava.awt.headless=true -cp "$work" app.easyddl.android.GuideCopyTest
echo "Spotlight focus, guide semantics, and measured large-font action layout passed"
