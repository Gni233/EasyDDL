package app.easyddl.core;

import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Identity evidence shared by the Windows and Android homework stores. */
public final class HomeworkMatch {
    public static final long TERM_WINDOW = Duration.ofDays(135).toMillis();
    private static final String NUMBER = "([0-9一二两三四五六七八九十零〇]{1,5})";
    private static final String PART = "(?:\\(" + NUMBER + "\\))?";
    private static final String WORK = "(?:作业|乍业|亻乍业)";
    private static final Pattern CHAPTER = Pattern.compile("(?:第)?" + NUMBER + "章" + WORK);
    private static final Pattern ORDINAL = Pattern.compile("第" + NUMBER + PART + "(?:次|份)?" + WORK + PART + "|" + WORK
            + "(?:第)?" + NUMBER + PART + "(?![0-9一二两三四五六七八九十零〇月日点题])");
    private static final Pattern MIDTERM = Pattern.compile("(?:期中|中期)" + WORK);
    private static final Pattern LAB = Pattern.compile("第" + NUMBER + "(?:次)?实验(?:报告)?|实验" + NUMBER + "(?![0-9月日点])");
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern COURSE_TAG = Pattern.compile("【([^】]{2,80})】|《([^》]{2,80})》(?=\\s*(?:第|作业|实验))");
    private static final Pattern COURSE_ALIAS = Pattern.compile("\\(([^()]{2,28})\\)");
    private static final Pattern GROUP_SUFFIX = Pattern.compile("(?:课程交流群|课程群|班级群|作业群|教学群|交流群|群聊|群)$");
    private static final Pattern GENERIC_COURSE = Pattern.compile("(?:微信|qq|学习通(?:作业页)?|手动导入|网页(?:订阅|汇入)|群公告"
            + "|班级|[a-z0-9一二三四五六七八九甲乙丙丁]+班|课程[0-9]*|课程通知|作业|实验|通知)");
    private static final Pattern GENERIC_TITLE = Pattern.compile("(?:本周|本次|本章|当前|今日|今天|这周|下周|每周)?"
            + "(?:课后|随堂|课程)?(?:作业|练习|习题|实验(?:报告)?|通知)(?:通知|安排|要求|说明|提醒|更新|汇总)?");

    private HomeworkMatch() {}

    public record Original(String context, String body, String link, boolean course, boolean approximate, boolean web) {
        public Original(String context, String body, String link, boolean course, boolean approximate) {
            this(context, body, link, course, approximate, false);
        }
    }

    public record Proof(long updated, boolean course, String title, Set<String> courses, Set<String> sections,
                        Set<String> signatures, Set<String> links, Set<String> learned, Set<String> publications) {
        public Proof singleSignature(String signature) {
            return new Proof(updated, course, "", courses, sections, Set.of(signature), links, Set.of(), Set.of());
        }
    }

