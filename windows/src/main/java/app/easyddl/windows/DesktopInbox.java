package app.easyddl.windows;

import app.easyddl.core.ActionGuard;
import app.easyddl.core.AgendaActivity;
import app.easyddl.core.ChatSignupChange;
import app.easyddl.core.AgendaUpdate;
import app.easyddl.core.ApprovalReceipts;
import app.easyddl.core.AppDeadlineLearning;
import app.easyddl.core.AppDeadlineRequest;
import app.easyddl.core.AgendaSource;
import app.easyddl.core.IntakeProbe;
import app.easyddl.core.IntakeFeedback;
import app.easyddl.core.ChatGroups;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CalendarCoverage;
import app.easyddl.core.AgendaQuery;
import app.easyddl.core.AgendaHabits;
import app.easyddl.core.AgendaItemAction;
import app.easyddl.core.AgendaItemQuery;
import app.easyddl.core.WorkBrief;
import app.easyddl.core.WorkAttachments;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.AgendaReference;
import app.easyddl.core.AgendaReminder;
import app.easyddl.core.AgendaSelection;
import app.easyddl.core.AgendaStatus;
import app.easyddl.core.AppNotice;
import app.easyddl.core.NotificationReplay;
import app.easyddl.core.SourceCoverage;
import app.easyddl.core.FeedReader;
import app.easyddl.core.FollowedTopic;
import app.easyddl.core.GeneralItems;
import app.easyddl.core.Intake;
import app.easyddl.core.HomeworkPatterns;
import app.easyddl.core.HomeworkNoticeParts;
import app.easyddl.core.HomeworkDates;
import app.easyddl.core.HomeworkMatch;
import app.easyddl.core.ChatNoticeParts;
import app.easyddl.core.HomeworkTiming;
import app.easyddl.core.HomeworkTitle;
import app.easyddl.core.DeadlineBasis;
import app.easyddl.core.DeadlineEdit;
import app.easyddl.core.DuplicateReview;
import app.easyddl.core.DuplicateResolution;
import app.easyddl.core.ItemRules;
import app.easyddl.core.InstructionPlan;
import app.easyddl.core.InstructionMemory;
import app.easyddl.core.SavedAgendaQuery;
import app.easyddl.core.SignupMatch;
import app.easyddl.core.ScheduleMatch;
import app.easyddl.core.NoticeCopies;
import app.easyddl.core.CourseRoster;
import app.easyddl.core.CourseReview;
import app.easyddl.core.CourseDeadlineReview;
import app.easyddl.core.CourseBackfill;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseChecks;
import app.easyddl.core.SubmissionQuestion;
import app.easyddl.core.ReminderSchedule;
import app.easyddl.core.ReminderProgress;
import app.easyddl.core.IntakeConnections;
import app.easyddl.core.Intake.Kind;
import app.easyddl.core.Intake.Rule;
import app.easyddl.core.Intake.Source;
import app.easyddl.core.ModelRules;
import app.easyddl.core.PendingWebsites;
import app.easyddl.core.PublicWebSync;
import app.easyddl.core.PendingWebAddress;
import app.easyddl.core.PastedMessages;
import app.easyddl.core.LocalSync;
import app.easyddl.core.SyncFields;
import app.easyddl.core.SignupDeadlineRepair;
import app.easyddl.core.SyncRules;
import app.easyddl.core.SyncState;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

final class DesktopInbox {
    static final long HOUR = 3_600_000L;
    private static final DateTimeFormatter SAMPLE_DATE = DateTimeFormatter.ofPattern("M月d日");

    enum Channel {
        QQ("QQ", Source.QQ), WECHAT("微信", Source.WECHAT), CHAOXING("学习通", Source.CHAOXING),
        WEB("网页汇入", Source.IMPORT), IMPORT("手动导入", Source.IMPORT), APP("应用通知", Source.APP);

        final String label;
        final Source source;

        Channel(String label, Source source) {
            this.label = label;
            this.source = source;
        }

        @Override public String toString() {
            return label;
        }
    }

    record Input(Channel channel, String origin, String body, long time, Kind chosen, boolean sample, String key,
                 CourseWork courseWork, GeneralItems.Feed feed, String webAddress, Rule intakeRoute, Intake.Candidate imported,
                 String applicationSource) {
        Input(Channel channel, String origin, String body, long time, Kind chosen, boolean sample, String key,
              CourseWork courseWork, GeneralItems.Feed feed, String webAddress, Rule intakeRoute, Intake.Candidate imported) {
            this(channel, origin, body, time, chosen, sample, key, courseWork, feed, webAddress, intakeRoute, imported, "");
        }
        Input(Channel channel, String origin, String body, long time, Kind chosen, boolean sample, String key,
              CourseWork courseWork, GeneralItems.Feed feed, String webAddress) {
            this(channel, origin, body, time, chosen, sample, key, courseWork, feed, webAddress, null, null);
        }
        Input(Channel channel, String origin, String body, long time, Kind chosen, boolean sample, String key) {
            this(channel, origin, body, time, chosen, sample, key, null, null);
        }
        Input(Channel channel, String origin, String body, long time, Kind chosen, boolean sample, String key, CourseWork courseWork) {
            this(channel, origin, body, time, chosen, sample, key, courseWork, null);
        }
        Input(Channel channel, String origin, String body, long time, Kind chosen, boolean sample, String key,
              CourseWork courseWork, GeneralItems.Feed feed) {
            this(channel, origin, body, time, chosen, sample, key, courseWork, feed, null);
        }

        Input withChatRoute(Rule route) {
            return new Input(channel, origin, body, time, chosen, sample, key, courseWork, feed, webAddress, route, imported, applicationSource);
        }

        static Input pasted(Channel channel, PastedMessages.Prepared prepared, PastedMessages.Message message) {
            return new Input(channel, prepared.origin(), message.body(), message.time(), prepared.chosen(), false,
                    null, null, null, null, null, message.candidate());
        }
    }
    record CourseWork(String identity, String legacyIdentity, String title, String status, String deadline, String link) {}
    record WorkDetail(String overview, String prompts, String attachments, Long deadline) {
        WorkDetail(String overview, String prompts, String attachments) { this(overview, prompts, attachments, null); }

        WorkDetail(CoursePreviews.Detail detail) {
            this(detail.work().overview(), detail.work().prompts(), detail.work().attachments(), detail.deadline());
        }

        WorkBrief brief() { return new WorkBrief(overview, prompts, attachments); }
    }
    record Evidence(Channel channel, String origin, String body, long time, String link, String key, boolean approximate, String provenance) {
        Evidence(Channel channel, String origin, String body, long time, String link, String key, boolean approximate) {
            this(channel, origin, body, time, link, key, approximate, "");
        }

        boolean copiedFromWechat() {
            return channel == Channel.WECHAT && savedChatIdentity("wechat-copy", origin, body, time, key);
        }

        Evidence withSource(String source, long received) {
            String updated = AgendaSource.withReceipt(provenance, time, source, received);
            return provenance.equals(updated) ? this : new Evidence(channel, origin, body, time, link, key, approximate, updated);
        }
    }
    record Item(long id, Kind kind, String title, String identity, Long due, String link, long updated,
                boolean done, boolean attention, boolean sample, boolean amended, Long remindedFor, List<Evidence> evidence,
                WorkDetail workDetail, Long completedAt, boolean submitted, GeneralItems.State general, Integer reminderOverride,
                DeadlineEdit.Saved localDeadline) {
        HomeworkDates.Date correctedDeadline() { return DeadlineEdit.corrected(localDeadline); }
    }
    record Result(long id, boolean added, boolean changed, boolean evidenceChanged, List<AgendaSelection.Ref> refs) {
        Result(long id, boolean added, boolean changed) { this(id, added, changed, false); }
        Result(long id, boolean added, boolean changed, boolean evidenceChanged) { this(id, added, changed, evidenceChanged, List.of()); }
        Result withEvidence(String key) {
            return added ? new Result(id, true, changed, evidenceChanged, List.of(new AgendaSelection.Ref(id, key))) : this;
        }
        static Result skipped() {
            return new Result(-1, false, false);
        }
    }

    private final Path path;
    private final ZoneId zone;
    private final Path patternPath;
    private ItemRules itemRules = ItemRules.empty();
    private InstructionMemory instructionMemory = InstructionMemory.empty();
    private AgendaQuery recentAgenda;
    private AgendaSelection agendaSelection;
    private AgendaSelection.Opened recentlyOpened;
    private AgendaItemQuery.Discussion discussion;
    private Map<Long, Long> itemTransfers = Map.of();
    private Map<OriginalPointer, Long> originalTransfers = Map.of();
    private Map<Long, String> transferredSyncProofs = Map.of();
    private Set<DuplicateResolution.Pair> keptApart = Set.of();
    private Map<Long, List<AgendaActivity>> activity = Map.of();
    private HomeworkPatterns.Rules homeworkPatterns = HomeworkPatterns.Rules.empty();
    private volatile List<Item> items = List.of();
    private SourceIntakeHistory sourceIntakeHistory = SourceIntakeHistory.empty();

    /** A recovery performed while loading a damaged inbox file. The original file is always copied aside first. */
    record Recovery(Path backup, int skipped, boolean settingsReset, boolean unreadable) {}
    private Recovery recovery;

    Recovery recovery() { return recovery; }

    SourceIntakeHistory.Input sourceIntakeHistory() { return sourceIntakeHistory.snapshot(); }

    List<CourseDeadlineReview.Gap> courseDeadlineGaps(CourseLinks.Provider provider, long now) {
        long cutoff = CourseReview.cutoff(now, zone);
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        var gaps = new ArrayList<CourseDeadlineReview.Gap>();
        for (var item : items) {
            if (item.done || item.submitted || item.sample || item.kind != Kind.HOMEWORK || item.general.status().sourceClosed()
                    || !CourseDeadlineReview.covers(provider, item.link, item.updated, item.due, cutoff)) continue;
            var reason = CourseDeadlineReview.reason(effectiveDeadline(item, roster), item.attention && item.correctedDeadline() == null);
            if (reason == null || HomeworkMerge.noticeEnvelope(item)) continue;
            var ref = itemRef(item);
            if (ref != null) gaps.add(new CourseDeadlineReview.Gap(ref, item.title, reason, item.link));
        }
        return gaps;
    }

    List<String> deadlinePreviewCourses(CourseLinks.Provider provider, long now, CoursePreviews.Attempts attempts) {
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        return CourseDeadlineReview.previewCourses(provider, courseDeadlineGaps(provider, now), attempts, now,
                gap -> workPreviewPriority(gap.ref().id(), CourseLinks.assignmentKey(gap.assignment()), roster) == CoursePreviews.Priority.DEADLINE);
    }
    private Rule rule = Rule.defaults();
    private List<String> feeds = List.of();
    private List<PendingWebsites.Pending> pendingWebsites = List.of();
    private Set<String> rememberedPublicWebsites = Set.of();
    private boolean calendarAddressPending;
    private List<PendingWebAddress.Entry> pendingWebAddresses = List.of();
    private long nextId = 1;
    private String syncJournal = "";
    private Set<HomeworkTiming.Label> syncedCutoffLabels = Set.of();
    private Map<Long, Map<ItemRules.Source, Long>> syncReceipts = Map.of();
    private Map<Long, Set<String>> syncActionRefs = Map.of();
    private UUID syncWorkspace;
    private record AppSettings(String bindings, String names, AppNotice.Settings decoded) {
        AppSettings(String bindings, String names) { this(bindings, names, decode(bindings, names)); }

        private static AppNotice.Settings decode(String bindings, String names) {
            try { return AppNotice.Settings.read(bindings, names); }
            catch (Exception invalid) { return null; }
        }
    }
    private AppSettings applicationSettings;

    DesktopInbox(Path path, ZoneId zone) throws IOException {
        this.path = path;
        this.zone = zone;
        patternPath = path.toAbsolutePath().resolveSibling("homework-patterns.json");
        try {
            if (Files.size(patternPath) <= 32000) homeworkPatterns = HomeworkPatterns.Rules.read(Files.readString(patternPath));
        } catch (IOException ignored) {}
        var displayRules = directory().resolve("item-rules.json");
        try {
            if (Files.size(displayRules) <= 16_000) itemRules = ItemRules.stored(Files.readString(displayRules));
        } catch (IOException ignored) {}
        applicationSettings = new AppSettings(legacyApplicationFile("application-notifications.json"), legacyApplicationFile("application-notice-names.json"));
        if (Files.exists(path)) {
            read();
            var working = new ArrayList<>(items);
            working.replaceAll(this::repairSignupDeadline);
            working.replaceAll(item -> item.workDetail == null ? item : withCourseDetail(item, item.workDetail, false));
            var transfers = new HashMap<>(HomeworkMerge.attachRestored(working, syncWorkspace, keptApart));
            var events = new HashMap<Long, List<AgendaActivity>>();
            reconcileHomework(working, homeworkPatterns, transfers, null, Map.of(), events);
            working.replaceAll(item -> withHomeworkRevision(item, homeworkRevision(item)));
            if (!working.equals(items)) commitMerged(working, nextId, transfers, events);
        }
    }

    List<Item> items() {
        return items.stream().filter(this::visible).sorted(Comparator.comparing(Item::done)
                .thenComparing(Item::due, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Item::updated, Comparator.reverseOrder())).toList();
    }

    private java.util.stream.Stream<Evidence> recentIntakeEvidence(long since) {
        return items.stream().filter(item -> !item.sample && visible(item)).flatMap(item -> item.evidence.stream())
                .filter(record -> !record.approximate && record.channel != Channel.IMPORT && record.time >= since);
    }

    boolean hasIntakeOriginals(long since) { return recentIntakeEvidence(since).findAny().isPresent(); }

    List<app.easyddl.core.IntakeExamples.Original> intakeOriginals(long since, Set<String> apps) {
        return recentIntakeEvidence(since)
                .sorted(Comparator.comparingLong(Evidence::time).reversed()).limit(app.easyddl.core.IntakeExamples.LIMIT)
                .map(record -> new app.easyddl.core.IntakeExamples.Original(record.channel.source, record.origin, record.body,
                        record.time, agendaReceipts(record, apps).keySet())).toList();
    }

    long recentSourceOriginal(app.easyddl.core.SourceCoverage.Named named) {
        String key = named.key();
        if (key.isEmpty()) return 0;
        var apps = named.source() == Source.APP ? Set.of(named.identity()) : Set.<String>of();
        return items.stream().filter(item -> !item.sample && visible(item) && (named.kind() == null || item.kind == named.kind())).flatMap(item -> item.evidence.stream())
                .filter(record -> !record.approximate && record.channel != Channel.IMPORT && record.channel.source == named.source())
                .filter(record -> agendaReceipts(record, apps).containsKey(key)).mapToLong(Evidence::time).max().orElse(0);
    }

    Set<FollowedTopic> followedTopics(String address, Rule webRule) {
        String sourceKey = AgendaSource.websiteKey(address);
        var matches = new HashMap<FollowedTopic, Long>();
        for (Item item : items) {
            var identity = topicProof(item, webRule, sourceKey);
            if (identity != null) matches.merge(identity, item.id, (first, second) -> first.equals(second) ? first : -1L);
        }
        matches.values().removeIf(id -> id < 0);
        return Set.copyOf(matches.keySet());
    }

    private static FollowedTopic topicProof(Item item, Rule webRule, String sourceKey) {
        if (item.sample || item.kind != Kind.OTHER || item.general.reference().isEmpty() || sourceKey.isEmpty()) return null;
        for (var original : item.evidence) {
            if (original.channel != Channel.WEB || original.approximate) continue;
            var identity = FollowedTopic.fromArticle(item.general, item.link, webRule, sourceKey, original.origin, original.body,
                    original.link, original.time, original.provenance);
            if (identity != null) return identity;
        }
        return null;
    }

    List<AgendaActivity> activity(long id) { return activity.getOrDefault(id, List.of()); }

    private Map<Long, AgendaUpdate> pendingUpdates = Map.of();
    private long updateSequence;

    int updateCount() { return pendingUpdates.size(); }
    List<AgendaUpdate> updates() {
        return pendingUpdates.values().stream().sorted(java.util.Comparator.comparingLong(AgendaUpdate::sequence).reversed()).toList();
    }

    void reviewUpdates(long through) throws IOException {
        if (through <= 0 || pendingUpdates.values().stream().noneMatch(mark -> mark.sequence() <= through)) return;
        commit(items, rule, feeds, pendingWebsites, nextId, itemRules, instructionMemory, recentAgenda, agendaSelection,
                recentlyOpened, discussion, Map.of(), Map.of(), Math.min(through, updateSequence));
    }

    private boolean visible(Item item) {
        return syncOnly(item) || item.evidence.stream().anyMatch(source -> !source.approximate
                && (item.kind != Kind.HOMEWORK || !source.copiedFromWechat() || HomeworkPatterns.announcement(source.body)
                || !HomeworkPatterns.question(source.body) && homeworkPatterns.recognizes(source.body)));
    }

    private static boolean syncOnly(Item item) {
        return LocalSync.isRestoredIdentity(item.identity) && item.evidence.isEmpty();
    }

    SyncState prepareSync(UUID workspace) throws IOException {
        try {
            var local = observeSync(workspace);
            saveSync(local.journal(), items, nextId, new PublicWebSync.Restored(rule, feeds, pendingWebsites, rememberedPublicWebsites),
                    itemRules, instructionMemory, Map.of());
            return local.outgoing();
        } catch (SyncState.NewerVersion update) {
            throw update;
        } catch (Exception failure) {
            throw new IOException("无法准备本机同步数据。", failure);
        }
    }

    SyncState applySync(UUID workspace, SyncState incoming) throws IOException {
        try {
            var prepared = observeSync(workspace);
            var local = prepared.journal();
            var merged = prepared.outgoing().merge(incoming);
            var active = merged.items();
            var actionLayout = local.actionLayout(merged);
            LocalSync.requireSeparate(actionLayout, keptApart);
            var locations = actionLayout.locations();
            var before = local.state().items();
            var working = new LinkedHashMap<Long, Item>();
            for (var item : items) working.put(item.id(), item);
            actionLayout.transfers().forEach((from, to) -> working.put(to, mergeSyncedAction(working.get(to), working.remove(from))));
            locations.entrySet().removeIf(link -> {
                if (!merged.isDeleted(link.getKey())) return false;
                Item item = working.get(link.getValue());
                UUID canonical = item != null && item.kind == Kind.HOMEWORK
                        ? LocalSync.assignmentId(workspace, CourseLinks.assignmentKey(item.link)) : null;
                Long target = canonical == null ? null : locations.get(canonical);
                var destination = canonical == null ? null : active.get(canonical);
                boolean attach = LocalSync.replacesDeletedHomework(link.getKey(), canonical, destination)
                        && !LocalSync.isRestoredIdentity(item.identity) && item.evidence.stream().anyMatch(source -> !source.approximate)
                        && (target == null || LocalSync.isRestoredIdentity(working.get(target).identity));
                if (!attach) working.remove(link.getValue());
                return true;
            });
            long next = nextId;
            long now = System.currentTimeMillis();
            for (var entry : active.entrySet()) {
                boolean rebound = actionLayout.changed().contains(entry.getKey());
                var previous = rebound ? null : before.get(entry.getKey());
                Long id = locations.get(entry.getKey());
                var current = id == null ? null : working.get(id);
                if (entry.getValue().equals(previous) && current != null
                        && !SyncFields.courseCompletionMismatch(entry.getValue(), current.done, current.completedAt, current.submitted)) continue;
                if (id == null) {
                    id = next++;
                    locations.put(entry.getKey(), id);
                }
                var change = new LocalSync.Change(previous, entry.getValue(), merged.usesDeadlineRegisters());
                var replacement = restoreSync(id, entry.getKey(), current, change, now, rebound);
                working.put(id, replacement);
            }
            var rules = merged.rules();
            var nextRule = rules == null ? rule : rules.restoreIntake(rule);
            var websites = PublicWebSync.restore(merged.publicWebsites(), nextRule, feeds, pendingWebsites, rememberedPublicWebsites);
            var nextItems = rules == null ? itemRules : rules.items();
            var nextMemory = merged.restoreMemory(instructionMemory);
            var updated = new ArrayList<>(working.values());
            var synchronizedRules = SyncRules.capture(websites.rule(), nextItems, websites.feeds(), websites.pending(), websites.remembered());
            var journal = local.applied(merged, locations, syncProjection(updated, Set.copyOf(locations.values()), nextItems),
                    synchronizedRules, nextMemory);
            var homeworkTransfers = HomeworkMerge.attachRestored(updated, workspace, keptApart);
            if (!homeworkTransfers.isEmpty()) {
                var targets = Set.copyOf(homeworkTransfers.values());
                updated.replaceAll(item -> targets.contains(item.id) ? withHomeworkRevision(item, homeworkRevision(item)) : item);
                journal = journal.observe(syncProjection(updated, Set.copyOf(locations.values()), nextItems),
                        id -> transferredId(id, homeworkTransfers), synchronizedRules, nextMemory);
            }
            var transfers = new HashMap<>(actionLayout.transfers());
            transfers.putAll(homeworkTransfers);
            saveSync(journal, updated, next, websites, nextItems, nextMemory, transfers);
            return journal.state();
        } catch (SyncState.NewerVersion | LocalSync.SeparationConflict update) {
            throw update;
        } catch (Exception failure) {
            throw new IOException("无法写入本机同步数据。", failure);
        }
    }

    private LocalSync.Prepared observeSync(UUID workspace) throws Exception {
        var local = LocalSync.open(syncJournal, workspace).withCutoffLabels(homeworkPatterns.cutoffLabels());
        return local.prepare(syncProjection(items, Set.copyOf(local.locations().values()), itemRules),
                id -> transferredId(id, itemTransfers),
                SyncRules.capture(rule, itemRules, feeds, pendingWebsites, rememberedPublicWebsites), instructionMemory, keptApart);
    }

    void verifySync(UUID workspace, SyncState incoming) throws Exception {
        if (!keptApart.isEmpty()) LocalSync.requireSeparate(LocalSync.open(syncJournal, workspace).actionLayout(incoming), keptApart);
    }

