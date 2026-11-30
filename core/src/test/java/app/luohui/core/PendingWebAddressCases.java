package app.luohui.core;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

public final class PendingWebAddressCases {
    private static final String PRIOR = "https://previous.example.test/agenda.rss";
    private static final String NEW = "https://program.example.test/feed?key=MiXed+token";
    private static final Intake.Scope REGISTRATION = new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of("讲座"));

    public static void main(String[] args) throws Exception {
        var rule = new Intake.Rule(EnumSet.of(Intake.Source.IMPORT), EnumSet.of(Intake.Kind.SCHEDULE), 24, false, List.of());
        var before = new InstructionPlan.Snapshot(rule, List.of(PRIOR), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var seed = InstructionPlan.local("再收一个新网页的报名，关键词是讲座", before);
        var waiting = snapshotAfter(seed);
        require(waiting.pendingWebAddress().equals(REGISTRATION) && waiting.intake().equals(rule)
                && waiting.feeds().equals(List.of(PRIOR)) && !seed.prepare().connections().web(), "old site unaffected by deferred scope");
        require(PendingWebAddress.decode(PendingWebAddress.encode(waiting.pendingWebAddress())).equals(REGISTRATION), "stored scope round trips");
        var joined = InstructionPlan.local("再收 QQ 群「项目讨论」的会议和一个新网页的报名，关键词是讲座，同时接入日历", before);
        var coordinated = snapshotAfter(joined);
        require(coordinated.pendingWebAddress().equals(REGISTRATION) && coordinated.calendarAddressPending()
                && coordinated.intake().chatRoutes(Intake.Source.QQ, "项目讨论").size() == 1, "available routes and both address requests are independent");

        var adjusted = InstructionPlan.local("接入一个新网页的资料", waiting);
        require(adjusted.addressPreview(adjusted.prepare()).contains("将更新原待填写范围") && waiting.pendingWebAddress().equals(REGISTRATION),
                "a newer pending scope explicitly previews what it changes");

        var supplied = InstructionPlan.model("fixture", "刚才那个网页的地址是：" + NEW, coordinated, request -> {
            throw new AssertionError("a submitted address is resolved locally");
        });
        var connected = snapshotAfter(supplied);
        require(connected.feeds().equals(List.of(PRIOR, NEW)) && connected.intake().webScopes().get(NEW).equals(REGISTRATION)
                && connected.intake().forWeb(PRIOR).equals(coordinated.intake().forWeb(PRIOR))
                && connected.pendingWebAddress() == null && connected.calendarAddressPending(), "only the specified address adopts the stored scope");
        require(!connected.memory().encoded().contains("MiXed+token") && RememberedWebsite.resolve(connected).address().equals(NEW),
                "reference memory points locally to the new source without storing its address parameter");
        for (String invalid : List.of("", "http://program.example.test/feed", PRIOR)) {
            try {
                InstructionPlan.resumeWebAddress(invalid, coordinated);
                throw new AssertionError("invalid or conflicting address should be refused");
            } catch (IllegalArgumentException expected) { require(!expected.getMessage().isBlank(), "invalid input gets feedback"); }
        }
        var cancelled = snapshotAfter(InstructionPlan.local(PendingWebAddress.CANCEL, coordinated));
        require(cancelled.pendingWebAddress() == null && cancelled.calendarAddressPending() && cancelled.intake().equals(coordinated.intake())
                && cancelled.feeds().equals(coordinated.feeds()), "cancel only affects the website still waiting for an address");
        var paused = new InstructionPlan.Snapshot(new Intake.Rule(EnumSet.noneOf(Intake.Source.class), EnumSet.noneOf(Intake.Kind.class),
                24, false, List.of()), List.of(PRIOR), List.of(), before.items(), before.memory(), false, REGISTRATION);
        require(snapshotAfter(InstructionPlan.resumeWebAddress(NEW, paused)).intake().activeWebFeeds(List.of(PRIOR, NEW)).isEmpty(),
                "binding an address preserves the previously paused set of webpages");
        var empty = new InstructionPlan.Snapshot(paused.intake(), List.of(), List.of(), before.items(), before.memory(), false, REGISTRATION);
        require(snapshotAfter(InstructionPlan.resumeWebAddress(NEW, empty)).intake().activeWebFeeds(List.of(NEW)).equals(List.of(NEW)),
                "binding the first confirmed website starts intake");
        var global = InstructionPlan.local("所有网页只汇入报名", before);
        require(global.pendingWebAddressAfter() == null && global.prepare().rule().forWeb(PRIOR).kinds().equals(Set.of(Intake.Kind.EVENT)),
                "an explicit edit for all websites still updates the existing scope");
        var custom = InstructionPlan.model("fixture", "再汇入一个新网页的设备借用通知", before, request -> {
            require(request.toString().contains("设备借用"), "model sees only the desired type and filters");
            return "{\"kinds\":[\"OTHER\"],\"keywords\":[],\"topicKeywords\":[\"设备借用\"]}";
        });
        require(custom.pendingWebAddressAfter().topicKeywords().equals(List.of("设备借用")) && custom.prepare().rule().equals(rule),
                "model-created topic scope applies only after attaching the missing address");
        System.out.println("PendingWebAddressCases passed");
    }

    private static InstructionPlan.Snapshot snapshotAfter(InstructionPlan plan) {
        var result = plan.prepare();
        return new InstructionPlan.Snapshot(result.rule(), result.feeds(), result.pending(), plan.before().items(), plan.remember(result),
                plan.calendarAddressPendingAfter(), plan.pendingWebAddressAfter());
    }

    private static void require(boolean pass, String problem) { if (!pass) throw new AssertionError(problem); }
}
