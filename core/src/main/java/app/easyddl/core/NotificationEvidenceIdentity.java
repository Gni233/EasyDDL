package app.easyddl.core;

/** Message occurrence identity is separate from the identity of a merged agenda item. */
public final class NotificationEvidenceIdentity {
    private NotificationEvidenceIdentity() {}

    public record Prior(long timestamp, String provenance) {}

    public record Keys(String legacy, String primary, String weak, String conversation, String group, long timestamp, boolean trustedTime) {
        /** Reuse an old daily proof only where the same conversation is confirmed.
         * A trusted message timestamp must also agree, or it is another occurrence.
         */
        public String select(boolean primaryExists, Prior weakEvidence, Prior legacyEvidence) {
            if (conversation.isEmpty() || primaryExists) return primary;
            if (trustedTime && proves(weakEvidence)) return weak;
            if (proves(legacyEvidence)) return legacy;
            return primary;
        }

        private boolean proves(Prior prior) {
            if (prior == null || trustedTime && prior.timestamp != timestamp) return false;
            var receipts = AgendaSource.receipts(prior.provenance, prior.timestamp);
            // Legacy daily fingerprints may have accumulated another same-name conversation.
            // Current group + current conversation (or conversation alone) are the only
            // receipts we can prove here. Preserve ambiguous legacy evidence without rebinding it.
            return receipts.containsKey(conversation)
                    && receipts.keySet().stream().allMatch(key -> key.equals(conversation) || key.equals(group));
        }
    }

    /** The conversation is a verified AgendaSource.conversationKey. A notification's
     * post time is not the original message time: weak input retains daily dedup.
     */
    public static Keys keys(String legacy, String conversation, String group, String day, String body, long timestamp, boolean trustedTime) {
        if (conversation.isEmpty()) return new Keys(legacy, legacy, legacy, "", group, timestamp, false);
        String weak = CourseProgress.hash("live:chat-day-v2\n" + conversation + "\n" + day + "\n" + body);
        boolean exact = trustedTime && timestamp > 0;
        String primary = exact ? CourseProgress.hash("live:chat-message-v2\n" + conversation + "\n" + timestamp + "\n" + body) : weak;
        return new Keys(legacy, primary, weak, conversation, group, timestamp, exact);
    }
}
