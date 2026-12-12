package app.easyddl.core;

import app.easyddl.core.OnboardingState.Evidence;
import app.easyddl.core.OnboardingState.Step;
import app.easyddl.core.OnboardingState.Summary;
import app.easyddl.core.SpotlightGeometry.Layout;
import app.easyddl.core.SpotlightGeometry.Rect;

/** Step/evidence rules and spotlight geometry shared by Windows and Android. */
public final class OnboardingCases {
    public static void main(String[] args) {
        stepsAdvanceOnlyWithEvidence();
        skipBackAndResume();
        summaryNeverClaimsSuccess();
        persistenceRoundTrip();
        haloAndRadius();
        cardAvoidsTargetAboveAndBelow();
        cardStaysInsideSafeArea();
        bothPlatformMetrics();
        narrowPhoneAndLargeFontNeverCoverLabel();
        sidePlacementWhenVerticalSpaceRunsOut();
        System.out.println("PASS onboarding state and spotlight geometry (Windows + Android metrics)");
    }

    private static void stepsAdvanceOnlyWithEvidence() {
        var state = new OnboardingState(Step.ADD_HOMEWORK);
        var empty = new Evidence(false, false, false);
        check(!state.advance(empty), "an empty result never advances the add step");
        check(state.step() == Step.ADD_HOMEWORK, "failed evidence keeps the highlight in place");
        check(state.advance(new Evidence(true, false, false)), "a real homework item advances");
        check(state.step() == Step.DESKTOP_CARD, "next thinking point is the desktop card");
        check(!state.advance(new Evidence(true, false, false)), "the card step cannot advance while off");
        check(state.advance(new Evidence(true, true, false)), "an actually enabled card advances");
        check(!state.advance(new Evidence(true, true, false)), "reminder step cannot advance while off");
        check(state.advance(new Evidence(true, true, true)), "an allowed system reminder advances");
        check(state.step() == Step.DONE, "all three real steps reach completion");
        check(!state.advance(new Evidence(true, true, true)), "completion stays put");
    }

    private static void skipBackAndResume() {
        var state = new OnboardingState(Step.DESKTOP_CARD);
        check(state.back() == Step.ADD_HOMEWORK, "back moves to the previous thinking point");
        check(state.back() == Step.ADD_HOMEWORK, "back at the first step stays put");
        check(state.skip() == Step.DESKTOP_CARD, "skip moves on without evidence");
        check(state.skip() == Step.REMINDER, "skip is repeatable");
        check(state.back() == Step.DESKTOP_CARD, "back after a skip works");
        var evidence = new Evidence(true, false, false);
        check(state.back(evidence) == Step.ADD_HOMEWORK, "review the import");
        check(state.afterRefresh(evidence) == Step.ADD_HOMEWORK, "timer must not undo back");
        check(state.afterRefresh(evidence) == Step.ADD_HOMEWORK, "same on the next tick");
        check(state.advance(evidence) && state.step() == Step.DESKTOP_CARD, "explicit next during review");
        check(state.afterRefresh(new Evidence(true, true, false)) == Step.REMINDER,
                "newly completed step advances automatically");

        check(OnboardingState.resume(Step.ADD_HOMEWORK, new Evidence(true, true, false)) == Step.REMINDER,
                "restart walks past steps whose real evidence already holds");
        check(OnboardingState.resume(Step.REMINDER, new Evidence(true, true, false)) == Step.REMINDER,
                "a skipped step stays skipped instead of being re-asked");
        check(OnboardingState.resume(Step.DESKTOP_CARD, null) == Step.DESKTOP_CARD,
                "missing evidence resumes the saved safe step");
        check(OnboardingState.resume(Step.REMINDER, new Evidence(false, false, false)) == Step.REMINDER,
                "resume never rewinds real evidence the user skipped");
        check(OnboardingState.resume(null, new Evidence(true, true, true)) == Step.DONE,
                "a fully configured install resumes at completion");
    }

    private static void summaryNeverClaimsSuccess() {
        Summary empty = OnboardingState.summarize(0, "", false, false);
        check(empty.homeworkText().contains("作业 0 项"), "no item is reported as zero, not as success");
        check(empty.nearestText().contains("暂无"), "no nearest deadline is reported honestly");
        check(empty.statusLine().equals("桌面卡片未设置 · 系统提醒未设置"),
                "unopened card and reminder are written as not set");

        Summary ready = OnboardingState.summarize(2, "12-20 23:59", true, true);
        check(ready.homeworkText().contains("作业 2 项"), "real homework count is reported");
        check(ready.homeworkText().contains("12-20 23:59"), "real nearest deadline is reported");
        check(ready.statusLine().equals("桌面卡片已开启 · 系统提醒已开启"),
                "only real enabled states say opened");
        check(empty.completionText().contains("卡片未设置") && empty.completionText().contains("提醒未设置"),
                "compact completion copy still writes both unset states honestly");
        check(empty.completionText().split("\n", -1).length == 2,
                "completion copy stays two lines at large fonts");
        check(ready.completionText().contains("最近12-20 23:59"),
                "compact completion copy keeps the real nearest deadline");
    }

    private static void persistenceRoundTrip() {
        for (Step step : Step.values()) {
            check(OnboardingState.parse(OnboardingState.write(step), Step.ADD_HOMEWORK) == step,
                    "persisted step round-trips: " + step);
        }
        check(OnboardingState.parse("desktop_card", Step.DONE) == Step.DESKTOP_CARD,
                "lower-case names restore");
        check(OnboardingState.parse("", Step.REMINDER) == Step.REMINDER, "blank keeps the fallback");
        check(OnboardingState.parse("future-step", Step.DESKTOP_CARD) == Step.DESKTOP_CARD,
                "unknown persisted names fall back safely");
    }

