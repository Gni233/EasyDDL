package app.easyddl.core;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import app.easyddl.core.Intake.Kind;

/** Separates a structured chat notice only when the sections can stand on their own. */
public final class ChatNoticeParts {
    private static final Pattern HEADING = Pattern.compile("(?m)^\\h*(?:[0-9０-９一二三四五六七八九十]{1,3}[.．、）)]\\h*)?"
            + "(?<label>活动报名|报名通知|报名|会议安排|会议|日程安排|日程|资料下载|资料|材料下载|附件)"
            + "\\h*[：:｜|]\\h*(?=\\S)");
    private static final Pattern INTRO = Pattern.compile("(?:【[^】\\r\\n]{2,40}】)?\\s*"
            + "(?:(?:本周|近期|今日|本次|活动)?(?:安排|通知|事项|事项汇总)(?:如下)?[：:]?)?\\s*");
    private static final Pattern PUBLISHED = Pattern.compile("(?m)^\\h*(?:原文)?发布(?:日期|时间)\\h*[:：]\\h*(?:"
            + HomeworkDates.DATE_EXPRESSION + ")(?:\\h+" + Intake.CLOCK_TEXT + ")?\\h*$");
    private static final Pattern UNCLEAR = Pattern.compile("[?？]|暂定|待定|预计|拟于|改期|延期|推迟|顺延|改到|改为"
            + "|或(?:者)?\\h*(?:" + HomeworkDates.DATE_EXPRESSION + ")"
            + "|以上(?:各|两|多|所有|全部)?(?:项|条|活动|安排)|(?:所有|各项)(?:活动|事项).{0,8}(?:统一|都|共用)");
    private static final Pattern NAMED = Pattern.compile("[\\p{L}\\p{N}].*[\\p{L}\\p{N}]");

    private ChatNoticeParts() {}

    public record Part(String body, Kind kind) {}

    /** An empty result asks the caller to use its usual single-message interpretation. */
    public static List<Part> split(Intake.Source source, String origin, String body, long time, ZoneId zone) {
        if (!ChatGroups.supports(source) || body == null || body.length() > IntakeProbe.MAX_BODY || time <= 0) return List.of();
        var homework = HomeworkNoticeParts.split(source, origin, body, time, zone);
        if (!homework.isEmpty()) return Collections.unmodifiableList(homework.stream().map(part -> new Part(part, Kind.HOMEWORK))
                .collect(Collectors.toList()));

        var headings = HEADING.matcher(body);
        if (!headings.find() || !INTRO.matcher(PUBLISHED.matcher(body.substring(0, headings.start())).replaceAll("").strip()).matches()) return List.of();
        String plain = Intake.withoutLinks(body);
        if (UNCLEAR.matcher(plain).find() || !GeneralItems.openingNotice(plain)) return List.of();

        var parts = new ArrayList<Part>();
        var actions = new HashMap<String, Kind>();
        var subjects = new HashSet<String>();
        boolean more;
        do {
            Kind kind = kind(headings.group("label"));
            int label = headings.start("label");
            int content = headings.end();
            more = headings.find();
            int end = more ? headings.start() : body.length();
            String part = body.substring(content, end).strip();
            if (!NAMED.matcher(Intake.withoutLinks(part.split("\\R", 2)[0])).find()) return List.of();
            var candidate = Intake.parse(source, origin, part, time, zone, null);
            if (candidate == null || candidate.kind() != kind) {
                part = body.substring(label, end).strip();
                candidate = Intake.parse(source, origin, part, time, zone, null);
            }
            if (candidate == null || candidate.kind() != kind || candidate.isChange()) return List.of();
            String action = GeneralItems.linkKey(candidate.link());
            Kind previous = action == null ? null : actions.putIfAbsent(action, kind);
            if (!Intake.onlyActionLink(part, action) || previous != null && (kind != Kind.SCHEDULE || previous != Kind.SCHEDULE)
                    || !subjects.add(kind.name() + '\n' + Intake.normalize(candidate.title()) + '\n' + candidate.due())
                    || !supported(part, candidate, action, time, zone)) return List.of();
            parts.add(new Part(part, kind));
        } while (more);
        return parts.size() > 1 ? List.copyOf(parts) : List.of();
    }

    private static Kind kind(String label) {
        return switch (label) {
            case "活动报名", "报名通知", "报名" -> Kind.EVENT;
            case "会议安排", "会议", "日程安排", "日程" -> Kind.SCHEDULE;
            default -> Kind.REFERENCE;
        };
    }

    private static boolean supported(String body, Intake.Candidate candidate, String action, long time, ZoneId zone) {
        return switch (candidate.kind()) {
            case EVENT -> {
                var links = Intake.signupLinks(body);
                yield action != null && links.size() == 1 && action.equals(GeneralItems.linkKey(links.get(0)))
                        && (candidate.due() != null && candidate.due().equals(AnnouncementDetails.labelledSignupCutoff(body, time, zone))
                        || candidate.due() == null && AnnouncementDetails.chatSignupCutoff(Intake.withoutLinks(body), time, zone) == null
                        && HomeworkTiming.hasSignupField(body));
            }
            case SCHEDULE -> candidate.due() != null;
            case REFERENCE -> action != null && CourseLinks.assignmentKey(candidate.link()) == null;
            default -> false;
        };
    }
}