    private static Item mergeSyncedAction(Item survivor, Item duplicate) {
        var originals = new LinkedHashMap<String, Evidence>();
        survivor.evidence.forEach(evidence -> originals.put(evidence.key, evidence));
        duplicate.evidence.forEach(evidence -> originals.putIfAbsent(evidence.key, evidence));
        var authority = duplicate.link != null && (survivor.link == null || duplicate.general.decidedAt() > survivor.general.decidedAt())
                ? duplicate : survivor;
        boolean survivorOriginal = hasOriginalEvidence(survivor);
        boolean duplicateOriginal = hasOriginalEvidence(duplicate);
        var original = survivorOriginal == duplicateOriginal ? null : survivorOriginal ? survivor : duplicate;
        Long due = original == null ? survivor.due == null ? duplicate.due : survivor.due : original.due;
        var general = original == null ? authority.general : original.general;
        var work = boundWorkDetail(survivor, authority.link);
        if (sameWorkLink(duplicate.link, authority.link)) work = combineWorkDetail(work, duplicate.workDetail);
        return new Item(survivor.id, survivor.kind, survivor.title, survivor.identity, due, authority.link, survivor.updated, survivor.done,
                survivor.attention || duplicate.attention, survivor.sample, survivor.amended, survivor.remindedFor,
                List.copyOf(originals.values()), work, survivor.completedAt, survivor.submitted, general,
                survivor.reminderOverride, survivor.localDeadline);
    }

    private static boolean hasOriginalEvidence(Item item) {
        return item.evidence.stream().anyMatch(evidence -> !evidence.approximate && evidence.time > 0);
    }

    private Map<Long, LocalSync.NativeItem> syncProjection(List<Item> values, Set<Long> tracked, ItemRules rules) {
        var result = new HashMap<Long, LocalSync.NativeItem>();
        var roster = rules.rules().isEmpty() ? null : CourseRoster.read(directory(), System.currentTimeMillis());
        var publishers = PublicWebSync.publicationOrigins(rule, feeds);
        for (var item : values) {
            if (item.sample || !visible(item) && !tracked.contains(item.id)) continue;
            var recovered = recoveredDeadlineBasis(item, rules, roster);
            var date = DeadlineBasis.source(item.due, zone, recovered::date);
            boolean observed = hasOriginalEvidence(item);
            var receipts = new java.util.EnumMap<ItemRules.Source, Long>(ItemRules.Source.class);
            for (var evidence : item.evidence) {
                if (!evidence.approximate && evidence.time > 0 && evidence.channel != Channel.APP) {
                    receipts.merge(ItemRules.Source.valueOf(evidence.channel.name()), evidence.time, Math::min);
                }
            }
            String action = SyncFields.actionKind(item.kind) && item.link != null ? SyncFields.confirmedAction(item.kind, item.link,
                    item.evidence.stream().filter(evidence -> !evidence.approximate)
                            .map(evidence -> new SyncFields.ActionOriginal(evidence.body, evidence.link, evidence.time,
                                    evidence.channel == Channel.WEB ? PublicWebSync.originalOrigin(publishers, evidence.provenance, evidence.time) : "",
                                    evidence.channel == Channel.WEB && SignupMatch.inspected(evidence.origin)))
                            .toList(), zone) : null;
            result.put(item.id, SyncFields.project(item.kind, item.title, item.updated, date, item.localDeadline, observed,
                    SyncFields.sourceWithdrawn(item.general, recovered),
                    item.general, item.done, item.completedAt, item.submitted, item.reminderOverride, item.link,
                    receipts, action, courseSyncOutcome(item)));
        }
        return result;
    }

    private SyncState.CourseOutcome courseSyncOutcome(Item item) {
        if (item.kind != Kind.HOMEWORK || CourseLinks.assignmentKey(item.link) == null) return null;
        long submittedAt = 0;
        long reworkedAt = 0;
        for (var event : activity(item.id)) {
            if (event.source() != ItemRules.Source.CHAOXING) continue;
            if (event.type() == AgendaActivity.Type.SUBMITTED) submittedAt = Math.max(submittedAt, event.at());
            if (event.type() == AgendaActivity.Type.REOPENED) reworkedAt = Math.max(reworkedAt, event.at());
        }
        return SyncFields.courseOutcome(submittedAt, reworkedAt);
    }

    private Item restoreSync(long id, UUID portableId, Item local, LocalSync.Change change, long now, boolean rebound) {
        var remote = change.incoming();
        var summary = remote.summary();
        var applied = SyncFields.apply(change, local == null ? null : local.due, local == null ? null : local.localDeadline,
                local == null ? GeneralItems.State.EMPTY : local.general, local != null && !local.evidence.isEmpty(),
                local != null && local.done, local == null ? null : local.completedAt, local != null && local.submitted, zone, now);
        if (local == null) {
            return new Item(id, summary.kind(), summary.title(), LocalSync.restoredIdentity(portableId), applied.due(), null, summary.collectedAt(),
                    applied.done(), false, false, false, null, List.of(), null, applied.completedAt(), applied.submitted(),
                    applied.general(), remote.reminderMinutes(), applied.correction());
        }
        boolean applySyncedSummary = change.summaryChanged() && syncOnly(local);
        String identity = rebound && LocalSync.isRestoredIdentity(local.identity) ? LocalSync.restoredIdentity(portableId) : local.identity;
        return new Item(id, applySyncedSummary ? summary.kind() : local.kind, change.summaryChanged() ? summary.title() : local.title,
                identity, applied.due(), local.link, applySyncedSummary ? summary.collectedAt() : local.updated, applied.done(),
                local.attention, local.sample, local.amended, local.remindedFor,
                local.evidence, local.workDetail, applied.completedAt(), applied.submitted(), applied.general(),
                change.reminderChanged() ? remote.reminderMinutes() : local.reminderOverride, applied.correction());
    }

    private void saveSync(LocalSync journal, List<Item> updated, long next, PublicWebSync.Restored websites, ItemRules rules,
                          InstructionMemory memory, Map<Long, Long> transfers) throws Exception {
        String encoded = journal.encode();
        if (syncJournal.equals(encoded) && items.equals(updated) && rule.equals(websites.rule()) && itemRules.equals(rules)
                && feeds.equals(websites.feeds()) && pendingWebsites.equals(websites.pending()) && rememberedPublicWebsites.equals(websites.remembered())
                && instructionMemory.equals(memory) && transfers.isEmpty()) return;
        String previous = syncJournal;
        var previousWebsites = rememberedPublicWebsites;
        syncJournal = encoded;
        rememberedPublicWebsites = websites.remembered();
        try {
            commit(updated, websites.rule(), websites.feeds(), websites.pending(), next, rules, memory, recentAgenda, agendaSelection,
                    recentlyOpened, discussion, transfers, Map.of(), 0);
            syncWorkspace = journal.workspace();
            indexSyncReferences(journal);
        } catch (Exception unavailable) {
            syncJournal = previous;
            rememberedPublicWebsites = previousWebsites;
            throw unavailable;
        }
    }

    Map<ItemRules.Source, Long> syncedReceipts(long id) { return syncReceipts.getOrDefault(id, Map.of()); }

    private void indexSyncReferences(LocalSync journal) {
        syncedCutoffLabels = journal.state().cutoffLabels();
        syncReceipts = journal.receiptIndex();
        var refs = new HashMap<Long, Set<String>>();
        journal.actionReferenceAliases().forEach((id, aliases) -> refs.put(id, aliases.stream()
                .map(LocalSync::restoredIdentity).map(DesktopInbox::digest).collect(java.util.stream.Collectors.toUnmodifiableSet())));
        syncActionRefs = Map.copyOf(refs);
    }

    Item item(long id) {
        return items.stream().filter(item -> item.id == id).findFirst().orElse(null);
    }

    boolean importedOriginal(Source source, String origin, String body, long time) {
        var channel = Channel.valueOf(source.name());
        String day = Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toString();
        String key = digest("live:" + pastedKey(channel, limited(origin, 240), day, limited(body, 12_000)));
        return items.stream().anyMatch(item -> item.evidence.stream().anyMatch(evidence -> key.equals(evidence.key)));
    }

    private static String pastedKey(Channel channel, String origin, String day, String body) {
        return channel.name() + '\n' + origin + '\n' + day + '\n' + body;
    }

    List<Long> findOriginal(IntakeProbe.Sample sample) {
        var source = Channel.valueOf(sample.source() == IntakeProbe.Source.COURSE ? "CHAOXING" : sample.source().name());
        String origin = sample.source() == IntakeProbe.Source.WEB && sample.origin().startsWith("https://") ? "" : sample.origin();
        return items.stream().filter(item -> !item.sample && visible(item) && item.evidence.stream().anyMatch(evidence ->
                        !evidence.approximate && evidence.channel == source && evidence.body.equals(sample.body())
                                && (origin.isEmpty() || ChatGroups.key(evidence.origin).equals(ChatGroups.key(origin)))
                                && (sample.sent() == null || Instant.ofEpochMilli(evidence.time).atZone(zone).toLocalDate().equals(sample.sent()))))
                .map(Item::id).limit(2).toList();
    }

    private DeadlineBasis homeworkDeadline(Item item, List<ItemRules.DeadlineMarker> markers) {
        var evidence = deadlineEvidence(item);
        var work = item.workDetail;
        String overview = work == null ? null : work.overview;
        if (work != null && work.deadline == null && item.due != null) {
            Long legacy = HomeworkDates.detailTime(overview, item.updated, zone);
            if (legacy != null && !legacy.equals(item.due) && HomeworkDates.courseDetailTime(evidence, legacy, zone) == null) overview = null;
        }
        return HomeworkDates.explain(evidence, overview, work == null ? null : work.deadline,
                item.updated, zone, markers, homeworkPatterns.timing());
    }

    HomeworkDates.Date recoveredDeadline(Item item, ItemRules rules, CourseRoster roster) {
        return recoveredDeadlineBasis(item, rules, roster).date();
    }

    DeadlineBasis recoveredDeadlineBasis(Item item, ItemRules rules, CourseRoster roster) {
        return item.due == null ? observedDeadline(item, rules, roster) : DeadlineBasis.empty();
    }

    private DeadlineBasis observedDeadline(Item item, ItemRules rules, CourseRoster roster) {
        if (item.sample || item.general.status().awaitingDeadline()) return DeadlineBasis.empty();
        if (item.due == null && item.general.deadlineDay() != null && !item.general.status().sourceClosed()) {
            if (item.kind == Kind.HOMEWORK && item.workDetail != null && item.workDetail.deadline != null
                    && fitsStoredDay(item, item.workDetail.deadline)) {
                var detail = homeworkDeadline(item, List.of());
                if (detail.proofs().stream().anyMatch(proof -> proof.kind() == DeadlineBasis.Kind.COURSE_DETAIL)) return detail;
            }
            return DeadlineBasis.stored(item.general.dateOnlyDeadline());
        }
        boolean learnedSignup = item.kind == Kind.EVENT && item.due == null && homeworkPatterns.knowsSignupDeadline();
        if (item.kind != Kind.HOMEWORK && ((!rules.hasDeadlineMarker(item.kind) && !learnedSignup) || item.attention
                || item.general.allDay() != null || item.general.status().sourceClosed())) return DeadlineBasis.empty();
        var markers = rules.rules().isEmpty() ? List.<ItemRules.DeadlineMarker>of()
                : rules.deadlineMarkers(itemFacts(item, roster, null));
        if (item.kind == Kind.HOMEWORK) return homeworkDeadline(item, markers);
        var originals = deadlineEvidence(item);
        var marked = HomeworkDates.explainMarked(originals, zone, markers);
        if (item.kind == Kind.OTHER && item.due == null
                && marked.date() == null && marked.proofs().isEmpty() && rules.hasApplicationDeadlineMarkers()) {
            return HomeworkDates.explainApplicationMarked(applicationDeadlineEvidence(item), zone, rules, item.kind);
        }
        return learnedSignup && marked.proofs().isEmpty() ? HomeworkTiming.signupDeadline(originals, zone, homeworkPatterns.timing()) : marked;
    }

    private List<HomeworkDates.ApplicationEvidence> applicationDeadlineEvidence(Item item) {
        var settings = applicationSettings.decoded();
        var boundApps = settings == null ? Set.<String>of() : settings.bindings().keySet();
        var evidence = new ArrayList<HomeworkDates.ApplicationEvidence>();
        for (var source : item.evidence) {
            if (source.channel != Channel.APP || source.approximate) continue;
            var original = new HomeworkDates.Evidence(source.body, source.time, ItemRules.Source.APP, "", source.key);
            for (var key : agendaReceipts(source, boundApps).keySet()) {
                evidence.add(new HomeworkDates.ApplicationEvidence(key, original));
            }
        }
        return evidence;
    }

    AppDeadlineLearning.Suggestion suggestApplicationDeadline(AppDeadlineRequest request, long now) {
        var settings = applicationSettings.decoded();
        if (settings == null || !request.available(settings.bindings().get(request.identity()))) return null;
        long since = AppDeadlineLearning.since(now, zone);
        var examples = new ArrayList<AppDeadlineLearning.Example>();
        for (var item : items) {
            if (item.kind != Kind.OTHER || item.sample || item.updated < since) continue;
            for (var original : applicationDeadlineEvidence(item)) {
                examples.add(new AppDeadlineLearning.Example(Long.toString(item.id), original));
            }
        }
        return AppDeadlineLearning.suggest(request.application(), request.topic(), examples, now, zone);
    }

    DeadlineBasis deadlineBasis(Item item, CourseRoster roster) {
        return DeadlineBasis.explain(item.correctedDeadline(), item.due, zone, syncOnly(item),
                () -> observedDeadline(item, itemRules, roster));
    }

    private static List<HomeworkDates.Evidence> deadlineEvidence(Item item) {
        return item.evidence.stream().filter(source -> !source.approximate).map(source -> {
            var platform = ItemRules.Source.valueOf(source.channel.name());
            return new HomeworkDates.Evidence(source.body, source.time, platform,
                    HomeworkTiming.verifiedGroup(platform, source.provenance, source.time), source.key);
        }).toList();
    }

    private Item repairSignupDeadline(Item item) {
        if (item.kind != Kind.EVENT || item.sample || syncedReceipts(item.id).containsKey(ItemRules.Source.WEB)
                || !SignupDeadlineRepair.eligible(generalItem(item)) || !SignupDeadlineRepair.usedWrongField(generalItem(item), deadlineEvidence(item), zone)) return item;
        Long reminded = item.correctedDeadline() == null && Objects.equals(item.remindedFor, item.due) ? null : item.remindedFor;
        return new Item(item.id, item.kind, item.title, item.identity, null, item.link, item.updated, item.done,
                item.attention, item.sample, item.amended, reminded, item.evidence, item.workDetail, item.completedAt,
                item.submitted, item.general, item.reminderOverride, item.localDeadline);
    }

    private HomeworkDates.RevisionDecision homeworkRevision(Item item) {
        return item.kind == Kind.HOMEWORK && !item.sample && !syncOnly(item)
                ? HomeworkDates.revisionDecision(deadlineEvidence(item), zone) : null;
    }

    private static Item withHomeworkRevision(Item item, HomeworkDates.RevisionDecision decision) {
        if (decision == null) return item;
        Long deadline = decision.exactTime();
        boolean amended = item.amended || decision.revised();
        if (Objects.equals(item.due, deadline) && item.attention == decision.conflict() && item.amended == amended) return item;
        return new Item(item.id, item.kind, item.title, item.identity, deadline, item.link, item.updated, item.done,
                decision.conflict(), item.sample, amended, item.remindedFor, item.evidence, item.workDetail, item.completedAt,
                item.submitted, item.general, item.reminderOverride, item.localDeadline);
    }

    private HomeworkDates.Date sourceDeadline(Item item, CourseRoster roster) {
        return DeadlineBasis.source(item.due, zone, () -> recoveredDeadline(item, itemRules, roster));
    }

    HomeworkDates.Date effectiveDeadline(Item item, CourseRoster roster) {
        return DeadlineBasis.effective(item.correctedDeadline(), () -> sourceDeadline(item, roster));
    }

    private Long exactDeadline(Item item, CourseRoster roster) {
        return HomeworkDates.exactTime(null, effectiveDeadline(item, roster));
    }

    ItemRules.Facts itemFacts(Item item, CourseRoster roster, LocalDate date) {
        var sources = EnumSet.noneOf(ItemRules.Source.class);
        var applications = new LinkedHashMap<String, List<String>>();
        var homework = item.kind() == Kind.HOMEWORK ? new ArrayList<HomeworkTitle.Original>() : null;
        var settings = applicationSettings.decoded();
        var boundApps = settings == null ? Set.<String>of() : settings.bindings().keySet();
        String course = "";
        String rosterCourse = "";
        for (var source : item.evidence()) {
            if (source.approximate()) continue;
            sources.add(ItemRules.Source.valueOf(source.channel().name()));
            if (source.channel() == Channel.APP) {
                for (var key : agendaReceipts(source, boundApps).keySet()) {
                    applications.computeIfAbsent(key, ignored -> new ArrayList<>()).add(source.body());
                }
            }
            if (homework != null) {
                homework.add(new HomeworkTitle.Original(source.channel().source, source.origin(), source.body()));
                continue;
            }
            if (source.channel() == Channel.CHAOXING && course.isEmpty()) course = ItemRules.course(source.origin());
            if (roster != null && source.channel() == Channel.QQ && rosterCourse.isEmpty()) {
                String match = roster.courseForGroup(source.origin());
                if (match != null) rosterCourse = match;
            }
        }
        if (homework != null) {
            var facts = HomeworkTitle.resolve(item.title(), roster, homework);
            return new ItemRules.Facts(item.kind(), facts.title(), facts.course(), sources, date, applications, facts.chapter());
        }
        return new ItemRules.Facts(item.kind(), item.title(), course.isEmpty() ? rosterCourse : course, sources, date, applications);
    }

    List<Evidence> previousWechatRecognition() {
        return items.stream().flatMap(item -> item.evidence.stream()).filter(Evidence::approximate)
                .distinct().sorted(Comparator.comparingLong(Evidence::time).reversed()).toList();
    }

    HomeworkPatterns.Rules homeworkPatterns() { return homeworkPatterns; }

    Set<HomeworkTiming.Label> syncedCutoffLabels() { return syncedCutoffLabels; }

    ItemRules itemRules() { return itemRules; }

    InstructionPlan.Snapshot ruleSnapshot() {
        var labels = new LinkedHashMap<String, String>();
        var settings = applicationSettings.decoded();
        if (settings != null) settings.bindings().forEach((identity, binding) -> labels.put(identity, binding.label()));
        // Older profiles could enable capture before writing their first inbox rule.
        boolean implicitDefaults = rule.equals(Rule.defaults()) && settings != null && labels.isEmpty() && Files.notExists(path)
                && Files.notExists(directory().resolve("notifications.enabled"))
                && Files.notExists(directory().resolve("qq-history.preference"))
                && Files.notExists(directory().resolve("wechat-history.preference"));
        return new InstructionPlan.Snapshot(rule, feeds, pendingWebsites, itemRules, instructionMemory.confirmed(),
                calendarAddressPending, pendingWebAddresses, labels, implicitDefaults);
    }

    boolean calendarAddressPending() { return calendarAddressPending; }
    List<PendingWebAddress.Entry> pendingWebAddresses() { return pendingWebAddresses; }

    AgendaQuery recentAgenda() { return recentAgenda; }
    AgendaSelection agendaSelection() { return agendaSelection; }
    AgendaSelection.Opened recentlyOpened() { return recentlyOpened; }
    AgendaSelection.Opened recentlyDiscussed() { return discussion == null ? null : discussion.item(); }
    AgendaItemQuery.Discussion discussion() { return discussion; }

    Item openedItem(long now) {
        return recentlyOpened == null || !recentlyOpened.recent(now) ? null : rememberedItem(recentlyOpened.ref());
    }

    void rememberOpened(long id, long now) throws IOException {
        var ref = itemRef(id);
        if (ref == null || recentlyOpened != null && recentlyOpened.repeated(ref, now)) return;
        commit(items, rule, feeds, pendingWebsites, nextId, itemRules, instructionMemory, recentAgenda, agendaSelection,
                new AgendaSelection.Opened(ref, now), discussion);
    }

    void rememberDiscussed(AgendaSelection.Ref ref, long now, List<AgendaItemQuery.Field> fields) throws IOException {
        if (discussion != null && discussion.repeated(ref, now, fields)) return;
        commit(items, rule, feeds, pendingWebsites, nextId, itemRules, instructionMemory, recentAgenda, agendaSelection,
                recentlyOpened, new AgendaItemQuery.Discussion(new AgendaSelection.Opened(ref, now), fields));
    }

    void rememberAgenda(AgendaQuery query, AgendaSelection selection) throws IOException {
        rememberAgenda(query, selection, null, null);
    }

    boolean rememberAgenda(AgendaQuery query, AgendaSelection selection, AgendaHabits.Candidate habit, LocalDate today) throws IOException {
        var memory = instructionMemory.observeAgenda(habit, today);
        if (!query.equals(recentAgenda) || !selection.equals(agendaSelection) || memory != instructionMemory) {
            commit(items, rule, feeds, pendingWebsites, nextId, itemRules, memory, query, selection, recentlyOpened, discussion);
        }
        return habit != null && habit.suggestedBy(memory, today);
    }

    void rememberAgendaDeparture(AgendaSelection.Ref ref, long now) throws IOException {
        if (agendaSelection == null || recentAgenda == null) return;
        var next = agendaSelection.departing(ref, now);
        if (next != agendaSelection) rememberAgenda(recentAgenda, next);
    }

    void dismissAgendaDefault(AgendaHabits.Candidate habit, LocalDate today) throws IOException {
        writeInstructionMemory(instructionMemory.dismissAgendaDefault(habit, today));
    }

    InstructionPlan agendaDefaultPreview(AgendaHabits.Candidate habit, LocalDate today) {
        return habit.preview(ruleSnapshot(), instructionMemory, today);
    }

    void clearInstructionMemory() throws IOException {
        if (!instructionMemory.isEmpty() || recentAgenda != null || recentlyOpened != null || discussion != null) {
            commit(items, rule, feeds, pendingWebsites, nextId, itemRules, InstructionMemory.empty(), null, null, null, null);
        }
    }

