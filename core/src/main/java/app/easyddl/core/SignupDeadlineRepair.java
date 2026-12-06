package app.easyddl.core;

import java.time.ZoneId;
import java.util.Collection;

public final class SignupDeadlineRepair {
    private SignupDeadlineRepair() {}

    public static boolean eligible(GeneralItems.Item item) {
        var state = item.state();
        return item.due() != null && !item.attention() && state.status() == GeneralItems.Status.OPEN
                && state.decidedAt() > 0 && state.publisher().isEmpty() && state.reference().isEmpty()
                && !state.articleDecision() && state.calendar() == null && state.deadlineDay() == null;
    }

    public static boolean usedWrongField(GeneralItems.Item item, Collection<HomeworkDates.Evidence> originals, ZoneId zone) {
        if (!eligible(item)) return false;
        boolean originalMatches = false;
        for (var original : originals) {
            if (original.source() != ItemRules.Source.QQ && original.source() != ItemRules.Source.WECHAT) return false;
            String plain = Intake.normalize(Intake.withoutLinks(original.body()));
            if (!GeneralItems.openingNotice(plain)) return false;
            var candidate = Intake.parse(Intake.Source.valueOf(original.source().name()), "", original.body(),
                    original.observedAt(), zone, Intake.Kind.EVENT);
            if (candidate.isChange() || candidate.due() != null) return false;
            var cutoff = AnnouncementDetails.chatSignupCutoff(plain, original.observedAt(), zone);
            if (cutoff != null && (cutoff.date() != null || cutoff.conflict())) return false;
            if (original.observedAt() == item.state().decidedAt()
                    && Intake.legacySignupTimeFromOtherField(plain, original.observedAt(), zone, item.due())) originalMatches = true;
        }
        return originalMatches;
    }
}