    private static void haloAndRadius() {
        check(SpotlightGeometry.RADIUS == 10, "spotlight radius is 10");
        check(SpotlightGeometry.PADDING_MIN >= 6 && SpotlightGeometry.PADDING_MAX <= 10,
                "halo padding stays within the 6–10 breathing range");
        Rect small = new Rect(100, 100, 48, 48);
        Rect large = new Rect(20, 20, 400, 80);
        check(SpotlightGeometry.padding(small) == 6, "48px target uses the 6px minimum halo");
        check(SpotlightGeometry.padding(large) == 10, "large target uses the 10px maximum halo");
        Rect hole = SpotlightGeometry.hole(small, 800, 600);
        check(hole.x() == 94 && hole.width() == 60, "hole is the target plus the halo");
        Rect middle = SpotlightGeometry.lerp(new Rect(0, 0, 100, 50), new Rect(200, 100, 300, 150), .5);
        check(middle.x() == 100 && middle.width() == 200 && middle.y() == 50,
                "spotlight hole lerps position and size for step transitions");
    }

    private static void cardAvoidsTargetAboveAndBelow() {
        Rect target = new Rect(300, 300, 200, 48);
        Layout below = SpotlightGeometry.place(target, 800, 600, new Rect(0, 0, 800, 600), 320, 90);
        check(!below.card().intersects(below.hole()), "hint card never covers the lit target");
        check(below.card().bottom() <= 600, "hint card stays on screen");

        Rect low = new Rect(300, 520, 200, 48);
        Layout above = SpotlightGeometry.place(low, 800, 600, new Rect(0, 0, 800, 600), 320, 90);
        check(above.above(), "a target near the bottom places the card above");
        check(!above.card().intersects(above.hole()), "card above still avoids the hole");

        Rect top = new Rect(300, 10, 200, 48);
        Layout fallbackBelow = SpotlightGeometry.place(top, 800, 600, new Rect(0, 0, 800, 600), 320, 90);
        check(!fallbackBelow.above(), "a target at the top places the card below");
        check(!fallbackBelow.card().intersects(fallbackBelow.hole()), "top card avoids the hole");
    }

    private static void cardStaysInsideSafeArea() {
        Rect safe = new Rect(20, 24, 760, 520);
        Rect target = new Rect(10, 40, 90, 48);
        Layout layout = SpotlightGeometry.place(target, 800, 600, safe, 420, 120);
        check(layout.card().x() >= safe.x(), "card clamps to the safe left edge");
        check(layout.card().right() <= safe.right(), "card clamps to the safe right edge");
        check(layout.card().y() >= safe.y(), "card clamps under the status bar");
        check(layout.card().bottom() <= safe.bottom(), "card clamps above the bottom bar");
        check(!layout.card().intersects(layout.hole()), "clamped card still avoids the target");
    }

    private static void bothPlatformMetrics() {
        // Android 390×844 with 24/24 system bars and a 334×48 first action.
        Rect androidSafe = new Rect(0, 24, 390, 796);
        Layout android = SpotlightGeometry.place(new Rect(28, 219, 334, 48), 390, 844, androidSafe, 320, 96);
        check(android.card().right() <= 390 && android.card().bottom() <= 820, "Android card stays on screen");
        check(!android.card().intersects(android.hole()), "Android card avoids the 334×48 target");

        // Windows 840×575 minimum window with an inset safe area.
        Rect windowsSafe = new Rect(12, 12, 816, 551);
        Layout windows = SpotlightGeometry.place(new Rect(240, 180, 180, 40), 840, 575, windowsSafe, 340, 92);
        check(windows.card().right() <= 828 && windows.card().bottom() <= 563, "Windows card stays on screen");
        check(!windows.card().intersects(windows.hole()), "Windows card avoids the real target");
    }

    private static void narrowPhoneAndLargeFontNeverCoverLabel() {
        // 320dp phone with 1.3x font: a two-line body plus three 48dp actions is ~240dp tall.
        Rect safe = new Rect(0, 0, 320, 640);
        Rect step1 = new Rect(16, 140, 288, 48);
        Layout narrow = SpotlightGeometry.place(step1, 320, 640, safe, 288, 240);
        check(!narrow.card().intersects(narrow.hole()), "320dp large-font card never covers the course label");
        check(narrow.card().right() <= 320 && narrow.card().bottom() <= 640, "320dp card stays on screen");

        // 390dp phone with the same large font and a widget target low in the list.
        Rect widget = new Rect(32, 600, 122, 48);
        Layout low = SpotlightGeometry.place(widget, 390, 844, new Rect(0, 0, 390, 844), 358, 240);
        check(!low.card().intersects(low.hole()), "390dp large-font card avoids a low widget label");
        check(low.card().right() <= 390 && low.card().bottom() <= 844, "390dp card stays on screen");
        check(low.above(), "a low target keeps the card above it");
    }

    private static void sidePlacementWhenVerticalSpaceRunsOut() {
        // A tall target spanning the usable height leaves only the side bands free.
        Rect safe = new Rect(0, 0, 800, 600);
        Rect tall = new Rect(300, 12, 60, 576);
        Layout side = SpotlightGeometry.place(tall, 800, 600, safe, 240, 120);
        check(!side.card().intersects(side.hole()), "side placement still never covers the target");
        check(side.card().x() < side.hole().x() || side.card().right() > side.hole().right(),
                "the card actually sits to the side of a full-height target");
        check(side.card().x() >= 0 && side.card().right() <= 800, "side card stays on screen");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