    String editInstructionMemory(InstructionMemory.NoteEdit edit) throws IOException {
        var next = instructionMemory.edit(edit);
        boolean changed = next != instructionMemory;
        writeInstructionMemory(next);
        return edit.result(changed);
    }

    void editSavedQuery(SavedAgendaQuery expected, SavedAgendaQuery updated) throws IOException {
        writeInstructionMemory(instructionMemory.editSavedQuery(expected, updated));
    }

    void followUpdates(SavedAgendaQuery focus) throws IOException {
        writeInstructionMemory(instructionMemory.followUpdates(focus));
    }

    private void writeInstructionMemory(InstructionMemory next) throws IOException {
        if (next != instructionMemory) commit(items, rule, feeds, pendingWebsites, nextId, itemRules, next, recentAgenda, agendaSelection,
                recentlyOpened, discussion);
    }

    boolean applyPlan(InstructionPlan plan, IntakeConnections.Setup preview) throws IOException {
        return applyPlan(plan, preview, List.of());
    }

    boolean applyPlan(InstructionPlan plan, IntakeConnections.Setup preview, List<AppNotice.Change> applications) throws IOException {
        if (!ruleSnapshot().equals(plan.before())) return false;
        var appSettings = applications.isEmpty() ? applicationSettings : changedApplications(applications);
        if (appSettings == null) return false;
        var processing = plan.items() == null ? itemRules : plan.items();
        var memory = plan.remember(preview).retainObservations(instructionMemory);
        commit(items, preview == null ? rule : preview.rule(), preview == null ? feeds : preview.feeds(),
                preview == null ? pendingWebsites : preview.pending(), nextId, processing, memory, recentAgenda, agendaSelection,
                recentlyOpened, discussion, Map.of(), Map.of(), 0, preview == null ? calendarAddressPending : plan.calendarAddressPendingAfter(),
                preview == null ? pendingWebAddresses : plan.pendingWebAddressesAfter(), appSettings);
        return true;
    }

    private String legacyApplicationFile(String name) {
        try { return Files.readString(directory().resolve(name)); }
        catch (IOException absent) { return ""; }
    }

    AppNotice.Settings appNotices() throws IOException {
        if (applicationSettings.decoded() == null) throw new IOException("无法读取应用通知范围。");
        return applicationSettings.decoded();
    }

    private AppSettings changedApplications(List<AppNotice.Change> changes) throws IOException {
        try {
            var next = appNotices().change(changes);
            return next == null ? null : new AppSettings(AppNotice.encode(next.bindings()), new org.json.JSONObject(next.names()).toString(), next);
        } catch (Exception invalid) { throw new IOException("无法保存应用通知范围。", invalid); }
    }

    boolean changeAppNotices(List<AppNotice.Change> changes) throws IOException {
        var next = changedApplications(changes);
        if (next == null) return false;
        commit(items, rule, feeds, pendingWebsites, nextId, itemRules, instructionMemory, recentAgenda, agendaSelection,
                recentlyOpened, discussion, Map.of(), Map.of(), 0, calendarAddressPending, pendingWebAddresses, next);
        return true;
    }

    HomeworkPatterns.Corpus homeworkCorpus() {
        var titles = new ArrayList<String>();
        var notices = new ArrayList<String>();
        var examples = new ArrayList<HomeworkPatterns.Example>();
        var timing = new ArrayList<HomeworkTiming.Sample>();
        long since = LocalDate.now(zone).minusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli();
        for (Item item : items) {
            if (item.sample || item.updated < since) continue;
            if (item.kind == Kind.EVENT && rule.includesKind(Kind.EVENT)) {
                timing.addAll(signupTiming(item, since));
            }
            if (item.kind != Kind.HOMEWORK) continue;
            boolean formal = HomeworkMerge.official(item);
            if (formal) {
                titles.add(item.title);
                Long detail = item.workDetail == null ? null : item.workDetail.deadline;
                if (detail != null && (item.general.status().awaitingDeadline() || !fitsStoredDay(item, detail)
                        || item.due != null && !item.due.equals(detail))) detail = null;
                timing.addAll(HomeworkTiming.samples(CourseLinks.assignmentKey(item.link), deadlineEvidence(item), detail, since, zone));
            }
            for (Evidence source : item.evidence) {
                if (source.time < since || source.approximate || source.channel == Channel.CHAOXING || HomeworkPatterns.question(source.body)) continue;
                notices.add(source.body);
                if (formal) examples.add(new HomeworkPatterns.Example(source.body, item.title));
            }
        }
        return HomeworkPatterns.corpus(notices, titles, examples, timing, zone);
    }

    private List<HomeworkTiming.Sample> signupTiming(Item item, long since) {
        if (item.due == null || item.attention || item.general.status() != GeneralItems.Status.OPEN) return List.of();
        var latest = item.evidence.stream().filter(original -> original.channel == Channel.WEB && !original.approximate
                        && original.time >= since && SignupMatch.inspected(original.origin))
                .max(java.util.Comparator.comparingLong(Evidence::time)).orElse(null);
        if (latest == null) return List.of();
        var proof = SignupMatch.learningPublication(latest.origin, latest.body, latest.link, item.due, latest.time, zone,
                item.general, item.link);
        return proof == null ? List.of() : HomeworkTiming.signupSamples(proof, deadlineEvidence(item), since, zone);
    }

