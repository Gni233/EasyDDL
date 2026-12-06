package app.easyddl.core;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Compares already collected records without changing the automatic intake or either record. */
public final class DuplicateReview {
    public static final int SEARCH_LIMIT = 240;
    private static final int RESULT_LIMIT = 5;
    private static final long SIGNUP_WINDOW = Duration.ofDays(30).toMillis();

    private DuplicateReview() {}

    public enum Reason {
        ALREADY_ONE("两处引用已指向同一事项"),
        ASSIGNMENT("正式作业标识一致"), PUBLICATION("来自同一篇公告"), COURSE("课程一致"),
        NUMBER("作业编号一致"), TITLE("标题一致"), LEARNED_PATTERN("通知符合相同的作业样式"),
        FORM("报名入口一致"), CONTENT("可核对的正文一致"), DOCUMENT("资料文件一致"),
        SOURCE_TIME_MATCH("来源时间一致"),
        KIND("事项类型不同"), ASSIGNMENT_LINKS("正式作业标识无法对应"),
        COURSE_MISMATCH("属于不同课程"), CLASS_MISMATCH("属于不同班级"),
        NUMBER_MISMATCH("作业编号不同"), MULTIPLE_WORKS("原文涉及多份作业"),
        MULTIPLE_FORMS("涉及多个报名入口"), FORM_MISMATCH("报名入口不同"),
        OCCURRENCE("明确的活动开始日期不同"), RELATIVE_DATE("相对日期分别指向不同的日子"),
        CLASS_UNCERTAIN("只有一条记录有班级信息"), COURSE_UNCERTAIN("课程对应关系待核对"),
        SOURCE_TIME("原文给出的时间不同"), CORRECTION("两条事项的手动校正不同"),
        COMPLETION("处理或提交状态不同"), STATUS("来源状态不同"),
        REMINDER("各自设置的提醒不同"), DISTANT("两条记录的更新时间相隔较远"),
        ORIGINAL_MISSING("至少一条事项缺少可核对的本机原文");

        public final String label;
        Reason(String label) { this.label = label; }
    }

    public record Original(ItemRules.Source source, String context, String body, String link, long at,
                           String provenance, boolean course, boolean verifiedPage) {
        private NoticeCopies.Original notice() { return new NoticeCopies.Original(source, body, link, at, verifiedPage); }
    }

    public record Target(AgendaSelection.Ref ref, String title, Intake.Kind kind, HomeworkDates.Date date,
                         Set<ItemRules.Source> sources) implements AgendaReference.Item {
        public Target { sources = Set.copyOf(sources); }
    }

    public record Item(Target target, long updated, GeneralItems.Item saved, HomeworkDates.Date sourceDate,
                       HomeworkDates.Date correction, boolean submitted, Integer reminder, List<Original> originals) {
        public Item { originals = List.copyOf(originals); }
    }

    public record Comparison(Target first, Target other, List<Reason> agreements, List<Reason> conflicts,
                             List<Reason> differences, boolean supported, boolean crossSource) {
        public Comparison {
            agreements = List.copyOf(agreements);
            conflicts = List.copyOf(conflicts);
            differences = List.copyOf(differences);
        }
    }

    public record Results(List<Comparison> matches, boolean limited) {
        public Results { matches = List.copyOf(matches); }
    }

    public static long cutoff(Intake.Kind kind, long now, ZoneId zone) {
        return switch (kind) {
            case HOMEWORK -> CourseReview.cutoff(now, zone);
            case EVENT, SCHEDULE -> now - SIGNUP_WINDOW;
            default -> now - NoticeCopies.WINDOW;
        };
    }

    public static Results find(Item item, Collection<Item> candidates, boolean limited, HomeworkPatterns.Rules learned, ZoneId zone) {
        var first = facts(item, learned, zone);
        var results = new ArrayList<Comparison>();
        for (var candidate : candidates) {
            if (candidate.target.ref().id() == item.target.ref().id() || candidate.target.kind() != item.target.kind()) continue;
            var match = compare(first, facts(candidate, learned, zone), zone);
            if (!match.crossSource() || match.differences().contains(Reason.DISTANT)
                    || match.differences().contains(Reason.ORIGINAL_MISSING)) continue;
            var reasons = match.agreements();
            if (match.supported() || reasons.contains(Reason.TITLE) || reasons.contains(Reason.CONTENT)
                    || reasons.contains(Reason.FORM) || reasons.contains(Reason.ASSIGNMENT)
                    || reasons.contains(Reason.NUMBER) && reasons.contains(Reason.COURSE)) results.add(match);
        }
        results.sort(Comparator.comparing(Comparison::supported).reversed()
                .thenComparing(match -> !match.conflicts().isEmpty())
                .thenComparing(Comparator.comparingInt((Comparison match) -> match.agreements().size()).reversed())
                .thenComparingLong(match -> match.other().ref().id()));
        return new Results(results.subList(0, Math.min(results.size(), RESULT_LIMIT)), limited || results.size() > RESULT_LIMIT);
    }

