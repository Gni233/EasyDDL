package app.luohui.windows;

import app.luohui.core.Intake;
import app.luohui.core.CourseLinks;
import app.luohui.core.DeadlineEdit;
import app.luohui.core.Intake.Kind;
import app.luohui.core.HomeworkPatterns;
import app.luohui.windows.DesktopInbox.Channel;
import app.luohui.windows.DesktopInbox.Evidence;
import app.luohui.windows.DesktopInbox.Item;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class HomeworkMerge {
    private static final String NUMBER = "([0-9一二两三四五六七八九十零〇]{1,5})";
    private static final String PART = "(?:\\(" + NUMBER + "\\))?";
    private static final String WORK = "(?:作业|乍业|亻乍业)";
    private static final Pattern CHAPTER = Pattern.compile("(?:第)?" + NUMBER + "章" + WORK);
    private static final Pattern ORDINAL = Pattern.compile("第" + NUMBER + PART + "(?:次|份)?" + WORK + "|" + WORK + "(?:第)?" + NUMBER + PART + "(?![0-9一二两三四五六七八九十零〇月日点题])");
    private static final Pattern MIDTERM = Pattern.compile("(?:期中|中期)" + WORK);
    private static final Pattern LAB = Pattern.compile("第" + NUMBER + "(?:次)?实验(?:报告)?|实验" + NUMBER + "(?![0-9月日点])");
    private static final Pattern COURSE_TAG = Pattern.compile("【([^】]{2,80})】|《([^》]{2,80})》(?=第|作业|实验)");
    private static final Pattern COURSE_ALIAS = Pattern.compile("\\(([^()]{3,28})\\)");
    private static final Pattern LINKS = Pattern.compile("https://[^\\s<>“”\\\"，。；、！？]+", Pattern.CASE_INSENSITIVE);
    private static final long SAME_TERM = 135L * 24 * DesktopInbox.HOUR;

    private HomeworkMerge() {}

    static boolean official(Item item) { return item.identity() != null && item.identity().contains(":chaoxing:"); }

    static Map<Long, Long> reconcile(List<Item> items, HomeworkPatterns.Rules learned, Map<Long, Long> transfers) {
        var assignments = new ArrayList<Work>();
        var notices = new ArrayList<Work>();
        for (Item item : items) {
            if (!item.sample() && item.kind() == Kind.HOMEWORK) (official(item) ? assignments : notices).add(describe(item, learned));
        }
        var redirects = new HashMap<Long, Long>();
        var updates = new LinkedHashMap<Long, Item>();
        var pending = new ArrayList<Work>();
        for (Work notice : notices) {
            Work anchor = uniqueMatch(notice, assignments, true);
            if (anchor != null) {
                combine(anchor, notice, updates, redirects, true);
                transfers.put(notice.item.id(), anchor.item.id());
            } else if (notice.signatures.size() > 1) {
                var targets = new LinkedHashSet<Work>();
                for (String signature : notice.signatures) {
                    Work single = new Work(notice.item, notice.courses, Set.of(signature), notice.links, Set.of(), notice.sections, "");
                    Work target = uniqueMatch(single, assignments, true);
                    if (target != null) targets.add(target);
                }
                if (targets.isEmpty()) pending.add(notice);
                else for (Work target : targets) combine(target, notice, updates, redirects, false);
            } else pending.add(notice);
        }
        var standing = new ArrayList<Work>();
        // Let direct text determine the remaining card title before older recognition records are attached.
        pending.sort(Comparator.comparing((Work work) -> work.item.evidence().stream().allMatch(Evidence::approximate)));
        for (Work notice : pending) {
            Work anchor = uniqueMatch(notice, standing, false);
            if (anchor == null) standing.add(notice);
            else {
                combine(anchor, notice, updates, redirects, true);
                transfers.put(notice.item.id(), anchor.item.id());
            }
        }
        if (!redirects.isEmpty()) {
            items.removeIf(item -> redirects.containsKey(item.id()));
            items.replaceAll(item -> updates.getOrDefault(item.id(), item));
        }
        return redirects;
    }

    private static Work uniqueMatch(Work notice, List<Work> choices, boolean platform) {
        Work best = null;
        int highest = 0;
        for (Work candidate : choices) {
            int score = score(notice, candidate, platform);
            if (score > highest) { best = candidate; highest = score; }
            else if (score > 0 && score == highest) best = null;
        }
        return best;
    }

    private static int score(Work left, Work right, boolean platform) {
        if (!left.links.isEmpty() && !right.links.isEmpty()) {
            int best = 0;
            for (String link : left.links) {
                int match = 0;
                for (String other : right.links) match = Math.max(match, CourseLinks.assignmentMatch(link, other));
                if (match == 0) return 0;
                best = Math.max(best, match);
            }
            return 100 + best;
        }
        if (HomeworkPatterns.differentSections(left.sections, right.sections)) return 0;
        if (Math.abs(left.item.updated() - right.item.updated()) > SAME_TERM) return 0;
        String title = right.title;
        boolean exactTitle = title.length() >= 5 && title.equals(left.title);
        int course = courseScore(left.courses, right.courses, platform);
        if (course == 0) return 0;
        if (exactTitle) return course + 40;
        if (left.signatures.size() == 1 && intersects(left.signatures, right.signatures)) return course + 25;
        if (left.signatures.size() <= 1 && (left.signatures.isEmpty() || right.signatures.isEmpty()) && intersects(left.learnedKeys, right.learnedKeys)) return course + 15;
        return 0;
    }

    private static int courseScore(Set<String> left, Set<String> right, boolean platform) {
        if (intersects(left, right)) return 20;
        if (platform) for (String alias : right) {
            if (alias.length() < 2 || alias.length() == 2 && !alias.equals("光学") && !alias.equals("高数") && !alias.equals("计组")) continue;
            if (left.stream().anyMatch(context -> context.contains(alias))) return 10;
        }
        return 0;
    }

    private static boolean intersects(Set<String> left, Set<String> right) { return left.stream().anyMatch(right::contains); }

    private static void combine(Work target, Work source, Map<Long, Item> updates, Map<Long, Long> redirects, boolean singleAssignment) {
        Item anchor = updates.getOrDefault(target.item.id(), target.item);
        Item other = source.item;
        var evidence = new LinkedHashMap<String, Evidence>();
        for (Evidence entry : anchor.evidence()) evidence.put(entry.key(), entry);
        for (Evidence entry : other.evidence()) evidence.putIfAbsent(entry.key(), entry);
        var originals = evidence.values().stream().sorted(Comparator.comparingLong(Evidence::time)).toList();
        boolean otherReliable = singleAssignment && other.evidence().stream().anyMatch(entry -> !entry.approximate());
        Long due = anchor.due() == null && otherReliable ? other.due() : anchor.due();
        var local = DeadlineEdit.Saved.newer(anchor.localDeadline(), singleAssignment ? other.localDeadline() : null);
        var correction = DeadlineEdit.corrected(local);
        Long effective = correction == null ? due : correction.exactTime();
        Long reminder = effective != null && effective.equals(other.remindedFor()) && singleAssignment
                ? other.remindedFor() : anchor.remindedFor();
        String link = anchor.link();
        if (singleAssignment && (link == null || !ChaoxingConnect.assignmentLink(link) && ChaoxingConnect.assignmentLink(other.link()))) link = other.link();
        boolean official = official(anchor);
        boolean conflict = !official && otherReliable && anchor.due() != null && other.due() != null && !anchor.due().equals(other.due());
        Long completedAt = anchor.completedAt();
        if (singleAssignment && other.completedAt() != null) {
            completedAt = completedAt == null ? other.completedAt() : Math.min(completedAt, other.completedAt());
        }
        updates.put(anchor.id(), new Item(anchor.id(), anchor.kind(), anchor.title(), anchor.identity(), due, link,
                Math.max(anchor.updated(), other.updated()), anchor.done() || singleAssignment && other.done(), anchor.attention() || conflict,
                anchor.sample(), anchor.amended() || singleAssignment && other.amended(), reminder, originals,
                anchor.workDetail() == null && singleAssignment ? other.workDetail() : anchor.workDetail(), completedAt,
                anchor.submitted() || singleAssignment && other.submitted(), anchor.general(),
                anchor.reminderOverride() != null || !singleAssignment ? anchor.reminderOverride() : other.reminderOverride(), local));
        redirects.putIfAbsent(other.id(), anchor.id());
    }

    private static Work describe(Item item, HomeworkPatterns.Rules learned) {
        boolean platform = official(item);
        var courses = new LinkedHashSet<String>();
        var identities = new LinkedHashSet<String>();
        var links = new LinkedHashSet<String>();
        var sections = new LinkedHashSet<String>();
        var learnedKeys = new LinkedHashSet<>(learned.keys(item.title()));
        addLink(links, item.link());
        Set<String> titleSignatures = signatures(item.title());
        for (Evidence source : item.evidence()) {
            if (platform && source.channel() != Channel.CHAOXING) continue;
            addCourse(courses, source.origin(), platform);
            sections.addAll(HomeworkPatterns.sections(source.origin()));
            var tag = COURSE_TAG.matcher(source.body());
            if (tag.find()) {
                String course = tag.group(1) == null ? tag.group(2) : tag.group(1);
                addCourse(courses, course, platform);
                sections.addAll(HomeworkPatterns.sections(course));
            }
            if (titleSignatures.isEmpty()) identities.addAll(signatures(source.body()));
            if (!platform && !source.approximate()) learnedKeys.addAll(learned.keys(source.body()));
            addLink(links, source.link());
            var candidates = LINKS.matcher(source.body());
            while (candidates.find()) addLink(links, Intake.extractLink(candidates.group()));
        }
        if (!titleSignatures.isEmpty()) identities.addAll(titleSignatures);
        return new Work(item, courses, identities, links, learnedKeys, sections, compact(item.title()));
    }

    private static void addLink(Set<String> links, String link) {
        String key = CourseLinks.assignmentKey(link);
        if (key != null) links.add(key);
    }

    private static void addCourse(Set<String> labels, String context, boolean platform) {
        String normalized = Intake.normalize(context);
        String course = compact(normalized).replace("高等数学", "高数").replace("计算机组成原理", "计组");
        if (course.length() < 2 || course.matches("(?:微信|qq|学习通|手动导入|网页(?:订阅|汇入)|群公告|课程[0-9]+)")) return;
        labels.add(course);
        if (platform) {
            Matcher aliases = COURSE_ALIAS.matcher(normalized);
            while (aliases.find()) {
                String alias = compact(aliases.group(1));
                if (alias.length() >= 3 && !alias.matches("[0-9]+")) labels.add(alias);
            }
        }
    }

    private static Set<String> signatures(String value) {
        var results = new LinkedHashSet<String>();
        String text = Intake.normalize(value).replaceAll("(?U)\\s+", "");
        Matcher chapter = CHAPTER.matcher(text);
        while (chapter.find()) results.add("chapter:" + HomeworkPatterns.ordinal(chapter.group(1)));
        Matcher work = ORDINAL.matcher(text);
        while (work.find()) {
            int index = work.group(1) == null ? 3 : 1;
            String part = work.group(index + 1);
            results.add("work:" + HomeworkPatterns.ordinal(work.group(index)) + (part == null ? "" : "." + HomeworkPatterns.ordinal(part)));
        }
        Matcher lab = LAB.matcher(text);
        while (lab.find()) results.add("lab:" + HomeworkPatterns.ordinal(lab.group(1) == null ? lab.group(2) : lab.group(1)));
        if (MIDTERM.matcher(text).find()) results.add("midterm");
        return results;
    }

    private static String compact(String value) { return Intake.normalize(value).replaceAll("[^\\p{L}\\p{N}]", ""); }

    private record Work(Item item, Set<String> courses, Set<String> signatures, Set<String> links, Set<String> learnedKeys, Set<String> sections, String title) {}
}