    void saveHomeworkPatterns(HomeworkPatterns.Rules learned) throws Exception {
        Path temporary = Files.createTempFile(directory(), "homework-patterns-", ".tmp");
        try {
            Files.writeString(temporary, learned.json().toString());
            try { Files.move(temporary, patternPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, patternPath, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
        homeworkPatterns = learned;
        var working = new ArrayList<>(items);
        var transfers = new HashMap<Long, Long>();
        var events = new HashMap<Long, List<AgendaActivity>>();
        reconcileHomework(working, learned, transfers, null, Map.of(), events);
        if (!working.equals(items)) {
            working.replaceAll(item -> withHomeworkRevision(item, homeworkRevision(item)));
            commitMerged(working, nextId, transfers, events);
        }
    }

    private Map<Long, Long> reconcileHomework(List<Item> working, HomeworkPatterns.Rules patterns, Map<Long, Long> transfers,
                                              CourseRoster roster, Map<Path, ChatHistory.Saved> observedHistory,
                                              Map<Long, List<AgendaActivity>> events) {
        long now = System.currentTimeMillis();
        CourseRoster known = roster == null ? CourseRoster.read(directory(), now) : roster;
        var groups = ChatHistory.verifiedCourseGroups(rule, known, (source, route) -> {
            Path file = ChatHistory.coverageFile(ChatHistory.historyFile(directory(), source), route, rule.forSource(source));
            var observed = observedHistory.get(file);
            return observed == null ? ChatHistory.read(file) : observed;
        });
        var result = HomeworkMerge.reconcile(working, patterns, transfers, keptApart, groups, CourseReview.cutoff(now, zone), now, zone, rule,
                id -> activity(id).stream().anyMatch(change -> change.type() == AgendaActivity.Type.NOTICE_SPLIT
                        || change.type() == AgendaActivity.Type.NOTICE_STATUS_CHOSEN));
        result.archived().forEach((id, channel) -> recordActivity(events, id,
                new AgendaActivity(AgendaActivity.Type.NOTICE_SPLIT, ItemRules.Source.valueOf(channel.name()), now)));
        return result.redirects();
    }

    Rule rule() {
        return rule;
    }

    Path directory() {
        return path.toAbsolutePath().getParent();
    }

    List<String> feeds() {
        return feeds;
    }

    List<PendingWebsites.Pending> pendingWebsites() { return pendingWebsites; }

    void saveRule(Rule updated) throws IOException {
        saveRule(updated, feeds);
    }

    void saveRule(Rule updated, List<String> sources) throws IOException {
        commit(items, updated, sources, nextId);
    }

    void saveRule(Rule updated, List<String> sources, List<PendingWebsites.Pending> pending) throws IOException {
        commit(items, updated, sources, pending, nextId);
    }

    void saveFeeds(List<String> updated) throws IOException {
        var waiting = PendingWebsites.approve(pendingWebsites, List.of(), updated, updated);
        commit(items, rule, updated, waiting, nextId);
    }

    void editPendingWebsite(String id, boolean retry) throws IOException {
        var waiting = PendingWebsites.edit(pendingWebsites, id, retry);
        if (!pendingWebsites.equals(waiting)) commit(items, rule, feeds, waiting, nextId);
    }

    boolean completeWebsite(PendingWebsites.Attempt result, long now) throws IOException {
        var update = PendingWebsites.complete(rule, feeds, pendingWebsites, result, now);
        if (update == null) return false;
        commit(items, update.rule(), update.feeds(), update.pending(), nextId);
        return update.connected();
    }

    Result capture(Input input) throws IOException {
        return capture(List.of(input)).getFirst();
    }

    Result captureApplication(AppNotice.Binding binding, WindowsNotifications.AppToast notice) throws IOException {
        var input = applicationInput(binding, notice, null);
        return input == null ? Result.skipped() : capture(input);
    }

    NotificationReplay.Check replayApplication(AppNotice.Binding binding, WindowsNotifications.AppSnapshot snapshot,
                                               SourceCoverage.Named named) throws IOException {
        var inputs = snapshot.messages().stream().sorted(java.util.Comparator.comparingLong(WindowsNotifications.AppToast::time))
                .map(message -> applicationInput(binding, message, named.kind())).filter(java.util.Objects::nonNull).toList();
        var saved = capture(inputs);
        int added = (int) saved.stream().filter(Result::added).count();
        var refs = saved.stream().flatMap(result -> result.refs().stream()).toList();
        var outcome = snapshot.partial() ? NotificationReplay.Outcome.PARTIAL : NotificationReplay.Outcome.CHECKED;
        return new NotificationReplay.Check(named.key(), System.currentTimeMillis(), outcome,
                new NotificationReplay.Count(snapshot.messages().size(), added), refs);
    }

    private Input applicationInput(AppNotice.Binding binding, WindowsNotifications.AppToast notice, Intake.Kind requiredKind) {
        var settings = applicationSettings.decoded();
        if (binding == null || settings == null || !binding.equals(settings.bindings().get(binding.identity()))
                || !binding.identity().equals(WindowsApplicationNotices.key(notice.identity()))) return null;
        String body = limited(AppNotice.original(notice.title(), notice.body()), 12_000);
        String origin = binding.context(notice.title());
        var result = binding.probe(origin, body, notice.time(), zone, rule.excludedKeywords());
        var candidate = result.candidate();
        if (requiredKind != null && (candidate == null || candidate.kind() != requiredKind)) return null;
        if (binding.scope().requireAllKeywords()) IntakeFeedback.observe(directory(),
                IntakeFeedback.application(binding, rule, result, origin, body, notice.time()), System.currentTimeMillis());
        if (!result.included()) return null;
        var day = Instant.ofEpochMilli(notice.time()).atZone(zone).toLocalDate();
        String key = applicationDelivery(binding.identity(), day, body);
        return new Input(Channel.APP, origin, body, notice.time(), null, false, key, null, null,
                null, binding.route(rule.excludedKeywords()), candidate, AgendaSource.applicationKey(binding.identity()));
    }

    private static String applicationDelivery(String identity, LocalDate day, String body) {
        return "windows-application:" + digest(identity + '\n' + day + '\n' + body);
    }

    Map<String, Long> agendaReceipts(Evidence evidence, Set<String> knownApps) {
        var receipts = AgendaSource.receipts(evidence.provenance(), evidence.time());
        if (evidence.channel() != Channel.APP || !receipts.isEmpty() || knownApps.isEmpty()) return receipts;
        var day = Instant.ofEpochMilli(evidence.time()).atZone(zone).toLocalDate();
        for (var identity : knownApps) {
            for (int offset = -2; offset <= 2; offset++) {
                if (evidence.key().equals(digest("live:" + applicationDelivery(identity, day.plusDays(offset), evidence.body())))) {
                    return Map.of(AgendaSource.applicationKey(identity), evidence.time());
                }
            }
        }
        return receipts;
    }

    List<Result> capture(List<Input> inputs) throws IOException {
        return capture(inputs, List.of());
    }

    List<Result> capture(List<Input> inputs, List<CalendarCoverage> calendars) throws IOException {
        return capture(inputs, calendars, null, Map.of());
    }

    List<Result> captureChatHistory(List<Input> inputs, Path file, ChatHistory.Saved observed) throws IOException {
        return capture(inputs, List.of(), null, Map.of(file, observed));
    }

    List<Result> captureCourse(List<Input> inputs, CourseRoster roster) throws IOException {
        return capture(inputs, List.of(), roster, Map.of());
    }

    private List<Result> capture(List<Input> inputs, List<CalendarCoverage> calendars, CourseRoster roster,
                                 Map<Path, ChatHistory.Saved> observedHistory) throws IOException {
        ArrayList<Item> working = new ArrayList<>(items);
        ArrayList<Result> results = new ArrayList<>(inputs.size());
        var fragments = new ArrayList<Input>(inputs.size());
        var boundaries = new ArrayList<Integer>(inputs.size());
        var transfers = new HashMap<Long, Long>();
        var events = new HashMap<Long, List<AgendaActivity>>();
        long id = nextId;
        boolean changed = false;
        for (Input input : inputs) {
            for (Input part : chatNoticeInputs(input, working)) {
                Result result = merge(working, part, id, transfers, events);
                fragments.add(part);
                results.add(result);
                changed |= result.added;
                if (result.added && result.id == id) id++;
            }
            boundaries.add(results.size());
        }
        if (!calendars.isEmpty()) {
            var coverage = new HashMap<String, CalendarCoverage>();
            for (var snapshot : calendars) coverage.put(snapshot.sourceKey(), snapshot);
            for (int index = 0; index < working.size(); index++) {
                var old = working.get(index);
                if (old.sample || old.general.calendar() == null) continue;
                var snapshot = coverage.get(old.general.calendar().sourceKey());
                if (snapshot == null) continue;
                var previous = generalItem(old);
                var updated = snapshot.reconcile(previous);
                if (!updated.equals(previous)) {
                    recordActivity(events, old.id, AgendaActivity.transition(previous, updated, snapshot.checkedAt()));
                    working.set(index, new Item(old.id, old.kind, old.title, old.identity, old.due,
                        old.link, old.updated, updated.done(), old.attention, old.sample, old.amended, old.remindedFor,
                        old.evidence, old.workDetail, updated.completedAt(), old.submitted, updated.state(), old.reminderOverride, old.localDeadline));
                }
            }
        }
        if (changed || !working.equals(items)) {
            var redirects = new HashMap<>(transfers);
            var restored = HomeworkMerge.attachRestored(working, syncWorkspace, retainedSeparations(working, keptApart, transfers));
            redirects.putAll(restored);
            transfers.putAll(restored);
            redirects.putAll(reconcileHomework(working, homeworkPatterns, transfers, roster, observedHistory, events));
            var before = new HashMap<Long, Item>();
            for (var item : items) before.put(item.id, item);
            var reconciled = new HashMap<Long, HomeworkDates.RevisionDecision>();
            working.replaceAll(item -> {
                if (item == before.get(item.id)) return item;
                var decision = homeworkRevision(item);
                if (decision != null) reconciled.put(item.id, decision);
                return withHomeworkRevision(item, decision);
            });
            var announced = new java.util.HashSet<Long>();
            for (int index = 0; index < results.size(); index++) {
                var result = results.get(index);
                long target = transferredId(result.id, redirects);
                var decision = reconciled.get(target);
                var old = before.get(target);
                var input = fragments.get(index);
                boolean amended = decision == null ? result.changed : old != null && !decision.conflict()
                        && revisedSince(old, decision) && announced.add(target);
                if (amended && old != null && old.kind == Kind.HOMEWORK && !old.sample) {
                    var prior = AgendaActivity.Moment.known(old.due, old.due == null && !old.attention
                            ? homeworkDeadline(old, List.of()).date() : null);
                    var current = decision == null
                            ? working.stream().filter(item -> item.id == target).findFirst()
                                    .map(item -> AgendaActivity.Moment.known(item.due, null)).orElse(null)
                            : AgendaActivity.Moment.known(decision.exactTime(), decision.date());
                    if (current != null) recordActivity(events, target, new AgendaActivity(AgendaActivity.Type.RESCHEDULED,
                            decision == null ? ItemRules.Source.valueOf(input.channel.name()) : decision.source(),
                            decision == null ? input.time : decision.changedAt(), prior, current));
                }
                results.set(index, new Result(target, result.added, amended && (decision == null || !old.done), result.evidenceChanged,
                        result.refs.stream().map(ref -> ref.at(target)).toList()));
            }
            var previousHistory = sourceIntakeHistory;
            sourceIntakeHistory = previousHistory.observe(items, working.stream().filter(this::visible).toList(), redirects, System.currentTimeMillis());
            try {
                commitMerged(working, id, transfers, events);
            } catch (IOException | RuntimeException unavailable) {
                sourceIntakeHistory = previousHistory;
                throw unavailable;
            }
        }
        if (results.size() == inputs.size()) return results;
        // Callers count deliveries, even when one delivery adds several entries.
        var deliveries = new ArrayList<Result>(inputs.size());
        var priority = java.util.Comparator.comparing(Result::added).thenComparing(Result::changed)
                .thenComparing(Result::evidenceChanged).thenComparing(result -> result.id >= 0);
        int start = 0;
        for (int end : boundaries) {
            var parts = results.subList(start, end);
            var result = parts.stream().max(priority).orElseThrow();
            deliveries.add(new Result(result.id, result.added, result.changed, result.evidenceChanged,
                    parts.stream().flatMap(part -> part.refs.stream()).toList()));
            start = end;
        }
        return deliveries;
    }

    private List<Input> chatNoticeInputs(Input input, List<Item> working) {
        if (input.sample || input.key == null || !ChatGroups.supports(input.channel.source)) return List.of(input);
        boolean notification = input.key.startsWith("windows-notification:");
        boolean history = input.intakeRoute != null && (input.key.startsWith("qq-history:") || input.key.startsWith("wechat-copy:"));
        if (!notification && !history) return List.of(input);
        var parts = ChatNoticeParts.split(input.channel.source, input.origin, input.body, input.time, zone);
        if (parts.isEmpty()) return List.of(input);
        String protocol = input.channel == Channel.QQ ? "qq-history" : "wechat-copy";
        String original = digest("live:" + input.key);
        String legacy = history ? digest("live:" + ChatHistory.legacyEvidenceKey(protocol, input.origin, input.body, input.time)) : null;
        if (!HomeworkNoticeParts.allLinked(parts) && working.stream().anyMatch(item -> item.evidence.stream().anyMatch(evidence -> evidence.key.equals(original)
                || legacy != null && legacy.equals(evidence.key) && evidence.channel == input.channel
                && input.key.equals(ChatHistory.evidenceKey(protocol, evidence.origin, evidence.body, evidence.time))))) {
            return List.of(input);
        }
        return parts.stream().map(part -> {
            String prefix = part.kind() == Kind.HOMEWORK ? ":homework-part:" : ":notice-part:";
            String key = notification ? input.key + prefix + digest(part.body())
                    : ChatHistory.evidenceKey(protocol, input.origin, part.body(), input.time);
            return new Input(input.channel, input.origin, part.body(), input.time, history ? part.kind() : null, false, key,
                    input.courseWork, input.feed, input.webAddress, input.intakeRoute, input.imported);
        }).toList();
    }

    private static void recordActivity(Map<Long, List<AgendaActivity>> events, long id, AgendaActivity event) {
        if (event != null && event.at() > 0) events.computeIfAbsent(id, key -> new ArrayList<>()).add(event);
    }

    private boolean revisedSince(Item old, HomeworkDates.RevisionDecision decision) {
        if (!Objects.equals(old.due, decision.exactTime())) return true;
        if (old.due != null || decision.date() == null) return false;
        var previous = homeworkRevision(old);
        return previous == null || !Objects.equals(previous.date(), decision.date());
    }

    private Result merge(List<Item> working, Input input, long id, Map<Long, Long> transfers,
                         Map<Long, List<AgendaActivity>> events) {
        String body = limited(input.body, 12_000);
        String origin = limited(input.origin, 240);
        if (body.isEmpty()) return Result.skipped();
        boolean automatic = !input.sample && input.key != null;
        Source parsingSource = automatic ? input.channel.source : Source.IMPORT;
        if (automatic && input.intakeRoute == null && input.key.startsWith("windows-notification:")
                && rule.hasExclusiveChatScope(parsingSource)) return Result.skipped();
        Rule routingRule = input.webAddress == null ? rule : rule.forWeb(input.webAddress);
        if (input.intakeRoute != null) {
            if (input.channel != Channel.APP && !rule.acceptsChatRoute(parsingSource, origin, input.intakeRoute)) return Result.skipped();
            routingRule = input.intakeRoute;
        }
        var candidate = candidate(input, parsingSource, origin, body);
        boolean topicArticle = GeneralItems.topicArticle(input.feed);
        boolean calendar = GeneralItems.calendar(input.feed);
        boolean schedulePublication = GeneralItems.schedulePublication(input.feed);
        if (automatic && input.channel != Channel.APP && !topicArticle && !calendar && input.courseWork == null
                && (input.chosen == null || input.chosen == Kind.OTHER)) {
            candidate = Intake.applyTopic(routingRule, parsingSource, origin, body, input.time, zone, candidate);
        }
        boolean newTopic = topicArticle && routingRule.acceptsTopic(parsingSource, origin, body);
        if (candidate == null || automatic && !topicArticle && !GeneralItems.supported(candidate.kind())
                && !routingRule.accepts(parsingSource, candidate.kind(), origin, body)) {
            return Result.skipped();
        }
        Item continued = null;
        if (topicArticle && !newTopic) {
            if (!automatic || input.channel != Channel.WEB || !FollowedTopic.mayContinue(routingRule, origin, body)) return Result.skipped();
            var identity = FollowedTopic.of(input.feed, candidate.link());
            String website = AgendaSource.websiteKey(input.webAddress);
            if (identity == null || !SignupMatch.inspected(origin)) return Result.skipped();
            for (Item possible : working) {
                if (!identity.identifies(possible.general, possible.link) || !identity.equals(topicProof(possible, routingRule, website))) continue;
                if (continued != null) return Result.skipped();
                continued = possible;
            }
            if (continued == null) return Result.skipped();
        }
        if (automatic && candidate.kind() == Kind.HOMEWORK && (input.channel == Channel.WEB || ChatGroups.supports(input.channel.source))
                && Instant.ofEpochMilli(input.time).atZone(zone).toLocalDate().isBefore(LocalDate.now(zone).minusMonths(4))) return Result.skipped();
        if (input.courseWork != null && candidate.due() != null && candidate.due() <= input.time
                && !input.courseWork.status.equals("可补交") && !input.courseWork.status.equals("待重做")) return Result.skipped();

        boolean envelope = !input.sample && candidate.kind() == Kind.HOMEWORK && input.courseWork == null
                && HomeworkMerge.noticeEnvelope(body);
        if (envelope && ChaoxingConnect.assignmentLink(candidate.link())) {
            candidate = new Intake.Candidate(candidate.kind(), candidate.title(), candidate.key(), null, candidate.due(), candidate.isChange());
        }

        String scope = input.sample ? "sample:" : "live:";
        String day = Instant.ofEpochMilli(input.time).atZone(zone).toLocalDate().toString();
        String rawKey = input.key == null ? pastedKey(input.channel, origin, day, body) : input.key;
        String key = digest(scope + rawKey);
        String identity = candidate.key() == null ? null : scope + candidate.key();
        String assignment = !input.sample && candidate.kind() == Kind.HOMEWORK ? CourseLinks.assignmentKey(candidate.link()) : null;
        String restoredAssignment = LocalSync.restoredAssignment(syncWorkspace, assignment);
        boolean webTopic = candidate.kind() == Kind.OTHER && input.feed != null && candidate.key() != null;
        boolean general = GeneralItems.supported(candidate.kind()) || topicArticle || webTopic;
        String actionKey = general && !calendar ? GeneralItems.linkKey(candidate.link()) : null;
        String signupForm = GeneralItems.articleSignup(input.feed);
        String publisher = input.channel == Channel.WEB ? PublicWebSync.publicationOrigin(rule, input.webAddress) : "";
        String restoredAction = syncWorkspace == null || input.sample || candidate.isChange() ? null
                : LocalSync.restoredAction(syncWorkspace, SyncFields.actionKey(candidate.kind(), body,
                        signupForm == null ? candidate.link() : signupForm, input.time, zone, publisher,
                        input.feed != null && input.feed.article() != null && SignupMatch.inspected(origin)));
        boolean topicPreview = candidate.kind() == Kind.REFERENCE && input.feed != null && input.feed.article() == null
                && actionKey != null && !routingRule.forSource(Source.IMPORT).topicKeywords().isEmpty();
        String noticeIdentity = input.courseWork == null ? null : scopedNoticeIdentity(scope, origin, body, input);
        String legacyIdentity = input.courseWork == null ? null : scope + input.courseWork.legacyIdentity;
        String history = rawKey.startsWith("qq-history:") ? "qq-history" : rawKey.startsWith("wechat-copy:") ? "wechat-copy" : "";
        String legacyChatKey = !history.isEmpty() && rawKey.equals(ChatHistory.evidenceKey(history, origin, body, input.time))
                ? digest(scope + ChatHistory.legacyEvidenceKey(history, origin, body, input.time)) : null;
        String sourceKey = input.sample ? "" : input.channel == Channel.APP ? input.applicationSource
                : input.channel == Channel.WEB ? AgendaSource.websiteKey(input.webAddress)
                : !history.isEmpty() ? AgendaSource.groupKey(input.channel.source, origin) : "";
        String article = input.channel == Channel.WEB && assignment != null && input.feed != null && input.feed.article() != null
                ? HomeworkMatch.articleAddress(body) : null;
        Evidence source = new Evidence(input.channel, origin, body, input.time, article == null ? candidate.link() : article,
                key, false).withSource(sourceKey, input.time);
        var approval = input.sample || candidate.kind() != Kind.OTHER ? null
                : reconcileApproval(working, source, sourceKey, input.intakeRoute, transfers, events);
        if (approval != null) return approval;
        var copy = input.sample ? null : NoticeCopies.incoming(candidate, ItemRules.Source.valueOf(input.channel.name()), body, input.time, input.feed);
        var published = !input.sample && input.channel == Channel.WEB ? SignupMatch.incoming(input.feed, body, input.time, zone) : null;
        var forwarded = !input.sample && input.feed == null && candidate.kind() == Kind.EVENT && !candidate.isChange()
                && signupChat(source) ? SignupMatch.forwarded(body, candidate.due(), candidate.link(), input.time, zone) : null;
        int linkedIndex = -1;
        int previewIndex = -1;
        int previewMatches = 0;
        int matchStrength = 0;
        boolean knownFeed = false;
        boolean signupReplay = false;
        boolean copyReplay = false;
        boolean knownProvenanceChanged = false;
        boolean reobservedCourse = false;
        for (int i = 0; i < working.size(); i++) {
            Item old = working.get(i);
            boolean legacyWeb = general && input.feed != null && old.general.equals(GeneralItems.State.EMPTY);
            var knownEvidence = old.evidence.stream().filter(evidence -> key.equals(evidence.key)
                    || legacyChatKey != null && legacyChatKey.equals(evidence.key) && evidence.channel == input.channel
                    && rawKey.equals(ChatHistory.evidenceKey(history, evidence.origin, evidence.body, evidence.time))
                    || legacyWeb && evidence.channel == Channel.WEB && evidence.time == input.time && evidence.body.equals(body)
                    && evidence.origin.equals(origin)).findFirst().orElse(null);
            if (knownEvidence != null) {
                boolean provenanceChanged = false;
                if (!sourceKey.isEmpty() && (!automatic || continued != null && continued.id == old.id
                        || routingRule.accepts(parsingSource, candidate.kind(), origin, body, old.title))) {
                    var updated = knownEvidence.withSource(sourceKey, input.time);
                    if (updated != knownEvidence) {
                        var sources = new ArrayList<>(old.evidence);
                        sources.set(sources.indexOf(knownEvidence), updated);
                        old = withEvidence(old, sources);
                        working.set(i, old);
                        provenanceChanged = true;
                    }
                }
                signupReplay = published != null && old.general.matches(input.feed) && published.equals(publishedSignup(old, published.key()))
                        && published.form().equals(GeneralItems.linkKey(old.link));
                copyReplay = copy != null && copy.page() != null && old.kind == candidate.kind()
                        && NoticeCopies.confirmedRefresh(copy, generalItem(old), copyOriginals(old), input.feed);
                if (general && input.feed != null && (old.general.equals(GeneralItems.State.EMPTY)
                        || GeneralItems.refreshCalendarEvidence(old.general, input.feed)
                        || old.kind == Kind.EVENT && GeneralItems.refreshEventDateEvidence(old.general, input.feed)
                        || signupReplay || copyReplay)) {
                    linkedIndex = i;
                    knownFeed = true;
                    knownProvenanceChanged = provenanceChanged;
                    break;
                }
                reobservedCourse = input.courseWork != null
                        && HomeworkDates.reobservedCourseChange(deadlineEvidence(old), source.body, source.time, zone);
                if (!reobservedCourse) {
                    if (input.courseWork != null) {
                        Item revised = refreshCountdown(old, source);
                        if (revised != old) {
                            working.set(i, revised);
                            return new Result(old.id, false, false, true);
                        }
                    }
                    return new Result(old.id, false, false, provenanceChanged);
                }
                // A course can move the deadline back to a value previously seen in the same assignment.
                linkedIndex = i;
                break;
            }
            if (old.sample != input.sample) continue;
            if (candidate.kind() == Kind.REFERENCE && input.feed != null && old.kind == Kind.OTHER
                    && GeneralItems.sameAnnouncement(old.general, old.link, input.feed, candidate.link())) return new Result(old.id, false, false);
            if (topicArticle && old.kind == Kind.REFERENCE && GeneralItems.sameAnnouncement(old.general, old.link, input.feed, candidate.link())) {
                previewIndex = i;
                previewMatches++;
            }
            if (candidate.kind() != old.kind) continue;
            if (general) {
                if (candidate.kind() == Kind.SCHEDULE) {
                    if ((schedulePublication || calendar && old.general.calendar() != null) && old.general.matches(input.feed)
                            && old.general.publisher().equals(input.feed.publisher())) {
                        linkedIndex = i;
                        matchStrength = 2;
                    } else if (matchStrength == 0 && restoredAction != null && restoredAction.equals(old.identity) && syncOnly(old)) {
                        linkedIndex = i;
                        matchStrength = 1;
                    }
                    continue;
                }
                boolean sameReference = webTopic || topicPreview ? GeneralItems.sameAnnouncement(old.general, old.link, input.feed, candidate.link())
                        : old.general.matches(input.feed);
                boolean restored = restoredAction != null && restoredAction.equals(old.identity) && syncOnly(old);
                int strength = sameReference ? 3
                        : sharesAction(old, actionKey) ? 2
                        : restored || old.sample && identity != null && identity.equals(old.identity) ? 1 : 0;
                if (strength > matchStrength) { linkedIndex = i; matchStrength = strength; }
                else if (strength != 0 && strength == matchStrength) linkedIndex = -1;
            } else if (!old.sample && old.kind == Kind.HOMEWORK) {
                if (envelope) continue;
                String known = CourseLinks.assignmentKey(old.link);
                int strength = restoredAssignment != null && restoredAssignment.equals(old.identity) ? 3
                        : known != null && assignment != null ? CourseLinks.assignmentMatch(known, assignment)
                        : old.identity != null && old.identity.startsWith("live:chaoxing:")
                        && (old.identity.equals(identity) || old.identity.equals(noticeIdentity) || old.identity.equals(legacyIdentity)) ? 2 : 0;
                if (strength > 0 && HomeworkMerge.noticeEnvelope(old)) continue;
                if (strength > matchStrength) { linkedIndex = i; matchStrength = strength; }
                else if (strength != 0 && strength == matchStrength) linkedIndex = -1;
            } else if (sameItem(old, identity, candidate.link())) {
                linkedIndex = i;
            }
        }

        if (linkedIndex < 0 && copy != null) {
            int matching = noticeCopy(working, candidate, copy);
            if (matching >= 0) {
                if (copy.page() == null) {
                    var old = working.get(matching);
                    if (automatic && !routingRule.accepts(parsingSource, candidate.kind(), origin, body, old.title)) return Result.skipped();
                    var sources = new ArrayList<>(old.evidence);
                    sources.add(source);
                    working.set(matching, withEvidence(old, sources));
                    return new Result(old.id, true, false).withEvidence(key);
                }
                linkedIndex = matching;
            }
        }

        if (general) {
            if (linkedIndex < 0 && !input.sample && candidate.kind() == Kind.SCHEDULE) {
                String publication = schedulePublication ? ScheduleMatch.publication(origin, body)
                        : !calendar && input.channel == Channel.WEB && input.feed != null ? ScheduleMatch.previewPublication(body, candidate.link()) : null;
                linkedIndex = schedulePeer(working, candidate, calendar, schedulePublication, publication);
            }
            GeneralItems.Outcome chatOutcome = null;
            if (linkedIndex >= 0 && !input.sample && (input.channel == Channel.QQ || input.channel == Channel.WECHAT)
                    && candidate.kind() == Kind.EVENT && input.feed == null) {
                var prior = working.get(linkedIndex);
                var change = ChatSignupChange.read(candidate, body, input.time, zone);
                if (change != null) {
                    var originals = prior.evidence.stream().filter(record -> !record.approximate)
                            .map(record -> new ChatSignupChange.Original(record.body, record.time, !sourceKey.isEmpty()
                                    && record.channel == input.channel && AgendaSource.receipts(record.provenance, record.time).containsKey(sourceKey)))
                            .toList();
                    chatOutcome = change.resolve(generalItem(prior), originals, input.time, System.currentTimeMillis(), zone);
                }
            }
            if (chatOutcome == null && linkedIndex >= 0 && candidate.kind() == Kind.EVENT && input.feed == null
                    && GeneralItems.unconfirmedDeadlineConflict(generalItem(working.get(linkedIndex)), candidate.due())) linkedIndex = -1;
            var peers = signupPeers(working, published == null ? forwarded : published.key());
            if (linkedIndex < 0 && forwarded != null) {
                var formal = uniquePublication(peers, forwarded);
                if (formal != null) linkedIndex = working.indexOf(formal);
            }
            String relatedTitle = linkedIndex < 0 ? "" : working.get(linkedIndex).title;
            if (continued != null ? linkedIndex < 0 || continued.id != working.get(linkedIndex).id
                    : automatic && !routingRule.accepts(parsingSource, candidate.kind(), origin, body, relatedTitle)) return Result.skipped();
            var duplicates = new ArrayList<Item>();
            var publication = input.sample ? null : ChatSignupChange.publication(input.feed, input.time);
            var signup = calendar || copyReplay || topicArticle ? null : signupMatch(working, linkedIndex, input, candidate, publication, signupReplay);
            var adoption = signup == null ? null : signup.adoption();
            if (input.feed != null && linkedIndex >= 0 && ChatSignupChange.unboundRevision(working.get(linkedIndex).general)
                    && (adoption == null || signup.index() != linkedIndex)) linkedIndex = -1;
            int exact = topicArticle && !copyReplay && previewMatches == 1 ? previewIndex : signup == null ? -1 : signup.index();
            if (exact >= 0 && exact != linkedIndex) duplicates.add(working.get(exact));
            if (published != null && SignupMatch.acceptsPublication(linkedIndex < 0 ? null : generalItem(working.get(linkedIndex)), input.feed, published)
                    && peers.stream().noneMatch(item -> !item.general.matches(input.feed)
                    && publishedSignup(item, published.key()) != null)) {
                for (var peer : peers) if ((linkedIndex < 0 || peer != working.get(linkedIndex)) && !duplicates.contains(peer)
                        && linklessSignup(peer, published.key())) duplicates.add(peer);
            }
            if (copyReplay) duplicates.addAll(olderNoticeCopies(working, working.get(linkedIndex), candidate, copy));
            if (!keptApart.isEmpty() && !duplicates.isEmpty()) {
                var accepted = new ArrayList<Long>();
                if (linkedIndex >= 0) accepted.add(working.get(linkedIndex).id);
                duplicates.removeIf(duplicate -> {
                    if (accepted.stream().anyMatch(idValue -> DuplicateResolution.Pair.blocks(keptApart, idValue, duplicate.id,
                            old -> transferredId(old, transfers)))) return true;
                    accepted.add(duplicate.id);
                    return false;
                });
                if (adoption != null && !accepted.contains(working.get(signup.index()).id)) adoption = null;
            }
            if ((signupReplay || copyReplay) && duplicates.isEmpty()) {
                return new Result(working.get(linkedIndex).id, false, false, knownProvenanceChanged);
            }
            if (linkedIndex < 0 && !duplicates.isEmpty()) linkedIndex = working.indexOf(duplicates.removeFirst());
            Result result = mergeGeneral(working, linkedIndex, id, input, candidate, identity, source, knownFeed, copyReplay,
                    duplicates, events, chatOutcome, adoption);
            for (Item duplicate : duplicates) {
                transfers.put(duplicate.id, result.id);
                working.remove(duplicate);
            }
            return result.withEvidence(key);
        }

        if (linkedIndex < 0) {
            Item fresh = new Item(id, candidate.kind(), candidate.title(), identity, candidate.isChange() ? null : candidate.due(),
                    candidate.link(), input.time, false, candidate.isChange(), input.sample, false, null, List.of(source), null, null,
                    false, GeneralItems.State.EMPTY, null, null);
            working.add(fresh);
            return new Result(id, true, false).withEvidence(key);
        }

        Item old = working.get(linkedIndex);
        if (old.kind == Kind.OTHER && old.general.articleDecision()) {
            var sources = new ArrayList<>(old.evidence);
            sources.add(source);
            working.set(linkedIndex, withEvidence(old, sources));
            return new Result(old.id, true, false).withEvidence(key);
        }
        boolean newer = reobservedCourse || input.time >= old.updated;
        boolean different = candidate.due() != null && !Objects.equals(old.due, candidate.due());
        boolean amend = different && newer && (candidate.isChange() && (old.sample || old.kind != Kind.HOMEWORK)
                || input.courseWork != null && old.due != null);
        Long due = old.due;
        boolean attention = old.attention;
        if (amend || old.due == null && candidate.due() != null && !candidate.isChange()) {
            due = candidate.due();
            attention = false;
        } else if (candidate.isChange() && candidate.due() == null && (old.sample || old.kind != Kind.HOMEWORK)
                || different && !candidate.isChange() && newer) {
            attention = true;
        }
        boolean preferredLink = candidate.link() != null && (input.courseWork != null || amend && !ChaoxingConnect.assignmentLink(old.link));
        String link = old.link == null || preferredLink ? candidate.link() : old.link;
        List<Evidence> sources = new ArrayList<>(old.evidence);
        if (reobservedCourse) sources.replaceAll(evidence -> key.equals(evidence.key) ? source : evidence);
        else if (sources.stream().noneMatch(evidence -> key.equals(evidence.key))) sources.add(source);
        boolean upgradeIdentity = input.courseWork != null && !LocalSync.isRestoredIdentity(old.identity)
                && (!HomeworkMerge.official(old) || candidate.link() != null);
        working.set(linkedIndex, new Item(old.id, old.kind, input.courseWork == null ? old.title : candidate.title(), old.identity == null || upgradeIdentity ? identity : old.identity,
                due, link, Math.max(input.time, old.updated), old.done, attention, old.sample, old.amended || amend,
                old.remindedFor, List.copyOf(sources), boundWorkDetail(old, link), old.completedAt, old.submitted, old.general, old.reminderOverride, old.localDeadline));
        var result = new Result(old.id, true, amend);
        return reobservedCourse ? result : result.withEvidence(key);
    }

    private Result reconcileApproval(List<Item> working, Evidence incoming, String applicationKey, Rule intakeRoute,
                                     Map<Long, Long> transfers, Map<Long, List<AgendaActivity>> events) {
        if (incoming.channel != Channel.APP || applicationKey.isEmpty() || intakeRoute == null) return null;
        var approved = ApprovalReceipts.approved(incoming.body, incoming.time, zone);
        boolean recovering = approved == null;
        if (recovering && !ApprovalReceipts.pending(incoming.body, zone)) return null;
        var settings = applicationSettings.decoded();
        if (settings == null) return null;
        var binding = settings.bindings().values().stream().filter(app -> AgendaSource.applicationKey(app.identity()).equals(applicationKey))
                .findFirst().orElse(null);
        if (binding == null || !binding.route(rule.excludedKeywords()).equals(intakeRoute)
                || !hasVisualTitle(binding.label(), incoming)) return null;
        var bound = Set.of(binding.identity());
        var originals = new ArrayList<ApprovalReceipts.Original>();
        boolean known = false;
        for (var item : working) {
            for (var original : item.evidence) {
                boolean trusted = !item.sample && item.kind == Kind.OTHER && !item.general.status().sourceClosed()
                        && original.channel == Channel.APP && !original.approximate
                        && agendaReceipts(original, bound).containsKey(applicationKey) && hasVisualTitle(binding.label(), original);
                if (incoming.key.equals(original.key)) {
                    if (known || !trusted) return null;
                    known = true;
                }
                if (trusted) {
                    originals.add(new ApprovalReceipts.Original(item.id, applicationKey, original.body, original.time));
                }
            }
        }
        String approvalIdentity = ApprovalReceipts.identityForNotice(incoming.body, zone);
        var split = ApprovalReceipts.split(applicationKey, approvalIdentity, originals, protectedApprovals(transfers, events), zone);
        if (split != null && (recovering ? incoming.time < split.completedAt() : approved.completedAt() == split.completedAt())) {
            var merged = reconcileSplitApproval(working, incoming, known, split, originals, transfers, events);
            if (merged != null) return merged;
        }
        if (known) return null;
        // A late original can be associated with a protected item without changing its status.
        var match = recovering ? ApprovalReceipts.recover(applicationKey, incoming.body, incoming.time, originals, Set.of(), zone)
                : ApprovalReceipts.match(applicationKey, approved, originals, zone);
        if (match == null) return null;
        for (int index = 0; index < working.size(); index++) {
            var item = working.get(index);
            if (item.id != match.itemId()) continue;
            if (!match.settle()) return new Result(item.id, false, false);
            var sources = new ArrayList<>(item.evidence);
            sources.add(incoming);
            boolean preserveStatus = recovering && (activity(item.id).stream().anyMatch(DesktopInbox::approvalHistory)
                    || events.getOrDefault(item.id, List.of()).stream().anyMatch(DesktopInbox::approvalHistory));
            var settled = preserveStatus ? item : withDone(item, true, item.submitted, match.completedAt());
            working.set(index, withEvidence(settled, sources));
            if (!preserveStatus) {
                recordActivity(events, item.id, new AgendaActivity(AgendaActivity.Type.APPROVAL_CONFIRMED, ItemRules.Source.APP, match.completedAt()));
            }
            return new Result(item.id, true, false).withEvidence(incoming.key);
        }
        return null;
    }

    private Set<Long> protectedApprovals(Map<Long, Long> transfers, Map<Long, List<AgendaActivity>> events) {
        var ids = new LinkedHashSet<Long>();
        for (var history : List.of(activity, events)) {
            history.forEach((id, changes) -> {
                if (changes.stream().anyMatch(DesktopInbox::approvalHistory)) ids.add(transferredId(id, transfers));
            });
        }
        return ids;
    }

    private Result reconcileSplitApproval(List<Item> working, Evidence incoming, boolean known, ApprovalReceipts.Split split,
                                          List<ApprovalReceipts.Original> originals, Map<Long, Long> transfers,
                                          Map<Long, List<AgendaActivity>> events) {
        if (DuplicateResolution.Pair.blocks(keptApart, split.pendingItemId(), split.receiptItemId(), id -> transferredId(id, transfers))) return null;
        Item pending = null;
        Item receipt = null;
        for (var item : working) {
            if (item.id == split.pendingItemId()) pending = item;
            else if (item.id == split.receiptItemId()) receipt = item;
        }
        if (pending == null || receipt == null || receipt.done || receipt.submitted || receipt.completedAt != null
                || receipt.localDeadline != null || receipt.reminderOverride != null || receipt.remindedFor != null
                || receipt.due != null || receipt.attention || receipt.amended || receipt.workDetail != null
                || LocalSync.isRestoredIdentity(receipt.identity) || !receipt.general.equals(GeneralItems.State.EMPTY)
                || !activity(receipt.id).isEmpty() || !events.getOrDefault(receipt.id, List.of()).isEmpty()) return null;
        long receiptId = receipt.id;
        if (originals.stream().filter(original -> original.itemId() == receiptId).count() != receipt.evidence.size()) return null;
        var sources = new ArrayList<>(pending.evidence);
        sources.addAll(receipt.evidence);
        if (!known) sources.add(incoming);
        working.set(working.indexOf(pending), withEvidence(withDone(pending, true, pending.submitted, split.completedAt()), sources));
        working.remove(receipt);
        transfers.put(receiptId, pending.id);
        recordActivity(events, pending.id, new AgendaActivity(AgendaActivity.Type.APPROVAL_CONFIRMED, ItemRules.Source.APP, split.completedAt()));
        return new Result(pending.id, !known, false, true).withEvidence(incoming.key);
    }

    private static boolean hasVisualTitle(String appLabel, Evidence original) {
        // Application input preserves the native title separately in its context.
        return original.body.lines().findFirst().filter(title -> !title.isBlank())
                .map(title -> original.origin.equals(appLabel + " · " + title)).orElse(false);
    }

    private static boolean approvalHistory(AgendaActivity event) {
        return event.type().protectsApproval();
    }

    private boolean approvalItem(Item item) {
        if (item.sample || item.kind != Kind.OTHER) return false;
        if (activity(item.id).stream().anyMatch(DesktopInbox::approvalHistory)) return true;
        var settings = applicationSettings.decoded();
        if (settings == null) return false;
        return item.evidence.stream().anyMatch(original -> original.channel == Channel.APP && !original.approximate
                && (ApprovalReceipts.pending(original.body, zone) || ApprovalReceipts.approved(original.body, original.time, zone) != null)
                && settings.names().entrySet().stream().anyMatch(entry -> hasVisualTitle(entry.getValue(), original)
                        && agendaReceipts(original, Set.of(entry.getKey())).containsKey(AgendaSource.applicationKey(entry.getKey()))));
    }

    static Item withEvidence(Item item, List<Evidence> sources) {
        return new Item(item.id, item.kind, item.title, item.identity, item.due, item.link, item.updated, item.done,
                item.attention, item.sample, item.amended, item.remindedFor, List.copyOf(sources), item.workDetail,
                item.completedAt, item.submitted, item.general, item.reminderOverride, item.localDeadline);
    }

    static Item withoutWorkLink(Item item) {
        return new Item(item.id, item.kind, item.title, item.identity, null, null, item.updated, item.done,
                item.attention, item.sample, item.amended, item.remindedFor, item.evidence, boundWorkDetail(item, null),
                item.completedAt, item.submitted, item.general, item.reminderOverride, item.localDeadline);
    }

    static Evidence legacyWorkPart(Evidence original, String body, String link) {
        String protocol = original.channel == Channel.QQ ? "qq-history" : "wechat-copy";
        String key = savedChatIdentity(protocol, original.origin, original.body, original.time, original.key)
                ? digest("live:" + ChatHistory.evidenceKey(protocol, original.origin, body, original.time))
                : digest("legacy-homework-part:" + original.key + '\n' + body);
        return new Evidence(original.channel, original.origin, body, original.time, link, key, false, original.provenance);
    }

    private int noticeCopy(List<Item> working, Intake.Candidate candidate, NoticeCopies.Proof copy) {
        int found = -1;
        for (var item : noticePeers(working, candidate, copy)) {
            var originals = copyOriginals(item);
            if (NoticeCopies.competingPublication(copy, generalItem(item), originals, zone)) return -1;
            if (!NoticeCopies.matches(copy, generalItem(item), originals, zone)) continue;
            if (found >= 0) return -1;
            found = working.indexOf(item);
        }
        return found;
    }

    private int schedulePeer(List<Item> items, Intake.Candidate candidate, boolean calendar, boolean confirmed, String publication) {
        var key = ScheduleMatch.key(candidate.title(), candidate.link(), candidate.due());
        if (key == null && publication == null) return -1;
        int match = -1;
        for (int index = 0; index < items.size(); index++) {
            var item = items.get(index);
            if (item.sample || item.kind != Kind.SCHEDULE) continue;
            if ((key == null || !key.equals(ScheduleMatch.key(item.title, item.link, item.due))) && item.evidence.stream()
                    .noneMatch(source -> !source.approximate && (key != null && ScheduleMatch.original(key, source.body, source.link, source.time, zone)
                            || source.channel == Channel.WEB && ScheduleMatch.samePublication(publication, confirmed, source.origin, source.body, source.link)))) continue;
            if (match >= 0 || calendar && item.general.calendar() != null) return -1;
            match = index;
        }
        return match;
    }

    private List<Item> olderNoticeCopies(List<Item> working, Item anchor, Intake.Candidate candidate, NoticeCopies.Proof copy) {
        var matches = new ArrayList<Item>();
        for (var peer : noticePeers(working, candidate, copy)) {
            if (peer.id == anchor.id) continue;
            var originals = copyOriginals(peer);
            if (NoticeCopies.competingPublication(copy, generalItem(peer), originals, zone)) return List.of();
            if (NoticeCopies.whollyForwarded(copy, generalItem(peer), originals, zone)) matches.add(peer);
        }
        return matches;
    }

    private static List<Item> noticePeers(List<Item> working, Intake.Candidate candidate, NoticeCopies.Proof copy) {
        var peers = new ArrayList<Item>();
        for (var item : working) {
            if (item.sample || item.kind != candidate.kind() || !item.title.equals(candidate.title())
                    || item.evidence.stream().noneMatch(source -> source.time >= copy.observedAt() - NoticeCopies.WINDOW
                            && source.time <= copy.observedAt() + NoticeCopies.WINDOW)) continue;
            if (peers.size() == NoticeCopies.MAX_PEERS) return List.of();
            peers.add(item);
        }
        return peers;
    }

    private static List<NoticeCopies.Original> copyOriginals(Item item) {
        return item.evidence.stream().filter(source -> !source.approximate).map(source -> new NoticeCopies.Original(
                ItemRules.Source.valueOf(source.channel.name()), source.body, source.link, source.time, source.channel == Channel.WEB
                && NoticeCopies.verifiedPage(item.general, source.origin, source.link))).toList();
    }

    private Item refreshCountdown(Item item, Evidence incoming) {
        var sources = new ArrayList<>(item.evidence);
        for (int i = 0; i < sources.size(); i++) {
            var previous = sources.get(i);
            if (!incoming.key.equals(previous.key) || !HomeworkDates.newerCountdown(previous.body, previous.time,
                    incoming.body, incoming.time, zone)) continue;
            sources.set(i, incoming);
            return withEvidence(item, sources);
        }
        return item;
    }

    private static boolean sharesAction(Item item, String key) {
        return key != null && (key.equals(GeneralItems.linkKey(item.link))
                || item.evidence.stream().anyMatch(source -> key.equals(GeneralItems.linkKey(source.link))));
    }

    private record SignupTarget(int index, ChatSignupChange.Adoption adoption) {}

    private SignupTarget signupMatch(List<Item> working, int parent, Input input, Intake.Candidate candidate,
                                     ChatSignupChange.Publication publication, boolean replay) {
        String key = GeneralItems.linkKey(GeneralItems.articleSignup(input.feed));
        if (key == null) return null;
        Long due = candidate.due() != null || parent < 0 ? candidate.due() : working.get(parent).due;
        SignupTarget found = null;
        for (int index = 0; index < working.size(); index++) {
            Item item = working.get(index);
            if (item.sample != input.sample || item.kind != Kind.EVENT || !sharesAction(item, key)) continue;
            var adoption = publicationMatch(publication, item);
            if (index == parent && adoption == null) continue;
            if (found != null || (adoption == null && (replay || ChatSignupChange.unboundRevision(item.general)
                    || !GeneralItems.canJoinSignup(generalItem(item), due)))) return null;
            found = new SignupTarget(index, adoption);
        }
        return found;
    }

    private ChatSignupChange.Adoption publicationMatch(ChatSignupChange.Publication publication, Item item) {
        if (publication == null || !ChatSignupChange.unboundRevision(item.general)) return null;
        var originals = item.evidence.stream()
                .filter(source -> !source.approximate && (source.channel == Channel.QQ || source.channel == Channel.WECHAT))
                .map(source -> new ChatSignupChange.Original(source.body, source.time, false)).toList();
        return publication.match(generalItem(item), originals, zone);
    }

    private static GeneralItems.Item generalItem(Item item) {
        return new GeneralItems.Item(item.due, item.link, item.done, item.attention, item.completedAt, item.general);
    }

    private static boolean signupChat(Evidence evidence) {
        return !evidence.approximate && (evidence.channel == Channel.QQ || evidence.channel == Channel.WECHAT || evidence.channel == Channel.IMPORT);
    }

    private static List<Item> signupPeers(List<Item> items, SignupMatch.Key key) {
        if (key == null) return List.of();
        var peers = items.stream().filter(item -> !item.sample && item.kind == Kind.EVENT && Objects.equals(item.due, key.deadline()))
                .limit(SignupMatch.MAX_PEERS + 1L).toList();
        return peers.size() > SignupMatch.MAX_PEERS ? List.of() : peers;
    }

    private SignupMatch.Published publishedSignup(Item item, SignupMatch.Key key) {
        if (item.general.reference().isEmpty() || item.general.status() != GeneralItems.Status.OPEN
                || item.attention || !Objects.equals(item.due, key.deadline())) return null;
        Evidence latest = null;
        for (var evidence : item.evidence) {
            if (evidence.channel == Channel.WEB && !evidence.approximate && SignupMatch.inspected(evidence.origin)
                    && (latest == null || evidence.time >= latest.time)) latest = evidence;
        }
        if (latest == null) return null;
        var proof = SignupMatch.stored(latest.origin, latest.body, latest.link, item.due, latest.time, zone);
        return proof != null && proof.key().equals(key) ? proof : null;
    }

    private Item uniquePublication(List<Item> peers, SignupMatch.Key key) {
        Item found = null;
        for (var peer : peers) {
            var proof = publishedSignup(peer, key);
            if (proof == null) continue;
            if (found != null || proof.form() == null || !proof.form().equals(GeneralItems.linkKey(peer.link))) return null;
            found = peer;
        }
        return found;
    }

    private boolean linklessSignup(Item item, SignupMatch.Key key) {
        return item.link == null && !item.attention && GeneralItems.canJoinSignup(generalItem(item), key.deadline())
                && !item.evidence.isEmpty() && item.evidence.stream().allMatch(evidence -> signupChat(evidence)
                        && key.equals(SignupMatch.forwarded(evidence.body, item.due, evidence.link, evidence.time, zone)));
    }

    private Result mergeGeneral(List<Item> working, int index, long id, Input input, Intake.Candidate candidate, String identity,
                                Evidence evidence, boolean knownFeed, boolean copyReplay, List<Item> duplicates,
                                Map<Long, List<AgendaActivity>> events, GeneralItems.Outcome chatOutcome, ChatSignupChange.Adoption adoption) {
        Item old = index < 0 ? null : working.get(index);
        boolean calendar = GeneralItems.calendar(input.feed);
        if (old == null && (calendar || GeneralItems.schedulePublication(input.feed))
                && input.feed.article().noticeStatus() == GeneralItems.Status.CANCELLED) return Result.skipped();
        GeneralItems.Item previous = old == null ? null : generalItem(old);
        for (var duplicate : duplicates) previous = GeneralItems.combineEvidence(previous, generalItem(duplicate));
        if (adoption != null) previous = adoption.beforePublication(previous);
        long now = System.currentTimeMillis();
        var outcome = chatOutcome != null ? chatOutcome : copyReplay ? new GeneralItems.Outcome(previous, false)
                : GeneralItems.apply(previous, candidate, evidence.body, input.feed, input.time, now);
        var resolved = outcome.item();
        boolean replacedClock = resolved.replacedClock(previous);
        if (old != null && !old.sample && input.feed != null) {
            boolean publisherTime = replacedClock || old.general.status().awaitingDeadline() || old.general.deadlineDay() != null
                    || candidate.kind() != Kind.EVENT && resolved.state().articleDecision();
            var change = AgendaActivity.transition(previous, resolved, publisherTime ? input.time : now);
            if (change != null && replacedClock && change.before() == null) {
                change = change.withPreviousDate(recoveredDeadline(old, itemRules, CourseRoster.read(directory(), now)));
            }
            recordActivity(events, old.id, change);
        } else if (chatOutcome != null) {
            var change = AgendaActivity.transition(previous, resolved, input.time, ItemRules.Source.valueOf(input.channel.name()));
            if (change != null && change.before() == null) {
                change = change.withPreviousDate(recoveredDeadline(old, itemRules, CourseRoster.read(directory(), now)));
            }
            recordActivity(events, old.id, change);
        }
        if (old == null) {
            working.add(new Item(id, candidate.kind(), candidate.title(), identity, resolved.due(), resolved.link(), input.time,
                    resolved.done(), resolved.attention(), input.sample, false, null, List.of(evidence), null,
                    resolved.completedAt(), false, resolved.state(), null, null));
            return new Result(id, true, false);
        }
        var sources = new ArrayList<>(old.evidence);
        for (var duplicate : duplicates) sources.addAll(duplicate.evidence);
        if (!knownFeed) sources.add(evidence);
        long updated = outcome.alert() || replacedClock ? Math.max(old.updated, input.time) : old.updated;
        boolean titleFromArticle = GeneralItems.topicArticle(input.feed);
        boolean calendarUpdate = calendar && !resolved.equals(previous) && resolved.state().status() != GeneralItems.Status.CANCELLED;
        boolean firstPublisherTitle = old.general.publisher().isEmpty() && !resolved.state().publisher().isEmpty()
                && resolved.state().status() == GeneralItems.Status.OPEN
                || old.general.reference().isEmpty() && GeneralItems.articleSignup(input.feed) != null;
        var local = old.localDeadline;
        var reminderOverride = old.reminderOverride;
        for (var duplicate : duplicates) {
            local = DeadlineEdit.Saved.newer(local, duplicate.localDeadline);
            if (reminderOverride == null) reminderOverride = duplicate.reminderOverride;
        }
        var correction = DeadlineEdit.corrected(local);
        Long effective = correction == null ? resolved.due() : correction.exactTime();
        Long reminded = (outcome.alert() || replacedClock) && correction == null ? null : old.remindedFor;
        if (effective != null && duplicates.stream().anyMatch(duplicate -> effective.equals(duplicate.remindedFor))) reminded = effective;
        var combined = new Item(old.id, candidate.kind(), firstPublisherTitle || titleFromArticle || calendarUpdate ? candidate.title() : old.title,
                titleFromArticle ? identity : old.identity, resolved.due(), resolved.link(), updated,
                resolved.done(), resolved.attention(), old.sample, false, reminded,
                List.copyOf(sources), null, resolved.completedAt(), false, resolved.state(),
                reminderOverride, local);
        if (copyReplay && effective == null && correction == null && duplicates.stream().anyMatch(duplicate -> duplicate.remindedFor != null)) {
            Long recovered = exactDeadline(combined, CourseRoster.read(directory(), now));
            if (recovered != null && duplicates.stream().anyMatch(duplicate -> recovered.equals(duplicate.remindedFor))) {
                combined = withReminder(combined, recovered);
            }
        }
        working.set(index, combined);
        return new Result(old.id, !knownFeed, outcome.alert(), !duplicates.isEmpty());
    }

    private Intake.Candidate candidate(Input input, Source source, String origin, String body) {
        if (input.imported != null) return input.imported;
        if (input.feed != null && input.feed.article() != null) return input.feed.article().candidate();
        if (input.courseWork == null) {
            var parsed = Intake.parse(source, origin, body, input.time, zone, input.chosen);
            if (input.chosen == null && (parsed == null || parsed.kind() == Kind.OTHER)
                    && homeworkPatterns.recognizes(body) && !HomeworkPatterns.question(body)) {
                return Intake.parse(source, origin, body, input.time, zone, Kind.HOMEWORK);
            }
            return parsed;
        }
        CourseWork work = input.courseWork;
        Long deadline = work.deadline.isEmpty() ? null : HomeworkDates.listTime(work.status + "\n截止时间 " + work.deadline, input.time, zone);
        return new Intake.Candidate(Kind.HOMEWORK, work.title, work.identity, work.link, deadline, false);
    }

    private String scopedNoticeIdentity(String scope, String origin, String body, Input input) {
        String identity = Intake.parse(Source.CHAOXING, origin, body, input.time, zone, Kind.HOMEWORK).key();
        return identity == null ? null : scope + identity;
    }

    private static boolean sameItem(Item old, String identity, String incoming) {
        if (identity != null && identity.equals(old.identity)) return true;
        if (incoming == null || !incoming.equals(old.link)) return false;
        if (old.kind == Kind.OTHER) return GeneralItems.linkKey(incoming) != null;
        String address = URI.create(incoming).getPath();
        return old.kind != Kind.HOMEWORK || address != null && address.length() > 1;
    }

    void setDone(long id, boolean done) throws IOException {
        var item = item(id);
        if (item == null || item.submitted || item.done == done || item.general.status().sourceClosed()) return;
        setManualStatus(Set.of(id), done);
    }

    private void setManualStatus(Set<Long> ids, boolean done) throws IOException {
        long now = System.currentTimeMillis();
        var events = new HashMap<Long, List<AgendaActivity>>();
        var updated = items.stream().map(item -> {
            if (!ids.contains(item.id)) return item;
            var result = withDone(item, done, false, now);
            if (item.done && !result.done && approvalItem(item)) {
                recordActivity(events, item.id, new AgendaActivity(AgendaActivity.Type.MANUAL_REOPENED_APPROVAL, ItemRules.Source.APP, now));
            }
            if (item.done != result.done && HomeworkMerge.noticeEnvelope(item)) {
                recordActivity(events, item.id, new AgendaActivity(AgendaActivity.Type.NOTICE_STATUS_CHOSEN, ItemRules.Source.IMPORT, now));
            }
            return result;
        }).toList();
        commitMerged(updated, nextId, Map.of(), events);
    }

    static Item withDone(Item item, boolean done, boolean submitted, long now) {
        if (item.general.status().sourceClosed()) return item;
        if (item.done == done && item.submitted == submitted) return item;
        Long reminded = !done && item.submitted ? null : item.remindedFor;
        return new Item(item.id, item.kind, item.title, item.identity, item.due, item.link,
                item.updated, done, item.attention, item.sample, item.amended, reminded, item.evidence,
                item.workDetail, done ? item.completedAt == null ? now : item.completedAt : null, submitted, item.general, item.reminderOverride, item.localDeadline);
    }

    Set<String> reviewCourses(CourseLinks.Provider provider, long now) {
        long cutoff = CourseReview.cutoff(now, zone);
        var courses = new java.util.TreeSet<String>();
        for (var item : items) {
            if (item.sample || item.kind != Kind.HOMEWORK) continue;
            String course = CourseReview.target(provider, item.link, item.updated, item.due, cutoff);
            if (course != null) courses.add(course);
        }
        return Set.copyOf(courses);
    }

    void recordCourseChecks(CourseLinks.Provider provider, List<CourseBackfill.Work> rows, long now) throws IOException {
        if (rows == null || rows.isEmpty()) return;
        long cutoff = CourseReview.cutoff(now, zone);
        var assignments = new LinkedHashSet<String>();
        var events = new HashMap<Long, List<AgendaActivity>>();
        for (var item : items) {
            if (item.sample || item.kind != Kind.HOMEWORK
                    || CourseReview.target(provider, item.link, item.updated, item.due, cutoff) == null) continue;
            String key = CourseLinks.assignmentKey(item.link);
            if (key == null) continue;
            assignments.add(key);
            if (item.submitted && !hasCourseSubmission(item) && CourseChecks.rowReceipt(provider, key, rows) != null) {
                var previous = CourseChecks.detail(directory(), provider, item.link, now, zone, null).receipt();
                if (previous != null && previous.status() == CourseChecks.Status.SUBMITTED) {
                    recordCourseActivity(events, item.id, AgendaActivity.Type.SUBMITTED, previous.checkedAt());
                }
            }
        }
        if (!events.isEmpty()) commitMerged(items, nextId, Map.of(), events);
        CourseChecks.record(directory(), provider, assignments, rows, now, zone);
    }

    Set<String> reviewChatCourseNotices(Map<String, String> checkedGroups, long now) {
        if (checkedGroups.isEmpty()) return Set.of();
        long cutoff = CourseReview.cutoff(now, zone);
        var courses = new LinkedHashSet<String>();
        for (var item : items) {
            if (!item.sample && item.kind == Kind.HOMEWORK && item.updated >= cutoff && CourseLinks.assignmentKey(item.link) == null) {
                courses.addAll(verifiedChatClasses(item, checkedGroups, cutoff));
            }
        }
        return Set.copyOf(courses);
    }

    static Set<String> verifiedChatClasses(Item item, Map<String, String> checkedGroups, long cutoff) {
        var classes = new LinkedHashSet<String>();
        for (var source : item.evidence) {
            String target = verifiedChatClass(source, checkedGroups, cutoff);
            if (target != null) classes.add(target);
        }
        return classes;
    }

    static String verifiedChatClass(Evidence source, Map<String, String> checkedGroups, long cutoff) {
        if (!ChatGroups.supports(source.channel.source) || source.approximate || source.time < cutoff) return null;
        String group = AgendaSource.groupKey(source.channel.source, source.origin);
        String target = checkedGroups.get(group);
        return target != null && AgendaSource.receipts(source.provenance, source.time).containsKey(group) ? target : null;
    }

    CourseBackfill.Target courseBackfillTarget(long id, Map<String, String> checkedGroups, long now) {
        long cutoff = CourseReview.cutoff(now, zone);
        return CourseBackfill.reviewTarget(HomeworkMerge.backfillLocals(items, homeworkPatterns, cutoff, checkedGroups), id, zone, now);
    }

    Map<Long, String> courseNoticeKeys(CourseBackfill.Target target, Map<String, String> checkedGroups, String scope, long now) {
        long cutoff = CourseReview.cutoff(now, zone);
        var targets = CourseBackfill.reviewTargets(HomeworkMerge.backfillLocals(items, homeworkPatterns, cutoff, checkedGroups), zone, now);
        var keys = new LinkedHashMap<Long, String>();
        for (var item : items) {
            if (target.equals(targets.get(item.id)) && visible(item)) keys.put(item.id, courseNoticeKey(item, target, scope));
        }
        return keys;
    }

    String courseNoticeKey(Item item, CourseBackfill.Target target, String scope) {
        String evidence = item.evidence.stream().map(source -> source.key + '\t' + source.provenance)
                .sorted().collect(java.util.stream.Collectors.joining("\n"));
        return CourseProgress.hash(target.provider().name() + '\n' + target.course() + '\n' + item.id + '\n'
                + item.updated + '\n' + item.title + '\n' + item.due + '\n' + homeworkPatterns.fingerprint() + '\n' + scope + '\n' + evidence);
    }

    boolean bindCourseBackfill(List<CourseBackfill.Work> rows) throws IOException {
        return bindCourseBackfill(rows, Map.of());
    }

    boolean bindCourseBackfill(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups) throws IOException {
        return bindCourseBackfill(rows, checkedGroups, true);
    }

    boolean bindCourseBackfill(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups, boolean completeRun) throws IOException {
        return !bindCourseBackfillRefs(rows, checkedGroups, completeRun).isEmpty();
    }

    List<AgendaSelection.Ref> bindCourseBackfillRefs(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups,
                                                    boolean completeRun) throws IOException {
        return bindCourseBackfillRefs(rows, checkedGroups, completeRun, Set.of());
    }

    List<AgendaSelection.Ref> bindCourseBackfillRefs(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups,
                                                    boolean completeRun, Set<CourseBackfill.Work> exactClassRows) throws IOException {
        return saveCourseBackfill(rows, checkedGroups, completeRun, null, exactClassRows).refs();
    }

    HomeworkMerge.BackfillChange reviewCourseNotices(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups,
                                                     Set<Long> focusedItems) throws IOException {
        return saveCourseBackfill(rows, checkedGroups, false, focusedItems, Set.copyOf(rows));
    }

    private HomeworkMerge.BackfillChange saveCourseBackfill(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups,
                                                           boolean completeRun, Set<Long> focusedItems,
                                                           Set<CourseBackfill.Work> exactClassRows) throws IOException {
        long now = System.currentTimeMillis();
        var misplaced = focusedItems == null ? HomeworkMerge.misplacedOriginals(items, checkedGroups, exactClassRows, zone, now, keptApart)
                : List.<HomeworkMerge.OriginalMove>of();
        var working = new ArrayList<>(items);
        var result = HomeworkMerge.attachBackfill(working, rows, homeworkPatterns, zone, now,
                checkedGroups, completeRun, syncWorkspace, rule, keptApart, focusedItems, exactClassRows, this::lastCourseReopen);
        var refs = new ArrayList<>(result.refs());
        var moved = moveCourseOriginals(working, misplaced, result.transfers(), refs, now);
        if (refs.isEmpty()) return result;
        commit(working, rule, feeds, pendingWebsites, nextId, itemRules, instructionMemory, recentAgenda,
                agendaSelection, recentlyOpened, discussion, result.transfers(), Map.of(), 0,
                calendarAddressPending, pendingWebAddresses, applicationSettings, moved);
        return new HomeworkMerge.BackfillChange(List.copyOf(refs), result.transfers(), result.unconfirmed());
    }

    private record OriginalPointer(long itemId, String key) {}

    private Map<OriginalPointer, Long> moveCourseOriginals(List<Item> working, List<HomeworkMerge.OriginalMove> moves,
                                                           Map<Long, Long> transfers, List<AgendaSelection.Ref> refs, long now) {
        if (moves.isEmpty()) return Map.of();
        var positions = new HashMap<Long, Integer>();
        for (int index = 0; index < working.size(); index++) positions.put(working.get(index).id, index);
        var aliases = remainingTransfers(working, itemTransfers, transfers);
        var moved = new LinkedHashMap<OriginalPointer, Long>();
        var changed = new LinkedHashMap<Long, Item>();
        for (var move : moves) {
            Integer from = positions.get(move.from()), to = positions.get(move.to());
            if (from == null || to == null) continue;
            var owner = working.get(from);
            var target = working.get(to);
            var original = move.original();
            var before = new ArrayList<>(owner.evidence);
            if (!before.remove(original)) continue;
            var after = new ArrayList<>(target.evidence);
            int existing = -1;
            for (int index = 0; index < after.size(); index++) {
                if (after.get(index).key.equals(original.key)) { existing = index; break; }
            }
            if (existing < 0) after.add(original);
            else {
                var known = after.get(existing);
                for (var receipt : AgendaSource.receipts(original.provenance, original.time).entrySet()) {
                    known = known.withSource(receipt.getKey(), receipt.getValue());
                }
                after.set(existing, known);
            }
            after.sort(Comparator.comparingLong(Evidence::time));
            changed.putIfAbsent(owner.id, owner);
            changed.putIfAbsent(target.id, target);
            working.set(from, withEvidence(owner, before));
            working.set(to, withEvidence(target, after));
            moved.put(new OriginalPointer(owner.id, original.key), target.id);
            aliases.forEach((old, current) -> {
                if (current == owner.id) moved.put(new OriginalPointer(old, original.key), target.id);
            });
            refs.add(new AgendaSelection.Ref(target.id, original.key));
        }
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        changed.forEach((id, before) -> {
            int index = positions.get(id);
            working.set(index, recheckMovedDeadline(before, working.get(index), roster));
        });
        return Map.copyOf(moved);
    }

    private Item recheckMovedDeadline(Item previous, Item item, CourseRoster roster) {
        var before = observedDeadline(previous, itemRules, roster);
        var after = observedDeadline(item, itemRules, roster);
        Long due = HomeworkDates.exactTime(null, after.date());
        boolean conflict = after.proofs().stream().anyMatch(proof -> proof.kind() == DeadlineBasis.Kind.CONFLICT);
        if (before.equals(after) || Objects.equals(item.due, due) && item.attention == conflict
                || item.due != null && !item.due.equals(HomeworkDates.exactTime(null, before.date()))) return item;
        var revised = homeworkRevision(item);
        return new Item(item.id, item.kind, item.title, item.identity, due, item.link, item.updated, item.done,
                conflict, item.sample, item.amended || revised != null && revised.revised(), item.remindedFor, item.evidence,
                item.workDetail, item.completedAt, item.submitted, item.general, item.reminderOverride, item.localDeadline);
    }

    boolean saveCourseReceipt(Item item, CourseLinks.Provider provider, CourseChecks.Receipt receipt, long now) throws IOException {
        if (receipt.reopens() && !CourseReview.exactClass(CourseReview.target(provider, item.link, item.updated, item.due, 0))) return false;
        var events = new HashMap<Long, List<AgendaActivity>>();
        var settled = applyCourseReceipt(item, provider, CourseLinks.assignmentKey(item.link), receipt, now, events);
        if (settled == null) return false;
        if (settled != item || !events.isEmpty()) {
            var updated = items.stream().map(current -> current.id == item.id ? settled : current).toList();
            commitMerged(updated, nextId, Map.of(), events);
        }
        return true;
    }

    boolean reconcileCourse(ChaoxingConnect.Scan scan, CourseLinks.Provider provider, Set<String> reviewedCourses,
                            boolean statusOnly, long now) throws IOException {
        var rows = scan.partial() || !scan.covered() || scan.backfill() == null ? List.<CourseBackfill.Work>of() : scan.backfill();
        var completed = scan.completed();
        if (completed.isEmpty() && rows.isEmpty()) return false;
        long cutoff = CourseReview.cutoff(now, zone);
        var updated = new ArrayList<>(items);
        var events = new HashMap<Long, List<AgendaActivity>>();
        for (int index = 0; index < updated.size(); index++) {
            var item = updated.get(index);
            if (item.sample || item.kind != Kind.HOMEWORK || !provider.accepts(item.link)) continue;
            if (statusOnly) {
                String course = CourseReview.target(provider, item.link, item.updated, item.due, cutoff);
                if (!CourseReview.includes(reviewedCourses, course)) continue;
            }
            String key = CourseLinks.assignmentKey(item.link);
            if (key == null) continue;
            if (item.submitted && !completed.reportsCompletion(key, scan.reportedCompleted())) {
                var rework = CourseChecks.reopenReceipt(provider, key, rows);
                if (rework != null) {
                    var settled = applyCourseReceipt(item, provider, key, rework, now, events);
                    if (settled != null) updated.set(index, settled);
                }
            } else if (!item.submitted && completed.matches(key)) {
                var receipt = CourseChecks.rowReceipt(provider, key, rows);
                if (receipt != null && receipt.status() == CourseChecks.Status.SUBMITTED) {
                    var settled = applyCourseReceipt(item, provider, key, receipt, now, events);
                    if (settled != null) updated.set(index, settled);
                } else if (lastCourseReopen(item) == 0 && rows.stream().noneMatch(row -> CourseLinks.assignmentMatch(key, row.key()) > 0)) {
                    var settled = withDone(item, true, true, now);
                    if (settled != item) recordCourseActivity(events, item.id, AgendaActivity.Type.SUBMITTED, now);
                    updated.set(index, settled);
                }
            }
        }
        if (updated.equals(items)) return false;
        commitMerged(updated, nextId, Map.of(), events);
        return true;
    }

    private Item applyCourseReceipt(Item item, CourseLinks.Provider provider, String key, CourseChecks.Receipt receipt,
                                    long now, Map<Long, List<AgendaActivity>> events) throws IOException {
        boolean reopens = item.submitted && receipt.reopens();
        boolean preserveSubmission = item.submitted && !hasCourseSubmission(item);
        var previous = reopens || preserveSubmission ? CourseChecks.detail(directory(), provider, item.link, now, zone, null).receipt() : null;
        Long submittedAt = previous != null && previous.status() == CourseChecks.Status.SUBMITTED ? previous.checkedAt() : null;
        if (reopens && submittedAt == null) {
            submittedAt = preserveSubmission ? item.completedAt : activity(item.id).stream().filter(event -> event.type() == AgendaActivity.Type.SUBMITTED)
                    .map(AgendaActivity::at).max(Long::compareTo).orElse(item.completedAt);
        }
        if (reopens && submittedAt != null && receipt.checkedAt() <= submittedAt) return null;
        if (!item.submitted && receipt.status() == CourseChecks.Status.SUBMITTED
                && receipt.checkedAt() <= lastCourseReopen(item)) return null;
        if (!CourseChecks.recordReceipt(directory(), provider, key, receipt, now, zone)) return null;
        if (preserveSubmission && submittedAt != null) recordCourseActivity(events, item.id, AgendaActivity.Type.SUBMITTED, submittedAt);
        if (reopens) {
            var updated = withDone(item, false, false, now);
            if (updated != item) {
                recordCourseActivity(events, item.id, AgendaActivity.Type.REOPENED, receipt.checkedAt());
            }
            return updated;
        }
        if (receipt.status() != CourseChecks.Status.SUBMITTED) return item;
        var updated = withDone(item, true, true, now);
        if (updated != item) recordCourseActivity(events, item.id, AgendaActivity.Type.SUBMITTED, receipt.checkedAt());
        return updated;
    }

    private boolean hasCourseSubmission(Item item) {
        long lastReopen = lastCourseReopen(item);
        return activity(item.id).stream().anyMatch(event -> event.type() == AgendaActivity.Type.SUBMITTED && event.at() > lastReopen);
    }

    private long lastCourseReopen(Item item) {
        return activity(item.id).stream().filter(event -> event.type() == AgendaActivity.Type.REOPENED && event.source() == ItemRules.Source.CHAOXING)
                .mapToLong(AgendaActivity::at).max().orElse(0);
    }

    private static void recordCourseActivity(Map<Long, List<AgendaActivity>> events, long id, AgendaActivity.Type type, long when) {
        recordActivity(events, id, new AgendaActivity(type, ItemRules.Source.CHAOXING, when));
    }

    boolean setWorkDetail(long id, WorkDetail detail) throws IOException {
        return setWorkDetail(id, detail, !detail.overview.isEmpty());
    }

    private boolean setWorkDetail(long id, WorkDetail detail, boolean refreshedOverview) throws IOException {
        Item old = item(id);
        if (old == null) return false;
        Item refreshed = withCourseDetail(old, combineWorkDetail(detail, old.workDetail), refreshedOverview);
        if (refreshed.equals(old)) return false;
        replace(id, ignored -> refreshed);
        return true;
    }

    CoursePreviews.Priority workPreviewPriority(long id, String key, CourseRoster roster) {
        var item = item(id);
        if (item == null || item.done || item.submitted || item.sample || item.kind != Kind.HOMEWORK
                || item.general.status().sourceClosed() || key == null || !key.equals(CourseLinks.assignmentKey(item.link))) return null;
        var work = item.workDetail;
        boolean canFillDeadline = (work == null || work.deadline == null) && item.due == null
                && item.correctedDeadline() == null && !item.general.status().awaitingDeadline();
        if (canFillDeadline && CourseDeadlineReview.reason(sourceDeadline(item, roster), item.attention) != null) {
            return CoursePreviews.Priority.DEADLINE;
        }
        return canFillDeadline || work == null || !CoursePreviews.available(work.brief(), item.title) ? CoursePreviews.Priority.DETAILS : null;
    }

    boolean saveWorkPreview(long id, String key, CoursePreviews.Detail detail) throws IOException {
        if (workPreviewPriority(id, key, null) == null) return false;
        var item = item(id);
        Long deadline = item.workDetail != null && item.workDetail.deadline != null ? null : detail.deadline();
        if (!CoursePreviews.available(detail.work(), item.title) && deadline == null) return false;
        WorkDetail incoming = new WorkDetail(detail.work().overview(), detail.work().prompts(), detail.work().attachments(), deadline);
        if (item.workDetail != null && CoursePreviews.available(item.workDetail.brief(), item.title)) {
            // A retry for the missing deadline cannot replace a previously cached question or attachment.
            var cached = new WorkDetail(item.workDetail.overview, item.workDetail.prompts, item.workDetail.attachments, incoming.deadline);
            incoming = combineWorkDetail(cached, incoming);
        }
        return setWorkDetail(id, incoming, false);
    }

    private Item withCourseDetail(Item item, WorkDetail detail, boolean refreshedOverview) {
        Long rawDue = item.due;
        boolean attention = item.attention;
        if (ChaoxingConnect.assignmentLink(item.link)) {
            if (detail.deadline != null) {
                if (rawDue == null && !item.general.status().awaitingDeadline() && fitsStoredDay(item, detail.deadline)
                        && HomeworkDates.courseDetailTime(deadlineEvidence(item), detail.deadline, zone) != null) attention = false;
            } else if (rawDue == null || refreshedOverview) {
                Long legacy = HomeworkDates.detailTime(detail.overview, item.updated, zone);
                if (legacy != null && fitsStoredDay(item, legacy)
                        && (rawDue == null || HomeworkDates.courseDetailTime(deadlineEvidence(item), legacy, zone) != null)) {
                    rawDue = legacy;
                    attention = false;
                }
            }
        }
        var updated = new Item(item.id, item.kind, item.title, item.identity, rawDue, item.link,
                item.updated, item.done, attention, item.sample, item.amended, item.remindedFor,
                item.evidence, detail, item.completedAt, item.submitted, item.general, item.reminderOverride, item.localDeadline);
        return withHomeworkRevision(updated, homeworkRevision(updated));
    }

    private boolean fitsStoredDay(Item item, long deadline) {
        return item.general.deadlineDay() == null
                || item.general.deadlineDay().equals(Instant.ofEpochMilli(deadline).atZone(zone).toLocalDate());
    }

    void delete(long id) throws IOException {
        commit(items.stream().filter(item -> item.id != id).toList(), rule, feeds, nextId);
    }

    AgendaReminder.Target reminderTarget(AgendaSelection.Ref ref, long now) {
        return reminderTarget(ref, now, itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now));
    }

    AgendaReference.Choices<AgendaReference.Item> itemTargets(AgendaItemAction action, long now) {
        return itemTargets(action, null, now);
    }

    AgendaReference.Choices<AgendaReference.Item> itemTargets(AgendaItemAction action, AgendaSelection.Ref scope, long now) {
        var roster = action.type() == AgendaItemAction.Type.REMINDER && !itemRules.rules().isEmpty() ? CourseRoster.read(directory(), now) : null;
        return action.resolve(scope, recentlyOpened, agendaSelection, now, ref -> reminderTarget(ref, now, roster), this::statusTarget);
    }

    AgendaReference.Choices<AgendaItemQuery.Target> questionTargets(AgendaItemQuery question, long now) {
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        return question.resolve(recentlyOpened, agendaSelection, now, ref -> {
            var item = rememberedItem(ref);
            if (item == null) return null;
            boolean closed = item.general.status().sourceClosed();
            var time = closed ? null : effectiveDeadline(item, roster);
            var point = AgendaItemQuery.point(time, closed ? null : item.general.allDay(), item.updated, zone);
            return new AgendaItemQuery.Target(ref.at(item.id), item.title, item.kind, point);
        });
    }

    DuplicateReview.Results duplicateReview(AgendaSelection.Ref ref, long now) {
        var item = rememberedItem(ref);
        if (item == null || item.sample) return null;
        long since = DuplicateReview.cutoff(item.kind, now, zone);
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        var recent = items.stream().filter(other -> other.id != item.id && other.kind == item.kind && !other.sample
                        && !keptApart.contains(DuplicateResolution.Pair.of(item.id, other.id))
                        && !other.evidence.isEmpty() && (other.updated >= since || other.due != null && other.due >= since) && visible(other))
                .sorted(Comparator.comparingLong(Item::updated).reversed().thenComparingLong(Item::id))
                .limit(DuplicateReview.SEARCH_LIMIT + 1L).toList();
        var candidates = recent.stream().limit(DuplicateReview.SEARCH_LIMIT)
                .map(other -> duplicateItem(other, itemRef(other), roster)).toList();
        return DuplicateReview.find(duplicateItem(item, ref, roster), candidates, recent.size() > DuplicateReview.SEARCH_LIMIT,
                homeworkPatterns, zone);
    }

    DuplicateReview.Comparison compareDuplicates(AgendaSelection.Ref first, AgendaSelection.Ref other, long now) {
        var a = rememberedItem(first);
        var b = rememberedItem(other);
        if (a == null || b == null || a.sample || b.sample) return null;
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        return DuplicateReview.compare(duplicateItem(a, first, roster), duplicateItem(b, other, roster), homeworkPatterns, zone);
    }

    private DuplicateReview.Item duplicateItem(Item item, AgendaSelection.Ref ref, CourseRoster roster) {
        var originals = new ArrayList<DuplicateReview.Original>();
        var sources = EnumSet.noneOf(ItemRules.Source.class);
        boolean course = item.kind == Kind.HOMEWORK && HomeworkMerge.official(item);
        for (var source : item.evidence) {
            if (source.approximate) continue;
            var platform = ItemRules.Source.valueOf(source.channel.name());
            sources.add(platform);
            originals.add(new DuplicateReview.Original(platform, source.origin, source.body, source.link, source.time, source.provenance,
                    course && source.channel == Channel.CHAOXING,
                    source.channel == Channel.WEB && NoticeCopies.verifiedPage(item.general, source.origin, source.link)));
        }
        var date = sourceDeadline(item, roster);
        var correction = item.correctedDeadline();
        var target = new DuplicateReview.Target(ref.at(item.id), item.title, item.kind, correction == null ? date : correction, sources);
        return new DuplicateReview.Item(target, item.updated, generalItem(item), date, correction, item.submitted, item.reminderOverride, originals);
    }

    DuplicateReview.Target duplicateTarget(AgendaSelection.Ref ref) {
        var item = rememberedItem(ref);
        return item == null || item.sample ? null : new DuplicateReview.Target(ref.at(item.id), item.title, item.kind, null, Set.of());
    }

    DuplicateResolution.Preview duplicatePreview(AgendaSelection.Ref first, AgendaSelection.Ref other, long now) {
        var a = rememberedItem(first);
        var b = rememberedItem(other);
        if (a == null || b == null || a.sample || b.sample) return null;
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        var left = duplicateItem(a, first, roster);
        var right = duplicateItem(b, other, roster);
        return DuplicateResolution.preview(DuplicateReview.compare(left, right, homeworkPatterns, zone), left, right,
                a.localDeadline, b.localDeadline, keptApart.contains(DuplicateResolution.Pair.of(a.id, b.id)));
    }

    boolean keepDuplicates(DuplicateResolution.Preview shown, long now) throws IOException {
        var current = duplicatePreview(shown.match().first().ref(), shown.match().other().ref(), now);
        if (!shown.equals(current) || current.same()) return false;
        var pair = DuplicateResolution.Pair.of(current.match().first().ref().id(), current.match().other().ref().id());
        if (keptApart.contains(pair)) return true;
        var previous = keptApart;
        var updated = new java.util.HashSet<>(previous);
        updated.add(pair);
        keptApart = Set.copyOf(updated);
        try { commit(items, rule, feeds, nextId); }
        catch (IOException unavailable) { keptApart = previous; throw unavailable; }
        return true;
    }

    AgendaSelection.Ref mergeDuplicates(DuplicateResolution.Preview shown, int preference, long now) throws IOException {
        var current = duplicatePreview(shown.match().first().ref(), shown.match().other().ref(), now);
        if (!shown.equals(current) || !current.canMerge() || current.choose() && preference == 0) return null;
        var plan = DuplicateResolution.merge(current, preference, now);
        var first = current.match().first();
        var other = current.match().other();
        var keep = item((plan.firstAuthority() ? first : other).ref().id());
        var loose = item((plan.firstAuthority() ? other : first).ref().id());
        var combined = mergeSyncedAction(keep, loose);
        var data = plan.item();
        var work = combineWorkDetail(boundWorkDetail(keep, data.link()), boundWorkDetail(loose, data.link()));
        var saved = new Item(keep.id, keep.kind, keep.title, keep.identity, data.due(), data.link(), Math.max(keep.updated, loose.updated),
                data.done(), data.attention(), false, keep.amended || loose.amended, null, combined.evidence, work,
                data.completedAt(), plan.submitted(), data.state(), plan.reminder(), plan.correction());
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        Long reminded = DuplicateResolution.reminderReceipt(exactDeadline(saved, roster), keep.remindedFor, loose.remindedFor);
        if (reminded != null) saved = withReminder(saved, reminded);
        var records = new ArrayList<>(items);
        records.set(records.indexOf(keep), saved);
        records.remove(loose);
        var proofs = transferredSyncProofs;
        if (LocalSync.isRestoredIdentity(loose.identity)) {
            var updated = new HashMap<>(proofs);
            updated.put(loose.id, digest(loose.identity));
            transferredSyncProofs = Map.copyOf(updated);
        }
        try { commitMerged(records, nextId, Map.of(loose.id, keep.id)); }
        catch (IOException unavailable) { transferredSyncProofs = proofs; throw unavailable; }
        return itemRef(keep.id);
    }

    static WorkDetail combineWorkDetail(WorkDetail first, WorkDetail other) {
        if (first == null || other == null) return first == null ? other : first;
        return new WorkDetail(first.overview.isEmpty() ? other.overview : first.overview,
                first.prompts.isEmpty() ? other.prompts : first.prompts, WorkAttachments.prefer(first.attachments, other.attachments),
                first.deadline == null ? other.deadline : first.deadline);
    }

    static WorkDetail boundWorkDetail(Item item, String link) {
        WorkDetail detail = item.workDetail;
        if (detail == null || detail.deadline == null || sameWorkLink(item.link, link)) return detail;
        return new WorkDetail(detail.overview, detail.prompts, detail.attachments);
    }

    static boolean sameWorkLink(String left, String right) {
        return CourseLinks.assignmentMatch(CourseLinks.assignmentKey(left), CourseLinks.assignmentKey(right)) == 2;
    }

    AgendaItemQuery.Facts answer(AgendaItemQuery question, AgendaSelection.Ref ref, long now) {
        var item = rememberedItem(ref);
        if (item == null) return null;
        var correction = item.correctedDeadline();
        HomeworkDates.Date time = correction;
        DeadlineBasis basis = null;
        if (!item.general.status().sourceClosed() && (question.asksTimeBasis() || time == null && question.asks(AgendaItemQuery.Field.TIME))) {
            var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
            if (question.asksTimeBasis()) {
                basis = deadlineBasis(item, roster);
                time = basis.date();
            } else time = sourceDeadline(item, roster);
        }
        var origins = question.asks(AgendaItemQuery.Field.ORIGIN) ? item.evidence.reversed().stream()
                .filter(source -> !source.approximate)
                .map(source -> new AgendaItemQuery.Origin(ItemRules.Source.valueOf(source.channel.name()), source.origin)).toList()
                : List.<AgendaItemQuery.Origin>of();
        var work = question.asksWork() && item.kind == Kind.HOMEWORK && ChaoxingConnect.assignmentLink(item.link) ? item.workDetail : null;
        var contents = work == null ? WorkBrief.EMPTY : new WorkBrief(work.overview, work.prompts, work.attachments);
        var change = question.asks(AgendaItemQuery.Field.CHANGE) ? AgendaActivity.answer(ref.activity(), activity(item.id)) : null;
        return new AgendaItemQuery.Facts(ref.at(item.id), item.title, item.kind, time, item.general.allDay(), correction != null,
                item.due == null && time != null, item.attention, item.done, item.submitted, item.general.status(), item.link, origins, contents, change, basis);
    }

    List<SubmissionQuestion.Match> submissionMatches(SubmissionQuestion question, long now) {
        var roster = CourseRoster.read(directory(), now);
        long cutoff = CourseReview.cutoff(now, zone);
        var candidates = new ArrayList<SubmissionQuestion.Target>();
        for (var item : items) {
            if (item.sample || item.kind != Kind.HOMEWORK || item.updated < cutoff && (item.due == null || item.due < cutoff)) continue;
            var ref = itemRef(item.id);
            if (ref == null) continue;
            boolean official = HomeworkMerge.official(item);
            var originals = item.evidence.stream().filter(source -> !source.approximate())
                    .map(source -> new HomeworkMatch.Original(source.origin(), source.body(), source.link(),
                            official && source.channel() == Channel.CHAOXING, false, source.channel() == Channel.WEB)).toList();
            String course = itemFacts(item, roster, null).course();
            candidates.add(SubmissionQuestion.Target.of(ref, item.title, course, item.due, item.updated, item.link, originals));
        }
        return question.resolve(candidates, cutoff);
    }

    private AgendaReminder.Target reminderTarget(AgendaSelection.Ref ref, long now, CourseRoster roster) {
        var item = rememberedItem(ref);
        if (item == null || item.done || item.sample || item.attention && item.correctedDeadline() == null || item.general.allDay() != null
                || item.general.status().sourceClosed()) return null;
        Long deadline = exactDeadline(item, roster);
        return deadline == null || deadline <= now ? null : new AgendaReminder.Target(ref.at(item.id), deadline, item.reminderOverride, item.title, item.kind);
    }

    AgendaStatus.Target statusTarget(AgendaSelection.Ref ref) {
        var item = rememberedItem(ref);
        if (item == null || item.submitted || item.general.status().sourceClosed()) return null;
        var corrected = item.correctedDeadline();
        return new AgendaStatus.Target(ref.at(item.id), item.kind, item.title, item.done, item.completedAt, item.updated,
                corrected == null ? item.due : corrected.exactTime(), item.sample);
    }

    Item rememberedItem(AgendaSelection.Ref ref) {
        long owner = itemTransfers.getOrDefault(ref.id(), ref.id());
        var item = item(originalTransfers.getOrDefault(new OriginalPointer(ref.id(), ref.evidenceKey()), owner));
        return item != null && visible(item) && (LocalSync.isRestoredIdentity(item.identity) && ref.evidenceKey().equals(digest(item.identity))
                || ref.evidenceKey().equals(transferredSyncProofs.get(ref.id()))
                || syncActionRefs.getOrDefault(item.id, Set.of()).contains(ref.evidenceKey())
                || item.evidence.stream().anyMatch(evidence -> ref.evidenceKey().equals(evidence.key)))
                ? item : null;
    }

    DeadlineEdit.Target deadlineTarget(long id) {
        var ref = itemRef(id);
        return ref == null ? null : deadlineTarget(ref);
    }

    AgendaReminder.Target reminderTarget(long id, long now) {
        var ref = itemRef(id);
        if (ref == null) return null;
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        return reminderTarget(ref, now, roster);
    }

    AgendaSelection.Ref itemRef(long id) {
        return itemRef(item(id));
    }

    private AgendaSelection.Ref itemRef(Item item) {
        if (item == null || !visible(item)) return null;
        if (syncOnly(item)) return new AgendaSelection.Ref(item.id, digest(item.identity));
        return item.evidence.stream().filter(evidence -> !evidence.approximate).findFirst()
                .map(evidence -> new AgendaSelection.Ref(item.id, evidence.key)).orElse(null);
    }

    DeadlineEdit.Target deadlineTarget(AgendaSelection.Ref ref) {
        var item = rememberedItem(ref);
        if (item == null || item.done || item.submitted || !DeadlineEdit.eligible(item.kind, item.general)) return null;
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), System.currentTimeMillis());
        return new DeadlineEdit.Target(ref.at(item.id), item.title, item.kind, sourceDeadline(item, roster), item.localDeadline);
    }

