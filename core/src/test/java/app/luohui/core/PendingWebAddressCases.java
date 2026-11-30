package app.luohui.core;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

public final class PendingWebAddressCases {
    private static final String PRIOR = "https://previous.example.test/agenda.rss";
    private static final String NEW = "https://program.example.test/feed?key=MiXed+token";
    private static final Intake.Scope REGISTRATION = new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of("讲座"));
    private static final Intake.Scope MANUALS = new Intake.Scope(EnumSet.of(Intake.Kind.REFERENCE), List.of("手册"));

    public static void main(String[] args) throws Exception {
        var rule = new Intake.Rule(EnumSet.of(Intake.Source.IMPORT), EnumSet.of(Intake.Kind.SCHEDULE), 24, false, List.of());
        var before = new InstructionPlan.Snapshot(rule, List.of(PRIOR), List.of(), ItemRules.empty(), InstructionMemory.empty());
        require(InstructionPlan.local("网页地址是：" + NEW, before).prepare().feeds().equals(List.of(PRIOR, NEW)),
                "a supplied address without pending requests still works as ordinary intake");
        var seed = InstructionPlan.local("再收一个新网页的报名，关键词是讲座", before);
        var waiting = snapshotAfter(seed);
        require(waiting.pendingWebAddresses().get(0).scope().equals(REGISTRATION) && waiting.intake().equals(rule)
                && waiting.feeds().equals(List.of(PRIOR)) && !seed.prepare().connections().web(), "old site unaffected by deferred scope");
        require(PendingWebAddress.decode(PendingWebAddress.encode(waiting.pendingWebAddresses())).equals(waiting.pendingWebAddresses()),
                "stored scope and identity round trip");
        String legacy = ModelRules.scopeObject(REGISTRATION).toString();
        require(PendingWebAddress.decode(legacy).size() == 1 && PendingWebAddress.decode(legacy).get(0).scope().equals(REGISTRATION)
                && PendingWebAddress.decode(legacy).equals(PendingWebAddress.decode(legacy)), "older single-scope state migrates with a stable identity");
        var joined = InstructionPlan.local("再收 QQ 群「项目讨论」的会议和一个新网页的报名，关键词是讲座，同时接入日历", before);
        var coordinated = snapshotAfter(joined);
        require(coordinated.pendingWebAddresses().get(0).scope().equals(REGISTRATION) && coordinated.calendarAddressPending()
                && coordinated.intake().chatRoutes(Intake.Source.QQ, "项目讨论").size() == 1, "available routes and both address requests are independent");

        var extended = snapshotAfter(InstructionPlan.local("接入另一个新网页的资料，关键词是手册", waiting));
        require(extended.pendingWebAddresses().get(0).equals(waiting.pendingWebAddresses().get(0))
                && extended.pendingWebAddresses().get(1).scope().equals(MANUALS), "a later request keeps the original identity and scope");
        var simultaneous = snapshotAfter(InstructionPlan.local("再收一个新网页的报名，关键词是讲座，另一个新网页的资料，关键词是手册", before));
        require(simultaneous.pendingWebAddresses().stream().map(PendingWebAddress.Entry::scope).toList().equals(List.of(REGISTRATION, MANUALS)),
                "one sentence can create two independently filtered requests");
        var sharedVerb = snapshotAfter(InstructionPlan.local("再收一个新网页的报名和另一个新网页的报名", before));
        require(sharedVerb.pendingWebAddresses().size() == 2
                && !sharedVerb.pendingWebAddresses().get(0).id().equals(sharedVerb.pendingWebAddresses().get(1).id()),
                "two sites with the same filter still have distinct identities");
        try {
            InstructionPlan.model("fixture", "刚才那个网页的地址是：" + NEW, simultaneous, request -> {
                throw new AssertionError("an ambiguous address must stay local");
            });
            throw new AssertionError("an unspecified address must not choose a pending site silently");
        } catch (IllegalArgumentException expected) { require(expected.getMessage().contains("多个"), "ambiguous instructions get precise help"); }
        var second = snapshotAfter(InstructionPlan.local("第 ２ 个网页的地址是：" + NEW, simultaneous));
        require(second.pendingWebAddresses().equals(List.of(simultaneous.pendingWebAddresses().get(0)))
                && second.intake().webScopes().get(NEW).equals(MANUALS), "the numbered follow-up consumes exactly its target");
        var removedSecond = snapshotAfter(InstructionPlan.local("取消第二个待接入的网页", simultaneous));
        require(removedSecond.pendingWebAddresses().equals(second.pendingWebAddresses()) && removedSecond.feeds().equals(before.feeds()),
                "a numbered cancellation keeps the other pending entry");
        try {
            InstructionPlan.resumeWebAddress(NEW, removedSecond, simultaneous.pendingWebAddresses().get(1));
            throw new AssertionError("an obsolete entry cannot attach to the remaining slot");
        } catch (IllegalArgumentException expected) { require(expected.getMessage().contains("改变"), "stale selection is detected"); }

        var supplied = InstructionPlan.model("fixture", "刚才那个网页的地址是：" + NEW, coordinated, request -> {
            throw new AssertionError("a submitted address is resolved locally");
        });
        var connected = snapshotAfter(supplied);
        require(connected.feeds().equals(List.of(PRIOR, NEW)) && connected.intake().webScopes().get(NEW).equals(REGISTRATION)
                && connected.intake().forWeb(PRIOR).equals(coordinated.intake().forWeb(PRIOR))
                && connected.pendingWebAddresses().isEmpty() && connected.calendarAddressPending(), "only the specified address adopts the stored scope");
        require(!connected.memory().encoded().contains("MiXed+token") && RememberedWebsite.resolve(connected).address().equals(NEW),
                "reference memory points locally to the new source without storing its address parameter");
        for (String invalid : List.of("", "http://program.example.test/feed", PRIOR)) {
            try {
                InstructionPlan.resumeWebAddress(invalid, coordinated);
                throw new AssertionError("invalid or conflicting address should be refused");
            } catch (IllegalArgumentException expected) { require(!expected.getMessage().isBlank(), "invalid input gets feedback"); }
        }
        var cancelled = snapshotAfter(InstructionPlan.local(PendingWebAddress.CANCEL, coordinated));
        require(cancelled.pendingWebAddresses().isEmpty() && cancelled.calendarAddressPending() && cancelled.intake().equals(coordinated.intake())
                && cancelled.feeds().equals(coordinated.feeds()), "cancel only affects the website still waiting for an address");
        var paused = new InstructionPlan.Snapshot(new Intake.Rule(EnumSet.noneOf(Intake.Source.class), EnumSet.noneOf(Intake.Kind.class),
                24, false, List.of()), List.of(PRIOR), List.of(), before.items(), before.memory(), false, waiting.pendingWebAddresses());
        require(snapshotAfter(InstructionPlan.resumeWebAddress(NEW, paused)).intake().activeWebFeeds(List.of(PRIOR, NEW)).isEmpty(),
                "binding an address preserves the previously paused set of webpages");
        var empty = new InstructionPlan.Snapshot(paused.intake(), List.of(), List.of(), before.items(), before.memory(), false, waiting.pendingWebAddresses());
        require(snapshotAfter(InstructionPlan.resumeWebAddress(NEW, empty)).intake().activeWebFeeds(List.of(NEW)).equals(List.of(NEW)),
                "binding the first confirmed website starts intake");
        var global = InstructionPlan.local("所有网页只汇入报名", before);
        require(global.pendingWebAddressesAfter().isEmpty() && global.prepare().rule().forWeb(PRIOR).kinds().equals(Set.of(Intake.Kind.EVENT)),
                "an explicit edit for all websites still updates the existing scope");
        var custom = InstructionPlan.model("fixture", "再汇入一个新网页的设备借用通知", before, request -> {
            require(request.toString().contains("设备借用"), "model sees only the desired type and filters");
            return "{\"kinds\":[\"OTHER\"],\"keywords\":[],\"topicKeywords\":[\"设备借用\"]}";
        });
        require(custom.pendingWebAddressesAfter().get(0).scope().topicKeywords().equals(List.of("设备借用")) && custom.prepare().rule().equals(rule),
                "model-created topic scope applies only after attaching the missing address");
        System.out.println("PendingWebAddressCases passed");
    }

    private static InstructionPlan.Snapshot snapshotAfter(InstructionPlan plan) {
        var result = plan.prepare();
        return new InstructionPlan.Snapshot(result.rule(), result.feeds(), result.pending(), plan.before().items(), plan.remember(result),
                plan.calendarAddressPendingAfter(), plan.pendingWebAddressesAfter());
    }

    private static void require(boolean pass, String problem) { if (!pass) throw new AssertionError(problem); }
}
