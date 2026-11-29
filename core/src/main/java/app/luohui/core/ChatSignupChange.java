package app.luohui.core;

import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** A group notice can revise an existing signup when both its name and form identify it. */
public final class ChatSignupChange {
    private static final Pattern CUTOFF = Pattern.compile("^(?:现)?(?:将)?(?:报名|登记)(?:的)?截止(?:时间|时刻)?\\s*"
            + "(?:延期|延后|调整|变更|改)\\s*(?:至|到|为)\\s*((?:" + HomeworkDates.DATE_EXPRESSION + ")\\s*"
            + Intake.CLOCK_TEXT + ")\\s*(?:止|截止)?[。!！]?$");
    private static final Pattern PREFIX = Pattern.compile("^(?:【(?:报名通知|报名延期通知|活动报名)】|(?:报名通知|报名延期通知)\\s*:)\\s*");
    private static final Pattern SUFFIX = Pattern.compile("\\s*(?:报名(?:截止时间)?(?:延期|延后|调整|变更|改期)(?:通知|公告)?"
            + "|报名(?:通知|公告|已?开放|已?开始)?|开始报名|开放报名)\\s*[。!:！：]?$");
    private static final Pattern GENERIC = Pattern.compile("^(?:本次|本场|此次|本活动|原活动|该活动|同一活动)");
    private static final Pattern NAME_MARKS = Pattern.compile("[\\s《》〈〉「」『』【】“”]+");
    private static final long NOTICE_WINDOW = 30L * 24 * 60 * 60_000;

    public record Original(String body, long received, boolean sameConversation) {}

    public record Proposal(String name, String form, long deadline) {
        /** Null means the evidence did not identify this item. An unchanged outcome retains a matching unverified copy. */
        public GeneralItems.Outcome resolve(GeneralItems.Item item, List<Original> originals, long received, long now, ZoneId zone) {
            if (!form.equals(GeneralItems.signupKey(item.link()))) return null;
            boolean identified = false;
            boolean sameConversation = false;
            for (var original : originals) {
                if (!name.equals(nameOf(original.body)) || !form.equals(formOf(original.body))) continue;
                var parsed = Intake.parse(Intake.Source.IMPORT, "", original.body, original.received, zone, Intake.Kind.EVENT);
                if (parsed == null || parsed.isChange() || !GeneralItems.openingNotice(Intake.normalize(original.body))) continue;
                identified = true;
                if (original.sameConversation && original.received < received
                        && received - original.received <= NOTICE_WINDOW) sameConversation = true;
            }
            if (!identified) return null;
            var state = item.state();
            if (!sameConversation || !state.reference().isEmpty() || !state.publisher().isEmpty()
                    || state.status().sourceClosed() || received <= state.decidedAt() || received > now
                    || (item.due() != null && received - item.due() > NOTICE_WINDOW) || Objects.equals(item.due(), deadline)) {
                return new GeneralItems.Outcome(item, false);
            }
            var changed = new GeneralItems.Item(deadline, item.link(), item.done(), false, item.completedAt(),
                    new GeneralItems.State("", "", received, GeneralItems.Status.RESCHEDULED));
            return new GeneralItems.Outcome(changed, !item.done() && deadline > now);
        }
    }

    private ChatSignupChange() {}

    public static Proposal read(Intake.Candidate notice, String body, long received, ZoneId zone) {
        if (notice.kind() != Intake.Kind.EVENT || !notice.isChange()) return null;
        String name = nameOf(body);
        String form = formOf(body);
        if (name.isEmpty() || form == null || !form.equals(GeneralItems.signupKey(notice.link()))) return null;
        String text = Intake.normalize(FeedReader.withoutLinks(body));
        if (text.contains("?") || !GeneralItems.openingNotice(text)) return null;
        Long deadline = null;
        for (var line : text.split("\\R")) {
            var cutoff = CUTOFF.matcher(line.strip());
            if (!cutoff.matches()) continue;
            if (deadline != null) return null;
            deadline = Intake.deadline(cutoff.group(1), received, zone);
            if (deadline == null || deadline <= received) return null;
        }
        return deadline != null && deadline.equals(notice.due()) ? new Proposal(name, form, deadline) : null;
    }

    private static String nameOf(String body) {
        var first = body.strip().split("\\R", 2)[0];
        var title = SUFFIX.matcher(PREFIX.matcher(Intake.normalize(first)).replaceFirst("")).replaceFirst("").strip();
        if (title.length() > 120 || title.contains("http") || GENERIC.matcher(title).find()) return "";
        title = NAME_MARKS.matcher(title).replaceAll("");
        return title.codePointCount(0, title.length()) < 6 ? "" : title;
    }

    private static String formOf(String body) {
        var forms = Intake.signupLinks(body);
        return forms.size() == 1 ? GeneralItems.signupKey(forms.get(0)) : null;
    }
}