    public static Comparison compare(Item first, Item other, HomeworkPatterns.Rules learned, ZoneId zone) {
        if (first.target.ref().id() == other.target.ref().id()) {
            return new Comparison(first.target, other.target, List.of(Reason.ALREADY_ONE), List.of(), List.of(), false, false);
        }
        return compare(facts(first, learned, zone), facts(other, learned, zone), zone);
    }

    private record Facts(Item item, HomeworkMatch.Proof homework, Set<String> names, Set<String> forms, List<NoticeCopies.Proof> copies) {}

    private static Facts facts(Item item, HomeworkPatterns.Rules learned, ZoneId zone) {
        var originals = item.originals();
        return switch (item.target.kind()) {
            case HOMEWORK -> new Facts(item, HomeworkMatch.describe(item.target.title(), item.saved.link(), item.updated,
                    originals.stream().map(source -> new HomeworkMatch.Original(source.context, source.body, source.link, source.course,
                            false, source.source == ItemRules.Source.WEB)).collect(java.util.stream.Collectors.toList()), learned),
                    Set.of(), Set.of(), List.of());
            case EVENT -> new Facts(item, null, signupNames(item), signupForms(item, zone), List.of());
            case REFERENCE, OTHER -> new Facts(item, null, titleNames(item), Set.of(), originals.stream().map(Original::notice)
                    .map(source -> NoticeCopies.proof(source, item.saved.due())).filter(Objects::nonNull)
                    .collect(java.util.stream.Collectors.toList()));
            case SCHEDULE -> {
                String name = ScheduleMatch.reviewTitle(item.target.title());
                yield new Facts(item, null, name == null ? Set.of() : Set.of(name), Set.of(), List.of());
            }
        };
    }

    private static Set<String> signupNames(Item item) {
        var names = new HashSet<String>();
        addSignupName(names, item.target.title());
        for (var source : item.originals) {
            String heading = source.body.split("\\R", 2)[0];
            addSignupName(names, heading);
        }
        return names;
    }

    private static Set<String> signupForms(Item item, ZoneId zone) {
        var forms = new HashSet<String>();
        for (var source : item.originals) {
            for (String address : Intake.signupLinks(source.body)) forms.add(GeneralItems.signupKey(address));
            if (source.source == ItemRules.Source.WEB) {
                var page = SignupMatch.stored(source.context, source.body, source.link, item.saved.due(), source.at, zone);
                if (page != null && page.form() != null) forms.add(page.form());
            }
        }
        return forms;
    }

    private static Set<String> titleNames(Item item) {
        String name = compact(item.target.title());
        return name.codePointCount(0, name.length()) < 8 || item.target.title().endsWith("…") ? Set.of() : Set.of(name);
    }

    private static void addSignupName(Set<String> names, String headline) {
        String name = SignupMatch.reviewTitle(headline);
        if (name != null) names.add(compact(name));
    }

