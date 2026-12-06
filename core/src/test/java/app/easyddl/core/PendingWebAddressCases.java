package app.easyddl.core;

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
        completeSeveral(before);
        correctNamedWebsite(before);
        System.out.println("PendingWebAddressCases passed");
    }

    private static void correctNamedWebsite(InstructionPlan.Snapshot before) throws Exception {
        String wrong = "https://old.example.org/";
        String corrected = "https://faculty.example.org/index/tzgg.htm";
        String root = "https://faculty.example.org/";
        String publisher = "示例大学商学院";
        var notices = new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of("研讨会"), List.of("广告"), List.of(), false, true);
        var wrongNotice = new PublicWebSuggestions.Candidate(publisher, wrong, notices, PublicWebSuggestions.Section.NOTICES);
        var news = new PublicWebSuggestions.Candidate(publisher, "https://news.example.org/", MANUALS, PublicWebSuggestions.Section.NEWS);
        var waiting = PendingWebsites.approve(List.of(), List.of(wrongNotice, news), List.of(), before.feeds());
        var oldAttempt = new PendingWebsites.Attempt(waiting.get(0), null, "网页源返回 HTTP 503。", true);
        var backedOff = PendingWebsites.complete(before.intake(), before.feeds(), waiting, oldAttempt, 1000L).pending();
        require(backedOff.get(0).nextCheck() == 901000L && backedOff.get(1).equals(waiting.get(1)), "temporary failure retries only the failed website");

        var memory = before.memory().remember("跟进示例大学商学院官网通知公告", "汇入范围", List.of(RememberedWebsite.id(wrong)), List.of());
        var snapshot = new InstructionPlan.Snapshot(before.intake(), before.feeds(), backedOff, before.items(), memory);
        var plan = InstructionPlan.model("fixture", "把示例大学商学院官网通知公告的地址改成 " + corrected, snapshot,
                request -> { throw new AssertionError("a literal correction does not need the model"); });
        var preview = plan.prepare();
        var changed = preview.pending().get(0);
        require(preview.rule().equals(snapshot.intake()) && preview.feeds().equals(snapshot.feeds())
                        && preview.pending().get(1).equals(waiting.get(1)) && !changed.id().equals(backedOff.get(0).id())
                        && changed.nextCheck() == 0 && changed.attempts() == 0 && changed.candidate().scope().equals(notices)
                        && changed.candidate().section() == PublicWebSuggestions.Section.NOTICES
                        && changed.candidate().address().equals(corrected) && plan.addressPreview(preview).contains("排除 广告"),
                "replace exactly one candidate, reset its check, and preserve all of its prior criteria");
        require(PendingWebsites.decode(PendingWebsites.encode(preview.pending())).equals(preview.pending()), "corrected recipe persists");
        require(PendingWebsites.complete(preview.rule(), preview.feeds(), preview.pending(), new PendingWebsites.Attempt(backedOff.get(0),
                        new PublicWebSuggestions.Verified(wrong, notices, wrong), "", false), 2000L) == null,
                "a late successful check for the previous address cannot reconnect it");

        var reference = InstructionPlan.local("把刚才那个网页的网址换成 " + corrected, snapshot);
        require(reference.prepare().pending().get(0).candidate().equals(changed.candidate()), "the remembered candidate stays editable");
        for (String request : List.of("把示例大学商学院的地址改成 " + corrected,
                "把示例大学商学院通知公告的地址改成 HTTPS://OLD.EXAMPLE.ORG:443",
                "把示例大学商学院通知公告的地址改成 " + corrected + "?token=fixture-secret",
                "把示例大学商学院通知公告的地址改成 https://127.0.0.1/",
                "把示例大学商学院通知公告的地址改成 https://news.example.org/")) {
            try {
                InstructionPlan.local(request, snapshot);
                throw new AssertionError("ambiguous or invalid correction should be refused: " + request);
            } catch (IllegalArgumentException expected) { require(!expected.getMessage().isBlank(), "invalid correction gets feedback"); }
        }

        var clash = PendingWebsites.complete(preview.rule(), preview.feeds(), preview.pending(), new PendingWebsites.Attempt(changed,
                new PublicWebSuggestions.Verified(preview.feeds().get(0), notices, root), "", false), 2000L);
        require(!clash.connected() && clash.rule().equals(preview.rule()) && clash.pending().get(0).problem().contains("已接入"),
                "discovery cannot overwrite a different existing source");
        var connected = PendingWebsites.complete(preview.rule(), preview.feeds(), preview.pending(), new PendingWebsites.Attempt(changed,
                new PublicWebSuggestions.Verified(corrected, notices, root), "", false), 2000L);
        var after = new InstructionPlan.Snapshot(connected.rule(), connected.feeds(), connected.pending(), before.items(), plan.remember(preview));
        require(connected.connected() && connected.pending().equals(List.of(waiting.get(1)))
                        && connected.rule().webScopes().get(corrected).equals(notices) && RememberedWebsite.resolve(after).address().equals(corrected)
                        && PublicWebSync.publicationOrigin(connected.rule(), corrected).equals("https://faculty.example.org"),
                "the confirmed route becomes active and subsequent instructions recognize it");
    }

    private static void completeSeveral(InstructionPlan.Snapshot before) throws Exception {
        var pending = snapshotAfter(InstructionPlan.local("再收一个新网页的资料，关键词是手册，另一个新网页的报名，关键词是讲座，"
                + "再收一个新网页的日程，同时接入日历", before));
        String manual = "https://manual.example.test/feed?key=Ab%2BC;region=x,y";
        String calendar = "https://calendar.example.test/share.ics?access=CaL%2bFixture";
        String phrase = "第二个网页地址是：" + NEW + "，第一个网页地址是：" + manual + "\n日历共享地址是：" + calendar;
        var plan = InstructionPlan.model("fixture", phrase, pending, request -> { throw new AssertionError("addresses stay out of model calls"); });
        var setup = plan.prepare();
        var result = snapshotAfter(plan);
        require(result.pendingWebAddresses().equals(List.of(pending.pendingWebAddresses().get(2))) && !result.calendarAddressPending()
                && result.feeds().equals(List.of(PRIOR, calendar, NEW, manual)) && result.intake().calendarFeed(calendar)
                && result.intake().webScopes().get(NEW).equals(REGISTRATION) && result.intake().webScopes().get(manual).equals(MANUALS)
                && result.intake().forWeb(PRIOR).equals(before.intake().forWeb(PRIOR)), "out-of-order reply binds each target from one snapshot");
        String preview = plan.addressPreview(setup);
        require(preview.contains("第 2 个 · 报名") && preview.contains("第 1 个 · 资料") && preview.contains("calendar.example.test")
                && !preview.contains("CaL%2bFixture") && !result.memory().encoded().contains("MiXed+token")
                && !result.memory().encoded().contains("Ab%2BC"), "preview and memory omit supplied query values");
        var calendarFirst = snapshotAfter(InstructionPlan.local("日历链接为" + calendar + "以及第二个网页地址是" + NEW, pending));
        require(calendarFirst.intake().calendarFeed(calendar) && calendarFirst.intake().webScopes().get(NEW).equals(REGISTRATION),
                "calendar-first reply uses the same local path");
        var severalForOne = snapshotAfter(InstructionPlan.local("第一个网页地址是" + manual + "\nhttps://manual2.example.test/feed；第二个网页地址是" + NEW, pending));
        require(severalForOne.intake().webScopes().get("https://manual2.example.test/feed").equals(MANUALS)
                && severalForOne.calendarAddressPending(), "legacy one-scope multiple URL input stays valid in a batch");

        for (String invalid : List.of("第二个网页地址是http://beta.example.test", "第二个网页地址是" + manual,
                "第二个网页地址是beta.example.test", "第一个网页地址是" + NEW, "第九个网页地址是" + NEW,
                "日历地址是" + manual, "第二个网页地址是" + PRIOR, "第二个网页地址是")) {
            try {
                InstructionPlan.local("第一个网页地址是" + manual + "，" + invalid, pending);
                throw new AssertionError("invalid batch must not produce a plan: " + invalid);
            } catch (IllegalArgumentException expected) { require(!expected.getMessage().isBlank(), "verify an actionable address error"); }
        }
        require(pending.pendingWebAddresses().size() == 3 && pending.calendarAddressPending() && pending.feeds().equals(List.of(PRIOR)),
                "preparation and failed replies leave the original snapshot untouched");
    }

    private static InstructionPlan.Snapshot snapshotAfter(InstructionPlan plan) {
        var result = plan.prepare();
        return new InstructionPlan.Snapshot(result.rule(), result.feeds(), result.pending(), plan.before().items(), plan.remember(result),
                plan.calendarAddressPendingAfter(), plan.pendingWebAddressesAfter());
    }

    private static void require(boolean pass, String problem) { if (!pass) throw new AssertionError(problem); }
}