    public static Proof describe(String title, String link, long updated, Collection<Original> originals, HomeworkPatterns.Rules rules) {
        boolean official = originals.stream().anyMatch(Original::course);
        boolean hasEnvelope = !official && originals.stream().anyMatch(HomeworkMatch::combinedNotice);
        String key = CourseLinks.assignmentKey(link);
        if (hasEnvelope && (key == null || originals.stream().noneMatch(source -> independentLink(source, key))
                || originals.stream().filter(HomeworkMatch::combinedNotice)
                        .anyMatch(source -> CourseLinks.ambiguousAssignment(key, Intake.assignmentAddresses(source.body()).keySet())))) {
            return new Proof(updated, false, "", Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        }
        var courses = new LinkedHashSet<String>();
        var sections = new LinkedHashSet<String>();
        var links = new LinkedHashSet<String>();
        var learned = new LinkedHashSet<>(rules.keys(title));
        var assignments = new LinkedHashSet<String>();
        var publications = new LinkedHashSet<String>();
        var titleSignatures = signatures(title);
        addLink(links, link);
        for (var source : originals) {
            if (hasEnvelope && combinedNotice(source)) continue;
            String[] lines = source.body().split("[\\r\\n]+", 3);
            if (source.web() && !source.approximate() && lines.length >= 2) {
                String address = SignupMatch.inspected(source.context()) ? lines[1] : source.link();
                String page = CourseLinks.assignmentKey(address) == null ? GeneralItems.linkKey(address) : null;
                String heading = compact(lines[0]);
                if (page != null && heading.length() >= 3 && !GENERIC_TITLE.matcher(heading).matches()) publications.add(page + '\n' + heading);
            }
            // A previously merged chat cannot become the course identity of a platform assignment.
            if (official && !source.course()) continue;
            addCourse(courses, source.context(), official);
            sections.addAll(HomeworkPatterns.sections(source.context()));
            var tagged = COURSE_TAG.matcher(lines[0]);
            while (tagged.find()) {
                String label = tagged.group(1) == null ? tagged.group(2) : tagged.group(1);
                addCourse(courses, label, official);
                sections.addAll(HomeworkPatterns.sections(label));
            }
            if (titleSignatures.isEmpty()) assignments.addAll(signatures(source.body()));
            if (!official && !source.approximate()) learned.addAll(rules.keys(source.body()));
            addLink(links, source.link());
            links.addAll(Intake.assignmentAddresses(source.body()).keySet());
        }
        if (!titleSignatures.isEmpty()) assignments.addAll(titleSignatures);
        String titleKey = compact(Intake.normalize(title).replaceAll("(?:已经|现已|已)?(?:发布|布置)$", ""));
        return new Proof(updated, official, titleKey, Set.copyOf(courses), Set.copyOf(sections), Set.copyOf(assignments),
                Set.copyOf(CourseLinks.distinctAssignments(links)), Set.copyOf(learned), Set.copyOf(publications));
    }

    private static boolean combinedNotice(Original source) {
        return !source.web() && HomeworkNoticeParts.isCombinedNotice(source.body());
    }

    private static boolean independentLink(Original source, String key) {
        if (source.approximate() || combinedNotice(source)) return false;
        var addresses = Intake.assignmentLinks(source.body());
        return addresses.size() == 1 && CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(addresses.get(0))) == 2;
    }

    public static int score(Proof left, Proof right) {
        if (left.links().size() > 1 || right.links().size() > 1) return 0;
        if (!left.links().isEmpty() && !right.links().isEmpty()) {
            int match = CourseLinks.assignmentMatch(left.links().iterator().next(), right.links().iterator().next());
            return match == 0 ? 0 : 100 + match;
        }
        if (Math.abs(left.updated() - right.updated()) > TERM_WINDOW) return 0;
        if (samePublication(left, right)) return 85;
        if (HomeworkPatterns.differentSections(left.sections(), right.sections())
                || left.sections().isEmpty() != right.sections().isEmpty()
                || left.signatures().size() > 1 || right.signatures().size() > 1) return 0;

        if (Collections.disjoint(left.courses(), right.courses())) return 0;
        boolean sameNumber = !Collections.disjoint(left.signatures(), right.signatures());
        if (!sameNumber && !left.signatures().isEmpty() && !right.signatures().isEmpty()) return 0;
        boolean exactTitle = exactTitle(left, right);
        // Changes to a linkless course row may be identified by the unchanged formal title.
        if (left.course() && right.course()) {
            return left.links().isEmpty() && right.links().isEmpty() && exactTitle ? 60 : 0;
        }
        if (exactTitle) return 60;
        if (sameNumber) return 45;
        if ((left.signatures().isEmpty() || right.signatures().isEmpty())
                && !Collections.disjoint(left.learned(), right.learned())) return 35;
        return 0;
    }

    /** Linkless inference must respect an already verified UCAS class. */
    public static boolean verifiedClassAllows(String officialAddress, Set<String> verifiedClasses) {
        if (verifiedClasses.isEmpty() || !CourseLinks.Provider.UCAS.accepts(officialAddress)) return true;
        String target = CourseLinks.assignmentCourseTarget(officialAddress);
        return CourseReview.exactClass(target) && verifiedClasses.equals(Set.of(target));
    }