    boolean applyDeadline(DeadlineEdit.Target target, DeadlineEdit edit) throws IOException {
        if (!target.equals(deadlineTarget(target.ref()))) return false;
        var local = edit.confirm(target.previous(), System.currentTimeMillis());
        if (!Objects.equals(local, target.previous())) replace(target.ref().id(), item -> new Item(item.id, item.kind, item.title,
                item.identity, item.due, item.link, item.updated, item.done, item.attention, item.sample, item.amended, item.remindedFor,
                item.evidence, item.workDetail, item.completedAt, item.submitted, item.general, item.reminderOverride, local));
        return true;
    }

    boolean applyStatus(List<AgendaStatus.Target> targets, AgendaStatus edit) throws IOException {
        if (!ActionGuard.stillCurrent(targets, edit::applies, target -> statusTarget(target.ref()))) return false;
        var ids = new java.util.HashSet<Long>();
        for (var target : targets) ids.add(target.ref().id());
        setManualStatus(ids, edit.done());
        return true;
    }

    boolean applyReminder(List<AgendaReminder.Target> targets, AgendaReminder edit) throws IOException {
        long now = System.currentTimeMillis();
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        if (!ActionGuard.stillCurrent(targets, edit::applies, target -> reminderTarget(target.ref(), now, roster))) return false;
        var ids = new java.util.HashSet<Long>();
        for (var target : targets) ids.add(target.ref().id());
        var updated = items.stream().map(item -> ids.contains(item.id) ? new Item(item.id, item.kind, item.title, item.identity,
                item.due, item.link, item.updated, item.done, item.attention, item.sample, item.amended, item.remindedFor,
                item.evidence, item.workDetail, item.completedAt, item.submitted, item.general, edit.minutes(), item.localDeadline) : item).toList();
        if (!updated.equals(items)) commit(updated, rule, feeds, nextId);
        return true;
    }

