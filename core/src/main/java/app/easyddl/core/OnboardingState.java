package app.easyddl.core;

import java.util.Locale;

/**
 * Platform-neutral step state for the four-point first-use guide.
 *
 * <p>The guide never advances on a "next" tap alone: an operational step advances only when the
 * platform reports the real result (a real homework item exists, the desktop card is actually on,
 * the system reminder is actually allowed). {@link #skip()} is the honest escape hatch and does
 * not fabricate evidence. The platform owns the completion marker; this class only owns the safe,
 * resumable step and the completion summary.
 */
public final class OnboardingState {
    public enum Step {
        ADD_HOMEWORK,
        DESKTOP_CARD,
        REMINDER,
        DONE;

        public Step next() {
            Step[] all = values();
            return this == DONE ? DONE : all[ordinal() + 1];
        }

        public Step previous() {
            return this == ADD_HOMEWORK ? ADD_HOMEWORK : values()[ordinal() - 1];
        }
    }

    /** Real state read from the app, never from "the user tapped advance". */
    public record Evidence(boolean homeworkAdded, boolean desktopCard, boolean reminder) {
        public boolean satisfies(Step step) {
            return switch (step) {
                case ADD_HOMEWORK -> homeworkAdded;
                case DESKTOP_CARD -> desktopCard;
                case REMINDER -> reminder;
                case DONE -> true;
            };
        }
    }

    /** Honest completion copy: anything that is not confirmed stays "未设置". */
    public record Summary(int homeworkCount, String nearestDeadline, boolean desktopCard, boolean reminder) {
        public String homeworkText() {
            return homeworkCount <= 0 ? "作业 0 项 · 最近截止：暂无"
                    : "作业 " + homeworkCount + " 项 · 最近截止：" + deadlineText();
        }

        public String nearestText() {
            return homeworkCount <= 0 ? "最近截止：暂无" : "最近截止：" + deadlineText();
        }

        public String cardText() {
            return desktopCard ? "桌面卡片已开启" : "桌面卡片未设置";
        }

        public String reminderText() {
            return reminder ? "系统提醒已开启" : "系统提醒未设置";
        }

        public String statusLine() {
            return cardText() + " · " + reminderText();
        }

        /** Compact two-line completion copy that survives 320dp + large font without truncation. */
        public String completionText() {
            return completionText("提醒");
        }

        public String completionText(String permission) {
            String deadline = deadlineText();
            return "作业" + homeworkCount + "项"
                    + (deadline.equals("暂无") ? " · 最近暂无" : " · 最近" + deadline)
                    + "\n" + (desktopCard ? "卡片已开启" : "卡片未设置")
                    + " · " + permission + (reminder ? "已开启" : "未设置");
        }

        private String deadlineText() {
            return nearestDeadline == null || nearestDeadline.isBlank() ? "暂无" : nearestDeadline;
        }
    }

    private Step step;
    private boolean reviewing;

    public OnboardingState(Step initial) {
        this.step = initial == null ? Step.ADD_HOMEWORK : initial;
    }

    public Step step() {
        return step;
    }

    public boolean done() {
        return step == Step.DONE;
    }

    /** Back never re-runs an import and never drops a draft; it only moves the highlight. */
    public Step back() {
        reviewing = false;
        step = step.previous();
        return step;
    }

    /** An explicit Back to a completed step must survive the next refresh tick. */
    public Step back(Evidence evidence) {
        back();
        reviewing = evidence != null && evidence.satisfies(step);
        return step;
    }

    public Step afterRefresh(Evidence evidence) {
        if (reviewing && evidence != null && evidence.satisfies(step)) return step;
        reviewing = false;
        return resume(step, evidence);
    }

    /**
     * Advances only when the current step's real evidence is present. A failed/declined action
     * leaves the guide on the same step instead of pretending success.
     */
    public boolean advance(Evidence evidence) {
        if (step == Step.DONE || evidence == null || !evidence.satisfies(step)) return false;
        reviewing = false;
        step = step.next();
        return true;
    }

    /** Moves on without claiming the step succeeded; completion copy is read from evidence. */
    public Step skip() {
        reviewing = false;
        return step = step.next();
    }

    public Step skipToDone() {
        reviewing = false;
        return step = Step.DONE;
    }

    /**
     * Restart recovery: walk forward over steps whose real evidence already holds. A step the user
     * skipped is persisted as the next step, so restart does not re-ask it.
     */
    public static Step resume(Step saved, Evidence evidence) {
        Step step = saved == null ? Step.ADD_HOMEWORK : saved;
        if (evidence == null) return step;
        while (step != Step.DONE && evidence.satisfies(step)) step = step.next();
        return step;
    }

    public static Step parse(String value, Step fallback) {
        if (value == null || value.isBlank()) return fallback == null ? Step.ADD_HOMEWORK : fallback;
        String normalized = value.strip().toUpperCase(Locale.ROOT).replace('-', '_');
        for (Step candidate : Step.values()) {
            if (candidate.name().equals(normalized)) return candidate;
        }
        return fallback == null ? Step.ADD_HOMEWORK : fallback;
    }

    public static String write(Step step) {
        return (step == null ? Step.ADD_HOMEWORK : step).name().toLowerCase(Locale.ROOT) + "\n";
    }

    public static Summary summarize(int homeworkCount, String nearestDeadline, boolean desktopCard, boolean reminder) {
        return new Summary(Math.max(0, homeworkCount),
                nearestDeadline == null ? "" : nearestDeadline.strip(), desktopCard, reminder);
    }
}