    public static boolean verifiedClassesAgree(Set<String> left, Set<String> right) {
        return left.isEmpty() || right.isEmpty() || left.size() == 1 && left.equals(right);
    }

    static boolean sameWork(Proof left, Proof right) {
        if (left.signatures().size() > 1 || right.signatures().size() > 1) return false;
        if (!left.signatures().isEmpty() && !right.signatures().isEmpty()) return left.signatures().equals(right.signatures());
        return exactTitle(left, right);
    }

    public static boolean samePublication(Proof left, Proof right) {
        return Math.abs(left.updated() - right.updated()) <= TERM_WINDOW
                && !HomeworkPatterns.differentSections(left.sections(), right.sections())
                && !Collections.disjoint(left.publications(), right.publications());
    }

    public static String articleAddress(String evidence) {
        var lines = evidence.split("[\\r\\n]+", 3);
        return lines.length >= 2 && GeneralItems.linkKey(lines[1]) != null ? lines[1] : null;
    }

    static boolean exactTitle(Proof left, Proof right) {
        return left.title().equals(right.title()) && distinctTitle(left.title());
    }

    private static boolean distinctTitle(String title) {
        return title.length() >= 3 && !GENERIC_TITLE.matcher(title).matches();
    }

    static boolean identifiesWork(Proof proof) {
        return proof.signatures().size() == 1 || proof.signatures().isEmpty() && distinctTitle(proof.title());
    }

    private static void addLink(Set<String> links, String address) {
        String key = CourseLinks.assignmentKey(address);
        if (key != null) links.add(key);
    }

    private static void addCourse(Set<String> courses, String context, boolean official) {
        String normalized = Intake.normalize(context);
        String label = courseLabel(normalized, official);
        if (label.length() < 2 || GENERIC_COURSE.matcher(label).matches()) return;
        courses.add(label);
        if (official) {
            var aliases = COURSE_ALIAS.matcher(normalized);
            while (aliases.find()) {
                String alias = courseLabel(aliases.group(1), true);
                if (alias.length() >= 2 && !alias.matches("[0-9]+") && !GENERIC_COURSE.matcher(alias).matches()) courses.add(alias);
            }
        }
    }

    private static String courseLabel(String value, boolean official) {
        String label = compact(value).replace("高等数学", "高数").replace("计算机组成原理", "计组");
        return official ? label : GROUP_SUFFIX.matcher(label).replaceFirst("");
    }

    static Set<String> signatures(String value) {
        var results = new LinkedHashSet<String>();
        String text = SPACE.matcher(Intake.normalize(value)).replaceAll("");
        var chapter = CHAPTER.matcher(text);
        while (chapter.find()) results.add("chapter:" + HomeworkPatterns.ordinal(chapter.group(1)));
        var work = ORDINAL.matcher(text);
        while (work.find()) {
            boolean prefix = work.group(1) != null;
            String base = "work:" + HomeworkPatterns.ordinal(work.group(prefix ? 1 : 4));
            String firstPart = work.group(prefix ? 2 : 5);
            String lastPart = prefix ? work.group(3) : null;
            String part = firstPart == null ? lastPart : firstPart;
            results.add(base + (part == null ? "" : "." + HomeworkPatterns.ordinal(part)));
            if (firstPart != null && lastPart != null) results.add(base + "." + HomeworkPatterns.ordinal(lastPart));
        }
        var lab = LAB.matcher(text);
        while (lab.find()) results.add("lab:" + HomeworkPatterns.ordinal(lab.group(1) == null ? lab.group(2) : lab.group(1)));
        if (MIDTERM.matcher(text).find()) results.add("midterm");
        return results;
    }

    private static String compact(String value) {
        return Intake.normalize(value).replaceAll("[^\\p{L}\\p{N}]", "");
    }
}