    record DueReminder(Item item, long deadline, long at, boolean repeated) {}

    List<DueReminder> dueReminders(long now) throws IOException {
        return pendingReminders(now).stream().filter(due -> due.at() <= now).toList();
    }

    long nextReminder(long now) throws IOException {
        return pendingReminders(now).stream().mapToLong(DueReminder::at).min().orElse(Long.MAX_VALUE);
    }

    List<DueReminder> pendingReminders(long now) throws IOException {
        boolean scoped = itemRules.hasReminderRules();
        var roster = itemRules.rules().isEmpty() ? null : CourseRoster.read(directory(), now);
        var progress = ReminderProgress.read(directory(), now);
        var due = new ArrayList<DueReminder>();
        for (var item : items) {
            if (item.done || item.sample || item.attention && item.correctedDeadline() == null || item.general.allDay() != null || !visible(item)
                    || item.general.status().sourceClosed()
                    || item.reminderOverride == null && !scoped && rule.reminderHours() == 0) continue;
            Long deadline = exactDeadline(item, roster);
            if (deadline == null || deadline <= now || Objects.equals(item.remindedFor, deadline)) continue;
            var leads = reminderLeads(item, roster, deadline);
            Long at = ReminderSchedule.pending(deadline, leads, progress.through(item.id, deadline), now);
            if (at == null) continue;
            due.add(new DueReminder(item, deadline, at, leads.size() > 1));
        }
        return due;
    }

