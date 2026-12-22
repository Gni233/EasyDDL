package app.easyddl.android;

public final class SummaryAttachmentOwnerCases {
    public static void main(String[] args) {
        var request = SummaryAttachmentOwner.identified(17, "provider:course:work:12");
        var restored = SummaryAttachmentOwner.identified(request.id(), request.assignment());
        check(restored != request && restored.matches(17, "provider:course:work:12", true), "fresh host, same assignment");
        check(!restored.matches(18, "provider:course:work:12", true), "other entry");
        check(!restored.matches(17, "provider:course:work:13", true), "recycled entry ID");
        check(!restored.matches(17, "provider:course:work:12", false), "now submitted or unsupported");
        check(!restored.matches(17, null, true), "current assignment no longer identified");
        check(SummaryAttachmentOwner.identified(17, null) == null, "no proof");
        check(SummaryAttachmentOwner.identified(17, " ") == null, "blank proof");
        check(SummaryAttachmentOwner.identified(-1, "provider:course:work:12") == null, "previous version had no ID");
        System.out.println("SummaryAttachmentOwner: 8 assertions passed");
    }

    private static void check(boolean ok, String scenario) {
        if (!ok) throw new AssertionError(scenario);
    }
}
