package app.easyddl.core;

import java.time.ZoneId;
import java.util.Collection;
import java.util.Objects;
import java.util.function.LongUnaryOperator;

import static app.easyddl.core.DuplicateReview.Reason.*;

/** Data chosen by a confirmed, local merge. Source identity is retained independently of the user's settings. */
public final class DuplicateResolution {
    public static final String HEADING = "核对重复事项";
    public static final String MERGE = "归并为一条";
    public static final String KEEP = "分别保留";
    public static final String KEPT = "已记住这两条事项分别保留。";
    public static final String MERGED = "已归并，原文和原有引用仍可查看。";
    public static final String EMPTY = "在这次范围内没有找到可核对的重复事项。";
    public static final String LIMITED = "已列出本次范围内最相关的候选。";
    public static final String KEEP_FIRST = "沿用第一条设置";
    public static final String KEEP_SECOND = "沿用第二条设置";
    public static final String ORIGINAL_FIRST = "查看第一条原文";
    public static final String ORIGINAL_SECOND = "查看第二条原文";
    public static final String REPLY = "可以说「归并」或「分别保留」";

    private DuplicateResolution() {}

    public record Pair(long first, long other) {
        public static Pair of(long first, long other) { return new Pair(Math.min(first, other), Math.max(first, other)); }

        public static boolean blocks(Collection<Pair> pairs, long first, long other, LongUnaryOperator resolve) {
            var proposed = of(first, other);
            return pairs.stream().anyMatch(pair -> proposed.equals(of(resolve.applyAsLong(pair.first), resolve.applyAsLong(pair.other))));
        }
    }

    public record Settings(GeneralItems.Item saved, HomeworkDates.Date sourceDate, DeadlineEdit.Saved correction, boolean submitted, Integer reminder) {
        public String describe(ZoneId zone) {
            var effective = DeadlineBasis.effective(DeadlineEdit.corrected(correction), () -> sourceDate);
            return (effective == null ? "" : DeadlineEdit.display(effective, zone) + " · ") + (submitted ? "已提交" : saved.done() ? "已处理" : "待处理")
                    + (reminder == null ? "" : reminder == 0 ? " · 无提醒" : " · 提前 " + reminder + " 分钟提醒");
        }
    }

    public record Preview(DuplicateReview.Comparison match, Settings first, Settings other, boolean firstAuthority, boolean separate) {
        public boolean same() { return match.agreements().contains(ALREADY_ONE); }
        public boolean canMerge() {
            return !same() && match.conflicts().isEmpty() && !match.differences().contains(ORIGINAL_MISSING)
                    && (first.saved.state().status() == other.saved.state().status()
                            || !first.saved.state().status().sourceClosed() && !other.saved.state().status().sourceClosed())
                    && (match.supported() || match.agreements().containsAll(java.util.List.of(COURSE, NUMBER))
                            || match.agreements().stream().anyMatch(reason -> reason != SOURCE_TIME_MATCH
                            && reason != COURSE && reason != NUMBER && reason != LEARNED_PATTERN));
        }
        public boolean choose() {
            return chooseTime() || match.differences().contains(COMPLETION) || match.differences().contains(REMINDER);
        }
        private boolean chooseTime() { return match.differences().contains(CORRECTION) || match.differences().contains(SOURCE_TIME); }
        public String summary() {
            if (same()) return ALREADY_ONE.label;
            var lines = new java.util.ArrayList<String>();
            if (separate) lines.add("你已确认这两条分别保留。");
            if (!match.agreements().isEmpty()) lines.add("相同 · " + labels(match.agreements()));
            if (!match.conflicts().isEmpty()) lines.add("冲突 · " + labels(match.conflicts()));
            if (!match.differences().isEmpty()) lines.add("差异 · " + labels(match.differences()));
            if (lines.isEmpty()) lines.add("本机没有足够的依据确认两条记录相同。");
            return String.join("\n", lines);
        }
        private static String labels(java.util.List<DuplicateReview.Reason> reasons) {
            return reasons.stream().map(reason -> reason.label).collect(java.util.stream.Collectors.joining("、"));
        }
    }

    public record Merge(boolean firstAuthority, GeneralItems.Item item, DeadlineEdit.Saved correction, boolean submitted, Integer reminder) {}

    public static Preview preview(DuplicateReview.Comparison review, DuplicateReview.Item first, DuplicateReview.Item other,
                                  DeadlineEdit.Saved a, DeadlineEdit.Saved b, boolean separate) {
        int left = authority(first), right = authority(other);
        boolean chooseFirst = left != right ? left > right : first.saved().state().decidedAt() >= other.saved().state().decidedAt();
        return new Preview(review, new Settings(first.saved(), first.sourceDate(), a, first.submitted(), first.reminder()),
                new Settings(other.saved(), other.sourceDate(), b, other.submitted(), other.reminder()), chooseFirst, separate);
    }

    private static int authority(DuplicateReview.Item item) {
        if (item.originals().stream().anyMatch(DuplicateReview.Original::course)) return 5;
        if (item.saved().state().calendar() != null || item.saved().state().articleDecision()) return 4;
        if (!item.saved().state().publisher().isEmpty()) return 3;
        if (CourseLinks.assignmentKey(item.saved().link()) != null) return 2;
        return item.saved().link() == null ? 0 : 1;
    }

    /** Preference is 0 for a compatible pair, 1 for the first record, or 2 for the second. */
    public static Merge merge(Preview preview, int preference, long now) {
        if (!preview.canMerge() || preference < 0 || preference > 2 || preference == 0 && preview.choose()) {
            throw new IllegalArgumentException(DuplicateQuestion.STALE);
        }
        var a = preview.first;
        var b = preview.other;
        var preferred = preference == 2 ? b : preference == 1 ? a : preview.firstAuthority ? a : b;
        var authority = preview.firstAuthority ? a : b;
        var incoming = preview.firstAuthority ? b : a;
        var combined = GeneralItems.combineEvidence(authority.saved, incoming.saved);
        var correction = preview.chooseTime() ? preferred.correction : DeadlineEdit.Saved.newer(a.correction, b.correction);
        if (DeadlineEdit.corrected(correction) == null && preview.chooseTime() && preferred.sourceDate != null && !preferred.sourceDate.approximate()) {
            var date = preferred.sourceDate;
            correction = new DeadlineEdit(date.day(), date.exactTime()).confirm(correction, now);
        }
        boolean submitted = a.submitted || b.submitted;
        boolean done = submitted || preferred.saved.done();
        Long completed = done ? preferred.saved.completedAt() : null;
        if (done && completed == null) completed = combined.completedAt();
        Integer reminder = preview.match.differences().contains(REMINDER) ? preferred.reminder
                : a.reminder == null ? b.reminder : a.reminder;
        String link = combined.link() == null ? incoming.saved.link() : combined.link();
        var item = new GeneralItems.Item(combined.due(), link, done, combined.attention(), completed, combined.state());
        return new Merge(preview.firstAuthority, item, correction, submitted, reminder);
    }

    public static Long reminderReceipt(Long deadline, Long first, Long other) {
        return deadline != null && (Objects.equals(deadline, first) || Objects.equals(deadline, other)) ? deadline : null;
    }

    public static String caption(DuplicateReview.Target target, ZoneId zone) {
        var labels = target.sources().stream().sorted().map(source -> source.label).collect(java.util.stream.Collectors.joining("、"));
        return (labels.isEmpty() ? "" : " · " + labels)
                + (target.date() == null ? "" : " · " + DeadlineEdit.display(target.date(), zone));
    }
}