    void deliverReminders(long now, java.util.function.Predicate<DueReminder> offer) throws IOException {
        var delivered = dueReminders(now).stream().filter(offer).toList();
        if (delivered.isEmpty()) return;
        var single = new java.util.HashMap<Long, Long>();
        ReminderProgress progress = null;
        for (var reminder : delivered) {
            if (reminder.repeated()) {
                if (progress == null) progress = ReminderProgress.read(directory(), now);
                progress.record(reminder.item().id(), reminder.deadline(), reminder.at());
            } else {
                single.put(reminder.item().id(), reminder.deadline());
            }
        }
        if (progress != null) progress.save(now);
        if (!single.isEmpty()) {
            var checked = items.stream().map(item -> {
                Long deadline = single.get(item.id());
                return deadline == null ? item : withReminder(item, deadline);
            }).toList();
            commit(checked, rule, feeds, nextId);
        }
    }

    List<Long> reminderTimes(Item item, CourseRoster roster) {
        Long deadline = exactDeadline(item, roster);
        return ReminderSchedule.times(deadline, reminderLeads(item, roster, deadline));
    }

    /** Whether the item has an active reminder plan, even if every planned moment has already passed. */
    boolean hasReminderPlan(Item item, CourseRoster roster) {
        if (Integer.valueOf(0).equals(item.reminderOverride()) || item.general.allDay() != null) return false;
        Long deadline = exactDeadline(item, roster);
        return deadline != null && !reminderLeads(item, roster, deadline).isEmpty();
    }

    private List<Integer> reminderLeads(Item item, CourseRoster roster, Long deadline) {
        if (deadline == null || item.general.allDay() != null) return List.of();
        if (item.reminderOverride != null) return List.of(item.reminderOverride);
        int minutes = rule.reminderHours() * 60;
        if (itemRules.hasReminderRules()) {
            var date = Instant.ofEpochMilli(deadline).atZone(zone).toLocalDate();
            return itemRules.reminderLeads(itemFacts(item, roster, date), minutes);
        }
        return List.of(minutes);
    }

    private static Item withReminder(Item item, long deadline) {
        return new Item(item.id, item.kind, item.title, item.identity, item.due, item.link, item.updated, item.done,
                item.attention, item.sample, item.amended, deadline, item.evidence, item.workDetail, item.completedAt, item.submitted, item.general,
                item.reminderOverride, item.localDeadline);
    }

    private void replace(long id, java.util.function.UnaryOperator<Item> change) throws IOException {
        commit(items.stream().map(item -> item.id == id ? change.apply(item) : item).toList(), rule, feeds, nextId);
    }

    long loadSample(long now) throws IOException {
        Item existing = items.stream().filter(item -> item.sample && item.kind == Kind.HOMEWORK).findFirst().orElse(null);
        if (existing != null) return existing.id;
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        String first = SAMPLE_DATE.format(today.plusDays(2));
        String event = "开源工具工作坊报名，" + SAMPLE_DATE.format(today.plusDays(4)) + " 18:00 截止。";
        return capture(List.of(
                new Input(Channel.QQ, "高数班群", "【高数】第 6 次作业 多元函数微分，" + first + "晚上10点前提交。", now - 5000, null, true, "qq"),
                new Input(Channel.CHAOXING, "高等数学", "【高等数学】作业 06 多元函数微分，" + first
                        + " 22:00 截止。课程入口 https://i.chaoxing.com/", now - 4000, null, true, "homework"),
                new Input(Channel.WECHAT, "开发者社团", event, now - 3000, null, true, "wechat"),
                new Input(Channel.WEB, "活动公告示例", event, now - 2000, null, true, "event"),
                new Input(Channel.IMPORT, "项目文档示例", "Git 分支协作指南 https://git-scm.com/book/zh/v2", now, null, true, "reference")
        )).getFirst().id;
    }

    Result sampleChange(long now) throws IOException {
        String date = SAMPLE_DATE.format(Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(5));
        return capture(new Input(Channel.QQ, "高数班群", "【高数】第6次作业延期到 " + date + "晚上10点。", now, null, true, "change"));
    }

    void clearSamples() throws IOException {
        commit(items.stream().filter(item -> !item.sample).toList(), rule, feeds, nextId);
    }

