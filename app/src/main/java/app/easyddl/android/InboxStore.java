package app.easyddl.android;

import app.easyddl.core.ActionGuard;
import app.easyddl.core.AgendaActivity;
import app.easyddl.core.ApprovalReceipts;
import app.easyddl.core.AppDeadlineLearning;
import app.easyddl.core.AppDeadlineRequest;
import app.easyddl.core.ChatSignupChange;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.AgendaUpdate;
import app.easyddl.core.AgendaSource;
import app.easyddl.core.Intake;
import app.easyddl.core.IntakeProbe;
import app.easyddl.core.IntakeFeedback;
import app.easyddl.core.NotificationEvidenceIdentity;
import app.easyddl.core.PastedMessages;
import app.easyddl.core.LocalSync;
import app.easyddl.core.SyncFields;
import app.easyddl.core.SignupDeadlineRepair;
import app.easyddl.core.PublicWebSync;
import app.easyddl.core.SyncRules;
import app.easyddl.core.SourceCoverage;
import app.easyddl.core.SyncState;
import app.easyddl.core.ChatGroups;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.FeedReader;
import app.easyddl.core.FollowedTopic;
import app.easyddl.core.GeneralItems;
import app.easyddl.core.SignupMatch;
import app.easyddl.core.ScheduleMatch;
import app.easyddl.core.NoticeCopies;
import app.easyddl.core.HomeworkPatterns;
import app.easyddl.core.ChatNoticeParts;
import app.easyddl.core.HomeworkNoticeParts;
import app.easyddl.core.HomeworkMatch;
import app.easyddl.core.HomeworkDates;
import app.easyddl.core.HomeworkTiming;
import app.easyddl.core.HomeworkTitle;
import app.easyddl.core.DeadlineBasis;
import app.easyddl.core.DeadlineEdit;
import app.easyddl.core.DuplicateReview;
import app.easyddl.core.DuplicateResolution;
import app.easyddl.core.DeadlineFollowUp;
import app.easyddl.core.AgendaItemAction;
import app.easyddl.core.AgendaItemQuery;
import app.easyddl.core.WorkBrief;
import app.easyddl.core.WorkAttachments;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.AgendaReference;
import app.easyddl.core.ItemRules;
import app.easyddl.core.AgendaReminder;
import app.easyddl.core.AgendaSelection;
import app.easyddl.core.AgendaStatus;
import app.easyddl.core.CalendarCoverage;
import app.easyddl.core.CourseRoster;
import app.easyddl.core.CourseReview;
import app.easyddl.core.CourseDeadlineReview;
import app.easyddl.core.CourseBackfill;
import app.easyddl.core.CourseChecks;
import app.easyddl.core.SubmissionQuestion;
import app.easyddl.core.CourseSubmission;
import app.easyddl.core.ReminderSchedule;
import app.easyddl.core.ReminderProgress;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

final class InboxStore extends SQLiteOpenHelper {
    private static final String APPROVAL_ENVELOPE = "approval-envelope=";
    static final long HOUR = 60L * 60L * 1_000L;
    private static final CopyOnWriteArraySet<Runnable> OBSERVERS = new CopyOnWriteArraySet<>();
    private static final AtomicLong CHANGE_VERSION = new AtomicLong();
    private static final String ENTRY_COLUMNS =
            "id, kind, title, due, updated, done, attention, demo, link, remind_sent_due, changed, completed_at, submitted, general_state, reminder_override, local_deadline";
    private static final String LOCAL_DEADLINE = "COALESCE(local_deadline, '') GLOB '[0-9]*'";
    private static final String REMINDER_ELIGIBLE = "done = 0 AND demo = 0";
    private static final String PENDING_REMINDERS = REMINDER_ELIGIBLE + " AND attention = 0 AND NOT (" + LOCAL_DEADLINE + ")"
            + " AND due > ?"
            + " AND (general_state IS NULL OR general_state NOT GLOB '*\tcalendar:*:[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9][:\t]*')";

    record Entry(long id, Intake.Kind kind, String title, Long due, long updated, boolean done, boolean attention,
                 boolean demo, String link, Long reminderSentFor, boolean changed, Long completedAt, boolean submitted,
                 GeneralItems.State general, Integer reminderOverride, DeadlineEdit.Saved localDeadline) {
        HomeworkDates.Date correctedDeadline() { return DeadlineEdit.corrected(localDeadline); }
    }
    record Evidence(Intake.Source source, String context, String body, long timestamp, String link, boolean web, String key, String provenance) {
        Evidence(Intake.Source source, String context, String body, long timestamp, String link, boolean web, String key) {
            this(source, context, body, timestamp, link, web, key, "");
        }
    }
    record WorkDetail(String overview, String prompts, String attachments, Long deadline) {
        WorkBrief brief() { return new WorkBrief(overview, prompts, attachments); }

        WorkDetail fillFrom(WorkDetail other) {
            if (other == null) return this;
            return new WorkDetail(overview.isEmpty() ? other.overview : overview, prompts.isEmpty() ? other.prompts : prompts,
                    WorkAttachments.prefer(attachments, other.attachments), deadline == null ? other.deadline : deadline);
        }

        WorkDetail withoutDeadline() { return deadline == null ? this : new WorkDetail(overview, prompts, attachments, null); }
    }
    record TimedReminder(Entry entry, long deadline, long at, boolean repeated) {}
    record Result(long id, boolean added, boolean changed, List<AgendaSelection.Ref> refs) {
        static final Result IGNORED = new Result(-1, false, false);
        Result(long id, boolean added, boolean changed) { this(id, added, changed, List.of()); }
        Result withEvidence(String fingerprint) {
            return added ? new Result(id, true, changed, List.of(new AgendaSelection.Ref(id, fingerprint))) : this;
        }
    }

    private final Context context;
    private final Preferences preferences;
    private List<Long> withdrawnSignupReminders = List.of();

    InboxStore(Context context) {
        super(context.getApplicationContext(), "easyddl-inbox.db", null, 21);
        this.context = context.getApplicationContext();
        preferences = new Preferences(this.context);
    }

