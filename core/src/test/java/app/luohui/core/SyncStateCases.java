package app.luohui.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class SyncStateCases {
    public static final UUID WORKSPACE = UUID.fromString("e821fae5-53cf-4b73-b5d6-a2b3f0ba76ac");
    public static final UUID WINDOWS = UUID.fromString("46bbcaba-6972-44a1-9d9a-967eb47dbacf");
    public static final UUID ANDROID = UUID.fromString("7ab60002-937e-471e-9e74-0a69a8a9906c");
    public static final UUID ITEM = UUID.fromString("2c546366-76f7-4caa-ac1e-ddcf2066f5f8");
    private static final String KEY = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
    private static final long CAPTURED = 1_795_000_000_000L;
    private static final long DUE = CAPTURED + 120_000L;
    private static final String PRIVATE_FEED = "https://example.test/calendar?secret=not-a-real-token";

    public static void main(String[] args) throws Exception {
        verify();
        System.out.println("PASS encrypted sync data, defaults, platform receipts, independent changes, deletion, and conditional writes");
    }

    public static byte[] fromWindows() throws Exception {
        return SyncEnvelope.seal(WORKSPACE, KEY, initial());
    }

    public static byte[] verifyOnAndroid(byte[] input) throws Exception {
        verify();
        var windows = SyncEnvelope.open(WORKSPACE, KEY, input);
        require(windows.sameRevision(initial()), "Windows file is portable to Android");
        return SyncEnvelope.seal(WORKSPACE, KEY, complete(windows));
    }

    public static void verifyOnWindows(byte[] input) throws Exception {
        var android = SyncEnvelope.open(WORKSPACE, KEY, input);
        require(android.sameRevision(complete(initial())), "Android file is portable to Windows");
    }

    public static void verify() throws Exception {
        verifySourceChanges();
        var initial = initial();
        verifyApplicationItemRules(initial);
        verifyApplicationOriginalText(initial);
        var baseline = initial.items().get(ITEM);
        var due = new SyncState.Deadline(DUE, null, false);
        var windows = initial.edit(WINDOWS, Map.of(ITEM, new SyncState.Item(baseline.summary(), due, baseline.completion(), 80)), Set.of(), null);
        var android = complete(initial);
        var combined = windows.merge(android);
        require(combined.sameRevision(android.merge(windows)) && combined.merge(combined).sameRevision(combined), "merge converges in either order");
        require(combined.items().get(ITEM).deadline().equals(due) && combined.items().get(ITEM).reminderMinutes() == 80
                && combined.items().get(ITEM).completion().status() == SyncState.Status.DONE, "both offline edits survive");
        require(windows.edit(WINDOWS, Map.of(ITEM, windows.items().get(ITEM)), Set.of(), null) == windows, "unchanged data preserves revision");
        var removed = windows.edit(WINDOWS, Map.of(), Set.of(ITEM), null);
        require(removed.merge(android).isDeleted(ITEM) && android.merge(removed).items().isEmpty(), "offline edit does not resurrect a deletion");
        require(removed.encode().toString().indexOf(baseline.summary().title()) < 0, "current tombstone contains no item contents");

        var raw = windows.encode().toString();
        require(!raw.contains(PRIVATE_FEED) && windows.rules().intake().webScopes().isEmpty(), "device feed address and credentials excluded");
        require(windows.rules().restoreIntake(rule()).webScopes().containsKey(PRIVATE_FEED), "restoring portable settings preserves local feed setup");
        var cleaned = new SyncRules(rule(), ItemRules.empty());
        var narrowed = new SyncRules(rule().withCourseProviders(Set.of(CourseLinks.Provider.CHAOXING)), initial.rules().items());
        var settings = initial.edit(ANDROID, Map.of(), Set.of(), cleaned).merge(initial.edit(WINDOWS, Map.of(), Set.of(), narrowed));
        require(settings.rules().intake().courseProviders().equals(Set.of(CourseLinks.Provider.CHAOXING))
                && settings.rules().items().equals(ItemRules.empty()), "independent rule groups also merge");
        byte[] first = SyncEnvelope.seal(WORKSPACE, KEY, combined);
        byte[] second = SyncEnvelope.seal(WORKSPACE, KEY, combined);
        require(!java.util.Arrays.equals(first, second) && !new String(first, StandardCharsets.UTF_8).contains(baseline.summary().title()), "sealed data uses fresh randomness");
        require(SyncEnvelope.open(WORKSPACE, KEY, first).sameRevision(combined), "authenticated round trip");
        reject(() -> SyncEnvelope.open(WORKSPACE, SyncEnvelope.newRecoveryKey(), first));
        reject(() -> SyncEnvelope.open(ITEM, KEY, first));
        reject(() -> SyncEnvelope.open(WORKSPACE, KEY, new byte[SyncEnvelope.MAX_BYTES + 1]));
        reject(() -> SyncEnvelope.open(WORKSPACE, KEY, java.util.Arrays.copyOf(first, first.length - 8)));
        first[first.length - 1] ^= 0x40;
        reject(() -> SyncEnvelope.open(WORKSPACE, KEY, first));

        var newRepo = new MemoryRepository(null);
        require(SyncExchange.exchange(WORKSPACE, KEY, initial, newRepo).sameRevision(initial) && newRepo.writes == 1,
                "first device creates the state only when the file is absent");
        var repo = new MemoryRepository(initial);
        repo.beforePut = android;
        var result = SyncExchange.exchange(WORKSPACE, KEY, windows, repo);
        require(result.sameRevision(combined) && repo.writes == 2, "CAS loss pulls competing changes and retries");
        require(SyncExchange.exchange(WORKSPACE, KEY, combined, repo).sameRevision(combined) && repo.writes == 2, "no write for unchanged remote");
        reject(() -> SyncExchange.exchange(ITEM, KEY, combined, repo));
        require(repo.writes == 2, "foreign workspace fails before writing");
        repo.offline = true;
        reject(() -> SyncExchange.exchange(WORKSPACE, KEY, windows, repo));
        require(repo.writes == 2, "offline read does not get mistaken for a missing file");
        repo.offline = false;
        require(SyncExchange.exchange(WORKSPACE, KEY, windows, repo).sameRevision(combined), "reconnect does not lose edits");
        verifyLocalJournal(baseline);
        verifyManualDeadlineSource(baseline);
        verifyAgendaDefaults();
        verifySourceReceipts();
        verifyFutureVersion();
        verifyActionIdentity();
        verifyLegacyActions();
        verifyPublicWebsites();
        verifyCutoffLabels();
        verifyCutoffMemoryAfterConflict();
        verifyOfficialRegistrationIdentity();
        verifyPublicActions();
    }

    private static void verifyCutoffLabels() throws Exception {
        var signup = new HomeworkTiming.Label(Intake.Kind.EVENT, "报名窗口关闭");
        var homework = new HomeworkTiming.Label(Intake.Kind.HOMEWORK, "平台关闭时间");
        var senderGroup = new HomeworkTiming.Rule(Intake.Kind.EVENT, "a".repeat(64), signup.marker());
        var sender = new HomeworkPatterns.Rules("fixture", List.of(), Set.of(senderGroup));
        var windows = LocalSync.open("", WORKSPACE).withCutoffLabels(sender.cutoffLabels());
        var android = LocalSync.open("", WORKSPACE).withCutoffLabels(Set.of(homework));
        var merged = initial().merge(windows.state()).merge(android.state());
        require(merged.cutoffLabels().equals(Set.of(signup, homework)) && merged.items().equals(initial().items())
                        && merged.rules().equals(initial().rules()) && merged.merge(windows.state()).sameRevision(merged),
                "independent typed approvals merge without replacing items or confirmed rules");
        var data = merged.encode();
        require(data.getInt("format") == 12 && !data.toString().contains(senderGroup.group()), "the portable state carries types and labels without chat identities");
        require(SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, merged)).sameRevision(merged), "encrypted cutoff labels round trip");
        rejectSyncState(new org.json.JSONObject(data.toString()).put("format", 11));
        rejectSyncState(new org.json.JSONObject(data.toString()).put("cutoffLabels", new org.json.JSONArray()));
        var withoutLabels = new org.json.JSONObject(data.toString());
        withoutLabels.remove("cutoffLabels");
        rejectSyncState(withoutLabels);
        rejectSyncState(new org.json.JSONObject(data.toString()).put("cutoffLabels", new org.json.JSONArray("[[\"EVENT\",\"开场时间\"]]")));

        var receiver = new HomeworkTiming.Rule(Intake.Kind.EVENT, "b".repeat(64), signup.marker());
        var onlySynced = HomeworkPatterns.Rules.empty().training(new HomeworkPatterns.Corpus(List.of(), List.of(), List.of()), merged.cutoffLabels());
        require(onlySynced.local().timing().isEmpty() && !onlySynced.request().usable(), "the synced rule cannot grant source access or recover a local date by itself");
        var proof = new HomeworkPatterns.Corpus(List.of(), List.of(), List.of(), List.of(receiver));
        var read = HomeworkPatterns.Rules.empty().training(proof, merged.cutoffLabels());
        require(read.local().timing().equals(Set.of(receiver)) && !read.request().usable(), "rebind to successful local corroboration without inference");
        var unrelated = new HomeworkTiming.Rule(Intake.Kind.EVENT, receiver.group(), "报名通道关闭");
        var mixed = read.local().training(new HomeworkPatterns.Corpus(List.of(), List.of(), List.of(), List.of(receiver, unrelated)), merged.cutoffLabels());
        require(mixed.request().timing().equals(List.of(unrelated)), "only unknown label reaches the model");
        var conflict = new HomeworkPatterns.Corpus(List.of(), List.of(), List.of(), List.of(), Set.of(receiver));
        require(read.local().training(conflict, merged.cutoffLabels()).local().timing().isEmpty(), "conflicting official evidence revokes only the local binding");
    }

    private static void verifyCutoffMemoryAfterConflict() throws Exception {
        var rule = new HomeworkTiming.Rule("c".repeat(64), "作答关门时间");
        long nextDay = DUE + 86_400_000;
        var first = new HomeworkTiming.Sample("work-1", rule, HomeworkDates.fromTime(DUE, false, ZoneOffset.UTC), DUE);
        var second = new HomeworkTiming.Sample("work-2", rule, HomeworkDates.fromTime(nextDay, false, ZoneOffset.UTC), nextDay);
        var disagreement = new HomeworkTiming.Sample("work-3", rule, HomeworkDates.fromTime(DUE, false, ZoneOffset.UTC), nextDay);
        var corroborated = HomeworkPatterns.corpus(List.of(), List.of(), List.of(), List.of(first, second), ZoneOffset.UTC);
        var initial = HomeworkPatterns.Rules.empty().training(corroborated, Set.of());
        var approval = HomeworkPatterns.response("{\"rules\":[],\"deadlineLabels\":[\"作答关门时间\"]}", initial.request());
        var approved = initial.finish(approval);
        require(approved.timing().equals(Set.of(rule)), "the model-approved label has sufficient local examples");

        var conflicting = HomeworkPatterns.corpus(List.of(), List.of(), List.of(), List.of(first, second, disagreement), ZoneOffset.UTC);
        var paused = HomeworkPatterns.Rules.read(approved.training(conflicting, Set.of()).local().json().toString());
        require(paused.timing().isEmpty(), "a local conflict removes the active group binding after restart");
        var restored = paused.training(corroborated, Set.of());
        require(restored.local().timing().equals(Set.of(rule)) && !restored.request().usable(),
                "a previously approved label resumes after two local examples agree again, without another model request");
        var timingOnly = paused.reviewDeadlines(corroborated, Set.of());
        require(timingOnly.timing().equals(Set.of(rule)) && timingOnly.fingerprint().equals(paused.fingerprint())
                        && timingOnly.namesFingerprint().equals(paused.namesFingerprint()) && timingOnly.mappings().equals(paused.mappings()),
                "background verification updates only the bindings and does not reclassify names or model history");
        require(timingOnly.reviewDeadlines(corroborated, Set.of()).equals(timingOnly)
                        && HomeworkPatterns.Rules.empty().reviewDeadlines(corroborated, Set.of()).timing().isEmpty(),
                "repeating the same evidence is idempotent and unapproved fields remain inactive");

        var oneExample = HomeworkPatterns.corpus(List.of(), List.of(), List.of(), List.of(first), ZoneOffset.UTC);
        require(paused.training(oneExample, Set.of()).local().timing().isEmpty()
                && paused.training(conflicting, Set.of()).local().timing().isEmpty(), "label memory does not replace fresh local verification");
        var inconsistent = new HomeworkPatterns.Corpus(List.of(), List.of(), List.of(), List.of(rule), Set.of(rule));
        require(paused.training(inconsistent, Set.of()).local().timing().isEmpty(), "a simultaneous conflict always prevents rebinding");

        var malformed = approved.json().put("cutoffMemory", new org.json.JSONArray("[[\"HOMEWORK\",\"上传成功时间\"]]"));
        require(HomeworkPatterns.Rules.read(malformed.toString()).timing().equals(Set.of(rule)),
                "an invalid optional memory does not damage an older verified binding");
        var legacy = approved.json();
        legacy.remove("cutoffMemory");
        require(HomeworkPatterns.Rules.read(legacy.toString()).cutoffLabels().equals(Set.of(rule.label())),
                "old local files provide approved meanings through their existing bindings");
        var nextDevice = LocalSync.open("", WORKSPACE).withCutoffLabels(paused.cutoffLabels()).state();
        var received = SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, nextDevice));
        require(received.cutoffLabels().equals(Set.of(rule.label())) && !received.encode().toString().contains(rule.group()),
                "existing encrypted sync carries the remembered meaning and no group binding");
        require(HomeworkPatterns.Rules.empty().training(oneExample, received.cutoffLabels()).local().timing().isEmpty(),
                "the device receiving a remembered label still needs independent local proof");
    }

    private static void verifyApplicationOriginalText(SyncState initial) throws Exception {
        var local = initial.rules();
        var app = AppAgenda.application("dev.example.approvals", "事务审批");
        var originalText = new ItemRules.OriginalText(List.of("校园", "竞赛"), List.of("广告"));
        var condition = new ItemRules.Rule(Intake.Kind.OTHER, ItemRules.Source.APP, "审批", null, "", ItemRules.Priority.HIGH,
                "", null, app, originalText);
        var rules = new ItemRules(List.of(condition));
        var labels = Set.of(new HomeworkTiming.Label(Intake.Kind.EVENT, "报名窗口关闭"));
        var combined = initial.edit(WINDOWS, Map.of(), Set.of(), new SyncRules(local.intake(), rules)).withCutoffLabels(labels);
        var encoded = combined.encode();
        require(encoded.getInt("format") == 14 && encoded.has("cutoffLabels"), "format 14 is selected only for original-text conditions");
        var restored = SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, combined));
        require(restored.sameRevision(combined) && restored.rules().items().equals(rules) && restored.cutoffLabels().equals(labels),
                "encrypted original-text conditions, cutoff labels and remaining state all round trip");
        var repo = new MemoryRepository(combined);
        require(SyncExchange.exchange(WORKSPACE, KEY, restored, repo).sameRevision(combined) && repo.writes == 0,
                "reopening the same encrypted rule does not publish a change");
        rejectSyncState(new org.json.JSONObject(encoded.toString()).put("format", 13));
        rejectSyncState(initial.encode().put("format", 14));

        var old = new ItemRules.Rule(condition.kind(), condition.source(), condition.contains(), condition.timing(), condition.title(),
                condition.priority(), condition.deadlineMarker(), condition.reminderMinutes(), condition.application());
        var downgradedScope = combined.edit(ANDROID, Map.of(), Set.of(), new SyncRules(local.intake(), new ItemRules(List.of(old))));
        require(downgradedScope.encode().getInt("format") == 13 && SyncState.decode(downgradedScope.encode()).sameRevision(downgradedScope),
                "without a compound scope the existing app rule and cutoff label still use format 13");
    }

    private static void rejectSyncState(org.json.JSONObject invalid) throws Exception {
        try { SyncState.decode(invalid); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("invalid sync data must not be adopted");
    }

    private static void verifyPublicActions() throws Exception {
        long now = java.time.Instant.parse("2026-12-01T02:00:00Z").toEpochMilli();
        String page = "https://bkjy.ucas.edu.cn/index.php/jzyg/8070-12-64";
        String publisher = "https://bkjy.ucas.edu.cn";
        String body = "讲座预告12-03\n" + page + "\n开始时间 2026-12-03 18:30 至 20:05";
        var key = SyncFields.actionKey(Intake.Kind.SCHEDULE, body, page, now, ZoneOffset.UTC, publisher);
        require(key != null && SyncFields.actionKey(Intake.Kind.SCHEDULE, body, page, now, ZoneOffset.UTC) == null,
                "schedule identity needs evidence from a confirmed public source");
        require(!key.equals(SyncFields.actionKey(Intake.Kind.SCHEDULE, body.replace("18:30", "16:30"), page, now, ZoneOffset.UTC, publisher))
                && SyncFields.actionKey(Intake.Kind.SCHEDULE, body.replace("2026-12-03", "明天"), page, now, ZoneOffset.UTC, publisher) == null,
                "recurring pages and time without an explicit date cannot take that identity");
        String blog = "https://go.dev/blog/slog";
        String title = "Structured Logging with slog";
        require(SyncFields.actionKey(Intake.Kind.REFERENCE, title, blog, now, ZoneOffset.UTC, "https://go.dev") != null
                && SyncFields.actionKey(Intake.Kind.REFERENCE, title, blog, now, ZoneOffset.UTC, publisher) == null
                && SyncFields.actionKey(Intake.Kind.REFERENCE, title, blog + "?token=fixture", now, ZoneOffset.UTC, "https://go.dev") == null,
                "HTML articles require the verified publisher's clean original link");
        var summary = new SyncState.Summary(Intake.Kind.SCHEDULE, "讲座预告12-03", now);
        var item = new SyncState.Item(summary, new SyncState.Deadline(now + 70_000, null, false),
                new SyncState.Completion(SyncState.Status.DONE, now), null);
        var journal = LocalSync.open("", WORKSPACE);
        var nativeItems = Map.of(1L, new LocalSync.NativeItem(item, null, key));
        var prepared = journal.prepare(nativeItems, id -> id, new SyncRules(Intake.Rule.defaults(), ItemRules.empty()), InstructionMemory.empty());
        var authenticated = SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, prepared.outgoing()));
        require(authenticated.encode().getInt("format") == 10 && authenticated.items().size() == 1
                && LocalSync.restoredAction(WORKSPACE, key).equals(LocalSync.restoredIdentity(authenticated.items().keySet().iterator().next()))
                && authenticated.items().values().iterator().next().completion().status() == SyncState.Status.DONE,
                "authenticated identities retain the same event and handled status without copying its link");
        require(!authenticated.encode().toString().contains(page), "only the derived schedule identity is portable");
        var legacy = journal.observe(Map.of(1L, new LocalSync.NativeItem(item, null)), id -> id,
                new SyncRules(Intake.Rule.defaults(), ItemRules.empty()), InstructionMemory.empty());
        var oldId = legacy.locations().keySet().iterator().next();
        var upgraded = legacy.prepare(nativeItems, id -> id, new SyncRules(Intake.Rule.defaults(), ItemRules.empty()), InstructionMemory.empty()).outgoing();
        require(upgraded.items().size() == 1 && upgraded.resolvedId(oldId).equals(authenticated.items().keySet().iterator().next())
                && legacy.actionLayout(upgraded).locations().containsValue(1L), "legacy schedule acquires its portable identity without changing local number");
    }

    private static void verifyOfficialRegistrationIdentity() throws Exception {
        var zone = ZoneId.of("Asia/Shanghai");
        var day = java.time.LocalDate.of(2026, 12, 5);
        long published = day.minusDays(4).atStartOfDay(zone).toInstant().toEpochMilli();
        String site = "https://faculty.example.org";
        String article = site + "/info/registration.htm";
        String original = "关于举办校园学术研讨会的通知\n" + article + "\n请扫码报名。\n报名截止日\n" + day;
        var kind = Intake.Kind.EVENT;
        String key = SyncFields.actionKey(kind, original, article, published, zone, site, true);
        require(key != null && key.equals(SyncFields.actionKey(kind, original.replace(day.toString(), "2026-12-06"), article, published, zone, site, true))
                        && SyncFields.actionKey(kind, original, article, published, zone, site) == null
                        && SyncFields.actionKey(kind, original, article, published, zone, "https://elsewhere.example.org", true) == null
                        && SyncFields.actionKey(kind, original.replace(article, site + "/info/other.htm"), article, published, zone, site, true) == null,
                "only the genuine verified official original can rediscover an action without a form or exact clock");
        var date = new HomeworkDates.Date(day, null, false);
        var nativeItem = SyncFields.project(kind, "校园学术研讨会报名", published, date, null, GeneralItems.State.EMPTY,
                true, published + 100, false, null, article, Map.of(ItemRules.Source.WEB, published), key);
        var rules = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
        var memory = InstructionMemory.empty();
        var seeded = LocalSync.open("", WORKSPACE).prepare(Map.of(1L, new LocalSync.NativeItem(nativeItem.item(), null)), id -> id, rules, memory);
        var legacy = seeded.outgoing().items().keySet().iterator().next();
        var reassigned = seeded.journal().prepare(Map.of(1L, nativeItem), id -> id, rules, memory).outgoing();
        var rebound = reassigned.resolvedId(legacy);
        require(legacy.version() == 4 && rebound.version() == 5 && reassigned.items().size() == 1
                        && reassigned.items().get(rebound).completion().status() == SyncState.Status.DONE
                        && LocalSync.restoredAction(WORKSPACE, key).equals(LocalSync.restoredIdentity(rebound))
                        && reassigned.encode().getInt("format") == 11
                        && SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, reassigned)).sameRevision(reassigned),
                "retain the handled record and migrate the old random ID without duplicating the official notice");
    }

    private static void verifyPublicWebsites() throws Exception {
        String school = "https://bkjy.ucas.edu.cn/";
        String go = "https://go.dev/blog/feed.atom";
        String query = "https://go.dev/blog/?token=fixture-secret";
        String opaque = "https://go.dev/feeds/private-fixture-secret";
        var schedule = new Intake.Scope(EnumSet.of(Intake.Kind.SCHEDULE), List.of(), List.of("广告"), List.of());
        var articles = new Intake.Scope(EnumSet.of(Intake.Kind.REFERENCE), List.of("compiler"));
        var blog = new PublicWebSuggestions.Candidate("Go", go, articles, PublicWebSuggestions.Section.BLOG);
        var calendar = new Intake.Scope(EnumSet.of(Intake.Kind.SCHEDULE), List.of(), List.of(), List.of(), true);
        var rule = Intake.Rule.defaults().withWebScopes(Map.of(school, schedule, go, articles, query, articles, opaque, articles, PRIVATE_FEED, calendar))
                .withWebsiteVerification(Set.of(go, query, opaque), Map.of(
                        go, new PublicWebSuggestions.WebsiteName("Go", PublicWebSuggestions.Section.BLOG, go),
                        query, new PublicWebSuggestions.WebsiteName("Go", PublicWebSuggestions.Section.BLOG, query),
                        opaque, new PublicWebSuggestions.WebsiteName("Go", PublicWebSuggestions.Section.BLOG, opaque)));
        var localFeeds = List.of(school, go, query, opaque, PRIVATE_FEED);
        var rules = SyncRules.capture(rule, ItemRules.empty(), localFeeds, List.of(), Set.of());
        var origin = LocalSync.open("", WORKSPACE).observe(Map.of(), id -> id, rules, InstructionMemory.empty());
        var exported = origin.state();
        require(exported.publicWebsites().websites().keySet().equals(Set.of(school, go)), "export only the two eligible public recipes");
        require(exported.publicWebsites().websites().get(school).scope().equals(schedule)
                && exported.publicWebsites().websites().get(go).equals(blog), "keep the site-specific kinds and literal exclusion");
        require(!exported.encode().toString().contains("fixture-secret") && !exported.encode().toString().contains(PRIVATE_FEED),
                "private paths, queries and calendars remain outside the payload");
        var imported = SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, exported));
        require(imported.sameRevision(exported) && imported.encode().getInt("format") == 9
                && initial().encode().getInt("format") < 9, "public recipes round trip in the latest format and old states retain their format");
        String faculty = "https://faculty.example.org/";
        String notices = faculty + "index/tzgg.htm";
        var noticeScope = new Intake.Scope(EnumSet.of(Intake.Kind.EVENT), List.of("研讨会"));
        var noticeRule = rule.withWebScopes(Map.of(notices, noticeScope)).withWebsiteVerification(Set.of(notices), Map.of(
                notices, new PublicWebSuggestions.WebsiteName("示例大学商学院", PublicWebSuggestions.Section.NOTICES, faculty)));
        var noticeState = LocalSync.open("", WORKSPACE).observe(Map.of(), id -> id,
                SyncRules.capture(noticeRule, ItemRules.empty(), List.of(notices), List.of(), Set.of()), InstructionMemory.empty()).state();
        var noticeRestored = SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, noticeState));
        require(noticeState.encode().getInt("format") == 11 && noticeRestored.sameRevision(noticeState)
                        && PublicWebSync.restore(noticeRestored.publicWebsites(), Intake.Rule.defaults(), List.of(), List.of(), Set.of()).pending().get(0)
                                .candidate().section() == PublicWebSuggestions.Section.NOTICES,
                "announcements carry exact rediscovery intent while older recipes retain their sync format");
        var before = new java.util.ArrayList<>(List.of(PRIVATE_FEED));
        var nativeRule = Intake.Rule.defaults().withWebScopes(Map.of(PRIVATE_FEED, calendar));
        var restored = PublicWebSync.restore(imported.publicWebsites(), nativeRule, before, List.of(), Set.of());
        require(restored.feeds().equals(before) && restored.pending().size() == 2
                && restored.rule().calendarFeed(PRIVATE_FEED), "the receiver only queues publisher verification and keeps its local calendar");
        var replay = PublicWebSync.restore(imported.publicWebsites(), restored.rule(), restored.feeds(), restored.pending(), restored.remembered());
        require(replay.equals(restored), "a repeated sync retains both verification attempts");

        var schoolCheck = restored.pending().stream().filter(pending -> pending.candidate().address().equals(school)).findFirst().orElseThrow();
        var receiver = LocalSync.open("", WORKSPACE).applied(imported, Map.of(), Map.of(),
                SyncRules.capture(restored.rule(), ItemRules.empty(), restored.feeds(), restored.pending(), restored.remembered()), InstructionMemory.empty());
        receiver = LocalSync.open(receiver.encode(), WORKSPACE);
        require(receiver.observe(Map.of(), id -> id, SyncRules.capture(restored.rule(), ItemRules.empty(), restored.feeds(), restored.pending(),
                restored.remembered()), InstructionMemory.empty()).state().sameRevision(imported), "pending restoration is not published twice");
        var cancelled = PendingWebsites.edit(restored.pending(), schoolCheck.id(), false);
        var cancelledState = receiver.observe(Map.of(), id -> id, SyncRules.capture(restored.rule(), ItemRules.empty(), restored.feeds(), cancelled,
                restored.remembered()), InstructionMemory.empty()).state();
        require(cancelledState.merge(imported).publicWebsites().removed().equals(Set.of(school))
                && PublicWebSync.restore(imported.publicWebsites(), restored.rule(), restored.feeds(), cancelled, restored.remembered())
                .pending().equals(cancelled), "a local stop prevents an old sync from queuing it again");
        var narrower = new PublicWebSuggestions.Candidate("Go", go,
                new Intake.Scope(EnumSet.of(Intake.Kind.REFERENCE), List.of("compiler"), List.of("广告"), List.of()), PublicWebSuggestions.Section.BLOG);
        var changedBlog = PendingWebsites.approve(restored.pending(), List.of(narrower), List.of(), before);
        var otherDevice = LocalSync.open("", WORKSPACE).applied(imported, Map.of(), Map.of(),
                SyncRules.capture(restored.rule(), ItemRules.empty(), restored.feeds(), restored.pending(), restored.remembered()), InstructionMemory.empty());
        var changedState = otherDevice.observe(Map.of(), id -> id, SyncRules.capture(restored.rule(), ItemRules.empty(), restored.feeds(), changedBlog,
                restored.remembered()), InstructionMemory.empty()).state();
        var both = cancelledState.merge(changedState).publicWebsites();
        require(both.removed().equals(Set.of(school)) && both.websites().equals(Map.of(go, narrower)),
                "deleting one website and editing another merge independently");

        var wrong = new PublicWebSuggestions.Candidate("Another publisher", go, articles, PublicWebSuggestions.Section.BLOG);
        var competing = PendingWebsites.approve(List.of(), List.of(wrong), List.of(), before);
        var conflicted = PublicWebSync.restore(imported.publicWebsites(), nativeRule, before, competing, Set.of());
        require(conflicted.pending().stream().anyMatch(competing.getFirst()::equals)
                && !conflicted.remembered().contains(go), "a local choice for another publisher is not silently replaced");
        var stillConfigured = SyncRules.capture(nativeRule, ItemRules.empty(), List.of(PRIVATE_FEED, school), cancelled, restored.remembered());
        require(receiver.observe(Map.of(), id -> id, stillConfigured, InstructionMemory.empty()).state().sameRevision(imported),
                "a configured page with changed local proof or scope is not treated as removed");
        var hasSiteChange = SyncRules.sourceChanges(nativeRule, nativeRule, before, true);
        require(hasSiteChange.web() && hasSiteChange.notifications().isEmpty(), "new pending websites wake only the website reader");
        require(!PublicWebSync.validKey(query) && !PublicWebSync.validKey("https://127.0.0.1/"),
                "reject credential query and non-public host keys in the portable format");
    }

    private static void verifyApplicationItemRules(SyncState initial) throws Exception {
        String app = "dev.example.approvals";
        var exact = AppAgenda.application(app, "事务审批");
        var other = AppAgenda.application("dev.example.different", "事务审批");
        var general = initial.rules().items();
        var requested = new ItemRules(List.of(new ItemRules.Rule(Intake.Kind.OTHER, null, "审批", null, "事务：{title}",
                ItemRules.Priority.HIGH, "", 90)));
        var rules = general.withApplication(exact, requested);
        var local = initial.edit(WINDOWS, Map.of(), Set.of(), new SyncRules(initial.rules().intake(), rules));
        var raw = local.encode();
        require(raw.getInt("format") == 13 && !raw.has("cutoffLabels") && !raw.toString().contains(app),
                "app-bound rule has an explicit format and opaque identity without requiring cutoff labels");
        var restored = SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, local));
        require(rules.equals(restored.rules().items()) && restored.cutoffLabels().isEmpty()
                        && rules.equals(ItemRules.stored(rules.json().toString())),
                "encrypted and on-device rule round trips use identical scope");
        var labels = Set.of(new HomeworkTiming.Label(Intake.Kind.EVENT, "报名窗口关闭"));
        var both = local.withCutoffLabels(labels);
        var combined = both.encode();
        require(combined.getInt("format") == 13 && combined.has("cutoffLabels"), "application rules and cutoff labels share format 13");
        var decoded = SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, both));
        require(decoded.sameRevision(both) && decoded.cutoffLabels().equals(labels) && decoded.rules().items().equals(rules),
                "one encrypted state preserves both types of rule");
        var repo = new MemoryRepository(both);
        require(SyncExchange.exchange(WORKSPACE, KEY, both, repo).sameRevision(both) && repo.writes == 0,
                "an unchanged combined state does not rewrite remote data");
        rejectSyncState(new org.json.JSONObject(combined.toString()).put("cutoffLabels", new org.json.JSONArray()));
        rejectSyncState(new org.json.JSONObject(combined.toString()).put("cutoffLabels", new org.json.JSONArray("[[\"EVENT\",\"开场时间\"]]")));
        var settings = new SyncRules(initial.rules().intake(), rules);
        var memory = InstructionMemory.empty();
        var journal = LocalSync.open("", WORKSPACE).prepare(Map.of(), id -> id, settings, memory).journal().withCutoffLabels(labels);
        var reopened = LocalSync.open(journal.encode(), WORKSPACE).prepare(Map.of(), id -> id, settings, memory).outgoing();
        require(reopened.sameRevision(journal.state()), "restart preserves both settings without new local changes");
        var sources = Set.of(ItemRules.Source.APP);
        var observed = new ItemRules.Facts(Intake.Kind.OTHER, "采购申请", "", sources, null, Map.of(exact.key(), List.of("设备采购审批")));
        var merged = new ItemRules.Facts(Intake.Kind.OTHER, "采购审批", "", sources, null, Map.of(
                exact.key(), List.of("出库通知"), other.key(), List.of("设备采购审批")));
        var remoteOnly = new ItemRules.Facts(Intake.Kind.OTHER, "采购审批", "", sources, null);
        var saved = restored.rules().items();
        require(saved.apply(observed).title().equals("事务：采购申请") && saved.reminderMinutes(observed, 30) == 90,
                "confirmed application evidence triggers actions even when the topic appears only in its body");
        require(saved.apply(merged).equals(general.apply(merged)) && saved.apply(remoteOnly).equals(general.apply(remoteOnly)),
                "same-name origins and synchronized summaries do not make a different item eligible");
        boolean rejected = false;
        try { ItemRules.response("{\"rules\":[{\"source\":\"APP\",\"priority\":\"HIGH\"}]}"); }
        catch (IllegalArgumentException invalid) { rejected = true; }
        require(rejected, "a rule without an application identity cannot be applied to every app");
    }

    private static void verifySourceChanges() {
        var kinds = EnumSet.of(Intake.Kind.EVENT, Intake.Kind.HOMEWORK);
        var off = new Intake.Rule(EnumSet.noneOf(Intake.Source.class), kinds, 24, true, List.of());
        var on = new Intake.Rule(EnumSet.of(Intake.Source.IMPORT, Intake.Source.CHAOXING, Intake.Source.QQ),
                kinds, 24, true, List.of()).withCourseProviders(Set.of(CourseLinks.Provider.UCAS));
        var feeds = List.of(PRIVATE_FEED);
        var enabled = SyncRules.sourceChanges(off, on, feeds);
        require(enabled.courses() && enabled.web() && enabled.notifications().keySet().equals(Set.of(Intake.Source.QQ, Intake.Source.CHAOXING)),
                "new scopes restart only their corresponding readers");
        var stopped = SyncRules.sourceChanges(on, off, feeds);
        require(stopped.courses() && stopped.web() && stopped.notifications().isEmpty()
                && !FeedRefresh.Target.from(on, PRIVATE_FEED).matches(off),
                "stopped scopes reconcile old schedules without requeuing notifications");
        var unchanged = SyncRules.sourceChanges(on, Intake.interpret("提前两小时提醒", on), feeds);
        require(!unchanged.courses() && !unchanged.web() && unchanged.notifications().isEmpty(),
                "reminder-only edits do not move the reading schedules");
        var matched = new ChatGroups.Addition(Intake.Source.QQ, List.of("本学期课程群"),
                new Intake.Scope(EnumSet.of(Intake.Kind.HOMEWORK), List.of()), false, true);
        var catalog = SyncRules.sourceChanges(off, off.withChatAdditions(List.of(matched)), feeds);
        require(catalog.courses() && !catalog.web() && catalog.notifications().keySet().equals(Set.of(Intake.Source.QQ)),
                "a recovered group that matches the current term also wakes the course catalog");
    }

    private static void verifyActionIdentity() throws Exception {
        var event = Intake.Kind.EVENT;
        var reference = Intake.Kind.REFERENCE;
        var zone = ZoneOffset.UTC;
        long sent = LocalDate.of(2026, 11, 25).atStartOfDay(zone).toInstant().toEpochMilli();
        String form = "https://forms.example.test/signup/workshop2026";
        String opening = "城市观测工作坊报名\n报名截止 2026-11-27 18:00\n报名入口 ";
        String first = SyncFields.actionKey(event, opening + form, form, sent, zone);
        String tracked = form + "?utm_source=web";
        String article = "城市观测工作坊报名\nhttps://campus.example.test/announcements/303\n报名入口 " + tracked
                + "\n报名截止 2026-11-27 18:00";
        require(first != null && first.equals(SyncFields.actionKey(event, article, tracked, sent, zone)), "same signup from chat and web has the same identity");
        require(!first.equals(SyncFields.actionKey(event, (opening + form).replace("11-27", "11-28"), form, sent, zone))
                && !first.equals(SyncFields.actionKey(event, (opening + form).replace("城市观测", "天文摄影"), form, sent, zone)),
                "a reused form keeps different dates and activities separate");
        require(SyncFields.actionKey(event, (opening + form).replace("2026-11-27", "明天"), form, sent, zone) == null
                && SyncFields.actionKey(event, opening + form + "\n报名入口 https://forms.example.test/signup/312", form, sent, zone) == null,
                "relative date or multiple form targets do not confirm an identity");
        require(!LocalSync.restoredAction(WORKSPACE, first).equals(LocalSync.restoredAction(ITEM, first)), "identity varies between workspaces");
        String file = "https://campus.example.test/notes/optics.pdf";
        String routine = "光学实验数据处理讲义\n下载资料 " + file;
        String doc = SyncFields.actionKey(reference, routine, file, sent, zone);
        require(doc != null && doc.equals(SyncFields.actionKey(reference, "【资料】" + routine, file + "?utm_source=chat", sent, zone))
                && SyncFields.actionKey(reference, routine, "https://campus.example.test/download", sent, zone) == null,
                "direct documents survive harmless tracking differences and generic pages are excluded");

        var initial = initial().items().get(ITEM);
        var summary = new SyncState.Summary(event, "城市观测工作坊报名", CAPTURED);
        var done = new SyncState.Completion(SyncState.Status.DONE, CAPTURED + 500);
        var completed = new SyncState.Item(summary, initial.deadline(), done, null, Map.of(ItemRules.Source.QQ, sent));
        var fresh = new SyncState.Item(summary, initial.deadline(), initial.completion(), null, Map.of(ItemRules.Source.WEB, sent));
        var rules = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
        var memory = InstructionMemory.empty();
        var desktop = LocalSync.open(null, WORKSPACE).observe(Map.of(1L, new LocalSync.NativeItem(completed, null, first)), id -> id, rules, memory);
        var phone = LocalSync.open(null, WORKSPACE).observe(Map.of(2L, new LocalSync.NativeItem(initial, null)), id -> id, rules, memory)
                .observe(Map.of(2L, new LocalSync.NativeItem(initial, null), 3L, new LocalSync.NativeItem(fresh, null, first)), id -> id, rules, memory);
        var request = desktop.locations().keySet().iterator().next();
        var combined = desktop.state().merge(phone.state());
        var merged = combined.items().get(request);
        require(combined.items().size() == 2 && phone.locations().get(request) == 3L && merged.completion().equals(done)
                && merged.receipts().keySet().equals(Set.of(ItemRules.Source.QQ, ItemRules.Source.WEB)),
                "late first capture preserves a completed item and combines source metadata");
        var reopened = combined.edit(ANDROID, Map.of(request, fresh), Set.of(), null);
        require(reopened.merge(desktop.state()).items().get(request).completion().status() == SyncState.Status.OPEN,
                "a later explicit reopening can still update the synchronized item");
        require(!combined.encode().toString().contains(form), "portable state does not contain action URLs");
    }

    private static void verifyLegacyActions() throws Exception {
        var rule = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
        var memory = InstructionMemory.empty();
        var title = new SyncState.Summary(Intake.Kind.EVENT, "历史报名", CAPTURED);
        var open = new SyncState.Completion(SyncState.Status.OPEN, null);
        var done = new SyncState.Completion(SyncState.Status.DONE, CAPTURED + 500);
        var due = new SyncState.Deadline(DUE, null, false);
        var chat = new SyncState.Item(title, due, done, null, Map.of(ItemRules.Source.QQ, CAPTURED));
        var web = new SyncState.Item(title, due, open, null, Map.of(ItemRules.Source.WEB, CAPTURED));
        var old = LocalSync.open(null, WORKSPACE).observe(Map.of(1L, new LocalSync.NativeItem(chat, null),
                2L, new LocalSync.NativeItem(web, null)), id -> id, rule, memory);
        var first = old.locations().entrySet().stream().filter(entry -> entry.getValue() == 1L).findFirst().orElseThrow().getKey();
        var second = old.locations().entrySet().stream().filter(entry -> entry.getValue() == 2L).findFirst().orElseThrow().getKey();
        var key = "verified action key";
        var alternate = "same form with a different explicit deadline";
        var separate = new SyncState.Item(new SyncState.Summary(Intake.Kind.EVENT, "下周的报名", CAPTURED),
                new SyncState.Deadline(DUE + 86_400_000L, null, false), open, null, web.receipts());
        var nativeItems = Map.of(1L, new LocalSync.NativeItem(chat, null, key), 2L, new LocalSync.NativeItem(web, null, key),
                3L, new LocalSync.NativeItem(separate, null, alternate));
        var prepared = old.prepare(nativeItems, id -> id, rule, memory);
        var canonical = UUID.fromString(LocalSync.restoredAction(WORKSPACE, key).substring("live:sync:".length()));
        var migrated = prepared.outgoing();
        require(old.state().encode().getInt("format") == 3 && migrated.encode().getInt("format") == 4
                && prepared.journal().state().items().size() == 3, "preparing an alias does not change the local baseline before apply");
        var layout = prepared.journal().actionLayout(migrated);
        require(layout.locations().get(canonical) == 1L && layout.transfers().equals(Map.of(2L, 1L))
                && migrated.items().size() == 2 && layout.changed().contains(canonical), "a stable local row keeps its ID while an unrelated action remains");
        var kept = List.of(DuplicateResolution.Pair.of(1L, 2L));
        var protectedState = old.prepare(nativeItems, id -> id, rule, memory, kept);
        require(protectedState.outgoing().items().size() == 3 && protectedState.outgoing().redirects().isEmpty()
                && protectedState.journal().locations().get(first) == 1L && protectedState.journal().locations().get(second) == 2L,
                "a local decision suppresses automatic shared identities only for that pair");
        int[] writes = {0};
        var remoteHead = new SyncExchange.Head("old-device", SyncEnvelope.seal(WORKSPACE, KEY, migrated));
        try {
            SyncExchange.exchange(WORKSPACE, KEY, protectedState.outgoing(), new SyncExchange.Repository() {
                @Override public SyncExchange.Head read() { return remoteHead; }
                @Override public boolean put(String revision, byte[] updated) { writes[0]++; return true; }
            }, incoming -> LocalSync.requireSeparate(protectedState.journal().actionLayout(incoming), kept));
            throw new AssertionError("a conflicting alias from another device was accepted");
        } catch (LocalSync.SeparationConflict expected) {
            require(writes[0] == 0 && protectedState.outgoing().items().size() == 3,
                    "remote aliases in conflict with the local choice fail before either repository or inbox write");
        }
        var changed = new SyncState.Item(title, new SyncState.Deadline(DUE + 60_000L, null, false), open, 30, web.receipts());
        var offline = old.state().edit(ANDROID, Map.of(second, changed), Set.of(), null);
        var combined = migrated.merge(offline);
        var action = combined.items().get(canonical);
        require(action.completion().equals(done) && action.deadline().equals(changed.deadline()) && action.reminderMinutes() == 30
                && action.receipts().keySet().equals(Set.of(ItemRules.Source.QQ, ItemRules.Source.WEB)), "old offline edits and receipts reach the combined action");
        require(combined.sameRevision(offline.merge(migrated))
                && combined.sameRevision(SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, combined))),
                "aliases converge and survive encryption");
        var query = new SavedAgendaQuery("近期报名", new AgendaQuery(Set.of(Intake.Kind.EVENT), Set.of(ItemRules.Source.QQ),
                List.of(), AgendaQuery.Status.ALL, AgendaQuery.Period.THIS_WEEK, AgendaQuery.DateBy.DEADLINE, null, null));
        var withQuery = combined.edit(WINDOWS, Map.of(), Set.of(), null, Map.of(), Map.of(SavedAgendaQuery.key(query.name()), query));
        require(withQuery.sameRevision(SyncState.decode(withQuery.encode())), "saved queries coexist with aliases and source receipts");
        var applied = prepared.journal().applied(combined, layout.locations(), nativeItems, rule, memory);
        require(LocalSync.open(applied.encode(), WORKSPACE).actionReferenceAliases().equals(Map.of(1L, Set.of(first, second))),
                "reopened journal retains references to both retired IDs");
        var adjusted = combined.edit(WINDOWS, Map.of(canonical,
                new SyncState.Item(title, action.deadline(), open, action.reminderMinutes())), Set.of(), null);
        require(adjusted.merge(offline).items().get(canonical).completion().equals(open), "an explicit reopen wins after migration");
        var deleted = combined.edit(WINDOWS, Map.of(), Set.of(canonical), null).merge(offline);
        require(deleted.isDeleted(canonical) && deleted.items().size() == 1 && !deleted.items().containsKey(second)
                && !deleted.encode().toString().contains(title.title()),
                "an old offline edit cannot resurrect a deleted action or bring back its title");
        var oldDelete = old.state().edit(ANDROID, Map.of(), Set.of(second), null);
        require(migrated.merge(oldDelete).items().containsKey(canonical), "deleting the redundant old ID does not delete the active action");
    }

    private static void verifyFutureVersion() throws Exception {
        byte[] header = ByteBuffer.allocate(20).put(new byte[]{'Q', 'H', 'S', 1})
                .putLong(WORKSPACE.getMostSignificantBits()).putLong(WORKSPACE.getLeastSignificantBits()).array();
        byte[] nonce = new byte[12];
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Base64.getUrlDecoder().decode(KEY), "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(header);
        byte[] encoded = cipher.doFinal("{\"format\":999,\"clock\":0,\"items\":[]}".getBytes(StandardCharsets.UTF_8));
        var repo = new MemoryRepository(null);
        repo.payload = ByteBuffer.allocate(header.length + nonce.length + encoded.length).put(header).put(nonce).put(encoded).array();
        try {
            SyncExchange.exchange(WORKSPACE, KEY, initial(), repo);
            throw new AssertionError("expected an update-required error for a newer authenticated file");
        } catch (SyncState.NewerVersion update) {
            require(update.getMessage().contains("更新") && repo.writes == 0, "prompt to update and preserve the remote file");
        }
        try {
            SyncExchange.exchange(WORKSPACE, SyncEnvelope.newRecoveryKey(), initial(), repo);
            throw new AssertionError("expected an authentication error when using the wrong recovery key");
        } catch (SyncEnvelope.KeyMismatch expected) {
            require(repo.writes == 0, "an unauthorized read reveals no format information and writes nothing");
        }
    }

    private static void verifyLocalJournal(SyncState.Item baseline) throws Exception {
        var nativeRules = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
        var memory = InstructionMemory.empty();
        var localItem = new LocalSync.NativeItem(baseline, null);
        var local = LocalSync.open(null, WORKSPACE).observe(Map.of(17L, localItem), id -> id, nativeRules, memory);
        var portableId = local.state().items().keySet().iterator().next();
        var reopened = LocalSync.open(local.encode(), WORKSPACE);
        var redirected = reopened.observe(Map.of(23L, localItem), id -> id == 17 ? 23 : id, nativeRules, memory);
        require(redirected.locations().equals(Map.of(portableId, 23L)) && redirected.state().sameRevision(local.state()),
                "a native merge redirect retains the portable ID after reload");

        var deadline = new SyncState.Deadline(DUE, null, false);
        var remote = redirected.state().edit(ANDROID, Map.of(portableId,
                new SyncState.Item(baseline.summary(), deadline, baseline.completion(), null)), Set.of(), null);
        var applied = redirected.applied(remote, redirected.locations(), Map.of(23L, localItem), nativeRules, memory);
        var done = new SyncState.Completion(SyncState.Status.DONE, CAPTURED + 5_000);
        var nativeEdit = new LocalSync.NativeItem(new SyncState.Item(baseline.summary(), baseline.deadline(), done, null), null);
        var edited = LocalSync.open(applied.encode(), WORKSPACE).observe(Map.of(23L, nativeEdit), id -> id, nativeRules, memory);
        var shared = edited.state().items().get(portableId);
        require(shared.deadline().equals(deadline) && shared.completion().equals(done),
                "preserving a native source date does not overwrite the agreed date on unrelated edits");
        require(edited.observe(Map.of(), id -> id, nativeRules, memory).state().isDeleted(portableId),
                "a disappeared native row exports a tombstone for the same portable ID");

        var schedule = new SyncState.Item(new SyncState.Summary(Intake.Kind.SCHEDULE, baseline.summary().title(), CAPTURED),
                baseline.deadline(), baseline.completion(), null);
        var calendar = SyncFields.apply(new LocalSync.Change(baseline, schedule), null, null, GeneralItems.State.EMPTY,
                false, false, null, false, java.time.ZoneOffset.UTC, CAPTURED);
        require(baseline.deadline().day().equals(calendar.general().allDay()) && calendar.due() == null,
                "reclassifying a date-only restored item preserves its day without inventing a clock time");

        String link = "https://mooc1.chaoxing.com/work/task?courseId=2001&clazzId=8&workId=31";
        String assignment = CourseLinks.assignmentKey(link);
        UUID canonical = LocalSync.assignmentId(WORKSPACE, assignment);
        require(LocalSync.restoredAssignment(WORKSPACE, CourseLinks.assignmentKey(link + "&enc=device-only"))
                        .equals(LocalSync.restoredIdentity(canonical))
                && !canonical.equals(LocalSync.assignmentId(WORKSPACE, CourseLinks.assignmentKey(link.replace("2001", "2002")))),
                "reattachment matches formal identifiers, ignoring transient session data and distinguishing another course");
        var formal = new LocalSync.NativeItem(baseline, assignment);
        var separate = reopened.observe(Map.of(17L, localItem, 23L, formal), id -> id, nativeRules, memory);
        require(LocalSync.savedWorkspace(separate.encode()).equals(WORKSPACE), "workspace remains available for ordinary local capture");
        var joined = separate.observe(Map.of(23L, formal), id -> 23L, nativeRules, memory);
        require(joined.locations().equals(Map.of(canonical, 23L)) && joined.state().isDeleted(portableId),
                "moving old evidence into the canonical row retires only the duplicate portable ID");
    }

    private static void verifyManualDeadlineSource(SyncState.Item baseline) {
        var day = LocalDate.of(2026, 12, 9);
        var sourceDay = new GeneralItems.State("", "", 0, GeneralItems.Status.OPEN, false, null, day);
        var calendar = new GeneralItems.State("", "", 0, GeneralItems.Status.OPEN, false, new GeneralItems.CalendarSlot(day, 0), null);
        var undated = new SyncState.Item(baseline.summary(), new SyncState.Deadline(null, null, false), baseline.completion(), null);
        for (var manual : List.of(new SyncState.Deadline(DUE + 60_000, null, false, true),
                new SyncState.Deadline(null, day.plusDays(1), false, true))) {
            var corrected = new SyncState.Item(baseline.summary(), manual, baseline.completion(), null);
            var received = new LocalSync.Change(baseline, corrected);
            var timed = SyncFields.apply(received, DUE, null, GeneralItems.State.EMPTY,
                    false, false, null, false, ZoneOffset.UTC, CAPTURED);
            var dated = SyncFields.apply(received, null, null, sourceDay, false, false, null, false, ZoneOffset.UTC, CAPTURED);
            var scheduled = SyncFields.apply(received, null, null, calendar, false, false, null, false, ZoneOffset.UTC, CAPTURED);
            require(timed.due() == DUE && dated.due() == null && dated.general().equals(sourceDay) && scheduled.general().equals(calendar)
                    && java.util.Objects.equals(timed.correction().edit().time(), manual.time())
                    && java.util.Objects.equals(dated.correction().edit().time(), manual.time())
                    && timed.correction().equals(dated.correction()),
                    "a synced manual value leaves known source clocks, days and calendar state intact");
            var fresh = SyncFields.apply(new LocalSync.Change(null, corrected), null, null, GeneralItems.State.EMPTY,
                    false, false, null, false, ZoneOffset.UTC, CAPTURED);
            require(fresh.due() == null && fresh.general().deadlineDay() == null && fresh.correction().equals(timed.correction()),
                    "a fresh restore keeps the manual value without inventing an underlying source");

            var withdraw = new LocalSync.Change(corrected, undated);
            var timeCleared = SyncFields.apply(withdraw, timed.due(), timed.correction(), timed.general(),
                    false, false, null, false, ZoneOffset.UTC, CAPTURED);
            var dayCleared = SyncFields.apply(withdraw, dated.due(), dated.correction(), dated.general(),
                    false, false, null, false, ZoneOffset.UTC, CAPTURED);
            var withEvidence = SyncFields.apply(withdraw, null, dated.correction(), sourceDay,
                    true, false, null, false, ZoneOffset.UTC, CAPTURED);
            require(timeCleared.due() == null && timeCleared.correction() == null && dayCleared.general().deadlineDay() == null
                    && dayCleared.correction() == null && withEvidence.general().equals(sourceDay) && withEvidence.correction() == null,
                    "a later uncorrected withdrawal clears a sync-only source and preserves native evidence");
        }
    }

    private static void verifyAgendaDefaults() throws Exception {
        var homework = new AgendaQuery(Set.of(Intake.Kind.HOMEWORK), Set.of(ItemRules.Source.QQ), List.of(),
                AgendaQuery.Status.OPEN, AgendaQuery.Period.NEXT_7_DAYS, AgendaQuery.DateBy.DEADLINE, null, null);
        var events = new AgendaQuery(Set.of(Intake.Kind.EVENT), Set.of(), List.of(),
                AgendaQuery.Status.ALL, AgendaQuery.Period.NEXT_WEEK, AgendaQuery.DateBy.DEADLINE, null, null);
        var scoped = homework.scoped(new AgendaSource(ItemRules.Source.QQ,
                AgendaSource.groupKey(Intake.Source.QQ, "本机群名"), "本机群名"));
        var empty = InstructionMemory.empty();
        var localMemory = new InstructionMemory(List.of(), List.of("仅本机的记忆"));
        var nativeRules = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
        var windows = LocalSync.open(null, WORKSPACE).observe(Map.of(), id -> id, nativeRules,
                localMemory.withAgendaDefault(Intake.Kind.HOMEWORK, homework));
        var android = LocalSync.open(null, WORKSPACE).observe(Map.of(), id -> id, nativeRules,
                empty.withAgendaDefault(Intake.Kind.EVENT, events));
        var combined = windows.state().merge(android.state());
        var encrypted = SyncEnvelope.seal(WORKSPACE, KEY, combined);
        var restored = SyncEnvelope.open(WORKSPACE, KEY, encrypted);
        require(restored.sameRevision(android.state().merge(windows.state())), "encrypted defaults converge by category");
        require(restored.restoreMemory(empty).agendaDefaults().equals(Map.of(Intake.Kind.HOMEWORK, homework, Intake.Kind.EVENT, events))
                && restored.restoreMemory(empty).notes().isEmpty(), "only structured defaults travel");
        require(SyncState.decode(initial().encode()).sameRevision(initial()) && restored.encode().getInt("format") == 2,
                "old states still load and old clients cannot rewrite the new format");
        var scopedMemory = localMemory.withAgendaDefault(Intake.Kind.HOMEWORK, scoped);
        require(LocalSync.open(null, WORKSPACE).observe(Map.of(), id -> id, nativeRules, scopedMemory).state().sameRevision(SyncState.empty())
                && restored.restoreMemory(scopedMemory).agendaDefaults().get(Intake.Kind.HOMEWORK).equals(scoped),
                "a source-specific query stays on its own device and takes precedence there");

        var current = restored.restoreMemory(localMemory);
        var staged = android.applied(restored, Map.of(), Map.of(), nativeRules, localMemory).stageAgendaMemory(current);
        var journal = LocalSync.open(staged.encode(), WORKSPACE);
        require(!staged.agendaReceipt().isBlank() && current.notes().equals(localMemory.notes()), "restoring preserves local notes");
        require(journal.acknowledgeAgendaMemory("older-receipt").observe(Map.of(), id -> id, nativeRules, localMemory)
                .state().sameRevision(restored), "interrupted preference write does not roll back the remote default");
        var cancelled = current.withAgendaDefault(Intake.Kind.HOMEWORK, null);
        var removed = journal.acknowledgeAgendaMemory(staged.agendaReceipt()).observe(Map.of(), id -> id, nativeRules, cancelled).state();
        var roundTrip = SyncState.decode(removed.encode()).merge(combined);
        require(roundTrip.restoreMemory(current).agendaDefaults().equals(Map.of(Intake.Kind.EVENT, events)),
                "clearing a restored default immediately after apply reaches other devices");
        require(roundTrip.restoreMemory(scopedMemory).agendaDefaults().get(Intake.Kind.HOMEWORK).equals(scoped),
                "remote removal leaves a device-specific default in place");
    }

    private static void verifySourceReceipts() throws Exception {
        var baseline = initial();
        var original = baseline.items().get(ITEM);
        var qq = ItemRules.Source.QQ;
        var wechat = ItemRules.Source.WECHAT;
        var course = ItemRules.Source.CHAOXING;
        long messageDay = CAPTURED + 86_400_000;
        long courseDay = messageDay + 86_400_000;
        var windows = baseline.edit(WINDOWS, Map.of(ITEM, new SyncState.Item(original.summary(), original.deadline(),
                original.completion(), null, Map.of(qq, CAPTURED, wechat, messageDay))), Set.of(), null);
        var completed = complete(baseline).items().get(ITEM).completion();
        var android = baseline.edit(ANDROID, Map.of(ITEM, new SyncState.Item(original.summary(), original.deadline(),
                completed, null, Map.of(qq, CAPTURED - 60_000, course, courseDay))), Set.of(), null);
        var merged = windows.merge(android);
        require(merged.sameRevision(android.merge(windows)) && merged.sameRevision(merged.merge(baseline)),
                "platform metadata converges, including when an older device reports no metadata");
        var restored = SyncEnvelope.open(WORKSPACE, KEY, SyncEnvelope.seal(WORKSPACE, KEY, merged)).items().get(ITEM);
        require(restored.receipts().equals(Map.of(qq, CAPTURED - 60_000, wechat, messageDay, course, courseDay))
                && restored.completion().equals(completed) && merged.encode().getInt("format") == 3,
                "encrypted restoral preserves the earliest observed time and separate completion");
        require(windows.edit(WINDOWS, Map.of(), Set.of(ITEM), null).merge(android).isDeleted(ITEM)
                && windows.edit(WINDOWS, Map.of(), Set.of(ITEM), null).encode().getInt("format") == 1,
                "deleting the item drops its platform metadata");

        var kind = Intake.Kind.HOMEWORK;
        var fact = new AgendaQuery.Fact(3, new ItemRules.Facts(kind, original.summary().title(), "", Set.of(), original.deadline().day()),
                original.summary().title(), List.of(), null, completed.time(), true, false, false, false, false, List.of(), restored.receipts());
        for (var source : List.of(qq, wechat, course, ItemRules.Source.WEB)) {
            var query = new AgendaQuery(Set.of(kind), Set.of(source), List.of(), AgendaQuery.Status.ALL,
                    AgendaQuery.Period.ANY, AgendaQuery.DateBy.RECEIVED, null, null);
            boolean expect = source != ItemRules.Source.WEB;
            require(query.find(List.of(fact), CAPTURED, ZoneOffset.UTC).contains(fact) == expect,
                    "platform query works with an empty local evidence list for " + source);
            if (expect) require(query.basis(fact, ZoneOffset.UTC).equals(java.time.Instant.ofEpochMilli(restored.receipts().get(source))
                    .atZone(ZoneOffset.UTC).toLocalDate()), "received date comes from that platform");
        }
        var group = new AgendaSource(qq, AgendaSource.groupKey(Intake.Source.QQ, "本机名册"), "本机名册");
        var scoped = new AgendaQuery(Set.of(kind), Set.of(qq), List.of(), AgendaQuery.Status.ALL,
                AgendaQuery.Period.ANY, AgendaQuery.DateBy.RECEIVED, null, null).scoped(group);
        require(scoped.find(List.of(fact), CAPTURED, ZoneOffset.UTC).isEmpty() && fact.origins().isEmpty(),
                "platform information cannot stand in for a named source or an original");

        var rules = new SyncRules(Intake.Rule.defaults(), ItemRules.empty());
        var memory = InstructionMemory.empty();
        var store = LocalSync.open(null, WORKSPACE);
        var first = new LocalSync.NativeItem(restored, null);
        var second = new LocalSync.NativeItem(original, null);
        var staged = store.observe(Map.of(1L, first, 2L, second), id -> id, rules, memory);
        var combined = staged.observe(Map.of(2L, second), id -> 2L, rules, memory);
        require(combined.receiptIndex().equals(Map.of(2L, restored.receipts())),
                "an observed item merge transfers receipts to its surviving item");
    }

    private static SyncState initial() throws Exception {
        var item = new SyncState.Item(new SyncState.Summary(Intake.Kind.HOMEWORK, "合成样例作业", CAPTURED),
                new SyncState.Deadline(null, LocalDate.of(2026, 11, 29), false), new SyncState.Completion(SyncState.Status.OPEN, null), null);
        var itemRules = ItemRules.response("{\"rules\":[{\"kind\":\"HOMEWORK\",\"title\":\"{course}：{title}\"}]}");
        return SyncState.empty().edit(WINDOWS, Map.of(ITEM, item), Set.of(), new SyncRules(rule(), itemRules));
    }

    private static Intake.Rule rule() {
        var base = new Intake.Rule(EnumSet.of(Intake.Source.QQ, Intake.Source.WECHAT, Intake.Source.IMPORT),
                EnumSet.of(Intake.Kind.EVENT, Intake.Kind.REFERENCE), 36, false, List.of("校园"), Map.of(),
                Map.of(Intake.Source.QQ, List.of("样例课程群")));
        var snapshot = new InstructionPlan.Snapshot(base, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var selected = InstructionPlan.local("汇入国科大在线作业", snapshot).prepare().rule();
        return selected.withWebScopes(Map.of(PRIVATE_FEED, new Intake.Scope(java.util.EnumSet.of(Intake.Kind.SCHEDULE), List.of())));
    }

    private static SyncState complete(SyncState state) {
        var item = state.items().get(ITEM);
        return state.edit(ANDROID, Map.of(ITEM, new SyncState.Item(item.summary(), item.deadline(),
                new SyncState.Completion(SyncState.Status.DONE, CAPTURED + 5_000), item.reminderMinutes())), Set.of(), null);
    }

    private static final class MemoryRepository implements SyncExchange.Repository {
        private byte[] payload;
        private int revision, writes;
        private SyncState beforePut;
        private boolean offline;

        private MemoryRepository(SyncState initial) throws IOException {
            payload = initial == null ? null : SyncEnvelope.seal(WORKSPACE, KEY, initial);
        }

        @Override public SyncExchange.Head read() throws IOException {
            if (offline) throw new IOException("fixture unavailable");
            return payload == null ? null : new SyncExchange.Head(Integer.toString(revision), payload);
        }

        @Override public boolean put(String expected, byte[] bytes) throws IOException {
            writes++;
            if (beforePut != null) {
                payload = SyncEnvelope.seal(WORKSPACE, KEY, beforePut);
                beforePut = null;
                revision++;
            }
            if (!java.util.Objects.equals(payload == null ? null : Integer.toString(revision), expected)) return false;
            payload = bytes;
            revision++;
            return true;
        }
    }

    private interface Attempt { void run() throws Exception; }

    private static void reject(Attempt attempt) throws Exception {
        try { attempt.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError("expected safe rejection");
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }
}