    private void read() throws IOException {
        Properties values = new Properties();
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            values.load(reader);
        } catch (IllegalArgumentException | MalformedInputException malformed) {
            recoverUnreadable();
            return;
        }
        if (!"1".equals(values.getProperty("format"))) {
            recoverUnreadable();
            return;
        }
        boolean[] settingsReset = {false};
        sourceIntakeHistory = recoverable(settingsReset, () -> SourceIntakeHistory.read(values), SourceIntakeHistory.empty());
        if (values.containsKey("application.bindings")) applicationSettings = recoverable(settingsReset,
                () -> new AppSettings(values.getProperty("application.bindings"), values.getProperty("application.names", "")),
                applicationSettings);
        syncJournal = values.getProperty("sync.journal", "");
        syncWorkspace = recoverable(settingsReset, () -> LocalSync.savedWorkspace(syncJournal), null);
        if (syncWorkspace != null) {
            try { indexSyncReferences(LocalSync.open(syncJournal, syncWorkspace)); }
            catch (Exception invalid) { /* Keep the local inbox available when the optional sync journal cannot be read. */ }
        }
        if (values.containsKey("rule.itemRules")) itemRules = recoverable(settingsReset,
                () -> ItemRules.stored(values.getProperty("rule.itemRules")), ItemRules.empty());
        instructionMemory = recoverable(settingsReset,
                () -> InstructionMemory.stored(values.getProperty("rule.memory", "")), InstructionMemory.empty());
        recentAgenda = recoverable(settingsReset, () -> AgendaQuery.stored(values.getProperty("agenda.query", "")), null);
        if (recentAgenda != null) agendaSelection = recoverable(settingsReset,
                () -> AgendaSelection.stored(values.getProperty("agenda.results", "")), null);
        recentlyOpened = recoverable(settingsReset,
                () -> AgendaSelection.Opened.stored(values.getProperty("agenda.opened", "")), null);
        discussion = recoverable(settingsReset,
                () -> AgendaItemQuery.Discussion.stored(values.getProperty("agenda.discussed", "")), null);
        rule = recoverable(settingsReset, () -> new Rule(
                enums(Source.class, values.getProperty("rule.sources")), enums(Kind.class, values.getProperty("rule.kinds")),
                integer(values, "rule.hours"), yes(values, "rule.change"), Intake.keywords(values.getProperty("rule.keywords", "")),
                ModelRules.decodeScopes(values.getProperty("rule.sourceScopes", "")), ModelRules.decodeGroups(values.getProperty("rule.chatGroups", "")),
                ModelRules.decodeWebScopes(values.getProperty("rule.webScopes", "")),
                new LinkedHashSet<>(FeedReader.addresses(values.getProperty("rule.verifiedWebsites", ""))),
                Boolean.parseBoolean(values.getProperty("rule.currentQqCourses", "false")),
                Intake.keywords(values.getProperty("rule.excludedKeywords", "")),
                Intake.keywords(values.getProperty("rule.topicKeywords", "")), ModelRules.decodeChatAdditions(values.getProperty("rule.chatAdditions", "")),
                ModelRules.decodeWebsiteNames(values.getProperty("rule.websiteNames", "")),
                IntakeConnections.decodeCourseProviders(values.getProperty("rule.courseProviders", "")),
                Boolean.parseBoolean(values.getProperty("rule.requireAllKeywords", "false"))), Rule.defaults());
        feeds = recoverable(settingsReset, () -> {
            ArrayList<String> addresses = new ArrayList<>();
            for (int i = 0; i < integer(values, "feeds"); i++) addresses.add(values.getProperty("feed." + i));
            return List.copyOf(addresses);
        }, List.of());
        pendingWebsites = recoverable(settingsReset,
                () -> PendingWebsites.decode(values.getProperty("pendingWebsites", "")), List.of());
        rememberedPublicWebsites = recoverable(settingsReset,
                () -> PublicWebSync.decodeRemembered(values.getProperty("rememberedPublicWebsites", "")), Set.of());
        calendarAddressPending = Boolean.parseBoolean(values.getProperty("calendarAddressPending", "false"));
        pendingWebAddresses = recoverable(settingsReset,
                () -> PendingWebAddress.decode(values.getProperty("pendingWebAddress", "")), List.of());
        ArrayList<Item> saved = new ArrayList<>();
        var savedActivity = new HashMap<Long, List<AgendaActivity>>();
        var savedUpdates = new HashMap<Long, AgendaUpdate>();
        int skipped = 0;
        int count = recoverable(settingsReset, () -> integer(values, "items"), 0);
        for (int i = 0; i < count; i++) {
            try {
                var loaded = readItem(values, i);
                saved.add(loaded.item());
                if (!loaded.events().isEmpty()) savedActivity.put(loaded.item().id, loaded.events());
                if (loaded.update() != null && !loaded.item().sample && !loaded.item().done) {
                    savedUpdates.put(loaded.item().id, loaded.update());
                }
            } catch (RuntimeException damaged) {
                // A single damaged record must not hide the rest of the local agenda.
                skipped++;
            }
        }
        items = List.copyOf(saved);
        activity = Map.copyOf(savedActivity);
        pendingUpdates = Map.copyOf(savedUpdates);
        try {
            var sequence = nullable(values, "updates.sequence");
            updateSequence = Math.max(sequence == null ? 0 : sequence,
                    savedUpdates.values().stream().mapToLong(AgendaUpdate::sequence).max().orElse(0));
            nextId = Math.max(recoverable(settingsReset, () -> number(values, "next"), 0L),
                    saved.stream().mapToLong(Item::id).max().orElse(0) + 1);
            var transfers = new HashMap<Long, Long>();
            for (var property : values.stringPropertyNames()) {
                if (!property.startsWith("merged.")) continue;
                try {
                    long from = Long.parseLong(property.substring("merged.".length()));
                    long to = Long.parseLong(values.getProperty(property));
                    if (from > 0 && from < nextId && to > 0) transfers.put(from, to);
                } catch (NumberFormatException invalid) {
                    // An invalid optional merge record cannot stop the inbox from loading.
                }
            }
            itemTransfers = remainingTransfers(items, transfers, Map.of());
            originalTransfers = readOriginalTransfers(values);
            var proofs = new HashMap<Long, String>();
            itemTransfers.keySet().forEach(id -> {
                String key = values.getProperty("mergedProof." + id, "");
                if (key.matches("[0-9a-f]{64}")) proofs.put(id, key);
            });
            transferredSyncProofs = Map.copyOf(proofs);
            var separate = new java.util.HashSet<DuplicateResolution.Pair>();
            for (String raw : values.getProperty("duplicate.separate", "").split("\\R")) {
                String[] pair = raw.split(":", -1);
                if (pair.length != 2) continue;
                try { separate.add(DuplicateResolution.Pair.of(Long.parseLong(pair[0]), Long.parseLong(pair[1]))); }
                catch (NumberFormatException invalid) { /* An invalid optional decision can be dropped. */ }
            }
            keptApart = retainedSeparations(items, separate, Map.of());
        } catch (RuntimeException damaged) {
            settingsReset[0] = true;
            itemTransfers = Map.of();
            originalTransfers = Map.of();
            transferredSyncProofs = Map.of();
            keptApart = Set.of();
        }
        if (skipped > 0 || settingsReset[0]) {
            recovery = new Recovery(backupDamagedFile(), skipped, settingsReset[0], false);
        }
    }

    private record LoadedItem(Item item, List<AgendaActivity> events, AgendaUpdate update) {}

    private LoadedItem readItem(Properties values, int index) {
        String p = "i." + index + ".";
        ArrayList<Evidence> sources = new ArrayList<>();
        for (int j = 0; j < integer(values, p + "count"); j++) {
            String e = p + "e." + j + ".";
            Channel channel = Channel.valueOf(values.getProperty(e + "channel"));
            String origin = values.getProperty(e + "origin");
            String body = values.getProperty(e + "body");
            long time = number(values, e + "time");
            String key = values.getProperty(e + "key");
            boolean approximate = yes(values, e + "approximate") || channel == Channel.WECHAT && digest("live:"
                    + ChatHistory.legacyEvidenceKey("wechat-history", origin, body, time)).equals(key);
            String provenance = values.getProperty(e + "provenance", "");
            if (provenance.isEmpty() && !approximate && ChatGroups.supports(channel.source)
                    && savedChatIdentity(channel == Channel.QQ ? "qq-history" : "wechat-copy", origin, body, time, key)) {
                provenance = AgendaSource.groupKey(channel.source, origin);
            }
            sources.add(new Evidence(channel, origin, body, time, values.getProperty(e + "link"), key, approximate, provenance));
        }
        var item = new Item(number(values, p + "id"), Kind.valueOf(values.getProperty(p + "kind")),
                values.getProperty(p + "title"), values.getProperty(p + "identity"), nullable(values, p + "due"),
                values.getProperty(p + "link"), number(values, p + "updated"), yes(values, p + "done"),
                yes(values, p + "attention"), yes(values, p + "sample"), yes(values, p + "amended"),
                nullable(values, p + "reminded"), List.copyOf(sources), readWorkDetail(values, p),
                nullable(values, p + "completedAt"), yes(values, p + "submitted"), GeneralItems.State.decode(values.getProperty(p + "general")),
                values.containsKey(p + "reminderOverride") ? integer(values, p + "reminderOverride") : null,
                DeadlineEdit.Saved.decode(values.getProperty(p + "localDeadline")));
        var events = AgendaActivity.stored(values.getProperty(p + "activity", ""));
        var update = AgendaUpdate.stored(item.id, values.getProperty(p + "update", ""));
        return new LoadedItem(item, events, update);
    }

    private static <T> T recoverable(boolean[] reset, Supplier<T> reader, T fallback) {
        try {
            return reader.get();
        } catch (RuntimeException damaged) {
            reset[0] = true;
            return fallback;
        }
    }

    /** The file itself cannot be parsed at all. Preserve it and start from an empty agenda. */
    private void recoverUnreadable() throws IOException {
        recovery = new Recovery(backupDamagedFile(), -1, true, true);
    }

    private Path backupDamagedFile() throws IOException {
        String stamp = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone)
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String base = path.getFileName() + ".corrupt-" + stamp;
        Path target = path.toAbsolutePath().resolveSibling(base);
        for (int suffix = 2; Files.exists(target); suffix++) target = path.toAbsolutePath().resolveSibling(base + "-" + suffix);
        try {
            Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES);
        } catch (UnsupportedOperationException | IOException attributesUnavailable) {
            Files.copy(path, target);
        }
        return target;
    }

    private void commit(List<Item> updated, Rule newRule, List<String> newFeeds, long newNextId) throws IOException {
        commit(updated, newRule, newFeeds, pendingWebsites, newNextId);
    }

    private void commit(List<Item> updated, Rule newRule, List<String> newFeeds, List<PendingWebsites.Pending> waiting, long newNextId) throws IOException {
        commit(updated, newRule, newFeeds, waiting, newNextId, itemRules, instructionMemory, recentAgenda, agendaSelection, recentlyOpened, discussion);
    }

    private void commitMerged(List<Item> updated, long newNextId, Map<Long, Long> transfers) throws IOException {
        commitMerged(updated, newNextId, transfers, Map.of());
    }

    private void commitMerged(List<Item> updated, long newNextId, Map<Long, Long> transfers,
                              Map<Long, List<AgendaActivity>> events) throws IOException {
        commit(updated, rule, feeds, pendingWebsites, newNextId, itemRules, instructionMemory, recentAgenda, agendaSelection,
                recentlyOpened, discussion, transfers, events, 0);
    }

    private Map<Long, List<AgendaActivity>> mergedActivity(List<Item> updated, Map<Long, Long> transfers,
                                                           Map<Long, List<AgendaActivity>> events) {
        if (activity.isEmpty() && events.isEmpty()) return Map.of();
        var combined = new HashMap<Long, LinkedHashMap<AgendaActivity.Key, AgendaActivity>>();
        for (var batch : List.of(activity, events)) batch.forEach((id, changes) -> {
            var history = combined.computeIfAbsent(transferredId(id, transfers), key -> new LinkedHashMap<>());
            for (var change : changes) history.putIfAbsent(change.key(), change);
        });
        var retained = new HashMap<Long, List<AgendaActivity>>();
        for (var item : updated) {
            var changes = combined.get(item.id);
            if (changes != null) retained.put(item.id, List.copyOf(changes.values()));
        }
        return Map.copyOf(retained);
    }

    static long transferredId(long id, Map<Long, Long> transfers) {
        int remaining = transfers.size();
        Long next;
        while (remaining-- > 0 && (next = transfers.get(id)) != null) id = next;
        return id;
    }

    private static Map<Long, Long> remainingTransfers(List<Item> updated, Map<Long, Long> existing, Map<Long, Long> transfers) {
        if (existing.isEmpty() && transfers.isEmpty()) return Map.of();
        var live = new java.util.HashSet<Long>();
        for (var item : updated) live.add(item.id);
        var kept = new HashMap<>(existing);
        kept.putAll(transfers);
        kept.replaceAll((from, to) -> transferredId(to, transfers));
        kept.entrySet().removeIf(pair -> live.contains(pair.getKey()) || !live.contains(pair.getValue()));
        return Map.copyOf(kept);
    }

    private static final String ORIGINAL_TRANSFER = "movedOriginal.";

    private Map<OriginalPointer, Long> readOriginalTransfers(Properties values) {
        var restored = new HashMap<OriginalPointer, Long>();
        for (String property : values.stringPropertyNames()) {
            if (!property.startsWith(ORIGINAL_TRANSFER)) continue;
            String[] fields = property.substring(ORIGINAL_TRANSFER.length()).split("\\.", 2);
            if (fields.length != 2 || !fields[1].matches("[0-9a-f]{64}")) continue;
            try {
                long from = Long.parseLong(fields[0]);
                long to = Long.parseLong(values.getProperty(property));
                if (from > 0 && from < nextId && to > 0) restored.put(new OriginalPointer(from, fields[1]), to);
            } catch (NumberFormatException invalid) {
                // An invalid optional original reference cannot stop the inbox from loading.
            }
        }
        return remainingOriginalTransfers(items, restored, Map.of(), Map.of());
    }

    private static Map<OriginalPointer, Long> remainingOriginalTransfers(List<Item> updated, Map<OriginalPointer, Long> existing,
                                                                          Map<OriginalPointer, Long> moved, Map<Long, Long> transfers) {
        if (existing.isEmpty() && moved.isEmpty()) return Map.of();
        var destinations = new HashMap<Long, Item>();
        for (var item : updated) destinations.put(item.id, item);
        var kept = new HashMap<>(existing);
        kept.putAll(moved);
        kept.replaceAll((original, id) -> transferredId(moved.getOrDefault(new OriginalPointer(id, original.key), id), transfers));
        kept.entrySet().removeIf(entry -> {
            var original = entry.getKey();
            var target = destinations.get(entry.getValue());
            return target == null || target.id == original.itemId
                    || target.evidence.stream().noneMatch(evidence -> evidence.key.equals(original.key));
        });
        return Map.copyOf(kept);
    }

    private static Set<DuplicateResolution.Pair> retainedSeparations(List<Item> updated, Set<DuplicateResolution.Pair> previous,
                                                                    Map<Long, Long> transfers) {
        if (previous.isEmpty()) return Set.of();
        var active = updated.stream().map(Item::id).collect(java.util.stream.Collectors.toSet());
        return previous.stream().map(pair -> DuplicateResolution.Pair.of(transferredId(pair.first(), transfers), transferredId(pair.other(), transfers)))
                .filter(pair -> pair.first() != pair.other() && active.contains(pair.first()) && active.contains(pair.other()))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private record PendingChanges(Map<Long, AgendaUpdate> entries, long sequence) {}

    private PendingChanges updateObservations(List<Item> updated, Map<Long, Long> transfers,
                                              Map<Long, List<AgendaActivity>> history, boolean changed, long reviewedThrough) {
        var marks = new HashMap<Long, AgendaUpdate>();
        for (var mark : pendingUpdates.values()) {
            if (mark.sequence() <= reviewedThrough) continue;
            long target = transferredId(mark.itemId(), transfers);
            if (target != mark.itemId() && (mark.change() == null || activity(target).stream().anyMatch(event -> event.key().equals(mark.change())))) continue;
            marks.merge(target, mark.at(target), (first, next) -> {
                if ((first.change() == null) != (next.change() == null)) return first.change() != null ? first : next;
                return first.sequence() > next.sequence() ? first : next;
            });
        }
        var transferredHistory = changed ? mergedActivity(updated, transfers, Map.of()) : Map.<Long, List<AgendaActivity>>of();
        var kept = new HashMap<Long, AgendaUpdate>();
        long sequence = updateSequence;
        for (var item : updated) {
            if (item.sample || item.done) continue;
            var mark = marks.get(item.id);
            if (item.id >= nextId) mark = new AgendaUpdate(++sequence, item.id, null);
            if (changed) {
                var existing = transferredHistory.getOrDefault(item.id, List.of());
                for (var event : history.getOrDefault(item.id, List.of())) {
                    if (event.type().appearsInUpdates() && existing.stream().noneMatch(old -> old.key().equals(event.key()))) {
                        mark = new AgendaUpdate(++sequence, item.id, event.key());
                    }
                }
            }
            if (mark != null) kept.put(item.id, mark);
        }
        return new PendingChanges(kept, sequence);
    }

    private void commit(List<Item> updated, Rule newRule, List<String> newFeeds, List<PendingWebsites.Pending> waiting,
                        long newNextId, ItemRules processing, InstructionMemory memory, AgendaQuery agenda,
                        AgendaSelection selection, AgendaSelection.Opened opened, AgendaItemQuery.Discussion discussed) throws IOException {
        commit(updated, newRule, newFeeds, waiting, newNextId, processing, memory, agenda, selection, opened, discussed, Map.of(), Map.of(), 0);
    }

    private void commit(List<Item> updated, Rule newRule, List<String> newFeeds, List<PendingWebsites.Pending> waiting,
                        long newNextId, ItemRules processing, InstructionMemory memory, AgendaQuery agenda,
                        AgendaSelection selection, AgendaSelection.Opened opened, AgendaItemQuery.Discussion discussed,
                        Map<Long, Long> transfers, Map<Long, List<AgendaActivity>> events, long reviewedThrough) throws IOException {
        commit(updated, newRule, newFeeds, waiting, newNextId, processing, memory, agenda, selection, opened, discussed,
                transfers, events, reviewedThrough, calendarAddressPending, pendingWebAddresses);
    }

    private void commit(List<Item> updated, Rule newRule, List<String> newFeeds, List<PendingWebsites.Pending> waiting,
                        long newNextId, ItemRules processing, InstructionMemory memory, AgendaQuery agenda,
                        AgendaSelection selection, AgendaSelection.Opened opened, AgendaItemQuery.Discussion discussed,
                        Map<Long, Long> transfers, Map<Long, List<AgendaActivity>> events, long reviewedThrough,
                        boolean awaitingCalendarAddress, List<PendingWebAddress.Entry> awaitingWebAddresses) throws IOException {
        commit(updated, newRule, newFeeds, waiting, newNextId, processing, memory, agenda, selection, opened, discussed,
                transfers, events, reviewedThrough, awaitingCalendarAddress, awaitingWebAddresses, applicationSettings);
    }

    private void commit(List<Item> updated, Rule newRule, List<String> newFeeds, List<PendingWebsites.Pending> waiting,
                        long newNextId, ItemRules processing, InstructionMemory memory, AgendaQuery agenda,
                        AgendaSelection selection, AgendaSelection.Opened opened, AgendaItemQuery.Discussion discussed,
                        Map<Long, Long> transfers, Map<Long, List<AgendaActivity>> events, long reviewedThrough,
                        boolean awaitingCalendarAddress, List<PendingWebAddress.Entry> awaitingWebAddresses, AppSettings appSettings) throws IOException {
        commit(updated, newRule, newFeeds, waiting, newNextId, processing, memory, agenda, selection, opened, discussed,
                transfers, events, reviewedThrough, awaitingCalendarAddress, awaitingWebAddresses, appSettings, Map.of());
    }

    private void commit(List<Item> updated, Rule newRule, List<String> newFeeds, List<PendingWebsites.Pending> waiting,
                        long newNextId, ItemRules processing, InstructionMemory memory, AgendaQuery agenda,
                        AgendaSelection selection, AgendaSelection.Opened opened, AgendaItemQuery.Discussion discussed,
                        Map<Long, Long> transfers, Map<Long, List<AgendaActivity>> events, long reviewedThrough,
                        boolean awaitingCalendarAddress, List<PendingWebAddress.Entry> awaitingWebAddresses, AppSettings appSettings,
                        Map<OriginalPointer, Long> movedOriginals) throws IOException {
        newRule = newRule.keepWebScopes(newFeeds);
        var updatedTransfers = remainingTransfers(updated, itemTransfers, transfers);
        var updatedOriginals = remainingOriginalTransfers(updated, originalTransfers, movedOriginals, transfers);
        var separated = retainedSeparations(updated, keptApart, transfers);
        var updateHistory = mergedActivity(updated, transfers, events);
        var observed = updateObservations(updated, transfers, updateHistory, !events.isEmpty(), reviewedThrough);
        Properties values = new Properties();
        var nextSourceHistory = sourceIntakeHistory.save(items, transfers, System.currentTimeMillis(), zone, values);
        values.setProperty("format", "1");
        values.setProperty("application.bindings", appSettings.bindings());
        values.setProperty("application.names", appSettings.names());
        put(values, "next", newNextId);
        if (!syncJournal.isEmpty()) put(values, "sync.journal", syncJournal);
        if (observed.sequence > 0) put(values, "updates.sequence", observed.sequence);
        updatedTransfers.forEach((from, to) -> put(values, "merged." + from, to));
        updatedOriginals.forEach((from, to) -> put(values, ORIGINAL_TRANSFER + from.itemId + "." + from.key, to));
        transferredSyncProofs.forEach((from, key) -> { if (updatedTransfers.containsKey(from)) put(values, "mergedProof." + from, key); });
        if (!separated.isEmpty()) put(values, "duplicate.separate", separated.stream()
                .map(pair -> pair.first() + ":" + pair.other()).sorted().collect(java.util.stream.Collectors.joining("\n")));
        put(values, "rule.sources", String.join(",", newRule.sources().stream().map(Enum::name).toList()));
        put(values, "rule.kinds", String.join(",", newRule.kinds().stream().map(Enum::name).toList()));
        put(values, "rule.hours", newRule.reminderHours());
        put(values, "rule.change", newRule.notifyChanges());
        put(values, "rule.keywords", String.join("\n", newRule.keywords()));
        put(values, "rule.requireAllKeywords", newRule.requireAllKeywords());
        put(values, "rule.excludedKeywords", String.join("\n", newRule.excludedKeywords()));
        put(values, "rule.topicKeywords", String.join("\n", newRule.topicKeywords()));
        put(values, "rule.sourceScopes", ModelRules.encodeScopes(newRule));
        put(values, "rule.chatGroups", ModelRules.encodeGroups(newRule));
        put(values, "rule.chatAdditions", ModelRules.encodeChatAdditions(newRule));
        put(values, "rule.webScopes", ModelRules.encodeWebScopes(newRule));
        put(values, "rule.verifiedWebsites", String.join("\n", newRule.verifiedWebsites()));
        put(values, "rule.websiteNames", ModelRules.encodeWebsiteNames(newRule));
        put(values, "rule.courseProviders", IntakeConnections.encodeCourseProviders(newRule));
        try {
            put(values, "rule.itemRules", processing.json().toString());
            if (!memory.isEmpty()) put(values, "rule.memory", memory.encoded());
            if (agenda != null) put(values, "agenda.query", agenda.json().toString());
            if (selection != null) put(values, "agenda.results", selection.encoded());
            if (opened != null) put(values, "agenda.opened", opened.encode());
            if (discussed != null) put(values, "agenda.discussed", discussed.encoded());
        }
        catch (Exception invalid) { throw new IOException("无法保存事项规则。", invalid); }
        values.setProperty("rule.currentQqCourses", Boolean.toString(newRule.currentQqCourses()));
        put(values, "feeds", newFeeds.size());
        put(values, "pendingWebsites", PendingWebsites.encode(waiting));
        if (!rememberedPublicWebsites.isEmpty()) put(values, "rememberedPublicWebsites", PublicWebSync.encodeRemembered(rememberedPublicWebsites));
        if (awaitingCalendarAddress) put(values, "calendarAddressPending", true);
        if (!awaitingWebAddresses.isEmpty()) put(values, "pendingWebAddress", PendingWebAddress.encode(awaitingWebAddresses));
        for (int i = 0; i < newFeeds.size(); i++) put(values, "feed." + i, newFeeds.get(i));
        put(values, "items", updated.size());
        for (int i = 0; i < updated.size(); i++) {
            var item = updated.get(i);
            String key = "i." + i + ".";
            writeItem(values, key, item);
            var changes = updateHistory.get(item.id);
            if (changes != null) put(values, key + "activity", AgendaActivity.encode(changes));
            var mark = observed.entries.get(item.id);
            if (mark != null) put(values, key + "update", mark.encoded());
        }
        Files.createDirectories(path.toAbsolutePath().getParent());
        Path temporary = Files.createTempFile(path.toAbsolutePath().getParent(), "inbox-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                values.store(writer, "EasyDdl inbox");
            }
            try {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        items = List.copyOf(updated);
        sourceIntakeHistory = nextSourceHistory;
        applicationSettings = appSettings;
        rule = newRule;
        feeds = List.copyOf(newFeeds);
        pendingWebsites = List.copyOf(waiting);
        calendarAddressPending = awaitingCalendarAddress;
        pendingWebAddresses = awaitingWebAddresses;
        itemRules = processing;
        instructionMemory = memory;
        recentAgenda = agenda;
        agendaSelection = selection;
        recentlyOpened = opened;
        discussion = discussed;
        itemTransfers = updatedTransfers;
        originalTransfers = updatedOriginals;
        transferredSyncProofs = transferredSyncProofs.entrySet().stream().filter(entry -> updatedTransfers.containsKey(entry.getKey()))
                .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
        keptApart = separated;
        activity = updateHistory;
        pendingUpdates = Map.copyOf(observed.entries);
        updateSequence = observed.sequence;
        nextId = newNextId;
    }

    private static void writeItem(Properties values, String p, Item item) {
        put(values, p + "id", item.id);
        put(values, p + "kind", item.kind.name());
        put(values, p + "title", item.title);
        put(values, p + "identity", item.identity);
        put(values, p + "due", item.due);
        put(values, p + "link", item.link);
        put(values, p + "updated", item.updated);
        put(values, p + "done", item.done);
        put(values, p + "completedAt", item.completedAt);
        if (item.submitted) put(values, p + "submitted", true);
        if (!item.general.equals(GeneralItems.State.EMPTY)) put(values, p + "general", item.general.encode());
        put(values, p + "attention", item.attention);
        put(values, p + "sample", item.sample);
        put(values, p + "amended", item.amended);
        put(values, p + "reminded", item.remindedFor);
        put(values, p + "reminderOverride", item.reminderOverride);
        if (item.localDeadline != null) put(values, p + "localDeadline", item.localDeadline.encode());
        if (item.workDetail != null) {
            put(values, p + "work.overview", item.workDetail.overview);
            put(values, p + "work.prompts", item.workDetail.prompts);
            put(values, p + "work.attachments", item.workDetail.attachments);
            put(values, p + "work.deadline", item.workDetail.deadline);
        }
        put(values, p + "count", item.evidence.size());
        for (int j = 0; j < item.evidence.size(); j++) {
            Evidence source = item.evidence.get(j);
            String e = p + "e." + j + ".";
            put(values, e + "channel", source.channel.name());
            put(values, e + "origin", source.origin);
            put(values, e + "body", source.body);
            put(values, e + "time", source.time);
            put(values, e + "link", source.link);
            put(values, e + "key", source.key);
            if (!source.provenance.isEmpty()) put(values, e + "provenance", source.provenance);
            if (source.approximate) put(values, e + "approximate", true);
        }
    }

    private static WorkDetail readWorkDetail(Properties values, String p) {
        if (!values.containsKey(p + "work.prompts")) return null;
        Long deadline = null;
        try {
            deadline = nullable(values, p + "work.deadline");
            if (deadline != null && deadline <= 0) deadline = null;
        } catch (NumberFormatException invalid) { /* Keep the cached question when the optional date is damaged. */ }
        return new WorkDetail(values.getProperty(p + "work.overview", ""),
                values.getProperty(p + "work.prompts", ""), values.getProperty(p + "work.attachments", ""), deadline);
    }

    private static void put(Properties values, String key, Object value) {
        if (value != null) values.setProperty(key, value.toString());
    }

    private static int integer(Properties values, String key) {
        return Integer.parseInt(values.getProperty(key));
    }

    private static long number(Properties values, String key) {
        return Long.parseLong(values.getProperty(key));
    }

    private static Long nullable(Properties values, String key) {
        return values.containsKey(key) ? number(values, key) : null;
    }

    private static boolean yes(Properties values, String key) {
        return Boolean.parseBoolean(values.getProperty(key));
    }

    private static <E extends Enum<E>> EnumSet<E> enums(Class<E> type, String text) {
        EnumSet<E> result = EnumSet.noneOf(type);
        if (!text.isEmpty()) for (String name : text.split(",")) result.add(Enum.valueOf(type, name));
        return result;
    }

    private static String limited(String input, int limit) {
        String clean = input == null ? "" : input.trim();
        return clean.length() <= limit ? clean : clean.substring(0, limit);
    }

    private static boolean savedChatIdentity(String protocol, String origin, String body, long when, String key) {
        return digest("live:" + ChatHistory.evidenceKey(protocol, origin, body, when)).equals(key)
                || digest("live:" + ChatHistory.legacyEvidenceKey(protocol, origin, body, when)).equals(key);
    }

    private static String digest(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
