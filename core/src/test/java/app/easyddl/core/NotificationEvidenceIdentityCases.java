package app.easyddl.core;

public final class NotificationEvidenceIdentityCases {
    public static void main(String[] args) {
        String body = "实验报告请于今晚提交。", day = "2026-12-29";
        String old = CourseProgress.hash("live:QQ\n同名实验群\n" + day + "\n" + body);
        String group = AgendaSource.groupKey(Intake.Source.QQ, "同名实验群");
        String a = AgendaSource.conversationKey(Intake.Source.QQ, "conversation-A");
        String b = AgendaSource.conversationKey(Intake.Source.QQ, "conversation-B");
        long morning = 1_798_504_400_000L, afternoon = morning + 7 * 3_600_000L;
        var first = NotificationEvidenceIdentity.keys(old, a, group, day, body, morning, true);
        var otherGroup = NotificationEvidenceIdentity.keys(old, b, group, day, body, morning, true);
        var otherTime = NotificationEvidenceIdentity.keys(old, a, group, day, body, afternoon, true);
        assertDifferent(first.primary(), otherGroup.primary(), "different proven conversations");
        assertDifferent(first.primary(), otherTime.primary(), "different proven original message times");
        assertSame(first.primary(), NotificationEvidenceIdentity.keys(old, a, group, day, body, morning, true).primary(), "same original repost");
        assertSame(first.primary(), NotificationEvidenceIdentity.keys("changed-title-key", a, group, day, body, morning, true).primary(), "title change with stable conversation");
        var weakFirst = NotificationEvidenceIdentity.keys(old, a, group, day, body, morning, false);
        var weakLater = NotificationEvidenceIdentity.keys(old, a, group, day, body, afternoon, false);
        assertSame(weakFirst.primary(), weakLater.primary(), "weak post time must retain daily dedup");
        assertDifferent(weakFirst.primary(), NotificationEvidenceIdentity.keys(old, b, group, day, body, morning, false).primary(), "weak distinct conversation");
        assertSame(old, NotificationEvidenceIdentity.keys(old, "", group, day, body, morning, true).primary(), "unknown conversation preserves legacy key");

        String provenanceA = AgendaSource.withReceipt(AgendaSource.withReceipt("", morning, group, morning), morning, a, morning);
        var provenA = new NotificationEvidenceIdentity.Prior(morning, provenanceA);
        assertSame(old, first.select(false, null, provenA), "legacy same conversation and true timestamp");
        assertSame(otherGroup.primary(), otherGroup.select(false, null, provenA), "legacy same title is not same conversation");
        assertSame(otherTime.primary(), otherTime.select(false, null, provenA), "legacy same conversation must not swallow another true time");
        assertSame(old, weakLater.select(false, null, provenA), "legacy weak same-day replay");
        assertSame(first.weak(), first.select(false, provenA, null), "confirmed weak proof exactly matches rich prior timestamp");
        assertSame(otherTime.primary(), otherTime.select(false, provenA, null), "rich proof not swallowed by weak different timestamp");
        assertSame(first.primary(), first.select(true, provenA, provenA), "already written primary wins");
        var titleOnly = new NotificationEvidenceIdentity.Prior(morning, AgendaSource.withReceipt("", morning, group, morning));
        assertSame(first.primary(), first.select(false, null, titleOnly), "group title alone is not proof");
        var polluted = new NotificationEvidenceIdentity.Prior(morning, AgendaSource.withReceipt(provenanceA, morning, b, morning));
        assertSame(first.primary(), first.select(false, null, polluted), "legacy A+B row cannot be adopted by A");
        assertSame(otherGroup.primary(), otherGroup.select(false, null, polluted), "legacy A+B row cannot be adopted by B");
        assertSame(first.primary(), first.select(false, polluted, null), "polluted old weak evidence cannot be promoted");
        assertSame(weakLater.primary(), weakLater.select(false, null, polluted), "weak replay also rejects a polluted row");
        var unknown = new NotificationEvidenceIdentity.Prior(morning,
                AgendaSource.withReceipt(provenanceA, morning, CourseProgress.hash("unknown-proof"), morning));
        assertSame(first.primary(), first.select(false, null, unknown), "an unrecognized receipt prevents adoption");
        String priorGroup = AgendaSource.groupKey(Intake.Source.QQ, "旧标题");
        var oldTitle = new NotificationEvidenceIdentity.Prior(morning,
                AgendaSource.withReceipt(AgendaSource.withReceipt("", morning, priorGroup, morning), morning, a, morning));
        assertSame(first.primary(), first.select(false, null, oldTitle), "legacy title change is not a guess");

    }

    private static void assertSame(String a, String b, String reason) {
        if (!a.equals(b)) throw new AssertionError(reason);
    }
    private static void assertDifferent(String a, String b, String reason) {
        if (a.equals(b)) throw new AssertionError(reason);
    }
}
