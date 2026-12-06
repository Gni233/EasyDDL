package app.easyddl.core;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Finds independently identified assignments in a single chat notice. */
public final class HomeworkNoticeParts {
    private static final String NUMBER = "[0-9０-９一二两三四五六七八九十零〇]{1,4}";
    private static final String LABEL = "(?:第" + NUMBER + "(?:次|份)?作业|作业\\h*" + NUMBER
            + "|第" + NUMBER + "(?:次)?实验报告|实验\\h*" + NUMBER + "报告|期中作业)";
    private static final Pattern HEADING = Pattern.compile("(?m)(?:^|(?<=[；;]))\\h*"
            + "(?:" + NUMBER + "[.．、）)]\\h*)?(?<label>" + LABEL + ")(?=[：:，,。；;、\\s]|$)");
    private static final Pattern INTRO = Pattern.compile("(?s)(【[^】\\r\\n]{2,40}】)?\\s*"
            + "(?:(?:本周|本次|课程)?(?:作业|实验报告)(?:安排|如下|布置|通知){0,3}[：:]?)?\\s*");
    private static final Pattern SHARED_SCOPE = Pattern.compile("以上(?:两|多|各|所有|全部)?(?:项|份|次)?(?:作业|报告|任务)"
            + "|(?:两项|所有|全部|各项)(?:作业|报告)(?:均|都|统一|共用)");

    private HomeworkNoticeParts() {}

    /** An empty result leaves the original notice on its usual capture path. */
    public static List<String> split(Intake.Source source, String origin, String body, long time, ZoneId zone) {
        if (!ChatGroups.supports(source) || body == null || body.length() > 12_000 || time <= 0) return List.of();
        var headings = HEADING.matcher(body);
        if (!headings.find()) return List.of();
        var intro = INTRO.matcher(body.substring(0, headings.start()).strip());
        if (!intro.matches()) return List.of();
        String plain = Intake.withoutLinks(body);
        if (HomeworkPatterns.question(plain) || HomeworkDates.revisionCue(Intake.normalize(plain))
                || SHARED_SCOPE.matcher(plain).find()) return List.of();
        String context = intro.group(1);
        if (context == null || context.matches("【(?:群公告|课程通知|作业(?:安排|通知)?|通知|公告)】")) context = "";
        var signatures = new HashSet<String>();
        var links = new HashSet<String>();
        var parts = new ArrayList<String>();
        boolean more;
        do {
            int start = headings.start("label");
            var signature = HomeworkMatch.signatures(headings.group("label"));
            more = headings.find();
            int end = more ? headings.start() : body.length();
            String part = context + body.substring(start, end).strip().replaceFirst("[；;]$", "");
            var assignments = Intake.assignmentLinks(part);
            if (signature.size() != 1 || !signatures.add(signature.iterator().next())
                    || !signature.equals(HomeworkMatch.signatures(Intake.withoutLinks(part)))
                    || assignments.size() > 1) return List.of();
            String assignment = assignments.isEmpty() ? null : CourseLinks.assignmentKey(assignments.get(0));
            if (assignment != null && (CourseLinks.matchesAssignment(assignment, links) || !links.add(assignment))) return List.of();
            var evidence = new HomeworkDates.Evidence(part, time, ItemRules.Source.valueOf(source.name()));
            var date = HomeworkDates.resolve(List.of(evidence), null, time, zone, List.of());
            var candidate = Intake.parse(source, origin, part, time, zone, null);
            if (candidate == null || candidate.kind() != Intake.Kind.HOMEWORK) return List.of();
            if (date == null && !CourseLinks.assignedWorkIdentity(assignment)
                    || candidate.due() != null && (date == null || !candidate.due().equals(date.exactTime()))) return List.of();
            parts.add(part);
        } while (more);
        return parts.size() > 1 ? List.copyOf(parts) : List.of();
    }

    /** Whether every parsed section has its own complete assignment address. */
    public static boolean allLinked(List<ChatNoticeParts.Part> parts) {
        if (parts.size() < 2) return false;
        var identities = new HashSet<String>();
        for (var part : parts) {
            if (part.kind() != Intake.Kind.HOMEWORK) return false;
            var addresses = Intake.assignmentLinks(part.body());
            if (addresses.size() != 1) return false;
            String key = CourseLinks.assignmentKey(addresses.get(0));
            if (!CourseLinks.assignedWorkIdentity(key) || CourseLinks.matchesAssignment(key, identities)) return false;
            identities.add(key);
        }
        return true;
    }

    /** An unsplit notice cannot establish the identity or deadline of an individual assignment. */
    public static boolean isCombinedNotice(String body) {
        return hasDistinctHeadings(body) || body != null && Intake.assignmentLinks(body).size() > 1;
    }

    /** A legacy envelope may describe several tasks without enough detail to split them. */
    public static boolean hasDistinctHeadings(String body) {
        if (body == null || body.length() > IntakeProbe.MAX_BODY) return false;
        var headings = HEADING.matcher(body);
        var found = new HashSet<String>();
        while (headings.find()) {
            var signature = HomeworkMatch.signatures(headings.group("label"));
            if (signature.size() == 1) found.add(signature.iterator().next());
            if (found.size() > 1) return true;
        }
        return false;
    }
}