    private static String compact(String text) {
        return Intake.normalize(text).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private static Comparison compare(Facts first, Facts other, ZoneId zone) {
        var a = first.item;
        var b = other.item;
        var agreements = EnumSet.noneOf(Reason.class);
        var conflicts = EnumSet.noneOf(Reason.class);
        var differences = EnumSet.noneOf(Reason.class);
        boolean supported = false;
        if (a.target.kind() != b.target.kind()) conflicts.add(Reason.KIND);
        else {
            if (overlap(first.names, other.names)) agreements.add(Reason.TITLE);
            if (Math.abs(a.updated - b.updated) > distance(a.target.kind())) differences.add(Reason.DISTANT);
            supported = switch (a.target.kind()) {
                case HOMEWORK -> homework(first.homework, other.homework, agreements, conflicts, differences);
                case EVENT -> signup(first, other, zone, agreements, conflicts);
                case REFERENCE, OTHER -> notice(first, other, zone, agreements, conflicts);
                case SCHEDULE -> schedule(a, b, zone, agreements, conflicts);
            };
        }
        var aDate = a.sourceDate;
        var bDate = b.sourceDate;
        if (known(aDate) && known(bDate)) {
            if (!aDate.day().equals(bDate.day()) || aDate.time() != null && bDate.time() != null && !aDate.time().equals(bDate.time())) {
                differences.add(Reason.SOURCE_TIME);
            } else if (aDate.equals(bDate)) agreements.add(Reason.SOURCE_TIME_MATCH);
        }
        if (a.correction != null && b.correction != null && !a.correction.equals(b.correction)) differences.add(Reason.CORRECTION);
        if (a.saved.done() != b.saved.done() || a.submitted != b.submitted) differences.add(Reason.COMPLETION);
        if (a.saved.state().status() != b.saved.state().status()) differences.add(Reason.STATUS);
        if (a.reminder != null && b.reminder != null && !a.reminder.equals(b.reminder)) differences.add(Reason.REMINDER);
        if (a.originals.isEmpty() || b.originals.isEmpty()) differences.add(Reason.ORIGINAL_MISSING);
        boolean crossSource = a.originals.stream().anyMatch(left -> b.originals.stream().anyMatch(right -> across(left, right)));
        return new Comparison(a.target, b.target, List.copyOf(agreements), List.copyOf(conflicts), List.copyOf(differences),
                supported && conflicts.isEmpty() && !differences.contains(Reason.ORIGINAL_MISSING), crossSource);
    }

    private static boolean homework(HomeworkMatch.Proof a, HomeworkMatch.Proof b, Set<Reason> agreements,
                                    Set<Reason> conflicts, Set<Reason> differences) {
        if (HomeworkMatch.exactTitle(a, b)) agreements.add(Reason.TITLE);
        if (HomeworkMatch.samePublication(a, b)) agreements.add(Reason.PUBLICATION);
        if (overlap(a.courses(), b.courses())) agreements.add(Reason.COURSE);
        else if (!a.courses().isEmpty() && !b.courses().isEmpty() && a.course() && b.course()) conflicts.add(Reason.COURSE_MISMATCH);
        else differences.add(Reason.COURSE_UNCERTAIN);
        if (HomeworkPatterns.differentSections(a.sections(), b.sections())) conflicts.add(Reason.CLASS_MISMATCH);
        else if (a.sections().isEmpty() != b.sections().isEmpty()) differences.add(Reason.CLASS_UNCERTAIN);
        if (a.signatures().size() > 1 || b.signatures().size() > 1 || a.links().size() > 1 || b.links().size() > 1) {
            conflicts.add(Reason.MULTIPLE_WORKS);
        } else if (overlap(a.signatures(), b.signatures())) agreements.add(Reason.NUMBER);
        else if (!a.signatures().isEmpty() && !b.signatures().isEmpty()) conflicts.add(Reason.NUMBER_MISMATCH);
        if (a.links().size() == 1 && b.links().size() == 1) {
            if (CourseLinks.assignmentMatch(a.links().iterator().next(), b.links().iterator().next()) > 0) agreements.add(Reason.ASSIGNMENT);
            else conflicts.add(Reason.ASSIGNMENT_LINKS);
        }
        if (overlap(a.learned(), b.learned())) agreements.add(Reason.LEARNED_PATTERN);
        return HomeworkMatch.score(a, b) > 0;
    }

    private static boolean signup(Facts first, Facts other, ZoneId zone, Set<Reason> agreements, Set<Reason> conflicts) {
        var forms = first.forms;
        var otherForms = other.forms;
        if (forms.size() > 1 || otherForms.size() > 1) conflicts.add(Reason.MULTIPLE_FORMS);
        else if (overlap(forms, otherForms)) agreements.add(Reason.FORM);
        else if (!forms.isEmpty() && !otherForms.isEmpty()) conflicts.add(Reason.FORM_MISMATCH);
        if (publishedSignup(first.item, other.item, zone) || publishedSignup(other.item, first.item, zone)) return true;
        Long due = first.item.saved.due();
        return agreements.contains(Reason.TITLE) && agreements.contains(Reason.FORM) && due != null && due.equals(other.item.saved.due())
                && first.item.saved.state().status() == GeneralItems.Status.OPEN && other.item.saved.state().status() == GeneralItems.Status.OPEN
                && !first.item.saved.attention() && !other.item.saved.attention();
    }

    private static boolean publishedSignup(Item published, Item forwarded, ZoneId zone) {
        if (published.saved.state().reference().isEmpty() || published.saved.state().status() != GeneralItems.Status.OPEN
                || published.saved.attention() || forwarded.saved.link() != null || forwarded.saved.attention()
                || forwarded.originals.isEmpty() || !GeneralItems.canJoinSignup(forwarded.saved, published.saved.due())) return false;
        for (var source : published.originals) {
            if (source.source != ItemRules.Source.WEB) continue;
            var proof = SignupMatch.stored(source.context, source.body, source.link, published.saved.due(), source.at, zone);
            if (proof != null && proof.form() != null && proof.form().equals(GeneralItems.linkKey(published.saved.link()))
                    && forwarded.originals.stream().allMatch(original -> (original.source == ItemRules.Source.QQ
                            || original.source == ItemRules.Source.WECHAT || original.source == ItemRules.Source.IMPORT)
                            && proof.key().equals(SignupMatch.forwarded(original.body, forwarded.saved.due(), original.link, original.at, zone)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean notice(Facts first, Facts other, ZoneId zone, Set<Reason> agreements, Set<Reason> conflicts) {
        var a = first.item;
        var b = other.item;
        for (var left : first.copies) for (var right : other.copies) {
            if (!left.key().equals(right.key()) || Math.abs(left.observedAt() - right.observedAt()) > NoticeCopies.WINDOW) continue;
            agreements.add(Reason.CONTENT);
            if (!NoticeCopies.near(left, right, zone)) conflicts.add(Reason.RELATIVE_DATE);
        }
        if (a.target.kind() == Intake.Kind.REFERENCE) {
            String document = document(a, zone);
            if (document != null && document.equals(document(b, zone))) agreements.add(Reason.DOCUMENT);
        }
        var aOriginals = a.originals.stream().map(Original::notice).collect(java.util.stream.Collectors.toList());
        var bOriginals = b.originals.stream().map(Original::notice).collect(java.util.stream.Collectors.toList());
        return agreements.contains(Reason.DOCUMENT) || first.copies.stream().anyMatch(copy -> NoticeCopies.matches(copy, b.saved, bOriginals, zone))
                || other.copies.stream().anyMatch(copy -> NoticeCopies.matches(copy, a.saved, aOriginals, zone));
    }

    private static String document(Item item, ZoneId zone) {
        var originals = item.originals.stream().map(source -> new SyncFields.ActionOriginal(source.body, source.link, source.at))
                .collect(java.util.stream.Collectors.toList());
        return SyncFields.confirmedAction(Intake.Kind.REFERENCE, item.saved.link(), originals, zone);
    }

    private static boolean schedule(Item a, Item b, ZoneId zone, Set<Reason> agreements, Set<Reason> conflicts) {
        var first = ScheduleMatch.key(a.target.title(), a.saved.link(), a.saved.due());
        var second = ScheduleMatch.key(b.target.title(), b.saved.link(), b.saved.due());
        if (first != null && first.equals(second)) return true;
        if (!agreements.contains(Reason.TITLE)) return false;
        var aDay = scheduleDay(a, zone);
        var bDay = scheduleDay(b, zone);
        if (aDay != null && bDay != null && !aDay.equals(bDay)) conflicts.add(Reason.OCCURRENCE);
        return false;
    }

    private static java.time.LocalDate scheduleDay(Item item, ZoneId zone) {
        if (item.saved.state().allDay() != null) return item.saved.state().allDay();
        Long time = item.saved.due();
        return time == null ? null : Instant.ofEpochMilli(time).atZone(zone).toLocalDate();
    }

    private static boolean known(HomeworkDates.Date date) { return date != null && !date.approximate(); }

    private static boolean across(Original left, Original right) {
        if (left.source != right.source) return true;
        return switch (left.source) {
            case QQ, WECHAT, WEB, APP -> {
                var first = AgendaSource.receipts(left.provenance, left.at).keySet();
                var second = AgendaSource.receipts(right.provenance, right.at).keySet();
                yield !first.isEmpty() && !second.isEmpty() && !overlap(first, second);
            }
            default -> false;
        };
    }

    private static boolean overlap(Set<String> left, Set<String> right) { return !Collections.disjoint(left, right); }

    private static long distance(Intake.Kind kind) {
        return switch (kind) {
            case HOMEWORK -> HomeworkMatch.TERM_WINDOW;
            case EVENT, SCHEDULE -> SIGNUP_WINDOW;
            default -> NoticeCopies.WINDOW;
        };
    }
}
