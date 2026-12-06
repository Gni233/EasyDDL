package app.easyddl.core;

import java.util.Objects;

public record FollowedTopic(String reference, String page) {
    public static FollowedTopic of(GeneralItems.Feed preview, String address) {
        String page = GeneralItems.linkKey(address);
        return preview == null || preview.reference().isEmpty() || page == null ? null : new FollowedTopic(preview.reference(), page);
    }

    public static FollowedTopic fromArticle(GeneralItems.State state, String address, Intake.Rule rule, String sourceKey,
                                           String origin, String body, String evidenceLink, long time, String provenance) {
        if (state.reference().isEmpty() || sourceKey.isEmpty() || !SignupMatch.inspected(origin)
                || !AgendaSource.receipts(provenance, time).containsKey(sourceKey)
                || !rule.acceptsTopic(Intake.Source.IMPORT, origin, body)) return null;
        String page = GeneralItems.linkKey(address);
        return page != null && page.equals(GeneralItems.linkKey(evidenceLink)) ? new FollowedTopic(state.reference(), page) : null;
    }

    public static boolean mayContinue(Intake.Rule rule, String origin, String body) {
        return rule.admission(Intake.Source.IMPORT, Intake.Kind.OTHER, origin, body, "").exclusion() == Intake.Exclusion.TOPIC;
    }

    public boolean identifies(GeneralItems.State state, String address) {
        return reference.equals(state.reference()) && Objects.equals(page, GeneralItems.linkKey(address));
    }
}
