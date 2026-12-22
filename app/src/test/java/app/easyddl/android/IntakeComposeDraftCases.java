package app.easyddl.android;

public final class IntakeComposeDraftCases {
    public static void main(String[] args) {
        var store = new FakeStorage();
        var first = store.open();
        need(first.restore("example").equals("example"));
        need(store.writes == 0); // Cold opens do not persist suggested starter text.
        first.edited("  synthetic text\nsecond line  ");
        first.edited("  synthetic text\nsecond line  ");
        need(store.writes == 1);
        need(store.open().restore("different example").equals("  synthetic text\nsecond line  "));
        store.open().discard(); // Also the accepted-send and New Conversation path.
        need(store.open().restore("example").isEmpty());
        need(store.writes == 2);
        store.open().edited("new draft");
        store.open().edited(""); // Explicit deletion does not revive the default example.
        need(store.open().restore("example").isEmpty());
        need(store.writes == 4);
        need(store.open().recoverPreview("old bundle input", "stale submitted A").isEmpty());
        store.open().edited("edited B");
        need(store.open().recoverPreview("old bundle input", "stale submitted A").equals("edited B"));
        var legacy = new FakeStorage();
        need(legacy.open().recoverPreview("", "old submitted A").equals("old submitted A"));
        need(legacy.open().recoverPreview("visible older draft", "old submitted A").equals("visible older draft"));
        need(legacy.writes == 0);
        Object oldA = new Object(), newB = new Object();
        need(IntakeComposeDraft.canApplyPreview(oldA, oldA, "draft A", "draft A"));
        need(!IntakeComposeDraft.canApplyPreview(oldA, oldA, "edited B", "draft A"));
        need(!IntakeComposeDraft.canApplyPreview(newB, oldA, "draft A", "draft A"));
        need(!IntakeComposeDraft.canApplyPreview(null, oldA, "draft A", "draft A"));
        System.out.println("PASS local compose draft: reopen, explicit clear, legacy restore, stale preview rejection");
    }

    private static final class FakeStorage {
        String value;
        int writes;
        IntakeComposeDraft open() {
            return new IntakeComposeDraft(() -> value, updated -> { value = updated; writes++; });
        }
    }

    private static void need(boolean condition) {
        if (!condition) throw new AssertionError("intake draft regression");
    }
}