    @Override public void onConfigure(SQLiteDatabase database) {
        database.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE entries (
                    id INTEGER PRIMARY KEY, item_key TEXT UNIQUE, kind TEXT NOT NULL, title TEXT NOT NULL,
                    due INTEGER, updated INTEGER NOT NULL, done INTEGER NOT NULL DEFAULT 0,
                    attention INTEGER NOT NULL DEFAULT 0, demo INTEGER NOT NULL DEFAULT 0, link TEXT,
                    remind_sent_due INTEGER, changed INTEGER NOT NULL DEFAULT 0, completed_at INTEGER,
                    submitted INTEGER NOT NULL DEFAULT 0, action_key TEXT, general_state TEXT, reminder_override INTEGER, local_deadline TEXT
                )
                """);
        database.execSQL("""
                CREATE TABLE evidence (
                    id INTEGER PRIMARY KEY, entry_id INTEGER NOT NULL REFERENCES entries(id) ON DELETE CASCADE,
                    source TEXT NOT NULL, context TEXT NOT NULL, body TEXT NOT NULL, timestamp INTEGER NOT NULL,
                    link TEXT, fingerprint TEXT NOT NULL UNIQUE, action_key TEXT, provenance TEXT
                )
                """);
        database.execSQL("CREATE INDEX evidence_by_entry ON evidence(entry_id, timestamp)");
        database.execSQL("CREATE INDEX entries_by_action ON entries(kind, demo, action_key)");
        database.execSQL("CREATE INDEX evidence_by_action ON evidence(action_key, entry_id)");
        createWorkDetails(database);
        createEntryReferences(database);
        createActivityHistory(database);
        createAgendaUpdates(database);
        createSyncJournal(database);
        createSyncReceipts(database);
        createSyncActionRefs(database);
        createDuplicateSeparations(database);
        SourceIntakeHistory.create(database, System.currentTimeMillis());
    }

    @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        if (oldVersion < 1 || newVersion != 21) throw new IllegalStateException("Unsupported inbox schema upgrade");
        if (oldVersion == 1) database.execSQL("ALTER TABLE entries ADD COLUMN completed_at INTEGER");
        if (oldVersion < 3) database.execSQL("ALTER TABLE entries ADD COLUMN submitted INTEGER NOT NULL DEFAULT 0");
        if (oldVersion < 4) {
            database.execSQL("ALTER TABLE entries ADD COLUMN action_key TEXT");
            database.execSQL("ALTER TABLE entries ADD COLUMN general_state TEXT");
            database.execSQL("ALTER TABLE evidence ADD COLUMN action_key TEXT");
            migrateActionKeys(database, "entries", "SELECT id,link FROM entries WHERE kind IN ('EVENT','REFERENCE') AND link IS NOT NULL");
            migrateActionKeys(database, "evidence", "SELECT e.id,e.link FROM evidence e JOIN entries i ON i.id=e.entry_id"
                    + " WHERE i.kind IN ('EVENT','REFERENCE') AND e.link IS NOT NULL");
            database.execSQL("CREATE INDEX entries_by_action ON entries(kind, demo, action_key)");
            database.execSQL("CREATE INDEX evidence_by_action ON evidence(action_key, entry_id)");
        }
        if (oldVersion < 5) createWorkDetails(database);
        if (oldVersion < 6) database.execSQL("ALTER TABLE entries ADD COLUMN reminder_override INTEGER");
        if (oldVersion < 7) database.execSQL("ALTER TABLE entries ADD COLUMN local_deadline TEXT");
        if (oldVersion < 8) createEntryReferences(database);
        if (oldVersion < 9) createActivityHistory(database);
        else if (oldVersion < 10) {
            database.execSQL("ALTER TABLE agenda_activity ADD COLUMN before_time TEXT");
            database.execSQL("ALTER TABLE agenda_activity ADD COLUMN after_time TEXT");
        }
        if (oldVersion < 11) database.execSQL("ALTER TABLE evidence ADD COLUMN provenance TEXT");
        if (oldVersion < 12) createAgendaUpdates(database);
        if (oldVersion < 13) createSyncJournal(database);
        else if (oldVersion < 14) {
            database.execSQL("ALTER TABLE sync_journal ADD COLUMN workspace TEXT");
            UUID workspace = LocalSync.savedWorkspace(readSyncField(database, "stored"));
            if (workspace != null) database.execSQL("UPDATE sync_journal SET workspace = ? WHERE id = 1", new Object[]{workspace.toString()});
        }
        if (oldVersion < 15) createSyncReceipts(database);
        if (oldVersion < 16) createSyncActionRefs(database);
        if (oldVersion < 17) createDuplicateSeparations(database);
        if (oldVersion < 18) withdrawnSignupReminders = repairSignupDeadlines(database);
        if (oldVersion < 19) {
            if (oldVersion >= 12) {
                database.execSQL("DROP TRIGGER clear_processed_receipt");
                createProcessedUpdateTrigger(database);
            }
            database.execSQL("DELETE FROM agenda_updates WHERE entry_id IN (SELECT id FROM entries WHERE done <> 0)");
        }
        if (oldVersion < 20) SourceIntakeHistory.create(database, System.currentTimeMillis());
        if (oldVersion >= 5 && oldVersion < 21) database.execSQL("ALTER TABLE work_details ADD COLUMN deadline INTEGER");
    }

    SourceIntakeHistory.Input sourceIntakeHistory(long now, ZoneId zone) {
        return SourceIntakeHistory.read(getReadableDatabase(), now, zone);
    }

    List<CourseDeadlineReview.Gap> courseDeadlineGaps(CourseLinks.Provider provider, long now) {
        long cutoff = CourseReview.cutoff(now, ZoneId.systemDefault());
        String recent = Long.toString(cutoff);
        var rules = preferences.itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        var database = getReadableDatabase();
        var gaps = new ArrayList<CourseDeadlineReview.Gap>();
        for (var entry : query("kind = 'HOMEWORK' AND demo = 0 AND done = 0 AND submitted = 0 AND link IS NOT NULL AND (updated >= ? OR due >= ?)",
                new String[]{recent, recent}, "updated DESC, id DESC")) {
            if (entry.general().status().sourceClosed()
                    || !CourseDeadlineReview.covers(provider, entry.link(), entry.updated(), entry.due(), cutoff)) continue;
            var reason = CourseDeadlineReview.reason(effectiveDeadline(entry, rules, roster), entry.attention() && entry.correctedDeadline() == null);
            if (reason == null || compoundOnlyAssignment(database, entry)) continue;
            var ref = itemRef(entry.id());
            if (ref != null) gaps.add(new CourseDeadlineReview.Gap(ref, entry.title(), reason, entry.link()));
        }
        return gaps;
    }

    List<String> deadlinePreviewCourses(CourseLinks.Provider provider, long now, CoursePreviews.Attempts attempts) {
        var rules = preferences.itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        return CourseDeadlineReview.previewCourses(provider, courseDeadlineGaps(provider, now), attempts, now,
                gap -> workPreviewPriority(gap.ref().id(), CourseLinks.assignmentKey(gap.assignment()), rules, roster) == CoursePreviews.Priority.DEADLINE);
    }

    @Override public void onOpen(SQLiteDatabase database) {
        super.onOpen(database);
        var withdrawn = withdrawnSignupReminders;
        withdrawnSignupReminders = List.of();
        for (long id : withdrawn) Reminders.dismissDeadline(context, id);
    }

    private static List<Long> repairSignupDeadlines(SQLiteDatabase database) {
        var possible = new ArrayList<Entry>();
        try (var rows = database.rawQuery("SELECT " + ENTRY_COLUMNS + " FROM entries WHERE demo = 0 AND kind = 'EVENT'"
                + " AND due IS NOT NULL AND attention = 0 AND NOT EXISTS (SELECT 1 FROM sync_receipts"
                + " WHERE entry_id = entries.id AND source = 'WEB')", null)) {
            while (rows.moveToNext()) {
                var entry = entry(rows);
                if (SignupDeadlineRepair.eligible(generalItem(entry))) possible.add(entry);
            }
        }
        var withdrawn = new ArrayList<Long>();
        var zone = ZoneId.systemDefault();
        for (var entry : possible) {
            if (!SignupDeadlineRepair.usedWrongField(generalItem(entry), deadlineEvidence(evidence(database, entry.id())), zone)) continue;
            var values = new ContentValues();
            values.putNull("due");
            if (entry.correctedDeadline() == null) {
                if (Objects.equals(entry.reminderSentFor(), entry.due())) values.putNull("remind_sent_due");
                withdrawn.add(entry.id());
            }
            database.update("entries", values, "id = ?", new String[]{Long.toString(entry.id())});
        }
        return withdrawn;
    }

    private static void createDuplicateSeparations(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE duplicate_separations (
                    first_id INTEGER NOT NULL REFERENCES entries(id) ON DELETE CASCADE,
                    other_id INTEGER NOT NULL REFERENCES entries(id) ON DELETE CASCADE,
                    CHECK (first_id < other_id), PRIMARY KEY (first_id, other_id)
                )
                """);
        database.execSQL("CREATE INDEX duplicate_separations_other ON duplicate_separations(other_id)");
    }

    private static void createSyncJournal(SQLiteDatabase database) {
        database.execSQL("CREATE TABLE sync_journal (id INTEGER PRIMARY KEY CHECK (id = 1), stored TEXT NOT NULL, workspace TEXT)");
    }

    private static void createSyncReceipts(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE sync_receipts (
                    entry_id INTEGER NOT NULL REFERENCES entries(id) ON DELETE CASCADE,
                    source TEXT NOT NULL, received_at INTEGER NOT NULL,
                    PRIMARY KEY (entry_id, source)
                )
                """);
    }

    private static void createSyncActionRefs(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE sync_action_refs (
                    old_id INTEGER NOT NULL, fingerprint TEXT NOT NULL,
                    entry_id INTEGER NOT NULL REFERENCES entries(id) ON DELETE CASCADE,
                    PRIMARY KEY (old_id, fingerprint)
                )
                """);
        database.execSQL("CREATE INDEX sync_action_refs_by_entry ON sync_action_refs(entry_id)");
    }

    SyncState prepareSync(UUID workspace) throws Exception {
        var dismissed = new ArrayList<Long>();
        var result = preferences.withSyncSettings(() -> {
            var database = getWritableDatabase();
            database.beginTransaction();
            try {
                var local = observeSync(database, workspace, dismissed);
                saveSync(database, local.journal());
                database.setTransactionSuccessful();
                return local.outgoing();
            } finally { database.endTransaction(); }
        });
        if (!dismissed.isEmpty()) {
            for (long id : dismissed) Reminders.dismiss(context, id);
            changed();
            Reminders.restore(context);
        }
        return result;
    }

    SyncState applySync(UUID workspace, SyncState incoming) throws Exception {
        record AppliedSync(SyncState state, SyncRules.SourceChanges sources) {}
        var dismissed = new ArrayList<Long>();
        var result = preferences.withSyncSettings(() -> {
            var previousRule = preferences.rule();
            var previousFeeds = preferences.webFeeds();
            var previousPending = preferences.pendingWebsites();
            var database = getWritableDatabase();
            LocalSync savedJournal;
            database.beginTransaction();
            try {
                var prepared = observeSync(database, workspace, dismissed);
                var local = prepared.journal();
                var exchanged = prepared.outgoing().merge(incoming);
                var active = exchanged.items();
                var actionLayout = local.actionLayout(exchanged);
                LocalSync.requireSeparate(actionLayout, syncSeparations(database));
                var locations = actionLayout.locations();
                actionLayout.transfers().forEach((from, to) -> {
                    mergeSyncedAction(database, from, to);
                    dismissed.add(from);
                });
                locations.entrySet().removeIf(link -> {
                    if (!exchanged.isDeleted(link.getKey())) return false;
                    var item = find(database, "id", Long.toString(link.getValue()));
                    var canonical = item != null && item.kind() == Intake.Kind.HOMEWORK
                            ? LocalSync.assignmentId(workspace, CourseLinks.assignmentKey(item.link())) : null;
                    Long target = canonical == null ? null : locations.get(canonical);
                    var destination = canonical == null ? null : active.get(canonical);
                    boolean attach = LocalSync.replacesDeletedHomework(link.getKey(), canonical, destination)
                            && syncReference(database, link.getValue()) == null && !evidence(link.getValue()).isEmpty()
                            && (target == null || syncReference(database, target) != null);
                    if (!attach) {
                        database.delete("entries", "id = ?", new String[]{Long.toString(link.getValue())});
                        dismissed.add(link.getValue());
                    }
                    return true;
                });
                var before = local.state().items();
                var zone = ZoneId.systemDefault();
                long now = System.currentTimeMillis();
                for (var entry : active.entrySet()) {
                    boolean rebound = actionLayout.changed().contains(entry.getKey());
                    var previous = rebound ? null : before.get(entry.getKey());
                    Long id = locations.get(entry.getKey());
                    var current = id == null ? null : find(database, "id", Long.toString(id));
                    if (entry.getValue().equals(previous) && current != null
                            && !SyncFields.courseCompletionMismatch(entry.getValue(), current.done(), current.completedAt(), current.submitted())) continue;
                    var change = new LocalSync.Change(previous, entry.getValue(), exchanged.usesDeadlineRegisters());
                    long saved = restoreSync(database, entry.getKey(), current, change, zone, now, rebound);
                    locations.put(entry.getKey(), saved);
                    if (entry.getValue().completion().status() != SyncState.Status.OPEN) dismissed.add(saved);
                }
                var rules = preferences.syncRules();
                var memory = preferences.instructionMemory();
                var journal = local.applied(exchanged, locations, syncProjection(rules.items()), rules, memory);
                if (attachRestored(database, workspace, dismissed)) {
                    journal = journal.observe(syncProjection(rules.items()), id -> transferredSyncId(database, id), rules, memory);
                }
                savedJournal = journal.stageAgendaMemory(journal.state().restoreMemory(memory));
                saveSync(database, savedJournal);
                database.setTransactionSuccessful();
            } finally { database.endTransaction(); }
            preferences.applySyncSettings(savedJournal.state(), savedJournal.agendaReceipt());
            var feeds = preferences.webFeeds();
            boolean webConnectionsChanged = !previousFeeds.equals(feeds) || !previousPending.equals(preferences.pendingWebsites());
            return new AppliedSync(savedJournal.state(), SyncRules.sourceChanges(previousRule, preferences.rule(), feeds, webConnectionsChanged));
        });
        for (long id : dismissed) Reminders.dismiss(context, id);
        var sources = result.sources();
        if (sources.courses()) CourseSyncJob.schedule(context);
        if (sources.web()) WebFeedJob.schedule(context, false);
        NotificationCapture.replayChanges(context, sources.notifications());
        changed();
        Reminders.restore(context);
        return result.state();
    }

    private static String readSyncField(SQLiteDatabase database, String field) {
        try (var rows = database.query("sync_journal", new String[]{field}, "id = 1", null, null, null, null)) {
            return rows.moveToFirst() ? rows.getString(0) : null;
        }
    }

    private static UUID syncWorkspace(SQLiteDatabase database) {
        String workspace = readSyncField(database, "workspace");
        try { return workspace == null ? null : UUID.fromString(workspace); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private LocalSync.Prepared observeSync(SQLiteDatabase database, UUID workspace, List<Long> dismissed) throws Exception {
        var local = LocalSync.open(readSyncField(database, "stored"), workspace)
                .withCutoffLabels(preferences.homeworkPatterns().cutoffLabels())
                .acknowledgeAgendaMemory(preferences.syncAgendaReceipt());
        attachRestored(database, workspace, dismissed);
        var rules = preferences.syncRules();
        return local.prepare(syncProjection(rules.items()), id -> transferredSyncId(database, id), rules,
                preferences.instructionMemory(), syncSeparations(database));
    }

    void verifySync(UUID workspace, SyncState incoming) throws java.io.IOException {
        var database = getReadableDatabase();
        var separated = syncSeparations(database);
        if (separated.isEmpty()) return;
        try {
            var journal = LocalSync.open(readSyncField(database, "stored"), workspace);
            LocalSync.requireSeparate(journal.actionLayout(incoming), separated);
        } catch (java.io.IOException unavailable) { throw unavailable; }
        catch (Exception unavailable) { throw new java.io.IOException("无法核对本机同步记录。", unavailable); }
    }

    private static Set<DuplicateResolution.Pair> syncSeparations(SQLiteDatabase database) {
        var pairs = new HashSet<DuplicateResolution.Pair>();
        try (var rows = database.rawQuery("SELECT first_id, other_id FROM duplicate_separations", null)) {
            while (rows.moveToNext()) pairs.add(new DuplicateResolution.Pair(rows.getLong(0), rows.getLong(1)));
        }
        return pairs;
    }

    private void mergeSyncedAction(SQLiteDatabase database, long from, long to) {
        var survivor = find(database, "id", Long.toString(to));
        var duplicate = find(database, "id", Long.toString(from));
        var authority = duplicate.link() != null && (survivor.link() == null || duplicate.general().decidedAt() > survivor.general().decidedAt())
                ? duplicate : survivor;
        boolean survivorOriginal = hasOriginalEvidence(database, to);
        boolean duplicateOriginal = hasOriginalEvidence(database, from);
        var original = survivorOriginal == duplicateOriginal ? null : survivorOriginal ? survivor : duplicate;
        Long due = original == null ? survivor.due() == null ? duplicate.due() : survivor.due() : original.due();
        var general = original == null ? authority.general() : original.general();
        var values = new ContentValues();
        if (!Objects.equals(survivor.due(), due)) values.put("due", due);
        if (duplicate.attention()) values.put("attention", 1);
        if (authority == duplicate) {
            values.put("link", duplicate.link());
            values.put("action_key", GeneralItems.linkKey(duplicate.link()));
        }
        if (!survivor.general().equals(general)) values.put("general_state", general.encode());
        if (values.size() > 0) database.update("entries", values, "id = ?", new String[]{Long.toString(to)});
        rememberSyncAction(database, from, syncReference(database, from), to);
        database.execSQL("UPDATE sync_action_refs SET entry_id = ? WHERE entry_id = ?", new Object[]{to, from});
        absorbEvidence(database, from, to);
    }

    private static boolean hasOriginalEvidence(SQLiteDatabase database, long id) {
        try (var rows = database.query("evidence", new String[]{"entry_id"}, "entry_id = ? AND timestamp > 0",
                new String[]{Long.toString(id)}, null, null, null, "1")) {
            return rows.moveToFirst();
        }
    }

    private static void rememberSyncAction(SQLiteDatabase database, long from, String fingerprint, long to) {
        if (fingerprint != null) database.execSQL("INSERT OR REPLACE INTO sync_action_refs (old_id, fingerprint, entry_id) VALUES (?, ?, ?)",
                new Object[]{from, fingerprint, to});
    }

    private Map<Long, LocalSync.NativeItem> syncProjection(ItemRules rules) {
        var result = new HashMap<Long, LocalSync.NativeItem>();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        var publishers = PublicWebSync.publicationOrigins(preferences.rule(), preferences.webFeeds());
        var database = getReadableDatabase();
        var receipts = readReceipts(database,
                "SELECT entry_id, source, MIN(timestamp) FROM evidence WHERE timestamp > 0 AND source != 'APP' GROUP BY entry_id, source");
        var courseOutcomes = courseSyncOutcomes(database);
        var originals = new HashSet<Long>();
        try (var rows = database.rawQuery("SELECT DISTINCT entry_id FROM evidence WHERE timestamp > 0", null)) {
            while (rows.moveToNext()) originals.add(rows.getLong(0));
        }
        var zone = ZoneId.systemDefault();
        for (var item : all()) {
            if (item.demo()) continue;
            var recovered = recoveredDeadlineBasis(item, rules, roster);
            var date = DeadlineBasis.source(item.due(), zone, recovered::date);
            String action = SyncFields.actionKind(item.kind()) && item.link() != null ? SyncFields.confirmedAction(item.kind(), item.link(),
                    evidence(item.id()).stream().map(record -> new SyncFields.ActionOriginal(record.body(), record.link(), record.timestamp(),
                                    record.web() ? PublicWebSync.originalOrigin(publishers, record.provenance(), record.timestamp()) : "",
                                    record.web() && SignupMatch.inspected(record.context())))
                            .collect(java.util.stream.Collectors.toList()), zone) : null;
            result.put(item.id(), SyncFields.project(item.kind(), item.title(), item.updated(), date, item.localDeadline(),
                    originals.contains(item.id()), SyncFields.sourceWithdrawn(item.general(), recovered),
                    item.general(), item.done(), item.completedAt(), item.submitted(), item.reminderOverride(),
                    item.link(), receipts.getOrDefault(item.id(), Map.of()), action, courseOutcomes.get(item.id())));
        }
        return result;
    }

    private static Map<Long, SyncState.CourseOutcome> courseSyncOutcomes(SQLiteDatabase database) {
        var result = new HashMap<Long, SyncState.CourseOutcome>();
        try (var rows = database.rawQuery("""
                SELECT entry_id,
                       MAX(CASE WHEN kind = 'SUBMITTED' THEN occurred_at ELSE 0 END),
                       MAX(CASE WHEN kind = 'REOPENED' THEN occurred_at ELSE 0 END)
                FROM agenda_activity
                WHERE source = 'CHAOXING' AND kind IN ('SUBMITTED', 'REOPENED')
                GROUP BY entry_id
                """, null)) {
            while (rows.moveToNext()) {
                var outcome = SyncFields.courseOutcome(rows.getLong(1), rows.getLong(2));
                if (outcome != null) result.put(rows.getLong(0), outcome);
            }
        }
        return result;
    }

    Map<Long, Map<ItemRules.Source, Long>> syncedReceipts() { return readSyncReceipts(getReadableDatabase()); }

    private static Map<Long, Map<ItemRules.Source, Long>> readSyncReceipts(SQLiteDatabase database) {
        return readReceipts(database, "SELECT entry_id, source, received_at FROM sync_receipts");
    }

    private static Map<Long, Map<ItemRules.Source, Long>> readReceipts(SQLiteDatabase database, String query) {
        var result = new HashMap<Long, Map<ItemRules.Source, Long>>();
        try (var rows = database.rawQuery(query, null)) {
            while (rows.moveToNext()) {
                result.computeIfAbsent(rows.getLong(0), id -> new EnumMap<>(ItemRules.Source.class))
                        .put(ItemRules.Source.valueOf(rows.getString(1)), rows.getLong(2));
            }
        }
        return result;
    }

    private static long transferredSyncId(SQLiteDatabase database, long id) {
        try (var rows = database.rawQuery("SELECT DISTINCT v.entry_id FROM item_merges m JOIN evidence v ON v.fingerprint=m.fingerprint"
                + " WHERE m.old_id=? LIMIT 2", new String[]{Long.toString(id)})) {
            if (!rows.moveToFirst()) return id;
            long destination = rows.getLong(0);
            return rows.moveToNext() ? id : destination;
        }
    }

    private boolean attachRestored(SQLiteDatabase database, UUID workspace, List<Long> dismissed) {
        try (var restored = database.rawQuery("SELECT 1 FROM entries WHERE kind='HOMEWORK' AND item_key LIKE 'live:sync:%' LIMIT 1", null)) {
            if (!restored.moveToFirst()) return false;
        }
        var candidates = new LinkedHashMap<Long, String>();
        try (var rows = database.rawQuery("""
                SELECT e.id, e.link FROM entries e WHERE e.kind='HOMEWORK' AND e.demo=0 AND e.link IS NOT NULL
                    AND COALESCE(e.item_key, '') NOT LIKE 'live:sync:%' AND EXISTS (SELECT 1 FROM evidence v WHERE v.entry_id=e.id)
                ORDER BY e.id
                """, null)) {
            while (rows.moveToNext()) candidates.put(rows.getLong(0), rows.getString(1));
        }
        var attached = new HashSet<Long>();
        for (var candidate : candidates.entrySet()) {
            String key = CourseLinks.assignmentKey(candidate.getValue());
            if (key == null) continue;
            var anchor = find(database, "item_key", LocalSync.restoredAssignment(workspace, key));
            if (anchor == null || anchor.kind() != Intake.Kind.HOMEWORK) continue;
            var source = find(database, "id", Long.toString(candidate.getKey()));
            if (source == null || keptApart(database, anchor.id(), source.id())) continue;
            mergeHomework(database, anchor, source, key, true);
            attached.add(anchor.id());
            dismissed.add(source.id());
        }
        var zone = ZoneId.systemDefault();
        for (long id : attached) {
            var revised = HomeworkDates.revisionDecision(deadlineEvidence(evidence(id)), zone);
            if (revised != null) applyHomeworkRevision(database, id, revised, false);
            if (find(database, "id", Long.toString(id)).done()) dismissed.add(id);
        }
        return !attached.isEmpty();
    }

    private static void saveSync(SQLiteDatabase database, LocalSync journal) throws Exception {
        var values = new ContentValues();
        values.put("id", 1);
        values.put("stored", journal.encode());
        values.put("workspace", journal.workspace().toString());
        if (database.replaceOrThrow("sync_journal", null, values) < 0) throw new IllegalStateException("无法保存同步记录。");
        var previous = readSyncReceipts(database);
        var next = journal.receiptIndex();
        for (long id : previous.keySet()) {
            if (!previous.get(id).equals(next.get(id))) {
                database.delete("sync_receipts", "entry_id = ?", new String[]{Long.toString(id)});
            }
        }
        for (var entry : next.entrySet()) {
            if (entry.getValue().equals(previous.get(entry.getKey()))) continue;
            for (var receipt : entry.getValue().entrySet()) {
                values.clear();
                values.put("entry_id", entry.getKey());
                values.put("source", receipt.getKey().name());
                values.put("received_at", receipt.getValue());
                database.insertOrThrow("sync_receipts", null, values);
            }
        }
    }

    private long restoreSync(SQLiteDatabase database, UUID portableId, Entry local, LocalSync.Change change, ZoneId zone, long now,
                             boolean rebound) throws IOException {
        var remote = change.incoming();
        var summary = remote.summary();
        var applied = SyncFields.apply(change, local == null ? null : local.due(), local == null ? null : local.localDeadline(),
                local == null ? GeneralItems.State.EMPTY : local.general(), local != null && !evidence(local.id()).isEmpty(),
                local != null && local.done(), local == null ? null : local.completedAt(), local != null && local.submitted(), zone, now);
        var values = new ContentValues();
        if (change.summaryChanged()) values.put("title", summary.title());
        values.put("due", applied.due());
        values.put("local_deadline", applied.correction() == null ? null : applied.correction().encode());
        values.put("general_state", applied.general().encode());
        values.put("done", applied.done() ? 1 : 0);
        values.put("completed_at", applied.completedAt());
        values.put("submitted", applied.submitted() ? 1 : 0);
        if (change.reminderChanged()) values.put("reminder_override", remote.reminderMinutes());
        if (change.summaryChanged() && (local == null || syncReference(database, local.id()) != null && evidence(local.id()).isEmpty())) {
            values.put("kind", summary.kind().name());
            values.put("updated", summary.collectedAt());
        }
        if (local == null) {
            values.put("item_key", LocalSync.restoredIdentity(portableId));
            return insertEntry(database, values);
        }
        if (rebound) {
            String oldKey = syncReference(database, local.id());
            String identity = LocalSync.restoredIdentity(portableId);
            if (oldKey != null && !oldKey.equals(digest(identity))) {
                rememberSyncAction(database, local.id(), oldKey, local.id());
                values.put("item_key", identity);
            }
        }
        database.update("entries", values, "id = ?", new String[]{Long.toString(local.id())});
        if (change.reminderChanged() && local.reminderSentFor() != null) {
            var current = find(database, "id", Long.toString(local.id()));
            var settings = preferences.reminderSettings();
            var roster = settings.rules().rules().isEmpty() ? null : CourseChatGroups.roster(context);
            Long previousDeadline = exactDeadline(local, settings.rules(), roster);
            Long deadline = current == null ? null : exactDeadline(current, settings.rules(), roster);
            if (deadline != null && Objects.equals(previousDeadline, deadline)) {
                var progress = ReminderProgress.read(context.getFilesDir().toPath(), now);
                if (progress.seedChangedPlan(current.id(), deadline, current.reminderSentFor(),
                        reminderLeads(local, settings, roster, deadline), reminderLeads(current, settings, roster, deadline), now)) {
                    progress.save(now);
                }
            }
        }
        return local.id();
    }

    private static void createAgendaUpdates(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE agenda_updates (
                    seq INTEGER PRIMARY KEY AUTOINCREMENT,
                    entry_id INTEGER NOT NULL UNIQUE REFERENCES entries(id) ON DELETE CASCADE,
                    change_key TEXT
                )
                """);
        createProcessedUpdateTrigger(database);
    }

    private static void createProcessedUpdateTrigger(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TRIGGER clear_processed_receipt AFTER UPDATE OF done ON entries WHEN NEW.done <> 0
                BEGIN
                    DELETE FROM agenda_updates WHERE entry_id = NEW.id;
                END
                """);
    }

    int updateCount() {
        try (var count = getReadableDatabase().compileStatement("SELECT COUNT(*) FROM agenda_updates")) {
            return (int) count.simpleQueryForLong();
        }
    }

    List<AgendaUpdate> updates() {
        var result = new ArrayList<AgendaUpdate>();
        try (var rows = getReadableDatabase().rawQuery("SELECT seq, entry_id, change_key FROM agenda_updates ORDER BY seq DESC", null)) {
            while (rows.moveToNext()) result.add(new AgendaUpdate(rows.getLong(0), rows.getLong(1),
                    rows.isNull(2) ? null : AgendaActivity.Key.stored(rows.getString(2))));
        }
        return result;
    }

    void reviewUpdates(long through) {
        if (through > 0) getWritableDatabase().delete("agenda_updates", "seq <= ?", new String[]{Long.toString(through)});
    }

    private static void createActivityHistory(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE agenda_activity (
                    entry_id INTEGER NOT NULL REFERENCES entries(id) ON DELETE CASCADE,
                    kind TEXT NOT NULL, source TEXT NOT NULL, occurred_at INTEGER NOT NULL, before_time TEXT, after_time TEXT,
                    PRIMARY KEY (entry_id, kind, source, occurred_at)
                )
                """);
    }

    private void createEntryReferences(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE item_merges (
                    old_id INTEGER NOT NULL, fingerprint TEXT NOT NULL REFERENCES evidence(fingerprint) ON DELETE CASCADE,
                    PRIMARY KEY (old_id, fingerprint)
                )
                """);
        database.execSQL("CREATE INDEX item_merges_by_evidence ON item_merges(fingerprint)");
        // Older inboxes used a reusable SQLite row ID. A saved reference must never revive on a new item.
        database.execSQL("CREATE TABLE entry_sequence (id INTEGER PRIMARY KEY CHECK (id = 1), next_id INTEGER NOT NULL)");
        database.execSQL("INSERT INTO entry_sequence (id, next_id) SELECT 1, COALESCE(MAX(id), 0) + 1 FROM entries");
        var preferences = new Preferences(context);
        var selection = preferences.agendaSelection();
        long latest = selection == null ? 0 : selection.refs().stream().mapToLong(AgendaSelection.Ref::id).max().orElse(0);
        var opened = preferences.recentlyOpened();
        var discussed = preferences.recentlyDiscussed();
        if (opened != null) latest = Math.max(latest, opened.ref().id());
        if (discussed != null) latest = Math.max(latest, discussed.ref().id());
        if (latest > 0 && latest < Long.MAX_VALUE) {
            database.execSQL("UPDATE entry_sequence SET next_id = MAX(next_id, ?) WHERE id = 1", new Object[]{latest + 1});
        }
    }

    private static long insertEntry(SQLiteDatabase database, ContentValues values) {
        try (var next = database.compileStatement("SELECT next_id FROM entry_sequence WHERE id = 1")) {
            values.put("id", next.simpleQueryForLong());
        }
        database.execSQL("UPDATE entry_sequence SET next_id = next_id + 1 WHERE id = 1");
        long id = database.insertOrThrow("entries", null, values);
        if (!Boolean.TRUE.equals(values.getAsBoolean("demo")) && !Boolean.TRUE.equals(values.getAsBoolean("done"))) {
            database.execSQL("INSERT INTO agenda_updates (entry_id) VALUES (?)", new Object[]{id});
        }
        return id;
    }

    private static long insertLocalEntry(SQLiteDatabase database, ContentValues values, long intakeAt) {
        long id = insertEntry(database, values);
        if (!Boolean.TRUE.equals(values.getAsBoolean("demo"))) SourceIntakeHistory.item(database, id, intakeAt);
        return id;
    }

    private static void createWorkDetails(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE work_details (
                    entry_id INTEGER PRIMARY KEY REFERENCES entries(id) ON DELETE CASCADE,
                    assignment_key TEXT NOT NULL, overview TEXT NOT NULL, prompts TEXT NOT NULL, attachments TEXT NOT NULL,
                    deadline INTEGER
                )
                """);
    }

    private static void migrateActionKeys(SQLiteDatabase database, String table, String select) {
        try (Cursor rows = database.rawQuery(select, null)) {
            while (rows.moveToNext()) {
                String canonical = GeneralItems.linkKey(rows.getString(1));
                if (canonical == null) continue;
                var values = new ContentValues();
                values.put("action_key", canonical);
                database.update(table, values, "id = ?", new String[]{Long.toString(rows.getLong(0))});
            }
        }
    }

    Result capture(Intake.Source source, String origin, String body, long timestamp, Intake.Kind chosen, boolean demo) {
        return capture(source, origin, body, timestamp, chosen, demo, false, null, null, null, null, null);
    }

    boolean importedOriginal(Intake.Source source, String origin, String body, long time) {
        String day = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toString();
        String fingerprint = messageFingerprint("live:", source, trim(origin, 240), day + '\n', trim(body, 12_000));
        return hasOriginal(getReadableDatabase(), fingerprint);
    }

    private <T> T writeWithSettings(java.util.function.Function<SQLiteDatabase, T> action) {
        // Match sync and source refreshes: settings lock first, SQLite writer second.
        return preferences.withSyncSettings(() -> {
            var database = getWritableDatabase();
            database.beginTransaction();
            try {
                T result = action.apply(database);
                database.setTransactionSuccessful();
                return result;
            } finally { database.endTransaction(); }
        });
    }

    List<Result> captureImport(PastedMessages.Prepared prepared) {
        if (!prepared.dated()) {
            var message = prepared.messages().get(0);
            return List.of(capture(prepared.source(), prepared.origin(), message.body(), message.time(), prepared.chosen(), false));
        }
        if (prepared.messages().isEmpty()) return List.of();
        var afterCommit = new ArrayList<Runnable>();
        var results = writeWithSettings(database -> {
            var saved = new ArrayList<Result>();
            for (var message : prepared.messages()) {
                saved.add(capture(prepared.source(), prepared.origin(), message.body(), message.time(), prepared.chosen(),
                        false, false, null, null, null, null, null, message.candidate(), afterCommit));
            }
            return saved;
        });
        afterCommit.forEach(Runnable::run);
        return results;
    }

    Result captureNotification(Intake.Source source, String origin, String group, String body, long timestamp) {
        return captureNotification(source, origin, group, body, timestamp, null);
    }

    Result captureNotification(Intake.Source source, String origin, String group, String body, long timestamp, CourseChatGroups.Observation conversation) {
        return captureNotification(source, origin, group, body, timestamp, conversation, null);
    }

    Result captureNotification(Intake.Source source, String origin, String group, String body, long timestamp,
                               CourseChatGroups.Observation conversation, Intake.Kind requiredKind) {
        return captureNotification(source, origin, group, body, timestamp, conversation, requiredKind, false);
    }

    Result captureNotification(Intake.Source source, String origin, String group, String body, long timestamp,
                               CourseChatGroups.Observation conversation, Intake.Kind requiredKind, boolean restoring) {
        return captureNotification(source, origin, group, body, timestamp, conversation, requiredKind, restoring, false);
    }

    Result captureNotification(Intake.Source source, String origin, String group, String body, long timestamp,
                               CourseChatGroups.Observation conversation, Intake.Kind requiredKind, boolean restoring, boolean trustedMessageTime) {
        var zone = ZoneId.systemDefault();
        var parts = ChatNoticeParts.split(source, origin, body, timestamp, zone);
        Result result = parts.isEmpty()
                ? capture(source, origin, body, timestamp, null, false, false, null, group, null, null,
                        conversation, null, null, "", requiredKind, restoring, "", trustedMessageTime)
                : captureChatNotice(source, origin, group, body, timestamp, conversation, zone,
                        parts.stream().filter(part -> requiredKind == null || part.kind() == requiredKind)
                                .map(ChatNoticeParts.Part::body).collect(Collectors.toList()), HomeworkNoticeParts.allLinked(parts), requiredKind, restoring,
                        trustedMessageTime);
        var full = preferences.rule();
        if (parts.isEmpty() && group != null && !group.isBlank()
                && full.chatRoutes(source, group).stream().anyMatch(Intake.Rule::requireAllKeywords)) {
            var candidate = Intake.parse(source, origin, body, timestamp, zone, null);
            if (requiredKind == null || candidate != null && candidate.kind() == requiredKind) {
                IntakeFeedback.observe(context.getFilesDir().toPath(), IntakeFeedback.chat(full, source, group, candidate,
                        origin, body, result.id() > 0, timestamp), System.currentTimeMillis());
            }
        }
        if (conversation != null && result.id() > 0) {
            var item = find(result.id());
            if (item != null && item.kind() == Intake.Kind.HOMEWORK) CourseSyncJob.schedule(context);
        }
        if (result.added()) {
            new Preferences(context).recordNotification(source, System.currentTimeMillis());
            changed();
        }
        return result;
    }

    void captureAppNotification(app.easyddl.core.AppNotice.Binding binding, String title, String body, long timestamp) {
        captureAppNotification(binding, title, body, timestamp, null);
    }

    Result captureAppNotification(app.easyddl.core.AppNotice.Binding binding, String title, String body, long timestamp, Intake.Kind requiredKind) {
        return captureAppNotification(binding, title, body, timestamp, requiredKind, false);
    }

    Result captureAppNotification(app.easyddl.core.AppNotice.Binding binding, String title, String body, long timestamp,
                                  Intake.Kind requiredKind, boolean approvalEnvelope) {
        String original = app.easyddl.core.AppNotice.original(title, body);
        String text = trim(original, 12_000);
        String origin = binding.context(title);
        var rule = preferences.rule();
        var zone = ZoneId.systemDefault();
        var result = binding.probe(origin, text, timestamp, zone, rule.excludedKeywords());
        var candidate = result.candidate();
        if (requiredKind != null && (candidate == null || candidate.kind() != requiredKind)) return Result.IGNORED;
        if (binding.scope().requireAllKeywords()) IntakeFeedback.observe(context.getFilesDir().toPath(),
                IntakeFeedback.application(binding, rule, result, origin, text, timestamp), System.currentTimeMillis());
        if (!result.included()) return Result.IGNORED;
        String envelope = approvalEnvelope && original.length() <= 12_000 && candidate.kind() == Intake.Kind.OTHER && preferences.capturing()
                && binding.equals(preferences.appNotices().get(binding.identity()))
                ? CourseProgress.hash("direct-approval-envelope\n" + binding.identity()) : "";
        Result saved = null;
        if (!envelope.isEmpty()) {
            var approval = ApprovalReceipts.approved(text, timestamp, zone);
            if (approval != null) saved = captureApproval(binding, origin, text, timestamp, approval, envelope, zone);
            else if (ApprovalReceipts.pending(text, zone)) {
                saved = recoverApproval(binding, origin, text, timestamp, candidate.link(), envelope, zone);
            }
        }
        if (saved == null) {
            var afterCommit = envelope.isEmpty() ? null : new ArrayList<Runnable>();
            saved = capture(Intake.Source.APP, origin, text, timestamp, null, false, false, null, null,
                    null, null, null, candidate, afterCommit, binding.identity(), null, false, envelope);
            if (afterCommit != null) afterCommit.forEach(Runnable::run);
        }
        if (saved.added()) {
            preferences.recordNotification(Intake.Source.APP, System.currentTimeMillis());
            changed();
        }
        return saved;
    }

    private Result captureApproval(app.easyddl.core.AppNotice.Binding binding, String origin, String text, long timestamp,
                                   ApprovalReceipts.Approval approval, String envelope, ZoneId zone) {
        String appKey = AgendaSource.applicationKey(binding.identity());
        String fingerprint = digest("live:approval\n" + appKey + '\n' + approval.identity() + '\n' + approval.completedAt());
        var database = getWritableDatabase();
        long id;
        database.beginTransaction();
        try {
            var match = ApprovalReceipts.match(appKey, approval, approvalOriginals(database, appKey, envelope), zone);
            if (match == null) return null;
            id = match.itemId();
            if (!match.settle() || hasOriginal(database, fingerprint) || protectedApprovals(database).contains(id)) {
                return new Result(id, false, false);
            }
            var entry = find(database, "id", Long.toString(id));
            if (entry == null || entry.general().status().sourceClosed()
                    || separateApproval(database, id, id, appKey, approval.identity())) return null;
            insertEvidence(database, id, Intake.Source.APP, trim(origin, 240), text, timestamp, entry.link(),
                    fingerprint, false, null, appKey, "", envelope, false, System.currentTimeMillis());
            settleApproval(database, entry, match.completedAt());
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        return afterApproval(id, true);
    }

    private Result recoverApproval(app.easyddl.core.AppNotice.Binding binding, String origin, String text, long timestamp,
                                   String originalLink, String envelope, ZoneId zone) {
        String identity = ApprovalReceipts.identityForLink(originalLink);
        if (identity == null) return null;
        String appKey = AgendaSource.applicationKey(binding.identity());
        String day = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().toString();
        String fingerprint = messageFingerprint("live:", Intake.Source.APP, binding.identity(), day + '\n', text);
        var database = getWritableDatabase();
        long id;
        boolean added;
        boolean settle;
        database.beginTransaction();
        try {
            var originals = approvalOriginals(database, appKey, envelope);
            var protectedItems = protectedApprovals(database);
            var match = ApprovalReceipts.recover(appKey, text, timestamp, originals, protectedItems, zone);
            settle = match != null;
            // A proven late original still belongs to the protected item and cannot create another pending card.
            if (!settle && !protectedItems.isEmpty()) match = ApprovalReceipts.recover(appKey, text, timestamp, originals, Set.of(), zone);
            if (match == null) return null;
            id = match.itemId();
            var entry = find(database, "id", Long.toString(id));
            if (entry == null || entry.general().status().sourceClosed() || !identity.equals(ApprovalReceipts.identityForLink(entry.link()))
                    || separateApproval(database, id, id, appKey, identity)) return null;

            try (var rows = database.rawQuery("SELECT entry_id, timestamp, provenance FROM evidence WHERE fingerprint = ?",
                    new String[]{fingerprint})) {
                added = !rows.moveToFirst();
                if (!added) {
                    if (rows.getLong(0) != id) return null;
                    attachSource(database, fingerprint, rows.getString(2), rows.getLong(1), appKey, "", timestamp, envelope);
                }
            }
            if (added) insertEvidence(database, id, Intake.Source.APP, trim(origin, 240), text, timestamp, originalLink,
                    fingerprint, false, null, appKey, "", envelope, false, System.currentTimeMillis());
            if (settle) settleApproval(database, entry, match.completedAt());
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        if (settle) {
            if (!added) changed();
            return afterApproval(id, added);
        }
        return new Result(id, added, false);
    }

    private static List<ApprovalReceipts.Original> approvalOriginals(SQLiteDatabase database, String appKey, String envelope) {
        var originals = new ArrayList<ApprovalReceipts.Original>();
        try (var rows = database.rawQuery("""
                SELECT v.entry_id, v.body, v.timestamp, v.provenance
                FROM evidence v JOIN entries e ON e.id = v.entry_id
                WHERE v.source = 'APP' AND e.kind = 'OTHER' AND e.demo = 0 AND instr(v.provenance, ?) > 0
                """, new String[]{envelopePrefix(envelope)})) {
            while (rows.moveToNext()) {
                String proof = rows.getString(3);
                long observed = approvalEnvelopeAt(proof, envelope);
                if (observed > 0 && AgendaSource.receipts(proof, rows.getLong(2)).containsKey(appKey)) {
                    originals.add(new ApprovalReceipts.Original(rows.getLong(0), appKey, rows.getString(1), observed));
                }
            }
        }
        return originals;
    }

    private static boolean separateApproval(SQLiteDatabase database, long pending, long receipt, String appKey, String identity) {
        try (var rows = database.rawQuery("""
                SELECT e.link, v.link, v.provenance, v.timestamp FROM evidence v JOIN entries e ON e.id = v.entry_id
                WHERE v.source = 'APP' AND e.kind = 'OTHER' AND e.demo = 0 AND e.id NOT IN (?, ?) AND instr(v.provenance, ?) > 0
                """, new String[]{Long.toString(pending), Long.toString(receipt), appKey})) {
            while (rows.moveToNext()) {
                if (AgendaSource.receipts(rows.getString(2), rows.getLong(3)).containsKey(appKey)
                        && (identity.equals(ApprovalReceipts.identityForLink(rows.getString(0)))
                        || identity.equals(ApprovalReceipts.identityForLink(rows.getString(1))))) return true;
            }
        }
        return false;
    }

    private Result reconcileApprovalSplit(SQLiteDatabase database, Result observed, String appKey, String envelope,
                                          String body, ZoneId zone, List<Runnable> afterCommit) {
        if (envelope.isEmpty()) return observed;
        String identity = ApprovalReceipts.identityForNotice(body, zone);
        if (identity == null) return observed;
        var split = ApprovalReceipts.split(appKey, identity, approvalOriginals(database, appKey, envelope), protectedApprovals(database), zone);
        if (split == null || observed.id() != split.pendingItemId() && observed.id() != split.receiptItemId()) return observed;
        long survivor = split.pendingItemId();
        long donor = split.receiptItemId();
        var pending = find(database, "id", Long.toString(survivor));
        var receipt = find(database, "id", Long.toString(donor));
        if (!openApproval(pending, identity) || !openApproval(receipt, identity)
                || keptApart(database, survivor, donor) || receiptHasLocalState(database, receipt)
                || separateApproval(database, survivor, donor, appKey, identity)
                || !exclusiveApprovalPair(database, survivor, donor, appKey, envelope, identity)) return observed;

        absorbEvidence(database, donor, survivor);
        settleApproval(database, pending, split.completedAt());
        // This action runs after the transaction that records both the merge and the completion.
        afterCommit.add(() -> {
            Reminders.dismiss(context, donor);
            afterApproval(survivor, false);
            changed();
        });
        return new Result(survivor, observed.added(), false);
    }

    private static boolean openApproval(Entry entry, String identity) {
        return entry != null && entry.kind() == Intake.Kind.OTHER && !entry.demo() && !entry.done() && !entry.submitted()
                && entry.completedAt() == null && !entry.attention() && GeneralItems.State.EMPTY.equals(entry.general())
                && identity.equals(ApprovalReceipts.identityForLink(entry.link()));
    }

    private static boolean receiptHasLocalState(SQLiteDatabase database, Entry receipt) {
        if (receipt.due() != null || receipt.localDeadline() != null || receipt.reminderOverride() != null
                || receipt.reminderSentFor() != null || receipt.changed() || syncReference(database, receipt.id()) != null) return true;
        String id = Long.toString(receipt.id());
        try (var rows = database.rawQuery("""
                SELECT 1 FROM agenda_activity WHERE entry_id = ?
                UNION ALL SELECT 1 FROM sync_receipts WHERE entry_id = ?
                UNION ALL SELECT 1 FROM sync_action_refs WHERE entry_id = ?
                LIMIT 1
                """, new String[]{id, id, id})) {
            return rows.moveToFirst();
        }
    }

    private static boolean exclusiveApprovalPair(SQLiteDatabase database, long pending, long receipt, String appKey,
                                                 String envelope, String identity) {
        var available = Set.of(appKey);
        try (var rows = database.rawQuery("""
                SELECT source, link, timestamp, provenance FROM evidence WHERE entry_id IN (?, ?)
                """, new String[]{Long.toString(pending), Long.toString(receipt)})) {
            while (rows.moveToNext()) {
                String proof = rows.getString(3);
                if (!"APP".equals(rows.getString(0)) || !identity.equals(ApprovalReceipts.identityForLink(rows.getString(1)))
                        || approvalEnvelopeAt(proof, envelope) <= 0
                        || !available.equals(AgendaSource.receipts(proof, rows.getLong(2)).keySet())) return false;
            }
        }
        return true;
    }

    private static Set<Long> protectedApprovals(SQLiteDatabase database) {
        var result = new HashSet<Long>();
        try (var rows = database.rawQuery("""
                SELECT DISTINCT entry_id FROM agenda_activity WHERE source = 'APP'
                    AND kind IN (?, ?)
                """, new String[]{AgendaActivity.Type.APPROVAL_CONFIRMED.name(), AgendaActivity.Type.MANUAL_REOPENED_APPROVAL.name()})) {
            while (rows.moveToNext()) result.add(rows.getLong(0));
        }
        return result;
    }

    private static void settleApproval(SQLiteDatabase database, Entry entry, long completedAt) {
        if (!entry.done()) {
            var values = new ContentValues();
            values.put("done", 1);
            values.put("completed_at", completedAt);
            database.update("entries", values, "id = ?", new String[]{Long.toString(entry.id())});
        }
        recordActivity(database, entry.id(), new AgendaActivity(AgendaActivity.Type.APPROVAL_CONFIRMED, ItemRules.Source.APP, completedAt));
    }

    private Result afterApproval(long id, boolean added) {
        Reminders.dismiss(context, id);
        Reminders.schedule(context);
        return new Result(id, added, false);
    }

    private Result captureChatNotice(Intake.Source source, String origin, String group, String body, long timestamp,
                                     CourseChatGroups.Observation conversation, ZoneId zone, List<String> parts,
                                     boolean linkedHomework, Intake.Kind requiredKind, boolean restoring, boolean trustedMessageTime) {
        if (parts.isEmpty()) return Result.IGNORED;
        var afterCommit = new ArrayList<Runnable>();
        String date = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().toString();
        String trimmed = trim(body, 12_000);
        String legacyOriginal = messageFingerprint("live:", source, trim(origin, 240), date + '\n', trimmed);
        String groupKey = AgendaSource.groupKey(source, group);
        String conversationKey = !groupKey.isEmpty() && conversation != null
                ? AgendaSource.conversationKey(source, conversation.identity()) : "";
        var result = writeWithSettings(database -> {
            String original = notificationFingerprint(database, legacyOriginal, conversationKey, groupKey, date, trimmed, timestamp, trustedMessageTime);
            Result delivery = Result.IGNORED;
            var refs = new ArrayList<AgendaSelection.Ref>();
            var legacy = linkedHomework ? untouchedCombinedHomework(database, original, source, trim(origin, 240), trimmed) : null;
            var children = new HashSet<Long>();
            boolean canFinishLegacy = legacy != null;
            var messages = parts;
            // Retain the earlier interpretation unless every section identifies its own assignment.
            if (!linkedHomework && hasOriginal(database, original)) {
                if (requiredKind != null) return Result.IGNORED;
                messages = List.of(body);
            }
            for (String part : messages) {
                var saved = capture(source, origin, part, timestamp, null, false, false, null, group, null, null,
                        conversation, null, afterCommit, "", requiredKind, restoring, "", trustedMessageTime);
                refs.addAll(saved.refs());
                if (saved.added() && !delivery.added() || saved.changed() && !delivery.added() && !delivery.changed()
                        || delivery.id() <= 0) delivery = saved;
                if (canFinishLegacy) {
                    var exact = CourseLinks.assignmentKey(Intake.assignmentLinks(part).get(0));
                    var child = saved.id() > 0 ? find(database, "id", Long.toString(saved.id())) : null;
                    canFinishLegacy = child != null && child.id() != legacy.id() && child.kind() == Intake.Kind.HOMEWORK
                            && CourseLinks.assignmentMatch(exact, CourseLinks.assignmentKey(child.link())) == 2 && children.add(child.id());
                }
            }
            if (canFinishLegacy && children.size() == messages.size()) {
                var values = new ContentValues();
                values.put("done", 1);
                values.put("completed_at", System.currentTimeMillis());
                database.update("entries", values, "id = ?", new String[]{Long.toString(legacy.id())});
                afterCommit.add(() -> {
                    Reminders.dismiss(context, legacy.id());
                    changed();
                    Reminders.schedule(context);
                });
            }
            return new Result(delivery.id(), delivery.added(), delivery.changed(), List.copyOf(refs));
        });
        afterCommit.forEach(Runnable::run);
        return result;
    }

    private Entry untouchedCombinedHomework(SQLiteDatabase database, String fingerprint, Intake.Source source, String origin, String body) {
        long id;
        try (var row = database.rawQuery("SELECT entry_id FROM evidence WHERE fingerprint = ?", new String[]{fingerprint})) {
            if (!row.moveToFirst()) return null;
            id = row.getLong(0);
        }
        var item = find(database, "id", Long.toString(id));
        if (item == null || item.kind() != Intake.Kind.HOMEWORK || item.demo() || item.done() || item.submitted() || item.changed()
                || item.attention() || item.link() != null || item.completedAt() != null || item.localDeadline() != null
                || item.reminderOverride() != null || item.reminderSentFor() != null || !GeneralItems.State.EMPTY.equals(item.general())
                || syncReference(database, id) != null) return null;
        try (var reopened = database.rawQuery("SELECT 1 FROM agenda_activity WHERE entry_id = ? AND kind = 'REOPENED' AND source = 'IMPORT' LIMIT 1",
                new String[]{Long.toString(id)})) {
            if (reopened.moveToFirst()) return null;
        }
        return evidence(database, id).stream().allMatch(original -> original.source() == source && !original.web()
                && original.context().equals(origin) && original.body().equals(body)) ? item : null;
    }

    private static String messageFingerprint(String scope, Intake.Source source, String sender, String period, String text) {
        return digest(scope + source.name() + '\n' + sender + '\n' + period + text);
    }

    private static String notificationFingerprint(SQLiteDatabase database, String legacy, String conversation, String group, String day,
                                                  String text, long timestamp, boolean trustedMessageTime) {
        if (conversation.isEmpty()) return legacy;
        var keys = NotificationEvidenceIdentity.keys(legacy, conversation, group, day, text, timestamp, trustedMessageTime);
        if (hasOriginal(database, keys.primary())) return keys.primary();
        return keys.select(false, keys.trustedTime() ? priorNotification(database, keys.weak()) : null,
                priorNotification(database, legacy));
    }

    private static NotificationEvidenceIdentity.Prior priorNotification(SQLiteDatabase database, String fingerprint) {
        try (var row = database.rawQuery("SELECT timestamp,provenance FROM evidence WHERE fingerprint = ?", new String[]{fingerprint})) {
            return row.moveToFirst() ? new NotificationEvidenceIdentity.Prior(row.getLong(0), row.getString(1)) : null;
        }
    }

    Map<String, Long> agendaReceipts(Evidence evidence, Set<String> knownApps) {
        var receipts = AgendaSource.receipts(evidence.provenance(), evidence.timestamp());
        if (evidence.source() != Intake.Source.APP || !receipts.isEmpty() || knownApps.isEmpty()) return receipts;
        var day = Instant.ofEpochMilli(evidence.timestamp()).atZone(ZoneId.systemDefault()).toLocalDate();
        for (var identity : knownApps) {
            for (int offset = -2; offset <= 2; offset++) {
                String prior = messageFingerprint("live:", Intake.Source.APP, identity, day.plusDays(offset) + "\n", evidence.body());
                if (evidence.key().equals(prior)) return Map.of(AgendaSource.applicationKey(identity), evidence.timestamp());
            }
        }
        return receipts;
    }

    private static boolean hasOriginal(SQLiteDatabase database, String fingerprint) {
        try (var rows = database.rawQuery("SELECT 1 FROM evidence WHERE fingerprint = ?", new String[]{fingerprint})) {
            return rows.moveToFirst();
        }
    }

    Result captureCourse(String origin, String body, long timestamp) {
        return capture(Intake.Source.CHAOXING, origin, body, timestamp, Intake.Kind.HOMEWORK, false, true, null, null, null, null, null);
    }

    Result captureFeed(String address, FeedReader.Entry entry) {
        return capture(Intake.Source.IMPORT, entry.origin(), entry.body(), entry.time(), null, false, false,
                entry.key(), null, entry.feed(), address, null);
    }

    Set<FollowedTopic> followedTopics(String address, Intake.Rule webRule) {
        String sourceKey = AgendaSource.websiteKey(address);
        if (sourceKey.isEmpty()) return Set.of();
        var matches = new LinkedHashMap<FollowedTopic, Long>();
        try (var rows = getReadableDatabase().rawQuery("SELECT e.id,e.general_state,e.link,v.context,v.body,v.link,v.timestamp,v.provenance"
                + " FROM entries e JOIN evidence v ON v.entry_id=e.id"
                + " WHERE e.kind='OTHER' AND e.demo=0 AND v.source='WEB' AND instr(v.provenance,?)>0", new String[]{sourceKey})) {
            while (rows.moveToNext()) {
                var identity = FollowedTopic.fromArticle(GeneralItems.State.decode(rows.getString(1)), rows.getString(2), webRule, sourceKey,
                        rows.getString(3), rows.getString(4), rows.getString(5), rows.getLong(6), rows.getString(7));
                if (identity != null) matches.merge(identity, rows.getLong(0), (first, second) -> first.equals(second) ? first : -1L);
            }
        }
        matches.values().removeIf(id -> id < 0);
        return Set.copyOf(matches.keySet());
    }

    private Entry continuingTopic(SQLiteDatabase database, Intake.Candidate candidate, GeneralItems.Feed feed, Intake.Rule rule,
                                  String sourceKey, String sender, String text) {
        var identity = FollowedTopic.of(feed, candidate.link());
        if (identity == null || !SignupMatch.inspected(sender) || !FollowedTopic.mayContinue(rule, sender, text)) return null;
        var previous = findGeneral(database, Intake.Kind.OTHER, false, identity.page(), feed);
        if (previous == null || !identity.identifies(previous.general(), previous.link())) return null;
        for (var original : evidence(previous.id())) {
            if (!original.web()) continue;
            var proof = FollowedTopic.fromArticle(previous.general(), previous.link(), rule, sourceKey, original.context(), original.body(),
                    original.link(), original.timestamp(), original.provenance());
            if (identity.equals(proof)) return previous;
        }
        return null;
    }

    private Result capture(Intake.Source source, String origin, String body, long timestamp, Intake.Kind chosen, boolean demo,
                           boolean platform, String feedKey, String notificationGroup, GeneralItems.Feed feed, String webAddress,
                           CourseChatGroups.Observation conversation) {
        return capture(source, origin, body, timestamp, chosen, demo, platform, feedKey, notificationGroup, feed, webAddress,
                conversation, null, null);
    }

    private Result capture(Intake.Source source, String origin, String body, long timestamp, Intake.Kind chosen, boolean demo,
                           boolean platform, String feedKey, String notificationGroup, GeneralItems.Feed feed, String webAddress,
                           CourseChatGroups.Observation conversation, Intake.Candidate imported, List<Runnable> afterCommit) {
        return capture(source, origin, body, timestamp, chosen, demo, platform, feedKey, notificationGroup, feed, webAddress,
                conversation, imported, afterCommit, "", null, false, "");
    }

    private Result capture(Intake.Source source, String origin, String body, long timestamp, Intake.Kind chosen, boolean demo,
                           boolean platform, String feedKey, String notificationGroup, GeneralItems.Feed feed, String webAddress,
                           CourseChatGroups.Observation conversation, Intake.Candidate imported, List<Runnable> afterCommit, String appPackage,
                           Intake.Kind requiredKind, boolean restoring, String approvalEnvelope) {
        return capture(source, origin, body, timestamp, chosen, demo, platform, feedKey, notificationGroup, feed, webAddress,
                conversation, imported, afterCommit, appPackage, requiredKind, restoring, approvalEnvelope, false);
    }

    private Result capture(Intake.Source source, String origin, String body, long timestamp, Intake.Kind chosen, boolean demo,
                           boolean platform, String feedKey, String notificationGroup, GeneralItems.Feed feed, String webAddress,
                           CourseChatGroups.Observation conversation, Intake.Candidate imported, List<Runnable> afterCommit, String appPackage,
                           Intake.Kind requiredKind, boolean restoring, String approvalEnvelope, boolean trustedMessageTime) {
        String text = trim(body, 12_000);
        String sender = trim(origin, 240);
        if (text.isEmpty()) return Result.IGNORED;
        ZoneId zone = ZoneId.systemDefault();
        boolean topicArticle = GeneralItems.topicArticle(feed);
        Intake.Candidate candidate = imported != null ? imported : feed != null && feed.article() != null ? feed.article().candidate()
                : Intake.parse(source, sender, text, timestamp, zone, chosen);
        if (platform && candidate != null) {
            candidate = new Intake.Candidate(candidate.kind(), candidate.title(), candidate.key(), candidate.link(),
                    HomeworkDates.listTime(text, timestamp, zone), false);
        }
        Preferences preferences = new Preferences(context);
        var intakeRule = preferences.rule();
        var rule = intakeRule;
        String publicOrigin = feedKey == null ? "" : PublicWebSync.publicationOrigin(rule, webAddress);
        if (webAddress != null) rule = rule.forWeb(webAddress);
        var learned = preferences.homeworkPatterns();
        boolean learnedNotice = chosen == null && learned.recognizes(text) && !HomeworkPatterns.question(text);
        if (imported == null && !topicArticle && (candidate == null || candidate.kind() == Intake.Kind.OTHER) && learnedNotice) {
            candidate = Intake.parse(source, sender, text, timestamp, zone, Intake.Kind.HOMEWORK);
        }
        if (notificationGroup != null && ChatGroups.supports(source)) {
            var selected = notificationRoute(rule, source, notificationGroup, sender, text, timestamp, zone, conversation, candidate,
                    requiredKind, restoring);
            if (selected == null) return Result.IGNORED;
            rule = selected.rule();
            candidate = selected.candidate();
        } else if (imported == null && !topicArticle && !GeneralItems.calendar(feed) && chosen == null && !platform && !demo
                && (feedKey != null || source != Intake.Source.IMPORT)) {
            candidate = Intake.applyTopic(rule, source, sender, text, timestamp, zone, candidate);
        }
        boolean web = feedKey != null;
        String sourceKey = demo ? "" : web ? AgendaSource.websiteKey(webAddress) : source == Intake.Source.APP
                ? AgendaSource.applicationKey(appPackage) : AgendaSource.groupKey(source, notificationGroup);
        if (candidate == null || imported == null && !topicArticle && !GeneralItems.supported(candidate.kind())
                && !platform && !demo && (web || source != Intake.Source.IMPORT)
                && !rule.accepts(source, candidate.kind(), sender, text)) {
            return Result.IGNORED;
        }
        if (web && candidate.kind() == Intake.Kind.HOMEWORK
                && Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().isBefore(LocalDate.now(zone).minusMonths(4))) return Result.IGNORED;
        if (notificationGroup != null && ChatGroups.supports(source) && candidate.kind() == Intake.Kind.HOMEWORK
                && IntakeProbe.homework(text, learnedNotice, Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate(),
                        LocalDate.now(zone).minusMonths(4)) != IntakeProbe.Cause.INCLUDED) {
            return Result.IGNORED;
        }
        // Retain legacy daily keys for unidentified sources. Proven chat conversations
        // get their own evidence identity, not an agenda-item grouping decision.
        String scope = demo ? "demo:" : "live:";
        String date = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().toString();
        String period = platform ? "" : date + '\n';
        String keyText = platform ? HomeworkDates.deduplicationText(text) : text;
        String delivery = appPackage.isEmpty() ? sender : appPackage;
        String legacyFingerprint = web ? digest(scope + "web:" + feedKey) : messageFingerprint(scope, source, delivery, period, keyText);
        String group = candidate.key() == null ? null : scope + candidate.key();
        boolean liveHomework = !demo && candidate.kind() == Intake.Kind.HOMEWORK;
        String conversationKey = !demo && !web && !platform && !sourceKey.isEmpty() && conversation != null
                ? AgendaSource.conversationKey(source, conversation.identity()) : "";
        String homeworkConversation = liveHomework ? conversationKey : "";
        String assignment = liveHomework ? CourseLinks.assignmentKey(candidate.link()) : null;
        if (assignment != null) group = scope + "assignment:" + assignment;
        SQLiteDatabase database = getWritableDatabase();
        String fingerprint = notificationFingerprint(database, legacyFingerprint, conversationKey, sourceKey, date, text, timestamp, trustedMessageTime);
        if (GeneralItems.supported(candidate.kind()) || topicArticle || candidate.kind() == Intake.Kind.OTHER && feed != null && candidate.key() != null) {
            return captureGeneral(database, candidate, source, sender, text, timestamp, demo, web, fingerprint, feed, rule, zone,
                    sourceKey, conversationKey, publicOrigin, imported != null, afterCommit).withEvidence(fingerprint);
        }
        Result result;
        var absorbed = new ArrayList<Long>();
        boolean refreshedCountdown = false;
        boolean reviewDeadline = false;
        Long detachedDeadline = null;
        boolean scopedChat = liveHomework && ChatGroups.supports(source) && !sourceKey.isEmpty();
        database.beginTransaction();
        try {
            Long known = null;
            boolean sourceAdded = false;
            try (Cursor existing = database.rawQuery("SELECT entry_id,body,timestamp,provenance FROM evidence WHERE fingerprint = ?", new String[]{fingerprint})) {
                if (existing.moveToFirst()) {
                    known = existing.getLong(0);
                    refreshedCountdown = platform && HomeworkDates.newerCountdown(existing.getString(1), existing.getLong(2), text, timestamp, zone);
                    sourceAdded = attachSource(database, fingerprint, existing.getString(3), existing.getLong(2), sourceKey, conversationKey,
                            timestamp, approvalEnvelope);
                }
            }
            if (known != null && !platform) {
                result = reconcileApprovalSplit(database, new Result(known, false, false), sourceKey, approvalEnvelope, text, zone, afterCommit);
                var existing = scopedChat && sourceAdded ? find(database, "id", Long.toString(known)) : null;
                database.setTransactionSuccessful();
                reviewDeadline = existing != null && CourseLinks.assignmentKey(existing.link()) != null;
                return result;
            }
            Entry keyed = group == null ? null : find(database, "item_key", group);
            if (assignment != null && keyed != null && detachCompoundAssignment(database, keyed)) {
                if (keyed.correctedDeadline() == null) detachedDeadline = keyed.id();
                keyed = null;
            }
            String restoredKey = assignment == null ? null : LocalSync.restoredAssignment(syncWorkspace(database), assignment);
            Entry restored = restoredKey == null ? null : find(database, "item_key", restoredKey);
            Entry previous = keyed;
            if (known != null) previous = find(database, "id", Long.toString(known));
            else if (restored != null && restored.kind() == Intake.Kind.HOMEWORK) previous = restored;
            else if (liveHomework && (assignment == null || keyed == null
                    || CourseLinks.assignmentMatch(assignment, CourseLinks.assignmentKey(keyed.link())) == 0)) {
                previous = findHomework(database, sender, text, candidate, platform, web, learned, intakeRule, timestamp, homeworkConversation);
            }
            if (previous == null && candidate.link() != null && candidate.kind() != Intake.Kind.HOMEWORK
                    && (candidate.kind() != Intake.Kind.OTHER || GeneralItems.linkKey(candidate.link()) != null)) {
                previous = findByLink(database, candidate.kind(), demo, candidate.link());
            }
            boolean copied = false;
            if (previous == null && !demo && !web && candidate.kind() == Intake.Kind.OTHER) {
                var copy = NoticeCopies.incoming(candidate, ItemRules.Source.valueOf(source.name()), text, timestamp, null);
                previous = findNoticeCopy(database, candidate, copy, zone);
                copied = previous != null;
            }
            var priorEvidence = liveHomework && previous != null ? deadlineEvidence(evidence(previous.id())) : List.<HomeworkDates.Evidence>of();
            var priorRevision = HomeworkDates.revisionDecision(priorEvidence, zone);
            boolean reobservedCourse = known != null && platform && HomeworkDates.reobservedCourseChange(priorEvidence, text, timestamp, zone);
            long intakeAt = System.currentTimeMillis();
            ContentValues values = new ContentValues();
            if (previous == null) {
                values.put("item_key", keyed == null ? group : null);
                values.put("kind", candidate.kind().name());
                values.put("title", candidate.title());
                values.put("due", candidate.isChange() ? null : candidate.due());
                values.put("updated", timestamp);
                values.put("attention", candidate.isChange() ? 1 : 0);
                values.put("demo", demo ? 1 : 0);
                values.put("link", candidate.link());
                long id = insertLocalEntry(database, values, intakeAt);
                result = new Result(id, true, false);
            } else if (copied || candidate.kind() == Intake.Kind.OTHER && previous.general().articleDecision()) {
                result = new Result(previous.id(), true, false);
            } else {
                boolean isNewer = reobservedCourse || timestamp >= previous.updated();
                boolean differentDue = candidate.due() != null && !Objects.equals(previous.due(), candidate.due());
                boolean canUpdateDue = differentDue && isNewer && (candidate.isChange() && !liveHomework || platform && previous.due() != null);
                if (known != null && !reobservedCourse && !refreshedCountdown && !previous.attention()
                        && (priorRevision == null || Objects.equals(previous.due(), priorRevision.exactTime())
                                && previous.attention() == priorRevision.conflict())
                        && Objects.equals(candidate.link(), previous.link())) {
                    return new Result(previous.id(), false, false);
                }
                values.put("updated", Math.max(timestamp, previous.updated()));
                if (platform) values.put("title", candidate.title());
                if (assignment != null && (keyed == null || keyed.id() == previous.id()) && syncReference(database, previous.id()) == null) {
                    values.put("item_key", group);
                }
                boolean newSubmission = assignment != null && CourseLinks.assignmentKey(previous.link()) == null;
                if (candidate.link() != null && (previous.link() == null || platform || newSubmission
                        || canUpdateDue && CourseLinks.assignmentKey(previous.link()) == null)) values.put("link", candidate.link());
                if (canUpdateDue || platform && isNewer && candidate.due() != null
                        || previous.due() == null && candidate.due() != null && !candidate.isChange()) {
                    values.put("due", candidate.due());
                    values.put("attention", 0);
                    if (canUpdateDue) values.put("changed", 1);
                } else if (candidate.isChange() && candidate.due() == null && !liveHomework || differentDue && !candidate.isChange() && isNewer) {
                    values.put("attention", 1);
                }
                database.update("entries", values, "id = ?", new String[]{Long.toString(previous.id())});
                result = new Result(previous.id(), known == null, canUpdateDue);
            }
            String article = web && assignment != null && feed != null && feed.article() != null ? HomeworkMatch.articleAddress(text) : null;
            if (known == null) insertEvidence(database, result.id(), source, sender, text, timestamp,
                    article == null ? candidate.link() : article, fingerprint, web, null, sourceKey, conversationKey,
                    approvalEnvelope, platform, intakeAt);
            else if (refreshedCountdown || reobservedCourse) {
                var clock = new ContentValues();
                clock.put("body", text);
                clock.put("timestamp", timestamp);
                database.update("evidence", clock, "fingerprint = ?", new String[]{fingerprint});
            }
            if (restored != null && result.id() == restored.id() && keyed != null && keyed.id() != restored.id()
                    && assignment.equals(CourseLinks.assignmentKey(keyed.link())) && !keptApart(database, restored.id(), keyed.id())) {
                mergeHomework(database, find(database, "id", Long.toString(restored.id())), keyed, assignment, true);
                absorbed.add(keyed.id());
            }
            if (web && assignment != null && feed != null && feed.article() != null) {
                var detail = HomeworkMatch.describe(candidate.title(), candidate.link(), timestamp,
                        List.of(new HomeworkMatch.Original(sender, text, candidate.link(), false, false, true)), learned);
                var preview = homeworkPublicationPreview(database, result.id(), detail, learned);
                if (preview != null && !keptApart(database, result.id(), preview.id())) {
                    mergeHomework(database, find(database, "id", Long.toString(result.id())), preview, assignment);
                    absorbed.add(preview.id());
                }
            }
            if (liveHomework) {
                var selected = HomeworkDates.revisionDecision(deadlineEvidence(evidence(result.id())), zone);
                if (selected != null) {
                    boolean amended = previous != null && !selected.conflict()
                            && (!Objects.equals(previous.due(), selected.exactTime()) || previous.due() == null && selected.date() != null
                                && (priorRevision == null || !Objects.equals(priorRevision.date(), selected.date())));
                    boolean alert = amended && !previous.done();
                    applyHomeworkRevision(database, result.id(), selected, alert);
                    if (amended) {
                        var prior = previous.due() != null || previous.attention() ? null
                                : HomeworkDates.resolve(priorEvidence, null, previous.updated(), zone, List.of());
                        recordActivity(database, result.id(), new AgendaActivity(AgendaActivity.Type.RESCHEDULED, selected.source(), selected.changedAt(),
                                AgendaActivity.Moment.known(previous.due(), prior), AgendaActivity.Moment.known(selected.exactTime(), selected.date())));
                    }
                    result = new Result(result.id(), result.added(), alert);
                } else if (result.changed() && !refreshedCountdown) {
                    var publisher = web ? ItemRules.Source.WEB : ItemRules.Source.valueOf(source.name());
                    recordActivity(database, result.id(), new AgendaActivity(AgendaActivity.Type.RESCHEDULED, publisher, timestamp,
                            AgendaActivity.Moment.known(previous.due(), null), AgendaActivity.Moment.known(candidate.due(), null)));
                }
            }
            result = reconcileApprovalSplit(database, result, sourceKey, approvalEnvelope, text, zone, afterCommit);
            database.setTransactionSuccessful();
            reviewDeadline = liveHomework && (platform || scopedChat) && (known == null || reobservedCourse || !absorbed.isEmpty())
                    && (assignment != null || previous != null && CourseLinks.assignmentKey(previous.link()) != null);
        } finally {
            database.endTransaction();
            if (reviewDeadline) dispatchCapture(() -> Reminders.deadlineEvidenceChanged(context), afterCommit);
        }
        Result saved = result;
        Long cleared = detachedDeadline;
        dispatchCapture(() -> {
            for (long id : absorbed) Reminders.dismiss(context, id);
            if (cleared != null) Reminders.dismissDeadline(context, cleared);
            afterCapture(saved, demo, false);
            if (assignment != null && saved.added()) CourseSyncJob.schedule(context);
        }, afterCommit);
        return result.withEvidence(fingerprint);
    }

    private record NotificationRoute(Intake.Rule rule, Intake.Candidate candidate) {}

    private NotificationRoute notificationRoute(Intake.Rule full, Intake.Source source, String group, String sender, String body,
                                                long timestamp, ZoneId zone, CourseChatGroups.Observation conversation,
                                                Intake.Candidate recognized, Intake.Kind requiredKind, boolean restoring) {
        NotificationRoute related = null;
        var restored = restoring ? SourceCoverage.recoveryChatRoutes(full, source) : List.<Intake.Rule>of();
        var identityAllowed = NamedChatIdentities.allowed(context, source, group);
        for (var route : IntakeProbe.notification(full, source, group, sender, body, timestamp, zone, recognized,
                ignored -> conversation != null && CourseChatGroups.verified(context, conversation))) {
            if (!identityAllowed.test(route.rule())) continue;
            if (restoring && !restored.contains(route.rule())) continue;
            var match = route.match();
            var candidate = match.candidate();
            if (requiredKind != null && (candidate == null || candidate.kind() != requiredKind)) continue;
            if (match.included()) return new NotificationRoute(route.rule(), candidate);
            if (related == null && candidate != null && route.rule().kinds().contains(candidate.kind())
                    && match.cause() != IntakeProbe.Cause.COURSE_GROUP && GeneralItems.supported(candidate.kind())) {
                related = new NotificationRoute(route.rule(), candidate);
            }
        }
        return related;
    }

    IntakeProbe.Report probe(IntakeProbe.Sample sample, Preferences preferences, long now, ZoneId zone) {
        var rule = preferences.rule();
        var feeds = preferences.webFeeds();
        var patterns = preferences.homeworkPatterns();
        return IntakeProbe.inspect(sample, now, zone,
                section -> probe(section, rule, feeds, patterns, now, zone, findOriginal(section, zone)));
    }

    IntakeProbe.Report probe(IntakeProbe.Sample sample, Intake.Rule rule, List<String> feeds, HomeworkPatterns.Rules patterns,
                             long now, ZoneId zone, List<Long> found) {
        if (!sample.source().chat()) return IntakeProbe.textual(sample, found, rule, feeds, patterns, now, zone);
        if (!found.isEmpty()) return new IntakeProbe.Report(null, found, List.of());
        var source = sample.source().intake;
        String origin = sample.origin();
        String body = sample.body();
        long time = sample.time(now, zone);
        var notice = IntakeProbe.recognize(source, origin, body, time, zone, patterns, null);
        IntakeProbe.Match match = null;
        for (var route : IntakeProbe.notification(rule, source, origin, origin, body, time, zone, notice.candidate(), ignored -> false)) {
            match = IntakeProbe.strongest(match, route.match());
            if (match.included()) break;
        }
        if (match == null) match = IntakeProbe.noChatRoute(rule, source, origin, notice.candidate());
        var notes = new ArrayList<String>();
        if (match.included() && match.candidate().kind() == Intake.Kind.HOMEWORK) {
            var today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
            var check = IntakeProbe.homework(body, notice.learned(), Instant.ofEpochMilli(time).atZone(zone).toLocalDate(), today.minusMonths(4));
            match = new IntakeProbe.Match(match.candidate(), check);
            if (sample.sent() == null) notes.add("未填发送日期，无法核对原消息是否在最近四个月。");
        }
        if (match.cause() == IntakeProbe.Cause.COURSE_GROUP) notes.add("仅凭粘贴的群名，无法验证 Android 通知的 QQ 会话标识。");
        if (match.cause() == IntakeProbe.Cause.REQUIRED_WORD && match.candidate() != null
                && GeneralItems.supported(match.candidate().kind())) notes.add("已有事项的标题也可能参与归并时的关键词匹配。");
        notes.add("实际通知还需要由系统提供这段正文与群信息。");
        return new IntakeProbe.Report(match, List.of(), notes);
    }

    private List<Long> findOriginal(IntakeProbe.Sample sample, ZoneId zone) {
        String source = sample.source() == IntakeProbe.Source.WEB ? "WEB" : sample.source().intake.name();
        String origin = sample.source() == IntakeProbe.Source.WEB && sample.origin().startsWith("https://") ? "" : ChatGroups.key(sample.origin());
        var found = new java.util.LinkedHashSet<Long>();
        try (var rows = getReadableDatabase().rawQuery("""
                SELECT e.entry_id, e.context, e.timestamp FROM evidence e JOIN entries i ON i.id = e.entry_id
                WHERE i.demo = 0 AND e.source = ? AND e.body = ? ORDER BY e.entry_id
                """, new String[]{source, sample.body()})) {
            while (found.size() < 2 && rows.moveToNext()) {
                if (sample.sent() != null && !Instant.ofEpochMilli(rows.getLong(2)).atZone(zone).toLocalDate().equals(sample.sent())) continue;
                if (origin.isEmpty() || origin.equals(ChatGroups.key(rows.getString(1)))) found.add(rows.getLong(0));
            }
        }
        return List.copyOf(found);
    }

    private Result captureGeneral(SQLiteDatabase database, Intake.Candidate candidate, Intake.Source source, String sender,
                                  String text, long timestamp, boolean demo, boolean web, String fingerprint, GeneralItems.Feed feed,
                                  Intake.Rule rule, ZoneId zone, String sourceKey, String conversationKey, String publicOrigin, boolean explicitImport,
                                  List<Runnable> afterCommit) {
        Result result;
        boolean cancelled;
        boolean dismissOldDeadline = false;
        var absorbed = new ArrayList<Long>();
        boolean topicArticle = GeneralItems.topicArticle(feed);
        boolean webTopic = candidate.kind() == Intake.Kind.OTHER && feed != null;
        var published = !demo && web ? SignupMatch.incoming(feed, text, timestamp, zone) : null;
        var forwarded = !demo && !web && candidate.kind() == Intake.Kind.EVENT && !candidate.isChange() && signupChat(source)
                ? SignupMatch.forwarded(text, candidate.due(), candidate.link(), timestamp, zone) : null;
        var copy = demo ? null : NoticeCopies.incoming(candidate, web ? ItemRules.Source.WEB : ItemRules.Source.valueOf(source.name()),
                text, timestamp, feed);
        database.beginTransaction();
        try {
            boolean calendar = GeneralItems.calendar(feed);
            boolean schedulePublication = GeneralItems.schedulePublication(feed);
            boolean schedule = candidate.kind() == Intake.Kind.SCHEDULE;
            String action = schedule ? null : GeneralItems.linkKey(candidate.link());
            boolean topicPreview = candidate.kind() == Intake.Kind.REFERENCE && feed != null && feed.article() == null
                    && action != null && !rule.forSource(Intake.Source.IMPORT).topicKeywords().isEmpty();
            if (candidate.kind() == Intake.Kind.REFERENCE && feed != null) {
                var topic = findGeneral(database, Intake.Kind.OTHER, demo, action, null);
                if (topic != null && GeneralItems.sameAnnouncement(topic.general(), topic.link(), feed, candidate.link())) {
                    return new Result(topic.id(), false, false);
                }
            }
            boolean continued = topicArticle && !rule.acceptsTopic(source, sender, text);
            Entry previous = continued && web && !demo ? continuingTopic(database, candidate, feed, rule, sourceKey, sender, text) : null;
            if (continued && previous == null) return Result.IGNORED;
            boolean knownFeed = false;
            boolean signupReplay = false;
            boolean copyReplay = false;
            try (Cursor existing = database.rawQuery("SELECT entry_id,provenance,timestamp FROM evidence WHERE fingerprint = ?", new String[]{fingerprint})) {
                if (existing.moveToFirst()) {
                    long id = existing.getLong(0);
                    if (continued && previous.id() != id) return Result.IGNORED;
                    previous = find(database, "id", Long.toString(id));
                    if (previous != null && previous.kind() == candidate.kind()
                            && (continued || explicitImport && source == Intake.Source.APP
                            || rule.accepts(source, candidate.kind(), sender, text, previous.title()))) {
                        attachSource(database, fingerprint, existing.getString(1), existing.getLong(2), sourceKey, conversationKey, timestamp);
                    }
                    if (feed == null || previous == null || previous.kind() != candidate.kind()) {
                        database.setTransactionSuccessful();
                        return new Result(id, false, false);
                    }
                    signupReplay = published != null && previous.general().matches(feed)
                            && published.equals(publishedSignup(previous, published.key(), zone))
                            && published.form().equals(GeneralItems.linkKey(previous.link()));
                    copyReplay = copy != null && copy.page() != null
                            && NoticeCopies.confirmedRefresh(copy, generalItem(previous), copyOriginals(previous), feed);
                    if (!previous.general().equals(GeneralItems.State.EMPTY) && !GeneralItems.refreshCalendarEvidence(previous.general(), feed)
                            && !GeneralItems.refreshEventDateEvidence(previous.general(), feed)
                            && !signupReplay && !copyReplay) {
                        database.setTransactionSuccessful();
                        return new Result(id, false, false);
                    }
                    knownFeed = true;
                }
            }
            String topicKey = webTopic && candidate.key() != null ? (demo ? "demo:" : "live:") + candidate.key() : null;
            if (previous == null && topicKey != null) previous = find(database, "item_key", topicKey);
            if (previous == null) previous = findGeneral(database, candidate.kind(), demo, action,
                    webTopic || topicPreview || schedule && !calendar && !schedulePublication ? null : feed);
            // Demo publications have no public URL. Only join an exact, unique copy
            // inside the demo set. Real notices still require verified provenance.
            if (previous == null && demo && candidate.kind() == Intake.Kind.EVENT) {
                try (var matches = database.rawQuery("""
                        SELECT DISTINCT i.id FROM entries i JOIN evidence e ON i.id=e.entry_id
                        WHERE i.demo=1 AND i.kind=? AND e.body=? LIMIT 2
                        """, new String[]{candidate.kind().name(), text})) {
                    if (matches.getCount() == 1 && matches.moveToFirst()) previous = find(matches.getLong(0));
                }
            }
            if (previous == null && schedule && !demo) {
                String publication = schedulePublication ? ScheduleMatch.publication(sender, text)
                        : !calendar && web && feed != null ? ScheduleMatch.previewPublication(text, candidate.link()) : null;
                previous = schedulePeer(database, candidate, calendar, schedulePublication, publication, timestamp, zone);
            }
            if (previous == null && !demo && !candidate.isChange() && SyncFields.actionKind(candidate.kind())) {
                var workspace = syncWorkspace(database);
                if (workspace != null) {
                    String form = GeneralItems.articleSignup(feed);
                    String restored = LocalSync.restoredAction(workspace, SyncFields.actionKey(candidate.kind(), text,
                            form == null ? candidate.link() : form, timestamp, zone, publicOrigin,
                            web && feed != null && feed.article() != null && SignupMatch.inspected(sender)));
                    var anchor = restored == null ? null : find(database, "item_key", restored);
                    if (anchor != null && anchor.kind() == candidate.kind() && anchor.link() == null) previous = anchor;
                }
            }
            GeneralItems.Outcome chatOutcome = null;
            if (previous != null && !demo && !web && feed == null && (source == Intake.Source.QQ || source == Intake.Source.WECHAT)
                    && candidate.kind() == Intake.Kind.EVENT) {
                var change = ChatSignupChange.read(candidate, text, timestamp, zone);
                if (change != null) {
                    var originals = evidence(previous.id()).stream().map(record -> new ChatSignupChange.Original(record.body(), record.timestamp(),
                            !conversationKey.isEmpty() && record.source() == source && !record.web()
                                    && AgendaSource.receipts(record.provenance(), record.timestamp()).containsKey(conversationKey)))
                            .collect(java.util.stream.Collectors.toList());
                    chatOutcome = change.resolve(generalItem(previous), originals, timestamp, System.currentTimeMillis(), zone);
                }
            }
            if (chatOutcome == null && previous != null && candidate.kind() == Intake.Kind.EVENT && feed == null
                    && GeneralItems.unconfirmedDeadlineConflict(generalItem(previous), candidate.due())) previous = null;
            if (previous == null && copy != null) previous = findNoticeCopy(database, candidate, copy, zone);
            var peers = signupPeers(database, published == null ? forwarded : published.key());
            if (previous == null && forwarded != null) previous = uniquePublication(peers, forwarded, zone);
            if (!knownFeed && feed != null && previous != null && previous.general().equals(GeneralItems.State.EMPTY)) {
                try (Cursor original = database.rawQuery("SELECT fingerprint,provenance FROM evidence WHERE entry_id = ? AND source = 'WEB'"
                        + " AND timestamp = ? AND context = ? AND body = ? LIMIT 1",
                        new String[]{Long.toString(previous.id()), Long.toString(timestamp), sender, text})) {
                    knownFeed = original.moveToFirst();
                    if (knownFeed) attachSource(database, original.getString(0), original.getString(1), timestamp, sourceKey, "", timestamp);
                }
            }
            String relatedTitle = previous == null ? "" : previous.title();
            if (!explicitImport && !continued && !demo && (web || source != Intake.Source.IMPORT)
                    && !rule.accepts(source, candidate.kind(), sender, text, relatedTitle)) {
                return Result.IGNORED;
            }
            String signup = GeneralItems.linkKey(GeneralItems.articleSignup(feed));
            var duplicates = new ArrayList<Entry>();
            ChatSignupChange.Adoption adoption = null;
            long adoptionId = -1;
            if (topicArticle && !copyReplay) {
                var preview = findGeneral(database, Intake.Kind.REFERENCE, demo, action, null);
                if (preview != null && GeneralItems.sameAnnouncement(preview.general(), preview.link(), feed, candidate.link())) duplicates.add(preview);
            } else if (signup != null) {
                var publication = demo ? null : ChatSignupChange.publication(feed, timestamp);
                var exact = findSignup(database, previous, candidate, demo, signup, publication, signupReplay, zone);
                if (exact != null) {
                    adoption = exact.adoption();
                    adoptionId = exact.entry().id();
                    if (previous == null || previous.id() != exact.entry().id()) duplicates.add(exact.entry());
                }
                if (previous != null && ChatSignupChange.unboundRevision(previous.general())
                        && (adoption == null || previous.id() != exact.entry().id())) previous = null;
            } else if (feed != null && previous != null && ChatSignupChange.unboundRevision(previous.general())) {
                previous = null;
            }
            if (published != null && SignupMatch.acceptsPublication(previous == null ? null : generalItem(previous), feed, published)
                    && peers.stream().noneMatch(entry -> !entry.general().matches(feed)
                    && publishedSignup(entry, published.key(), zone) != null)) {
                for (var peer : peers) if ((previous == null || previous.id() != peer.id()) && !duplicates.contains(peer)
                        && linklessSignup(peer, published.key(), zone)) duplicates.add(peer);
            }
            if (copyReplay) duplicates.addAll(olderNoticeCopies(database, previous, candidate, copy, zone));
            if (!duplicates.isEmpty()) {
                var accepted = new ArrayList<Long>();
                if (previous != null) accepted.add(previous.id());
                duplicates.removeIf(duplicate -> {
                    if (accepted.stream().anyMatch(idValue -> keptApart(database, idValue, duplicate.id()))) return true;
                    accepted.add(duplicate.id());
                    return false;
                });
                if (adoption != null && !accepted.contains(adoptionId)) adoption = null;
            }
            if ((signupReplay || copyReplay) && duplicates.isEmpty()) {
                database.setTransactionSuccessful();
                return new Result(previous.id(), false, false);
            }
            if (previous == null && !duplicates.isEmpty()) previous = duplicates.remove(0);
            if (previous == null && (calendar || schedulePublication) && feed.article().noticeStatus() == GeneralItems.Status.CANCELLED) return Result.IGNORED;
            GeneralItems.Item before = previous == null ? null : generalItem(previous);
            for (var duplicate : duplicates) before = GeneralItems.combineEvidence(before, generalItem(duplicate));
            if (adoption != null) before = adoption.beforePublication(before);
            long now = System.currentTimeMillis();
            var outcome = chatOutcome != null ? chatOutcome : copyReplay ? new GeneralItems.Outcome(before, false)
                    : GeneralItems.apply(before, candidate, text, feed, timestamp, now);
            var item = outcome.item();
            boolean replacedClock = item.replacedClock(before);
            HomeworkDates.Date previousRuleDeadline = null;
            if (previous != null && (replacedClock || chatOutcome != null) && before.due() == null && before.state().deadlineDay() == null) {
                var itemRules = preferences.itemRules();
                previousRuleDeadline = recoveredDeadline(previous, itemRules, CourseChatGroups.roster(context));
            }
            var values = new ContentValues();
            values.put("due", item.due());
            values.put("link", item.link());
            values.put("action_key", schedule ? null : GeneralItems.linkKey(item.link()));
            values.put("done", item.done() ? 1 : 0);
            values.put("attention", item.attention() ? 1 : 0);
            values.put("completed_at", item.completedAt());
            values.put("general_state", item.state().encode());
            if (topicKey != null) values.put("item_key", topicKey);
            if (topicArticle) {
                values.put("kind", candidate.kind().name());
                values.put("title", candidate.title());
            }
            long id;
            if (previous == null) {
                values.put("kind", candidate.kind().name());
                values.put("title", candidate.title());
                values.put("demo", demo ? 1 : 0);
                values.put("updated", timestamp);
                id = insertLocalEntry(database, values, now);
            } else {
                if (previous.general().publisher().isEmpty() && !item.state().publisher().isEmpty()
                        && item.state().status() == GeneralItems.Status.OPEN
                        || previous.general().reference().isEmpty() && signup != null
                        || calendar && !item.equals(before) && item.state().status() != GeneralItems.Status.CANCELLED) values.put("title", candidate.title());
                var local = previous.localDeadline();
                var reminderOverride = previous.reminderOverride();
                for (var duplicate : duplicates) {
                    local = DeadlineEdit.Saved.newer(local, duplicate.localDeadline());
                    if (reminderOverride == null) reminderOverride = duplicate.reminderOverride();
                }
                if (!Objects.equals(local, previous.localDeadline())) values.put("local_deadline", local.encode());
                var correction = DeadlineEdit.corrected(local);
                Long effective = correction == null ? item.due() : correction.exactTime();
                if (previous.reminderOverride() == null && reminderOverride != null) values.put("reminder_override", reminderOverride);
                if (outcome.alert() || replacedClock) {
                    values.put("updated", Math.max(timestamp, previous.updated()));
                    if (correction == null) values.putNull("remind_sent_due");
                }
                dismissOldDeadline = replacedClock && correction == null;
                if (effective != null && duplicates.stream().anyMatch(duplicate -> effective.equals(duplicate.reminderSentFor()))) {
                    values.put("remind_sent_due", effective);
                }
                values.put("changed", 0);
                id = previous.id();
                database.update("entries", values, "id = ?", new String[]{Long.toString(id)});
            }
            for (var duplicate : duplicates) {
                absorbed.add(duplicate.id());
                absorbEvidence(database, duplicate.id(), id);
            }
            if (copyReplay && duplicates.stream().anyMatch(duplicate -> duplicate.reminderSentFor() != null)) {
                preserveCopyReminder(database, id, duplicates);
            }
            if (!knownFeed) insertEvidence(database, id, source, sender, text, timestamp, candidate.link(), fingerprint, web,
                    GeneralItems.linkKey(candidate.link()), sourceKey, conversationKey, "", false, now);
            else if (previous == null) SourceIntakeHistory.discardEmptyItem(database, id);
            if (!demo && feed != null) {
                boolean awaiting = before != null && (before.state().status().awaitingDeadline() || before.state().deadlineDay() != null);
                boolean publisherTime = replacedClock || awaiting || candidate.kind() != Intake.Kind.EVENT && item.state().articleDecision();
                var change = AgendaActivity.transition(before, item, publisherTime ? timestamp : now);
                if (change != null && previousRuleDeadline != null) change = change.withPreviousDate(previousRuleDeadline);
                recordActivity(database, id, change);
            }
            else if (chatOutcome != null) {
                var change = AgendaActivity.transition(before, item, timestamp, ItemRules.Source.valueOf(source.name()));
                if (change != null && previousRuleDeadline != null) change = change.withPreviousDate(previousRuleDeadline);
                recordActivity(database, id, change);
            }
            cancelled = item.state().status() == GeneralItems.Status.CANCELLED
                    && (previous == null || previous.general().status() != GeneralItems.Status.CANCELLED);
            result = new Result(id, !knownFeed, outcome.alert());
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        Result saved = result;
        boolean clearReminder = dismissOldDeadline;
        dispatchCapture(() -> {
            if (!demo) for (long id : absorbed) Reminders.dismiss(context, id);
            if (!demo && clearReminder) Reminders.dismiss(context, saved.id());
            if (!demo && candidate.kind() == Intake.Kind.EVENT && (web || !sourceKey.isEmpty())) Reminders.deadlineEvidenceChanged(context);
            afterCapture(saved, demo, cancelled);
        }, afterCommit);
        return result;
    }

    private static void dispatchCapture(Runnable action, List<Runnable> afterCommit) {
        if (afterCommit == null) action.run();
        else afterCommit.add(action);
    }

    private static void insertEvidence(SQLiteDatabase database, long id, Intake.Source source, String context, String body,
                                       long time, String link, String fingerprint, boolean web, String actionKey, String sourceKey,
                                       String conversationKey, String envelope, boolean formalCourse, long intakeAt) {
        var evidence = new ContentValues();
        evidence.put("entry_id", id);
        evidence.put("source", web ? "WEB" : source.name());
        evidence.put("context", context);
        evidence.put("body", body);
        evidence.put("timestamp", time);
        evidence.put("link", link);
        evidence.put("fingerprint", fingerprint);
        evidence.put("action_key", actionKey);
        if (!sourceKey.isEmpty()) evidence.put("provenance", retainApprovalEnvelope(
                receipts("", time, sourceKey, conversationKey, time), envelope, time));
        database.insertOrThrow("evidence", null, evidence);
        SourceIntakeHistory.original(database, id, fingerprint, source, sourceKey, web, formalCourse, link, intakeAt);
    }

    private static void attachSource(SQLiteDatabase database, String fingerprint, String known, long originalTime, String sourceKey,
                                     String conversationKey, long observedAt) {
        attachSource(database, fingerprint, known, originalTime, sourceKey, conversationKey, observedAt, "");
    }

    private static boolean attachSource(SQLiteDatabase database, String fingerprint, String known, long originalTime, String sourceKey,
                                        String conversationKey, long observedAt, String envelope) {
        if (sourceKey.isEmpty()) return false;
        String updated = retainApprovalEnvelope(receipts(known, originalTime, sourceKey, conversationKey, observedAt), envelope, observedAt);
        if (updated.equals(known)) return false;
        var values = new ContentValues();
        values.put("provenance", updated);
        return database.update("evidence", values, "fingerprint = ?", new String[]{fingerprint}) == 1;
    }

    private static String receipts(String known, long originalTime, String sourceKey, String conversationKey, long observedAt) {
        String named = AgendaSource.withReceipt(known, originalTime, sourceKey, observedAt);
        return AgendaSource.withReceipt(named, originalTime, conversationKey, observedAt);
    }

    private static String envelopePrefix(String envelope) { return APPROVAL_ENVELOPE + envelope + ':'; }

    // Approval-envelope provenance is local metadata, separate from keys used by app rules and queries.
    private static long approvalEnvelopeAt(String provenance, String envelope) {
        if (provenance == null || envelope.isEmpty()) return 0;
        String prefix = envelopePrefix(envelope);
        for (var line : provenance.split("\\n")) {
            if (!line.startsWith(prefix)) continue;
            try { return Long.parseLong(line.substring(prefix.length())); }
            catch (NumberFormatException invalid) { return 0; }
        }
        return 0;
    }

    private static String retainApprovalEnvelope(String provenance, String envelope, long observedAt) {
        return envelope.isEmpty() || observedAt <= 0 || approvalEnvelopeAt(provenance, envelope) > 0
                ? provenance : provenance + '\n' + envelopePrefix(envelope) + observedAt;
    }

    private static void absorbEvidence(SQLiteDatabase database, long from, long to) {
        var transfer = new ContentValues();
        transfer.put("entry_id", to);
        String[] oldId = {Long.toString(from)};
        database.execSQL("INSERT INTO item_merges (old_id, fingerprint) SELECT entry_id, fingerprint FROM evidence WHERE entry_id = ?", oldId);
        database.execSQL("""
                DELETE FROM agenda_updates WHERE entry_id = ? AND change_key IN (
                    SELECT kind || ':' || source || ':' || occurred_at FROM agenda_activity WHERE entry_id = ?
                )
                """, new Object[]{from, to});
        database.execSQL("""
                DELETE FROM agenda_updates WHERE entry_id = ? AND EXISTS (
                    SELECT 1 FROM agenda_updates AS forwarded WHERE forwarded.entry_id = ? AND forwarded.change_key IS NOT NULL
                    AND (agenda_updates.change_key IS NULL OR agenda_updates.seq < forwarded.seq)
                )
                """, new Object[]{to, from});
        database.execSQL("UPDATE OR IGNORE agenda_updates SET entry_id = ? WHERE entry_id = ? AND change_key IS NOT NULL"
                + " AND EXISTS (SELECT 1 FROM entries WHERE id = ? AND done = 0)", new Object[]{to, from, to});
        database.execSQL("""
                INSERT OR IGNORE INTO agenda_activity(entry_id, kind, source, occurred_at, before_time, after_time)
                SELECT ?, kind, source, occurred_at, before_time, after_time FROM agenda_activity WHERE entry_id = ?
                """, new Object[]{to, from});
        database.update("evidence", transfer, "entry_id = ?", oldId);
        database.execSQL("""
                INSERT OR IGNORE INTO duplicate_separations (first_id, other_id)
                SELECT MIN(?, other), MAX(?, other) FROM (
                    SELECT CASE WHEN first_id = ? THEN other_id ELSE first_id END AS other
                    FROM duplicate_separations WHERE first_id = ? OR other_id = ?
                ) WHERE other <> ?
                """, new Object[]{to, to, from, from, from, to});
        SourceIntakeHistory.merge(database, from, to);
        database.delete("entries", "id = ?", oldId);
    }

    private static void recordActivity(SQLiteDatabase database, long id, AgendaActivity event) {
        recordActivity(database, id, event, event != null && event.type().appearsInUpdates());
    }

    private static void recordActivity(SQLiteDatabase database, long id, AgendaActivity event, boolean markUpdate) {
        if (event == null || event.at() <= 0) return;
        var change = new ContentValues();
        change.put("entry_id", id);
        change.put("kind", event.type().name());
        change.put("source", event.source().name());
        change.put("occurred_at", event.at());
        change.put("before_time", event.before() == null ? null : event.before().encode());
        change.put("after_time", event.after() == null ? null : event.after().encode());
        if (database.insertWithOnConflict("agenda_activity", null, change, SQLiteDatabase.CONFLICT_IGNORE) >= 0 && markUpdate) {
            database.execSQL("INSERT OR REPLACE INTO agenda_updates (entry_id, change_key) SELECT id, ? FROM entries WHERE id = ? AND demo = 0 AND done = 0",
                    new Object[]{event.key().encode(), id});
        }
    }

    Map<Long, List<AgendaActivity>> agendaActivity() { return readAgendaActivity(null); }

    private Map<Long, List<AgendaActivity>> readAgendaActivity(Long id) {
        var events = new LinkedHashMap<Long, List<AgendaActivity>>();
        var sql = "SELECT entry_id, kind, source, occurred_at, before_time, after_time FROM agenda_activity"
                + (id == null ? "" : " WHERE entry_id = ?") + " ORDER BY entry_id, occurred_at, rowid";
        try (var rows = getReadableDatabase().rawQuery(sql, id == null ? null : new String[]{Long.toString(id)})) {
            while (rows.moveToNext()) {
                events.computeIfAbsent(rows.getLong(0), entry -> new ArrayList<>()).add(new AgendaActivity(
                        AgendaActivity.Type.valueOf(rows.getString(1)), ItemRules.Source.valueOf(rows.getString(2)), rows.getLong(3),
                        AgendaActivity.Moment.stored(rows.getString(4)), AgendaActivity.Moment.stored(rows.getString(5))));
            }
        }
        return events;
    }

    private void afterCapture(Result result, boolean demo, boolean cancelled) {
        var preferences = new Preferences(context);
        changed();
        if (!demo) Reminders.schedule(context);
        if (!demo && (cancelled || result.changed() && preferences.rule().notifyChanges())) {
            Entry changedEntry = find(result.id());
            if (changedEntry != null && changedEntry.general().status() == GeneralItems.Status.CANCELLED) Reminders.dismiss(context, result.id());
            else if (changedEntry != null && result.changed()) Reminders.postChange(context, changedEntry);
        }
    }

    private Entry findHomework(SQLiteDatabase db, String context, String body, Intake.Candidate incoming, boolean platform, boolean web,
                               HomeworkPatterns.Rules learned, Intake.Rule rule, long now, String conversationKey) {
        var wanted = HomeworkMatch.describe(incoming.title(), incoming.link(), now,
                List.of(new HomeworkMatch.Original(context, body, incoming.link(), platform, false, web)), learned);
        if (wanted.links().size() > 1 || wanted.links().isEmpty() && wanted.courses().isEmpty() && wanted.publications().isEmpty()) return null;

        boolean linkless = wanted.links().isEmpty();
        boolean ucas = !linkless && CourseLinks.Provider.UCAS.accepts(incoming.link());
        boolean inferConversation = linkless && !conversationKey.isEmpty();
        var checked = ucas || inferConversation
                ? CourseChatGroups.verifiedTargets(this.context, rule, CourseChatGroups.roster(this.context)) : Map.<String, String>of();
        String groupClass = checked.get(conversationKey);
        var verifiedClass = groupClass == null ? Set.<String>of() : Set.of(groupClass);
        var candidates = homeworkProofs(db, learned, now - HomeworkMatch.TERM_WINDOW, 501, checked);
        if (candidates.size() > 500) return null;
        long matched = -1;
        int strongest = 0;
        for (var candidate : candidates) {
            int score = HomeworkMatch.score(wanted, candidate.proof());
            if (score == 0) continue;
            if (linkless && !HomeworkMatch.verifiedClassAllows(candidate.assignmentAddress(), verifiedClass)) continue;
            if (candidate.proof().links().isEmpty() && (ucas && !HomeworkMatch.verifiedClassAllows(incoming.link(), candidate.verifiedClasses())
                    || linkless && !HomeworkMatch.verifiedClassesAgree(verifiedClass, candidate.verifiedClasses()))) continue;
            if (score > strongest) {
                matched = candidate.id();
                strongest = score;
            } else if (score == strongest) matched = -1;
        }
        return matched < 0 ? null : find(db, "id", Long.toString(matched));
    }

    private Entry homeworkPublicationPreview(SQLiteDatabase database, long target, HomeworkMatch.Proof detail, HomeworkPatterns.Rules learned) {
        if (detail.publications().isEmpty() || detail.links().size() != 1) return null;
        var candidates = homeworkProofs(database, learned, detail.updated() - HomeworkMatch.TERM_WINDOW, 501);
        if (candidates.size() > 500) return null;
        var matches = candidates.stream().filter(item -> item.id() != target && !item.proof().course() && item.proof().links().isEmpty()
                && HomeworkMatch.samePublication(detail, item.proof())).limit(2).collect(java.util.stream.Collectors.toList());
        return matches.size() == 1 ? find(database, "id", Long.toString(matches.get(0).id())) : null;
    }

    private record StoredHomework(long id, String assignmentAddress, HomeworkMatch.Proof proof, Set<String> verifiedClasses) {}

    private static List<StoredHomework> homeworkProofs(SQLiteDatabase db, HomeworkPatterns.Rules learned, long since, int limit) {
        return homeworkProofs(db, learned, since, limit, Map.of());
    }

    private static List<StoredHomework> homeworkProofs(SQLiteDatabase db, HomeworkPatterns.Rules learned, long since, int limit,
                                                       Map<String, String> checkedGroups) {
        var candidates = new ArrayList<StoredHomework>();
        try (var rows = db.rawQuery("""
                SELECT item.id, item.title, item.link, item.updated, original.context, original.body, original.link,
                       original.source, original.provenance, original.timestamp
                FROM (
                    SELECT id, title, link, updated FROM entries
                    WHERE kind = 'HOMEWORK' AND demo = 0 AND updated >= ?
                    ORDER BY updated DESC LIMIT ?
                ) AS item JOIN evidence AS original ON original.entry_id = item.id
                ORDER BY item.id, original.id
                """, new String[]{Long.toString(since), Integer.toString(limit)})) {
            boolean more = rows.moveToFirst();
            while (more) {
                long id = rows.getLong(0);
                String title = rows.getString(1);
                String link = rows.getString(2);
                long updated = rows.getLong(3);
                var originals = new ArrayList<HomeworkMatch.Original>();
                var verifiedClasses = new LinkedHashSet<String>();
                do {
                    var original = rows.getString(5);
                    String source = rows.getString(7);
                    boolean course = "CHAOXING".equals(source) && courseOriginal(original);
                    originals.add(new HomeworkMatch.Original(rows.getString(4), original, rows.getString(6), course, false, "WEB".equals(source)));
                    if (!checkedGroups.isEmpty() && ("QQ".equals(source) || "WECHAT".equals(source)) && rows.getLong(9) >= since) {
                        addVerifiedClasses(verifiedClasses, checkedGroups, rows.getString(8), rows.getLong(9));
                    }
                    more = rows.moveToNext();
                } while (more && rows.getLong(0) == id);
                var proof = HomeworkMatch.describe(title, link, updated, originals, learned);
                candidates.add(new StoredHomework(id, link, proof, Set.copyOf(verifiedClasses)));
            }
        }
        return candidates;
    }

    private static boolean courseOriginal(String body) {
        var lines = body.split("\\r?\\n", 3);
        return lines.length > 1 && (CourseBackfill.openStatus(lines[1].strip()) || CourseBackfill.closedStatus(lines[1].strip()));
    }

    HomeworkPatterns.Corpus homeworkCorpus() {
        return homeworkCorpus(true);
    }

    HomeworkPatterns.Corpus deadlineCorpus() {
        return homeworkCorpus(false);
    }

    private HomeworkPatterns.Corpus homeworkCorpus(boolean includeNames) {
        var titles = new ArrayList<String>();
        var notices = new ArrayList<String>();
        var pairs = new ArrayList<HomeworkPatterns.Example>();
        var timing = new ArrayList<HomeworkTiming.Sample>();
        var zone = ZoneId.systemDefault();
        long since = LocalDate.now(zone).minusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli();
        boolean learnSignups = preferences.rule().includesKind(Intake.Kind.EVENT);
        String homework = includeNames ? "kind = 'HOMEWORK'" : "kind = 'HOMEWORK' AND link IS NOT NULL";
        var items = query("demo = 0 AND updated >= ? AND (" + homework + " OR kind = 'EVENT')", new String[]{Long.toString(since)}, "id");
        for (Entry item : items) {
            if (learnSignups && item.kind() == Intake.Kind.EVENT) {
                timing.addAll(signupTiming(item, since, zone));
            }
            if (item.kind() != Intake.Kind.HOMEWORK) continue;
            var sources = evidence(item.id());
            var assignment = CourseLinks.assignmentKey(item.link());
            boolean platform = assignment != null && sources.stream().anyMatch(e -> e.source() == Intake.Source.CHAOXING);
            if (platform) {
                if (includeNames) titles.add(item.title());
                var detail = workDetail(item);
                Long detailDeadline = detail == null ? null : detail.deadline();
                if (detailDeadline != null && (item.general().status().awaitingDeadline() || !fitsStoredDay(item, detailDeadline, zone)
                        || item.due() != null && !item.due().equals(detailDeadline))) detailDeadline = null;
                timing.addAll(HomeworkTiming.samples(assignment, deadlineEvidence(sources), detailDeadline, since, zone));
            }
            if (!includeNames) continue;
            for (Evidence source : sources) {
                if (source.timestamp() < since || source.source() == Intake.Source.CHAOXING || source.body().contains("请问")) continue;
                notices.add(source.body());
                if (platform) pairs.add(new HomeworkPatterns.Example(source.body(), item.title()));
            }
        }
        return HomeworkPatterns.corpus(notices, titles, pairs, timing, zone);
    }

    private List<HomeworkTiming.Sample> signupTiming(Entry item, long since, ZoneId zone) {
        if (item.due() == null || item.attention() || item.general().status() != GeneralItems.Status.OPEN) return List.of();
        var originals = evidence(item.id());
        var latest = originals.stream().filter(original -> original.web() && original.timestamp() >= since && SignupMatch.inspected(original.context()))
                .max(java.util.Comparator.comparingLong(Evidence::timestamp)).orElse(null);
        if (latest == null) return List.of();
        var proof = SignupMatch.learningPublication(latest.context(), latest.body(), latest.link(), item.due(), latest.timestamp(), zone,
                item.general(), item.link());
        return proof == null ? List.of() : HomeworkTiming.signupSamples(proof, deadlineEvidence(originals), since, zone);
    }

    List<Entry> all() {
        return query(null, null, "done ASC, due IS NULL ASC, due ASC, updated DESC, id DESC");
    }

    List<Entry> widgetDeadlineItems() {
        return query("done = 0 AND submitted = 0 AND demo = 0 AND kind IN ('HOMEWORK', 'EVENT', 'REFERENCE')", null, "id ASC");
    }

    List<Entry> pendingReminders(long now) {
        return query(PENDING_REMINDERS, new String[]{Long.toString(now)}, "due ASC");
    }

    /** Reconcile a durable, coalesced settings edit before planning any reminder.
     * Compute plans outside a database transaction/settings lock; recheck the entry
     * under the database transaction before persisting the local receipt floor.
     */
    private void reconcileReminderPlanChange(long now) throws IOException {
        record Seed(Entry entry, long deadline, List<Integer> before, List<Integer> after) {}
        while (true) {
            var change = preferences.pendingReminderPlanChange();
            if (change == null) return;
            var before = change.before();
            var after = change.after();
            var roster = before.rules().rules().isEmpty() && after.rules().rules().isEmpty() ? null : CourseChatGroups.roster(context);
            var seeds = new ArrayList<Seed>();
            for (var entry : query(REMINDER_ELIGIBLE + " AND remind_sent_due > ?", new String[]{Long.toString(now)}, "id")) {
                if (entry.reminderOverride() != null || entry.general().status().sourceClosed()) continue;
                Long previous = exactDeadline(entry, before.rules(), roster);
                Long deadline = exactDeadline(entry, after.rules(), roster);
                if (deadline == null || !Objects.equals(previous, deadline) || !Objects.equals(entry.reminderSentFor(), deadline)) continue;
                seeds.add(new Seed(entry, deadline, reminderLeads(entry, before, roster, deadline),
                        reminderLeads(entry, after, roster, deadline)));
            }
            if (!change.equals(preferences.pendingReminderPlanChange())) continue;
            var database = getWritableDatabase();
            database.beginTransaction();
            try {
                var progress = ReminderProgress.read(context.getFilesDir().toPath(), now);
                boolean seeded = false;
                for (var seed : seeds) {
                    var current = find(database, "id", Long.toString(seed.entry().id()));
                    if (!seed.entry().equals(current)) throw new IOException("Reminder entry changed while preparing settings");
                    seeded |= progress.seedChangedPlan(current.id(), seed.deadline(), current.reminderSentFor(),
                            seed.before(), seed.after(), change.at());
                }
                if (seeded) progress.save(now);
                database.setTransactionSuccessful();
            } finally {
                database.endTransaction();
            }
            preferences.acknowledgeReminderPlanChange(change);
        }
    }

    Long nextReminderAt(long now, Preferences.ReminderSettings settings, CourseRoster roster) throws IOException {
        reconcileReminderPlanChange(now);
        var progress = ReminderProgress.read(context.getFilesDir().toPath(), now);
        Long first = null;
        for (var entry : reminderCandidates(now, settings)) {
            var due = pendingReminder(entry, now, settings, roster, progress);
            if (due != null && (first == null || due.at() < first)) first = due.at();
        }
        return first;
    }

    List<TimedReminder> dueReminders(long now, Preferences.ReminderSettings settings, CourseRoster roster) throws IOException {
        reconcileReminderPlanChange(now);
        var progress = ReminderProgress.read(context.getFilesDir().toPath(), now);
        var due = new ArrayList<TimedReminder>();
        for (var entry : reminderCandidates(now, settings)) {
            var reminder = pendingReminder(entry, now, settings, roster, progress);
            if (reminder != null && reminder.at() <= now) due.add(reminder);
        }
        return due;
    }

    private List<Entry> reminderCandidates(long now, Preferences.ReminderSettings settings) {
        var candidates = new ArrayList<>(pendingReminders(now));
        String hasReminder = settings.defaultMinutes() == 0 && !settings.rules().hasReminderRules() ? " AND reminder_override > 0" : "";
        var markedKinds = new StringBuilder("'HOMEWORK'");
        for (var kind : List.of(Intake.Kind.EVENT, Intake.Kind.REFERENCE, Intake.Kind.OTHER)) {
            if (settings.rules().hasDeadlineMarker(kind) || kind == Intake.Kind.EVENT && preferences.homeworkPatterns().knowsSignupDeadline()) {
                markedKinds.append(",'").append(kind.name()).append("'");
            }
        }
        candidates.addAll(query(REMINDER_ELIGIBLE + " AND ((attention = 0 AND kind IN (" + markedKinds + ") AND due IS NULL) OR "
                + LOCAL_DEADLINE + ")" + hasReminder, null, "id"));
        return candidates;
    }

    private TimedReminder pendingReminder(Entry entry, long now, Preferences.ReminderSettings settings, CourseRoster roster,
                                          ReminderProgress progress) {
        if (entry == null || entry.done() || entry.demo() || entry.attention() && entry.correctedDeadline() == null
                || entry.general().status().sourceClosed()) return null;
        Long deadline = exactDeadline(entry, settings.rules(), roster);
        if (deadline == null || deadline <= now) return null;
        var leads = reminderLeads(entry, settings, roster, deadline);
        Long at = ReminderSchedule.pending(deadline, leads, progress.through(entry.id(), deadline, entry.reminderSentFor()), now);
        return at == null ? null : new TimedReminder(entry, deadline, at, leads.size() > 1);
    }

    List<Long> reminderTimes(Entry entry, Preferences.ReminderSettings settings, CourseRoster roster) {
        Long deadline = exactDeadline(entry, settings.rules(), roster);
        return ReminderSchedule.times(deadline, reminderLeads(entry, settings, roster, deadline));
    }

    private List<Integer> reminderLeads(Entry entry, Preferences.ReminderSettings settings, CourseRoster roster, Long deadline) {
        return reminderLeads(entry, settings, roster, deadline, entry.reminderOverride());
    }

    private List<Integer> reminderLeads(Entry entry, Preferences.ReminderSettings settings, CourseRoster roster,
                                        Long deadline, Integer override) {
        if (deadline == null || entry.general().allDay() != null) return List.of();
        if (override != null) return List.of(override);
        int minutes = settings.defaultMinutes();
        if (settings.rules().hasReminderRules()) {
            var date = Instant.ofEpochMilli(deadline).atZone(ZoneId.systemDefault()).toLocalDate();
            return settings.rules().reminderLeads(itemFacts(entry, roster, date), minutes);
        }
        return List.of(minutes);
    }

    Entry find(long id) {
        return find(getReadableDatabase(), "id", Long.toString(id));
    }

    /** Finds an item by id, following a merge forward so old notifications and widgets still open it. */
    Entry findOrMerged(long id) {
        var entry = find(id);
        if (entry != null) return entry;
        try (var row = getReadableDatabase().rawQuery("SELECT " + ENTRY_COLUMNS + " FROM entries WHERE id = ("
                + "SELECT v.entry_id FROM item_merges m JOIN evidence v ON v.fingerprint = m.fingerprint "
                + "WHERE m.old_id = ? LIMIT 1)", new String[]{Long.toString(id)})) {
            return row.moveToFirst() ? entry(row) : null;
        }
    }

    Entry exactAssignment(String address) {
        var provider = CourseSync.provider(address);
        String key = CourseLinks.assignmentKey(address);
        if (provider == null || key == null) return null;
        var matches = courseEntries(provider, System.currentTimeMillis(), Set.of()).stream()
                .filter(item -> CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(item.link())) == 2)
                .limit(2).collect(Collectors.toList());
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private Entry find(SQLiteDatabase database, String key, String value) {
        try (Cursor cursor = database.rawQuery("SELECT " + ENTRY_COLUMNS + " FROM entries WHERE " + key + " = ?",
                new String[]{value})) {
            return cursor.moveToFirst() ? entry(cursor) : null;
        }
    }

    private Entry findByLink(SQLiteDatabase database, Intake.Kind kind, boolean demo, String link) {
        try (Cursor cursor = database.rawQuery(
                "SELECT " + ENTRY_COLUMNS + " FROM entries WHERE kind = ? AND demo = ? AND link = ? ORDER BY updated DESC LIMIT 1",
                new String[]{kind.name(), demo ? "1" : "0", link})) {
            return cursor.moveToFirst() ? entry(cursor) : null;
        }
    }

    private Entry findGeneral(SQLiteDatabase database, Intake.Kind kind, boolean demo, String actionKey, GeneralItems.Feed feed) {
        String sample = demo ? "1" : "0";
        String ref = feed == null || feed.reference().isEmpty() ? null : feed.reference() + '\t';
        if (ref != null) {
            try (Cursor rows = database.rawQuery("SELECT " + ENTRY_COLUMNS
                    + " FROM entries WHERE kind = ? AND demo = ? AND substr(general_state,1,?) = ? LIMIT 2",
                    new String[]{kind.name(), sample, Integer.toString(ref.length()), ref})) {
                if (rows.moveToFirst()) return rows.getCount() == 1 ? entry(rows) : null;
            }
        }
        if (actionKey == null) return null;
        return uniqueAction(database, kind, sample, actionKey, -1);
    }

    private Entry schedulePeer(SQLiteDatabase database, Intake.Candidate candidate, boolean calendar, boolean confirmed,
                               String publication, long observedAt, ZoneId zone) {
        var key = ScheduleMatch.key(candidate.title(), candidate.link(), candidate.due());
        if (key == null && publication == null) return null;
        long basis = key == null || publication != null ? observedAt : key.begins();
        String since = Long.toString(Instant.ofEpochMilli(basis).atZone(zone).minusDays(60).toInstant().toEpochMilli());
        Entry match = null;
        try (var rows = database.rawQuery("SELECT " + ENTRY_COLUMNS
                + " FROM entries WHERE kind='SCHEDULE' AND demo=0 AND (due>=? OR updated>=?) ORDER BY id LIMIT 501", new String[]{since, since})) {
            if (rows.getCount() > 500) return null;
            while (rows.moveToNext()) {
                var item = entry(rows);
                if ((key == null || !key.equals(ScheduleMatch.key(item.title(), item.link(), item.due()))) && evidence(item.id()).stream()
                        .noneMatch(source -> key != null && ScheduleMatch.original(key, source.body(), source.link(), source.timestamp(), zone)
                                || source.web() && ScheduleMatch.samePublication(publication, confirmed, source.context(), source.body(), source.link()))) continue;
                if (match != null || calendar && item.general().calendar() != null) return null;
                match = item;
            }
        }
        return match;
    }

    private record SignupTarget(Entry entry, ChatSignupChange.Adoption adoption) {}

    private SignupTarget findSignup(SQLiteDatabase database, Entry parent, Intake.Candidate candidate, boolean demo, String signup,
                                    ChatSignupChange.Publication publication, boolean replay, ZoneId zone) {
        if (parent != null && publication != null) {
            var adoption = publicationMatch(publication, parent, zone);
            if (adoption != null) {
                var unique = uniqueAction(database, Intake.Kind.EVENT, demo ? "1" : "0", signup, -1);
                return unique != null && unique.id() == parent.id() ? new SignupTarget(parent, adoption) : null;
            }
        }
        Entry match = uniqueAction(database, Intake.Kind.EVENT, demo ? "1" : "0", signup, parent == null ? -1 : parent.id());
        if (match == null) return null;
        var adoption = publicationMatch(publication, match, zone);
        Long due = candidate.due() != null || parent == null ? candidate.due() : parent.due();
        return adoption != null || (!replay && !ChatSignupChange.unboundRevision(match.general()) && GeneralItems.canJoinSignup(generalItem(match), due))
                ? new SignupTarget(match, adoption) : null;
    }

    private ChatSignupChange.Adoption publicationMatch(ChatSignupChange.Publication publication, Entry item, ZoneId zone) {
        if (publication == null || !ChatSignupChange.unboundRevision(item.general())) return null;
        var originals = evidence(item.id()).stream()
                .filter(source -> !source.web() && (source.source() == Intake.Source.QQ || source.source() == Intake.Source.WECHAT))
                .map(source -> new ChatSignupChange.Original(source.body(), source.timestamp(), false))
                .collect(java.util.stream.Collectors.toList());
        return publication.match(generalItem(item), originals, zone);
    }

    private Entry findNoticeCopy(SQLiteDatabase database, Intake.Candidate candidate, NoticeCopies.Proof copy, ZoneId zone) {
        if (copy == null) return null;
        Entry found = null;
        for (var item : noticePeers(database, candidate, copy)) {
            var originals = copyOriginals(item);
            if (NoticeCopies.competingPublication(copy, generalItem(item), originals, zone)) return null;
            if (!NoticeCopies.matches(copy, generalItem(item), originals, zone)) continue;
            if (found != null) return null;
            found = item;
        }
        return found;
    }

    private List<Entry> olderNoticeCopies(SQLiteDatabase database, Entry anchor, Intake.Candidate candidate,
                                          NoticeCopies.Proof copy, ZoneId zone) {
        var matches = new ArrayList<Entry>();
        for (var peer : noticePeers(database, candidate, copy)) {
            if (peer.id() == anchor.id()) continue;
            var originals = copyOriginals(peer);
            if (NoticeCopies.competingPublication(copy, generalItem(peer), originals, zone)) return List.of();
            if (NoticeCopies.whollyForwarded(copy, generalItem(peer), originals, zone)) matches.add(peer);
        }
        return matches;
    }

    private static List<Entry> noticePeers(SQLiteDatabase database, Intake.Candidate candidate, NoticeCopies.Proof copy) {
        try (Cursor rows = database.rawQuery("SELECT " + ENTRY_COLUMNS
                + " FROM entries WHERE demo = 0 AND kind = ? AND title = ? AND EXISTS "
                + "(SELECT 1 FROM evidence WHERE entry_id = entries.id AND timestamp BETWEEN ? AND ?) LIMIT " + (NoticeCopies.MAX_PEERS + 1),
                new String[]{candidate.kind().name(), candidate.title(), Long.toString(copy.observedAt() - NoticeCopies.WINDOW),
                        Long.toString(copy.observedAt() + NoticeCopies.WINDOW)})) {
            if (rows.getCount() > NoticeCopies.MAX_PEERS) return List.of();
            var peers = new ArrayList<Entry>();
            while (rows.moveToNext()) peers.add(entry(rows));
            return peers;
        }
    }

    private List<NoticeCopies.Original> copyOriginals(Entry item) {
        var originals = new ArrayList<NoticeCopies.Original>();
        for (var source : evidence(item.id())) {
            var platform = source.web() ? ItemRules.Source.WEB : ItemRules.Source.valueOf(source.source().name());
            originals.add(new NoticeCopies.Original(platform, source.body(), source.link(), source.timestamp(),
                    source.web() && NoticeCopies.verifiedPage(item.general(), source.context(), source.link())));
        }
        return originals;
    }

    private void preserveCopyReminder(SQLiteDatabase database, long id, List<Entry> duplicates) {
        var anchor = find(database, "id", Long.toString(id));
        var rules = preferences.itemRules();
        Long effective = exactDeadline(anchor, rules, rules.rules().isEmpty() ? null : CourseChatGroups.roster(context));
        if (effective == null || effective.equals(anchor.reminderSentFor())
                || duplicates.stream().noneMatch(duplicate -> effective.equals(duplicate.reminderSentFor()))) return;
        var values = new ContentValues();
        values.put("remind_sent_due", effective);
        database.update("entries", values, "id = ?", new String[]{Long.toString(id)});
    }

    private static GeneralItems.Item generalItem(Entry entry) {
        return new GeneralItems.Item(entry.due(), entry.link(), entry.done(), entry.attention(), entry.completedAt(), entry.general());
    }

    private static boolean signupChat(Intake.Source source) {
        return source == Intake.Source.QQ || source == Intake.Source.WECHAT || source == Intake.Source.IMPORT;
    }

    private List<Entry> signupPeers(SQLiteDatabase database, SignupMatch.Key key) {
        if (key == null) return List.of();
        try (Cursor rows = database.rawQuery("SELECT " + ENTRY_COLUMNS
                + " FROM entries WHERE kind = 'EVENT' AND demo = 0 AND due = ? ORDER BY id LIMIT " + (SignupMatch.MAX_PEERS + 1),
                new String[]{Long.toString(key.deadline())})) {
            if (rows.getCount() > SignupMatch.MAX_PEERS) return List.of();
            var peers = new ArrayList<Entry>();
            while (rows.moveToNext()) peers.add(entry(rows));
            return peers;
        }
    }

    private SignupMatch.Published publishedSignup(Entry entry, SignupMatch.Key key, ZoneId zone) {
        if (entry.general().reference().isEmpty() || entry.general().status() != GeneralItems.Status.OPEN
                || entry.attention() || !Objects.equals(entry.due(), key.deadline())) return null;
        for (var record : evidence(entry.id())) if (record.web() && SignupMatch.inspected(record.context())) {
            var proof = SignupMatch.stored(record.context(), record.body(), record.link(), entry.due(), record.timestamp(), zone);
            return proof != null && proof.key().equals(key) ? proof : null;
        }
        return null;
    }

    private Entry uniquePublication(List<Entry> peers, SignupMatch.Key key, ZoneId zone) {
        Entry found = null;
        for (var peer : peers) {
            var proof = publishedSignup(peer, key, zone);
            if (proof == null) continue;
            if (found != null || proof.form() == null || !proof.form().equals(GeneralItems.linkKey(peer.link()))) return null;
            found = peer;
        }
        return found;
    }

    private boolean linklessSignup(Entry entry, SignupMatch.Key key, ZoneId zone) {
        if (entry.link() != null || entry.attention() || !GeneralItems.canJoinSignup(generalItem(entry), key.deadline())) return false;
        var records = evidence(entry.id());
        return !records.isEmpty() && records.stream().allMatch(record -> !record.web() && signupChat(record.source())
                && key.equals(SignupMatch.forwarded(record.body(), entry.due(), record.link(), record.timestamp(), zone)));
    }

    void reconcileCalendar(CalendarCoverage snapshot) {
        var database = getWritableDatabase();
        var removed = new ArrayList<Long>();
        database.beginTransaction();
        try {
            var candidates = query("kind = ? AND demo = 0 AND done = 0", new String[]{Intake.Kind.SCHEDULE.name()}, "id");
            for (var entry : candidates) {
                var previous = generalItem(entry);
                var updated = snapshot.reconcile(previous);
                if (updated.equals(previous)) continue;
                var values = new ContentValues();
                values.put("general_state", updated.state().encode());
                if (updated.done()) {
                    values.put("done", 1);
                    values.put("completed_at", updated.completedAt());
                    removed.add(entry.id());
                }
                database.update("entries", values, "id = ?", new String[]{Long.toString(entry.id())});
                recordActivity(database, entry.id(), AgendaActivity.transition(previous, updated, snapshot.checkedAt()));
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        if (!removed.isEmpty()) {
            for (long id : removed) Reminders.dismiss(context, id);
            changed();
            Reminders.schedule(context);
        }
    }

    private Entry uniqueAction(SQLiteDatabase database, Intake.Kind kind, String sample, String key, long except) {
        try (Cursor rows = database.rawQuery("SELECT " + ENTRY_COLUMNS
                + " FROM entries WHERE kind = ? AND demo = ? AND id <> ? AND (action_key = ?"
                + " OR id IN (SELECT entry_id FROM evidence WHERE action_key = ?)) LIMIT 2",
                new String[]{kind.name(), sample, Long.toString(except), key, key})) {
            return rows.getCount() == 1 && rows.moveToFirst() ? entry(rows) : null;
        }
    }

    private List<Entry> query(String where, String[] inputs, String order) {
        String command = "SELECT " + ENTRY_COLUMNS + " FROM entries"
                + (where == null ? "" : " WHERE " + where) + " ORDER BY " + order;
        ArrayList<Entry> entries = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery(command, inputs)) {
            while (cursor.moveToNext()) entries.add(entry(cursor));
        }
        return entries;
    }

    private static Entry entry(Cursor row) {
        return new Entry(row.getLong(0), Intake.Kind.valueOf(row.getString(1)), row.getString(2),
                row.isNull(3) ? null : row.getLong(3), row.getLong(4), row.getInt(5) == 1,
                row.getInt(6) == 1, row.getInt(7) == 1, row.getString(8),
                row.isNull(9) ? null : row.getLong(9), row.getInt(10) == 1, row.isNull(11) ? null : row.getLong(11),
                row.getInt(12) == 1, GeneralItems.State.decode(row.getString(13)), row.isNull(14) ? null : row.getInt(14),
                DeadlineEdit.Saved.decode(row.getString(15)));
    }

    boolean hasIntakeOriginals(long since) {
        try (var rows = getReadableDatabase().rawQuery("""
                SELECT 1 FROM evidence v JOIN entries e ON e.id=v.entry_id
                WHERE e.demo=0 AND v.source <> 'IMPORT' AND v.timestamp >= ? LIMIT 1
                """, new String[]{Long.toString(since)})) {
            return rows.moveToFirst();
        }
    }

    List<app.easyddl.core.IntakeExamples.Original> intakeOriginals(long since, Set<String> apps) {
        var originals = new ArrayList<app.easyddl.core.IntakeExamples.Original>();
        try (var rows = getReadableDatabase().rawQuery("""
                SELECT v.source,v.context,v.body,v.timestamp,v.link,v.fingerprint,v.provenance
                FROM evidence v JOIN entries e ON e.id=v.entry_id
                WHERE e.demo=0 AND v.source <> 'IMPORT' AND v.timestamp >= ?
                ORDER BY v.timestamp DESC,v.id DESC LIMIT ?
                """, new String[]{Long.toString(since), Integer.toString(app.easyddl.core.IntakeExamples.LIMIT)})) {
            while (rows.moveToNext()) {
                String source = rows.getString(0);
                boolean web = source.equals("WEB");
                var record = new Evidence(web ? Intake.Source.IMPORT : Intake.Source.valueOf(source), rows.getString(1), rows.getString(2),
                        rows.getLong(3), rows.getString(4), web, rows.getString(5), rows.getString(6));
                originals.add(new app.easyddl.core.IntakeExamples.Original(record.source, record.context, record.body,
                        record.timestamp, agendaReceipts(record, apps).keySet()));
            }
        }
        return originals;
    }

    List<Evidence> evidence(long id) {
        return evidence(getReadableDatabase(), id);
    }

    private static List<Evidence> evidence(SQLiteDatabase database, long id) {
        ArrayList<Evidence> records = new ArrayList<>();
        try (Cursor cursor = database.rawQuery(
                "SELECT source, context, body, timestamp, link, fingerprint, provenance FROM evidence WHERE entry_id = ? ORDER BY timestamp DESC, id DESC",
                new String[]{Long.toString(id)})) {
            while (cursor.moveToNext()) {
                String source = cursor.getString(0);
                boolean web = source.equals("WEB");
                records.add(new Evidence(web ? Intake.Source.IMPORT : Intake.Source.valueOf(source), cursor.getString(1),
                        cursor.getString(2), cursor.getLong(3), cursor.getString(4), web, cursor.getString(5), cursor.getString(6)));
            }
        }
        return records;
    }

    long recentSourceOriginal(app.easyddl.core.SourceCoverage.Named named) {
        String key = named.key();
        if (key.isEmpty()) return 0;
        var source = named.source();
        var apps = source == Intake.Source.APP ? Set.of(named.identity()) : Set.<String>of();
        String kind = named.kind() == null ? "" : named.kind().name();
        try (var rows = getReadableDatabase().rawQuery("""
                SELECT v.context,v.body,v.timestamp,v.link,v.fingerprint,v.provenance
                FROM evidence v JOIN entries e ON e.id=v.entry_id
                WHERE e.demo=0 AND v.source=? AND (?='' OR e.kind=?) AND (instr(v.provenance,?)>0 OR (v.source='APP' AND v.provenance=''))
                ORDER BY v.timestamp DESC,v.id DESC
                """, new String[]{source == Intake.Source.IMPORT ? "WEB" : source.name(), kind, kind, key})) {
            while (rows.moveToNext()) {
                var record = new Evidence(source, rows.getString(0), rows.getString(1), rows.getLong(2), rows.getString(3),
                        source == Intake.Source.IMPORT, rows.getString(4), rows.getString(5));
                if (agendaReceipts(record, apps).containsKey(key)) return record.timestamp;
            }
        }
        return 0;
    }

    ItemRules.Facts itemFacts(Entry item, CourseRoster roster, LocalDate date) {
        return itemFacts(item, roster, date, evidence(item.id()));
    }

    ItemRules.Facts itemFacts(Entry item, CourseRoster roster, LocalDate date, List<Evidence> originals) {
        var sources = java.util.EnumSet.noneOf(ItemRules.Source.class);
        var applicationTexts = new LinkedHashMap<String, List<String>>();
        var homework = item.kind() == Intake.Kind.HOMEWORK ? new ArrayList<HomeworkTitle.Original>() : null;
        String course = "";
        String rosterCourse = "";
        for (var evidence : originals) {
            sources.add(evidence.web() ? ItemRules.Source.WEB : ItemRules.Source.valueOf(evidence.source().name()));
            if (!evidence.web() && evidence.source() == Intake.Source.APP) {
                var legacyApplications = evidence.provenance() == null || evidence.provenance().isEmpty()
                        ? preferences.appNotices().keySet() : Set.<String>of();
                for (var key : agendaReceipts(evidence, legacyApplications).keySet()) {
                    applicationTexts.computeIfAbsent(key, ignored -> new ArrayList<>()).add(evidence.body());
                }
            }
            if (homework != null) {
                if (!evidence.web()) homework.add(new HomeworkTitle.Original(evidence.source(), evidence.context(), evidence.body()));
                continue;
            }
            if (evidence.source() == Intake.Source.CHAOXING && course.isEmpty()) course = ItemRules.course(evidence.context());
            if (roster != null && evidence.source() == Intake.Source.QQ && rosterCourse.isEmpty()) {
                String match = roster.courseForGroup(evidence.context());
                if (match != null) rosterCourse = match;
            }
        }
        if (homework != null) {
            var facts = HomeworkTitle.resolve(item.title(), roster, homework);
            return new ItemRules.Facts(item.kind(), facts.title(), facts.course(), sources, date, applicationTexts, facts.chapter());
        }
        return new ItemRules.Facts(item.kind(), item.title(), course.isEmpty() ? rosterCourse : course, sources, date, applicationTexts);
    }

    private DeadlineBasis homeworkDeadline(Entry item, List<ItemRules.DeadlineMarker> markers, List<Evidence> originals, WorkDetail detail) {
        return HomeworkDates.explain(deadlineEvidence(originals), detail == null ? null : detail.overview(),
                detail == null ? null : detail.deadline(), item.updated(), ZoneId.systemDefault(), markers, preferences.homeworkPatterns().timing());
    }

    HomeworkDates.Date recoveredDeadline(Entry entry, ItemRules rules, CourseRoster roster) {
        return recoveredDeadlineBasis(entry, rules, roster).date();
    }

    DeadlineBasis recoveredDeadlineBasis(Entry entry, ItemRules rules, CourseRoster roster) {
        return entry.due() == null ? observedDeadline(entry, rules, roster, () -> evidence(entry.id())) : DeadlineBasis.empty();
    }

    private DeadlineBasis observedDeadline(Entry entry, ItemRules rules, CourseRoster roster, java.util.function.Supplier<List<Evidence>> read) {
        if (entry.demo() || entry.general().status().awaitingDeadline()) return DeadlineBasis.empty();
        if (entry.due() == null && entry.general().deadlineDay() != null && !entry.general().status().sourceClosed()) {
            if (entry.kind() == Intake.Kind.HOMEWORK) {
                var work = workDetail(entry);
                if (work != null && work.deadline() != null && fitsStoredDay(entry, work.deadline(), ZoneId.systemDefault())) {
                    var basis = homeworkDeadline(entry, List.of(), read.get(), work);
                    if (basis.proofs().stream().anyMatch(proof -> proof.kind() == DeadlineBasis.Kind.COURSE_DETAIL)) return basis;
                }
            }
            return DeadlineBasis.stored(entry.general().dateOnlyDeadline());
        }
        var learned = preferences.homeworkPatterns();
        boolean learnedSignup = entry.kind() == Intake.Kind.EVENT && entry.due() == null && learned.knowsSignupDeadline();
        if (entry.kind() != Intake.Kind.HOMEWORK && ((!rules.hasDeadlineMarker(entry.kind()) && !learnedSignup) || entry.attention()
                || entry.general().allDay() != null || entry.general().status().sourceClosed())) return DeadlineBasis.empty();
        var originals = read.get();
        var markers = rules.rules().isEmpty() ? List.<ItemRules.DeadlineMarker>of()
                : rules.deadlineMarkers(itemFacts(entry, roster, null, originals));
        if (entry.kind() == Intake.Kind.HOMEWORK) return homeworkDeadline(entry, markers, originals, workDetail(entry));
        var evidence = deadlineEvidence(originals);
        var zone = ZoneId.systemDefault();
        var marked = HomeworkDates.explainMarked(evidence, zone, markers);
        if (entry.kind() == Intake.Kind.OTHER && entry.due() == null
                && marked.date() == null && marked.proofs().isEmpty() && rules.hasApplicationDeadlineMarkers()) {
            return HomeworkDates.explainApplicationMarked(applicationDeadlineEvidence(originals), zone, rules, entry.kind());
        }
        return learnedSignup && marked.proofs().isEmpty() ? HomeworkTiming.signupDeadline(evidence, zone, learned.timing()) : marked;
    }

    private static boolean fitsStoredDay(Entry entry, long deadline, ZoneId zone) {
        return entry.general().deadlineDay() == null
                || entry.general().deadlineDay().equals(Instant.ofEpochMilli(deadline).atZone(zone).toLocalDate());
    }

    private List<HomeworkDates.ApplicationEvidence> applicationDeadlineEvidence(List<Evidence> originals) {
        var evidence = new ArrayList<HomeworkDates.ApplicationEvidence>();
        Set<String> legacyApps = null;
        for (var source : originals) {
            if (source.source() != Intake.Source.APP || source.web()) continue;
            var boundApps = Set.<String>of();
            if (source.provenance() == null || source.provenance().isEmpty()) {
                if (legacyApps == null) legacyApps = preferences.appNotices().keySet();
                boundApps = legacyApps;
            }
            var original = new HomeworkDates.Evidence(source.body(), source.timestamp(), ItemRules.Source.APP, "", source.key());
            for (var key : agendaReceipts(source, boundApps).keySet()) {
                evidence.add(new HomeworkDates.ApplicationEvidence(key, original));
            }
        }
        return evidence;
    }

    AppDeadlineLearning.Suggestion suggestApplicationDeadline(AppDeadlineRequest request, long now) {
        if (!request.available(preferences.appNotices().get(request.identity()))) return null;
        var zone = ZoneId.systemDefault();
        long since = AppDeadlineLearning.since(now, zone);
        var examples = new ArrayList<AppDeadlineLearning.Example>();
        var knownApps = Set.of(request.identity());
        try (var cursor = getReadableDatabase().rawQuery("""
                SELECT v.entry_id, v.context, v.body, v.timestamp, v.link, v.fingerprint, v.provenance
                FROM evidence v JOIN entries e ON e.id = v.entry_id
                WHERE v.source = 'APP' AND v.timestamp >= ? AND e.kind = 'OTHER' AND e.demo = 0
                """, new String[]{Long.toString(since)})) {
            while (cursor.moveToNext()) {
                var evidence = new Evidence(Intake.Source.APP, cursor.getString(1), cursor.getString(2), cursor.getLong(3),
                        cursor.getString(4), false, cursor.getString(5), cursor.getString(6));
                if (!agendaReceipts(evidence, knownApps).containsKey(request.application().key())) continue;
                var original = new HomeworkDates.Evidence(evidence.body(), evidence.timestamp(), ItemRules.Source.APP, "", evidence.key());
                var receipt = new HomeworkDates.ApplicationEvidence(request.application().key(), original);
                examples.add(new AppDeadlineLearning.Example(Long.toString(cursor.getLong(0)), receipt));
            }
        }
        return AppDeadlineLearning.suggest(request.application(), request.topic(), examples, now, zone);
    }

    DeadlineBasis deadlineBasis(Entry entry, ItemRules rules, CourseRoster roster) {
        var originals = evidence(entry.id());
        return DeadlineBasis.explain(entry.correctedDeadline(), entry.due(), ZoneId.systemDefault(),
                originals.isEmpty() && syncReference(getReadableDatabase(), entry.id()) != null,
                () -> observedDeadline(entry, rules, roster, () -> originals));
    }

    private static List<HomeworkDates.Evidence> deadlineEvidence(List<Evidence> originals) {
        return originals.stream().map(source -> {
            var platform = source.web() ? ItemRules.Source.WEB : ItemRules.Source.valueOf(source.source().name());
            return new HomeworkDates.Evidence(source.body(), source.timestamp(), platform,
                    HomeworkTiming.verifiedGroup(platform, source.provenance(), source.timestamp(), source.context()), source.key());
        })
                .collect(java.util.stream.Collectors.toList());
    }

    private static void applyHomeworkRevision(SQLiteDatabase database, long id, HomeworkDates.RevisionDecision decision, boolean amended) {
        var values = new ContentValues();
        values.put("due", decision.exactTime());
        values.put("attention", decision.conflict() ? 1 : 0);
        if (decision.revised() || amended) values.put("changed", 1);
        database.update("entries", values, "id = ?", new String[]{Long.toString(id)});
    }

    private HomeworkDates.Date sourceDeadline(Entry entry, ItemRules rules, CourseRoster roster) {
        return DeadlineBasis.source(entry.due(), ZoneId.systemDefault(), () -> recoveredDeadline(entry, rules, roster));
    }

    private HomeworkDates.Date effectiveDeadline(Entry entry, ItemRules rules, CourseRoster roster) {
        return DeadlineBasis.effective(entry.correctedDeadline(), () -> sourceDeadline(entry, rules, roster));
    }

    private Long exactDeadline(Entry entry, ItemRules rules, CourseRoster roster) {
        return HomeworkDates.exactTime(null, effectiveDeadline(entry, rules, roster));
    }

    AgendaReminder.Target reminderTarget(AgendaSelection.Ref ref, long now) {
        var rules = new Preferences(context).itemRules();
        return reminderTarget(getReadableDatabase(), ref, now, rules, rules.rules().isEmpty() ? null : CourseChatGroups.roster(context));
    }

    private AgendaReminder.Target reminderTarget(SQLiteDatabase database, AgendaSelection.Ref ref, long now, ItemRules rules, CourseRoster roster) {
        var entry = rememberedEntry(database, ref);
        if (entry == null || entry.done() || entry.demo() || entry.attention() && entry.correctedDeadline() == null || entry.general().allDay() != null
                || entry.general().status().sourceClosed()) return null;
        Long deadline = exactDeadline(entry, rules, roster);
        return deadline == null || deadline <= now ? null : new AgendaReminder.Target(ref.at(entry.id()), deadline, entry.reminderOverride(), entry.title(), entry.kind());
    }

    AgendaStatus.Target statusTarget(AgendaSelection.Ref ref) {
        return statusTarget(getReadableDatabase(), ref);
    }

    private AgendaStatus.Target statusTarget(SQLiteDatabase database, AgendaSelection.Ref ref) {
        var entry = rememberedEntry(database, ref);
        if (entry == null || entry.submitted() || entry.general().status().sourceClosed()) return null;
        var corrected = entry.correctedDeadline();
        return new AgendaStatus.Target(ref.at(entry.id()), entry.kind(), entry.title(), entry.done(), entry.completedAt(), entry.updated(),
                corrected == null ? entry.due() : corrected.exactTime(), entry.demo());
    }

    private Entry rememberedEntry(SQLiteDatabase database, AgendaSelection.Ref ref) {
        String id = Long.toString(ref.id());
        try (var row = database.rawQuery("SELECT " + ENTRY_COLUMNS + " FROM entries WHERE id = (" + """
                SELECT proof.entry_id FROM evidence AS proof WHERE proof.fingerprint = ? AND (
                    proof.entry_id = ? OR EXISTS (
                        SELECT 1 FROM item_merges AS merged WHERE merged.old_id = ? AND merged.fingerprint = proof.fingerprint
                    )
                ))
                """, new String[]{ref.evidenceKey(), id, id})) {
            if (row.moveToFirst()) return entry(row);
        }
        String syncKey = syncReference(database, ref.id());
        if (syncKey != null && syncKey.equals(ref.evidenceKey())) return find(database, "id", id);
        try (var row = database.rawQuery("SELECT " + ENTRY_COLUMNS + " FROM entries WHERE id = ("
                + "SELECT entry_id FROM sync_action_refs WHERE old_id = ? AND fingerprint = ?)",
                new String[]{id, ref.evidenceKey()})) {
            return row.moveToFirst() ? entry(row) : null;
        }
    }

    DeadlineEdit.Target deadlineTarget(long id) {
        var ref = itemRef(id);
        return ref == null ? null : deadlineTarget(ref);
    }

    AgendaSelection.Ref itemRef(long id) {
        var database = getReadableDatabase();
        try (var evidence = database.rawQuery(
                "SELECT fingerprint FROM evidence WHERE entry_id = ? ORDER BY timestamp DESC, id DESC LIMIT 1",
                new String[]{Long.toString(id)})) {
            if (evidence.moveToFirst()) return new AgendaSelection.Ref(id, evidence.getString(0));
        }
        String syncKey = syncReference(database, id);
        return syncKey == null ? null : new AgendaSelection.Ref(id, syncKey);
    }

    private static String syncReference(SQLiteDatabase database, long id) {
        try (var rows = database.rawQuery("SELECT item_key FROM entries WHERE id = ? AND item_key LIKE 'live:sync:%'",
                new String[]{Long.toString(id)})) {
            return rows.moveToFirst() ? digest(rows.getString(0)) : null;
        }
    }

    Entry rememberedEntry(AgendaSelection.Ref ref) { return rememberedEntry(getReadableDatabase(), ref); }

    DeadlineEdit.Target deadlineTarget(AgendaSelection.Ref ref) {
        var rules = new Preferences(context).itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        return deadlineTarget(getReadableDatabase(), ref, rules, roster);
    }

    AgendaReference.Choices<DeadlineEdit.Target> deadlineTargets(DeadlineFollowUp request, Preferences preferences, long now) {
        return deadlineTargets(request, null, preferences, now);
    }

    AgendaReference.Choices<DeadlineEdit.Target> deadlineTargets(DeadlineFollowUp request, AgendaSelection.Ref scope, Preferences preferences, long now) {
        var rules = preferences.itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        var database = getReadableDatabase();
        return request.resolve(scope, preferences.recentlyOpened(), preferences.agendaSelection(), now,
                ref -> deadlineTarget(database, ref, rules, roster));
    }

    AgendaReference.Choices<AgendaReference.Item> itemTargets(AgendaItemAction action, Preferences preferences, long now) {
        return itemTargets(action, null, preferences, now);
    }

    AgendaReference.Choices<AgendaReference.Item> itemTargets(AgendaItemAction action, AgendaSelection.Ref scope, Preferences preferences, long now) {
        var rules = preferences.itemRules();
        var roster = action.type() == AgendaItemAction.Type.REMINDER && !rules.rules().isEmpty() ? CourseChatGroups.roster(context) : null;
        var database = getReadableDatabase();
        return action.resolve(scope, preferences.recentlyOpened(), preferences.agendaSelection(), now,
                ref -> reminderTarget(database, ref, now, rules, roster), ref -> statusTarget(database, ref));
    }

    AgendaReference.Choices<AgendaItemQuery.Target> questionTargets(AgendaItemQuery question, Preferences preferences, long now) {
        var database = getReadableDatabase();
        var zone = ZoneId.systemDefault();
        var rules = preferences.itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        return question.resolve(preferences.recentlyOpened(), preferences.agendaSelection(), now, ref -> {
            var item = rememberedEntry(database, ref);
            if (item == null) return null;
            boolean closed = item.general().status().sourceClosed();
            var time = closed ? null : effectiveDeadline(item, rules, roster);
            var point = AgendaItemQuery.point(time, closed ? null : item.general().allDay(), item.updated(), zone);
            return new AgendaItemQuery.Target(ref.at(item.id()), item.title(), item.kind(), point);
        });
    }

    DuplicateReview.Results duplicateReview(AgendaSelection.Ref ref, long now) {
        var item = rememberedEntry(ref);
        if (item == null || item.demo()) return null;
        var zone = ZoneId.systemDefault();
        String since = Long.toString(DuplicateReview.cutoff(item.kind(), now, zone));
        var rules = preferences.itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        String id = Long.toString(item.id());
        var recent = query("id <> ? AND kind = ? AND demo = 0 AND (updated >= ? OR due >= ?) "
                        + "AND EXISTS (SELECT 1 FROM evidence WHERE entry_id = entries.id) "
                        + "AND NOT EXISTS (SELECT 1 FROM duplicate_separations "
                        + "WHERE first_id = MIN(CAST(? AS INTEGER), entries.id) AND other_id = MAX(CAST(? AS INTEGER), entries.id))",
                new String[]{id, item.kind().name(), since, since, id, id},
                "updated DESC, id ASC LIMIT " + (DuplicateReview.SEARCH_LIMIT + 1));
        var candidates = recent.stream().limit(DuplicateReview.SEARCH_LIMIT)
                .map(other -> duplicateItem(other, null, rules, roster)).filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toList());
        var first = duplicateItem(item, ref, rules, roster);
        return first == null || !item.equals(rememberedEntry(ref)) ? null : DuplicateReview.find(first, candidates, recent.size() > DuplicateReview.SEARCH_LIMIT,
                preferences.homeworkPatterns(), zone);
    }

    DuplicateReview.Comparison compareDuplicates(AgendaSelection.Ref first, AgendaSelection.Ref other, long now) {
        var a = rememberedEntry(first);
        var b = rememberedEntry(other);
        if (a == null || b == null || a.demo() || b.demo()) return null;
        var rules = preferences.itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        var left = duplicateItem(a, first, rules, roster);
        var right = duplicateItem(b, other, rules, roster);
        if (left == null || right == null || !a.equals(rememberedEntry(first)) || !b.equals(rememberedEntry(other))) return null;
        return DuplicateReview.compare(left, right, preferences.homeworkPatterns(), ZoneId.systemDefault());
    }

    private DuplicateReview.Item duplicateItem(Entry item, AgendaSelection.Ref ref, ItemRules rules, CourseRoster roster) {
        var evidence = evidence(item.id());
        if (ref == null) {
            if (evidence.isEmpty()) return null;
            ref = new AgendaSelection.Ref(item.id(), evidence.get(0).key());
        }
        var originals = new ArrayList<DuplicateReview.Original>();
        var sources = EnumSet.noneOf(ItemRules.Source.class);
        for (var source : evidence) {
            var platform = source.web() ? ItemRules.Source.WEB : ItemRules.Source.valueOf(source.source().name());
            sources.add(platform);
            originals.add(new DuplicateReview.Original(platform, source.context(), source.body(), source.link(), source.timestamp(), source.provenance(),
                    item.kind() == Intake.Kind.HOMEWORK && source.source() == Intake.Source.CHAOXING && courseOriginal(source.body()),
                    source.web() && NoticeCopies.verifiedPage(item.general(), source.context(), source.link())));
        }
        var date = DeadlineBasis.source(item.due(), ZoneId.systemDefault(),
                () -> observedDeadline(item, rules, roster, () -> evidence).date());
        var correction = item.correctedDeadline();
        var target = new DuplicateReview.Target(ref.at(item.id()), item.title(), item.kind(), correction == null ? date : correction, sources);
        return new DuplicateReview.Item(target, item.updated(), generalItem(item), date, correction, item.submitted(), item.reminderOverride(), originals);
    }

    DuplicateReview.Target duplicateTarget(AgendaSelection.Ref ref) {
        var item = rememberedEntry(ref);
        return item == null || item.demo() ? null : new DuplicateReview.Target(ref.at(item.id()), item.title(), item.kind(), null, Set.of());
    }

    DuplicateResolution.Preview duplicatePreview(AgendaSelection.Ref first, AgendaSelection.Ref other) {
        var database = getReadableDatabase();
        var a = rememberedEntry(database, first);
        var b = rememberedEntry(database, other);
        if (a == null || b == null || a.demo() || b.demo()) return null;
        var rules = preferences.itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        var left = duplicateItem(a, first, rules, roster);
        var right = duplicateItem(b, other, rules, roster);
        if (left == null || right == null || !a.equals(rememberedEntry(database, first)) || !b.equals(rememberedEntry(database, other))) return null;
        return DuplicateResolution.preview(DuplicateReview.compare(left, right, preferences.homeworkPatterns(), ZoneId.systemDefault()),
                left, right, a.localDeadline(), b.localDeadline(), keptApart(database, a.id(), b.id()));
    }

    private static boolean keptApart(SQLiteDatabase database, long first, long other) {
        var pair = DuplicateResolution.Pair.of(first, other);
        try (var statement = database.compileStatement("SELECT COUNT(*) FROM duplicate_separations WHERE first_id = ? AND other_id = ?")) {
            statement.bindLong(1, pair.first());
            statement.bindLong(2, pair.other());
            return statement.simpleQueryForLong() > 0;
        }
    }

    boolean keepDuplicates(DuplicateResolution.Preview shown) {
        var database = getWritableDatabase();
        database.beginTransaction();
        try {
            var current = duplicatePreview(shown.match().first().ref(), shown.match().other().ref());
            if (!shown.equals(current) || current.same()) return false;
            var pair = DuplicateResolution.Pair.of(current.match().first().ref().id(), current.match().other().ref().id());
            database.execSQL("INSERT OR IGNORE INTO duplicate_separations(first_id, other_id) VALUES (?, ?)",
                    new Object[]{pair.first(), pair.other()});
            database.setTransactionSuccessful();
            return true;
        } finally { database.endTransaction(); }
    }

    AgendaSelection.Ref mergeDuplicates(DuplicateResolution.Preview shown, int preference, long now) {
        var database = getWritableDatabase();
        long removed, survivor;
        boolean dismissSurvivor;
        database.beginTransaction();
        try {
            var current = duplicatePreview(shown.match().first().ref(), shown.match().other().ref());
            if (!shown.equals(current) || !current.canMerge() || current.choose() && preference == 0) return null;
            var decision = DuplicateResolution.merge(current, preference, now);
            var first = current.match().first();
            var other = current.match().other();
            var keep = rememberedEntry(database, (decision.firstAuthority() ? first : other).ref());
            var loose = rememberedEntry(database, (decision.firstAuthority() ? other : first).ref());
            var rules = preferences.itemRules();
            var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
            Long priorDeadline = exactDeadline(keep, rules, roster);
            removed = loose.id();
            survivor = keep.id();
            var work = workDetail(keep);
            var remaining = workDetail(loose);
            var selected = decision.item();
            var values = new ContentValues();
            values.put("due", selected.due());
            values.put("link", selected.link());
            values.put("action_key", GeneralItems.linkKey(selected.link()));
            values.put("general_state", selected.state().encode());
            values.put("done", selected.done() ? 1 : 0);
            values.put("attention", selected.attention() ? 1 : 0);
            values.put("completed_at", selected.completedAt());
            values.put("submitted", decision.submitted() ? 1 : 0);
            values.put("local_deadline", decision.correction() == null ? null : decision.correction().encode());
            values.put("reminder_override", decision.reminder());
            values.put("changed", keep.changed() || loose.changed() ? 1 : 0);
            values.put("updated", Math.max(keep.updated(), loose.updated()));
            database.update("entries", values, "id = ?", new String[]{Long.toString(survivor)});
            var key = CourseLinks.assignmentKey(selected.link());
            if (key != null && (work != null || remaining != null)) {
                if (work != null && CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(keep.link())) != 2) work = work.withoutDeadline();
                if (remaining != null && CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(loose.link())) != 2) remaining = remaining.withoutDeadline();
                var detail = work == null ? remaining : work.fillFrom(remaining);
                writeWorkDetail(database, survivor, key, detail);
            }
            rememberSyncAction(database, removed, syncReference(database, removed), survivor);
            database.execSQL("UPDATE sync_action_refs SET entry_id = ? WHERE entry_id = ?", new Object[]{survivor, removed});
            database.execSQL("""
                    INSERT OR IGNORE INTO sync_receipts(entry_id, source, received_at)
                    SELECT ?, source, received_at FROM sync_receipts WHERE entry_id = ?
                    """, new Object[]{survivor, removed});
            database.execSQL("""
                    UPDATE sync_receipts SET received_at = MIN(received_at, COALESCE((SELECT other.received_at
                    FROM sync_receipts AS other WHERE other.entry_id = ? AND other.source = sync_receipts.source), received_at))
                    WHERE entry_id = ?
                    """, new Object[]{removed, survivor});
            absorbEvidence(database, removed, survivor);
            Long effective = exactDeadline(find(database, "id", Long.toString(survivor)), rules, roster);
            var receipt = new ContentValues();
            receipt.put("remind_sent_due", DuplicateResolution.reminderReceipt(effective, keep.reminderSentFor(), loose.reminderSentFor()));
            database.update("entries", receipt, "id = ?", new String[]{Long.toString(survivor)});
            dismissSurvivor = selected.done() || !Objects.equals(effective, priorDeadline);
            database.setTransactionSuccessful();
        } finally { database.endTransaction(); }
        Reminders.dismiss(context, removed);
        if (dismissSurvivor) Reminders.dismiss(context, survivor);
        Reminders.deadlineEvidenceChanged(context);
        changed();
        return itemRef(survivor);
    }

    AgendaItemQuery.Facts answer(AgendaItemQuery question, AgendaSelection.Ref ref, Preferences preferences) {
        var item = rememberedEntry(ref);
        if (item == null) return null;
        var correction = item.correctedDeadline();
        HomeworkDates.Date time = correction;
        DeadlineBasis basis = null;
        if (!item.general().status().sourceClosed() && (question.asksTimeBasis() || time == null && question.asks(AgendaItemQuery.Field.TIME))) {
            var rules = preferences.itemRules();
            var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
            if (question.asksTimeBasis()) {
                basis = deadlineBasis(item, rules, roster);
                time = basis.date();
            } else time = sourceDeadline(item, rules, roster);
        }
        var origins = question.asks(AgendaItemQuery.Field.ORIGIN) ? evidence(item.id()).stream()
                .map(source -> new AgendaItemQuery.Origin(source.web() ? ItemRules.Source.WEB
                        : ItemRules.Source.valueOf(source.source().name()), source.context())).collect(java.util.stream.Collectors.toList())
                : List.<AgendaItemQuery.Origin>of();
        var work = question.asksWork() && item.kind() == Intake.Kind.HOMEWORK ? workDetail(item) : null;
        var contents = work == null ? WorkBrief.EMPTY : new WorkBrief(work.overview(), work.prompts(), work.attachments());
        var change = question.asks(AgendaItemQuery.Field.CHANGE) ? AgendaActivity.answer(ref.activity(),
                readAgendaActivity(item.id()).getOrDefault(item.id(), List.of())) : null;
        if (!item.equals(rememberedEntry(ref))) return null;
        return new AgendaItemQuery.Facts(ref.at(item.id()), item.title(), item.kind(), time, item.general().allDay(), correction != null,
                item.due() == null && time != null, item.attention(), item.done(), item.submitted(), item.general().status(), item.link(), origins,
                contents, change, basis);
    }

    List<SubmissionQuestion.Match> submissionMatches(SubmissionQuestion question, long now) {
        var roster = CourseChatGroups.roster(context);
        long cutoff = CourseReview.cutoff(now, ZoneId.systemDefault());
        String recent = Long.toString(cutoff);
        var candidates = new ArrayList<SubmissionQuestion.Target>();
        for (var item : query("kind='HOMEWORK' AND demo=0 AND (updated>=? OR due>=?)", new String[]{recent, recent}, "updated DESC, id DESC")) {
            var ref = itemRef(item.id());
            if (ref == null) continue;
            var sources = evidence(item.id());
            var originals = sources.stream().map(source -> new HomeworkMatch.Original(source.context(), source.body(), source.link(),
                    source.source() == Intake.Source.CHAOXING && courseOriginal(source.body()), false, source.web()))
                    .collect(Collectors.toList());
            String course = itemFacts(item, roster, null, sources).course();
            candidates.add(SubmissionQuestion.Target.of(ref, item.title(), course, item.due(), item.updated(), item.link(), originals));
        }
        return question.resolve(candidates, cutoff);
    }

    private DeadlineEdit.Target deadlineTarget(SQLiteDatabase database, AgendaSelection.Ref ref, ItemRules rules, CourseRoster roster) {
        var entry = rememberedEntry(database, ref);
        if (entry == null || entry.done() || entry.submitted() || !DeadlineEdit.eligible(entry.kind(), entry.general())) return null;
        return new DeadlineEdit.Target(ref.at(entry.id()), entry.title(), entry.kind(), sourceDeadline(entry, rules, roster), entry.localDeadline());
    }

    boolean applyDeadline(DeadlineEdit.Target target, DeadlineEdit edit) {
        var rules = new Preferences(context).itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            if (!target.equals(deadlineTarget(database, target.ref(), rules, roster))) return false;
            var local = edit.confirm(target.previous(), System.currentTimeMillis());
            if (Objects.equals(local, target.previous())) return true;
            var values = new ContentValues();
            values.put("local_deadline", local.encode());
            if (database.update("entries", values, "id = ?", new String[]{Long.toString(target.ref().id())}) != 1) return false;
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        var next = edit.date() == null ? target.source() : edit.date();
        if (!Objects.equals(HomeworkDates.exactTime(null, target.current()), HomeworkDates.exactTime(null, next))) {
            Reminders.dismiss(context, target.ref().id());
        }
        changed();
        Reminders.schedule(context);
        return true;
    }

    boolean applyReminder(List<AgendaReminder.Target> targets, AgendaReminder edit) {
        if (targets.isEmpty()) return false;
        long now = System.currentTimeMillis();
        try { reconcileReminderPlanChange(now); }
        catch (IOException unavailable) { return false; }
        var settings = preferences.reminderSettings();
        var rules = settings.rules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            if (!ActionGuard.stillCurrent(targets, edit::applies, target -> reminderTarget(database, target.ref(), now, rules, roster))) return false;
            // Seed only legacy deadline-only receipts when the effective lead plan changes.

            var progress = ReminderProgress.read(context.getFilesDir().toPath(), now);
            boolean seeded = false;
            for (var target : targets) {
                var entry = rememberedEntry(database, target.ref());
                if (entry == null) return false;
                seeded |= progress.seedChangedPlan(entry.id(), target.due(), entry.reminderSentFor(),
                        reminderLeads(entry, settings, roster, target.due()),
                        reminderLeads(entry, settings, roster, target.due(), edit.minutes()), now);
            }
            if (seeded) progress.save(now);
            var values = new ContentValues();
            if (edit.minutes() == null) values.putNull("reminder_override");
            else values.put("reminder_override", edit.minutes());
            for (var target : targets) database.update("entries", values, "id = ?", new String[]{Long.toString(target.ref().id())});
            database.setTransactionSuccessful();
        } catch (IOException unavailable) {
            return false;
        } finally {
            database.endTransaction();
        }
        changed();
        Reminders.schedule(context);
        return true;
    }

    boolean applyStatus(List<AgendaStatus.Target> targets, AgendaStatus edit) {
        if (targets.isEmpty()) return false;
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            if (!ActionGuard.stillCurrent(targets, edit::applies, target -> statusTarget(database, target.ref()))) return false;
            var values = manualStatus(edit.done());
            long restoredAt = System.currentTimeMillis();
            for (var target : targets) {
                long id = target.ref().id();
                database.update("entries", values, "id = ?", new String[]{Long.toString(id)});
                if (!edit.done()) recordManualReopen(database, id, restoredAt);
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        if (edit.done()) for (var target : targets) Reminders.dismiss(context, target.ref().id());
        changed();
        Reminders.schedule(context);
        return true;
    }

    boolean markReminded(TimedReminder reminder, Preferences.ReminderSettings settings, CourseRoster roster) throws IOException {

        var database = getWritableDatabase();
        database.beginTransaction();
        try {
            long now = System.currentTimeMillis();
            String id = Long.toString(reminder.entry().id());
            var progress = ReminderProgress.read(context.getFilesDir().toPath(), now);
            var current = pendingReminder(find(database, "id", id), now, settings, roster, progress);
            if (current == null || current.deadline() != reminder.deadline() || current.at() != reminder.at()
                    || current.at() > now || current.repeated() != reminder.repeated()) return false;
            if (!current.repeated()) {
                var values = new ContentValues();
                values.put("remind_sent_due", current.deadline());
                if (database.update("entries", values, "id = ?", new String[]{id}) != 1) return false;
            }
            if (current.repeated()) progress.record(current.entry().id(), current.deadline(), current.at());
            else progress.recordSingle(current.entry().id(), current.deadline(), current.at());
            progress.save(now);
            database.setTransactionSuccessful();
            return true;
        } finally {
            database.endTransaction();
        }
    }

    void setDone(long id, boolean done) {
        var database = getWritableDatabase();
        int updated;
        database.beginTransaction();
        try {
            updated = database.update("entries", manualStatus(done),
                    "id = ? AND done <> ? AND submitted = 0 AND (general_state IS NULL OR (general_state NOT LIKE ? AND general_state NOT LIKE ?))",
                    new String[]{Long.toString(id), done ? "1" : "0", "%\tCANCELLED", "%\tSOURCE_MISSING"});
            if (updated > 0 && !done) recordManualReopen(database, id, System.currentTimeMillis());
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        if (updated == 0) return;
        if (done) Reminders.dismiss(context, id);
        changed();
        Reminders.schedule(context);
    }

    private void recordManualReopen(SQLiteDatabase database, long id, long restoredAt) {
        var item = find(database, "id", Long.toString(id));
        if (item == null || item.demo()) return;
        if (item.kind() == Intake.Kind.HOMEWORK && item.link() == null && evidence(database, id).stream().anyMatch(InboxStore::compoundChat)) {
            recordActivity(database, id, new AgendaActivity(AgendaActivity.Type.REOPENED, ItemRules.Source.IMPORT, restoredAt), false);
            return;
        }
        if (item.kind() != Intake.Kind.OTHER) return;
        String identity = ApprovalReceipts.identityForLink(item.link());
        if (identity != null && evidence(database, id).stream().anyMatch(original -> original.source() == Intake.Source.APP
                && identity.equals(ApprovalReceipts.identityForLink(original.link())))) {
            recordActivity(database, id, new AgendaActivity(AgendaActivity.Type.MANUAL_REOPENED_APPROVAL, ItemRules.Source.APP, restoredAt));
        }
    }

    private static ContentValues manualStatus(boolean done) {
        ContentValues values = new ContentValues();
        values.put("done", done ? 1 : 0);
        if (done) values.put("completed_at", System.currentTimeMillis());
        else values.putNull("completed_at");
        return values;
    }

    WorkDetail workDetail(Entry entry) {
        String key = CourseLinks.assignmentKey(entry.link());
        return key == null ? null : workDetail(getReadableDatabase(), entry.id(), key);
    }

    private static WorkDetail workDetail(SQLiteDatabase database, long id, String key) {
        try (var row = database.rawQuery("SELECT overview,prompts,attachments,assignment_key,deadline FROM work_details WHERE entry_id = ?",
                new String[]{Long.toString(id)})) {
            if (!row.moveToFirst()) return null;
            int match = CourseLinks.assignmentMatch(key, row.getString(3));
            return match == 0 ? null : new WorkDetail(row.getString(0), row.getString(1), row.getString(2),
                    match == 2 && !row.isNull(4) ? row.getLong(4) : null);
        }
    }

    void saveWorkDetail(String key, WorkBrief brief, Long deadline) {
        saveWorkDetail(key, brief, deadline, null, false);
    }

    CoursePreviews.Priority workPreviewPriority(long id, String key, ItemRules rules, CourseRoster roster) {
        var entry = find(id);
        if (entry == null || entry.done() || entry.demo() || entry.submitted() || entry.kind() != Intake.Kind.HOMEWORK
                || entry.general().status().sourceClosed() || key == null || !key.equals(CourseLinks.assignmentKey(entry.link()))) return null;
        var current = workDetail(entry);
        boolean canFillDeadline = (current == null || current.deadline() == null) && entry.due() == null
                && entry.correctedDeadline() == null && !entry.general().status().awaitingDeadline();
        if (canFillDeadline && CourseDeadlineReview.reason(sourceDeadline(entry, rules, roster), entry.attention()) != null) {
            return CoursePreviews.Priority.DEADLINE;
        }
        return canFillDeadline || current == null || !CoursePreviews.available(current.brief(), entry.title()) ? CoursePreviews.Priority.DETAILS : null;
    }

    void saveWorkPreview(long id, String key, WorkBrief brief, Long deadline) {
        saveWorkDetail(key, brief, deadline, id, false);
    }

    void saveAssignmentContent(long id, String key, WorkBrief brief, Long deadline) {
        saveWorkDetail(key, brief, deadline, id, true);
    }

    private void saveWorkDetail(String key, WorkBrief brief, Long deadline, Long onlyId, boolean selectedContent) {
        String summary = trim(brief.overview(), 3000);
        String questions = trim(brief.prompts(), 18_000);
        String files = trim(brief.attachments(), WorkAttachments.LIMIT);
        if (deadline == null && summary.isEmpty() && questions.isEmpty() && files.isEmpty()) return;
        var database = getWritableDatabase();
        var zone = ZoneId.systemDefault();
        long now = System.currentTimeMillis();
        var dismissed = new ArrayList<Long>();
        boolean updated = false;
        database.beginTransaction();
        try {
            var entries = onlyId == null ? query("kind = 'HOMEWORK' AND demo = 0 AND link IS NOT NULL", null, "id")
                    : query("id = ? AND kind = 'HOMEWORK' AND demo = 0 AND link IS NOT NULL"
                            + (selectedContent ? "" : " AND done = 0 AND submitted = 0"),
                            new String[]{onlyId.toString()}, "id");
            for (var entry : entries) {
                String entryKey = CourseLinks.assignmentKey(entry.link());
                int match = CourseLinks.assignmentMatch(key, entryKey);
                if (match == 0 || deadline != null && match != 2
                        || onlyId != null && (!key.equals(entryKey) || entry.general().status().sourceClosed())) continue;
                if (compoundOnlyAssignment(database, entry)) continue;
                var old = workDetail(database, entry.id(), entryKey);
                Long incomingDeadline = onlyId != null && old != null && old.deadline() != null ? null : deadline;
                var incoming = new WorkDetail(summary, questions, files, incomingDeadline);
                boolean cachedBrief = onlyId != null && old != null && (selectedContent
                        ? old.brief().hasAssignmentContent(entry.title()) : CoursePreviews.available(old.brief(), entry.title()));
                boolean hasContent = selectedContent ? incoming.brief().hasAssignmentContent(entry.title())
                        : CoursePreviews.available(incoming.brief(), entry.title());
                boolean updatedFiles = !files.isBlank() && (old == null
                        || !WorkAttachments.prefer(old.attachments(), files).equals(old.attachments()));
                if (onlyId != null && incomingDeadline == null && (cachedBrief || !hasContent) && !updatedFiles) continue;
                var detail = cachedBrief ? new WorkDetail(old.overview(), old.prompts(), old.attachments(), incomingDeadline).fillFrom(incoming)
                        : incoming.fillFrom(old);
                boolean detailChanged = !detail.equals(old);
                if (detailChanged) {
                    writeWorkDetail(database, entry.id(), entryKey, detail);
                    updated = true;
                }
                if (incomingDeadline != null && entry.due() == null) {
                    if (!fitsStoredDay(entry, incomingDeadline, zone)) continue;
                    Long due = HomeworkDates.courseDetailTime(deadlineEvidence(evidence(database, entry.id())), incomingDeadline, zone);
                    if (due == null) continue;
                    if (entry.attention()) {
                        var values = new ContentValues();
                        values.put("attention", 0);
                        database.update("entries", values, "id = ?", new String[]{Long.toString(entry.id())});
                        updated = true;
                    }
                    if (detailChanged && entry.correctedDeadline() == null && entry.reminderSentFor() != null && !due.equals(entry.reminderSentFor())) {
                        dismissed.add(entry.id());
                    }
                } else if (detail.deadline() == null) {
                    Long due = HomeworkDates.detailTime(summary, now, zone);
                    if (due == null || due.equals(entry.due()) && !entry.attention()
                            || HomeworkDates.revisionDecision(deadlineEvidence(evidence(database, entry.id())), zone) != null) continue;
                    var values = new ContentValues();
                    values.put("due", due);
                    values.put("attention", 0);
                    database.update("entries", values, "id = ?", new String[]{Long.toString(entry.id())});
                    updated = true;
                }
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        for (long id : dismissed) Reminders.dismissDeadline(context, id);
        if (updated) {
            changed();
            if (deadline == null) Reminders.schedule(context);
            else Reminders.deadlineEvidenceChanged(context);
        }
    }

    private static void writeWorkDetail(SQLiteDatabase database, long id, String key, WorkDetail detail) {
        var values = new ContentValues();
        values.put("entry_id", id);
        values.put("assignment_key", key);
        values.put("overview", detail.overview());
        values.put("prompts", detail.prompts());
        values.put("attachments", detail.attachments());
        values.put("deadline", detail.deadline());
        database.replaceOrThrow("work_details", null, values);
    }

    Set<String> reviewCourses(CourseLinks.Provider provider, long now) {
        return recentCourseTargets(provider, now, false);
    }

    void recordCourseChecks(CourseLinks.Provider provider, List<CourseBackfill.Work> rows, long now) throws IOException {
        if (rows.isEmpty()) return;
        var zone = ZoneId.systemDefault();
        var database = getReadableDatabase();
        var matched = courseEntries(provider, now, Set.of()).stream().filter(entry -> {
            String key = CourseLinks.assignmentKey(entry.link());
            var observed = CourseChecks.rowReceipt(provider, key, rows);
            return observed != null && (!observed.reopens() || !entry.submitted()) && !compoundOnlyAssignment(database, entry);
        }).collect(Collectors.toList());
        retainPriorCourseSubmissions(provider, matched, now);
        var assignments = new HashSet<String>();
        for (var entry : matched) assignments.add(CourseLinks.assignmentKey(entry.link()));
        if (CourseChecks.record(context.getFilesDir().toPath(), provider, assignments, rows, now, zone)) changed();
    }

    boolean saveAssignmentReceipt(CourseLinks.Provider provider, String key, CourseChecks.Receipt receipt) throws IOException {
        return saveAssignmentReceipt(provider, key, receipt, 0);
    }

    boolean saveAssignmentReceipt(CourseLinks.Provider provider, String key, CourseChecks.Receipt receipt, long itemId) throws IOException {
        long now = System.currentTimeMillis();
        var entries = receiptEntries(provider, key, receipt.reopens(), now);
        if (itemId > 0) entries = entries.stream().filter(entry -> entry.id() == itemId).collect(Collectors.toList());
        var dismissed = new ArrayList<Long>();
        var database = getWritableDatabase();
        boolean saved = false;
        boolean detached = false;
        retainPriorCourseSubmissions(provider, entries.stream()
                .filter(entry -> entry.submitted() && !compoundOnlyAssignment(database, entry)).collect(Collectors.toList()), now);
        database.beginTransaction();
        try {
            for (var entry : entries) {
                if (detachCompoundAssignment(database, entry)) {
                    if (entry.correctedDeadline() == null) dismissed.add(entry.id());
                    detached = true;
                    continue;
                }
                saved |= applyCourseReceipt(database, entry, provider, key, receipt, now, dismissed);
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        courseReceiptsChanged(dismissed, saved || detached);
        return saved;
    }

    private List<Entry> receiptEntries(CourseLinks.Provider provider, String key, boolean reopens, long now) {
        return courseEntries(provider, now, Set.of()).stream().filter(entry -> {
            int match = CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(entry.link()));
            return reopens ? match == 2 && CourseReview.exactClass(CourseReview.target(provider, entry.link(), entry.updated(), entry.due(), 0))
                    : match > 0;
        }).collect(Collectors.toList());
    }

    boolean saveUnconfirmedAssignment(CourseLinks.Provider provider, String key, long checkedAt) throws IOException {
        long now = System.currentTimeMillis();
        var zone = ZoneId.systemDefault();
        if (!recentCourseTargets(provider, now, true).contains(key)
                || !CourseChecks.recordUnconfirmed(context.getFilesDir().toPath(), provider, key, checkedAt, now, zone)) return false;
        changed();
        return true;
    }

    private Set<String> recentCourseTargets(CourseLinks.Provider provider, long now, boolean assignments) {
        long cutoff = CourseReview.cutoff(now, ZoneId.systemDefault());
        var recent = Long.toString(cutoff);
        var result = new HashSet<String>();
        try (var rows = getReadableDatabase().rawQuery("SELECT link, updated, due FROM entries WHERE kind='HOMEWORK'"
                + " AND demo=0 AND link IS NOT NULL AND (updated>=? OR due>=?)", new String[]{recent, recent})) {
            while (rows.moveToNext()) {
                String course = CourseReview.target(provider, rows.getString(0), rows.getLong(1),
                        rows.isNull(2) ? null : rows.getLong(2), cutoff);
                if (course == null) continue;
                String target = assignments ? CourseLinks.assignmentKey(rows.getString(0)) : course;
                if (target != null) result.add(target);
            }
        }
        return Set.copyOf(result);
    }

    Set<String> reviewChatCourseNotices(Map<String, String> checkedGroups, Intake.Rule rule, long now) {
        if (checkedGroups.isEmpty()) return Set.of();
        var cutoff = Long.toString(CourseReview.cutoff(now, ZoneId.systemDefault()));
        var courses = new HashSet<String>();
        try (var rows = getReadableDatabase().rawQuery("SELECT e.link, v.source, v.context, v.provenance, v.timestamp FROM entries e"
                + " JOIN evidence v ON v.entry_id=e.id WHERE e.kind='HOMEWORK' AND e.demo=0"
                + " AND e.updated>=? AND v.source IN ('QQ','WECHAT') AND v.timestamp>=? AND v.provenance<>''", new String[]{cutoff, cutoff})) {
            while (rows.moveToNext()) {
                if (CourseLinks.assignmentKey(rows.getString(0)) == null
                        && rule.courseGroup(Intake.Source.valueOf(rows.getString(1)), rows.getString(2))) {
                    addVerifiedClasses(courses, checkedGroups, rows.getString(3), rows.getLong(4));
                }
            }
        }
        return Set.copyOf(courses);
    }

    private static void addVerifiedClasses(Set<String> classes, Map<String, String> checkedGroups, String provenance, long time) {
        for (String key : AgendaSource.receipts(provenance, time).keySet()) {
            String target = checkedGroups.get(key);
            if (target != null) classes.add(target);
        }
    }

    void reconcileCourse(CourseSubmission completed, Set<String> reportedCompleted, CourseLinks.Provider provider,
                         Set<String> reviewedCourses, List<CourseBackfill.Work> rows, long now) throws IOException {
        if (completed.isEmpty() && rows.isEmpty()) return;
        var database = getWritableDatabase();
        var dismissed = new ArrayList<Long>();
        boolean updated = false;
        if (!rows.isEmpty()) retainPriorCourseSubmissions(provider, courseEntries(provider, now, reviewedCourses).stream()
                .filter(entry -> entry.submitted() && CourseChecks.reopenReceipt(provider, CourseLinks.assignmentKey(entry.link()), rows) != null
                        && !compoundOnlyAssignment(database, entry))
                .collect(Collectors.toList()), now);
        database.beginTransaction();
        try {
            for (var entry : courseEntries(provider, now, reviewedCourses)) {
                String key = CourseLinks.assignmentKey(entry.link());
                if (entry.submitted() && !completed.reportsCompletion(key, reportedCompleted)) {
                    var receipt = CourseChecks.reopenReceipt(provider, key, rows);
                    if (receipt == null) continue;
                    if (detachCompoundAssignment(database, entry)) {
                        if (entry.correctedDeadline() == null) dismissed.add(entry.id());
                        updated = true;
                    } else updated |= applyCourseReceipt(database, entry, provider, key, receipt, now, dismissed);
                } else if (!entry.submitted() && completed.matches(key)) {
                    if (detachCompoundAssignment(database, entry)) {
                        if (entry.correctedDeadline() == null) dismissed.add(entry.id());
                        updated = true;
                        continue;
                    }
                    var receipt = CourseChecks.rowReceipt(provider, key, rows);
                    if (receipt != null && receipt.status() == CourseChecks.Status.SUBMITTED) {
                        updated |= applyCourseReceipt(database, entry, provider, key, receipt, now, dismissed);
                    } else if (lastCourseActivityAt(database, entry.id(), AgendaActivity.Type.REOPENED) == 0
                            && rows.stream().noneMatch(row -> CourseLinks.assignmentMatch(key, row.key()) > 0)) {
                        // Keep existing completion support for class lists that have an explicit identifier but no usable archive row.
                        updateCourseState(database, entry, true, now, now, dismissed);
                        updated = true;
                    }
                }
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        courseReceiptsChanged(dismissed, updated);
    }

    private List<Entry> courseEntries(CourseLinks.Provider provider, long now, Set<String> reviewedCourses) {
        long cutoff = CourseReview.cutoff(now, ZoneId.systemDefault());
        var recent = Long.toString(cutoff);
        return query("kind = 'HOMEWORK' AND demo = 0 AND link IS NOT NULL AND (updated >= ? OR due >= ?)",
                new String[]{recent, recent}, "id").stream().filter(entry -> {
            String course = CourseReview.target(provider, entry.link(), entry.updated(), entry.due(), cutoff);
            return course != null && (reviewedCourses.isEmpty() || CourseReview.includes(reviewedCourses, course));
        }).collect(Collectors.toList());
    }

    private static boolean compoundChat(Evidence original) {
        return !original.web() && ChatGroups.supports(original.source()) && HomeworkNoticeParts.isCombinedNotice(original.body());
    }

    private static boolean compoundOnlyAssignment(SQLiteDatabase database, Entry entry) {
        String key = CourseLinks.assignmentKey(entry.link());
        if (key == null) return false;
        boolean compound = false;
        for (var original : evidence(database, entry.id())) {
            if (CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(original.link())) != 2) continue;
            if (!compoundChat(original)) return false;
            compound = true;
        }
        return compound;
    }

    private static boolean detachCompoundAssignment(SQLiteDatabase database, Entry entry) {
        if (!compoundOnlyAssignment(database, entry)) return false;
        // The original's URL stays available in evidence. It does not identify the whole item or its cutoff.
        var values = new ContentValues();
        values.putNull("link");
        values.putNull("due");
        String id = Long.toString(entry.id());
        database.update("entries", values, "id = ?", new String[]{id});
        database.execSQL("UPDATE entries SET item_key = NULL WHERE id = ? AND item_key = ?",
                new Object[]{entry.id(), "live:assignment:" + CourseLinks.assignmentKey(entry.link())});
        return true;
    }

    private boolean applyCourseReceipt(SQLiteDatabase database, Entry entry, CourseLinks.Provider provider, String key,
                                       CourseChecks.Receipt receipt, long now, List<Long> dismissed) throws IOException {
        var directory = context.getFilesDir().toPath();
        var zone = ZoneId.systemDefault();
        long previousSubmission = lastCourseActivityAt(database, entry.id(), AgendaActivity.Type.SUBMITTED);
        long previousReopen = lastCourseActivityAt(database, entry.id(), AgendaActivity.Type.REOPENED);
        if (entry.submitted()) {
            var previous = CourseChecks.detail(directory, provider, entry.link(), now, zone, null).receipt();
            if (previous != null && previous.status() == CourseChecks.Status.SUBMITTED) {
                previousSubmission = Math.max(previousSubmission, previous.checkedAt());
            }
            if (previousSubmission <= previousReopen && entry.completedAt() != null) previousSubmission = entry.completedAt();
        }
        boolean reopening = entry.submitted() && receipt.reopens();
        boolean submitting = !entry.submitted() && receipt.status() == CourseChecks.Status.SUBMITTED;
        if (reopening && receipt.checkedAt() <= Math.max(previousSubmission, previousReopen)
                || submitting && receipt.checkedAt() <= previousReopen) return false;
        if (!CourseChecks.recordReceipt(directory, provider, key, receipt, now, zone)) return false;
        if (entry.submitted()) retainCourseSubmission(database, entry.id(), previousSubmission);
        if (reopening || submitting) updateCourseState(database, entry, submitting, receipt.checkedAt(), now, dismissed);
        return true;
    }

    private static void retainCourseSubmission(SQLiteDatabase database, long id, long when) {
        long lastSubmission = lastCourseActivityAt(database, id, AgendaActivity.Type.SUBMITTED);
        long lastReopen = lastCourseActivityAt(database, id, AgendaActivity.Type.REOPENED);
        if (when > lastReopen && lastSubmission <= lastReopen) {
            recordActivity(database, id, new AgendaActivity(AgendaActivity.Type.SUBMITTED, ItemRules.Source.CHAOXING, when));
        }
    }

    private void retainPriorCourseSubmissions(CourseLinks.Provider provider, List<Entry> entries, long now) {
        if (entries.stream().noneMatch(Entry::submitted)) return;
        // Keep the old reading durable before replacing the separate course receipt file.
        var database = getWritableDatabase();
        var directory = context.getFilesDir().toPath();
        var zone = ZoneId.systemDefault();
        database.beginTransaction();
        try {
            for (var entry : entries) {
                if (!entry.submitted()) continue;
                var previous = CourseChecks.detail(directory, provider, entry.link(), now, zone, null).receipt();
                if (previous != null && previous.status() == CourseChecks.Status.SUBMITTED) {
                    retainCourseSubmission(database, entry.id(), previous.checkedAt());
                }
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    private static long lastCourseActivityAt(SQLiteDatabase database, long id, AgendaActivity.Type type) {
        try (var latest = database.compileStatement("SELECT COALESCE(MAX(occurred_at), 0) FROM agenda_activity"
                + " WHERE entry_id = ? AND kind = ? AND source = 'CHAOXING'")) {
            latest.bindLong(1, id);
            latest.bindString(2, type.name());
            return latest.simpleQueryForLong();
        }
    }

    private void updateCourseState(SQLiteDatabase database, Entry entry, boolean submitted, long checkedAt,
                                   long now, List<Long> dismissed) throws IOException {
        // Called inside the same database write transaction as markReminded. Persist the local
        // reset before making a verified source reopening visible; on I/O failure leave the item closed.
        // Do not clear delivery history for manual status changes or ordinary course refreshes.
        if (entry.submitted() && !submitted) {
            var progress = ReminderProgress.read(context.getFilesDir().toPath(), now);
            if (progress.forget(entry.id())) progress.save(now);
        }
        var values = new ContentValues();
        values.put("done", submitted ? 1 : 0);
        values.put("submitted", submitted ? 1 : 0);
        if (submitted) {
            values.put("completed_at", entry.completedAt() == null ? now : entry.completedAt());
            dismissed.add(entry.id());
        } else {
            values.putNull("completed_at");
            values.putNull("remind_sent_due");
        }
        database.update("entries", values, "id = ?", new String[]{Long.toString(entry.id())});
        var change = submitted ? AgendaActivity.Type.SUBMITTED : AgendaActivity.Type.REOPENED;
        recordActivity(database, entry.id(), new AgendaActivity(change, ItemRules.Source.CHAOXING, checkedAt));
    }

    private void courseReceiptsChanged(List<Long> dismissed, boolean updated) {
        for (long id : dismissed) Reminders.dismiss(context, id);
        if (updated) { changed(); Reminders.schedule(context); }
    }

    int reconcileHomework(CourseLinks.Provider provider, String scope, Map<Long, String> verified, long now) {
        if (verified.isEmpty()) return 0;
        var preferences = new Preferences(context);
        var dismissed = new LinkedHashSet<Long>();
        int merged = preferences.withCurrentCourseScope(provider, scope, () -> mergeVerifiedHomework(preferences, verified, now, dismissed), 0);
        for (long id : dismissed) Reminders.dismiss(context, id);
        if (merged > 0) { changed(); Reminders.deadlineEvidenceChanged(context); }
        return merged;
    }

    int bindCourseBackfill(List<CourseBackfill.Work> rows) {
        return bindCourseBackfill(rows, Map.of());
    }

    CourseBackfill.Target courseBackfillTarget(long id, Map<String, String> checkedGroups, long now) {
        var zone = ZoneId.systemDefault();
        long cutoff = CourseReview.cutoff(now, zone);
        var items = query("kind = 'HOMEWORK' AND demo = 0 AND updated >= ?", new String[]{Long.toString(cutoff)}, "id");
        return CourseBackfill.reviewTarget(backfillLocals(items, checkedGroups, cutoff), id, zone, now);
    }

    Map<CourseBackfill.Target, Map<Long, String>> courseNoticeKeys(Map<String, String> checkedGroups, String scope, long now) {
        var zone = ZoneId.systemDefault();
        long cutoff = CourseReview.cutoff(now, zone);
        var items = query("kind = 'HOMEWORK' AND demo = 0 AND updated >= ?", new String[]{Long.toString(cutoff)}, "id");
        var targets = CourseBackfill.reviewTargets(backfillLocals(items, checkedGroups, cutoff), zone, now);
        var grouped = new LinkedHashMap<CourseBackfill.Target, Map<Long, String>>();
        for (var item : items) {
            var target = targets.get(item.id());
            if (target != null && CourseReview.exactClass(target.course())) grouped.computeIfAbsent(target, ignored -> new LinkedHashMap<>())
                    .put(item.id(), courseNoticeKey(item, target, scope));
        }
        return grouped;
    }

    private String courseNoticeKey(Entry item, CourseBackfill.Target target, String scope) {
        String sources = evidence(item.id()).stream().map(original -> original.key() + '\t' + String.join(",",
                        new java.util.TreeSet<>(AgendaSource.receipts(original.provenance(), original.timestamp()).keySet())))
                .sorted().collect(java.util.stream.Collectors.joining("\n"));
        return CourseProgress.hash(target.provider().name() + '\n' + target.course() + '\n' + item.id() + '\n'
                + item.updated() + '\n' + item.title() + '\n' + item.due() + '\n' + preferences.homeworkPatterns().fingerprint() + '\n' + scope + '\n' + sources);
    }

    private List<CourseBackfill.Local> backfillLocals(List<Entry> items, Map<String, String> checkedGroups, long cutoff) {
        var candidates = new ArrayList<CourseBackfill.Local>();
        var learned = preferences.homeworkPatterns();
        var rule = preferences.rule();
        for (var item : items) {
            if (item.updated() < cutoff) continue;
            var originals = new ArrayList<HomeworkMatch.Original>();
            var chats = new LinkedHashSet<String>();
            var confirmedChats = new LinkedHashSet<String>();
            var classes = new LinkedHashSet<String>();
            for (var original : evidence(item.id())) {
                boolean course = original.source() == Intake.Source.CHAOXING && courseOriginal(original.body());
                originals.add(new HomeworkMatch.Original(original.context(), original.body(), original.link(), course, false, original.web()));
                String group = original.web() ? "" : AgendaSource.groupKey(original.source(), original.context());
                if (!group.isEmpty()) chats.add(group);
                if (group.isEmpty() || original.timestamp() < cutoff) continue;
                var receipts = AgendaSource.receipts(original.provenance(), original.timestamp()).keySet();
                if (receipts.contains(group)) for (String key : receipts) if (!key.equals(group)) confirmedChats.add(key);
                if (!checkedGroups.isEmpty() && rule.courseGroup(original.source(), original.context())) {
                    addVerifiedClasses(classes, checkedGroups, original.provenance(), original.timestamp());
                }
            }
            if (!chats.isEmpty()) candidates.add(new CourseBackfill.Local(item.id(), item.link(), item.due(),
                    HomeworkMatch.describe(item.title(), item.link(), item.updated(), originals, learned), chats, classes, confirmedChats));
        }
        return candidates;
    }

    int bindCourseBackfill(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups) {
        return bindCourseBackfill(rows, checkedGroups, true);
    }

    int bindCourseBackfill(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups, boolean completeRun) {
        return bindCourseBackfillRefs(rows, checkedGroups, completeRun).size();
    }

    List<AgendaSelection.Ref> bindCourseBackfillRefs(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups, boolean completeRun) {
        return bindCourseBackfillRefs(rows, checkedGroups, completeRun, Set.of());
    }

    List<AgendaSelection.Ref> bindCourseBackfillRefs(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups,
                                                     boolean completeRun, Set<CourseBackfill.Work> exactClassRows) {
        return saveCourseBackfill(rows, checkedGroups, completeRun, null, exactClassRows).refs();
    }

    record NoticeBackfill(List<AgendaSelection.Ref> refs, Set<Long> unconfirmed) {}

    NoticeBackfill reviewCourseNotices(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups, Set<Long> focusedItems) {
        return saveCourseBackfill(rows, checkedGroups, false, focusedItems, Set.copyOf(rows));
    }

    private NoticeBackfill saveCourseBackfill(List<CourseBackfill.Work> rows, Map<String, String> checkedGroups,
                                              boolean completeRun, Set<Long> focusedItems, Set<CourseBackfill.Work> exactClassRows) {
        var current = new LinkedHashMap<Long, Entry>();
        var dismissed = new LinkedHashSet<Long>();
        var zone = ZoneId.systemDefault();
        long now = System.currentTimeMillis();
        long cutoff = CourseReview.cutoff(now, zone);
        var refs = new ArrayList<AgendaSelection.Ref>();
        boolean checkMisplaced = focusedItems == null && !checkedGroups.isEmpty() && !exactClassRows.isEmpty();
        var matches = writeWithSettings(database -> {
            var items = query("kind = 'HOMEWORK' AND demo = 0", null, "id");
            if (!checkMisplaced && items.stream().noneMatch(item -> item.updated() >= cutoff && CourseLinks.assignmentKey(item.link()) == null)) {
                return new CourseBackfill.Matches(Map.of(), Set.of());
            }
            items.forEach(item -> current.put(item.id(), item));
            if (focusedItems == null) CourseBackfill.restoredRows(syncWorkspace(database), rows, preferences.rule()).forEach((identity, work) -> {
                var item = find(database, "item_key", identity);
                if (item != null && current.containsKey(item.id()) && item.updated() >= cutoff && item.link() == null) {
                    attachCourseRow(database, item, work, zone, dismissed, refs);
                    current.put(item.id(), find(database, "id", Long.toString(item.id())));
                }
            });
            var candidates = backfillLocals(new ArrayList<>(current.values()), checkedGroups, cutoff);
            var inspected = CourseBackfill.inspectMatches(candidates, rows, zone, now, completeRun,
                    focusedItems == null ? Set.of() : exactClassRows);
            for (var binding : inspected.bindings().entrySet()) {
                if (focusedItems != null && !focusedItems.contains(binding.getKey())) continue;
                var notice = current.get(binding.getKey());
                if (notice == null) continue;
                var work = binding.getValue();
                var anchors = current.values().stream().filter(item -> item.id() != notice.id()
                        && CourseLinks.assignmentMatch(work.key(), CourseLinks.assignmentKey(item.link())) > 0)
                        .collect(java.util.stream.Collectors.toList());
                if (anchors.size() > 1) continue;
                var anchor = notice;
                if (!anchors.isEmpty()) {
                    var existing = anchors.get(0);
                    if (keptApart(database, existing.id(), notice.id())) continue;
                    mergeHomework(database, existing, notice, CourseLinks.assignmentKey(existing.link()));
                    current.remove(notice.id());
                    dismissed.add(notice.id());
                    anchor = find(database, "id", Long.toString(existing.id()));
                }
                long id = anchor.id();
                attachCourseRow(database, anchor, work, zone, dismissed, refs);
                current.put(id, find(database, "id", Long.toString(id)));
            }
            if (checkMisplaced) moveMisplacedCourseNotices(database, current.values(), checkedGroups, exactClassRows, zone, now, cutoff, dismissed, refs);
            return inspected;
        });
        for (long id : dismissed) Reminders.dismiss(context, id);
        if (!refs.isEmpty()) { changed(); Reminders.deadlineEvidenceChanged(context); }
        return new NoticeBackfill(List.copyOf(refs), matches.unconfirmed());
    }

    private void moveMisplacedCourseNotices(SQLiteDatabase database, Collection<Entry> items,
                                            Map<String, String> checkedGroups, Set<CourseBackfill.Work> exactClassRows,
                                            ZoneId zone, long now, long cutoff, Set<Long> dismissed, List<AgendaSelection.Ref> refs) {
        var byOriginal = new HashMap<String, Entry>();
        var formal = new ArrayList<Entry>();
        var notices = new ArrayList<CourseBackfill.AttachedNotice>();
        var intake = preferences.rule();
        for (var item : items) {
            String ownerClass = CourseReview.target(CourseLinks.Provider.UCAS, item.link(), item.updated(), item.due(), 0);
            if (!CourseReview.exactClass(ownerClass)) continue;
            String assignment = CourseLinks.assignmentKey(item.link());
            var originals = evidence(database, item.id());
            if (originals.stream().noneMatch(original -> original.source() == Intake.Source.CHAOXING && !original.web()
                    && courseOriginal(original.body()) && CourseLinks.assignmentMatch(assignment, CourseLinks.assignmentKey(original.link())) == 2)) continue;
            formal.add(item);
            for (var original : originals) {
                if (original.timestamp() < cutoff || original.web() || !intake.courseGroup(original.source(), original.context())) continue;
                var classes = new HashSet<String>();
                addVerifiedClasses(classes, checkedGroups, original.provenance(), original.timestamp());
                if (classes.size() != 1 || classes.contains(ownerClass)) continue;
                var notice = CourseBackfill.attachedNotice(original.key(), item.link(), original.source(),
                        new HomeworkMatch.Original(original.context(), original.body(), original.link(), false, false),
                        classes.iterator().next(), original.timestamp(), zone);
                if (notice != null) {
                    notices.add(notice);
                    byOriginal.put(original.key(), item);
                }
            }
        }
        var moves = CourseBackfill.misplacedNotices(notices, exactClassRows, zone, now);
        if (moves.isEmpty()) return;
        var rules = preferences.itemRules();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        var priorDeadlines = new LinkedHashMap<Entry, DeadlineBasis>();
        for (var move : moves.entrySet()) {
            var owner = byOriginal.get(move.getKey());
            var targets = formal.stream().filter(item -> CourseLinks.assignmentMatch(move.getValue().key(),
                    CourseLinks.assignmentKey(item.link())) > 0).collect(Collectors.toList());
            if (targets.size() != 1 || CourseLinks.assignmentMatch(move.getValue().key(), CourseLinks.assignmentKey(targets.get(0).link())) != 2
                    || keptApart(database, owner.id(), targets.get(0).id())) continue;
            var target = targets.get(0);
            for (var item : List.of(owner, target)) priorDeadlines.computeIfAbsent(item,
                    entry -> observedDeadline(entry, rules, roster, () -> evidence(database, entry.id())));
            var values = new ContentValues();
            values.put("entry_id", target.id());
            if (database.update("evidence", values, "entry_id = ? AND fingerprint = ?",
                    new String[]{Long.toString(owner.id()), move.getKey()}) != 1) continue;
            database.execSQL("INSERT OR IGNORE INTO item_merges (old_id, fingerprint) VALUES (?, ?)", new Object[]{owner.id(), move.getKey()});
            refs.add(new AgendaSelection.Ref(target.id(), move.getKey()));
        }
        for (var saved : priorDeadlines.entrySet()) {
            var item = saved.getKey();
            var before = saved.getValue();
            var after = observedDeadline(item, rules, roster, () -> evidence(database, item.id()));
            Long due = HomeworkDates.exactTime(null, after.date());
            boolean conflict = after.proofs().stream().anyMatch(proof -> proof.kind() == DeadlineBasis.Kind.CONFLICT);
            if (before.equals(after) || Objects.equals(item.due(), due) && conflict == item.attention()
                    || item.due() != null && !item.due().equals(HomeworkDates.exactTime(null, before.date()))) continue;
            var fields = new ContentValues();
            fields.put("due", due);
            fields.put("attention", conflict ? 1 : 0);
            database.update("entries", fields, "id = ?", new String[]{Long.toString(item.id())});
            if (item.correctedDeadline() == null) dismissed.add(item.id());
        }
    }

    private void attachCourseRow(SQLiteDatabase database, Entry anchor, CourseBackfill.Work work, ZoneId zone,
                                 Set<Long> dismissed, List<AgendaSelection.Ref> refs) {
        long id = anchor.id();
        String fingerprint = work.fingerprint();
        if (evidence(id).stream().noneMatch(evidence -> evidence.key().equals(fingerprint))) {
            insertEvidence(database, id, Intake.Source.CHAOXING, work.course(), work.body(), work.observedAt(),
                    work.address(), fingerprint, false, null, "", "", "", true, System.currentTimeMillis());
        }
        var values = new ContentValues();
        if (CourseLinks.assignmentKey(anchor.link()) == null) values.put("link", work.address());
        if (anchor.due() == null) values.put("due", work.due(zone));
        if (work.submitted() && !anchor.submitted()
                && work.observedAt() > lastCourseActivityAt(database, id, AgendaActivity.Type.REOPENED)) {
            values.put("done", 1);
            values.put("submitted", 1);
            values.put("completed_at", anchor.completedAt() == null ? work.observedAt() : anchor.completedAt());
            dismissed.add(id);
            recordActivity(database, id, new AgendaActivity(AgendaActivity.Type.SUBMITTED, ItemRules.Source.CHAOXING, work.observedAt()));
        }
        if (values.size() > 0) database.update("entries", values, "id = ?", new String[]{Long.toString(id)});
        refs.add(new AgendaSelection.Ref(id, fingerprint));
    }

    private int mergeVerifiedHomework(Preferences preferences, Map<Long, String> verified, long now, Set<Long> dismissed) {
        var learned = preferences.homeworkPatterns();
        var rules = preferences.itemRules();
        var intake = preferences.rule();
        var roster = rules.rules().isEmpty() ? null : CourseChatGroups.roster(context);
        var zone = ZoneId.systemDefault();
        long since = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli();
        var database = getWritableDatabase();
        int merged = 0;
        database.beginTransaction();
        try {
            var checkedGroups = CourseChatGroups.verifiedTargets(context, intake, CourseChatGroups.roster(context));
            var recent = homeworkProofs(database, learned, since, -1, checkedGroups);
            var courses = recent.stream().filter(candidate -> candidate.proof().course()).collect(java.util.stream.Collectors.toList());
            var sent = new LinkedHashMap<Long, Set<Long>>();
            var anchors = new LinkedHashSet<Long>();
            for (var candidate : recent) {
                if (candidate.proof().course()) continue;
                var choice = homeworkAnchor(candidate, courses);
                if (choice == null) continue;
                String expected = verified.get(choice.id());
                if (expected == null) continue;
                var anchor = find(database, "id", Long.toString(choice.id()));
                var notice = find(database, "id", Long.toString(candidate.id()));
                if (anchor == null || notice == null || !expected.equals(CourseLinks.assignmentKey(anchor.link()))
                        || keptApart(database, anchor.id(), notice.id())) continue;
                if (evidence(anchor.id()).stream().noneMatch(original -> original.source() == Intake.Source.CHAOXING
                        && expected.equals(CourseLinks.assignmentKey(original.link())) && courseOriginal(original.body())
                        && intake.accepts(Intake.Source.CHAOXING, Intake.Kind.HOMEWORK, original.context(), original.body()))) continue;
                if (mergeHomework(database, anchor, notice, expected)) dismissed.add(anchor.id());
                anchors.add(anchor.id());
                if (notice.reminderSentFor() != null) {
                    sent.computeIfAbsent(anchor.id(), id -> new HashSet<>()).add(notice.reminderSentFor());
                }
                dismissed.add(notice.id());
                merged++;
            }
            for (long id : anchors) {
                var decision = HomeworkDates.revisionDecision(deadlineEvidence(evidence(id)), zone);
                if (decision != null) {
                    var entry = find(database, "id", Long.toString(id));
                    if (!decision.conflict() && !Objects.equals(entry.due(), decision.exactTime())) {
                        recordActivity(database, id, new AgendaActivity(AgendaActivity.Type.RESCHEDULED, decision.source(), decision.changedAt(),
                                AgendaActivity.Moment.known(entry.due(), null), AgendaActivity.Moment.known(decision.exactTime(), decision.date())));
                    }
                    applyHomeworkRevision(database, id, decision, false);
                }
            }
            for (var saved : sent.entrySet()) {
                String id = Long.toString(saved.getKey());
                var entry = find(database, "id", id);
                Long deadline = exactDeadline(entry, rules, roster);
                if (deadline == null || deadline.equals(entry.reminderSentFor()) || !saved.getValue().contains(deadline)) continue;
                var values = new ContentValues();
                values.put("remind_sent_due", deadline);
                database.update("entries", values, "id = ?", new String[]{id});
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
        return merged;
    }

    private static StoredHomework homeworkAnchor(StoredHomework notice, List<StoredHomework> courses) {
        StoredHomework direct = null;
        StoredHomework matching = null;
        int directCount = 0;
        int matches = 0;
        for (var course : courses) {
            int score = HomeworkMatch.score(notice.proof(), course.proof());
            if (score == 0) continue;
            if (notice.proof().links().isEmpty() && !HomeworkMatch.verifiedClassAllows(course.assignmentAddress(), notice.verifiedClasses())) continue;
            if (!notice.proof().links().isEmpty() && !course.proof().links().isEmpty()) {
                direct = course;
                directCount++;
            } else {
                matching = course;
                matches++;
            }
        }
        if (directCount != 0) return directCount == 1 ? direct : null;
        return matches == 1 ? matching : null;
    }

    private static boolean mergeHomework(SQLiteDatabase database, Entry anchor, Entry notice, String key) {
        return mergeHomework(database, anchor, notice, key, false);
    }

    private static boolean mergeHomework(SQLiteDatabase database, Entry anchor, Entry notice, String key, boolean restored) {
        String target = Long.toString(anchor.id());
        var local = DeadlineEdit.Saved.newer(anchor.localDeadline(), notice.localDeadline());
        boolean handled = notice.done() && (restored || !notice.submitted());
        boolean done = anchor.done() || handled;
        Long completedAt = anchor.completedAt();
        if (handled && notice.completedAt() != null) {
            completedAt = completedAt == null ? notice.completedAt() : Math.min(completedAt, notice.completedAt());
        }
        var values = new ContentValues();
        values.put("done", done ? 1 : 0);
        values.put("completed_at", completedAt);
        values.put("updated", Math.max(anchor.updated(), notice.updated()));
        if (restored) {
            if (anchor.link() == null) values.put("link", notice.link());
            Long deadline = notice.due() == null ? anchor.due() : notice.due();
            values.put("due", deadline);
            values.put("submitted", anchor.submitted() || notice.submitted() ? 1 : 0);
            var correction = DeadlineEdit.corrected(local);
            Long effective = correction == null ? deadline : correction.exactTime();
            if (effective != null && effective.equals(notice.reminderSentFor())) values.put("remind_sent_due", effective);
        }
        if (local != null) values.put("local_deadline", local.encode());
        if (anchor.reminderOverride() == null && notice.reminderOverride() != null) {
            values.put("reminder_override", notice.reminderOverride());
        }
        var detail = workDetail(database, notice.id(), key);
        if (detail != null) {
            var current = workDetail(database, anchor.id(), key);
            var combined = current == null ? detail : current.fillFrom(detail);
            if (!combined.equals(current)) writeWorkDetail(database, anchor.id(), key, combined);
        }
        absorbEvidence(database, notice.id(), anchor.id());
        database.update("entries", values, "id = ?", new String[]{target});
        return done;
    }

    void delete(long id) {
        getWritableDatabase().delete("entries", "id = ?", new String[]{Long.toString(id)});
        Reminders.dismiss(context, id);
        changed();
        Reminders.deadlineEvidenceChanged(context);
    }

    void deleteDemo() {
        getWritableDatabase().delete("entries", "demo = 1", null);
        changed();
    }

    static void subscribe(Runnable observer) {
        OBSERVERS.add(observer);
    }

    static void unsubscribe(Runnable observer) {
        OBSERVERS.remove(observer);
    }

    static void changed() {
        CHANGE_VERSION.incrementAndGet();
        for (Runnable observer : OBSERVERS) observer.run();
    }

    static long changeVersion() { return CHANGE_VERSION.get(); }

    private static String trim(String text, int limit) {
        String clean = text == null ? "" : text.trim();
        return clean.length() > limit ? clean.substring(0, limit) : clean;
    }

    private static String digest(String text) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                result.append(Character.forDigit((value & 0xff) >>> 4, 16));
                result.append(Character.forDigit(value & 0xf, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
