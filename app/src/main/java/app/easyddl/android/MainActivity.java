package app.easyddl.android;

import app.easyddl.core.ActionGuard;
import app.easyddl.core.CustomAppearance;
import app.easyddl.core.AgentMarkdown;
import app.easyddl.core.UcasLecturePortal;

import app.easyddl.core.AgentPrompt;
import app.easyddl.core.DemoAgenda;
import app.easyddl.core.Intake;
import app.easyddl.core.IntakeConversation;
import app.easyddl.core.ChatGroups;
import app.easyddl.core.IntakeConnections;
import app.easyddl.core.InstructionPlan;
import app.easyddl.core.InstructionMemory;
import app.easyddl.core.SavedAgendaQuery;
import app.easyddl.core.SavedQueryEdit;
import app.easyddl.core.ModelConnection;
import app.easyddl.core.AgendaQuery;
import app.easyddl.core.AppAgenda;
import app.easyddl.core.AgendaSource;
import app.easyddl.core.AgendaDefaults;
import app.easyddl.core.AgendaHabits;
import app.easyddl.core.AgendaUpdate;
import app.easyddl.core.AgendaActivity;
import app.easyddl.core.AgendaAction;
import app.easyddl.core.AgendaItemAction;
import app.easyddl.core.AgendaItemQuery;
import app.easyddl.core.SubmissionQuestion;
import app.easyddl.core.WorkBrief;
import app.easyddl.core.WorkAttachments;
import app.easyddl.core.AgendaReference;
import app.easyddl.core.AgendaReminder;
import app.easyddl.core.AgendaSelection;
import app.easyddl.core.AgendaStatus;
import app.easyddl.core.ModelRules;
import app.easyddl.core.ModelUsage;
import app.easyddl.core.Timeline;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseMedia;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.Feedback;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.CourseChecks;
import app.easyddl.core.CourseDeadlineReview;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseReview;
import app.easyddl.core.ItemActions;
import app.easyddl.core.GeneralItems;
import app.easyddl.core.FeedReader;
import app.easyddl.core.FeedChecks;
import app.easyddl.core.FeedRefresh;
import app.easyddl.core.PendingWebAddress;
import app.easyddl.core.PendingWebsites;
import app.easyddl.core.SourceCoverage;
import app.easyddl.core.IntakeExamples;
import app.easyddl.core.IntakeOverview;
import app.easyddl.core.InterfaceStyle;
import app.easyddl.core.IntakeFeedback;
import app.easyddl.core.IntakeProbe;
import app.easyddl.core.PastedMessages;
import app.easyddl.core.ScopeAdjustment;
import app.easyddl.core.AppNotice;
import app.easyddl.core.AppDeadlineLearning;
import app.easyddl.core.AppDeadlineRequest;
import app.easyddl.core.ApplicationIntake;
import app.easyddl.core.NotificationReplay;
import app.easyddl.core.HomeworkDates;
import app.easyddl.core.DeadlineBasis;
import app.easyddl.core.DeadlinePresentation;
import app.easyddl.core.DeadlineEdit;
import app.easyddl.core.DuplicateQuestion;
import app.easyddl.core.DuplicateResolution;
import app.easyddl.core.DeadlineFollowUp;
import app.easyddl.core.ItemRules;
import app.easyddl.core.CourseRoster;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.InputFilter;
import android.text.Layout;
import android.text.TextUtils;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.DragAndDropPermissions;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static app.easyddl.core.VisualMetrics.*;

public final class MainActivity extends Activity {
    private static final String APP_BODY_MISSING = "最近一条系统通知未提供正文。";
    private static final String INTAKE_PREVIEW_READY = "已生成规则预览。";
    private static final Intake.Kind[] KINDS = Intake.Kind.values();
    private static final List<Provider> COURSE_PLATFORMS = CourseLinks.ACTIVE_PROVIDERS;
    private static final int AXIS_DAY = 76;
    private static final int AGENDA_ROW_TITLE_SP = 16;
    private static final int AGENDA_ROW_TIME_SP = 14;
    private static final int AGENDA_META_SP = 12;
    private static final int AGENDA_STAMP_GAP_DP = 12;
    private static final int AXIS_ROW = 64;
    private static final int AXIS_DOT = 10;
    private static final int DETAIL_WIDTH = 680;
    private static final int WIDE_DETAIL = 720;
    private static final int NAMED_NOTIFICATION_PERMISSION = 24;
    private static final int PICK_SUMMARY_FILES = 26;
    private static final int REMINDER_SETTINGS = 27;
    private static final int REMINDER_PERMISSION = 42;
    private static final String INTAKE_ACTION = "intake:send";
    private static final String INTAKE_APPLY = "intake:apply";
    private static final long UNDO_VISIBLE_MILLIS = 8_000;
    private final ActionGuard actions = new ActionGuard();
    private UndoOffer undoOffer;
    private View undoBar;
    private Toast currentToast;
    private final Runnable undoExpiry = () -> {
        if (undoOffer == null) return;
        undoOffer = null;
        renderUndoBar();
    };
    private final CourseMediaViews courseMedia = new CourseMediaViews(this);
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService draftReader = Executors.newSingleThreadExecutor();
    private Paper ui;
    private AndroidUpdates updates;
    private FeedbackDialog feedback;
    private Preferences preferences;
    private InboxStore store;
    private CourseSummaryDrafts courseDrafts;
    private ModelClient model;
    private AndroidSync deviceSync;
    private CourseSync courses;
    private CourseDiscovery courseDiscovery;
    private CourseAssignmentPane assignmentPane;
    private boolean onboardingActive;
    private app.easyddl.core.OnboardingState guide;
    private boolean guideReplay;
    private OnboardingSpotlight guideSpotlight;
    private boolean guidePaused;
    private app.easyddl.core.OnboardingState.Step appliedGuideStep;
    private boolean guideNavigating;
    private Button firstCourseButton;
    private Button guideWidgetButton;
    private Button guideReminderButton;
    private CourseContentReader assignmentContent;
    private String assignmentContentAddress;
    private boolean assignmentContentNeedsLogin;
    private boolean assignmentContentLoading;
    private SummaryAnswer summaryAnswer;
    private long expandedDraftArchive = -1;
    private SummaryFilePicker summaryFilePicker;
    private SummaryAttachmentOwner restoredSummaryPicker;
    private AlertDialog summaryLeavePrompt;
    private boolean assignmentInformation;
    private Provider checkingCourse;
    private int answerLookup;
    private boolean resolvingAnswer;
    private NamedNotificationCheck namedNotificationCheck;
    private Runnable namedWebCoverageChanged;
    private RecoveredView recoveredView;
    private AgendaUpdate.Position updatePosition;
    private CompletionAnchor completionAnchor;
    private final TimelineDetailMotion timelineDetailMotion = new TimelineDetailMotion();
    private int restoreScroll = -1;
    private boolean resumed;
    private LinearLayout root;
    private ScrollView scroll;
    private boolean intakeOpen;
    private String intakeDraft = InstructionPlan.INTAKE_EXAMPLE;
    private IntakeComposeDraft localIntakeDraft;
    private final IntakeConversation intakeConversation = new IntakeConversation();
    private List<IntakeAction> intakeActions = List.of();
    private IntakeFollowUp intakeFollowUp;
    private EditText intakeEditor;
    private IntakeChoices intakeExampleOptions;
    private View bottomNavigation;
    private AlertDialog widgetRecommendation;
    private boolean widgetRecommendationAvailable;
    private long widgetRecommendationRevision;
    private final Runnable readWidgetRecommendation = this::readWidgetRecommendation;
    private boolean intakeReplyExpected;
    private boolean intakeUseModel;
    private boolean applyingIntakePreview;
    private String intakeMessage = "";
    private boolean intakeNeedsModel;
    private Future<?> intakeRequest;
    private UcasLectureReader intakeCampus;
    private long intakeGeneration;
    private IntakePreview intakePreview;
    private View intakePreviewCard;
    private View intakePreviewRegion;
    private boolean fillingIntakeEditor;
    private LinearLayout timeline;
    private TextView nearestDeadline;
    private List<DeadlinePresentation.Entry> activeDeadlines = List.of();
    private DeadlinePresentation.Nearest nearestEntry;
    private LocalDate nearestAxisDay;
    private AgendaSelection.Ref currentEntryRef;
    private Paper.DeadlineCard detailDeadlineCard;
    private FrameLayout dateStrip;
    private TimelineScrollView dateScroll;
    private final List<View> dateMarkers = new ArrayList<>();
    private View dateTail;
    private Timeline.Layout dateLayout;
    private int todayCellLeft = -1;
    private Map<LocalDate, Integer> dateBranchRightEdges = Map.of();
    private final java.util.Map<Long, DeadlineBasis> dates = new java.util.HashMap<>();
    private final java.util.Map<Long, ItemRules.Display> displays = new java.util.HashMap<>();
    private Map<String, String> openCourseActions = Map.of();
    private ItemRules itemRules = ItemRules.empty();
    private CourseRoster itemRoster;
    private Button allDates;
    private Paper.PhoneNav sourceNav;
    private Paper.PhoneNav activeNav;
    private Button queryReturnButton;
    private LocalDate dayFilter;
    private List<Timeline.Day> previousDays = java.util.Collections.emptyList();
    private Intake.Source source;
    private AgendaSearchState agendaSearch = AgendaSearchState.closed();
    private AgendaSearchBar inboxSearchBar;
    private long openedId = -1;
    private long expandedOriginals = -1;
    private int axisScroll = -1;
    private Runnable pendingAxisPosition;
    private boolean settingsOpen;
    private boolean sourcesOpen;
    private String sourceCheckFeedback = "";
    private boolean reminderPermissionRequested;
    private int itemLimit = 60;
    private int inboxScroll;
    private boolean keyboardVisible;

    private record AgendaPosition(long opened, boolean settings, LocalDate day, int axis, int homeScroll,
                                  int screenScroll, int limit, long originals) {}
    private record RecoveredView(AgendaSelection selection, AgendaPosition previous, AgendaSelection.Ref previousItem) {}
    private record CompletionAnchor(long opened, long neighbor, int viewportY) {}
    private record IntakeAction(String label, Runnable action, boolean primary) {
        IntakeAction(String label, Runnable action) { this(label, action, false); }
    }
    private record IntakePreview(String sourceText, IntakeOverview overview, List<String> sections,
                                 IntakeExamples examples, Runnable apply) {}
    /** A single reversible action surfaced inline for a short window after it is applied. */
    private record UndoOffer(String message, String action, Runnable undo) {}
    private record SummaryFilePicker(SummaryAnswer answer, int generation) {}

    private final class SummaryAnswer {
        final long id;
        final String assignment;
        final String storageKey;
        final EditText input;
        final LinearLayout attachmentRows;
        final Map<Uri, CourseDraftAttachments.File> files = new LinkedHashMap<>();
        final Map<DragAndDropPermissions, Set<Uri>> dropGrants = new LinkedHashMap<>();
        int generation;
        int readingFiles;
        CourseSummaryDrafts.Answer lastSaved;
        boolean localSaveFailed;
        final Runnable savePending = () -> persist(List.of());

        SummaryAnswer(InboxStore.Entry entry) {
            id = entry.id();
            assignment = CourseLinks.assignmentKey(entry.link());
            CourseSummaryDrafts.Saved saved;
            try { saved = courseDrafts.find(id, assignment); }
            catch (RuntimeException unavailable) {
                toast("暂时无法读取本机作答草稿。");
                saved = new CourseSummaryDrafts.Saved(assignment, new CourseSummaryDrafts.Answer("", List.of()));
                localSaveFailed = true;
            }
            storageKey = saved.key();
            lastSaved = saved.answer();
            for (var file : lastSaved.files()) files.put(file.address(), file);
            input = field("输入答案或拖入附件", lastSaved.text(), 4);
            input.setBackground(ui.shape(ui.colors.paper(), ui.colors.edge(), 11));
            input.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            input.setMaxLines(8);
            input.setOnDragListener((view, event) -> drag(event));
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence value, int start, int before, int count) { }
                @Override public void afterTextChanged(Editable value) {
                    main.removeCallbacks(savePending);
                    main.postDelayed(savePending, 350);
                }
            });
            attachmentRows = ui.column();
            renderAttachments();
        }

        boolean owns(InboxStore.Entry entry) {
            if (entry == null || entry.id() != id) return false;
            String current = CourseLinks.assignmentKey(entry.link());
            return assignment.equals(current) || CourseLinks.issuedAnswerOf(assignment, current);
        }

        boolean dirty() { return input.length() > 0 || !files.isEmpty() || readingFiles > 0; }

        CourseSummaryDrafts.Answer snapshot() {
            return new CourseSummaryDrafts.Answer(input.getText().toString(), List.copyOf(files.values()));
        }

        boolean persist(List<Uri> mayPersist) {
            main.removeCallbacks(savePending);
            var value = snapshot();
            if (!localSaveFailed && value.equals(lastSaved) && mayPersist.isEmpty()) return true;
            try {
                courseDrafts.store(id, storageKey, value, mayPersist);
                lastSaved = value;
                localSaveFailed = false;
                return true;
            } catch (RuntimeException unavailable) {
                if (!localSaveFailed) toast("暂时无法保存本机作答草稿。");
                localSaveFailed = true;
                return false;
            }
        }

        void pick() {
            if (summaryFilePicker != null || restoredSummaryPicker != null) return;
            var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            summaryFilePicker = new SummaryFilePicker(this, generation);
            if (!openSystemSettings(intent, PICK_SUMMARY_FILES)) {
                summaryFilePicker = null;
                toast("系统文件选择器暂不可用。");
            }
        }

        private boolean drag(DragEvent event) {
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    return event.getClipDescription() != null;
                case DragEvent.ACTION_DRAG_ENTERED:
                    input.setBackground(ui.shape(ui.colors.paper(), ui.colors.accentText(), 11));
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                case DragEvent.ACTION_DRAG_ENDED:
                    input.setBackground(ui.shape(ui.colors.paper(), ui.colors.edge(), 11));
                    return true;
                case DragEvent.ACTION_DROP:
                    var selected = CourseDraftAttachments.selected(event.getClipData(), null);
                    if (selected.isEmpty()) return false;
                    addFiles(selected, requestDragAndDropPermissions(event), true);
                    return true;
                default:
                    return true;
            }
        }

        void addFiles(List<Uri> selected, DragAndDropPermissions grant, boolean mayPersist) {
            if (selected.isEmpty()) {
                if (grant != null) grant.release();
                return;
            }
            if (grant != null) dropGrants.put(grant, new LinkedHashSet<>());
            int requested = generation;
            readingFiles++;
            executor.execute(() -> {
                var described = CourseDraftAttachments.describe(getContentResolver(), selected);
                main.post(() -> {
                    if (summaryAnswer != this || generation != requested) return;
                    readingFiles--;
                    for (var file : described) {
                        if (files.putIfAbsent(file.address(), file) == null && grant != null) dropGrants.get(grant).add(file.address());
                    }
                    if (grant != null && dropGrants.get(grant).isEmpty()) {
                        dropGrants.remove(grant);
                        grant.release();
                    }
                    renderAttachments();
                    persist(mayPersist ? selected : List.of());
                });
            });
        }

        void removeFile(CourseDraftAttachments.File file) {
            if (!files.remove(file.address(), file)) return;
            dropGrants.entrySet().removeIf(grant -> {
                if (!grant.getValue().remove(file.address()) || !grant.getValue().isEmpty()) return false;
                grant.getKey().release();
                return true;
            });
        }

        void renderAttachments() {
            attachmentRows.removeAllViews();
            attachmentRows.setVisibility(files.isEmpty() ? View.GONE : View.VISIBLE);
            for (var file : files.values()) {
                var row = ui.row();
                var name = ui.text(file.name(), 13, ui.colors.ink(), false);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                name.setTooltipText(file.name());
                ui.weight(row, name);
                var remove = ui.button("移除", false, () -> {
                    removeFile(file);
                    renderAttachments();
                    persist(List.of());
                });
                remove.setContentDescription("移除 " + file.name());
                ui.marginButton(row, remove);
                ui.add(attachmentRows, row, 2);
            }
        }

        void discard() {
            clearFields();
            persist(List.of());
        }

        boolean confirmed(CourseSummaryDrafts.Answer sent) {
            if (!sent.equals(snapshot())) return false;
            try {
                if (!courseDrafts.retire(storageKey, sent)) return false;
                lastSaved = new CourseSummaryDrafts.Answer("", List.of());
                localSaveFailed = false;
                clearFields();
                return true;
            } catch (RuntimeException unavailable) {
                toast("本机草稿暂时无法清理。");
                return false;
            }
        }

        private void clearFields() {
            input.setText("");
            files.clear();
            release();
            renderAttachments();
        }

        void release() {
            generation++;
            readingFiles = 0;
            main.removeCallbacks(savePending);
            dropGrants.keySet().forEach(DragAndDropPermissions::release);
            dropGrants.clear();
        }
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable deadlineClock = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            long now = System.currentTimeMillis();
            if (sourcePage()) render(true);
            else if (!settingsOpen && openedId < 0) refreshNearestDeadline(now);
            else if (!settingsOpen && detailDeadlineCard != null) {
                var entry = store.find(openedId);
                if (entry != null) refreshDeadlineCard(entry, now, deadlineStatus(entry, point(entry)));
            }
            main.postDelayed(this, 60_000 - now % 60_000);
        }
    };
    private final List<Runnable> courseAnswerUpdates = new ArrayList<>();
    private boolean firstCourseEmpty;
    private final Runnable courseAnswersChanged = () -> {
        if (!isDestroyed() && !isFinishing()) for (var update : List.copyOf(courseAnswerUpdates)) update.run();
    };
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener courseStateChanged = (values, key) -> {
        main.removeCallbacks(courseAnswersChanged);
        if (settingsOpen || resumed && (sourcePage() || openedId < 0 && firstCourseEmpty)) this.changes.run();
        else {
            main.post(courseAnswersChanged);
            checkWidgetRecommendation();
        }
    };
    private final Runnable refresh = () -> {
        if (!isDestroyed() && !isFinishing()) {
            if (!settingsOpen && openedId < 0 && timeline != null) renderTimeline();
            else if (intakePage()) renderUpdateCount();
            else render(true);
            if (namedNotificationCheck != null) namedNotificationCheck.resume();
            if (namedWebCoverageChanged != null) namedWebCoverageChanged.run();
            courseAnswersChanged.run();
            checkWidgetRecommendation();
        }
    };
    private final Runnable changes = () -> {
        main.removeCallbacks(refresh);
        main.post(refresh);
    };
    private final Runnable syncChanges = () -> {
        if (settingsOpen && !isDestroyed() && !isFinishing()) render(true);
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new Paper(this);
        updates = new AndroidUpdates(this, this::showUpdateIfReady);
        preferences = new Preferences(this);
        // Unlike synced intake settings, this is unsent text for this installation only.
        var draftPreferences = getSharedPreferences("intake_compose_local", MODE_PRIVATE);
        localIntakeDraft = new IntakeComposeDraft(() -> draftPreferences.getString("text", null),
                text -> draftPreferences.edit().putString("text", text).apply());
        intakeDraft = localIntakeDraft.restore(intakeDraft);
        // An unfinished guide outranks the inbox check so a kill mid-guide still resumes its step.
        boolean existingInbox = getDatabasePath("easyddl-inbox.db").exists();
        onboardingActive = saved != null ? saved.getBoolean("onboardingActive", false)
                : !preferences.onboardingCompleted() && (preferences.onboardingInProgress()
                    || !existingInbox && Intent.ACTION_MAIN.equals(getIntent().getAction()));
        guideReplay = onboardingActive && saved != null && saved.getBoolean("onboardingReplay");
        if (onboardingActive) {
            if (!guideReplay) preferences.setOnboardingInProgress(true);
            String step = saved == null ? preferences.onboardingStep() : saved.getString("onboardingStep", preferences.onboardingStep());
            guide = new app.easyddl.core.OnboardingState(app.easyddl.core.OnboardingState.parse(
                    step, app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK));
        }
        store = new InboxStore(this);
        courseDrafts = new CourseSummaryDrafts(this);
        model = new ModelClient(this);
        deviceSync = AndroidSync.get(this);
        if (deviceSync != null) deviceSync.subscribe(syncChanges);
        courses = new CourseSync(this);
        courses.observe(courseStateChanged);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        root = ui.column();
        root.setBackgroundColor(ui.colors.paper());
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                boolean composing = intakePage() || summaryAnswer != null && summaryAnswer.input.hasFocus();
                int bottom = composing ? Math.max(bars.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom) : bars.bottom;
                view.setPadding(bars.left, bars.top, bars.right, bottom);
                updateNavigationVisibility(insets.isVisible(WindowInsets.Type.ime()));
                if (onboardingActive && guideSpotlight != null) {
                    guideSpotlight.setSafeInsets(bars.left, bars.top, bars.right, bottom);
                }
            }
            return insets;
        });
        if (Build.VERSION.SDK_INT < 30) root.getViewTreeObserver().addOnGlobalLayoutListener(this::updateLegacyNavigationVisibility);
        setContentView(root);
        InboxStore.subscribe(changes);
        if (saved != null) {
            openedId = saved.getLong("openedId", -1);
            var picker = saved.getBundle("summaryAttachmentPicker");
            if (picker != null && !DeadlineWidget.OPEN.equals(getIntent().getAction())) {
                restoredSummaryPicker = SummaryAttachmentOwner.identified(picker.getLong("id", -1),
                        picker.getString("assignment"));
            }
            assignmentInformation = saved.getBoolean("assignmentInformation");
            settingsOpen = saved.getBoolean("settings");
            sourcesOpen = saved.getBoolean("sourcesOpen");
            sourceCheckFeedback = saved.getString("sourceCheckFeedback", "");
            intakeOpen = saved.getBoolean("intakeOpen");
            reminderPermissionRequested = saved.getBoolean("reminderPermissionRequested");
            intakeDraft = localIntakeDraft.restore(saved.getString("intakeDraft", intakeDraft));
            intakeUseModel = saved.getBoolean("intakeUseModel");
            intakeFollowUp = IntakeFollowUp.restore(saved.getBundle("intakeFollowUp"));
            var intakeMessages = saved.getStringArrayList("intakeMessages");
            var intakeReplies = saved.getStringArrayList("intakeReplies");
            if (intakeMessages != null) {
                for (int index = 0; index < intakeMessages.size(); index++) {
                    intakeConversation.send(intakeMessages.get(index));
                    String reply = intakeReplies != null && index < intakeReplies.size() ? intakeReplies.get(index) : "";
                    if (!reply.isBlank()) intakeConversation.reply(reply);
                }
            }
            intakeMessage = saved.getString("intakeMessage", "");
            intakeNeedsModel = saved.getBoolean("intakeNeedsModel");
            intakeReplyExpected = saved.getBoolean("intakeReplyExpected");
            if (saved.getBoolean("intakePreviewLost")) {
                // An explicit local deletion must win over a legacy preview Bundle.
                intakeDraft = localIntakeDraft.recoverPreview(intakeDraft, intakeConversation.latestMessage());
                intakeConversation.withdrawPreview(INTAKE_PREVIEW_READY);
                intakeMessage = "草稿已恢复，可以继续调整。";
                intakeReplyExpected = false;
            } else if (saved.getBoolean("intakeApplying")) {
                intakeMessage = "上次应用已中断，请重新检查规则。";
                intakeReplyExpected = false;
            } else if (saved.getBoolean("intakeRequestPending")) {
                intakeMessage = "上次处理已中断，请重新发送。";
                intakeReplyExpected = false;
            }
            String savedSource = saved.getString("source");
            if (savedSource != null) source = Intake.Source.valueOf(savedSource);
            agendaSearch = new AgendaSearchState(saved.getString("query", ""), saved.getBoolean("agendaSearchExpanded"));
            inboxScroll = saved.getInt("inboxScroll");
            axisScroll = saved.getInt("axisScroll", -1);
            itemLimit = saved.getInt("itemLimit", 60);
            expandedOriginals = saved.getLong("expandedOriginals", -1);
            restoreScroll = saved.getInt("screenScroll", -1);
            String savedDay = saved.getString("dayFilter");
            if (savedDay != null) dayFilter = LocalDate.parse(savedDay);
            var update = saved.getBundle("updatePosition");
            if (update != null && openedId >= 0) updatePosition = new AgendaUpdate.Position(update.getLong("item"),
                    update.getInt("index"), update.getInt("offset"));
            var timelineReturn = saved.getBundle("timelineDetailReturn");
            if (timelineReturn != null && !settingsOpen && updatePosition == null
                    && !DeadlineWidget.OPEN.equals(getIntent().getAction())) {
                timelineDetailMotion.restoreReturn(TimelineDetailReturn.restore(timelineReturn.getLong("id", -1),
                        timelineReturn.getInt("scrollY", -1), timelineReturn.getBoolean("keyboardFocus"), openedId));
            }
            var notification = saved.getBundle("namedNotification");
            if (notification != null && !DeadlineWidget.OPEN.equals(getIntent().getAction())) {
                String kind = notification.getString("kind");
                var named = new SourceCoverage.Named(Intake.Source.valueOf(notification.getString("source")),
                        notification.getString("identity"), notification.getString("label"), kind == null ? null : Intake.Kind.valueOf(kind));
                showNamedSourceCoverage(named, new NotificationReplay.NamedRequest(named, notification.getString("scope"),
                        notification.getLong("startedAt")), notification.getBoolean("waitingForSettings"));
            }
        }
        if (saved == null || DeadlineWidget.OPEN.equals(getIntent().getAction())) {
            handleIntent(getIntent());
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        var route = incomingRoute(intent);
        if (route == IncomingRoute.IGNORE) return;
        if (Intent.ACTION_MAIN.equals(intent.getAction())) updates.reopen();
        if (route == IncomingRoute.SHARE) {
            // Preview in place; only a confirmed import may leave the current item.
            boolean guideWasActive = onboardingActive;
            handleIntent(intent);
            if (guideWasActive && !onboardingActive) render(false);
            return;
        }
        if (route == IncomingRoute.WIDGET || route == IncomingRoute.REMINDER) {
            confirmAssignmentLeave(() -> acceptIntent(intent));
        } else acceptIntent(intent);
    }

    private void acceptIntent(Intent intent) {
        if (recoveredView != null) restoreAgendaPosition();
        updatePosition = null;
        setIntent(intent);
        handleIntent(intent);
        render(false);
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        render(true);
        if (intakePage() && intakePreview != null) revealIntakePreview();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (isFinishing() || isDestroyed()) return;
        if (!onboardingActive) {
            if (hasFocus) {
                showWidgetRecommendation();
                showUpdateIfReady();
            }
            return;
        }
        if (!hasFocus) {
            guidePaused = true;
            hideGuideOverlay();
            return;
        }
        // Focus returns after an in-app dialog closes; re-measure against the real state instead
        // of guessing that the dialog advanced the guide.
        main.post(() -> {
            if (!onboardingActive || isFinishing() || isDestroyed()) return;
            guidePaused = false;
            updateGuideOverlay();
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        var position = recoveredView == null ? agendaPosition() : recoveredView.previous();
        out.putLong("openedId", position.opened());
        // The OS owns the open picker. Save only its assignment owner, not the
        // result or temporary URI grants; Android will return those separately.
        var picker = summaryFilePicker;
        var owner = restoredSummaryPicker;
        if (picker != null && picker.answer() == summaryAnswer && picker.generation() == summaryAnswer.generation) {
            owner = SummaryAttachmentOwner.identified(summaryAnswer.id, summaryAnswer.assignment);
        }
        if (owner != null && !position.settings() && recoveredView == null && owner.id() == position.opened()) {
            var pending = new Bundle();
            pending.putLong("id", owner.id());
            pending.putString("assignment", owner.assignment());
            out.putBundle("summaryAttachmentPicker", pending);
        }
        out.putBoolean("onboardingActive", onboardingActive);
        out.putBoolean("onboardingReplay", guideReplay);
        if (guide != null) out.putString("onboardingStep", app.easyddl.core.OnboardingState.write(guide.step()));
        if (assignmentPane != null && assignmentInformation) out.putBoolean("assignmentInformation", true);
        out.putBoolean("settings", position.settings());
        out.putBoolean("sourcesOpen", sourcesOpen);
        out.putString("sourceCheckFeedback", sourceCheckFeedback);
        out.putBoolean("intakeOpen", intakeOpen);
        out.putBoolean("reminderPermissionRequested", reminderPermissionRequested);
        out.putString("intakeDraft", intakeDraft);
        out.putBoolean("intakeUseModel", intakeUseModel);
        if (intakeFollowUp != null) out.putBundle("intakeFollowUp", intakeFollowUp.save());
        var intakeMessages = new ArrayList<String>();
        var intakeReplies = new ArrayList<String>();
        for (var turn : intakeConversation.turns()) {
            intakeMessages.add(turn.message());
            intakeReplies.add(turn.reply());
        }
        out.putStringArrayList("intakeMessages", intakeMessages);
        out.putStringArrayList("intakeReplies", intakeReplies);
        out.putString("intakeMessage", intakeMessage);
        out.putBoolean("intakeNeedsModel", intakeNeedsModel);
        out.putBoolean("intakeReplyExpected", intakeReplyExpected);
        out.putBoolean("intakePreviewLost", intakePreview != null);
        out.putBoolean("intakeApplying", applyingIntakePreview);
        out.putBoolean("intakeRequestPending", intakeRequest != null || intakeCampus != null);
        if (source != null) out.putString("source", source.name());
        out.putString("query", agendaSearch.text());
        out.putBoolean("agendaSearchExpanded", agendaSearch.expanded());
        out.putInt("inboxScroll", position.homeScroll());
        out.putInt("axisScroll", position.axis());
        out.putInt("itemLimit", position.limit());
        out.putLong("expandedOriginals", position.originals());
        out.putInt("screenScroll", position.screenScroll());
        if (position.day() != null) out.putString("dayFilter", position.day().toString());
        if (updatePosition != null && openedId >= 0) {
            var update = new Bundle();
            update.putLong("item", updatePosition.itemId());
            update.putInt("index", updatePosition.index());
            update.putInt("offset", updatePosition.offset());
            out.putBundle("updatePosition", update);
        }
        var timelineReturn = recoveredView == null && updatePosition == null && !settingsOpen
                ? timelineDetailMotion.returnFor(position.opened()) : null;
        if (timelineReturn != null) {
            var savedReturn = new Bundle();
            savedReturn.putLong("id", timelineReturn.id());
            savedReturn.putInt("scrollY", timelineReturn.scrollY());
            savedReturn.putBoolean("keyboardFocus", timelineReturn.keyboardFocus());
            out.putBundle("timelineDetailReturn", savedReturn);
        }
        if (namedNotificationCheck != null) namedNotificationCheck.save(out);
    }

    @Override protected void onResume() {
        super.onResume();
        updates.resume();
        guidePaused = false;
        resumed = true;
        IntakeCheckAll.observe(report -> {
            if (isFinishing() || isDestroyed()) return;
            sourceCheckFeedback = report.feedback();
            if (sourcePage()) render(true);
        });
        if (sourceCheckFeedback.isEmpty()) sourceCheckFeedback = IntakeCheckAll.lastFeedback();
        if (preferences.capturing() && !NotificationCapture.isConnected()) refreshNotificationConnection();
        render(true);
        checkWidgetRecommendation();
        main.post(deadlineClock);
        if (namedNotificationCheck != null) namedNotificationCheck.resume();
        courseAnswersChanged.run();
        Reminders.restore(this);
        CourseSyncJob.schedule(this);
        if (deviceSync != null) deviceSync.restore();
    }

    private void showUpdateIfReady() {
        if (resumed && !onboardingActive && !settingsOpen && hasWindowFocus() && !isFinishing()
                && !isDestroyed() && widgetRecommendation == null && assignmentPane == null
                && (summaryAnswer == null || !summaryAnswer.input.hasFocus())) {
            updates.showNotice(ui);
        }
    }

    /** A failed durable write keeps the guide active instead of pretending setup finished. */
    private boolean completeOnboarding() {
        if (!guideReplay && !preferences.markOnboardingCompleted()) {
            toast("无法保存首次使用状态，暂时不能完成引导。");
            return false;
        }
        if (!guideReplay) preferences.setOnboardingInProgress(false);
        onboardingActive = false;
        guide = null;
        guideReplay = false;
        hideGuideOverlay();
        return true;
    }

    private void finishOnboarding(Runnable action) {
        if (!onboardingActive) return;
        boolean firstUse = !guideReplay;
        if (!completeOnboarding()) return;
        render(false);
        if (firstUse) checkWidgetRecommendation();
        if (action != null) action.run();
        else main.post(this::showUpdateIfReady);
    }

    /** Demo rows are not proof: only genuinely imported items advance or count as setup. */
    private List<InboxStore.Entry> guideItems() {
        // Stream.toList() is API 33+; API 29 runs this on every first-use render.
        return store.all().stream().filter(entry -> !entry.demo())
                .collect(java.util.stream.Collectors.toList());
    }

    private app.easyddl.core.OnboardingState.Evidence guideEvidence() {
        return new app.easyddl.core.OnboardingState.Evidence(
                !guideItems().isEmpty(),
                DeadlineWidget.placed(this),
                Reminders.notificationState(this) == Reminders.NotificationState.ALLOWED);
    }

    private app.easyddl.core.OnboardingState.Summary guideSummary() {
        var items = guideItems();
        long nearest = Long.MAX_VALUE;
        for (var entry : items) {
            if (!entry.done() && entry.due() != null && entry.due() < nearest) nearest = entry.due();
        }
        String deadline = nearest == Long.MAX_VALUE ? "" : compactGuideDate(nearest);
        return app.easyddl.core.OnboardingState.summarize(items.size(), deadline,
                DeadlineWidget.placed(this),
                Reminders.notificationState(this) == Reminders.NotificationState.ALLOWED);
    }

    /** Month/day keeps the completion line to two rows at 320dp with large fonts. */
    private String compactGuideDate(long timestamp) {
        String full = Reminders.date(timestamp);
        int space = full.indexOf(' ');
        String date = space < 0 ? full : full.substring(0, space);
        return date.replace("月", "/").replace("日", "");
    }

    private void persistGuideStep() {
        if (guide == null || guideReplay) return;
        if (!preferences.setOnboardingStep(app.easyddl.core.OnboardingState.write(guide.step()))) {
            toast("无法保存引导进度，重启后可能从更早一步继续。");
        }
    }

    private OnboardingSpotlight guideSpotlight() {
        if (guideSpotlight != null) return guideSpotlight;
        guideSpotlight = new OnboardingSpotlight(this, ui, root, new OnboardingSpotlight.Callbacks() {
            @Override public void demo() { finishOnboarding(MainActivity.this::loadDemo); }

            @Override public void connect() {
                if (firstCourseEmpty && firstCourseButton != null && firstCourseButton.isEnabled())
                    firstCourseButton.performClick();
                else addCourseHomework(IntakeConnections.Course.UCAS);
            }
            @Override public void back() {
                if (guide == null) return;
                if (guide.step() == app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK) {
                    finishOnboarding(null);
                    return;
                }
                guide.back(guideEvidence());
                persistGuideStep();
                appliedGuideStep = null;
                settingsOpen = guide.step() == app.easyddl.core.OnboardingState.Step.DESKTOP_CARD
                        || guide.step() == app.easyddl.core.OnboardingState.Step.REMINDER;
                render(false);
            }

            @Override public void skip() { finishOnboarding(null); }

            @Override public void beforeTarget() {
                // The real control may open an import panel, the widget picker or a system
                // permission dialog; hide the dim layer first so nothing is stacked on it.
                guidePaused = true;
                hideGuideOverlay();
                main.postDelayed(() -> {
                    if (!onboardingActive || isFinishing() || isDestroyed() || !hasWindowFocus()) return;
                    guidePaused = false;
                    updateGuideOverlay();
                }, 650);
            }

            @Override public void primary() {
                if (guide == null) return;
                if (guide.step() == app.easyddl.core.OnboardingState.Step.DONE) {
                    finishOnboarding(null);
                    return;
                }
                var evidence = guideEvidence();
                if (guideReplay) guide.skip();
                else if (!guide.advance(evidence)) guide.skip();
                persistGuideStep();
                appliedGuideStep = null;
                settingsOpen = guide.step() == app.easyddl.core.OnboardingState.Step.DESKTOP_CARD
                        || guide.step() == app.easyddl.core.OnboardingState.Step.REMINDER;
                render(false);
            }
        });
        if (guideSpotlight.getParent() == null) {
            View content = findViewById(android.R.id.content);
            if (content instanceof ViewGroup group) {
                group.addView(guideSpotlight, new FrameLayout.LayoutParams(-1, -1));
            }
        }
        return guideSpotlight;
    }

    private void hideGuideOverlay() {
        if (guideSpotlight != null) guideSpotlight.pause();
    }

    /**
     * Keeps the spotlight over the real controls. The step advances only on real evidence; a
     * failed permission or an unplaced widget stays on its step and the completion copy says so.
     */
    private void updateGuideOverlay() {
        if (!onboardingActive || guide == null || isFinishing() || isDestroyed()) {
            hideGuideOverlay();
            return;
        }
        if (guidePaused || intakePage() || openedId >= 0) {
            hideGuideOverlay();
            return;
        }
        if (!guideReplay) {
            var next = guide.afterRefresh(guideEvidence());
            if (next != guide.step()) {
                guide = new app.easyddl.core.OnboardingState(next);
                persistGuideStep();
                appliedGuideStep = null;
            }
        }
        boolean wantsSettings = guide.step() == app.easyddl.core.OnboardingState.Step.DESKTOP_CARD
                || guide.step() == app.easyddl.core.OnboardingState.Step.REMINDER;
        if (settingsOpen != wantsSettings) {
            if (guideNavigating) return;
            guideNavigating = true;
            settingsOpen = wantsSettings;
            sourcesOpen = false;
            intakeOpen = false;
            openedId = -1;
            render(false);
            guideNavigating = false;
            return;
        }
        attachGuideOverlay();
    }

    private void attachGuideOverlay() {
        var view = guideSpotlight();
        var step = guide.step();
        View target = guideTarget(step);
        view.setSafeInsets(root.getPaddingLeft(), root.getPaddingTop(), root.getPaddingRight(), root.getPaddingBottom());
        boolean changed = appliedGuideStep != step;
        boolean firstShow = view.getVisibility() != View.VISIBLE;
        appliedGuideStep = step;
        if (changed || firstShow) {
            var summary = guideSummary();
            String primary = guidePrimaryLabel(step);
            switch (step) {
                case ADD_HOMEWORK -> view.welcome(firstCourseEmpty && firstCourseButton != null
                        ? firstCourseButton.getText().toString() : app.easyddl.core.GuideLight.CONNECT,
                        guideReplay || guideEvidence().satisfies(step));
                case DESKTOP_CARD -> view.stage("开启桌面小组件",
                        "把最近的截止时间放到桌面，随时看还剩多久。",
                        target, null, true, primary);
                case REMINDER -> view.stage("设置系统提醒",
                        "允许发送通知后，系统会在截止前提醒你。这项权限不读取群消息。",
                        target, null, true, primary);
                case DONE -> view.stage("最近截止",
                        summary.completionText(),
                        target, null, true, "完成");
            }
            if (firstShow) view.start();
            else view.resume();
        } else {
            view.setTarget(target);
            view.remeasure();
        }
        if (target != null && step != app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK)
            target.post(() -> revealGuideTarget(target));
    }

    private String guidePrimaryLabel(app.easyddl.core.OnboardingState.Step step) {
        if (step == app.easyddl.core.OnboardingState.Step.DONE) return "完成";
        if (guideReplay) return "继续";
        var evidence = guideEvidence();
        if (evidence.satisfies(step)) return "继续";
        if (step == app.easyddl.core.OnboardingState.Step.REMINDER
                && Reminders.notificationState(this) != Reminders.NotificationState.ALLOWED) {
            return "暂不开启";
        }
        return null;
    }

    private View guideTarget(app.easyddl.core.OnboardingState.Step step) {
        return switch (step) {
            case ADD_HOMEWORK -> firstCourseEmpty && firstCourseButton != null
                    ? firstCourseButton : visibleNearest();
            case DESKTOP_CARD -> guideWidgetButton != null ? guideWidgetButton : visibleNearest();
            case REMINDER -> guideReminderButton != null ? guideReminderButton : visibleNearest();
            case DONE -> visibleNearest();
        };
    }

    private View visibleNearest() {
        if (nearestDeadline != null && nearestDeadline.getVisibility() == View.VISIBLE) {
            return nearestDeadline;
        }
        if (firstCourseEmpty && firstCourseButton != null) return firstCourseButton;
        return timeline;
    }

    private void revealGuideTarget(View target) {
        if (scroll == null || target == null || !target.isAttachedToWindow()) return;
        if (!(scroll.getChildAt(0) instanceof ViewGroup content)) return;
        var bounds = new Rect();
        target.getDrawingRect(bounds);
        try {
            content.offsetDescendantRectToMyCoords(target, bounds);
        } catch (IllegalArgumentException outside) {
            return;
        }
        int viewport = scroll.getHeight();
        if (viewport <= 0) return;
        // Absolute content coordinates make this idempotent even when several renders schedule
        // the reveal before the previous smooth scroll finished.
        int desiredTop = Math.max(ui.dp(16), Math.round(viewport * 0.14f));
        int desiredScroll = Math.max(0, Math.min(bounds.top - desiredTop,
                Math.max(0, content.getHeight() - viewport)));
        if (Math.abs(desiredScroll - scroll.getScrollY()) > ui.dp(4)) {
            // Position instantly, before the card is measured: a smooth scroll would keep moving
            // the card (and its 48dp buttons) under a fast first tap.
            scroll.scrollTo(0, desiredScroll);
        }
        scroll.postDelayed(() -> {
            if (guideSpotlight != null && guideSpotlight.getVisibility() == View.VISIBLE) guideSpotlight.remeasure();
        }, 120);
    }

    private void replayGuide() {
        if (!onboardingActive) {
            onboardingActive = true;
            guideReplay = true;
            guide = new app.easyddl.core.OnboardingState(app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK);
            appliedGuideStep = null;
            settingsOpen = false;
            sourcesOpen = false;
            intakeOpen = false;
            openedId = -1;
            render(false);
        }
    }

    @Override protected void onPause() {
        IntakeCheckAll.clearObserver();
        if (summaryAnswer != null) summaryAnswer.persist(List.of());
        // System permission dialogs, the widget picker and course login pause the guide instead
        // of stacking another dim layer over them.
        if (onboardingActive) {
            guidePaused = true;
            hideGuideOverlay();
        }
        resumed = false;
        updates.pause();
        main.removeCallbacks(deadlineClock);
        if (assignmentPane != null) assignmentPane.foreground(false);
        super.onPause();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == FeedbackDialog.PICK_IMAGES) {
            if (feedback != null) feedback.picked(result, data);
            return;
        }
        if (request == CourseMediaViews.SAVE_DOCUMENT) {
            courseMedia.saveResult(result, data);
            return;
        }
        if (request == PICK_SUMMARY_FILES) {
            finishSummaryAttachmentPick(result, data);
            return;
        }
        if (request == CourseAssignmentPane.PICK_FILE) {
            if (assignmentPane != null) assignmentPane.fileResult(result, data);
            return;
        }
        if (request == CourseInlineDraftEditor.PICK_FILE) {
            if (assignmentPane != null) assignmentPane.inlineFileResult(result, data);
            return;
        }
        if (request == NAMED_NOTIFICATION_PERMISSION) {
            if (namedNotificationCheck != null) namedNotificationCheck.permissionReturned();
            return;
        }
        if (request == LinkRouter.COURSE_RECOVERY) {
            if (result == RESULT_OK && data != null) main.post(() -> showCourseRecovery(data));
            return;
        }
        if (request == REMINDER_SETTINGS) {
            Reminders.schedule(this);
            if (settingsOpen) render(true);
            return;
        }
    }

    private void showCourseRecovery(Intent data) {
        if (isDestroyed() || isFinishing()) return;
        var rule = preferences.rule();
        String providerName = data.getStringExtra(CoursePageActivity.CONNECT);
        var provider = java.util.Arrays.stream(Provider.values()).filter(value -> value.name().equals(providerName)).findFirst().orElse(null);
        if (provider == null || !CourseSync.needed(rule, provider)
                || !CourseProgress.scope(rule, provider).equals(data.getStringExtra(CoursePageActivity.RECOVERY_SCOPE))) return;
        String recovered = data.getStringExtra(CoursePageActivity.RECOVERED);
        var result = recovered == null ? null : AgendaSelection.stored(recovered);
        if (result == null) return;
        var items = result.targets(store::rememberedEntry, InboxStore.Entry::id);
        var feedback = CourseRecoveryFeedback.of(result.refs().size(), items.size());
        if (feedback.kind() == CourseRecoveryFeedback.Kind.NO_CHANGES) {
            toast(provider.label + " · " + feedback.message());
            return;
        }
        if (feedback.kind() == CourseRecoveryFeedback.Kind.NOT_AVAILABLE) {
            new AlertDialog.Builder(this).setTitle(provider.label + " · 补查结果暂不可打开")
                    .setMessage(feedback.message()).setPositiveButton("关闭", null).show();
            return;
        }
        if (openedId > 0 && items.stream().anyMatch(item -> item.id() == openedId)) {
            render(true);
            toast(provider.label + " · 已补齐这项作业的来源");
            return;
        }
        new AlertDialog.Builder(this).setTitle(provider.label + " · " + SourceCoverage.HEADING)
                .setMessage(feedback.message()).setNegativeButton("关闭", null)
                .setPositiveButton(AgendaSelection.VIEW_RECOVERED, (dialog, choice) -> {
                    if (!showRecovered(result.refs())) toast(AgendaSelection.RECOVERED_MISSING);
                }).show();
    }

    @Override protected void onStop() {
        stopAssignmentContent();
        if (courseDiscovery != null) courseDiscovery.close();
        courseDiscovery = null;
        checkingCourse = null;
        answerLookup++;
        resolvingAnswer = false;
        CourseSyncJob.endInteractive(this, this);
        super.onStop();
    }

    @Override protected void onDestroy() {
        timelineDetailMotion.clear();
        updates.close();
        if (feedback != null) feedback.close();
        if (guideSpotlight != null) {
            guideSpotlight.dispose();
            guideSpotlight = null;
        }
        courseMedia.close();
        cancelIntakeRequest();
        if (summaryLeavePrompt != null) summaryLeavePrompt.dismiss();
        if (assignmentPane != null) assignmentPane.close();
        if (summaryAnswer != null) {
            summaryAnswer.persist(List.of());
            summaryAnswer.release();
        }
        if (namedNotificationCheck != null) namedNotificationCheck.cancel();
        InboxStore.unsubscribe(changes);
        if (deviceSync != null) deviceSync.unsubscribe(syncChanges);
        courses.unobserve(courseStateChanged);
        main.removeCallbacks(courseAnswersChanged);
        courseAnswerUpdates.clear();
        main.removeCallbacks(refresh);
        main.removeCallbacks(readWidgetRecommendation);
        if (widgetRecommendation != null) widgetRecommendation.dismiss();
        executor.shutdown();
        draftReader.shutdownNow();
        courseDrafts.close();
        store.close();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (onboardingActive && guide != null) {
            if (guide.step() == app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK) {
                finishOnboarding(null);
            } else {
                guide.back(guideEvidence());
                persistGuideStep();
                appliedGuideStep = null;
                settingsOpen = guide.step() == app.easyddl.core.OnboardingState.Step.DESKTOP_CARD
                        || guide.step() == app.easyddl.core.OnboardingState.Step.REMINDER;
                render(false);
            }
            return;
        }
        confirmAssignmentLeave(this::goBack);
    }

    private void goBack() {
        if (updatePosition != null && openedId >= 0) {
            var position = new AgendaUpdate.Position(openedId, updatePosition.index(), updatePosition.offset());
            updatePosition = null;
            openedId = -1;
            navigate();
            showUpdatesAt(position);
        } else if (recoveredView != null && openedId < 0) {
            restoreAgendaPosition();
            navigate();
        } else if (settingsOpen || openedId >= 0) {
            var origin = timelineDetailMotion.takeReturn(settingsOpen ? -1 : openedId);
            if (origin != null) restoreScroll = origin.scrollY();
            settingsOpen = false;
            openedId = -1;
            navigate();
            restoreTimelinePosition(origin);
        } else if (intakePage() && intakePreview != null) {
            adjustIntakePreview(false);
        } else if (intakeOpen || sourcesOpen) {
            openItemsPage();
        } else {
            super.onBackPressed();
        }
    }

    private enum IncomingRoute { MAIN, SHARE, WIDGET, REMINDER, IGNORE }

    private static IncomingRoute incomingRoute(Intent intent) {
        if (intent == null) return IncomingRoute.IGNORE;
        String action = intent.getAction();
        if (DeadlineWidget.OPEN.equals(action)) return IncomingRoute.WIDGET;
        if (Intent.ACTION_SEND.equals(action)) {
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            return "text/plain".equals(intent.getType()) && text != null && !text.toString().isBlank()
                    ? IncomingRoute.SHARE : IncomingRoute.IGNORE;
        }
        if ((action == null || Intent.ACTION_MAIN.equals(action)) && intent.hasExtra(Reminders.OPEN_ENTRY)
                && intent.getLongExtra(Reminders.OPEN_ENTRY, -1) > 0) {
            return IncomingRoute.REMINDER;
        }
        return Intent.ACTION_MAIN.equals(action) ? IncomingRoute.MAIN : IncomingRoute.IGNORE;
    }

    private void handleIntent(Intent intent) {
        // Only a recognized deep link may pass the first-use guide.
        var route = incomingRoute(intent);
        if (route == IncomingRoute.IGNORE || route == IncomingRoute.MAIN) return;
        if (route == IncomingRoute.WIDGET || route == IncomingRoute.REMINDER) timelineDetailMotion.clear();
        if (onboardingActive) completeOnboarding();
        if (route == IncomingRoute.WIDGET) {
            openDeadlineWidget(intent);
        } else if (route == IncomingRoute.SHARE) {
            CharSequence share = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
            getWindow().getDecorView().post(() -> importDialog(share == null ? "" : share.toString(), subject));
            setIntent(new Intent(this, MainActivity.class));
        } else if (route == IncomingRoute.REMINDER) {
            settingsOpen = false;
            long target = intent.getLongExtra(Reminders.OPEN_ENTRY, -1);
            var entry = target < 0 ? null : store.findOrMerged(target);
            completionAnchor = null;
            restoreScroll = -1;
            if (entry == null) {
                openedId = -1;
                toast("这条事项已变化或已移除，请重新打开事项或查询");
            } else {
                openedId = entry.id();
                rememberOpened(openedId);
            }
        }
    }

    private void openDeadlineWidget(Intent intent) {
        var ref = DeadlineWidget.reference(intent);
        var item = ref == null ? null : store.rememberedEntry(ref);
        leaveIntake();
        settingsOpen = false;
        sourcesOpen = false;
        openedId = item == null ? -1 : item.id();
        assignmentInformation = false;
        completionAnchor = null;
        dayFilter = null;
        agendaSearch = AgendaSearchState.closed();
        restoreScroll = -1;
        if (item != null) rememberOpened(item.id());
        else toast("这条事项已变化或已移除，请重新打开事项或查询");
        setIntent(new Intent(this, MainActivity.class));
    }

    private void rememberOpened(long id) {
        preferences.rememberOpened(store.itemRef(id), System.currentTimeMillis());
    }

    private void openDetails(long id) {
        switchDetails(id, () -> showDetails(id, null));
    }

    // The two-argument entry comes from a timeline row, even when it has no completion neighbor.
    private void openDetails(long id, CompletionAnchor anchor) {
        var originalTimeline = timeline;
        var originalScroll = scroll;
        View row = originalTimeline == null ? null : originalTimeline.findViewWithTag(id);
        if (originalScroll == null || row == null || row.getParent() != originalTimeline || openedId >= 0
                || settingsOpen || recoveredView != null || updatePosition != null) {
            switchDetails(id, () -> showDetails(id, anchor));
            return;
        }
        switchDetails(id, () -> {
            if (timeline != originalTimeline || scroll != originalScroll || openedId >= 0
                    || row.getParent() != originalTimeline) return;
            int offset = originalScroll.getScrollY();
            boolean keyboardFocus = row.hasFocus() && !row.isInTouchMode();
            showDetails(id, anchor);
            if (openedId == id) timelineDetailMotion.enter(id, offset, keyboardFocus, scroll,
                    ui.style.motion(), ui.dp(4));
        });
    }

    private void restoreTimelinePosition(TimelineDetailReturn origin) {
        if (origin == null || timeline == null || scroll == null) return;
        var target = scroll;
        var list = timeline;
        Runnable restore = () -> {
            if (scroll != target || timeline != list || openedId >= 0) return;
            target.scrollTo(0, origin.scrollY());
            if (!origin.keyboardFocus()) return;
            View row = list.findViewWithTag(origin.id());
            if (row == null || row.getParent() != list || !row.isShown()) return;
            int y = rowViewportY(target, row);
            if (origin.restoreFocus(row.isInTouchMode(), y < target.getHeight() && y + row.getHeight() > 0)) row.requestFocus();
        };
        if (target.isLaidOut()) target.post(restore);
        else target.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int left, int top, int right, int bottom,
                                                 int oldLeft, int oldTop, int oldRight, int oldBottom) {
                target.removeOnLayoutChangeListener(this);
                target.post(restore);
            }
        });
    }

    private void switchDetails(long id, Runnable open) {
        if (openedId != id) confirmAssignmentLeave(open);
        else open.run();
    }

    private void confirmAssignmentLeave(Runnable leave) {
        if (summaryLeavePrompt != null) return;
        if (assignmentPane != null && assignmentPane.hasDeliveredSummary()) {
            assignmentPane.confirmLeave(leave);
            return;
        }
        if (summaryAnswer != null && summaryAnswer.dirty()) {
            var answer = summaryAnswer;
            boolean saved = answer.persist(List.of());
            String detail = saved ? "离开后可返回这项作业继续编辑本机草稿。" : "本机草稿暂时无法保存。";
            if (saved && answer.readingFiles > 0) detail = "附件仍在读取。已保存的部分可以继续编辑。";
            var prompt = new AlertDialog.Builder(this).setTitle("作答未提交")
                    .setMessage(detail)
                    .setNegativeButton("继续作答", null)
                    .setPositiveButton("离开", (dialog, which) -> leave.run())
                    .setNeutralButton("删除草稿", (dialog, which) -> {
                        answer.discard();
                        leave.run();
                    }).create();
            summaryLeavePrompt = prompt;
            prompt.setOnDismissListener(dialog -> summaryLeavePrompt = null);
            prompt.show();
        } else if (assignmentPane != null) assignmentPane.confirmLeave(leave);
        else leave.run();
    }

    private void showDetails(long id, CompletionAnchor anchor) {
        timelineDetailMotion.clear();
        openedId = id;
        completionAnchor = anchor;
        settingsOpen = false;
        rememberOpened(id);
        render(false);
    }

    private void navigate() {
        var previous = activeNav;
        render(false);
        if (activeNav != null && !activeNav.sameDestination(previous)) activeNav.arrive();
    }

    private AgendaPosition agendaPosition() {
        return new AgendaPosition(openedId, settingsOpen, dayFilter, axisScroll, inboxScroll,
                scroll == null ? inboxScroll : scroll.getScrollY(), itemLimit, expandedOriginals);
    }

    private boolean showRecovered(List<AgendaSelection.Ref> refs) {
        var selection = new AgendaSelection(refs);
        if (selection.targets(store::rememberedEntry, InboxStore.Entry::id).isEmpty()) return false;
        recoveredView = recoveredView == null
                ? new RecoveredView(selection, agendaPosition(), openedId < 0 ? null : store.itemRef(openedId))
                : new RecoveredView(selection, recoveredView.previous(), recoveredView.previousItem());
        openedId = -1;
        settingsOpen = false;
        dayFilter = null;
        axisScroll = -1;
        inboxScroll = 0;
        itemLimit = 60;
        navigate();
        return true;
    }

    private void restoreAgendaPosition() {
        var previous = recoveredView.previous();
        var priorItem = recoveredView.previousItem() == null ? null : store.rememberedEntry(recoveredView.previousItem());
        recoveredView = null;
        openedId = priorItem == null ? previous.opened() : priorItem.id();
        settingsOpen = previous.settings();
        dayFilter = previous.day();
        axisScroll = previous.axis();
        inboxScroll = previous.homeScroll();
        itemLimit = previous.limit();
        expandedOriginals = priorItem != null && previous.originals() == previous.opened() ? priorItem.id() : previous.originals();
        restoreScroll = previous.screenScroll();
    }

    private static String completionLabel(boolean done) {
        return done ? "恢复待处理" : "标记已处理";
    }

    /**
     * Completes or restores the open item through the shared status action, so the fresh read and
     * stale check are the same as batch processing. The button reports a busy state before the
     * synchronous local write, and the applied change offers a single undo that re-reads targets.
     */
    private void toggleStatus(InboxStore.Entry entry, Button button) {
        boolean done = !entry.done();
        String key = "status:" + entry.id();
        if (!actions.begin(key)) return;
        var edit = new AgendaStatus(done, null);
        var ref = store.itemRef(entry.id());
        var target = ref == null ? null : store.statusTarget(ref);
        if (target == null || !edit.applies(target)) {
            actions.end(key);
            toast(AgendaSelection.STALE);
            return;
        }
        button.setEnabled(false);
        button.setText(done ? "正在标记…" : "正在恢复…");
        boolean failed = false;
        boolean applied = false;
        try { applied = store.applyStatus(List.of(target), edit); }
        catch (RuntimeException unavailable) { failed = true; }
        finally { actions.end(key); }
        if (!applied) {
            button.setEnabled(true);
            button.setText(completionLabel(!done));
            toast(failed ? "无法保存这次更改，请重试。" : AgendaSelection.STALE);
            return;
        }
        var undoRefs = List.of(target.ref());
        if (done && updatePosition == null) {
            var anchor = recoveredView == null && completionAnchor != null && completionAnchor.opened() == entry.id()
                    ? completionAnchor : null;
            openedId = -1;
            render(false, anchor);
        } else {
            render(!done);
        }
        offerUndo(edit.applied(1), edit.undoLabel(), () -> undoStatus(undoRefs, edit));
    }

    /** Undo re-projects the current targets; the preview's old snapshots are never reused. */
    private void undoStatus(List<AgendaSelection.Ref> refs, AgendaStatus edit) {
        String key = "undo:status";
        if (!actions.begin(key)) return;
        try {
            var reverse = edit.reverse();
            var fresh = new ArrayList<AgendaStatus.Target>();
            for (var ref : refs) {
                var target = store.statusTarget(ref);
                if (target != null && reverse.applies(target)) fresh.add(target);
            }
            if (fresh.isEmpty() || !store.applyStatus(fresh, reverse)) {
                dismissUndo();
                toast(AgendaSelection.STALE);
                return;
            }
            dismissUndo();
            toast(reverse.undoApplied(fresh.size()));
            render(true);
        } catch (RuntimeException unavailable) {
            toast("无法保存这次更改，请重试。");
        } finally {
            actions.end(key);
        }
    }

    private void offerUndo(String message, String action, Runnable undo) {
        undoOffer = new UndoOffer(message, action, undo);
        main.removeCallbacks(undoExpiry);
        main.postDelayed(undoExpiry, UNDO_VISIBLE_MILLIS);
        renderUndoBar();
    }

    private void dismissUndo() {
        main.removeCallbacks(undoExpiry);
        undoOffer = null;
        renderUndoBar();
    }

    private void renderUndoBar() {
        if (undoBar != null) {
            if (undoBar.getParent() == root) root.removeView(undoBar);
            undoBar = null;
        }
        var offer = undoOffer;
        if (offer == null || root == null) return;
        var bar = ui.row();
        bar.setPadding(ui.dp(16), ui.dp(4), ui.dp(8), ui.dp(4));
        bar.setBackgroundColor(ui.colors.surface());
        bar.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.weight(bar, ui.text(offer.message(), 13, ui.colors.ink(), false));
        var undo = ui.button(offer.action(), true, view -> {
            var current = undoOffer;
            if (current == null) return;
            dismissUndo();
            current.undo().run();
        });
        undo.setMinimumWidth(ui.dp(72));
        ui.marginButton(bar, undo);
        var footer = ui.column();
        footer.setBackgroundColor(ui.colors.surface());
        ui.line(footer, 0);
        footer.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        undoBar = footer;
        footer.setVisibility(keyboardVisible ? View.GONE : View.VISIBLE);
        int index = bottomNavigation != null && bottomNavigation.getParent() == root
                ? root.indexOfChild(bottomNavigation) : root.getChildCount();
        root.addView(footer, Math.max(0, index));
        ui.reveal(footer, 4);
    }

    private void render(boolean keepScroll) {
        render(keepScroll, null);
    }

    private void render(boolean keepScroll, CompletionAnchor anchor) {
        // A new view tree supersedes any still-running visual transition.
        timelineDetailMotion.cancelAnimation();
        dates.clear();
        displays.clear();
        itemRules = preferences.itemRules();
        itemRoster = itemRules.rules().isEmpty() ? null : CourseChatGroups.roster(this);
        boolean sourcesVisible = sourcePage();
        boolean intakeVisible = intakePage();
        if (!intakeVisible) cancelIntakeRequest();
        boolean home = !settingsOpen && !sourcesVisible && !intakeVisible && openedId < 0;
        if (home || settingsOpen) completionAnchor = null;
        int oldY = restoreScroll >= 0 ? restoreScroll : keepScroll && scroll != null ? scroll.getScrollY() : home ? inboxScroll : 0;
        restoreScroll = -1;
        pendingAxisPosition = null;
        dateScroll = null;
        dateMarkers.clear();
        todayCellLeft = -1;
        InboxStore.Entry entry = openedEntry();
        boolean reading = entry != null && !settingsOpen;
        if (!reading || entry.id() != expandedDraftArchive || !entry.done() && !entry.submitted()) expandedDraftArchive = -1;
        if (summaryAnswer != null && !summaryAnswer.owns(reading ? entry : null)) {
            summaryAnswer.persist(List.of());
            summaryAnswer.release();
            summaryAnswer = null;
        }
        EditText focusedAnswer = reading && summaryAnswer != null && summaryAnswer.input.hasFocus() ? summaryAnswer.input : null;
        keepAssignmentPane(reading ? entry : null);
        loadAssignmentContent(reading && resumed && (assignmentPane == null || assignmentInformation) ? entry : null);
        if (assignmentPane == null) root.removeAllViews();
        else {
            // Leave the live document attached while the surrounding agenda and receipts refresh.
            for (int i = root.getChildCount() - 1; i >= 0; i--) {
                if (root.getChildAt(i) != assignmentPane.view()) root.removeViewAt(i);
            }
        }
        sourceNav = null;
        activeNav = null;
        bottomNavigation = null;
        nearestDeadline = null;
        detailDeadlineCard = null;
        queryReturnButton = null;
        timeline = null;
        inboxSearchBar = null;
        dateTail = null;
        dateLayout = null;
        dateBranchRightEdges = Map.of();

        boolean shortIntake = intakeVisible && getResources().getConfiguration().screenHeightDp < 480;
        LinearLayout masthead = home && recoveredView == null ? homeMasthead() : ui.row();
        masthead.setBackgroundColor(home ? ui.colors.paper() : ui.colors.surface());
        masthead.setPadding(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(6));
        if (recoveredView != null) {
            masthead.addView(ui.button("返回", false, this::onBackPressed));
            var heading = ui.text(AgendaSelection.RECOVERED, 17, ui.colors.ink(), true);
            heading.setPadding(ui.dp(10), 0, 0, 0);
            ui.weight(masthead, heading);
        } else if (openedId >= 0) {
            masthead.addView(ui.button(updatePosition == null ? "返回" : AgendaUpdate.RETURN, false, this::onBackPressed));
            if (assignmentPane == null || assignmentInformation) masthead.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1));
            else {
                var heading = ui.text(title(entry), 16, ui.colors.ink(), true);
                heading.setPaddingRelative(ui.dp(8), 0, 0, 0);
                heading.setMaxLines(2);
                heading.setEllipsize(TextUtils.TruncateAt.END);
                ui.weight(masthead, heading);
            }
            addQueryReturn(masthead);
        } else if (settingsOpen) {
            masthead.addView(ui.quietButton("返回", this::onBackPressed));
            var heading = ui.text("设置", 18, ui.colors.ink(), true);
            heading.setPaddingRelative(ui.dp(SPACING_SMALL), 0, 0, 0);
            ui.heading(heading);
            ui.weight(masthead, heading);
        } else if (intakeVisible && (!intakeConversation.isEmpty() || !intakeMessage.isBlank() || !intakeActions.isEmpty())) {
            masthead.setGravity(Gravity.END);
            masthead.addView(ui.quietButton("新会话", this::newIntakeConversation));
        }
        if (assignmentPane == null) {
            if (masthead.getChildCount() > 0 && !shortIntake) {
                ui.add(root, masthead, 0);
                if (!home) ui.line(root, 0);
                if (home && recoveredView == null) {
                    masthead.setFocusableInTouchMode(true);
                    masthead.requestFocus();
                }
            }
        } else {
            ui.marginButton(masthead, ui.button(assignmentInformation ? "作业" : "事项信息", false,
                    () -> showAssignmentInformation(!assignmentInformation)));
            var header = ui.column();
            ui.add(header, masthead, 0);
            if (!assignmentInformation) addInlineDeadline(header, entry);
            ui.line(header, 0);
            root.addView(header, 0, new LinearLayout.LayoutParams(-1, -2));
            View assignment = assignmentPane.view();
            if (assignment.getParent() == null) root.addView(assignment, new LinearLayout.LayoutParams(-1, 0, 1));
            assignment.setVisibility(assignmentInformation ? View.GONE : View.VISIBLE);
        }
        LinearLayout contents = ui.column();
        int side = ui.dp(ui.style.gap(reading ? 24 : 16));
        contents.setPadding(side, ui.dp(ui.style.gap(reading ? 22 : intakeVisible ? 12 : 8)), side, ui.dp(reading ? 8 : 28));
        var detailActions = reading && (assignmentPane == null || assignmentInformation) ? detail(contents, entry) : null;
        scroll = new ScrollView(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                if ((detailActions != null || intakeVisible || sourcesVisible || settingsOpen)
                        && getChildCount() > 0 && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                    int available = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
                    int columnWidth = Math.max(0, Math.min(ui.dp(ui.style.readingWidth(DETAIL_WIDTH)), available));
                    contents.getLayoutParams().width = columnWidth;
                    if (detailActions != null) detailActions.fit(available, columnWidth - contents.getPaddingLeft() - contents.getPaddingRight());
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        if (assignmentPane != null && !assignmentInformation) scroll.setVisibility(View.GONE);
        scroll.setOnScrollChangeListener((view, x, y, beforeX, beforeY) -> {
            if (home) inboxScroll = y;
            // Keep the spotlight hole glued to the real control while the reveal scroll moves.
            if (onboardingActive && guideSpotlight != null && guideSpotlight.getVisibility() == View.VISIBLE) {
                guideSpotlight.remeasure();
            }
        });
        if (reading) scroll.setBackgroundColor(ui.colors.surface());
        scroll.addView(contents, new ScrollView.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (settingsOpen) settings(contents);
        else if (intakeVisible) {
            if (shortIntake && masthead.getChildCount() > 0) {
                masthead.setBackgroundColor(android.graphics.Color.TRANSPARENT);
                masthead.setPadding(0, 0, 0, 0);
                ui.add(contents, masthead, 0);
            }
            intake(contents);
            intakeEditor = null;
            if (intakePreview == null) {
                var composer = intakeComposer();
                if (shortIntake) {
                    composer.setPadding(0, ui.dp(4), 0, 0);
                    ui.add(contents, composer, SPACING_SMALL);
                } else root.addView(centeredColumn(composer, ui.style.readingWidth(DETAIL_WIDTH)), new LinearLayout.LayoutParams(-1, -2));
            }
        }
        else if (sourcesVisible) showSourceHealth(contents);
        else if (!reading) {
            openedId = -1;
            updatePosition = null;
            inbox(contents);
        }
        if (openedId < 0 && recoveredView == null) {
            var navigation = ui.row();
            navigation.setPadding(ui.dp(12), ui.dp(2), ui.dp(12), ui.dp(2));
            var itemsNav = ui.new PhoneNav("事项", R.drawable.nav_items, home, this::openItemsPage);
            var intakeNav = ui.new PhoneNav("汇入", R.drawable.nav_intake, intakeVisible, this::openIntakePage);
            ui.weight(navigation, itemsNav);
            ui.weight(navigation, intakeNav);
            sourceNav = ui.new PhoneNav("来源", R.drawable.nav_sources, sourcesVisible, this::openSourcesPage);
            ui.weight(navigation, sourceNav);
            activeNav = home ? itemsNav : intakeVisible ? intakeNav : sourcesVisible ? sourceNav : null;
            renderUpdateCount();
            var footer = ui.column();
            footer.setBackgroundColor(ui.colors.surface());
            ui.line(footer, 0);
            ui.add(footer, centeredColumn(navigation, 480), 0);
            bottomNavigation = footer;
            ui.add(root, footer, 0);
            if (Build.VERSION.SDK_INT >= 30) {
                var insets = root.getRootWindowInsets();
                updateNavigationVisibility(insets != null && insets.isVisible(WindowInsets.Type.ime()));
            } else updateLegacyNavigationVisibility();
        }
        ScrollView target = scroll;
        if (focusedAnswer != null && focusedAnswer.isShown()) focusedAnswer.requestFocus();
        root.requestApplyInsets();
        renderUndoBar();
        updateGuideOverlay();
        if (anchor != null) restoreCompletedListPosition(target, anchor, oldY);
        else if (oldY > 0) target.post(() -> target.scrollTo(0, oldY));
    }

    private View centeredColumn(View content, int maximumWidth) {
        var frame = new FrameLayout(this) {
            @Override protected void onMeasure(int width, int height) {
                if (MeasureSpec.getMode(width) != MeasureSpec.UNSPECIFIED) {
                    content.getLayoutParams().width = Math.min(ui.dp(maximumWidth), MeasureSpec.getSize(width));
                }
                super.onMeasure(width, height);
            }
        };
        frame.addView(content, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        return frame;
    }

    @SuppressWarnings("deprecation")
    private void updateLegacyNavigationVisibility() {
        if (bottomNavigation == null) return;
        if (!intakePage() || isInMultiWindowMode()) {
            updateNavigationVisibility(false);
            return;
        }
        var visible = new android.graphics.Rect();
        var display = new android.graphics.Point();
        root.getWindowVisibleDisplayFrame(visible);
        getWindowManager().getDefaultDisplay().getRealSize(display);
        updateNavigationVisibility(visible.height() > 0 && display.y - visible.height() > ui.dp(120));
    }

    private void updateNavigationVisibility(boolean keyboardVisible) {
        this.keyboardVisible = keyboardVisible;
        if (undoBar != null) undoBar.setVisibility(keyboardVisible ? View.GONE : View.VISIBLE);
        if (bottomNavigation == null) return;
        int visibility = keyboardVisible && intakePage() ? View.GONE : View.VISIBLE;
        if (bottomNavigation.getVisibility() != visibility) bottomNavigation.setVisibility(visibility);
    }

    private boolean sourcePage() { return sourcesOpen && !settingsOpen && openedId < 0 && recoveredView == null; }

    private boolean intakePage() { return intakeOpen && !settingsOpen && openedId < 0 && recoveredView == null; }

    private void openItemsPage() {
        if (!settingsOpen && !sourcesOpen && !intakeOpen) return;
        leaveIntake();
        settingsOpen = false;
        sourcesOpen = false;
        navigate();
    }

    private void openSourcesPage() {
        if (sourcePage()) return;
        leaveIntake();
        settingsOpen = false;
        sourcesOpen = true;
        navigate();
    }

    private void openSettingsPage() {
        if (settingsOpen) return;
        settingsOpen = true;
        navigate();
    }

    private void openSyncSettings() {
        openSettingsPage();
        var card = root.findViewWithTag(SyncSettings.CARD_TAG);
        if (card != null) card.post(() -> card.requestRectangleOnScreen(
                new android.graphics.Rect(0, 0, card.getWidth(), card.getHeight()), true));
    }

    private void showSourceHealth(LinearLayout body) {
        SourceHealthScreen.add(ui, body, SourceHealthScreen.read(this), store.updateCount(), IntakeCheckAll.checking(), sourceCheckFeedback,
                new SourceHealthScreen.Actions(this::checkAllSources, () -> {
                    if (store.updateCount() == 0) toast("暂无更新");
                    else showUpdates();
                }, this::openSettingsPage, this::recoverSource, this::showCourseDeadlineReview, this::openCourseCoverage));
    }

    private void showCourseDeadlineReview(Provider provider) {
        List<CourseDeadlineReview.Gap> gaps;
        try { gaps = store.courseDeadlineGaps(provider, System.currentTimeMillis()); }
        catch (android.database.sqlite.SQLiteException unavailable) {
            toast("暂时无法读取作业截止时间。");
            return;
        }
        if (gaps.isEmpty()) {
            render(true);
            toast(CourseDeadlineReview.CLEAR);
            return;
        }
        chooseItem(CourseDeadlineReview.choices(gaps), provider.label + " · " + CourseDeadlineReview.HEADING,
                gap -> "\n" + gap.reason().label, gap -> openAnswerDetails(gap.ref(), null));
    }

    private void recoverSource(SourceHealthScreen.Row row) {
        var action = row.recovery();
        if (action == null) return;
        switch (action.kind()) {
            case COURSE -> {
                var provider = Provider.valueOf(action.key());
                if (courses.sourceHealth(provider, preferences.rule()).active()) LinkRouter.connect(this, provider);
                else render(true);
            }
            case CHAT -> showNamedSourceCoverage(SourceCoverage.Named.chatNotifications(Intake.Source.valueOf(action.key())), null, false, true);
            case APP -> showNamedSourceCoverage(new SourceCoverage.Named(Intake.Source.APP, action.key(), row.label()), null, false, true);
            case NOTIFICATIONS -> showSourceCoverage(new SourceCoverage.Query(Set.of(SourceCoverage.Target.NOTIFICATIONS), true));
            case WEB -> showNamedWebCoverage(new SourceCoverage.Named(Intake.Source.IMPORT, action.key(), row.label()), true);
            case PENDING_WEB -> preferences.pendingWebsites().stream().filter(site -> site.id().equals(action.key())).findFirst()
                    .ifPresentOrElse(this::correctPendingWebsite, () -> render(true));
            case CALENDAR_ADDRESS -> {
                if (preferences.calendarAddressPending()) editSourceAddress(true);
                else render(true);
            }
        }
    }

    private void checkAllSources() {
        if (!IntakeCheckAll.start(this)) return;
        sourceCheckFeedback = "";
        if (sourcePage()) render(true);
    }

    private void addInlineDeadline(LinearLayout header, InboxStore.Entry entry) {
        var date = displayedDeadline(entry);
        if (date == null && !dateUnconfirmed(entry)) return;
        var status = deadlineStatus(entry, point(entry));
        var card = ui.column();
        card.setPadding(ui.dp(18), 0, ui.dp(18), ui.dp(7));
        if (date == null) ui.add(card, ui.deadlineText(Timeline.WAITING_FOR_DATE, 12, status, historical(entry), false), 0);
        else if (getResources().getConfiguration().screenHeightDp < 420) {
            var text = DeadlinePresentation.card(date, System.currentTimeMillis(), ZoneId.systemDefault(), false).time();
            ui.add(card, ui.deadlineText(text + " 截止", 12, status, historical(entry), false), 0);
        } else ui.add(card, knownDeadline(entry, "", status,
                status == Timeline.DeadlineStatus.PAST && !courseAction(entry).isEmpty()), 0);
        ui.add(header, card, 0);
    }

    private InboxStore.Entry openedEntry() {
        if (openedId < 0) return null;
        var entry = store.find(openedId);
        if (entry != null) return entry;
        var opened = preferences.recentlyOpened();
        if (opened == null || opened.ref().id() != openedId) return null;
        entry = store.rememberedEntry(opened.ref());
        if (entry != null) openedId = entry.id();
        return entry;
    }

    private void finishSummaryAttachmentPick(int result, Intent data) {
        var picker = summaryFilePicker;
        var restored = restoredSummaryPicker;
        // Consume the request on cancellation or mismatch too.
        summaryFilePicker = null;
        restoredSummaryPicker = null;
        if (result != RESULT_OK || data == null) return;
        var selected = CourseDraftAttachments.selected(data.getClipData(), data.getData());
        if (selected.isEmpty()) return;

        if (picker != null) {
            if (picker.answer() != summaryAnswer || picker.generation() != summaryAnswer.generation) return;
        } else {
            if (restored == null || settingsOpen || recoveredView != null || openedId != restored.id()) return;
            var entry = store.find(openedId);
            if (entry == null || !restored.matches(entry.id(), CourseLinks.assignmentKey(entry.link()),
                    CourseAssignmentPane.supports(entry) && !entry.done() && !entry.submitted())) return;
            // Pending activity results can arrive before onResume builds the detail views.
            if (summaryAnswer == null) summaryAnswer = new SummaryAnswer(entry);
            else if (!restored.matches(summaryAnswer.id, summaryAnswer.assignment, summaryAnswer.generation == 0)) return;
        }
        summaryAnswer.addFiles(selected, null, (data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
    }

    private void keepAssignmentPane(InboxStore.Entry entry) {
        if (assignmentPane != null && !assignmentPane.owns(entry)) {
            assignmentPane.close();
            assignmentPane = null;
            assignmentInformation = false;
        }
        if (assignmentPane != null) assignmentPane.foreground(resumed);
        else assignmentInformation = false;
    }

    private void openAssignment(InboxStore.Entry entry) {
        if (!CourseAssignmentPane.supports(entry)) return;
        if (assignmentPane == null) assignmentPane = new CourseAssignmentPane(this, ui, entry, courseDrafts);
        assignmentInformation = false;
        render(true);
    }

    private void openOriginalAssignment(InboxStore.Entry entry) { openOriginalAssignment(entry, ""); }

    private void openOriginalAssignment(InboxStore.Entry entry, String attachment) {
        var intent = new Intent(this, CoursePageActivity.class).putExtra(CoursePageActivity.ADDRESS, entry.link())
                .putExtra(CoursePageActivity.ORIGINAL_EDITOR, true).putExtra(CoursePageActivity.ATTACHMENT_ID, attachment);
        startActivityForResult(intent, LinkRouter.COURSE_WORK);
    }

    private boolean missingAssignmentContent(InboxStore.Entry entry, InboxStore.WorkDetail detail) {
        return detail == null || !CoursePreviews.available(detail.brief(), entry.title());
    }

    private void loadAssignmentContent(InboxStore.Entry entry) {
        boolean supported = CourseContentReader.supports(entry);
        var cached = supported ? store.workDetail(entry) : null;
        boolean uncheckedFiles = cached != null && !WorkAttachments.scanned(cached.attachments());
        String address = supported && (missingAssignmentContent(entry, cached) || uncheckedFiles) ? entry.link() : null;
        if (java.util.Objects.equals(assignmentContentAddress, address)) return;
        stopAssignmentContent();
        assignmentContentAddress = address;
        if (address == null) return;
        try {
            assignmentContent = new CourseContentReader(this, address, entry.title(), result -> {
                var reader = assignmentContent;
                Runnable updated = () -> {
                    if (assignmentContent != reader || !address.equals(assignmentContentAddress)) return;
                    assignmentContentLoading = false;
                    assignmentContentNeedsLogin = result.loginRequired();
                    if (resumed && openedId == entry.id()) render(true);
                };
                if (result.detail() == null) updated.run();
                else CourseSync.saveAssignmentContent(this, entry.id(), address, result.detail(), updated);
            });
            assignmentContentLoading = true;
            assignmentContent.start();
        } catch (java.io.IOException unavailable) {
            stopAssignmentContent();
            assignmentContentAddress = address;
        }
    }

    private void stopAssignmentContent() {
        if (assignmentContent != null) assignmentContent.close();
        assignmentContent = null;
        assignmentContentAddress = null;
        assignmentContentLoading = false;
        assignmentContentNeedsLogin = false;
    }

    private void continueAssignment(InboxStore.Entry entry, SummaryAnswer answer, String action) {
        if (answer.readingFiles > 0) {
            toast("正在读取附件。");
            return;
        }
        var pending = answer.snapshot();
        if (pending.empty()) {
            toast("请先输入答案或添加附件。");
            return;
        }
        String key = "answer:" + answer.id + ":" + action;
        if (!actions.begin(key)) return;
        if (action.equals("submit")) {
            var confirm = new AlertDialog.Builder(this).setTitle("提交作业").setMessage("提交这份作业？")
                    .setNegativeButton("取消", null).setPositiveButton("提交", (dialog, which) ->
                            sendAssignment(entry, answer, pending, action)).create();
            confirm.setOnDismissListener(dialog -> actions.end(key));
            confirm.show();
            return;
        }
        try { sendAssignment(entry, answer, pending, action); }
        finally { actions.end(key); }
    }

    private void sendAssignment(InboxStore.Entry entry, SummaryAnswer answer, CourseSummaryDrafts.Answer pending, String action) {
        boolean backedUp = answer.persist(List.of());
        var keyboard = getSystemService(android.view.inputmethod.InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(answer.input.getWindowToken(), 0);
        answer.input.clearFocus();
        openAssignment(entry);
        if (!pending.empty() && assignmentPane != null && assignmentPane.owns(entry)) {
            assignmentPane.useSummaryAnswer(pending.text(), pending.files(), backedUp, action, () -> {
                if (summaryAnswer == answer && answer.confirmed(pending) && assignmentInformation) render(true);
            });
        }
    }

    private void showAssignmentInformation(boolean visible) {
        if (assignmentPane == null || assignmentInformation == visible) return;
        if (visible) assignmentPane.showSummary();
        assignmentInformation = visible;
        render(true);
    }

    private void restoreCompletedListPosition(ScrollView target, CompletionAnchor anchor, int oldY) {
        root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                if (scroll == target) {
                    View neighbor = timeline == null ? null : timeline.findViewWithTag(anchor.neighbor());
                    int offset = neighbor == null ? oldY : target.getScrollY() + rowViewportY(target, neighbor) - anchor.viewportY();
                    target.scrollTo(0, offset);
                    inboxScroll = target.getScrollY();
                }
                return true;
            }
        });
    }

    private Button moreButton(String description, java.util.function.Consumer<PopupMenu> actions) {
        var button = ui.quietButton("…", view -> {
            var menu = new PopupMenu(this, view, Gravity.END);
            actions.accept(menu);
            menu.show();
        });
        button.setContentDescription(description);
        button.setMinimumWidth(ui.dp(48));
        return button;
    }

    private void checkWidgetRecommendation() {
        if (!resumed || onboardingActive || widgetRecommendation != null || preferences.widgetRecommendationHandled()) return;
        widgetRecommendationRevision++;
        main.removeCallbacks(readWidgetRecommendation);
        if (DeadlineWidget.placed(this)) {
            preferences.markWidgetRecommendationHandled();
            return;
        }
        var rule = preferences.rule();
        if (COURSE_PLATFORMS.stream().anyMatch(provider -> rule.courseHomework(provider) && courses.hasSession(provider))) {
            widgetRecommendationAvailable = true;
            showWidgetRecommendation();
        } else {
            widgetRecommendationAvailable = false;
            main.postDelayed(readWidgetRecommendation, 150);
        }
    }

    private void readWidgetRecommendation() {
        long revision = widgetRecommendationRevision;
        var app = getApplicationContext();
        executor.execute(() -> {
            boolean available;
            try { available = !DeadlineWidget.rows(app, System.currentTimeMillis(), ZoneId.systemDefault()).isEmpty(); }
            catch (android.database.sqlite.SQLiteException unavailable) { return; }
            main.post(() -> {
                if (isDestroyed() || isFinishing() || revision != widgetRecommendationRevision
                        || preferences.widgetRecommendationHandled()) return;
                widgetRecommendationAvailable = available;
                showWidgetRecommendation();
            });
        });
    }

    private void showWidgetRecommendation() {
        if (!widgetRecommendationAvailable || !resumed || onboardingActive || !hasWindowFocus() || isFinishing()
                || isDestroyed() || widgetRecommendation != null || preferences.widgetRecommendationHandled()) return;
        if (DeadlineWidget.placed(this)) {
            preferences.markWidgetRecommendationHandled();
            return;
        }
        widgetRecommendation = new AlertDialog.Builder(this)
                .setTitle(R.string.deadline_widget_recommendation_title)
                .setMessage(R.string.deadline_widget_recommendation)
                .setNegativeButton(R.string.deadline_widget_skip, (dialog, choice) -> preferences.markWidgetRecommendationHandled())
                .setPositiveButton(R.string.deadline_widget_setup, (dialog, choice) -> {
                    preferences.markWidgetRecommendationHandled();
                    main.post(() -> {
                        if (resumed && !isFinishing() && !isDestroyed()) DeadlineWidgetSetup.show(this, ui);
                    });
                })
                .setOnCancelListener(dialog -> preferences.markWidgetRecommendationHandled())
                .create();
        widgetRecommendation.setOnDismissListener(dialog -> widgetRecommendation = null);
        widgetRecommendation.show();
        ui.styleSettingsDialog(widgetRecommendation);
    }

    private void inbox(LinearLayout body) {
        expandedOriginals = -1;
        nearestDeadline = ui.text("", SUPPORTING_TEXT_SIZE, ui.colors.muted(), false);
        nearestDeadline.setVisibility(View.GONE);
        var summary = ui.row();
        ui.weight(summary, nearestDeadline);
        allDates = ui.quietButton("全部日期", () -> { dayFilter = null; itemLimit = 60; renderTimeline(); });
        ui.marginButton(summary, allDates);
        ui.add(body, summary, 0);
        LinearLayout axis = ui.row();
        axis.setPadding(0, ui.dp(3), 0, ui.dp(6));
        dateScroll = new TimelineScrollView(this, this::todayScrollPosition, this::axisDayWidth, width -> {
                    if (dateTail != null && dateLayout != null) dateTail.getLayoutParams().width = dateLayout.tail(width, dateBranchRightEdges);
                }, () -> {
                    if (pendingAxisPosition != null) pendingAxisPosition.run();
                });
        dateScroll.setHorizontalScrollBarEnabled(false);
        dateScroll.setContentDescription("横向日期时间轴");
        dateScroll.setEdgeFadeColor(ui.colors.paper());
        dateScroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
            if (dateScroll != view || pendingAxisPosition != null) return;
            axisScroll = x;
            for (var marker : dateMarkers) {
                if (marker.getParent() instanceof View cell && cell.getRight() > x && cell.getLeft() < x + view.getWidth()) marker.invalidate();
            }
        });
        dateStrip = new FrameLayout(this);
        dateScroll.addView(dateStrip, new HorizontalScrollView.LayoutParams(-2, 0));
        axis.addView(dateScroll, new LinearLayout.LayoutParams(0, ui.dp(110), 1));
        timeline = ui.column();
        switch (ui.style.timeline()) {
            case "hidden" -> ui.add(body, timeline, 4);
            case "below" -> {
                ui.add(body, timeline, 4);
                ui.line(body, 0);
                ui.add(body, axis, 0);
            }
            default -> {
                ui.add(body, axis, 0);
                ui.line(body, 0);
                ui.add(body, timeline, 4);
            }
        }
        renderTimeline();
    }

    private LinearLayout homeMasthead() {
        var searchLane = ui.row();
        var controls = ui.row();
        controls.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        addInboxSearch(searchLane);
        addQueryReturn(controls);
        ui.marginButton(controls, ui.quietButton("设置", this::openSettingsPage));
        var search = inboxSearchBar;
        var header = new LinearLayout(this) {
            @Override protected void onMeasure(int width, int height) {
                int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                controls.measure(unspecified, unspecified);
                int available = MeasureSpec.getSize(width) - getPaddingLeft() - getPaddingRight();
                boolean stacked = MeasureSpec.getMode(width) != MeasureSpec.UNSPECIFIED
                        && !AgendaVisualLayout.fitsTogether(available, search.minimumLaneWidth(),
                                controls.getMeasuredWidth(), 0);
                setOrientation(stacked ? VERTICAL : HORIZONTAL);
                var searchSize = (LayoutParams) searchLane.getLayoutParams();
                searchSize.width = stacked ? LayoutParams.MATCH_PARENT : 0;
                searchSize.weight = stacked ? 0 : 1;
                ((LayoutParams) controls.getLayoutParams()).width = stacked ? LayoutParams.MATCH_PARENT : LayoutParams.WRAP_CONTENT;
                super.onMeasure(width, height);
            }
        };
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(searchLane, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(controls, new LinearLayout.LayoutParams(-2, -2));
        return header;
    }

    private void addInboxSearch(LinearLayout toolbar) {
        inboxSearchBar = new AgendaSearchBar(toolbar, ui, field("搜索事项", agendaSearch.text(), 1), agendaSearch, (state, refilter) -> {
            agendaSearch = state;
            if (refilter) {
                itemLimit = 60;
                renderTimeline();
            }
        });
    }

    private void renderUpdateCount() {
        if (sourceNav != null) sourceNav.count(store.updateCount());
    }

    private void addQueryReturn(LinearLayout row) {
        queryReturnButton = ui.button(AgendaSelection.RETURN, false, this::returnToAgenda);
        ui.marginButton(row, queryReturnButton);
        renderQueryReturn();
    }

    private void renderQueryReturn() {
        if (queryReturnButton == null) return;
        var previous = preferences.agendaSelection();
        queryReturnButton.setVisibility(previous != null && previous.canReturn(System.currentTimeMillis()) ? View.VISIBLE : View.GONE);
    }

    private void showUpdates() {
        showUpdatesAt(null);
    }

    private void showUpdatesAt(AgendaUpdate.Position position) {
        var pending = store.updates();
        if (pending.isEmpty()) {
            renderUpdateCount();
            return;
        }
        var memory = preferences.ruleSnapshot().memory();
        var focus = memory.focusedUpdates();
        long now = System.currentTimeMillis();
        var zone = ZoneId.systemDefault();
        var roster = focus == null ? null : CourseChatGroups.roster(this);
        var names = focus != null && focus.query().usesApplicationTargets() ? preferences.appNoticeNames() : Map.<String, String>of();
        var focusedQuery = focus == null ? null : AppAgenda.resolve(focus.query(), names, preferences.appQueryLinks()).query();
        boolean scoped = focusedQuery != null && focusedQuery.usesTargets();
        var history = pending.stream().anyMatch(mark -> mark.change() != null) ? store.agendaActivity() : java.util.Map.<Long, List<AgendaActivity>>of();
        var receipts = focus == null ? Map.<Long, Map<ItemRules.Source, Long>>of() : store.syncedReceipts();
        var updates = new ArrayList<AgendaUpdate.Row>();
        for (var mark : pending) {
            var item = store.find(mark.itemId());
            if (item == null) continue;
            var ref = store.itemRef(item.id());
            var event = mark.change() == null ? null : AgendaActivity.answer(mark.change(), history.getOrDefault(item.id(), List.of()));
            var originals = focus != null || item.kind() == Intake.Kind.EVENT ? store.evidence(item.id()) : List.<InboxStore.Evidence>of();
            boolean prioritized = focusedQuery != null && focusedQuery.relatesToUpdate(agendaFact(item, point(item), roster, originals,
                    scoped, names.keySet(), List.of(), receipts.getOrDefault(item.id(), Map.of())), event, now, zone);
            updates.add(new AgendaUpdate.Row(mark, ref, title(item), event, prioritized, ref == null ? null : itemEntry(item, originals)));
        }
        if (updates.isEmpty()) return;
        updates.sort(java.util.Comparator.comparing(AgendaUpdate.Row::focused).reversed());
        String heading = AgendaUpdate.HEADING + (focus == null ? "" : " · " + focus.name());
        var builder = new AlertDialog.Builder(this).setTitle(heading).setNegativeButton("关闭", null)
                .setNeutralButton(AgendaUpdate.REVIEWED, (dialog, button) -> {
            store.reviewUpdates(pending.get(0).sequence());
            renderUpdateCount();
        });
        if (!memory.savedQueries().isEmpty()) builder.setPositiveButton(AgendaUpdate.FOCUS, (dialog, button) -> chooseUpdateFocus(memory));
        var dialog = builder.create();
        var rows = new ArrayList<ItemEntryRow>();
        for (var update : updates) rows.add(new ItemEntryRow(update.title(), update.caption(zone), update.ref(), update.entry()));
        var list = itemEntryList(rows, dialog, false, (view, index) -> {
            var update = updates.get(index);
            var item = update.ref() == null ? null : store.rememberedEntry(update.ref());
            if (item == null) { toast(AgendaItemQuery.UNAVAILABLE); return; }
            View row = view.getChildAt(index - view.getFirstVisiblePosition());
            updatePosition = new AgendaUpdate.Position(item.id(), index, row == null ? 0 : row.getTop());
            dialog.dismiss();
            openDetails(item.id());
        });
        var contents = ui.column();
        int height = Math.max(140, Math.min(420, getResources().getConfiguration().screenHeightDp / 2));
        contents.addView(list, new LinearLayout.LayoutParams(-1, ui.dp(Math.min(height, updates.size() * 80))));
        dialog.setView(contents);
        dialog.show();
        if (position != null) list.setSelectionFromTop(position.in(updates), position.offset());
    }

    private record ItemEntryRow(String title, String caption, AgendaSelection.Ref ref, ItemActions.Entry entry) {}

    private android.widget.ListView itemEntryList(List<ItemEntryRow> rows, AlertDialog dialog, boolean fromQuery,
                                                 java.util.function.ObjIntConsumer<android.widget.ListView> showDetail) {
        var list = new android.widget.ListView(this);
        list.setAdapter(new ArrayAdapter<ItemEntryRow>(this, android.R.layout.simple_list_item_1, rows) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                var update = getItem(position);
                LinearLayout row;
                if (recycled == null) {
                    row = ui.row();
                    row.setPadding(ui.dp(20), ui.dp(7), ui.dp(20), ui.dp(7));
                    row.setMinimumHeight(ui.dp(64));
                    var labels = ui.column();
                    ui.add(labels, ui.text("", 15, ui.colors.ink(), true), 2);
                    ui.add(labels, ui.text("", 12, ui.colors.muted(), false), 0);
                    ui.weight(row, labels);
                    ui.marginButton(row, ui.button("", false, (View.OnClickListener) null));
                } else row = (LinearLayout) recycled;
                var labels = (LinearLayout) row.getChildAt(0);
                ((TextView) labels.getChildAt(0)).setText(update.title());
                var caption = (TextView) labels.getChildAt(1);
                caption.setText(update.caption());
                caption.setVisibility(update.caption().isEmpty() ? View.GONE : View.VISIBLE);
                row.setOnClickListener(view -> showDetail.accept(list, position));
                var open = (Button) row.getChildAt(1);
                if (update.entry() == null) {
                    open.setVisibility(View.GONE);
                    open.setOnClickListener(null);
                } else {
                    open.setVisibility(View.VISIBLE);
                    open.setText(update.entry().label());
                    open.setContentDescription(update.entry().label() + " · " + update.title());
                    open.setOnClickListener(view -> {
                        dialog.dismiss();
                        openItemEntry(update.ref(), update.entry(), fromQuery);
                    });
                }
                return row;
            }
        });
        list.setOnItemClickListener((parent, view, index, id) -> showDetail.accept(list, index));
        return list;
    }

    private void openListedDetails(AlertDialog dialog, AgendaSelection.Ref ref, boolean fromQuery) {
        dialog.dismiss();
        if (ref == null) toast(AgendaItemQuery.UNAVAILABLE);
        else openAnswerDetails(ref, null, fromQuery);
    }

    private ItemActions.Entry itemEntry(InboxStore.Entry item, List<InboxStore.Evidence> originals) {
        var bodies = item.kind() == Intake.Kind.EVENT ? originals.stream().map(InboxStore.Evidence::body)
                .collect(java.util.stream.Collectors.toList()) : List.<String>of();
        return ItemActions.entry(item.kind(), item.link(), item.submitted(), item.general().status(), bodies);
    }

    private List<InboxStore.Evidence> entryEvidence(InboxStore.Entry item) {
        return item.kind() == Intake.Kind.EVENT ? store.evidence(item.id()) : List.of();
    }

    private void leaveAgenda(AgendaSelection.Ref ref) {
        try { preferences.rememberAgendaDeparture(ref, System.currentTimeMillis()); }
        catch (Exception unavailable) { toast("无法保存查询位置。"); }
        renderQueryReturn();
    }

    private void openItemEntry(AgendaSelection.Ref ref, ItemActions.Entry entry, boolean fromQuery) {
        if (fromQuery) leaveAgenda(ref);
        var item = store.rememberedEntry(ref);
        if (item == null) { toast(AgendaItemQuery.UNAVAILABLE); return; }
        if (!entry.equals(itemEntry(item, entryEvidence(item)))) {
            openAnswerDetails(ref, null);
            toast(AgendaUpdate.ENTRY_CHANGED);
            return;
        }
        if (CourseAssignmentPane.supports(item)) {
            switchDetails(item.id(), () -> {
                showDetails(item.id(), null);
                openAssignment(item);
            });
        } else {
            rememberOpened(item.id());
            openLink(item.link());
        }
    }

    private void chooseUpdateFocus(InstructionMemory memory) {
        var queries = memory.savedQueries();
        var labels = new ArrayList<>(List.of(AgendaUpdate.BY_TIME));
        queries.forEach(query -> labels.add(query.name()));
        var focus = memory.focusedUpdates();
        new AlertDialog.Builder(this).setTitle(AgendaUpdate.FOCUS).setNegativeButton("取消", null)
                .setSingleChoiceItems(labels.toArray(new String[0]), focus == null ? 0 : queries.indexOf(focus) + 1, (dialog, index) -> {
                    dialog.dismiss();
                    followUpdates(index == 0 ? null : queries.get(index - 1), true);
                }).show();
    }

    private void followUpdates(SavedAgendaQuery focus, boolean reopen) {
        executor.execute(() -> {
            try {
                preferences.followUpdates(focus);
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    toast(AgendaUpdate.focusResult(focus));
                    if (reopen) showUpdates();
                });
            } catch (Exception unavailable) { main.post(() -> toast(instructionError(unavailable))); }
        });
    }

    private void renderTimeline() {
        if (timeline == null) return;
        firstCourseEmpty = false;
        renderUpdateCount();
        dates.clear();
        displays.clear();
        timeline.removeAllViews();
        String needle = Intake.normalize(agendaSearch.text());
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        long now = System.currentTimeMillis();
        openCourseActions = CourseChecks.openActions(getFilesDir().toPath(), now, zone);
        var itemOrder = java.util.Comparator.comparing((InboxStore.Entry item) -> display(item).priority())
                .thenComparingInt(item -> Timeline.scanOrder(axisOrder(item), now))
                .thenComparing(this::axisOrder, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()));
        List<InboxStore.Entry> filtered = recoveredView != null
                ? recoveredView.selection().targets(store::rememberedEntry, InboxStore.Entry::id)
                : AgendaListPolicy.matching(store.all(), needle, item -> Intake.normalize(title(item)),
                        item -> Intake.normalize(item.title()),
                        item -> source == null || store.evidence(item.id()).stream().anyMatch(record -> record.source() == source));
        List<Timeline.Point> points = new ArrayList<>();
        var branches = new LinkedHashMap<LocalDate, List<InboxStore.Entry>>();
        var completed = new LinkedHashMap<LocalDate, List<InboxStore.Entry>>();
        for (var item : filtered) {
            if (item.done()) {
                LocalDate day = Timeline.processedDay(item.completedAt(), item.correctedDeadline() == null ? item.due() : axisOrder(item),
                        item.updated(), today, zone);
                completed.computeIfAbsent(day, ignored -> new ArrayList<>()).add(item);
                continue;
            }
            var point = point(item);
            if (waitsForDate(item, point)) continue;
            points.add(point);
            branches.computeIfAbsent(point.day(), ignored -> new ArrayList<>()).add(item);
        }
        boolean additionallyFiltered = recoveredView == null && (source != null || !needle.isEmpty());
        dayFilter = AgendaListPolicy.availableDay(dayFilter, branches.keySet(), additionallyFiltered);
        branches.values().forEach(items -> items.sort(itemOrder));
        // The nearest identity must be decided before either the strip or the rows are drawn so the
        // summary, date tone, and row highlight all describe the same moment in this render.
        var opened = preferences.recentlyOpened();
        currentEntryRef = opened == null ? null : opened.ref();
        activeDeadlines = collectActiveDeadlines(filtered);
        refreshNearestDeadline(now);
        renderDateStrip(Timeline.days(points, completed.keySet(), today), branches, completed, today);
        var rows = AgendaListPolicy.rows(filtered, dayFilter, InboxStore.Entry::done,
                item -> point(item).day(), itemOrder, item -> waitsForDate(item, point(item)), itemLimit);
        var content = AgendaListPolicy.content(!rows.items().isEmpty(), recoveredView != null,
                !completed.isEmpty(), source != null, !needle.isEmpty());
        if (content == AgendaListPolicy.Content.COMPLETED_ONLY) return;
        if (content != AgendaListPolicy.Content.ROWS) {
            LinearLayout empty = ui.panel(ui.colors.surface());
            if (content == AgendaListPolicy.Content.FIRST_COURSE) {
                firstCourseEmpty = true;
                showFirstCourse(empty);
                // The spotlight already contains the course action and demo. Keep just
                // one visible copy until the ordinary empty agenda takes over.
                if (onboardingActive && guide != null &&
                        guide.step() == app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK)
                    empty.setVisibility(View.INVISIBLE);
            } else {
                String message = switch (content) {
                    case RECOVERED_MISSING -> AgendaSelection.RECOVERED_MISSING;
                    case NO_MATCHES -> dayFilter == null ? "没有匹配的待处理事项"
                            : Timeline.label(dayFilter, today) + "没有匹配的待处理事项";
                    default -> "暂无待处理事项";
                };
                ui.add(empty, ui.text(message, 15, ui.colors.muted(), false), 0);
                var recovery = ui.actionRow();
                if (recoveredView != null) {
                    recovery.addView(ui.button("返回事项", false, () -> {
                        restoreAgendaPosition();
                        navigate();
                    }));
                }
                if (!needle.isEmpty()) {
                    if (inboxSearchBar != null && recoveredView == null) {
                        recovery.addView(ui.button("清除搜索词", false, inboxSearchBar::clearQuery));
                    } else {
                        recovery.addView(ui.button("清除搜索", false, () -> {
                            agendaSearch = AgendaSearchState.closed();
                            itemLimit = 60;
                            render(false);
                        }));
                    }
                }
                if (source != null) {
                    recovery.addView(ui.button("清除来源筛选", false, () -> {
                        source = null;
                        itemLimit = 60;
                        render(false);
                    }));
                }
                if (dayFilter != null) {
                    recovery.addView(ui.button("显示全部日期", false, () -> {
                        dayFilter = null;
                        itemLimit = 60;
                        render(false);
                    }));
                }
                if (recovery.getChildCount() > 0) ui.add(empty, recovery, 10);
            }
            ui.add(timeline, empty, 8);
            return;
        }
        for (int i = 0; i < rows.shown(); i++) {
            var item = rows.items().get(i);
            var point = point(item);
            if (i == rows.firstWaiting()) {
                ui.add(timeline, ui.text(Timeline.WAITING_FOR_DATE, CAPTION_SIZE, ui.colors.muted(), true), SPACING_MEDIUM);
            }
            ui.add(timeline, inboxItem(item, point, today), 0);
        }
        if (rows.hasMore()) {
            ui.add(timeline, ui.button("再显示 60 项", false, () -> {
                itemLimit += 60;
                renderTimeline();
            }), 8);
        }
    }

    private FirstImportCopy firstImportCopy(CourseSync.FirstImport next) {
        return next != null ? next.copy() : FirstImportCopy.forState(FirstImportCopy.State.CONNECT,
                Provider.UCAS.label, -1, -1);
    }

    private void showFirstCourse(LinearLayout empty) {
        var next = courses.firstImport(preferences.rule());
        if (onboardingActive) {
            showGuideFirstCourse(empty, next);
            return;
        }
        var copy = firstImportCopy(next);
        var heading = ui.text(copy.title(), 16, ui.colors.ink(), true);
        ui.heading(heading);
        ui.add(empty, heading, 0);
        ui.add(empty, ui.text(copy.body(), 14, ui.colors.muted(), false), 4);
        firstCourseButton = ui.button(copy.action(), true, () -> {
            if (next == null) addCourseHomework(IntakeConnections.Course.UCAS);
            else if (CourseSync.selectedImportProvider(preferences.rule()) == next.provider())
                LinkRouter.connect(this, next.provider());
            else renderTimeline();
        });
        firstCourseButton.setSingleLine(false);
        ui.add(empty, firstCourseButton, 10);
        var demo = ui.quietButton(app.easyddl.core.GuideLight.DEMO, this::loadDemo);
        demo.setSingleLine(false);
        ui.add(empty, demo, 2);
    }

    private void showGuideFirstCourse(LinearLayout empty, CourseSync.FirstImport next) {
        if (next == null) {
            firstCourseButton = ui.button(app.easyddl.core.GuideLight.CONNECT, true,
                    () -> addCourseHomework(IntakeConnections.Course.UCAS));
            ui.add(empty, firstCourseButton, 0);
            ui.add(empty, ui.quietButton(app.easyddl.core.GuideLight.DEMO, this::loadDemo), 8);
            return;
        }
        var copy = next.guideCopy();
        if (!copy.detail().isEmpty()) ui.add(empty, ui.text(copy.detail(), 14, ui.colors.muted(), false), 0);
        firstCourseButton = ui.button(copy.action(), true, () -> {
            if (CourseSync.selectedImportProvider(preferences.rule()) == next.provider()) LinkRouter.connect(this, next.provider());
            else renderTimeline();
        });
        ui.add(empty, firstCourseButton, copy.detail().isEmpty() ? 0 : 7);
        ui.add(empty, ui.quietButton(app.easyddl.core.GuideLight.DEMO, this::loadDemo), 8);
    }

    private HomeworkDates.Date recoveredDate(InboxStore.Entry item) {
        return recoveredBasis(item).date();
    }

    private DeadlineBasis recoveredBasis(InboxStore.Entry item) {
        return dates.computeIfAbsent(item.id(), id -> store.recoveredDeadlineBasis(item, itemRules, itemRoster));
    }

    private HomeworkDates.Date recoverDate(InboxStore.Entry item, ItemRules rules, CourseRoster roster) {
        if (item.correctedDeadline() != null) return item.correctedDeadline();
        return store.recoveredDeadline(item, rules, roster);
    }

    private Long exactDate(InboxStore.Entry item) {
        return HomeworkDates.exactTime(null, currentDate(item));
    }

    private HomeworkDates.Date currentDate(InboxStore.Entry item) {
        return DeadlineBasis.effective(item.correctedDeadline(),
                () -> DeadlineBasis.source(item.due(), ZoneId.systemDefault(), () -> recoveredDate(item)));
    }

    private HomeworkDates.Date displayedDeadline(InboxStore.Entry item) {
        return DeadlinePresentation.eligible(item.kind(), item.general().status(), dateUnconfirmed(item),
                item.general().allDay(), currentDate(item));
    }

    private List<DeadlinePresentation.Entry> collectActiveDeadlines(List<InboxStore.Entry> items) {
        var entries = new ArrayList<DeadlinePresentation.Entry>();
        for (var item : items) {
            if (item.done() || item.submitted() || item.general().status().sourceClosed()) continue;
            var date = displayedDeadline(item);
            if (date == null) continue;
            var ref = store.itemRef(item.id());
            if (ref != null) entries.add(new DeadlinePresentation.Entry(ref, date));
        }
        return entries;
    }

    private void refreshNearestDeadline(long now) {
        if (nearestDeadline == null) return;
        long previousId = nearestEntry == null ? -1 : nearestEntry.ref().id();
        LocalDate previousDay = nearestAxisDay;
        nearestEntry = DeadlinePresentation.nearestItem(activeDeadlines.stream(), now, ZoneId.systemDefault());
        nearestAxisDay = nearestEntry == null ? null : nearestEntry.deadline().day();
        String summary = nearestEntry == null ? "" : nearestEntry.summary();
        nearestDeadline.setText(summary);
        nearestDeadline.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
        if (previousId != (nearestEntry == null ? -1 : nearestEntry.ref().id())) updateInboxHighlight();
        if (!java.util.Objects.equals(previousDay, nearestAxisDay)) {
            for (var marker : dateMarkers) marker.invalidate();
        }
    }

    private static boolean historical(InboxStore.Entry item) {
        return item.done() || item.submitted() || item.general().status().sourceClosed();
    }

    private boolean currentItem(long id) {
        return currentEntryRef != null && currentEntryRef.id() == id;
    }

    private boolean nearestItem(long id) {
        return nearestEntry != null && nearestEntry.ref().id() == id;
    }

    private void styleInboxSurface(View container, long id) {
        boolean current = currentItem(id);
        boolean nearest = nearestItem(id);
        int fill = current ? ui.colors.selected() : nearest ? ui.colors.surface() : ui.colors.paper();
        int stroke = nearest && !current ? ui.colors.edge() : fill;
        container.setBackground(ui.touchSurface(fill, stroke, BUTTON_RADIUS));
    }

    private void updateInboxHighlight() {
        if (timeline == null) return;
        for (int index = 0; index < timeline.getChildCount(); index++) {
            var child = timeline.getChildAt(index);
            if (child.getTag() instanceof Long id) styleInboxSurface(child, id);
        }
    }

    private void refreshDeadlineCard(InboxStore.Entry entry, long now, Timeline.DeadlineStatus status) {
        var date = displayedDeadline(entry);
        if (date != null) detailDeadlineCard.refresh(DeadlinePresentation.card(date, now, ZoneId.systemDefault(),
                status == Timeline.DeadlineStatus.URGENT));
    }

    private View knownDeadline(InboxStore.Entry entry, String caption, Timeline.DeadlineStatus status, boolean original) {
        if (entry.kind() != Intake.Kind.HOMEWORK || displayedDeadline(entry) == null) {
            return ui.deadlineText(caption, 15, status, historical(entry), false);
        }
        detailDeadlineCard = ui.new DeadlineCard(original);
        refreshDeadlineCard(entry, System.currentTimeMillis(), status);
        return detailDeadlineCard;
    }

    private static boolean dateUnconfirmed(InboxStore.Entry item) { return item.attention() && item.correctedDeadline() == null; }

    private boolean applicationDeadlineConflict(InboxStore.Entry item) {
        return item.kind() == Intake.Kind.OTHER && item.correctedDeadline() == null && recoveredBasis(item).applicationConflict();
    }

    private boolean waitsForDate(InboxStore.Entry item, Timeline.Point point) {
        return point.needsDeadline(item.kind()) || applicationDeadlineConflict(item);
    }

    private Timeline.Point point(InboxStore.Entry item) {
        if (item.general().allDay() != null) return Timeline.allDay(item.general().allDay());
        var zone = ZoneId.systemDefault();
        var date = currentDate(item);
        if (date == null && item.general().status().awaitingDeadline()) return Timeline.pendingDeadline(item.updated(), zone);
        return date == null ? Timeline.point(null, item.updated(), zone) : date.point(zone);
    }

    private Timeline.DeadlineStatus deadlineStatus(InboxStore.Entry item, Timeline.Point point) {
        boolean closed = item.general().status().sourceClosed();
        if (!closed && (dateUnconfirmed(item) || applicationDeadlineConflict(item))) return Timeline.DeadlineStatus.UNDATED;
        return Timeline.deadlineStatus(point, exactDate(item), item.done() || item.submitted(), closed,
                System.currentTimeMillis(), ZoneId.systemDefault());
    }

    private String courseAction(InboxStore.Entry item) {
        if (openCourseActions.isEmpty() || item.kind() != Intake.Kind.HOMEWORK || item.demo() || item.done()
                || item.submitted() || item.general().status().sourceClosed()) return "";
        String key = CourseLinks.assignmentKey(item.link());
        return key == null ? "" : openCourseActions.getOrDefault(key, "");
    }

    private String courseTiming(InboxStore.Entry item, String timing) {
        String action = courseAction(item);
        return action.isEmpty() ? timing : action + " · " + timing;
    }

    private Long axisOrder(InboxStore.Entry item) {
        if (item.general().allDay() != null) return item.general().allDay().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        var date = currentDate(item);
        return date == null ? null : date.order(ZoneId.systemDefault());
    }

    private ItemRules.Facts itemFacts(InboxStore.Entry item, CourseRoster roster) {
        var point = point(item);
        return store.itemFacts(item, roster, point.deadline() ? point.day() : null);
    }

    private ItemRules.Display display(InboxStore.Entry item) {
        return displays.computeIfAbsent(item.id(), id -> itemRules.rules().isEmpty()
                ? new ItemRules.Display(item.title(), ItemRules.Priority.NORMAL) : itemRules.apply(itemFacts(item, itemRoster)));
    }

    private String title(InboxStore.Entry item) { return display(item).title(); }

    private void renderDateStrip(List<Timeline.Day> days, java.util.Map<LocalDate, List<InboxStore.Entry>> branches,
                                 java.util.Map<LocalDate, List<InboxStore.Entry>> completed, LocalDate today) {
        if (dateScroll == null) return;
        allDates.setVisibility(dayFilter == null ? View.GONE : View.VISIBLE);
        dateScroll.setVisibility(days.isEmpty() ? View.GONE : View.VISIBLE);
        boolean newStrip = dateStrip.getChildCount() == 0;
        int oldX = newStrip || pendingAxisPosition != null ? axisScroll : dateScroll.getScrollX();
        boolean positionChanged = !newStrip && !days.equals(previousDays);
        var previousLayout = dateLayout;
        previousDays = days;
        dateStrip.removeAllViews();
        dateMarkers.clear();
        dateTail = null;
        dateLayout = null;
        todayCellLeft = -1;
        dateBranchRightEdges = Map.of();
        pendingAxisPosition = null;
        if (days.isEmpty()) return;
        int width = axisDayWidth();
        var layout = Timeline.layout(days, today, dayFilter == null ? today : dayFilter, width);
        int rowHeight = axisRowHeight();
        int axisY = 24 + layout.upperRows() * rowHeight;
        int height = ui.dp(axisY + 24 + layout.lowerRows() * rowHeight);
        var stripSize = dateStrip.getLayoutParams();
        stripSize.height = height;
        dateStrip.setLayoutParams(stripSize);
        var viewportSize = dateScroll.getLayoutParams();
        viewportSize.height = height;
        dateScroll.setLayoutParams(viewportSize);
        int end = 0;
        for (Timeline.Slot slot : layout.slots()) {
            Timeline.Day day = slot.day();
            if (day.date().equals(today)) todayCellLeft = slot.left();
            int gap = slot.left() - end;
            if (gap > 0) addAxisView(new AxisGap(this, width, axisY), end, 0, gap, height);
            addAxisView(dateCell(slot, today, branches.getOrDefault(day.date(), List.of()),
                    completed.getOrDefault(day.date(), List.of()), axisY, rowHeight),
                    slot.left(), 0, width, height);
            end = slot.left() + width;
        }
        dateLayout = layout;
        dateTail = new AxisGap(this, width, axisY);
        addAxisView(dateTail, end, 0, layout.tail(dateScroll.getWidth()), height);
        var widthLimits = layout.branchWidthLimits(ui.dp(12));
        var branchRightEdges = new LinkedHashMap<LocalDate, Integer>();
        for (var slot : layout.slots()) {
            var day = slot.day().date();
            var items = branches.getOrDefault(day, List.of());
            int standardExtent = 2 * width;
            int limit = widthLimits.getOrDefault(day, standardExtent);
            for (int i = 0; i < items.size(); i++) {
                int right = addAxisItem(slot.left(), items.get(i), axisItemTop(slot.above(), axisY, rowHeight, i),
                        standardExtent, limit, rowHeight);
                if (right > slot.left() + standardExtent) branchRightEdges.merge(day, right, Math::max);
            }
        }
        dateBranchRightEdges = Map.copyOf(branchRightEdges);
        TimelineScrollView view = dateScroll;
        // The previous offset can only be applied after the new strip has an actual scroll range.
        pendingAxisPosition = () -> {
            int viewport = view.getWidth();
            if (dateScroll != view || dateLayout != layout || viewport <= 0 || dateStrip.getWidth() <= 0) return;
            int offset = oldX < 0 ? layout.scrollStart(viewport, dayFilter == null) : positionChanged
                    ? layout.scrollAfterChange(previousLayout, oldX, viewport, dayFilter == null) : oldX;
            view.position(offset);
            axisScroll = view.getScrollX();
            pendingAxisPosition = null;
        };
    }

    private int axisRowHeight() {
        return Math.round(AXIS_ROW * Math.max(1f, getResources().getConfiguration().fontScale));
    }

    private float axisDateTextSize() {
        return android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13,
                getResources().getDisplayMetrics());
    }

    private int axisDayWidth() {
        var measure = new Paint(Paint.ANTI_ALIAS_FLAG);
        measure.setTextSize(axisDateTextSize());
        return Math.max(ui.dp(AXIS_DAY), ui.dp(AXIS_DOT + 7) + (int) Math.ceil(measure.measureText("12月28日")));
    }

    private int todayScrollPosition() {
        var view = dateScroll;
        if (view == null || dateLayout == null || todayCellLeft < 0 || view.getWidth() <= 0) return -1;
        int centered = todayCellLeft + dateLayout.cellWidth() / 2 - view.getWidth() / 2;
        return Math.min(view.maxPosition(), Math.max(dateLayout.recentStart(), centered));
    }

    private void addAxisView(View view, int x, int y, int width, int height) {
        var bounds = new FrameLayout.LayoutParams(width, height, Gravity.TOP | Gravity.START);
        bounds.setMargins(x, y, 0, 0);
        dateStrip.addView(view, bounds);
    }

    private View dateCell(Timeline.Slot slot, LocalDate today, List<InboxStore.Entry> pending,
                          List<InboxStore.Entry> completed, int axisY, int rowHeight) {
        Timeline.Day day = slot.day();
        int dash = ui.dp(5);
        int dashPeriod = dash + ui.dp(4);
        int end = day.count() == 0 ? axisY : axisItemTop(slot.above(), axisY, rowHeight, day.count() - 1) + 14;
        FrameLayout cell = new FrameLayout(this) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                int stroke = ui.dp(1);
                paint.setStrokeWidth(stroke);
                float y = ui.dp(axisY) + (stroke % 2) * 0.5f;
                int dot = ui.dp(AXIS_DOT);
                int historyEnd = day.date().isBefore(today) ? getWidth() : day.date().equals(today) ? dot : 0;
                if (historyEnd > 0) {
                    paint.setColor(ui.colors.past());
                    for (int x = -(slot.left() % dashPeriod); x < historyEnd; x += dashPeriod) {
                        if (x + dash > 0) canvas.drawLine(Math.max(0, x), y, Math.min(x + dash, historyEnd), y, paint);
                    }
                }
                paint.setColor(ui.colors.axis());
                if (historyEnd < getWidth()) canvas.drawLine(historyEnd, y, getWidth(), y, paint);
                canvas.drawLine(dot, y, dot, ui.dp(end), paint);
            }
        };
        cell.setWillNotDraw(false);
        var date = new FrameLayout.LayoutParams(-1, ui.dp(48));
        date.topMargin = ui.dp(axisY - 24);
        var items = pending.isEmpty() ? completed : pending;
        Timeline.DeadlineStatus tone = null;
        if (!items.isEmpty()) {
            tone = Timeline.DeadlineStatus.PAST;
            for (var item : items) tone = tone.prominentWith(deadlineStatus(item, point(item)));
        }
        boolean toneHistorical = pending.isEmpty() || pending.stream().allMatch(MainActivity::historical);
        cell.addView(dateNode(day, today, completed, tone, toneHistorical), date);
        if (!completed.isEmpty()) {
            String text = completed.size() == 1 ? ItemActions.state(true, completed.get(0).submitted(),
                    completed.get(0).general().status()) + " · " + title(completed.get(0)) : "已处理 " + completed.size();
            var status = completed.stream().allMatch(item -> deadlineStatus(item, point(item)) == Timeline.DeadlineStatus.COMPLETED)
                    ? Timeline.DeadlineStatus.COMPLETED : Timeline.DeadlineStatus.PAST;
            TextView trace = ui.deadlineText(text, SUPPORTING_TEXT_SIZE, status, true, false);
            trace.setGravity(Gravity.CENTER_VERTICAL);
            trace.setIncludeFontPadding(false);
            trace.setSingleLine(true);
            trace.setEllipsize(TextUtils.TruncateAt.END);
            trace.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            trace.setClickable(false);
            trace.setLongClickable(false);
            trace.setFocusable(false);
            // The label stays a compact visual trace. The 48dp date node above it owns the tap:
            // completed-only days open the completed list, mixed days offer both lists.
            var size = new FrameLayout.LayoutParams(-1, ui.dp(19));
            size.leftMargin = ui.dp(AXIS_DOT + 5);
            size.rightMargin = ui.dp(4);
            size.topMargin = ui.dp(axisY + 3);
            cell.addView(trace, size);
        }
        return cell;
    }

    private static int axisItemTop(boolean above, int axisY, int rowHeight, int index) {
        return above ? axisY - 23 - (index + 1) * rowHeight : axisY + 23 + index * rowHeight;
    }

    private void showCompleted(LocalDate date, LocalDate today, List<InboxStore.Entry> items) {
        if (items.size() == 1) {
            openDetails(items.get(0).id());
            return;
        }
        String[] titles = items.stream().map(this::title).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle(Timeline.label(date, today) + " · 已处理")
                .setItems(titles, (dialog, position) -> openDetails(items.get(position).id())).setNegativeButton("关闭", null).show();
    }

    private int addAxisItem(int left, InboxStore.Entry item, int y, int extent, int limit, int rowHeight) {
        var block = ui.column();
        String title = title(item);
        var text = ui.text(Timeline.previewTitle(item.kind(), title, item.general().articleDecision() && title.equals(item.title())),
                ITEM_TITLE_SIZE, ui.colors.ink(), ITEM_TITLE_WEIGHT);
        // The axis is a scrolling rail, not a reading column: one line with an ellipsis avoids the
        // orphan character ("…报/名") that a second line leaves at the viewport edge.
        text.setSingleLine(true);
        text.setIncludeFontPadding(false);
        text.setLineSpacing(0, 1);
        text.setEllipsize(TextUtils.TruncateAt.END);
        var point = point(item);
        String timing = point.axisCaption(item.kind(), dateUnconfirmed(item),
                item.changed() || item.general().status() == GeneralItems.Status.RESCHEDULED);
        var caption = ui.deadlineText(timing, AGENDA_META_SP,
                deadlineStatus(item, point), historical(item), false);
        caption.setSingleLine(true);
        caption.setIncludeFontPadding(false);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        var byline = ui.row();
        var action = courseAction(item);
        if (action.isEmpty()) byline.addView(caption);
        else {
            var meta = ui.text(action, AGENDA_META_SP, ui.colors.muted(), false);
            meta.setSingleLine(true);
            meta.setIncludeFontPadding(false);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            meta.setPaddingRelative(ui.dp(6), 0, 0, 0);
            // Keep long course labels from pushing the actual date out of the rail.
            caption.setMaxWidth(Math.max(1, Math.max(extent, limit) - ui.dp(AXIS_DOT + 6)));
            byline.addView(caption);
            ui.weight(byline, meta);
        }
        ui.add(block, text, 0);
        ui.add(block, byline, 2);
        ui.line(block, 3);
        block.setBackground(ui.touchSurface(android.graphics.Color.TRANSPARENT, 5));
        block.setContentDescription("打开事项 " + title + "，" + AgendaVisualLayout.join(timing, action));
        block.setTooltipText(title);
        block.setFocusable(true);
        block.setOnClickListener(view -> openDetails(item.id()));
        int inset = ui.dp(AXIS_DOT + 6);
        int width = axisTitleWidth(text, extent - inset, limit - inset);
        addAxisView(block, left + inset, ui.dp(y), width, ui.dp(rowHeight - 2));
        return left + inset + width;
    }

    private static int axisTitleWidth(TextView title, int minimum, int maximum) {
        if (maximum <= minimum || Layout.getDesiredWidth(title.getText(), title.getPaint()) <= minimum
                || axisTitleFits(title, minimum)) return minimum;
        if (!axisTitleFits(title, maximum)) return maximum;
        int preferred = minimum + 1;
        while (preferred < maximum) {
            int testWidth = preferred + (maximum - preferred) / 2;
            if (axisTitleFits(title, testWidth)) maximum = testWidth;
            else preferred = testWidth + 1;
        }
        return preferred;
    }

    private static boolean axisTitleFits(TextView title, int width) {
        title.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        var layout = title.getLayout();
        int lastLine = layout.getLineCount() - 1;
        return lastLine >= 0 && lastLine < title.getMaxLines() && layout.getEllipsisCount(lastLine) == 0
                && layout.getLineEnd(lastLine) == title.length();
    }

    private final class AxisGap extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Rect clip = new Rect();
        private final int width;
        private final int axisY;

        AxisGap(android.content.Context context, int width, int axisY) { super(context); this.width = width; this.axisY = axisY; }

        @Override protected void onDraw(Canvas canvas) {
            paint.setColor(ui.colors.axis());
            int stroke = ui.dp(1);
            paint.setStrokeWidth(stroke);
            float y = ui.dp(axisY) + (stroke % 2) * 0.5f;
            canvas.drawLine(0, y, getWidth(), y, paint);
            if (width == 0 || !canvas.getClipBounds(clip)) return;
            for (int x = clip.left / width * width + ui.dp(AXIS_DOT); x < clip.right; x += width) {
                if (x + ui.dp(2) >= clip.left) canvas.drawCircle(x, y, ui.dp(2), paint);
            }
        }
    }

    private View dateNode(Timeline.Day day, LocalDate today, List<InboxStore.Entry> completed,
                          Timeline.DeadlineStatus tone, boolean toneHistorical) {
        boolean selected = day.date().equals(dayFilter);
        String date = Timeline.label(day.date(), today);
        View marker = new View(this) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
            @Override protected void onDraw(Canvas canvas) {
                float x = ui.dp(AXIS_DOT);
                if (selected || isPressed() || isFocused()) {
                    paint.setColor(selected ? ui.colors.selected() : ui.colors.rail());
                    canvas.drawRoundRect(x + ui.dp(4), ui.dp(2), getWidth() - ui.dp(3), ui.dp(20), ui.dp(5), ui.dp(5), paint);
                }
                boolean current = day.date().equals(today);
                boolean nearest = day.date().equals(nearestAxisDay);
                float radius = ui.dp(current || selected ? 5 : day.count() > 0 ? 4 : 3);
                var status = tone == Timeline.DeadlineStatus.URGENT ? Timeline.DeadlineStatus.FUTURE
                        : tone != null ? tone : current || selected ? Timeline.DeadlineStatus.UNDATED : Timeline.DeadlineStatus.PAST;
                ui.deadlineDot(canvas, paint, x, ui.dp(22), radius, status, tone == null || toneHistorical);
                if (nearest && !selected) {
                    // A thin ochre ring marks the nearest deadline without disturbing today or the date filter.
                    paint.setColor(ui.colors.ochre());
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(Math.max(1, ui.dp(1)));
                    canvas.drawCircle(x, ui.dp(22), radius + ui.dp(3), paint);
                    paint.setStyle(Paint.Style.FILL);
                }
                paint.setTextAlign(Paint.Align.LEFT);
                paint.setTextSize(axisDateTextSize());
                paint.setColor(current || selected ? ui.colors.ink() : ui.colors.muted());
                var cell = (View) getParent();
                float start = x + ui.dp(6);
                if (dateScroll == null || cell == null) return;
                float spatial = timelineDateScale(cell.getLeft() + (int) x, todayCellLeft + (int) x,
                        dateScroll.getScrollX(), dateScroll.getWidth());
                float labelRoom = ui.dp(20) / Math.max(1, paint.descent() - paint.ascent());
                float scale = Math.min(Math.min(spatial, labelRoom),
                        (getWidth() - start - ui.dp(2)) / Math.max(1, paint.measureText(date)));
                if (scale > 0) {
                    canvas.save();
                    canvas.translate(start, ui.dp(18));
                    canvas.scale(scale, scale);
                    canvas.drawText(date, 0, 0, paint);
                    canvas.restore();
                }
            }
        };
        dateMarkers.add(marker);
        String summary = date;
        if (day.count() > 0) summary += "，待处理 " + day.count() + " 项";
        if (!completed.isEmpty()) summary += "，已处理 " + completed.size() + " 项";
        marker.setContentDescription(summary);
        marker.setFocusable(day.count() > 0 || !completed.isEmpty());
        marker.setEnabled(day.count() > 0 || !completed.isEmpty());
        marker.setSelected(selected);
        marker.setOnClickListener(view -> {
            if (day.count() == 0) {
                showCompleted(day.date(), today, completed);
            } else if (!completed.isEmpty()) {
                showDayChoice(day, today, completed);
            } else {
                toggleDayFilter(day.date());
            }
        });
        return marker;
    }

    private void toggleDayFilter(LocalDate date) {
        dayFilter = date.equals(dayFilter) ? null : date;
        itemLimit = 60;
        renderTimeline();
        if (timeline != null) ui.reveal(timeline, 0);
    }

    /** A mixed day keeps both lists reachable from the 48dp date node. */
    private void showDayChoice(Timeline.Day day, LocalDate today, List<InboxStore.Entry> completed) {
        String[] choices = {"待处理 " + day.count() + " 项", "已处理 " + completed.size() + " 项"};
        new AlertDialog.Builder(this)
                .setTitle(Timeline.label(day.date(), today))
                .setItems(choices, (dialog, which) -> {
                    if (which == 0) toggleDayFilter(day.date());
                    else showCompleted(day.date(), today, completed);
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private View inboxItem(InboxStore.Entry item, Timeline.Point point, LocalDate today) {
        String change = item.changed() ? "已改期" : item.general().status().label;
        LinearLayout container = ui.column();
        container.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        container.setMinimumHeight(ui.dp(64));
        styleInboxSurface(container, item.id());
        String status = dateUnconfirmed(item) ? "待确认" : change;
        TextView title = ui.text(title(item), AGENDA_ROW_TITLE_SP, ui.colors.ink(), ITEM_TITLE_WEIGHT);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        var deadline = deadlineStatus(item, point);
        boolean pastHistory = historical(item);
        boolean timeEmphasis = AgendaVisualLayout.emphasizeTime(pastHistory,
                deadline == Timeline.DeadlineStatus.URGENT, deadline == Timeline.DeadlineStatus.PAST);
        var date = displayedDeadline(item);
        if (date != null) {
            var timing = DeadlinePresentation.row(date, System.currentTimeMillis(), ZoneId.systemDefault(), deadline == Timeline.DeadlineStatus.URGENT);
            var main = ui.column();
            ui.add(main, title, 0);
            String support = AgendaVisualLayout.join(status, courseAction(item));
            if (item.demo()) support = AgendaVisualLayout.join(support, "示例");
            if (!support.isEmpty()) ui.add(main, ui.text(support, AGENDA_META_SP, ui.colors.muted(), false), 4);

            var stamp = ui.column();
            var time = ui.deadlineText(timing.time(), AGENDA_ROW_TIME_SP, deadline, pastHistory, timeEmphasis);
            time.setFontFeatureSettings("tnum");
            ui.add(stamp, time, 0);
            if (!timing.note().isEmpty()) ui.add(stamp, ui.text(timing.note(), AGENDA_META_SP, ui.colors.muted(), false), 2);
            var line = new LinearLayout(this) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                    stamp.measure(unspecified, unspecified);
                    // Reserve roughly nine CJK glyphs using the actual font, not a phone-model breakpoint.
                    int titleReserve = (int) Math.ceil(title.getPaint().measureText("截止日期待处理事项"));
                    int gap = ui.dp(AGENDA_STAMP_GAP_DP);
                    boolean inline = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                            || AgendaVisualLayout.inlineDeadline(MeasureSpec.getSize(widthSpec), titleReserve,
                                    stamp.getMeasuredWidth(), gap);
                    setOrientation(inline ? HORIZONTAL : VERTICAL);
                    stamp.setGravity(inline ? Gravity.END : Gravity.START);
                    var mainSize = (LayoutParams) main.getLayoutParams();
                    mainSize.width = inline ? 0 : LayoutParams.MATCH_PARENT;
                    mainSize.weight = inline ? 1 : 0;
                    var stampSize = (LayoutParams) stamp.getLayoutParams();
                    stampSize.setMarginStart(inline ? gap : 0);
                    stampSize.topMargin = inline ? 0 : ui.dp(6);
                    super.onMeasure(widthSpec, heightSpec);
                }
            };
            line.addView(main, new LinearLayout.LayoutParams(-1, -2));
            line.addView(stamp, new LinearLayout.LayoutParams(-2, -2));
            ui.add(container, line, 0);
        } else {
            ui.add(container, title, 0);
            String time = applicationDeadlineConflict(item) ? Timeline.CONFLICTING_DEADLINE : point.scanTime(item.kind(), today, dayFilter == null);
            ui.add(container, ui.deadlineText(time, AGENDA_ROW_TIME_SP, deadline, pastHistory, timeEmphasis), 4);
            String support = AgendaVisualLayout.join(status.equals(time) ? "" : status, courseAction(item));
            if (item.demo()) support = AgendaVisualLayout.join(support, "示例");
            if (!support.isEmpty()) ui.add(container, ui.text(support, AGENDA_META_SP, ui.colors.muted(), false), 2);
        }
        container.setFocusable(true);
        container.setTag(item.id());
        container.setOnClickListener(view -> openDetails(item.id(), visibleCompletionAnchor(item.id(), view)));
        return container;
    }

    private CompletionAnchor visibleCompletionAnchor(long opened, View row) {
        if (recoveredView != null || updatePosition != null || timeline == null || scroll.getHeight() <= 0) return null;
        int selected = timeline.indexOfChild(row);
        if (selected < 0) return null;
        CompletionAnchor previous = null;
        for (int i = 0; i < timeline.getChildCount(); i++) {
            View neighbor = timeline.getChildAt(i);
            if (i == selected || !(neighbor.getTag() instanceof Long id)) continue;
            int offset = rowViewportY(scroll, neighbor);
            if (offset >= scroll.getHeight()) break;
            if (offset + neighbor.getHeight() <= 0) continue;
            var anchor = new CompletionAnchor(opened, id, offset);
            if (i > selected) return anchor;
            previous = anchor;
        }
        return previous;
    }

    private static int rowViewportY(ScrollView viewport, View row) {
        var position = new int[2];
        row.getLocationInWindow(position);
        int rowY = position[1];
        viewport.getLocationInWindow(position);
        return rowY - position[1];
    }

    private DetailActions detail(LinearLayout body, InboxStore.Entry entry) {
        detailDeadlineCard = null;
        if (expandedOriginals != entry.id()) expandedOriginals = -1;
        boolean cancelled = entry.general().status() == GeneralItems.Status.CANCELLED;
        String completion = ItemActions.state(entry.kind(), entry.done(), entry.submitted(), entry.general().status());
        var status = deadlineStatus(entry, point(entry));
        openCourseActions = CourseChecks.openActions(getFilesDir().toPath(), System.currentTimeMillis(), ZoneId.systemDefault());
        String courseAction = courseAction(entry);
        boolean originalDeadline = !courseAction.isEmpty() && status == Timeline.DeadlineStatus.PAST;
        ui.add(body, ui.text(title(entry), DETAIL_TITLE_SIZE, ui.colors.ink(), DETAIL_TITLE_WEIGHT), 0);
        String state = entry.demo() ? DemoAgenda.status(completion) : completion;
        if (!state.isEmpty()) ui.add(body, ui.text(state, 12, ui.colors.muted(), false), 5);
        if (!courseAction.isEmpty()) ui.add(body, ui.text(courseAction, 13, ui.colors.muted(), false), 6);
        if (!cancelled && entry.general().allDay() != null) {
            ui.add(body, knownDeadline(entry, entry.general().allDay() + "  全天", status, originalDeadline), 11);
        } else if (!cancelled && entry.correctedDeadline() != null) {
            var correction = entry.correctedDeadline();
            var zone = ZoneId.systemDefault();
            ui.add(body, knownDeadline(entry, "截止  " + DeadlineEdit.display(correction, zone), status, originalDeadline), 11);
            var source = entry.due() == null ? store.recoveredDeadline(entry, itemRules, itemRoster) : HomeworkDates.fromTime(entry.due(), false, zone);
            String basis = "本机校正" + (source != null && !source.equals(correction) ? " · 来源 " + DeadlineEdit.display(source, zone) : "");
            ui.add(body, ui.text(basis, 12, ui.colors.muted(), false), 4);
            addDeadlineNotice(body, entry, correction);
        } else if (!cancelled && entry.due() != null) {
            String deadline = entry.kind() == Intake.Kind.SCHEDULE ? "开始  " : entry.kind() == Intake.Kind.OTHER ? "事项时间  "
                    : entry.kind() == Intake.Kind.EVENT ? "报名截止  " : originalDeadline ? "原截止  " : "截止  ";
            ui.add(body, knownDeadline(entry, deadline + Reminders.date(entry.due()), status, originalDeadline), 11);
            addDeadlineNotice(body, entry, HomeworkDates.fromTime(entry.due(), false, ZoneId.systemDefault()));
        } else if (!cancelled && recoveredDate(entry) != null) {
            var found = recoveredDate(entry);
            String when = found.point(ZoneId.systemDefault()).recoveredCaption(entry.kind());
            if (originalDeadline && when.startsWith("截止")) when = "原" + when;
            ui.add(body, knownDeadline(entry, when, status, originalDeadline), 11);
            if (found.time() == null) ui.add(body, ui.text(Timeline.TIME_PENDING, 12, ui.colors.muted(), false), 4);
            if (found.approximate()) {
                ui.add(body, ui.text(DeadlinePresentation.APPROXIMATE_BASIS + "，" + DeadlinePresentation.APPROXIMATE_REMINDER,
                        12, ui.colors.muted(), false), 4);
                addCorrectionAction(body, entry);
            } else {
                addDeadlineNotice(body, entry, found);
                if (found.time() == null) addCorrectionAction(body, entry);
            }
        } else if (!cancelled && !entry.general().status().awaitingDeadline() && (entry.kind() == Intake.Kind.EVENT || entry.kind() == Intake.Kind.HOMEWORK)) {
            ui.add(body, ui.deadlineText(Timeline.WAITING_FOR_DATE, 13, status, historical(entry), false), 11);
            addCorrectionAction(body, entry);
        }
        if (entry.done() && entry.general().status().awaitingDeadline()) {
            ui.add(body, ui.deadlineText(entry.general().status().label, 13, status, true, false), 6);
        }
        if (!cancelled && applicationDeadlineConflict(entry)) {
            ui.add(body, ui.deadlineText(Timeline.APP_DEADLINE_CONFLICT, 13, status, historical(entry), false), 6);
        }
        else if (dateUnconfirmed(entry)) ui.add(body, ui.text("原消息的时间或对应事项待确认，请核对下方原文。", 13, ui.colors.muted(), false), 6);

        SummaryAnswer answer = null;
        if (CourseAssignmentPane.supports(entry) && !entry.done() && !entry.submitted()
                && (assignmentPane == null || !assignmentPane.hasDeliveredSummary() && summaryAnswer != null && summaryAnswer.dirty())) {
            if (summaryAnswer == null) summaryAnswer = new SummaryAnswer(entry);
            answer = summaryAnswer;
        }
        Button primary = null;
        if (CourseAssignmentPane.supports(entry)) {
            if (answer == null) primary = ui.button("打开平台页面", false, () -> openOriginalAssignment(entry));
        } else if (assignmentPane == null && !entry.general().status().sourceClosed() && entry.link() != null) {
            var shortcut = entry.kind() == Intake.Kind.EVENT ? itemEntry(entry, entryEvidence(entry)) : null;
            String action = shortcut == null ? ItemActions.label(entry.kind(), entry.link(), entry.submitted()) : shortcut.label();
            primary = ui.button(action + (CourseLinks.coursePage(entry.link()) ? "" : "  ↗"), true, () -> openLink(entry.link()));
        } else if (!entry.demo() && entry.kind() == Intake.Kind.HOMEWORK && entry.link() == null
                && entry.updated() >= CourseReview.cutoff(System.currentTimeMillis(), ZoneId.systemDefault())) {
            var sources = store.syncedReceipts().getOrDefault(entry.id(), Map.of());
            var provider = SourceCoverage.restoredCourseProvider(preferences.rule(), sources.keySet());
            if (provider != null) primary = ui.button("从" + provider.label + "补齐作业", false,
                    () -> LinkRouter.recoverCourse(this, provider));
        } else if (entry.demo() && entry.kind() == Intake.Kind.HOMEWORK) {
            var notices = store.evidence(entry.id()).stream()
                    .sorted(java.util.Comparator.comparingLong(InboxStore.Evidence::timestamp))
                    .map(InboxStore.Evidence::body);
            String instructions = DemoAgenda.instructions(notices);
            if (!instructions.isEmpty()) ui.add(body, ui.text(instructions, 15, ui.colors.ink(), false), SPACING_LARGE);
        } else if (assignmentPane == null && entry.kind() == Intake.Kind.HOMEWORK) {
            ui.add(body, ui.text("原消息里没有可用的提交链接。", 13, ui.colors.muted(), false), 8);
        }
        if (primary != null) {
            var primaryRow = ui.row();
            ui.weight(primaryRow, primary);
            ui.add(body, primaryRow, 11);
        }
        if (entry.kind() == Intake.Kind.HOMEWORK) {
            var work = store.workDetail(entry);
            if (work != null) {
                var brief = work.brief();
                addWorkSection(body, WorkBrief.Section.OVERVIEW, brief.displayOverview(entry.title()));
                addWorkSection(body, WorkBrief.Section.PROMPTS, brief.displayPrompts());
                addWorkAttachments(body, entry, brief);
            }
            if (CourseContentReader.supports(entry) && missingAssignmentContent(entry, work)) {
                String message = assignmentContentLoading ? "正在读取作业正文…"
                        : assignmentContentNeedsLogin ? "登录课程平台后可读取作业正文。" : "暂未读到作业正文。";
                ui.add(body, ui.text(message, 12, ui.colors.muted(), false), 6);
                if (!assignmentContentLoading) {
                    var retry = assignmentContentNeedsLogin
                            ? ui.quietButton("登录课程平台", () -> LinkRouter.connect(this, CourseSync.provider(entry.link())))
                            : ui.quietButton("重新读取", () -> {
                                stopAssignmentContent();
                                render(true);
                            });
                    ui.add(body, ui.actionRow(retry), 4);
                }
            }
        }
        if (answer != null) {
            ui.add(body, ui.text("作答", 15, ui.colors.ink(), true), 14);
            if (answer.input.getParent() instanceof ViewGroup previous) previous.removeView(answer.input);
            ui.add(body, answer.input, 7);
            if (answer.attachmentRows.getParent() instanceof ViewGroup previous) previous.removeView(answer.attachmentRows);
            ui.add(body, answer.attachmentRows, 3);
            var local = answer;
            var actions = ui.row();
            actions.addView(ui.button("附件", false, local::pick));
            ui.marginButton(actions, ui.button("暂存", false, () -> continueAssignment(entry, local, "save")));
            ui.marginButton(actions, ui.button("提交", true, () -> continueAssignment(entry, local, "submit")));
            ui.add(body, actions, 8);
            ui.add(body, ui.button("打开平台页面", false, () -> openOriginalAssignment(entry)), 2);
        }
        if (entry.demo() && entry.kind() == Intake.Kind.HOMEWORK && !entry.changed() && entry.title().contains("多元函数")) {
            ui.add(body, ui.button("模拟收到延期", false, this::postDemoChange), 8);
        }

        LinearLayout actions = ui.row();
        Button completionAction = null;
        if (!entry.general().status().sourceClosed() && !entry.submitted()) {
            var doneButton = ui.button(completionLabel(entry.done()), false, (View.OnClickListener) null);
            doneButton.setOnClickListener(view -> confirmAssignmentLeave(() -> toggleStatus(entry, doneButton)));
            completionAction = doneButton;
            ui.weight(actions, completionAction);
        }
        var more = moreButton("更多事项操作", menu -> {
            if (!entry.done() && !entry.submitted() && DeadlineEdit.eligible(entry.kind(), entry.general())) {
                menu.getMenu().add("校正截止时间").setOnMenuItemClickListener(choice -> {
                    var target = store.deadlineTarget(entry.id());
                    if (target == null) toast(AgendaSelection.STALE);
                    else composeInstruction(target);
                    return true;
                });
            }
            menu.getMenu().add("删除事项").setOnMenuItemClickListener(item -> {
                new AlertDialog.Builder(this).setTitle("删除这项信息？")
                        .setMessage("这项信息及其来源原文会从本机移除。").setNegativeButton("取消", null)
                        .setPositiveButton("删除", (dialog, which) -> confirmAssignmentLeave(() -> {
                            if (summaryAnswer != null && summaryAnswer.owns(entry)) summaryAnswer.discard();
                            String assignment = CourseLinks.assignmentKey(entry.link());
                            if (assignment != null) {
                                if (assignmentPane != null && assignmentPane.owns(entry)) {
                                    assignmentPane.close();
                                    assignmentPane = null;
                                }
                                courseDrafts.removeEditor(courseDrafts.findEditor(entry.id(), assignment).key());
                            }
                            store.delete(entry.id());
                            if (updatePosition != null) onBackPressed();
                            else {
                                openedId = -1;
                                render(false);
                            }
                        })).show();
                return true;
            });
        });
        more.setMinWidth(ui.dp(48));
        more.setMinimumWidth(ui.dp(48));
        var moreLayout = new LinearLayout.LayoutParams(-2, -2);
        moreLayout.setMarginStart(completionAction == null ? 0 : ui.dp(8));
        actions.addView(more, moreLayout);
        if (CourseAssignmentPane.supports(entry) && (entry.done() || entry.submitted())) addDraftArchive(body, entry);
        ui.add(body, actions, 14);
        return new DetailActions(primary, completionAction, more, addOriginals(body, entry));
    }

    private void addDraftArchive(LinearLayout body, InboxStore.Entry entry) {
        String key = CourseLinks.assignmentKey(entry.link());
        var current = summaryAnswer != null && summaryAnswer.owns(entry) ? summaryAnswer.snapshot() : null;
        try {
            if ((current == null || current.empty()) && !courseDrafts.hasArchive(entry.id(), key)) return;
        } catch (RuntimeException unavailable) {
            return;
        }
        var contents = ui.column();
        boolean open = expandedDraftArchive == entry.id();
        contents.setVisibility(open ? View.VISIBLE : View.GONE);
        var toggle = ui.button(open ? "收起本机草稿" : "本机草稿", false, view -> {
            boolean expand = contents.getVisibility() != View.VISIBLE;
            expandedDraftArchive = expand ? entry.id() : -1;
            contents.removeAllViews();
            contents.setVisibility(expand ? View.VISIBLE : View.GONE);
            var control = (Button) view;
            control.setText(expand ? "收起本机草稿" : "本机草稿");
            ui.disclosure(control, expand);
            if (expand) {
                readDraftArchive(contents, entry.id(), key, current);
                ui.reveal(contents, 3);
            } else ui.settle(contents);
        });
        ui.disclosure(toggle, open);
        toggle.setTextColor(ui.colors.muted());
        toggle.setBackground(ui.touchSurface(android.graphics.Color.TRANSPARENT, 8));
        var toggleLayout = new LinearLayout.LayoutParams(-2, -2);
        toggleLayout.topMargin = ui.dp(4);
        body.addView(toggle, toggleLayout);
        ui.add(body, contents, 0);
        if (open) readDraftArchive(contents, entry.id(), key, current);
    }

    private void readDraftArchive(LinearLayout contents, long entry, String key, CourseSummaryDrafts.Answer current) {
        var loading = ui.text("正在读取本机草稿…", 12, ui.colors.muted(), false);
        ui.add(contents, loading, 0);
        var app = getApplicationContext();
        draftReader.execute(() -> {
            var summary = current;
            List<CourseSummaryDrafts.Answer> editors = List.of();
            boolean incomplete = false;
            try (var local = new CourseSummaryDrafts(app)) {
                if (summary == null) summary = local.find(entry, key).answer();
            } catch (RuntimeException unavailable) {
                incomplete = true;
            }
            try (var local = new CourseSummaryDrafts(app)) {
                editors = local.findEditor(entry, key).edits().stream().map(CourseSummaryDrafts.Edit::answer)
                        .filter(answer -> !answer.empty()).collect(java.util.stream.Collectors.toList());
            } catch (RuntimeException unavailable) {
                incomplete = true;
            }
            var retainedSummary = summary != null && !summary.empty() && !editors.contains(summary) ? summary : null;
            var retainedEditors = editors;
            boolean failed = incomplete;
            main.post(() -> {
                if (isDestroyed() || expandedDraftArchive != entry || !contents.isAttachedToWindow()
                        || loading.getParent() != contents) return;
                contents.removeAllViews();
                if (retainedSummary != null) {
                    ui.add(contents, ui.text("事项摘要草稿", 12, ui.colors.muted(), true), 7);
                    addArchivedAnswer(contents, retainedSummary);
                }
                if (!retainedEditors.isEmpty()) {
                    ui.add(contents, ui.text("答题区草稿", 12, ui.colors.muted(), true), 7);
                    for (var draft : retainedEditors) addArchivedAnswer(contents, draft);
                }
                if (failed || retainedSummary == null && retainedEditors.isEmpty()) {
                    ui.add(contents, ui.text(failed ? "有本机草稿暂时无法读取，收起后可重试。" : "没有保留的本机草稿。",
                            12, ui.colors.muted(), false), 8);
                }
            });
        });
    }

    private void addArchivedAnswer(LinearLayout contents, CourseSummaryDrafts.Answer draft) {
        if (!draft.text().isEmpty()) {
            var text = ui.text(draft.text(), 14, ui.colors.ink(), false);
            text.setTextIsSelectable(true);
            text.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
            text.setBackground(ui.shape(ui.colors.paper(), ui.colors.edge(), 10));
            ui.add(contents, text, 6);
        }
        for (var file : draft.files()) {
            var row = ui.row();
            var name = ui.text(file.name(), 13, ui.colors.ink(), false);
            ui.weight(row, name);
            var open = ui.button("打开", false, () -> {
                if (!CourseDraftAttachments.open(this, file)) toast("暂时无法打开这个附件。");
            });
            open.setContentDescription("打开附件 " + file.name());
            ui.marginButton(row, open);
            ui.add(contents, row, 5);
        }
    }

    private final class DetailActions {
        private final Button primary;
        private final Button completion;
        private final Button more;
        private final Button disclosure;
        private final android.graphics.drawable.Drawable originalBackground;
        private int measuredWidth = -1;
        private boolean compact;
        private boolean wide;

        DetailActions(Button primary, Button completion, Button more, Button disclosure) {
            this.primary = primary;
            this.completion = completion;
            this.more = more;
            this.disclosure = disclosure;
            originalBackground = disclosure == null ? null : disclosure.getBackground();
        }

        void fit(int available, int contentWidth) {
            if (available == measuredWidth) return;
            measuredWidth = available;
            boolean wider = available >= ui.dp(WIDE_DETAIL);
            if (wider != wide) {
                wide = wider;
                if (disclosure != null) {
                    disclosure.getLayoutParams().width = wide ? -2 : -1;
                    disclosure.setTextColor(wide ? ui.colors.muted() : ui.colors.ink());
                    disclosure.setBackground(wide ? ui.touchSurface(android.graphics.Color.TRANSPARENT, 8) : originalBackground);
                }
            }
            boolean fits = wide && Math.max(naturalWidth(primary), naturalWidth(more) + naturalWidth(completion)) <= contentWidth;
            if (compact == fits) return;
            compact = fits;
            if (primary != null) buttonWidth(primary);
            if (completion != null) buttonWidth(completion);
        }

        private void buttonWidth(Button button) {
            var layout = (LinearLayout.LayoutParams) button.getLayoutParams();
            layout.width = compact ? -2 : 0;
            layout.weight = compact ? 0 : 1;
            button.setLayoutParams(layout);
        }

        private int naturalWidth(Button button) {
            if (button == null) return 0;
            int unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            button.measure(unspecified, unspecified);
            return button.getMeasuredWidth() + (button == more ? 0 : ui.dp(8));
        }
    }

    private void addWorkAttachments(LinearLayout body, InboxStore.Entry entry, WorkBrief work) {
        for (var image : work.images()) courseMedia.addImage(ui, body, image, entry.link());
        var files = work.files();
        if (files.isEmpty()) return;
        var header = ui.row();
        ui.weight(header, ui.text("附件", 14, ui.colors.ink(), true));
        header.addView(ui.text(files.size() + " 个文件", 12, ui.colors.muted(), false));
        ui.add(body, header, 8);
        for (var file : files) {
            var card = ui.row();
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setBackground(ui.shape(ui.colors.paper(), ui.colors.edge(), 10));
            card.setPadding(ui.dp(12), ui.dp(7), ui.dp(8), ui.dp(7));
            var info = ui.column();
            ui.add(info, ui.text(file.name(), 14, ui.colors.ink(), true), 0);
            if (!file.metadata().isEmpty()) {
                ui.add(info, ui.text(file.metadata(), SUPPORTING_TEXT_SIZE, ui.colors.muted(), false), 2);
            }
            ui.weight(card, info);
            var fileView = ui.column();
            ui.add(fileView, card, 0);
            if (CourseMedia.previewable(file)) {
                String address = file.embedId().isEmpty() ? file.href() : CourseMedia.preview(entry.link(), file);
                var preview = ui.button("预览", false, () -> {});
                preview.setContentDescription(CoursePreviewFeedback.actionDescription("预览", file.name()));
                preview.setOnClickListener(view -> courseMedia.togglePreview(ui, fileView, preview, address, "预览", file.name()));
                ui.marginButton(card, preview);
            }
            if (CourseMedia.downloadable(file)) {
                var download = ui.button("下载", false, () -> courseMedia.download(entry.link(), file));
                download.setContentDescription("下载 " + file.name());
                ui.marginButton(card, download);
            }
            ui.add(body, fileView, 5);
        }
    }

    private void addWorkSection(LinearLayout body, WorkBrief.Section section, String text) {
        if (text.isBlank()) return;
        var content = ui.text(text, BODY_TEXT_SIZE, ui.colors.body(), false);
        content.setTextIsSelectable(true);
        if (section == WorkBrief.Section.PROMPTS) content.setTag(section);
        else {
            var heading = ui.text(section.label, SECTION_SIZE, ui.colors.ink(), true);
            heading.setTag(section);
            ui.add(body, heading, SPACING_LARGE);
        }
        ui.add(body, content, section == WorkBrief.Section.PROMPTS ? SPACING_SMALL : 4);
    }

    private Button addOriginals(LinearLayout body, InboxStore.Entry entry) {
        List<InboxStore.Evidence> records = store.evidence(entry.id());
        if (records.isEmpty()) return null;
        boolean open = expandedOriginals == entry.id();
        var originals = ui.column();
        originals.setVisibility(open ? View.VISIBLE : View.GONE);
        if (open) fillOriginals(originals, entry, records);
        ui.line(body, 10);
        var toggle = ui.button(originalLabel(open, records.size()), false, view -> {
            boolean expand = originals.getVisibility() != View.VISIBLE;
            expandedOriginals = expand ? entry.id() : -1;
            if (expand && originals.getChildCount() == 0) fillOriginals(originals, entry, records);
            originals.setVisibility(expand ? View.VISIBLE : View.GONE);
            var control = (Button) view;
            control.setText(originalLabel(expand, records.size()));
            ui.disclosure(control, expand);
            if (expand) ui.reveal(originals, 3);
            else ui.settle(originals);
        });
        ui.disclosure(toggle, open);
        ui.add(body, toggle, 9);
        ui.add(body, originals, 0);
        return toggle;
    }

    private static String originalLabel(boolean open, int count) {
        return (open ? "收起来源原文" : "展开来源原文") + " · " + count + " 条";
    }

    private void fillOriginals(LinearLayout body, InboxStore.Entry entry, List<InboxStore.Evidence> records) {
        for (InboxStore.Evidence evidence : records) {
            LinearLayout card = ui.panel(ui.colors.rail());
            String label = evidence.web() ? "网页汇入" : evidence.source().label;
            String origin = evidence.context().isEmpty() ? label : label + " · " + evidence.context();
            ui.add(card, ui.text(origin, 13, ui.colors.accentText(), true), 0);
            ui.add(card, ui.text(Reminders.date(evidence.timestamp()), 12, ui.colors.muted(), false), 3);
            TextView quote = ui.text(evidence.body(), 14, ui.colors.body(), false);
            quote.setTextIsSelectable(true);
            ui.add(card, quote, 7);
            if (evidence.link() != null && !evidence.link().equals(entry.link())) {
                LinearLayout row = ui.row();
                row.addView(ui.button("打开这条来源的链接", false, () -> openLink(evidence.link())));
                ui.add(card, row, 5);
            }
            ui.add(body, card, 8);
        }
    }

    private void settings(LinearLayout body) {
        var rule = preferences.rule();
        var sourceSection = ui.column();
        var rulesSection = ui.column();
        var devicesSection = ui.column();
        var modelsSection = ui.column();
        ui.add(body, ui.actionRow(settingsJump("通知", sourceSection), settingsJump("规则", rulesSection),
                settingsJump("设备", devicesSection), settingsJump("模型", modelsSection)), 0);
        if (onboardingActive) {
            boolean lime = ui.colors == app.easyddl.core.PaperColors.LIME;
            ui.add(body, ui.actionRow(ui.quietButton("自定义配色", this::editAppearance)), SPACING_SMALL);
            if (lime || !InterfaceStyle.DEFAULT.equals(ui.style)) {
                ui.add(body, ui.quietButton("恢复默认外观", () -> {
                    if (restoreDefaultAppearance()) render(true);
                    else toast("暂时无法保存外观。");
                }), SPACING_SMALL);
            }
        } else addAppearanceSettings(body);
        ui.add(body, updates.settings(ui), SPACING_LARGE);
        ui.add(body, ui.actionRow(ui.quietButton(Feedback.INVITATION, this::openFeedback)), SPACING_SMALL);
        ui.add(body, sourceSection, SPACING_LARGE);
        ui.add(body, rulesSection, SPACING_LARGE);
        ui.add(body, devicesSection, SPACING_LARGE);
        ui.add(body, modelsSection, SPACING_LARGE);
        ui.add(sourceSection, settingsHeading("通知与来源", 17), 0);
        if (deviceSync != null && SourceCoverage.recoveryAvailable(deviceSync.view().status())) {
            int missing = sourceRecoveryTargets().size();
            if (missing > 0) ui.add(sourceSection, ui.button(SourceCoverage.recoveryLabel(missing), false, this::openSourceRecovery), 5);
        }
        LinearLayout capture = ui.panel(ui.colors.surface());
        ui.add(capture, settingsHeading("系统通知采集", BODY_SIZE), 0);
        boolean configured = notificationSourcesConfigured(rule);
        boolean granted = listenerGranted();
        boolean enabled = preferences.capturing();
        boolean connected = NotificationCapture.isConnected();
        String captureState = notificationCoverageState(configured, granted, enabled, connected);
        int captureTint = !configured || !enabled ? ui.colors.muted() : granted && connected ? ui.colors.green() : ui.colors.ochre();
        ui.add(capture, ui.text(captureState, CAPTION_SIZE, captureTint, true), 4);
        var notificationDetails = ui.column();
        for (Intake.Source source : NotificationReplay.SOURCES) {
            ui.add(notificationDetails, settingsHeading(source.label, SECTION_SIZE), SPACING_SMALL);
            ui.add(notificationDetails, ui.text(notificationSourceCoverage(source, rule), CAPTION_SIZE, ui.colors.muted(), false), 3);
        }
        LinearLayout captureButtons = ui.actionRow();
        if (configured && (!granted || !enabled || !connected)) {
            String activation = !granted ? "授权采集" : !enabled ? "开启采集" : "重新接入通知";
            captureButtons.addView(ui.button(activation, false, this::enableCapture));
        }
        if (configured && granted && enabled) {
            captureButtons.addView(ui.quietButton("暂停采集", () -> {
                preferences.setCapturing(false);
                render(true);
            }));
        }
        if (captureButtons.getChildCount() > 0) ui.add(capture, captureButtons, 8);
        addSettingsDisclosure(capture, "通知覆盖详情", notificationDetails);
        ui.line(capture, SPACING_MEDIUM);
        LinearLayout web = ui.column();
        ui.add(web, settingsHeading("网页汇入", BODY_SIZE), 0);
        var feeds = preferences.webFeeds();
        var waiting = preferences.pendingWebsites();
        boolean webIncluded = rule.sources().contains(Intake.Source.IMPORT);
        boolean activeFeeds = !rule.activeWebFeeds(feeds).isEmpty();
        String webState = !activeFeeds && !webIncluded && (!feeds.isEmpty() || !waiting.isEmpty()) ? "网页汇入已暂停"
                : feeds.isEmpty() ? waiting.isEmpty() ? "尚未添加网页源" : "等待网页接入"
                : WebFeedJob.scheduled(this) ? "Android 在有网络时安排检查" : "等待安排网页检查";
        ui.add(web, ui.text(webState, CAPTION_SIZE, ui.colors.muted(), false), 4);
        var feedDetails = ui.column();
        for (String details : WebFeedJob.checks(this).describe(feeds, rule, Reminders::date)) {
            ui.add(feedDetails, ui.text(details, CAPTION_SIZE, ui.colors.muted(), false), 5);
        }
        if (feedDetails.getChildCount() > 0) addSettingsDisclosure(web, "网页检查详情", feedDetails);
        for (var site : waiting) ui.add(web, ui.text(site.summary(webIncluded, Reminders::date), CAPTION_SIZE, ui.colors.ink(), false), 5);
        if (preferences.calendarAddressPending()) ui.add(web, ui.text(InstructionPlan.CALENDAR_WAITING, 13, ui.colors.ink(), false), 5);
        var awaitingWeb = preferences.pendingWebAddresses();
        for (String line : PendingWebAddress.summaries(awaitingWeb)) ui.add(web, ui.text(line, 13, ui.colors.ink(), false), 5);
        var webActions = ui.actionRow();
        webActions.addView(ui.button("管理网页源", false, this::manageFeeds));
        if (activeFeeds) webActions.addView(ui.quietButton("立即更新", this::requestFeedUpdate));
        ui.add(web, webActions, 8);
        if (!waiting.isEmpty()) ui.add(web, ui.button("待接入网页", false, this::managePendingWebsites), 5);
        if (preferences.calendarAddressPending()) ui.add(web, ui.button(InstructionPlan.CALENDAR_ADDRESS, false, () -> editSourceAddress(true)), 5);
        if (!awaitingWeb.isEmpty()) ui.add(web, ui.button(PendingWebAddress.FILL, false, () -> editSourceAddress(false)), 5);
        ui.add(capture, web, SPACING_MEDIUM);
        applicationNoticeSettings(capture);
        ui.add(sourceSection, capture, SPACING_SMALL);

        ui.add(rulesSection, settingsHeading("规则与提醒", 17), 0);
        LinearLayout rules = ui.panel(ui.colors.surface());
        ui.add(rules, settingsHeading("汇入规则", BODY_SIZE), 0);
        ui.add(rules, ui.text(ruleSummary(rule), CAPTION_SIZE, ui.colors.muted(), false), 4);
        var ruleActions = ui.actionRow(ui.button("编辑规则", false, this::editRule));
        if (!rule.chatAdditions().isEmpty()) ruleActions.addView(ui.quietButton("停止一条群聊汇入", this::stopChatRule));
        ui.add(rules, ruleActions, SPACING_SMALL);
        if (!itemRules.rules().isEmpty()) {
            ui.line(rules, SPACING_SMALL);
            ui.add(rules, settingsHeading("事项规则", BODY_SIZE), SPACING_MEDIUM);
            ui.add(rules, ui.text(itemRules.summary(), CAPTION_SIZE, ui.colors.muted(), false), 4);
            ui.add(rules, ui.actionRow(ui.quietButton(ItemRules.REMOVE_ACTION, this::removeItemRule)), 4);
        }
        ui.line(rules, SPACING_SMALL);
        ui.add(rules, settingsHeading("提醒通知", BODY_SIZE), SPACING_MEDIUM);
        String reminderStatus;
        String reminderAction;
        switch (Reminders.notificationState(this)) {
            case ALLOWED -> { reminderStatus = "提醒通知已开启"; reminderAction = "管理EasyDDL的提醒通知"; }
            case PERMISSION_DENIED -> { reminderStatus = "通知权限未开启，到点不会提醒"; reminderAction = "允许通知"; }
            case APP_DISABLED -> { reminderStatus = "系统已关闭EasyDDL的通知，到点不会提醒"; reminderAction = "去系统设置开启"; }
            case CHANNEL_DISABLED -> { reminderStatus = "「事项提醒」频道已关闭，到点不会提醒"; reminderAction = "去系统设置开启"; }
            default -> { reminderStatus = "提醒通知状态待确认"; reminderAction = "检查通知设置"; }
        }
        ui.add(rules, ui.text(reminderStatus, CAPTION_SIZE, ui.colors.muted(), false), 4);
        guideReminderButton = ui.quietButton(reminderAction, this::requestReminderPermission);
        ui.add(rules, ui.actionRow(guideReminderButton), 4);
        ui.add(rulesSection, rules, SPACING_SMALL);

        ui.add(devicesSection, settingsHeading("设备与同步", 17), 0);
        if (deviceSync != null) SyncSettings.add(this, ui, devicesSection, deviceSync);
        var widget = ui.panel(ui.colors.surface());
        ui.add(widget, settingsHeading(getString(R.string.deadline_widget_title), BODY_SIZE), 0);
        guideWidgetButton = ui.button(getString(DeadlineWidget.placed(this) ? R.string.deadline_widget_view_setup : R.string.deadline_widget_setup),
                false, () -> DeadlineWidgetSetup.show(this, ui));
        ui.add(widget, ui.actionRow(guideWidgetButton), 4);
        ui.add(devicesSection, widget, SPACING_SMALL);

        ui.add(modelsSection, settingsHeading("模型", 17), 0);
        LinearLayout provider = ui.panel(ui.colors.surface());
        ModelClient.Configuration config = model.configuration();
        ui.add(provider, settingsHeading(config.url().isEmpty() ? "尚未配置模型" : config.model(), BODY_SIZE), 0);
        if (!config.url().isEmpty()) ui.add(provider, ui.text("已保存 " + preferences.homeworkPatterns().count() + " 条通知规则",
                CAPTION_SIZE, ui.colors.muted(), false), 4);
        ui.add(provider, ui.actionRow(ui.button("配置兼容模型", false, this::configureModel),
                ui.quietButton(ModelUsage.LABEL, this::showModelUsage)), SPACING_SMALL);
        ui.add(provider, ui.actionRow(ui.quietButton(AgentPrompt.LABEL, this::editAgentPrompt)), 3);
        addReplyTone(provider);
        ui.add(modelsSection, provider, SPACING_SMALL);

        ui.add(body, settingsHeading("示例数据", 17), SPACING_LARGE);
        var tools = ui.panel(ui.colors.surface());
        ui.add(tools, ui.actionRow(ui.button("体验示例", false, this::loadDemo), ui.quietButton("清除示例", () -> {
            store.deleteDemo();
            toast("示例已清除");
        }), ui.quietButton("使用引导", this::replayGuide)), 5);
        ui.add(body, tools, SPACING_SMALL);
        var version = ui.text("EasyDDL · Android " + BuildConfig.VERSION_NAME, CAPTION_SIZE, ui.colors.muted(), false);
        version.setGravity(Gravity.CENTER_HORIZONTAL);
        ui.add(body, version, SPACING_LARGE);
    }

    private void addAppearanceSettings(LinearLayout body) {
        ui.add(body, settingsHeading("外观与动效", 17), SPACING_LARGE);
        var appearance = ui.panel(ui.colors.surface());
        ui.add(appearance, settingsHeading("应用内过渡动效", BODY_SIZE), 0);
        boolean motion = ui.style.motion();
        ui.add(appearance, ui.text(SettingsMotion.status(motion, ValueAnimator.areAnimatorsEnabled()),
                CAPTION_SIZE, ui.colors.muted(), false), 4);
        ui.add(appearance, ui.actionRow(ui.button("设置过渡动效", false, this::editSettingsMotion),
                ui.quietButton("自定义配色", this::editAppearance)), SPACING_SMALL);
        boolean lime = ui.colors == app.easyddl.core.PaperColors.LIME;
        if (lime || !InterfaceStyle.DEFAULT.equals(ui.style)) {
            ui.add(appearance, ui.quietButton("恢复默认外观…", this::confirmDefaultAppearance), SPACING_SMALL);
        }
        ui.add(body, appearance, SPACING_SMALL);
    }

    private void confirmDefaultAppearance() {
        var dialog = new AlertDialog.Builder(this).setTitle("恢复默认外观？")
                .setMessage("自定义配色、字号、间距、布局和应用内动效会恢复默认。事项和来源设置不会改变。")
                .setNegativeButton("取消", null)
                .setPositiveButton("恢复默认", null)
                .show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            if (!restoreDefaultAppearance()) {
                toast("暂时无法保存外观。");
                return;
            }
            dialog.dismiss();
            render(true);
        });
    }

    private void editSettingsMotion() {
        var path = getFilesDir().toPath();
        var choices = new String[]{SettingsMotion.FOLLOW_SYSTEM, SettingsMotion.REDUCE};
        var selection = new int[]{InterfaceStyle.read(path).motion() ? 0 : 1};
        var dialog = new AlertDialog.Builder(this)
                .setTitle("应用内过渡动效")
                .setSingleChoiceItems(choices, selection[0], (window, which) -> selection[0] = which)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", null)
                .show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            boolean followsSystem = selection[0] == 0;
            try {
                SettingsMotion.save(path, followsSystem);
            } catch (java.io.IOException unavailable) {
                toast("暂时无法保存动效设置。");
                return;
            }
            dialog.dismiss();
            ui = new Paper(this);
            render(true);
            toast(SettingsMotion.savedStatus(followsSystem, ValueAnimator.areAnimatorsEnabled()));
        });
    }

    private TextView settingsHeading(String title, int size) {
        var heading = ui.text(title, size, ui.colors.ink(), true);
        ui.heading(heading);
        return heading;
    }

    private Button settingsJump(String label, View section) {
        return ui.quietButton(label, () -> {
            if (!settingsOpen || scroll == null || !section.isShown()) return;
            var bounds = new Rect();
            section.getDrawingRect(bounds);
            scroll.offsetDescendantRectToMyCoords(section, bounds);
            int position = Math.max(0, bounds.top - ui.dp(SPACING_SMALL));
            if (SettingsMotion.enabled(ui.style.motion(), ValueAnimator.areAnimatorsEnabled()))
                scroll.smoothScrollTo(0, position);
            else scroll.scrollTo(0, position);
        });
    }

    private void addSettingsDisclosure(LinearLayout parent, String label, LinearLayout details) {
        details.setVisibility(View.GONE);
        var button = ui.quietButton(label, view -> {
            boolean open = details.getVisibility() != View.VISIBLE;
            details.setVisibility(open ? View.VISIBLE : View.GONE);
            view.setSelected(open);
            ui.disclosure((Button) view, open);
        });
        ui.disclosure(button, false);
        ui.add(parent, ui.actionRow(button), 4);
        ui.add(parent, details, 0);
    }

    private void showModelUsage() {
        var content = dialogContent();
        var usage = model.usage();
        ui.add(content, ui.text("仅统计本机收到的模型响应。", CAPTION_SIZE, ui.colors.muted(), false), 0);
        addUsagePeriod(content, "今天", usage.today());
        addUsagePeriod(content, "近 7 天", usage.week());
        if (usage.latest() != null || usage.week().measured() > 0 || usage.week().unreported() > 0) {
            var latest = usage.latest();
            addUsagePeriod(content, "最近一次", new ModelUsage.Summary(latest, latest == null ? 0 : 1, latest == null ? 1 : 0));
        }
        ui.styleSettingsDialog(new AlertDialog.Builder(this).setTitle(ModelUsage.LABEL).setView(scrollDialog(content))
                .setPositiveButton("关闭", null).show());
    }

    private void addReplyTone(LinearLayout parent) {
        var directory = getFilesDir().toPath();
        var choices = AgentPrompt.Tone.values();
        var current = AgentPrompt.tone(directory);
        var title = ui.text(AgentPrompt.TONE, BODY_SIZE, ui.colors.ink(), true);
        ui.add(parent, title, SPACING_MEDIUM);
        var slider = new android.widget.SeekBar(this);
        slider.setMax(choices.length - 1);
        slider.setProgress(current.ordinal());
        slider.setContentDescription(AgentPrompt.TONE + "，" + current.label);
        slider.setProgressTintList(android.content.res.ColorStateList.valueOf(ui.colors.accentText()));
        slider.setThumbTintList(android.content.res.ColorStateList.valueOf(ui.colors.accentText()));
        var tick = new android.graphics.drawable.GradientDrawable();
        tick.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        tick.setColor(ui.colors.muted());
        tick.setSize(ui.dp(4), ui.dp(4));
        slider.setTickMark(tick);
        ui.add(parent, slider, 0);
        var names = ui.row();
        for (var choice : choices) {
            var label = ui.text(choice.label, CAPTION_SIZE, ui.colors.body(), choice == current);
            label.setGravity(Gravity.CENTER);
            label.setMinimumHeight(ui.dp(48));
            label.setGravity(Gravity.CENTER);
            label.setOnClickListener(view -> slider.setProgress(choice.ordinal()));
            ui.weight(names, label);
        }
        ui.add(parent, names, 0);
        slider.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(android.widget.SeekBar bar) {}
            @Override public void onProgressChanged(android.widget.SeekBar bar, int position, boolean user) {
                slider.setContentDescription(AgentPrompt.TONE + "，" + choices[position].label);
                for (int index = 0; index < choices.length; index++) {
                    ((TextView) names.getChildAt(index)).setTextColor(index == position ? ui.colors.accentText() : ui.colors.body());
                }
                if (!slider.isPressed()) save(position);
            }
            @Override public void onStopTrackingTouch(android.widget.SeekBar bar) { save(bar.getProgress()); }
            private void save(int position) {
                try {
                    if (AgentPrompt.tone(directory) != choices[position]) AgentPrompt.saveTone(directory, choices[position]);
                } catch (java.io.IOException unavailable) { toast("暂时无法保存回复风格。"); }
            }
        });
    }

    private void editAgentPrompt() {
        String defaults = AgentPrompt.ANDROID;
        var directory = getFilesDir().toPath();
        String current;
        try { current = AgentPrompt.read(directory, defaults); }
        catch (java.io.IOException unavailable) { toast("无法读取提示词。"); return; }
        var form = dialogContent();
        var editor = field(AgentPrompt.LABEL, current, 7);
        editor.setMaxLines(12);
        editor.setSelection(0);
        ui.add(form, ui.text(AgentPrompt.HINT, CAPTION_SIZE, ui.colors.muted(), false), 0);
        ui.add(form, editor, SPACING_SMALL);
        var dialog = new AlertDialog.Builder(this).setTitle(AgentPrompt.LABEL).setView(scrollDialog(form))
                .setNegativeButton("取消", null).setNeutralButton(AgentPrompt.RESET, null)
                .setPositiveButton("保存", null).show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            editor.setText(defaults);
            editor.setSelection(0);
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                AgentPrompt.save(directory, editor.getText().toString(), defaults);
                dialog.dismiss();
            } catch (IllegalArgumentException invalid) { editor.setError(invalid.getMessage()); }
            catch (java.io.IOException unavailable) { editor.setError("无法保存提示词。"); }
        });
    }

    private void addUsagePeriod(LinearLayout content, String period, ModelUsage.Summary usage) {
        ui.line(content, SPACING_MEDIUM);
        ui.add(content, settingsHeading(period, SECTION_SIZE), SPACING_SMALL);
        var format = java.text.NumberFormat.getIntegerInstance();
        if (usage.measured() > 0) {
            var tokens = usage.tokens();
            var total = ui.text(format.format(tokens.total()) + " Token", DEADLINE_TIME_SIZE, ui.colors.ink(), true);
            total.setFontFeatureSettings("tnum");
            ui.add(content, total, 3);
            ui.add(content, ui.text("输入 " + format.format(tokens.input()) + " · 输出 " + format.format(tokens.output()),
                    CAPTION_SIZE, ui.colors.muted(), false), 2);
        } else if (usage.unreported() == 0) {
            ui.add(content, ui.text("暂无模型响应", CAPTION_SIZE, ui.colors.muted(), false), 4);
        }
        if (usage.unreported() > 0) ui.add(content, ui.text(format.format(usage.unreported()) + " 次响应未提供用量",
                CAPTION_SIZE, ui.colors.muted(), false), 4);
    }

    private static String notificationCoverageState(boolean configured, boolean granted, boolean enabled, boolean connected) {
        if (!configured) return "当前规则未纳入通知来源";
        if (!granted) return "需要系统授权";
        if (!enabled) return "通知采集已暂停";
        return connected ? "系统通知已接入" : "已授权 · 通知服务等待连接";
    }

    private boolean notificationSourcesConfigured(Intake.Rule rule) {
        return !preferences.appNotices().isEmpty() || NotificationReplay.SOURCES.stream().anyMatch(rule::usesSource);
    }

    private String notificationSourceCoverage(Intake.Source source, Intake.Rule rule) {
        if (!rule.usesSource(source)) return "未纳入当前汇入规则";
        String coverage = SourceCoverage.notificationEvidence(preferences.lastNotificationBody(source, rule),
                preferences.lastNotification(source, rule), Reminders::date);
        if (rule.chatRoutes(source).stream().anyMatch(route -> !route.groups(source).isEmpty())) coverage += " · 指定群需通知提供群标识";
        if (source == Intake.Source.QQ && rule.currentQqCourses()) coverage += "\n" + CourseChatGroups.coverage(this);
        var replay = NotificationReplay.checked(getFilesDir().toPath(), rule, source);
        if (replay != null) coverage += "\n" + replay.describe(Reminders::date);
        return coverage;
    }

    private boolean listenerGranted() {
        return NotificationCapture.granted(this);
    }

    private void enableCapture() {
        preferences.setCapturing(true);
        if (!listenerGranted()) openCaptureSettings(-1);
        else {
            refreshNotificationConnection();
            render(true);
        }
    }

    private void refreshNotificationConnection() {
        if (!preferences.capturing() || !listenerGranted()) return;
        if (NotificationCapture.isConnected()) NotificationCapture.refreshActive();
        else NotificationCapture.reconnect(this);
    }

    private void replayNotificationsAfterRules(Intake.Rule previous, Intake.Rule proposed) {
        var changed = NotificationReplay.changed(previous, proposed);
        if (changed.isEmpty()) {
            if (previous.equals(proposed)) refreshNotificationConnection();
            return;
        }
        replayNotificationScopes(changed);
    }

    private void replayNotificationScopes(java.util.Map<Intake.Source, String> scopes) {
        NotificationCapture.replayChanges(this, scopes);
    }

    private boolean openCaptureSettings(int request) {
        if (Build.VERSION.SDK_INT >= 30) {
            var listener = new android.content.ComponentName(this, NotificationCapture.class);
            var detail = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener.flattenToString());
            if (openSystemSettings(detail, request)) return true;
        }
        if (openSystemSettings(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), request)) return true;
        toast("请在系统设置中搜索「通知使用权」，允许EasyDDL读取通知。");
        return openSystemSettings(new Intent(Settings.ACTION_SETTINGS), request);
    }

    private boolean openSystemSettings(Intent intent, int request) {
        try {
            if (request >= 0) startActivityForResult(intent, request);
            else startActivity(intent);
            return true;
        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    private void requestReminderPermission() {
        if (Reminders.notificationState(this) == Reminders.NotificationState.PERMISSION_DENIED
                && Build.VERSION.SDK_INT >= 33 && !reminderPermissionRequested) {
            reminderPermissionRequested = true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REMINDER_PERMISSION);
            return;
        }
        if (!openSystemSettings(Reminders.notificationSettings(this), REMINDER_SETTINGS)) {
            toast("无法打开系统通知设置，请在系统设置中搜索 EasyDDL。");
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != REMINDER_PERMISSION) return;
        // A granted runtime permission does not reopen notifications disabled at app/channel level.
        var state = Reminders.notificationState(this);
        Reminders.schedule(this);
        toast(switch (state) {
            case ALLOWED -> "提醒通知已开启";
            case PERMISSION_DENIED -> "通知权限未开启，可在系统设置中允许。";
            case APP_DISABLED -> "系统已关闭 EasyDDL 的通知，请在系统设置中开启。";
            case CHANNEL_DISABLED -> "「事项提醒」频道已关闭，请在系统设置中开启。";
        });
        if (settingsOpen) render(true);
    }

    private void openLink(String link) {
        if (!LinkRouter.open(this, link)) toast("这台设备没有可打开该链接的应用。");
    }

    private String previewItemRules(ItemRules current, ItemRules draft) {
        var roster = CourseChatGroups.roster(this);
        return draft.preview(current, store.all().stream().filter(item -> !item.done()).map(item -> {
            var original = itemFacts(item, roster);
            var date = recoverDate(item, draft, roster);
            var projected = store.itemFacts(item, roster, date != null ? date.day() : item.due() == null ? null : point(item).day());
            return new ItemRules.PreviewItem(original, projected, item.reminderOverride());
        }));
    }

    private void instructionDialog() { composeInstruction(null); }

    private void openIntakePage() {
        openIntakePage("", null);
    }

    private void openIntakePage(String initial, String message) {
        boolean changed = !intakePage();
        if (!initial.isEmpty()) {
            cancelIntakeRequest();
            intakeDraft = initial;
            intakeFollowUp = null;
            intakePreview = null;
            intakeMessage = "";
            intakeNeedsModel = false;
            intakeActions = List.of();
            intakeReplyExpected = false;
        }
        if (message != null) {
            intakeMessage = message;
            intakeNeedsModel = true;
        }
        intakeOpen = true;
        sourcesOpen = false;
        settingsOpen = false;
        if (changed) navigate();
        else if (!initial.isEmpty() || message != null) render(true);
    }

    private void leaveIntake() {
        if (!intakeOpen) return;
        hideIntakeKeyboard();
        cancelIntakeRequest();
        intakeReplyExpected = false;
        intakeEditor = null;
        intakeOpen = false;
    }

    private void cancelIntakeRequest() {
        actions.end(INTAKE_ACTION);
        if (intakeCampus != null) {
            intakeCampus.cancel();
            intakeCampus = null;
        }
        if (intakeRequest == null) return;
        ++intakeGeneration;
        intakeRequest.cancel(true);
        intakeRequest = null;
    }

    private void newIntakeConversation() {
        hideIntakeKeyboard();
        cancelIntakeRequest();
        intakeConversation.clear();
        intakeFollowUp = null;
        clearIntakeDraft();
        intakeMessage = "";
        intakePreview = null;
        intakeActions = List.of();
        intakeNeedsModel = false;
        intakeReplyExpected = false;
        render(false);
    }

    private void hideIntakeKeyboard() {
        var keyboard = getSystemService(android.view.inputmethod.InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(root.getWindowToken(), 0);
    }

    private void intake(LinearLayout body) {
        intakeExampleOptions = null;
        intakePreviewCard = null;
        intakePreviewRegion = null;
        if (intakeFollowUp != null && !intakeConversation.isEmpty()) {
            var current = intakeFollowUp.current(this, preferences, courses, notificationSourcesConfigured(preferences.rule()));
            intakeConversation.reply(current.text());
            intakeActions = intakeConnectionActions(current);
        }
        var turns = intakeConversation.turns();
        var preview = intakePreview;
        if (turns.isEmpty()) {
            boolean idle = intakeMessage.isBlank() && preview == null && intakeRequest == null
                    && intakeCampus == null && intakeActions.isEmpty();
            if (idle) body.setGravity(Gravity.BOTTOM);
            var welcome = ui.text("想汇入或处理什么？", PAGE_TITLE_SIZE, ui.colors.ink(), true);
            ui.heading(welcome);
            ui.add(body, welcome, 0);
            ui.add(body, intakeExamples(), SPACING_MEDIUM);
            if (InstructionPlan.readyForSuggestions(intakeDraft)) {
                var suggestion = IntakeFeedback.suggestion(getFilesDir().toPath(), preferences.rule(), preferences.appNotices(),
                        System.currentTimeMillis());
                if (suggestion != null) addIntakeSuggestion(body, suggestion);
            }
        }
        for (int index = 0; index < turns.size(); index++) {
            var turn = turns.get(index);
            addIntakeBubble(body, turn.message(), true, index == 0 ? SPACING_SMALL : SPACING_LARGE);
            boolean previewFollows = preview != null && index == turns.size() - 1 && turn.reply().equals(INTAKE_PREVIEW_READY);
            if (!turn.reply().isEmpty() && !previewFollows) addIntakeBubble(body, turn.reply(), false, SPACING_MEDIUM);
        }
        if (!intakeMessage.isBlank() && !(preview != null && intakeMessage.equals(INTAKE_PREVIEW_READY))) addIntakeBubble(body, intakeMessage, false, SPACING_MEDIUM);
        if (intakeRequest != null || intakeCampus != null) {
            var pending = ui.text(intakeCampus == null ? "正在处理…" : "正在核对讲座与课表…", 13, ui.colors.muted(), false);
            pending.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            ui.add(body, pending, 8);
        }
        if (intakeNeedsModel) ui.add(body, ui.button("配置模型", false, this::configureIntakeModel), 8);
        if (!intakeActions.isEmpty()) {
            var choices = new IntakeChoices(this, ui.dp(SPACING_SMALL), false);
            for (var action : intakeActions) choices.addView(ui.button(action.label(), action.primary(), action.action()));
            ui.add(body, choices, SPACING_SMALL);
        }
        if (preview != null) {
            var region = ui.column();
            intakePreviewRegion = region;
            var card = ui.panel(ui.colors.surface());
            intakePreviewCard = card;
            boolean compact = getResources().getConfiguration().screenHeightDp < 480;
            if (compact) card.setPaddingRelative(ui.dp(SPACING_LARGE), ui.dp(SPACING_SMALL),
                    ui.dp(SPACING_LARGE), ui.dp(SPACING_SMALL));
            var heading = ui.text("规则预览 · 待确认", 16, ui.colors.ink(), true);
            ui.heading(heading);
            ui.add(card, heading, 0);
            heading.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            var actions = new IntakeChoices(this, ui.dp(SPACING_SMALL), true);
            var detail = ui.column();
            if (preview.overview() != null) {
                addIntakeRules(detail, preview.sections(), preview.examples());
                IntakeReviewView.attach(ui, card, preview.overview(), detail, actions, compact);
            }
            actions.addView(ui.quietButton("继续调整", () -> adjustIntakePreview(true)));
            actions.addView(ui.button("应用规则", true, () -> {
                if (!IntakeComposeDraft.canApplyPreview(intakePreview, preview, intakeDraft, preview.sourceText())) return;
                intakePreview = null;
                clearIntakeDraft();
                applyingIntakePreview = true;
                intakeReply("正在应用规则…", List.of());
                preview.apply().run();
            }));
            ui.add(card, actions, compact ? 0 : SPACING_SMALL);
            if (preview.overview() != null) ui.add(card, detail, 0);
            if (preview.overview() == null) addIntakeRules(card, preview.sections(), preview.examples());
            ui.add(region, card, 0);
            addIntakeSamples(region, preview.examples());
            ui.add(body, region, SPACING_MEDIUM);
        }
    }

    private View intakeExamples() {
        var examples = new IntakeChoices(this, ui.dp(SPACING_SMALL), false);
        intakeExampleOptions = examples;
        refreshIntakeExamples();
        return examples;
    }

    private void refreshIntakeExamples() {
        var examples = intakeExampleOptions;
        if (examples == null) return;
        examples.removeAllViews();
        for (var example : IntakeExamples.composer(intakeUseModel && !model.configuration().url().isEmpty())) {
            var chip = ui.quietButton(example.label(), () -> {
                fillIntake(example.text());
                if (example.text().startsWith(IntakeExamples.PASTE_PLACEHOLDER) && intakeEditor != null) {
                    intakeEditor.setSelection(0, IntakeExamples.PASTE_PLACEHOLDER.length());
                }
            });
            chip.setBackground(ui.touchSurface(ui.colors.rail(), ui.colors.rail(), COMPOSER_RADIUS));
            examples.addView(chip);
        }
    }

    private void addIntakeBubble(LinearLayout body, String text, boolean sent, int spacing) {
        var row = ui.row();
        row.setGravity(sent ? Gravity.END : Gravity.START);
        var colors = ui.colors;
        CharSequence content = text;
        if (!sent) {
            var rendered = android.text.Html.fromHtml(AgentMarkdown.narrowHtml(text), android.text.Html.FROM_HTML_MODE_COMPACT);
            int end = rendered.length();
            while (end > 0 && rendered.charAt(end - 1) == '\n') end--;
            content = rendered.subSequence(0, end);
        }
        var bubble = ui.text(content, BODY_SIZE, colors.body(), false);
        if (!sent && content instanceof android.text.Spanned rich
                && rich.getSpans(0, rich.length(), android.text.style.URLSpan.class).length != 0) {
            bubble.setLinkTextColor(colors.accentText());
            bubble.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        }
        bubble.setBackground(ui.shape(sent ? colors.rail() : colors.surface(), sent ? colors.rail() : colors.edge(), COMPOSER_RADIUS));
        bubble.setPadding(ui.dp(SPACING_MEDIUM), ui.dp(9), ui.dp(SPACING_MEDIUM), ui.dp(9));
        int screenWidth = getResources().getConfiguration().screenWidthDp;
        int limit = sent ? Math.min(510, screenWidth * 3 / 4) : Math.min(580, screenWidth - 64);
        bubble.setMaxWidth(ui.dp(Math.max(120, limit)));
        bubble.setTextIsSelectable(true);
        row.addView(bubble, new LinearLayout.LayoutParams(-2, -2));
        ui.add(body, row, spacing);
    }

    private View intakeComposer() {
        var outer = ui.column();
        outer.setPadding(ui.dp(SPACING_LARGE), ui.dp(4), ui.dp(SPACING_LARGE), ui.dp(SPACING_SMALL));
        var card = ui.panel(ui.colors.surface());
        card.setBackground(ui.fieldSurface(ui.colors.surface(), COMPOSER_RADIUS));
        card.setAddStatesFromChildren(true);
        card.setPadding(ui.dp(SPACING_SMALL), ui.dp(SPACING_SMALL), ui.dp(SPACING_SMALL), ui.dp(4));
        var input = field("输入你想汇入或处理的内容", intakeDraft, 2);
        intakeEditor = input;
        input.setContentDescription("汇入要求");
        input.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        input.setPaddingRelative(ui.dp(6), ui.dp(4), ui.dp(6), ui.dp(5));
        input.setMinimumHeight(ui.dp(48));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1000)});
        input.setMinLines(1);
        input.setMaxLines(4);
        input.setSelection(input.length());
        boolean busy = intakeRequest != null || intakeCampus != null || applyingIntakePreview;
        input.setEnabled(!busy);
        ui.add(card, input, 0);

        boolean configured = !model.configuration().url().isEmpty();
        var controls = ui.row();
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.addView(moreButton("更多汇入操作", this::intakeOptions));
        if (!configured) intakeUseModel = false;
        var send = ui.button(busy ? "处理中…" : intakeUseModel ? "发送" : "处理", true,
                () -> submitIntake(input, intakeUseModel));
        var useModel = check("启用 Agent", intakeUseModel);
        useModel.setButtonDrawable(null);
        useModel.setGravity(Gravity.CENTER);
        useModel.setPadding(ui.dp(SPACING_MEDIUM), 0, ui.dp(SPACING_MEDIUM), 0);
        var states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_checked}, ui.touchSurface(ui.colors.accent(), ui.colors.accent(), COMPOSER_RADIUS));
        states.addState(new int[0], ui.touchSurface(ui.colors.rail(), ui.colors.rail(), COMPOSER_RADIUS));
        useModel.setBackground(states);
        useModel.setTextColor(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{ui.colors.onAccent(), ui.colors.body()}));
        useModel.setEnabled(!busy);
        useModel.setOnCheckedChangeListener((button, checked) -> {
            if (checked && !configured) {
                useModel.setChecked(false);
                openIntakeModelSettings(true);
                return;
            }
            intakeUseModel = checked;
            send.setText(checked ? "发送" : "处理");
            refreshIntakeExamples();
        });
        ui.marginButton(controls, useModel);
        controls.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1));
        send.setMinimumWidth(ui.dp(56));
        ui.marginButton(controls, send);
        ui.add(card, controls, 3);
        ui.add(outer, card, 0);
        Runnable enabled = () -> {
            boolean ready = !busy && !input.getText().toString().isBlank();
            send.setEnabled(ready);
        };
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                if (intakeEditor != input) return;
                intakeDraft = text.toString();
                if (!fillingIntakeEditor) localIntakeDraft.edited(intakeDraft);
                if (intakePreview != null && !intakeDraft.equals(intakePreview.sourceText())) {
                    withdrawIntakePreview();
                }
                enabled.run();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        enabled.run();
        return centeredColumn(outer, ui.style.readingWidth(DETAIL_WIDTH));
    }

    private void fillIntake(String text) {
        var editor = intakeEditor;
        if (editor != null && editor.isEnabled()) {
            fillingIntakeEditor = true;
            try {
                editor.setText(text);
            } finally {
                fillingIntakeEditor = false;
            }
            editor.setSelection(editor.length());
            editor.requestFocus();
        }
    }

    private void intakeOptions(PopupMenu menu) {
        menu.getMenu().add("记忆").setOnMenuItemClickListener(item -> { instructionMemory(() -> render(true)); return true; });
        menu.getMenu().add("填入示例").setOnMenuItemClickListener(item -> { fillIntake(InstructionPlan.INTAKE_EXAMPLE); return true; });
        menu.getMenu().add("导入文字或链接").setOnMenuItemClickListener(item -> {
            hideIntakeKeyboard();
            importDialog("", "");
            return true;
        });
        menu.getMenu().add("手动规则").setOnMenuItemClickListener(item -> { hideIntakeKeyboard(); editRule(); return true; });
        menu.getMenu().add("配置模型").setOnMenuItemClickListener(item -> { configureIntakeModel(); return true; });
        var previous = preferences.recentlyDiscussed();
        var discussed = discussedItem(previous);
        if (discussed != null) menu.getMenu().add(AgendaItemQuery.resumeLabel(title(discussed))).setOnMenuItemClickListener(item -> {
            if (!previous.equals(preferences.recentlyDiscussed()) || discussedItem(previous) == null) toast(AgendaItemQuery.UNAVAILABLE);
            else composeInstruction(null, previous.ref(), intakeDraft.equals(InstructionPlan.INTAKE_EXAMPLE) ? "" : intakeDraft);
            return true;
        });
    }

    private void configureIntakeModel() {
        openIntakeModelSettings(false);
    }

    private void openIntakeModelSettings(boolean enableAfterSave) {
        hideIntakeKeyboard();
        showModelSettings(() -> {
            if (!intakePage()) return;
            if (!model.configuration().url().isEmpty()) {
                if (enableAfterSave) intakeUseModel = true;
                intakeMessage = "";
                intakeNeedsModel = false;
            }
            render(true);
        });
    }

    private void intakeReply(String message, List<IntakeAction> actions) {
        intakeFollowUp = null;
        if (intakeReplyExpected) intakeConversation.reply(message);
        else intakeMessage = message;
        intakeActions = List.copyOf(actions);
        if (intakePage()) {
            render(true);
            followIntakeEnd();
        }
    }

    private void followIntakeEnd() {
        var reading = scroll;
        if (reading != null) reading.post(() -> {
            if (scroll != reading || !intakePage() || reading.getChildCount() == 0) return;
            reading.scrollTo(0, reading.getChildAt(0).getHeight());
        });
    }

    /** Bring the preview heading and its first summary into view instead of landing at the buttons. */
    private void revealIntakePreview() {
        var card = intakePreviewCard;
        if (card == null) return;
        main.post(() -> {
            if (!intakePage() || card != intakePreviewCard || card.getParent() == null) return;
            if (scroll != null && scroll.getChildAt(0) == card.getParent()) scroll.scrollTo(0, Math.max(0, card.getTop() - ui.dp(8)));
        });
    }

    private void addIntakeSuggestion(LinearLayout body, IntakeFeedback.Suggestion suggestion) {
        var card = ui.panel(ui.colors.surface());
        ui.add(card, ui.text(suggestion.message(), 13, ui.colors.muted(), false), 0);
        var actions = ui.row();
        ui.weight(actions, ui.button(IntakeFeedback.REVIEW, false, () -> reviewIntakeFeedback(suggestion)));
        ui.marginButton(actions, ui.button(IntakeFeedback.KEEP, false, () -> {
            if (IntakeFeedback.keep(getFilesDir().toPath(), suggestion, System.currentTimeMillis())) card.setVisibility(View.GONE);
            else toast("无法保存这次选择，可重试。");
        }));
        ui.add(card, actions, 5);
        ui.add(body, card, 9);
    }

    private void clearIntakeDraft() {
        intakeDraft = "";
        localIntakeDraft.discard();
    }

    private void submitIntake(EditText input, boolean remote) {
        if (intakeRequest != null || intakeCampus != null || applyingIntakePreview) return;
        String phrase = input.getText().toString().strip();
        if (phrase.isEmpty() || phrase.length() > 1000 && PastedMessages.intakeBody(phrase) == null) {
            input.setError("请输入 1 至 1000 字的汇入要求。");
            return;
        }
        if (!actions.begin(INTAKE_ACTION)) return;
        boolean handedOff = false;
        try {
            hideIntakeKeyboard();
            intakeConversation.send(phrase);
            intakeFollowUp = null;
            intakeReplyExpected = true;
            clearIntakeDraft();
            intakeMessage = "";
            intakeNeedsModel = false;
            intakeActions = List.of();
            intakePreview = null;
            if (handleIntakeExample(phrase)) return;
            if (!remote) {
                var lecture = UcasLecturePortal.local(phrase);
                if (lecture != null) {
                    handedOff = true;
                    readCampusLectures(lecture, false, null);
                    return;
                }
            }
            if (!remote && CustomAppearance.requested(phrase)) {
                intakeReply("开启 Agent 后，可以在这里调整外观。", model.configuration().url().isEmpty()
                        ? List.of(new IntakeAction("配置模型", () -> openIntakeModelSettings(true))) : List.of());
                return;
            }
            if (openLocalIntakeAction(phrase, null, () -> {
                render(true);
                followIntakeEnd();
            })) return;
            try {
                var proposal = prepareInstruction(phrase, null, null, remote);
                if (!remote) {
                    var present = proposal.call();
                    render(true);
                    followIntakeEnd();
                    present.run();
                    return;
                }
                long request = ++intakeGeneration;
                handedOff = true;
                intakeRequest = executor.submit(() -> {
                    Runnable present = null;
                    Exception error = null;
                    try { present = proposal.call(); }
                    catch (Exception failure) { error = failure; }
                    var result = present;
                    var failure = error;
                    main.post(() -> {
                        actions.end(INTAKE_ACTION);
                        if (request != intakeGeneration || isFinishing() || isDestroyed() || !intakePage()) return;
                        intakeRequest = null;
                        if (failure != null) showIntakeError(failure);
                        else {
                            render(true);
                            followIntakeEnd();
                            result.run();
                        }
                    });
                });
                render(true);
                followIntakeEnd();
            } catch (Exception failure) {
                showIntakeError(failure);
            }
        } finally {
            if (!handedOff) actions.end(INTAKE_ACTION);
        }
    }

    private boolean handleIntakeExample(String phrase) {
        String pasted = PastedMessages.intakeBody(phrase);
        if (pasted != null) {
            if (pasted.equals(IntakeExamples.PASTE_PLACEHOLDER)) {
                intakeReply("把原文粘贴到输入框，再发送就能收录。", List.of());
                return true;
            }
            try {
                var prepared = PastedMessages.prepare(pasted, Intake.Source.IMPORT, "", null, System.currentTimeMillis(),
                        ZoneId.systemDefault(), preferences.rule(), preferences.homeworkPatterns(), store::importedOriginal);
                var results = store.captureImport(prepared);
                int captured = (int) results.stream().filter(InboxStore.Result::added).count();
                int skipped = (int) results.stream().filter(result -> result.id() < 0).count();
                intakeReply(prepared.receipt(captured, results.size() - captured - skipped, skipped),
                        List.of(new IntakeAction("查看事项", this::openItemsPage)));
            } catch (IllegalArgumentException invalid) { intakeReply(invalid.getMessage(), List.of()); }
            catch (android.database.sqlite.SQLiteException unavailable) { intakeReply("这段内容暂时无法保存，可以重试。", List.of()); }
            return true;
        }
        return false;
    }

    private void readCampusLectures(UcasLecturePortal.Request request, boolean interactive, IntakeAction followUp) {
        if (intakeCampus != null || !intakePage()) return;
        intakeActions = List.of();
        intakeCampus = new UcasLectureReader(this, main, interactive, request, (state, pages) -> {
            intakeCampus = null;
            actions.end(INTAKE_ACTION);
            if (!intakePage() || isFinishing() || isDestroyed()) return;
            if (state == UcasLectureReader.State.LOGIN) {
                campusReply("登录国科大选课系统后继续查询" + request.label() + "。", followUp,
                        new IntakeAction("登录国科大选课系统", () -> readCampusLectures(request, true, followUp)));
            } else if (state == UcasLectureReader.State.UNAVAILABLE) {
                campusReply("暂时没能读到国科大选课系统的讲座页面。", followUp,
                        new IntakeAction("重试", () -> readCampusLectures(request, false, followUp)),
                        new IntakeAction("登录国科大选课系统", () -> readCampusLectures(request, true, followUp)));
            } else if (!request.checkSchedule()) {
                campusReply(UcasLecturePortal.answer(pages, request, System.currentTimeMillis()), followUp);
            } else {
                var checked = UcasLecturePortal.compare(pages, request, System.currentTimeMillis());
                var reviewed = checked.result();
                if (!request.importItems() || reviewed.free().isEmpty()) {
                    var titles = reviewed.free().stream().limit(8).map(message -> message.candidate().title())
                            .collect(java.util.stream.Collectors.toList());
                    campusReply(checked.status() + (titles.isEmpty() ? "" : "\n" + String.join("\n", titles)), followUp);
                    return;
                }
                try {
                    var saved = store.captureImport(reviewed.toImport(request.humanities()));
                    long added = saved.stream().filter(InboxStore.Result::added).count();
                    campusReply("已新增 " + added + " 场讲座。待核对 " + reviewed.unverified() + " 场。", followUp,
                            new IntakeAction("查看事项", this::openItemsPage));
                } catch (android.database.sqlite.SQLiteException failure) { campusReply("讲座暂时无法保存，可以重试。", followUp); }
            }
        });
        render(true);
        followIntakeEnd();
        intakeCampus.start();
    }

    private void campusReply(String message, IntakeAction followUp, IntakeAction... actions) {
        var buttons = new ArrayList<>(List.of(actions));
        if (followUp != null) buttons.add(followUp);
        intakeReply(message, buttons);
    }

    private boolean restoreDefaultAppearance() {
        try { InterfaceStyle.DEFAULT.save(getFilesDir().toPath()); }
        catch (java.io.IOException unavailable) { return false; }
        getSharedPreferences("appearance", MODE_PRIVATE).edit().remove("lime").apply();
        ui = new Paper(this);
        return true;
    }

    private CustomAppearance currentAppearance() {
        var saved = InterfaceStyle.read(getFilesDir().toPath()).colors();
        return saved == null ? CustomAppearance.from(ui.colors) : saved;
    }

    private void editAppearance() {
        var form = dialogContent();
        var values = currentAppearance().values();
        var fields = new ArrayList<EditText>();
        for (int index = 0; index < values.size(); index++) {
            var color = field("#RRGGBB", values.get(index), 1);
            ui.formField(form, CustomAppearance.LABELS.get(index), color, index == 0 ? 0 : SPACING_MEDIUM);
            fields.add(color);
        }
        var status = ui.text("", CAPTION_SIZE, ui.colors.urgentText(), false);
        ui.add(form, status, SPACING_SMALL);
        var dialog = new AlertDialog.Builder(this).setTitle("自定义配色").setView(scrollDialog(form))
                .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            try {
                var colors = CustomAppearance.parse(fields.get(0).getText().toString(), fields.get(1).getText().toString(),
                        fields.get(2).getText().toString());
                InterfaceStyle.read(getFilesDir().toPath()).withColors(colors).save(getFilesDir().toPath());
                dialog.dismiss();
                ui = new Paper(this);
                render(true);
            } catch (IllegalArgumentException invalid) {
                status.setText(invalid.getMessage());
            } catch (java.io.IOException unavailable) {
                status.setText("暂时无法保存配色。");
            }
        });
    }

    private void previewAppearance(InterfaceStyle.Change change) {
        if (!change.changed()) {
            intakeReply("外观和当前设置相同。", List.of());
            return;
        }
        try {
            InterfaceStyle.ensureReadable(change.after().palette(Paper.basePalette(this)));
        } catch (IllegalArgumentException unreadable) {
            intakeReply(unreadable.getMessage(), List.of());
            return;
        }
        long request = intakeGeneration;
        intakeReply(change.preview(), List.of(new IntakeAction("预览并应用外观", () -> {
            if (request != intakeGeneration || !intakePage()) return;
            var form = dialogContent();
            var sample = new AppearancePreview(this, change.after(), Paper.basePalette(this));
            form.addView(sample, new LinearLayout.LayoutParams(-1, ui.dp(148)));
            var dialog = new AlertDialog.Builder(this).setTitle("外观预览").setView(form)
                    .setNegativeButton("取消", null).setPositiveButton("应用外观", (window, which) -> {
                        if (request != intakeGeneration || !intakePage()) return;
                        var path = getFilesDir().toPath();
                        try {
                            if (!InterfaceStyle.read(path).equals(change.before())) {
                                intakeReply("外观设置已变化。重新发送这条要求即可生成新预览。", List.of());
                                return;
                            }
                            change.after().save(path);
                            ui = new Paper(this);
                            intakeReply("外观已更新。", List.of());
                        } catch (java.io.IOException unavailable) {
                            toast("暂时无法保存外观，可以重试。");
                        }
                    }).show();
            ui.styleSettingsDialog(dialog);
        })));
    }

    private void showIntakeError(Exception failure) {
        String message = instructionError(failure);
        intakeNeedsModel = failure instanceof ModelConnection.Failure || failure instanceof ModelConnection.SetupRequired;
        intakeReply(message == null ? "无法理解这次要求，请核对后再试。" : message,
                List.of(new IntakeAction("重新编辑", () -> fillIntake(intakeConversation.latestMessage()))));
    }

    private void composeInstruction(DeadlineEdit.Target target) { composeInstruction(target, null); }

    private void composeInstruction(DeadlineEdit.Target target, AgendaSelection.Ref scope) { composeInstruction(target, scope, null); }

    private void composeInstruction(DeadlineEdit.Target target, AgendaSelection.Ref scope, String initial) {
        composeInstruction(target, scope, initial, null);
    }

    private void composeInstruction(DeadlineEdit.Target target, AgendaSelection.Ref scope, String initial, String setupMessage) {
        if (target == null && scope == null && openedId < 0 && recoveredView == null) {
            openIntakePage(initial == null ? "" : initial, setupMessage);
            return;
        }
        var item = scope == null ? null : store.rememberedEntry(scope);
        if (scope != null && item == null) { toast(AgendaItemQuery.UNAVAILABLE); return; }
        LinearLayout content = dialogContent();
        if (target != null) ui.add(content, ui.text(target.title(), 15, ui.colors.ink(), true), 0);
        else if (item != null) ui.add(content, ui.text(title(item), 15, ui.colors.ink(), true), 0);
        String hintText = scope != null ? AgendaItemQuery.CONTINUE_HINT : target == null ? "写下你的汇入要求" : DeadlineEdit.HINT;
        String draftText = initial == null ? target == null && scope == null ? InstructionPlan.INTAKE_EXAMPLE : "" : initial;
        EditText input = field(hintText, draftText, 3);
        input.setSelection(input.length());
        int limit = target == null ? 1000 : 200;
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        ui.add(content, input, 0);
        boolean modelConfigured = !model.configuration().url().isEmpty();
        String title = scope != null ? AgendaItemQuery.CONTINUE_TITLE : target == null ? "汇入" : "汇入 · 校正截止时间";
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(title).setView(content)
                .setNegativeButton("取消", null).setPositiveButton(modelConfigured ? "继续" : "本地处理", null);
        if (modelConfigured) builder.setNeutralButton("本地处理", null);
        AlertDialog dialog = builder.create();
        boolean offerSetup = !modelConfigured && setupMessage != null;
        var connectionMessage = ui.text(offerSetup ? setupMessage : "", 13, ui.colors.accentText(), false);
        connectionMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var modelSettings = ui.button("配置模型", false, () -> {
            String saved = input.getText().toString();
            String setup = modelConfigured ? null : connectionMessage.getText().toString();
            dialog.dismiss();
            showModelSettings(() -> composeInstruction(target, scope, saved, setup));
        });
        connectionMessage.setVisibility(offerSetup ? View.VISIBLE : View.GONE);
        modelSettings.setVisibility(offerSetup ? View.VISIBLE : View.GONE);
        ui.add(content, connectionMessage, 5);
        ui.add(content, modelSettings, 4);
        if (!modelConfigured) input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                connectionMessage.setVisibility(View.GONE);
                modelSettings.setVisibility(View.GONE);
            }
            @Override public void afterTextChanged(android.text.Editable text) {}
        });
        if (target == null && scope == null) {
            var options = ui.row();
            var previous = preferences.recentlyDiscussed();
            var discussed = discussedItem(previous);
            String idleHint = draftText.equals(InstructionPlan.INTAKE_EXAMPLE) ? InstructionPlan.APPROVAL_EXAMPLE
                    : !modelConfigured ? "可查本周作业，也可说「汇入钉钉的审批通知」。" :
                    "可直接说「汇入钉钉的审批通知」。复杂范围由模型协助理解。";
            var hint = ui.text(discussed != null ? AgendaItemQuery.DISCUSSION_HINT : openedItem() != null ? AgendaItemQuery.HINT : idleHint,
                    12, ui.colors.muted(), false);
            var resume = discussed == null ? null : ui.button(AgendaItemQuery.resumeLabel(title(discussed)), false, view -> {
                if (!previous.equals(preferences.recentlyDiscussed()) || discussedItem(previous) == null) {
                    view.setVisibility(View.GONE);
                    toast(AgendaItemQuery.UNAVAILABLE);
                    return;
                }
                String draft = input.getText().toString();
                dialog.dismiss();
                composeInstruction(null, previous.ref(), draft.equals(InstructionPlan.INTAKE_EXAMPLE) ? "" : draft);
            });
            ui.marginButton(options, ui.button("记忆", false, () -> instructionMemory(() -> {
                if (resume != null) resume.setVisibility(View.GONE);
                hint.setText(idleHint);
            })));
            if (resume != null) {
                resume.setSingleLine(true);
                resume.setEllipsize(TextUtils.TruncateAt.END);
                resume.setContentDescription(AgendaItemQuery.RESUME + " · " + title(discussed));
                resume.setTooltipText(title(discussed));
                var params = new LinearLayout.LayoutParams(0, -2, 1);
                params.leftMargin = ui.dp(8);
                options.addView(resume, params);
            }
            ui.add(content, options, 5);
            ui.add(content, hint, 6);
            if (InstructionPlan.readyForSuggestions(draftText)) {
                var feedback = IntakeFeedback.suggestion(getFilesDir().toPath(), preferences.rule(), preferences.appNotices(), System.currentTimeMillis());
                if (feedback != null) {
                    var detail = ui.text(feedback.message(), 13, ui.colors.muted(), false);
                    var choices = ui.row();
                    choices.addView(ui.button(IntakeFeedback.REVIEW, false, () -> {
                        dialog.dismiss();
                        reviewIntakeFeedback(feedback);
                    }));
                    ui.marginButton(choices, ui.button(IntakeFeedback.KEEP, false, () -> {
                        if (!IntakeFeedback.keep(getFilesDir().toPath(), feedback, System.currentTimeMillis())) {
                            toast("无法保存这次选择，可重试。");
                            return;
                        }
                        detail.setVisibility(View.GONE);
                        choices.setVisibility(View.GONE);
                    }));
                    ui.add(content, detail, 7);
                    ui.add(content, choices, 5);
                }
            }
        }
        if (dialog.getWindow() != null) dialog.getWindow().setWindowAnimations(R.style.IntakeDialogMotion);
        dialog.show();
        int localButton = modelConfigured ? AlertDialog.BUTTON_NEUTRAL : AlertDialog.BUTTON_POSITIVE;
        dialog.getButton(localButton).setOnClickListener(view -> {
            try {
                String phrase = input.getText().toString();
                if (target == null && openLocalIntakeAction(phrase, scope, dialog::dismiss)) return;
                var present = prepareInstruction(phrase, target, scope, false).call();
                dialog.dismiss();
                present.run();
            } catch (Exception error) {
                if (!modelConfigured && error instanceof ModelConnection.SetupRequired) {
                    input.setError(null);
                    connectionMessage.setText(error.getMessage());
                    connectionMessage.setVisibility(View.VISIBLE);
                    modelSettings.setVisibility(View.VISIBLE);
                } else input.setError(instructionError(error));
            }
        });
        if (modelConfigured) {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String instruction = input.getText().toString().trim();
                if (instruction.isEmpty() || instruction.length() > limit) {
                    input.setError("请输入 1 至 " + limit + " 字的要求。");
                    return;
                }
                if (target == null && openLocalIntakeAction(instruction, scope, dialog::dismiss)) return;
                java.util.concurrent.Callable<Runnable> proposal;
                try {
                    proposal = prepareInstruction(instruction, target, scope, true);
                } catch (IllegalArgumentException error) {
                    input.setError(error.getMessage());
                    return;
                }
                Button remote = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                Button local = dialog.getButton(localButton);
                remote.setEnabled(false);
                local.setEnabled(false);
                remote.setText("正在理解");
                connectionMessage.setVisibility(View.GONE);
                modelSettings.setVisibility(View.GONE);
                executor.execute(() -> {
                    try {
                        var present = proposal.call();
                        runOnUiThread(() -> {
                            if (isDestroyed() || !dialog.isShowing()) return;
                            dialog.dismiss();
                            present.run();
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> {
                            if (isDestroyed() || !dialog.isShowing()) return;
                            remote.setEnabled(true);
                            local.setEnabled(true);
                            remote.setText("继续");
                            if (error instanceof ModelConnection.Failure) {
                                connectionMessage.setText(error.getMessage());
                                connectionMessage.setVisibility(View.VISIBLE);
                                modelSettings.setVisibility(View.VISIBLE);
                            } else input.setError(instructionError(error));
                        });
                    }
                });
            });
        }
    }

    private static String instructionError(Exception error) {
        return error instanceof IllegalStateException || error instanceof IllegalArgumentException || error instanceof ModelConnection.Failure
                ? error.getMessage() : "无法理解这次要求，请核对后再试。";
    }

    private java.util.concurrent.Callable<Runnable> applicationInstruction(String phrase, boolean remote) {
        var requests = AppNotice.requests(phrase);
        boolean flexible = ApplicationIntake.mayRoute(phrase);
        if (requests.stream().allMatch(AppNotice.Request::dedicated) && !flexible) return null;
        var connectorInput = flexible ? ApplicationIntake.input(phrase, List.of()) : null;
        if (connectorInput != null) {
            var local = connectorInput.local();
            if (!local.isEmpty()) {
                var snapshot = preferences.ruleSnapshot();
                return () -> {
                    var combined = AppNotice.localCombined(local, snapshot, List.of());
                    return () -> presentApplicationDraft(combined);
                };
            }
        }
        var catalog = InstalledNotificationApps.catalog(this);
        var bindings = preferences.appNotices();
        if (flexible) {
            var names = new ArrayList<String>();
            for (var app : catalog) { names.add(app.label()); names.add(app.packageName()); }
            var input = ApplicationIntake.input(phrase, names);
            if (input != null && input.needsRouting(requests)) {
                var snapshot = preferences.ruleSnapshot();
                var local = input.local();
                if (!local.isEmpty()) {
                    var drafts = applicationDrafts(local, catalog, bindings);
                    return () -> {
                        var combined = AppNotice.localCombined(local, snapshot, drafts);
                        return () -> presentApplicationDraft(combined);
                    };
                }
                if (!remote) throw new IllegalArgumentException(ApplicationIntake.LOCAL_HELP);
                var previous = preferences.recentAgenda();
                return () -> {
                    var routed = model.applicationIntake(input);
                    if (routed.isEmpty()) {
                        var fallback = model.instructionPlan(phrase, snapshot, previous);
                        return () -> presentPlan(fallback);
                    }
                    var drafts = applicationDrafts(routed, catalog, bindings);
                    var combined = AppNotice.combined(routed, drafts, snapshot, (instruction, planning) -> model.instructionPlan(instruction, planning, null),
                            draft -> model.appNoticeScope(draft.requirement(), draft.currentScope(), snapshot.memory()));
                    return () -> presentApplicationDraft(combined);
                };
            }
        }
        var drafts = applicationDrafts(requests, catalog, bindings);
        if (drafts.isEmpty()) return null;
        var snapshot = preferences.ruleSnapshot();
        return () -> {
            var combined = AppNotice.combined(requests, drafts, snapshot, remote ? (instruction, planning) -> model.instructionPlan(instruction, planning, null) : null,
                    remote ? draft -> model.appNoticeScope(draft.requirement(), draft.currentScope(), snapshot.memory()) : null);
            return () -> presentApplicationDraft(combined);
        };
    }

    private List<AppNotice.Draft> applicationDrafts(List<AppNotice.Request> requests, List<InstalledNotificationApps.App> catalog,
                                                     Map<String, AppNotice.Binding> bindings) {
        var applicationRequests = requests.stream().filter(request -> !request.dedicated()).collect(java.util.stream.Collectors.toList());
        var matches = new ArrayList<List<InstalledNotificationApps.App>>();
        for (var request : applicationRequests) matches.add(InstalledNotificationApps.matching(catalog, request.name()));
        if (applicationRequests.stream().noneMatch(AppNotice.Request::explicit) && matches.stream().allMatch(List::isEmpty)) return List.of();
        var drafts = new ArrayList<AppNotice.Draft>();
        var identities = new java.util.HashSet<String>();
        for (int index = 0; index < applicationRequests.size(); index++) {
            var request = applicationRequests.get(index);
            var apps = matches.get(index);
            if (apps.isEmpty()) throw new IllegalArgumentException("找不到已安装的应用「" + request.name() + "」。");
            if (apps.size() > 1) throw new IllegalArgumentException("「" + request.name() + "」有同名应用，请用包名指定。" + apps.stream()
                    .map(InstalledNotificationApps.App::packageName).collect(java.util.stream.Collectors.joining("、")));
            var app = apps.get(0);
            if (!identities.add(app.packageName())) throw new IllegalArgumentException("请把「" + app.label() + "」的条件写在同一段。");
            drafts.add(new AppNotice.Draft(app.packageName(), app.label(), request.filters(), bindings.get(app.packageName())));
        }
        return drafts;
    }

    private void presentApplicationDraft(AppNotice.Combined draft) {
        if (draft.plan() == null) confirmApplicationNotices(draft.apps());
        else confirmPlan(draft.plan(), null, draft.apps());
    }

    private void confirmApplicationNotices(List<AppNotice.Change> changes) {
        String title = changes.size() == 1 ? "汇入「" + changes.get(0).after().label() + "」通知" : "汇入应用通知";
        var rule = preferences.rule();
        var feeds = preferences.webFeeds();
        var examples = new IntakeExamples(rule, feeds, rule, feeds, changes);
        intakeReview(title, AppNotice.previewSummary(changes), examples)
                .setNegativeButton("取消", null).setPositiveButton("开始汇入", (dialog, which) -> {
                    try {
                        if (!preferences.changeAppNotices(changes)) { toast("应用范围已变化，请重新核对。"); return; }
                        Reminders.schedule(this);
                        enableCapture();
                    } catch (Exception unavailable) { toast(instructionError(unavailable)); }
                }).show();
    }

    private void reviewIntakeFeedback(IntakeFeedback.Suggestion feedback) {
        if (feedback.application()) {
            var change = feedback.applicationChange(preferences.appNotices(), preferences.rule());
            if (change != null) { confirmApplicationNotices(List.of(change)); return; }
        } else {
            var plan = feedback.groupPlan(preferences.ruleSnapshot());
            if (plan != null) { confirmPlan(plan); return; }
        }
        toast("汇入范围已变化，请重新核对。");
    }

    private AlertDialog.Builder intakeReview(String title, String summary, IntakeExamples examples) {
        var dialog = new AlertDialog.Builder(this).setTitle(title);
        if (examples == null || !examples.available()) return dialog.setMessage(summary);
        var content = dialogContent();
        addIntakeRules(content, List.of(summary), examples);
        addIntakeSamples(content, examples);
        return dialog.setView(scrollDialog(content));
    }

    private void addIntakeRules(LinearLayout content, List<String> sections, IntakeExamples examples) {
        var changes = examples == null ? List.<IntakeExamples.Change>of() : examples.chatChanges();
        for (var change : changes) {
            ui.line(content, SPACING_MEDIUM);
            ui.add(content, ui.text(change.source(), SECTION_SIZE, ui.colors.ink(), true), SPACING_SMALL);
            ui.add(content, ui.text("目前 · " + change.before(), CAPTION_SIZE, ui.colors.muted(), false), 3);
            ui.add(content, ui.text("应用后 · " + change.after(), SECTION_SIZE, ui.colors.ink(), true), 3);
        }
        for (String section : sections) if (!section.isBlank()) {
            ui.add(content, ui.text(section, SECTION_SIZE, ui.colors.ink(), false), SPACING_SMALL);
        }
    }

    private void addIntakeSamples(LinearLayout content, IntakeExamples examples) {
        if (examples == null || !examples.available()) return;
        if (!store.hasIntakeOriginals(IntakeExamples.since(System.currentTimeMillis(), ZoneId.systemDefault()))) return;
        var card = ui.panel(ui.colors.surface());
        ui.add(card, ui.text("近期原文样例", 15, ui.colors.ink(), true), 0);
        var sample = ui.column();
        sample.setVisibility(View.GONE);
        var toggle = ui.button(IntakeExamples.SHOW, false, (View.OnClickListener) null);
        ui.add(card, toggle, 7);
        ui.add(card, sample, 6);
        ui.add(content, card, 10);
        toggle.setOnClickListener(view -> {
            boolean show = sample.getVisibility() != View.VISIBLE;
            if (show && sample.getChildCount() == 0) {
                long now = System.currentTimeMillis();
                var zone = ZoneId.systemDefault();
                var checked = examples.inspectRows(store.intakeOriginals(IntakeExamples.since(now, zone), examples.appIdentities()),
                        preferences.homeworkPatterns(), now, zone);
                renderIntakeSamples(sample, checked.rows());
            }
            sample.setVisibility(show ? View.VISIBLE : View.GONE);
            toggle.setText(show ? IntakeExamples.HIDE : IntakeExamples.SHOW);
        });
    }

    private void renderIntakeSamples(LinearLayout parent, List<IntakeExamples.Example> rows) {
        if (rows.isEmpty()) {
            ui.add(parent, ui.text("暂无可核对的近期原文。", 12, ui.colors.muted(), false), 0);
            return;
        }
        var results = ui.column();
        var filters = ui.row();
        long included = rows.stream().filter(IntakeExamples.Example::included).count();
        Button all = ui.button("全部 " + rows.size(), false, (View.OnClickListener) null);
        Button matched = ui.button("将汇入 " + included, false, (View.OnClickListener) null);
        Button skipped = ui.button("会跳过 " + (rows.size() - included), false, (View.OnClickListener) null);
        Button[] choices = {all, matched, skipped};
        for (int index = 0; index < choices.length; index++) {
            int filter = index;
            var choice = choices[index];
            ui.weight(filters, choice);
            choice.setOnClickListener(view -> {
                for (var button : choices) {
                    boolean selected = button == choice;
                    button.setSelected(selected);
                    button.setTextColor(selected ? ui.colors.accentText() : ui.colors.muted());
                    button.setBackground(ui.touchSurface(selected ? ui.colors.selected() : ui.colors.surface(), 8));
                }
                showIntakeSampleRows(results, rows, filter);
            });
        }
        ui.add(parent, filters, 4);
        ui.add(parent, results, 0);
        all.performClick();
    }

    private void showIntakeSampleRows(LinearLayout parent, List<IntakeExamples.Example> rows, int filter) {
        parent.removeAllViews();
        for (var item : rows) {
            if (filter != 0 && item.included() != (filter == 1)) continue;
            var card = ui.panel(item.included() ? ui.colors.surface() : ui.colors.paper());
            ui.add(card, ui.text(item.source(), 12, ui.colors.ink(), true), 0);
            ui.add(card, ui.text(item.excerpt(), 13, ui.colors.ink(), false), 3);
            ui.add(card, ui.text(item.outcome(), 12, item.included() ? ui.colors.accentText() : ui.colors.muted(), false), 4);
            ui.add(parent, card, 5);
        }
        if (parent.getChildCount() == 0) ui.add(parent, ui.text("此分类暂无样例。", 12, ui.colors.muted(), false), 0);
    }

    private void applicationNoticeSettings(LinearLayout body) {
        var bindings = preferences.appNotices().values();
        if (bindings.isEmpty()) return;
        ui.line(body, SPACING_MEDIUM);
        ui.add(body, settingsHeading("应用通知", BODY_SIZE), SPACING_MEDIUM);
        for (var binding : bindings.stream().sorted(java.util.Comparator.comparing(AppNotice.Binding::label))
                .collect(java.util.stream.Collectors.toList())) {
            ui.add(body, settingsHeading(binding.label(), SECTION_SIZE), SPACING_SMALL);
            ui.add(body, ui.text(binding.scope().summary(), CAPTION_SIZE, ui.colors.muted(), false), 3);
            var controls = ui.actionRow();
            if (preferences.appNoticeMissingBody(binding.identity())) {
                ui.add(body, ui.text(APP_BODY_MISSING, CAPTION_SIZE, ui.colors.muted(), false), 3);
                controls.addView(ui.button("导入原文", false, () -> importDialog("", binding.label())));
            }
            controls.addView(ui.quietButton("停止汇入「" + binding.label() + "」", () -> {
                var confirmation = new AlertDialog.Builder(this)
                    .setTitle("停止汇入「" + binding.label() + "」").setNegativeButton("取消", null)
                    .setPositiveButton("停止汇入", (dialog, which) -> {
                        try {
                            if (!preferences.changeAppNotice(binding, null)) toast("应用范围已变化，请重新核对。");
                            else Reminders.schedule(this);
                            render(true);
                        } catch (Exception unavailable) { toast(instructionError(unavailable)); }
                    }).show();
                ui.styleSettingsDialog(confirmation);
            }));
            ui.add(body, controls, 3);
        }
    }

    private boolean openLocalIntakeAction(String text, AgendaSelection.Ref scope, Runnable beforeOpen) {
        if (ModelUsage.requestsReport(text)) {
            beforeOpen.run();
            showModelUsage();
            return true;
        }
        if (scope != null) return false;
        var course = IntakeConnections.courseAddition(text);
        if (course == IntakeConnections.Course.NONE) return false;
        beforeOpen.run();
        addCourseHomework(course);
        return true;
    }

    private java.util.concurrent.Callable<Runnable> prepareInstruction(String text, DeadlineEdit.Target target,
                                                                       AgendaSelection.Ref scope, boolean remote) {
        if (target == null && AgendaSelection.returnRequest(text)) return () -> this::returnToAgenda;
        if (target == null) {
            var question = DuplicateQuestion.read(text, scope != null);
            if (question != null) return () -> () -> reviewDuplicates(question, scope);
            if (remote && DuplicateQuestion.mightAskModel(text, scope != null)) return () -> {
                var request = model.duplicateQuestion(text, scope != null);
                return () -> reviewDuplicates(request, scope);
            };
        }
        if (target == null && scope == null) {
            var snapshot = preferences.ruleSnapshot();
            var learning = AppDeadlineRequest.read(text, snapshot.applications());
            if (learning != null) return () -> {
                learning.requireNewRule(snapshot.items());
                var suggestion = store.suggestApplicationDeadline(learning, System.currentTimeMillis());
                if (suggestion == null) throw new IllegalArgumentException(AppDeadlineRequest.NOT_ENOUGH_EVIDENCE);
                var plan = learning.plan(snapshot, suggestion, text);
                return () -> previewApplicationDeadline(learning, suggestion, plan);
            };
            if (InstructionPlan.applicationItemRule(text, snapshot)) return () -> {
                var plan = remote ? model.instructionPlan(text, snapshot, null) : InstructionPlan.local(text, snapshot);
                return () -> presentPlan(plan);
            };
            var appDraft = applicationInstruction(text, remote);
            if (appDraft != null) return appDraft;
            String savedName = SavedAgendaQuery.saveName(text);
            if (savedName != null) {
                var recent = preferences.agendaSelection();
                if (recent == null || recent.template() == null) throw new IllegalArgumentException(SavedAgendaQuery.MISSING);
                return () -> () -> saveAgendaQuery(recent.template(), savedName);
            }
            if (SavedAgendaQuery.opensList(text)) return () -> this::showSavedQueries;
            var applications = preferences.appNoticeNames();
            var narrowed = AppAgenda.followUp(text, applications, preferences.appQueryLinks(), preferences.recentAgenda());
            if (narrowed != null) return () -> () -> showAgenda(InstructionPlan.queryOnly(snapshot, narrowed, text));
            var application = AppAgenda.read(text, snapshot, applications);
            if (application != null) return () -> {
                AgendaQuery query;
                try { query = application.local(); }
                catch (IllegalArgumentException specific) {
                    if (!remote) throw specific;
                    query = model.applicationQuery(application, LocalDate.now(), snapshot.memory());
                }
                var plan = InstructionPlan.queryOnly(snapshot, query, text);
                return () -> showAgenda(plan);
            };
            var defaultEdit = AgendaDefaults.readEdit(text);
            if (defaultEdit != null) return () -> {
                var plan = AgendaDefaults.propose(defaultEdit, snapshot, query -> remote
                        ? model.instructionPlan(query, snapshot, null) : InstructionPlan.local(query, snapshot));
                return () -> presentPlan(plan);
            };
            var defaultQuery = AgendaDefaults.lookup(text, snapshot.memory());
            if (defaultQuery != null) return () -> () -> showAgenda(InstructionPlan.queryOnly(snapshot, defaultQuery, text));
            var focus = AgendaUpdate.focusRequest(text, snapshot.memory());
            if (focus != null) return () -> () -> followUpdates(focus.query(), false);
            var edit = SavedQueryEdit.read(text, snapshot.memory());
            if (edit != null) return () -> {
                var updated = edit.propose(query -> remote ? model.instructionPlan(query, snapshot, null) : InstructionPlan.local(query, snapshot));
                return () -> previewSavedQuery(edit.previous(), updated);
            };
            if (InstructionMemory.readsNotes(text)) return () -> () -> instructionMemory(() -> {});
            var note = InstructionMemory.noteEdit(text);
            if (note != null && (!remote || !note.forget() || preferences.ruleSnapshot().memory().notes().contains(note.note()))) {
                return () -> () -> editInstructionMemory(note);
            }
        }
        var probe = target == null && scope == null ? IntakeProbe.read(text) : null;
        if (probe != null) return () -> () -> startIntakeProbe(probe);
        var addressPlan = target == null && scope == null ? InstructionPlan.addressFollowUp(text, preferences.ruleSnapshot()) : null;
        if (addressPlan != null) return () -> () -> presentPlan(addressPlan);
        var named = target == null && scope == null
                ? SourceCoverage.named(text, preferences.appNoticeNames(), preferences.webFeeds(), preferences.rule()) : null;
        if (named != null) return () -> () -> showNamedSourceCoverage(named);
        var coverage = target == null && scope == null ? SourceCoverage.read(text) : null;
        if (coverage != null) return () -> () -> showSourceCoverage(coverage);
        long now = System.currentTimeMillis();
        var zone = ZoneId.systemDefault();
        String resumedText = target == null && scope == null ? AgendaItemQuery.discussionQuestion(text) : null;
        var discussion = preferences.discussion();
        if (resumedText != null) {
            if (discussion == null || discussedItem(discussion.item()) == null) {
                throw new IllegalArgumentException(AgendaItemQuery.DISCUSSION_MISSING);
            }
            var ref = discussion.item().ref();
            var more = AgendaItemQuery.followUp(resumedText, discussion.fields());
            if (more != null) return () -> () -> showItemAnswer(more, ref);
            if (!remote) throw new IllegalArgumentException(AgendaItemQuery.CONTINUE_HELP);
            return () -> {
                var read = model.itemQuestion(resumedText, discussion.fields());
                return () -> showItemAnswer(read, ref);
            };
        }
        var previousFields = discussion == null || !discussion.item().recent(now)
                ? List.<AgendaItemQuery.Field>of() : discussion.fieldsFor(scope);
        var more = scope == null ? null : AgendaItemQuery.followUp(text, previousFields);
        if (more != null) {
            if (store.rememberedEntry(scope) == null) throw new IllegalArgumentException(AgendaItemQuery.UNAVAILABLE);
            return () -> () -> showItemAnswer(more, scope);
        }
        var question = target == null ? AgendaItemQuery.read(text) : null;
        if (question != null) {
            var items = store.questionTargets(question, preferences, now);
            return () -> () -> presentItemQuery(question, items);
        }
        if (target == null && scope == null) {
            var submission = SubmissionQuestion.read(text);
            if (submission != null || remote && SubmissionQuestion.mightAskModel(text)) return () -> {
                var request = submission == null ? model.submissionQuestion(text) : submission;
                if (request == null) throw new IllegalArgumentException(SubmissionQuestion.ASK_NAME);
                var matches = store.submissionMatches(request, System.currentTimeMillis());
                return () -> showSubmissionAnswers(matches);
            };
        }
        var action = target == null ? AgendaItemAction.read(text, scope != null) : null;
        if (action != null) {
            var items = store.itemTargets(action, scope, preferences, now);
            return () -> {
                var edit = remote ? model.itemAction(action) : action.local();
                return () -> presentItemAction(items, edit);
            };
        }
        var followUp = target == null ? DeadlineFollowUp.read(text, scope != null) : null;
        var targets = target != null ? DeadlineFollowUp.bound(target) : followUp == null ? null
                : store.deadlineTargets(followUp, scope, preferences, now);
        if (targets != null) {
            String phrase = followUp == null ? text : followUp.phrase();
            return () -> {
                var edit = remote ? model.deadline(phrase, now, zone) : DeadlineEdit.local(phrase, now, zone);
                return () -> presentDeadline(targets, edit);
            };
        }
        if (scope != null) {
            if (!remote) throw new IllegalArgumentException(AgendaItemQuery.CONTINUE_HELP);
            if (store.rememberedEntry(scope) == null) throw new IllegalArgumentException(AgendaItemQuery.UNAVAILABLE);
            return () -> {
                var read = model.itemQuestion(text, previousFields);
                return () -> showItemAnswer(read, scope);
            };
        }
        var current = preferences.ruleSnapshot();
        var previous = preferences.recentAgenda();
        return () -> {
            var plan = remote ? model.instructionPlan(text, current, previous) : InstructionPlan.local(text, current, previous);
            return () -> presentPlan(plan);
        };
    }

    private void showNamedSourceCoverage(SourceCoverage.Named named) {
        showNamedSourceCoverage(named, null, false);
    }

    private void showNamedSourceCoverage(SourceCoverage.Named named, NotificationReplay.NamedRequest restored, boolean waitingForSettings) {
        showNamedSourceCoverage(named, restored, waitingForSettings, false);
    }

    private void showNamedSourceCoverage(SourceCoverage.Named named, NotificationReplay.NamedRequest restored,
                                         boolean waitingForSettings, boolean startCheck) {
        if (named.source() == Intake.Source.IMPORT) {
            showNamedWebCoverage(named);
            return;
        }
        var rule = preferences.rule();
        var apps = preferences.appNotices();
        var lines = new ArrayList<String>();
        boolean granted = listenerGranted();
        boolean connected = granted && preferences.capturing() && NotificationCapture.isConnected();
        String caption;
        Runnable action;
        boolean canRecheck = false;
        int connectionLine = -1;
        if (named.chat()) {
            var routes = SourceCoverage.namedChatRoutes(rule, named);
            lines.add(namedChatRange(routes, named));
            if (routes.isEmpty()) {
                caption = named.chatPlatform() ? "调整汇入范围" : "调整该群范围";
                action = () -> composeInstruction(null, null, "汇入 " + named.heading() + "的");
            } else {
                connectionLine = lines.size();
                lines.add(notificationCoverageState(true, granted, preferences.capturing(), NotificationCapture.isConnected()));
                canRecheck = true;
                caption = namedNotificationAction(named);
                action = null;
            }
        } else {
            var binding = apps.get(named.identity());
            lines.add(binding == null ? "当前未汇入该应用通知。" : binding.scope().summary());
            String name = named.identity().isEmpty() ? named.label() : named.identity();
            if (binding != null) {
                connectionLine = lines.size();
                lines.add(notificationCoverageState(true, granted, preferences.capturing(), NotificationCapture.isConnected()));
            }
            canRecheck = binding != null && (named.kind() == null || binding.scope().kinds().contains(named.kind()));
            caption = canRecheck ? namedNotificationAction(named) : binding == null ? "接入该应用通知" : "调整该应用范围";
            action = () -> composeInstruction(null, null, "汇入应用「" + name + "」的");
        }
        int retainedLine = lines.size();
        lines.add(retainedNotification(named));
        var feedback = named.chatPlatform() ? null : IntakeFeedback.suggestion(getFilesDir().toPath(), rule, apps, named, System.currentTimeMillis());
        if (feedback != null && (!canRecheck || connected)) {
            lines.add(feedback.message());
            if (!canRecheck) {
                caption = IntakeFeedback.REVIEW;
                action = () -> reviewIntakeFeedback(feedback);
            }
        }
        if (restored != null && !canRecheck) lines.add("这个来源的汇入范围已更新。");
        var body = dialogContent();
        var details = ui.text(String.join("\n", lines), 14, ui.colors.ink(), false);
        ui.add(body, details, 0);
        var builder = new AlertDialog.Builder(this).setTitle(named.heading() + " · " + SourceCoverage.HEADING).setView(scrollDialog(body))
                .setNegativeButton("关闭", null);
        if (!canRecheck) {
            var selected = action;
            builder.setPositiveButton(caption, (dialog, which) -> selected.run()).show();
            return;
        }
        if (feedback != null) builder.setNeutralButton(IntakeFeedback.REVIEW, (dialog, which) -> reviewIntakeFeedback(feedback));
        else if (named.chat() && !named.chatPlatform()) builder.setNeutralButton(IntakeProbe.ACTION, (dialog, which) ->
                editIntakeProbe(new IntakeProbe.Request(IntakeProbe.Source.valueOf(named.source().name()), named.identity(), ""), null));
        else if (!named.chat()) {
            var adjust = action;
            builder.setNeutralButton("调整范围", (dialog, which) -> adjust.run());
        }
        var dialog = builder.setPositiveButton(caption, null).show();
        var button = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        var importOriginal = named.chat() ? null : ui.button("导入原文", false, () -> {
            dialog.dismiss();
            importDialog("", named.label());
        });
        if (importOriginal != null) {
            importOriginal.setVisibility(preferences.appNoticeMissingBody(named.identity()) ? View.VISIBLE : View.GONE);
            ui.add(body, importOriginal, 5);
        }
        var result = ui.text("", 13, ui.colors.muted(), false);
        result.setVisibility(View.GONE);
        result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(body, result, 8);
        var recovered = recoveredButton(body);
        int connection = connectionLine;
        var check = new NamedNotificationCheck(named, (message, pending) -> {
            result.setVisibility(View.VISIBLE);
            result.setText(message);
            if (named.chat()) lines.set(0, namedChatRange(SourceCoverage.namedChatRoutes(preferences.rule(), named), named));
            else {
                var binding = preferences.appNotices().get(named.identity());
                lines.set(0, binding == null ? "当前未汇入该应用通知。" : binding.scope().summary());
            }
            lines.set(connection, notificationCoverageState(true, listenerGranted(), preferences.capturing(), NotificationCapture.isConnected()));
            lines.set(retainedLine, retainedNotification(named));
            details.setText(String.join("\n", lines));
            if (importOriginal != null) importOriginal.setVisibility(preferences.appNoticeMissingBody(named.identity()) ? View.VISIBLE : View.GONE);
            button.setEnabled(!pending);
            if (!pending) button.setText(namedNotificationAction(named));
        }, refs -> bindRecovered(recovered, dialog, refs));
        if (namedNotificationCheck != null) namedNotificationCheck.cancel();
        namedNotificationCheck = check;
        button.setOnClickListener(view -> check.start());
        dialog.setOnDismissListener(ignored -> {
            check.cancel();
            if (namedNotificationCheck == check) namedNotificationCheck = null;
        });
        if (restored != null) check.restore(restored, waitingForSettings);
        else if (startCheck) check.start();
    }

    private String namedChatRange(List<Intake.Rule> routes, SourceCoverage.Named named) {
        String range = SourceCoverage.namedChatRange(routes, named);
        if (!named.chatPlatform() && routes.stream().anyMatch(route -> !route.groups(named.source()).isEmpty())
                && NamedChatIdentities.ambiguous(this, named.source(), named.identity())) {
            return range + "\n同名群待核对，已暂停按群名汇入。";
        }
        return range;
    }

    private void showNamedWebCoverage(SourceCoverage.Named named) {
        showNamedWebCoverage(named, false);
    }

    private void showNamedWebCoverage(SourceCoverage.Named named, boolean startCheck) {
        String address = named.identity();
        var body = dialogContent();
        var details = ui.text("", 14, ui.colors.ink(), false);
        ui.add(body, details, 0);
        var result = ui.text("", 13, ui.colors.muted(), false);
        result.setVisibility(View.GONE);
        result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(body, result, 8);
        var recovered = recoveredButton(body);
        var dialog = new AlertDialog.Builder(this).setTitle(named.heading() + " · " + SourceCoverage.HEADING)
                .setView(scrollDialog(body)).setNegativeButton("关闭", null).setPositiveButton("检查来源", null).show();
        var run = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Runnable update = () -> {
            var rule = preferences.rule();
            boolean configured = preferences.webFeeds().contains(address);
            var coverage = configured ? WebFeedJob.checks(this).coverage(List.of(address), rule, Reminders::date).get(0).text()
                    : "当前未接入这个网页源。";
            details.setText(coverage + "\n" + SourceCoverage.retained(store.recentSourceOriginal(named), Reminders::date));
            run.setText(!configured || !rule.usesWeb(address) ? "管理网页源" : rule.calendarFeed(address) ? "检查该日历" : "检查该网页");
        };
        namedWebCoverageChanged = update;
        dialog.setOnDismissListener(ignored -> {
            if (namedWebCoverageChanged == update) namedWebCoverageChanged = null;
        });
        update.run();
        run.setOnClickListener(view -> {
            var rule = preferences.rule();
            if (!preferences.webFeeds().contains(address) || !rule.usesWeb(address)) {
                dialog.dismiss();
                manageFeeds();
                return;
            }
            run.setEnabled(false);
            bindRecovered(recovered, dialog, List.of());
            result.setVisibility(View.VISIBLE);
            result.setText("正在检查来源…");
            WebFeedJob.recheck(this, FeedRefresh.Target.from(rule, address)).thenAccept(report -> main.post(() -> {
                if (isDestroyed() || !dialog.isShowing()) return;
                update.run();
                String feedback = report.feedback();
                result.setText(feedback);
                result.setVisibility(feedback.isEmpty() ? View.GONE : View.VISIBLE);
                bindRecovered(recovered, dialog, report.refs());
                run.setEnabled(true);
            }));
        });
        if (startCheck && preferences.webFeeds().contains(address) && preferences.rule().usesWeb(address)) run.performClick();
    }

    private Button recoveredButton(LinearLayout body) {
        var button = ui.button(AgendaSelection.VIEW_RECOVERED, false, () -> {});
        button.setVisibility(View.GONE);
        ui.add(body, button, 8);
        return button;
    }

    private void bindRecovered(Button button, AlertDialog dialog, List<AgendaSelection.Ref> refs) {
        button.setVisibility(refs.isEmpty() ? View.GONE : View.VISIBLE);
        button.setOnClickListener(refs.isEmpty() ? null : view -> {
            if (showRecovered(refs)) dialog.dismiss();
            else {
                button.setVisibility(View.GONE);
                toast(AgendaSelection.RECOVERED_MISSING);
            }
        });
    }

    private String namedNotificationAction(SourceCoverage.Named named) {
        if (!listenerGranted()) return "授权后补查";
        if (!preferences.capturing()) return "开启采集并补查";
        if (!NotificationCapture.isConnected()) return "重新接入并补查";
        return named.chatPlatform() ? "补查" + named.heading() : named.chat() ? "补查该群通知" : "补查该应用通知";
    }

    private String retainedNotification(SourceCoverage.Named named) {
        if (named.chatPlatform()) return notificationSourceCoverage(named.source(), preferences.rule());
        String retained = SourceCoverage.retained(store.recentSourceOriginal(named), Reminders::date);
        return !named.chat() && preferences.appNoticeMissingBody(named.identity()) ? retained + "\n" + APP_BODY_MISSING : retained;
    }

    private final class NamedNotificationCheck {
        private final SourceCoverage.Named named;
        private final java.util.function.BiConsumer<String, Boolean> view;
        private final java.util.function.Consumer<List<AgendaSelection.Ref>> recovered;
        private final Runnable expired = () -> finish("这次补查已过期，可重新发起。");
        private final Runnable notConnected = () -> finish("暂未连上系统通知，可重试。");
        private volatile NotificationReplay.NamedRequest request;
        private boolean waitingForSettings;
        private boolean reading;
        private boolean waitingForListener;

        NamedNotificationCheck(SourceCoverage.Named named, java.util.function.BiConsumer<String, Boolean> view,
                               java.util.function.Consumer<List<AgendaSelection.Ref>> recovered) {
            this.named = named;
            this.view = view;
            this.recovered = recovered;
        }

        void start() {
            recovered.accept(List.of());
            var next = NotificationReplay.NamedRequest.begin(named, preferences.rule(), preferences.appNotices(), System.currentTimeMillis());
            if (next == null) { finish("这个来源的汇入范围已更新。"); return; }
            arm(next);
            if (listenerGranted()) {
                connect();
                return;
            }
            waitingForSettings = true;
            view.accept("授权后会自动补查当前来源。", true);
            if (!openCaptureSettings(NAMED_NOTIFICATION_PERMISSION)) {
                finish("请在系统设置中搜索「通知使用权」。");
            }
        }

        void restore(NotificationReplay.NamedRequest saved, boolean waiting) {
            arm(saved);
            if (!valid()) return;
            waitingForSettings = waiting;
            view.accept(waiting ? "授权后会自动补查当前来源。" : "正在接入系统通知…", true);
        }

        private void arm(NotificationReplay.NamedRequest next) {
            cancel();
            request = next;
            if (!listenerGranted() || !preferences.capturing() || !NotificationCapture.isConnected()) {
                NotificationCapture.beginNamedRecovery(next);
            }
            main.postDelayed(expired, next.remaining(System.currentTimeMillis()));
        }

        void save(Bundle state) {
            if (request == null || reading) return;
            var saved = new Bundle();
            saved.putString("source", named.source().name());
            saved.putString("identity", named.identity());
            saved.putString("label", named.label());
            if (named.kind() != null) saved.putString("kind", named.kind().name());
            saved.putString("scope", request.scope());
            saved.putLong("startedAt", request.startedAt());
            saved.putBoolean("waitingForSettings", waitingForSettings);
            state.putBundle("namedNotification", saved);
        }

        void permissionReturned() {
            if (!waitingForSettings || request == null) return;
            waitingForSettings = false;
            if (!listenerGranted()) { finish("系统通知权限尚未开启。"); return; }
            connect();
        }

        private void connect() {
            if (!valid()) return;
            preferences.setCapturing(true);
            if (!NotificationCapture.isConnected()) refreshNotificationConnection();
            view.accept("正在接入系统通知…", true);
            resume();
        }

        void resume() {
            if (request == null || !resumed || reading || !valid()) return;
            if (waitingForSettings) {
                if (listenerGranted()) permissionReturned();
                return;
            }
            if (!listenerGranted() || !preferences.capturing()) { finish("系统通知暂未接入，可重试。"); return; }
            var attempt = request;
            if (!NotificationCapture.isConnected()) {
                waitForListener();
                return;
            }
            reading = NotificationCapture.recheckNamed(attempt,
                    () -> request == attempt && attempt.remaining(System.currentTimeMillis()) > 0,
                    check -> main.post(() -> {
                        if (request != attempt || isDestroyed()) return;
                        finish(check == null ? "本次补查未完成，可重试。" : check.describe(Reminders::date));
                        if (check != null) recovered.accept(check.refs());
                    }));
            if (reading) {
                main.removeCallbacks(notConnected);
                waitingForListener = false;
                view.accept("正在补查系统留存通知…", true);
            } else waitForListener();
        }

        private void waitForListener() {
            if (waitingForListener) return;
            waitingForListener = true;
            main.postDelayed(notConnected, 12_000L);
        }

        private boolean valid() {
            if (request.remaining(System.currentTimeMillis()) == 0) finish("这次补查已过期，可重新发起。");
            else if (!request.matches(preferences.rule(), preferences.appNotices())) finish("这个来源的汇入范围已更新。");
            else return true;
            return false;
        }

        private void finish(String message) {
            cancel();
            view.accept(message, false);
            recovered.accept(List.of());
        }

        void cancel() {
            var cancelled = request;
            request = null;
            if (cancelled != null) NotificationCapture.endNamedRecovery(cancelled);
            reading = false;
            waitingForSettings = false;
            waitingForListener = false;
            main.removeCallbacks(expired);
            main.removeCallbacks(notConnected);
        }
    }

    private Set<SourceCoverage.Target> sourceRecoveryTargets() {
        boolean canReadNotifications = listenerGranted() && preferences.capturing() && NotificationCapture.isConnected();
        return SourceCoverage.recoveryTargets(preferences.rule(), provider ->
                        !courses.hasSession(provider) && checkingCourse != provider && !CourseSyncJob.checking(provider),
                (source, route) -> !canReadNotifications);
    }

    private void openSourceRecovery() {
        var targets = sourceRecoveryTargets();
        if (targets.isEmpty()) { render(true); return; }
        showSourceCoverage(new SourceCoverage.Query(targets, false), true);
    }

    private void showSourceCoverage(SourceCoverage.Query query) {
        if (!intakePage() || !intakeReplyExpected) { showSourceCoverage(query, false); return; }
        if (query.targets().isEmpty() && !query.diagnosing()) {
            intakeFollowUp = IntakeFollowUp.sourceHealth();
            render(true);
            followIntakeEnd();
            return;
        }
        var rule = preferences.rule();
        var lines = new ArrayList<String>();
        if (query.shows(SourceCoverage.Target.NOTIFICATIONS)) lines.add("系统通知 · " + notificationCoverageState(
                notificationSourcesConfigured(rule), listenerGranted(), preferences.capturing(), NotificationCapture.isConnected()));
        for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
            var target = source == Intake.Source.QQ ? SourceCoverage.Target.QQ : SourceCoverage.Target.WECHAT;
            if (query.shows(target)) lines.add(source.label + " · " + (rule.usesSource(source)
                    ? notificationSourceCoverage(source, rule) : "未纳入当前汇入规则"));
        }
        for (var provider : COURSE_PLATFORMS) {
            var target = provider == Provider.UCAS ? SourceCoverage.Target.UCAS : SourceCoverage.Target.CHAOXING;
            if (query.shows(target) || query.shows(SourceCoverage.Target.COURSES)) lines.add(provider.label + " · " +
                    courses.summary(provider, rule, checkingCourse == provider || CourseSyncJob.checking(provider)));
        }
        if (lines.isEmpty()) lines.add("可以查看这次来源检查的详情。");
        var actions = new ArrayList<IntakeAction>();
        if (notificationSourcesConfigured(rule) && (!listenerGranted() || !preferences.capturing() || !NotificationCapture.isConnected())
                && (query.shows(SourceCoverage.Target.NOTIFICATIONS) || query.shows(SourceCoverage.Target.QQ) || query.shows(SourceCoverage.Target.WECHAT))) {
            actions.add(new IntakeAction("接入系统通知", this::enableCapture));
        }
        for (var provider : COURSE_PLATFORMS) {
            var target = provider == Provider.UCAS ? SourceCoverage.Target.UCAS : SourceCoverage.Target.CHAOXING;
            if ((query.shows(target) || query.shows(SourceCoverage.Target.COURSES))
                    && courses.sourceHealth(provider, rule).active() && !courses.hasSession(provider)) {
                actions.add(new IntakeAction("登录" + provider.label, () -> LinkRouter.connect(this, provider)));
            }
        }
        actions.add(new IntakeAction("查看检查详情", () -> showSourceCoverage(query, false)));
        intakeReply(String.join("\n\n", lines), actions);
    }

    private void showSourceCoverage(SourceCoverage.Query query, boolean recovering) {
        var content = dialogContent();
        var builder = new AlertDialog.Builder(this).setTitle(SourceCoverage.HEADING).setView(scrollDialog(content))
                .setNegativeButton("关闭", null);
        var probe = IntakeProbe.Request.from(query);
        if (!recovering && (probe.source() != null || query.targets().isEmpty() || query.diagnosing())) {
            builder.setNeutralButton(IntakeProbe.ACTION, (window, action) -> editIntakeProbe(probe, null));
        }
        var dialog = builder.create();
        var rule = preferences.rule();
        boolean granted = listenerGranted();
        boolean enabled = preferences.capturing();
        boolean connected = NotificationCapture.isConnected();
        String captureAction = !granted ? "授权采集" : !enabled ? "开启采集" : !connected ? "重新接入通知" : "查看采集设置";
        Runnable capture = granted && enabled && connected ? () -> { settingsOpen = true; render(false); } : this::enableCapture;
        if (recovering) ui.add(content, ui.text(SourceCoverage.RECOVERY_HINT, 13, ui.colors.muted(), false), 0);
        if (query.diagnosing()) ui.add(content, ui.text(SourceCoverage.LIMIT, 13, ui.colors.muted(), false), 0);
        if (query.shows(SourceCoverage.Target.NOTIFICATIONS)) {
            var sources = NotificationReplay.SOURCES;
            var lines = new ArrayList<String>();
            boolean configured = notificationSourcesConfigured(rule);
            lines.add(notificationCoverageState(configured, granted, enabled, connected));
            for (var source : sources) lines.add(source.label + " · " + notificationSourceCoverage(source, rule));
            addCoverage(content, dialog, "系统通知", String.join("\n", lines),
                    configured ? captureAction : "查看汇入规则", configured ? capture : this::editRule);
        }
        for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
            var target = source == Intake.Source.QQ ? SourceCoverage.Target.QQ : SourceCoverage.Target.WECHAT;
            if (!query.shows(target)) continue;
            if (recovering) {
                var named = SourceCoverage.Named.chatNotifications(source);
                addCoverage(content, dialog, named.heading(), notificationCoverageState(true, granted, enabled, connected),
                        "恢复" + named.heading(), () -> {
                            if (sourceRecoveryTargets().contains(target)) showNamedSourceCoverage(named, null, false, true);
                        });
                continue;
            }
            if (!rule.usesSource(source)) {
                addCoverage(content, dialog, source.label, "未纳入当前汇入规则", "调整汇入范围",
                        () -> composeInstruction(null, null, "汇入" + source.label + "的"));
                continue;
            }
            String detail = chatNotificationCoverage(source, rule);
            if (!(granted && enabled && connected)) {
                addCoverage(content, dialog, source.label, detail, captureAction, capture);
            } else {
                var summary = ui.text(detail, 13, ui.colors.ink(), false);
                var card = coverageCard(content, source.label, summary);
                ui.add(card, ui.button("补查保留通知", false, view -> recheckNotifications(source, dialog, summary, view)), 7);
            }
        }
        if (recovering && query.shows(SourceCoverage.Target.COURSES)) {
            addCoverage(content, dialog, "课程平台", "本机尚未连接", "选择课程平台", () -> {
                if (!sourceRecoveryTargets().contains(SourceCoverage.Target.COURSES)) return;
                chooseCourse("连接课程平台", provider -> {
                    if (sourceRecoveryTargets().contains(SourceCoverage.Target.COURSES)) LinkRouter.recoverCourse(this, provider);
                });
            });
        }
        for (var provider : COURSE_PLATFORMS) {
            var target = provider == Provider.UCAS ? SourceCoverage.Target.UCAS : SourceCoverage.Target.CHAOXING;
            if (recovering) {
                if (query.shows(target)) addCoverage(content, dialog, provider.label,
                        courses.summary(provider, rule, checkingCourse == provider || CourseSyncJob.checking(provider)),
                        courses.openLabel(provider) + provider.label, () -> {
                            if (sourceRecoveryTargets().contains(target)) LinkRouter.recoverCourse(this, provider);
                        });
                continue;
            }
            if (query.shows(SourceCoverage.Target.COURSES) || query.shows(target)) {
                boolean tracks = courses.tracksAssignments(rule, provider);
                var card = addCoverage(content, dialog, provider.label,
                        courses.summary(provider, rule, checkingCourse == provider || CourseSyncJob.checking(provider)),
                        tracks ? courses.openLabel(provider) + provider.label : IntakeConnections.ADD_COURSE,
                        () -> openCourseCoverage(provider));
                if (!tracks && CourseSync.rosterOnly(rule, provider)) {
                    ui.add(card, ui.button("连接课程目录", false, () -> {
                        dialog.dismiss();
                        LinkRouter.connect(this, provider);
                    }), 4);
                }
            }
        }
        boolean web = query.shows(SourceCoverage.Target.WEB);
        boolean calendar = query.shows(SourceCoverage.Target.CALENDAR);
        if (web || calendar) {
            var sources = WebFeedJob.checks(this).coverage(preferences.webFeeds(), rule, Reminders::date);
            String schedule = WebFeedJob.scheduled(this) ? "Android 在有网络时安排检查" : "等待安排检查";
            if (web) {
                var waiting = preferences.pendingWebAddresses();
                var card = addCoverage(content, dialog, "网页", String.join("\n", SourceCoverage.websites(rule, sources,
                        preferences.pendingWebsites(), schedule, Reminders::date, waiting)), waiting.isEmpty() ? "管理网页源" : PendingWebAddress.FILL,
                        waiting.isEmpty() ? this::manageFeeds : () -> editSourceAddress(false));
                if (!waiting.isEmpty()) ui.add(card, ui.button(PendingWebAddress.CANCEL, false, () -> {
                    dialog.dismiss();
                    var snapshot = preferences.ruleSnapshot();
                    choosePendingWebAddress(snapshot, selected -> confirmPlan(InstructionPlan.cancelWebAddress(snapshot, selected)));
                }), 5);
            }
            if (calendar) {
                boolean waiting = preferences.calendarAddressPending();
                var card = addCoverage(content, dialog, "日历", String.join("\n", SourceCoverage.calendars(rule, sources, schedule, Reminders::date, waiting)),
                        waiting ? InstructionPlan.CALENDAR_ADDRESS : "管理网页与日历", waiting ? () -> editSourceAddress(true) : this::manageFeeds);
                if (waiting) ui.add(card, ui.button(InstructionPlan.CANCEL_CALENDAR_ADDRESS, false, () -> {
                    dialog.dismiss();
                    if (preferences.calendarAddressPending()) confirmPlan(InstructionPlan.local(InstructionPlan.CANCEL_CALENDAR_ADDRESS, preferences.ruleSnapshot()));
                }), 5);
            }
        }
        dialog.show();
    }

    private String chatNotificationCoverage(Intake.Source source, Intake.Rule rule) {
        if (!rule.usesSource(source)) return "未纳入当前汇入规则";
        var lines = new ArrayList<String>();
        lines.add(notificationCoverageState(true, listenerGranted(), preferences.capturing(), NotificationCapture.isConnected()));
        lines.add(notificationSourceCoverage(source, rule));
        for (var route : rule.chatRoutes(source)) lines.add(SourceCoverage.chatRange(route, source));
        lines.add("补收范围限系统仍保留的通知。已清除的消息可分享或粘贴导入。");
        return String.join("\n", lines);
    }

    private void recheckNotifications(Intake.Source source, AlertDialog dialog, TextView details, View button) {
        var rule = preferences.rule();
        String scope = NotificationReplay.scope(rule, source);
        long requestedAt = System.currentTimeMillis();
        button.setEnabled(false);
        Runnable finished = () -> main.post(() -> {
            if (isDestroyed() || !dialog.isShowing()) return;
            var current = preferences.rule();
            var result = NotificationReplay.checked(getFilesDir().toPath(), current, source);
            String updated = chatNotificationCoverage(source, current);
            details.setText(result != null && result.at() >= requestedAt && result.scope().equals(scope)
                    ? updated : "本次补查未完成\n" + updated);
            button.setEnabled(current.usesSource(source) && preferences.capturing() && listenerGranted() && NotificationCapture.isConnected());
        });
        if (scope.isEmpty() || !preferences.capturing() || !listenerGranted() || !NotificationCapture.recheck(source, scope, finished)) {
            finished.run();
        }
    }

    private void startIntakeProbe(IntakeProbe.Request request) {
        if (request.source() != null && !request.body().isBlank()) {
            try {
                showIntakeProbe(new IntakeProbe.Sample(request.source(), request.origin(), request.body(), null));
            } catch (IllegalArgumentException invalid) { toast(invalid.getMessage()); }
        } else editIntakeProbe(request, null);
    }

    private void editIntakeProbe(IntakeProbe.Request request, java.time.LocalDate sent) {
        var content = dialogContent();
        var sources = new android.widget.Spinner(this);
        var labels = new ArrayList<String>();
        labels.add("选择来源");
        for (var source : IntakeProbe.Source.values()) labels.add(source.label);
        var adapter = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sources.setAdapter(adapter);
        if (request.source() != null) sources.setSelection(request.source().ordinal() + 1);
        ui.add(content, sources, 0);
        var origin = field("群名、课程名或网页源地址（选填）", request.origin(), 1);
        var date = field("发送或发布日期（选填，YYYY-MM-DD）", sent == null ? "" : sent.toString(), 1);
        var raw = field("粘贴原文", request.body(), 6);
        raw.setFilters(new InputFilter[]{new InputFilter.LengthFilter(IntakeProbe.MAX_BODY)});
        ui.add(content, origin, 6);
        ui.add(content, date, 5);
        ui.add(content, raw, 5);
        var dialog = new AlertDialog.Builder(this).setTitle(IntakeProbe.HEADING).setView(scrollDialog(content))
                .setNegativeButton("取消", null).setPositiveButton("检查", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                int selection = sources.getSelectedItemPosition();
                var source = selection <= 0 ? null : IntakeProbe.Source.values()[selection - 1];
                var sample = new IntakeProbe.Sample(source, origin.getText().toString(), raw.getText().toString(),
                        IntakeProbe.date(date.getText().toString(), java.time.LocalDate.now()));
                var report = store.probe(sample, preferences, System.currentTimeMillis(), ZoneId.systemDefault());
                dialog.dismiss();
                showIntakeProbe(sample, report);
            } catch (IllegalArgumentException invalid) { toast(invalid.getMessage()); }
        });
    }

    private void showIntakeProbe(IntakeProbe.Sample sample) {
        showIntakeProbe(sample, store.probe(sample, preferences, System.currentTimeMillis(), ZoneId.systemDefault()));
    }

    private void showIntakeProbe(IntakeProbe.Sample sample, IntakeProbe.Report report) {
        if (!report.sections().isEmpty()) {
            var sections = report.sections();
            var rows = sections.stream().map(IntakeProbe.Section::row).toArray(String[]::new);
            new AlertDialog.Builder(this).setTitle(IntakeProbe.RESULT).setItems(rows, (window, index) -> {
                var section = sections.get(index);
                showIntakeProbe(section.sample(), section.report());
            }).setNegativeButton("关闭", null).setNeutralButton("补充信息", (window, action) ->
                    editIntakeProbe(new IntakeProbe.Request(sample.source(), sample.origin(), sample.body()), sample.sent())).show();
            return;
        }
        var message = dialogContent();
        var text = ui.text(report.text(), 14, ui.colors.ink(), false);
        text.setTextIsSelectable(true);
        ui.add(message, text, 0);
        var dialog = new AlertDialog.Builder(this).setTitle(IntakeProbe.RESULT).setView(scrollDialog(message)).setNegativeButton("关闭", null)
                .setNeutralButton("补充信息", (window, action) -> editIntakeProbe(
                        new IntakeProbe.Request(sample.source(), sample.origin(), sample.body()), sample.sent()));
        if (report.storedIds().size() == 1) {
            dialog.setPositiveButton("查看已收录事项", (window, action) -> {
                var ref = store.itemRef(report.storedIds().get(0));
                if (ref == null) toast(AgendaItemQuery.UNAVAILABLE); else openAnswerDetails(ref, null);
            });
        } else if (report.storedIds().isEmpty()) dialog.setPositiveButton("调整汇入范围", (window, action) ->
                editProbeScope(sample, report.match(), null, -1));
        dialog.show();
    }

    private void editProbeScope(IntakeProbe.Sample sample, IntakeProbe.Match match, String draft, int previous) {
        var before = preferences.ruleSnapshot();
        List<ScopeAdjustment.Target> targets;
        try { targets = ScopeAdjustment.Target.forSample(sample, match, before); }
        catch (IllegalArgumentException invalid) { toast(invalid.getMessage()); return; }
        var content = dialogContent();
        var selected = new android.widget.Spinner(this);
        if (targets.size() == 1) ui.add(content, ui.text(targets.get(0).choice(), 14, ui.colors.ink(), false), 0);
        else {
            var labels = new ArrayList<String>();
            labels.add("选择要修改的一条范围");
            targets.forEach(target -> labels.add(target.choice()));
            var adapter = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            selected.setAdapter(adapter);
            if (previous >= 0 && previous < targets.size()) selected.setSelection(previous + 1);
            ui.add(content, selected, 0);
        }
        var input = field(ScopeAdjustment.EXAMPLE, draft != null ? draft : targets.size() == 1 ? ScopeAdjustment.suggestion(match, targets.get(0)) : "", 3);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500)});
        ui.add(content, input, 5);
        var dialog = new AlertDialog.Builder(this).setTitle(ScopeAdjustment.EDIT).setView(content)
                .setNegativeButton("取消", null).setPositiveButton("预览规则", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int index = targets.size() == 1 ? 0 : selected.getSelectedItemPosition() - 1;
            if (index < 0) { toast("这个群有多个范围，请选择要修改的一条。"); return; }
            String text = input.getText().toString().strip();
            if (text.isEmpty()) { input.setError("请输入范围调整要求。"); return; }
            var target = targets.get(index);
            InstructionPlan plan;
            try {
                plan = ScopeAdjustment.local(before, target, text);
            } catch (IllegalArgumentException invalid) {
                input.setError(invalid.getMessage());
                return;
            }
            if (plan != null) {
                dialog.dismiss();
                confirmPlan(plan, sample);
                return;
            }
            if (model.configuration().url().isEmpty()) { input.setError(ScopeAdjustment.LOCAL_HELP); return; }
            var button = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            button.setEnabled(false);
            button.setText("正在理解");
            executor.execute(() -> {
                try {
                    var ready = model.adjustScope(before, target, text);
                    main.post(() -> {
                        if (isDestroyed() || !dialog.isShowing()) return;
                        dialog.dismiss();
                        confirmPlan(ready, sample);
                    });
                } catch (Exception retry) {
                    main.post(() -> {
                        if (isDestroyed() || !dialog.isShowing()) return;
                        button.setEnabled(true);
                        button.setText("预览规则");
                        input.setError(instructionError(retry));
                    });
                }
            });
        });
    }

    private LinearLayout addCoverage(LinearLayout content, AlertDialog dialog, String name, String details, String label, Runnable open) {
        var card = coverageCard(content, name, ui.text(details, 13, ui.colors.ink(), false));
        ui.add(card, ui.button(label, false, () -> {
            dialog.dismiss();
            open.run();
        }), 7);
        return card;
    }

    private LinearLayout coverageCard(LinearLayout content, String name, TextView details) {
        var card = ui.panel(ui.colors.surface());
        ui.add(card, ui.text(name, 16, ui.colors.ink(), true), 0);
        ui.add(card, details, 4);
        ui.add(content, card, 8);
        return card;
    }

    private void presentItemQuery(AgendaItemQuery question, AgendaReference.Choices<AgendaItemQuery.Target> targets) {
        chooseItem(targets, AgendaItemQuery.CHOOSE, AgendaItemQuery.Target::caption, target -> showItemAnswer(question, target.ref()));
    }

    private void reviewDuplicates(DuplicateQuestion question, AgendaSelection.Ref scope) {
        long now = System.currentTimeMillis();
        try {
            var selection = question.resolve(scope, preferences.recentlyOpened(), preferences.agendaSelection(), now, store::duplicateTarget);
            if (selection.other() != null) {
                var comparison = store.duplicatePreview(selection.first(), selection.other());
                if (comparison == null) { toast(DuplicateQuestion.STALE); return; }
                if (selection.action() == DuplicateQuestion.Action.MERGE && comparison.canMerge()) confirmDuplicateMerge(comparison);
                else if (selection.action() == DuplicateQuestion.Action.KEEP && !comparison.same() && !comparison.separate()) {
                    new AlertDialog.Builder(this).setTitle(DuplicateResolution.KEEP).setMessage(comparison.summary())
                            .setNegativeButton("取消", null).setPositiveButton(DuplicateResolution.KEEP, (dialog, which) -> keepDuplicatePair(comparison)).show();
                } else showDuplicatePair(comparison);
                return;
            }
            executor.execute(() -> {
                try {
                    var results = store.duplicateReview(selection.first(), now);
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) showDuplicateResults(results); });
                } catch (RuntimeException unavailable) {
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast("暂时无法读取重复事项，可重试。"); });
                }
            });
        } catch (IllegalArgumentException unavailable) { toast(unavailable.getMessage()); }
    }

    private void showDuplicateResults(app.easyddl.core.DuplicateReview.Results found) {
        if (found == null) { toast(DuplicateQuestion.STALE); return; }
        var panel = dialogContent();
        if (found.matches().isEmpty()) ui.add(panel, ui.text(DuplicateResolution.EMPTY, 14, ui.colors.muted(), false), 0);
        var dialog = new AlertDialog.Builder(this).setTitle(DuplicateResolution.HEADING).setView(scrollDialog(panel))
                .setNegativeButton("关闭", null).create();
        var zone = ZoneId.systemDefault();
        for (var match : found.matches()) {
            var target = match.other();
            ui.add(panel, ui.text(agendaItemTitle(target) + DuplicateResolution.caption(target, zone), 14, ui.colors.ink(), true), 5);
            ui.add(panel, ui.button("核对", false, () -> {
                var comparison = store.duplicatePreview(match.first().ref(), target.ref());
                if (comparison == null) { toast(DuplicateQuestion.STALE); return; }
                dialog.dismiss();
                showDuplicatePair(comparison);
            }), 5);
        }
        if (found.limited()) ui.add(panel, ui.text(DuplicateResolution.LIMITED, 12, ui.colors.muted(), false), 5);
        dialog.show();
    }

    private void showDuplicatePair(DuplicateResolution.Preview comparison) {
        var panel = dialogContent();
        var first = comparison.match().first();
        var other = comparison.match().other();
        var zone = ZoneId.systemDefault();
        ui.add(panel, ui.text(agendaItemTitle(first) + DuplicateResolution.caption(first, zone), 14, ui.colors.ink(), true), 0);
        ui.add(panel, ui.text(agendaItemTitle(other) + DuplicateResolution.caption(other, zone), 14, ui.colors.ink(), true), 4);
        ui.add(panel, ui.text(comparison.summary(), 14, ui.colors.ink(), false), 8);
        var builder = new AlertDialog.Builder(this).setTitle(DuplicateResolution.HEADING).setView(scrollDialog(panel))
                .setNegativeButton("关闭", null);
        if (comparison.canMerge()) builder.setPositiveButton(DuplicateResolution.MERGE, (dialog, which) -> confirmDuplicateMerge(comparison));
        if (!comparison.same() && !comparison.separate()) builder.setNeutralButton(DuplicateResolution.KEEP, (dialog, which) -> keepDuplicatePair(comparison));
        var dialog = builder.create();
        if (comparison.same()) ui.add(panel, ui.button("查看事项", false, () -> {
            dialog.dismiss();
            openAnswerDetails(first.ref(), null);
        }), 6);
        else {
            ui.add(panel, ui.button(DuplicateResolution.ORIGINAL_FIRST, false, () -> showDuplicateOriginal(first.ref())), 6);
            ui.add(panel, ui.button(DuplicateResolution.ORIGINAL_SECOND, false, () -> showDuplicateOriginal(other.ref())), 4);
        }
        if (comparison.canMerge() || !comparison.same() && !comparison.separate()) {
            ui.add(panel, ui.button("继续说", false, () -> { dialog.dismiss(); replyToDuplicatePair(comparison); }), 4);
        }
        dialog.show();
    }

    private void showDuplicateOriginal(AgendaSelection.Ref ref) {
        var item = store.rememberedEntry(ref);
        if (item == null) { toast(DuplicateQuestion.STALE); return; }
        var panel = dialogContent();
        var originals = store.evidence(item.id());
        if (originals.isEmpty()) ui.add(panel, ui.text(AgendaItemQuery.PROOF_UNAVAILABLE, 14, ui.colors.muted(), false), 0);
        else fillOriginals(panel, item, originals);
        new AlertDialog.Builder(this).setTitle(title(item)).setView(scrollDialog(panel))
                .setPositiveButton(AgendaItemQuery.RETURN_TO_ANSWER, null).show();
    }

    private void replyToDuplicatePair(DuplicateResolution.Preview comparison) {
        var panel = dialogContent();
        var input = field(DuplicateResolution.REPLY, "", 2);
        ui.add(panel, input, 0);
        var dialog = new AlertDialog.Builder(this).setTitle("汇入 · 继续说").setView(panel)
                .setNegativeButton("返回", (window, which) -> showDuplicatePair(comparison)).setPositiveButton("继续", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            var action = DuplicateQuestion.pairReply(input.getText().toString());
            if (action == DuplicateQuestion.Action.MERGE && comparison.canMerge()) {
                dialog.dismiss();
                confirmDuplicateMerge(comparison);
            } else if (action == DuplicateQuestion.Action.KEEP && !comparison.separate()) {
                dialog.dismiss();
                keepDuplicatePair(comparison);
            } else input.setError(comparison.canMerge() ? DuplicateResolution.REPLY : comparison.summary());
        });
    }

    private void keepDuplicatePair(DuplicateResolution.Preview comparison) {
        try {
            toast(store.keepDuplicates(comparison) ? DuplicateResolution.KEPT : DuplicateQuestion.STALE);
        } catch (RuntimeException unavailable) { toast("暂时无法保存这次选择，可重试。"); }
    }

    private void confirmDuplicateMerge(DuplicateResolution.Preview comparison) {
        var first = comparison.match().first();
        var other = comparison.match().other();
        var zone = ZoneId.systemDefault();
        String kept = agendaItemTitle(comparison.firstAuthority() ? first : other);
        var builder = new AlertDialog.Builder(this).setTitle(DuplicateResolution.MERGE)
                .setMessage("归并到「" + kept + "」，保留两条的原文及已有入口。"
                        + (comparison.choose() ? "\n\n第一条 · " + comparison.first().describe(zone)
                        + "\n第二条 · " + comparison.other().describe(zone) : ""));
        if (comparison.choose()) builder.setNegativeButton("返回", (dialog, which) -> showDuplicatePair(comparison))
                .setNeutralButton(DuplicateResolution.KEEP_FIRST, (dialog, which) -> applyDuplicateMerge(comparison, 1))
                .setPositiveButton(DuplicateResolution.KEEP_SECOND, (dialog, which) -> applyDuplicateMerge(comparison, 2));
        else builder.setNegativeButton("返回", (dialog, which) -> showDuplicatePair(comparison))
                .setPositiveButton(DuplicateResolution.MERGE, (dialog, which) -> applyDuplicateMerge(comparison, 0));
        builder.show();
    }

    private void applyDuplicateMerge(DuplicateResolution.Preview comparison, int preference) {
        try {
            var result = store.mergeDuplicates(comparison, preference, System.currentTimeMillis());
            if (result == null) toast(DuplicateQuestion.STALE);
            else {
                if (preferences.agendaSelection() != null) leaveAgenda(comparison.match().first().ref());
                openAnswerDetails(result, null);
                toast(DuplicateResolution.MERGED);
            }
        } catch (RuntimeException unavailable) { toast("暂时无法归并，可重新核对。"); }
    }

    private void showSubmissionAnswers(List<SubmissionQuestion.Match> matches) {
        if (intakePage() && intakeReplyExpected) {
            long now = System.currentTimeMillis();
            var lines = new ArrayList<String>();
            for (var match : matches.subList(0, Math.min(matches.size(), 6))) {
                if (match.options().size() != 1) {
                    lines.add(match.term() + " · " + (match.options().isEmpty() ? SubmissionQuestion.MISSING : "找到多项作业，请选择。"));
                    continue;
                }
                var facts = store.answer(SubmissionQuestion.ITEM, match.options().get(0).ref(), preferences);
                if (facts == null) { lines.add(match.term() + " · " + AgendaItemQuery.UNAVAILABLE); continue; }
                var check = courses.checkDetail(store.rememberedEntry(facts.ref()), preferences.rule(), checkingCourse, now);
                var answer = SubmissionQuestion.ITEM.answer(facts, ZoneId.systemDefault(), null, check).get(0).text();
                lines.add(agendaItemTitle(facts) + "\n" + answer);
            }
            String response = lines.isEmpty() ? SubmissionQuestion.MISSING : String.join("\n\n", lines);
            intakeReply(response, List.of(new IntakeAction("查看提交状态详情", () -> showSubmissionDialog(matches))));
            return;
        }
        showSubmissionDialog(matches);
    }

    private void showSubmissionDialog(List<SubmissionQuestion.Match> matches) {
        var content = dialogContent();
        var visibleAnswers = new LinkedHashMap<LinearLayout, AgendaSelection.Ref>();
        for (var match : matches) {
            var row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            ui.add(content, row, 12);
            if (match.options().size() == 1) {
                var ref = match.options().get(0).ref();
                visibleAnswers.put(row, ref);
                showSubmissionAnswer(row, ref);
            }
            else {
                ui.add(row, ui.text(match.term(), 16, ui.colors.ink(), true), 0);
                if (match.options().isEmpty()) ui.add(row, ui.text(SubmissionQuestion.MISSING, 14, ui.colors.muted(), false), 4);
                else ui.add(row, ui.button("选择作业", false, () -> chooseItem(match.choices(), "选择「" + match.term() + "」的作业",
                        item -> (item.course().isEmpty() ? "" : " · " + item.course()) + (item.due() == null ? "" : " · " + Reminders.date(item.due())),
                        item -> {
                            visibleAnswers.put(row, item.ref());
                            showSubmissionAnswer(row, item.ref());
                        })), 4);
            }
        }
        var dialog = new AlertDialog.Builder(this).setTitle(SubmissionQuestion.HEADING).setView(scrollDialog(content)).setPositiveButton("关闭", null).create();
        showUpdatingAnswerDialog(dialog, () -> visibleAnswers.forEach(this::showSubmissionAnswer));
    }

    private void showSubmissionAnswer(LinearLayout row, AgendaSelection.Ref ref) {
        long now = System.currentTimeMillis();
        var facts = store.answer(SubmissionQuestion.ITEM, ref, preferences);
        row.removeAllViews();
        if (facts == null) { ui.add(row, ui.text(AgendaItemQuery.UNAVAILABLE, 14, ui.colors.muted(), false), 0); return; }
        var check = courses.checkDetail(store.rememberedEntry(facts.ref()), preferences.rule(), checkingCourse, now);
        var answer = SubmissionQuestion.ITEM.answer(facts, ZoneId.systemDefault(), null, check).get(0).text();
        ui.add(row, ui.text(agendaItemTitle(facts), 16, ui.colors.ink(), true), 0);
        var line = ui.text(answer, 14, ui.colors.ink(), false);
        line.setTextIsSelectable(true);
        ui.add(row, line, 4);
        addCourseAnswerAction(row, facts.ref(), check, now);
    }

    private void showItemAnswer(AgendaItemQuery question, AgendaSelection.Ref ref) {
        var facts = store.answer(question, ref, preferences);
        boolean inline = intakePage() && intakeReplyExpected;
        if (facts == null) {
            if (inline) intakeReply(AgendaItemQuery.UNAVAILABLE, List.of());
            else toast(AgendaItemQuery.UNAVAILABLE);
            return;
        }
        try { preferences.rememberDiscussed(facts.ref(), System.currentTimeMillis(), question.fields()); }
        catch (Exception unavailable) { toast("暂无法保存这次问答的事项。"); }
        boolean fromQuery = question.reference() != null && question.reference().query();
        boolean asksEntry = question.asks(AgendaItemQuery.Field.ENTRY);
        boolean asksSubmission = question.asks(AgendaItemQuery.Field.SUBMISSION);
        boolean updates = asksEntry || asksSubmission || question.asks(AgendaItemQuery.Field.TIME) || question.asksTimeBasis();
        if (inline) {
            long now = System.currentTimeMillis();
            var item = updates ? store.rememberedEntry(facts.ref()) : null;
            var entry = asksEntry && item != null ? itemEntry(item, entryEvidence(item)) : null;
            var check = updates && (asksSubmission || CourseLinks.assignmentKey(facts.link()) == null)
                    ? courses.checkDetail(item, preferences.rule(), checkingCourse, now) : null;
            var actions = new ArrayList<IntakeAction>();
            actions.add(new IntakeAction("查看详情", () -> openAnswerDetails(facts.ref(), null, fromQuery)));
            var lines = new ArrayList<String>();
            lines.add(agendaItemTitle(facts));
            for (var answer : question.answer(facts, ZoneId.systemDefault(), entry, check)) {
                lines.add(answer.text());
                if (answer.section() != null) actions.add(new IntakeAction("查看" + answer.section().label,
                        () -> openAnswerDetails(facts.ref(), answer.section(), fromQuery)));
                var evidence = answer.evidence();
                if (evidence != null) actions.add(new IntakeAction(evidence.label(), () -> showTimeEvidence(question, facts, evidence)));
            }
            if (entry != null) actions.add(new IntakeAction(entry.label(), () -> openItemEntry(facts.ref(), entry, fromQuery)));
            if (check != null && check.action() != null && (check.pendingLink() || courseReviewable(item, check.provider(), now))) {
                actions.add(new IntakeAction(check.actionLabel(), () -> checkCourseAnswer(facts.ref())));
            }
            intakeReply(String.join("\n\n", lines), actions);
            if (updates && CourseLinks.assignmentKey(facts.link()) == null && facts.kind() == Intake.Kind.HOMEWORK) CourseSyncJob.schedule(this);
            return;
        }
        var content = dialogContent();
        var title = ui.text(agendaItemTitle(facts), 16, ui.colors.ink(), true);
        ui.add(content, title, 0);
        var dialog = new AlertDialog.Builder(this).setTitle(AgendaItemQuery.HEADING).setView(scrollDialog(content))
                .setNegativeButton("关闭", null).setNeutralButton("继续问", (window, button) -> composeInstruction(null, facts.ref()))
                .setPositiveButton("查看详情", (window, button) -> openAnswerDetails(facts.ref(), null, fromQuery)).create();
        var fields = ui.column();
        ui.add(content, fields, 0);
        Runnable readAnswer = () -> {
            long now = System.currentTimeMillis();
            var current = updates ? store.answer(question, facts.ref(), preferences) : facts;
            fields.removeAllViews();
            if (current == null) { ui.add(fields, ui.text(AgendaItemQuery.UNAVAILABLE, 14, ui.colors.muted(), false), 8); return; }
            if (updates) title.setText(agendaItemTitle(current));
            var item = updates ? store.rememberedEntry(current.ref()) : null;
            var entry = asksEntry && item != null ? itemEntry(item, entryEvidence(item)) : null;
            var check = updates && (asksSubmission || CourseLinks.assignmentKey(current.link()) == null)
                    ? courses.checkDetail(item, preferences.rule(), checkingCourse, now) : null;
            addAnswerFields(fields, dialog, question.answer(current, ZoneId.systemDefault(), entry, check), current, question, fromQuery);
            addCourseAnswerAction(fields, current.ref(), check, now);
            if (entry != null) ui.add(fields, ui.button(entry.label(), false, () -> {
                dialog.dismiss();
                openItemEntry(current.ref(), entry, fromQuery);
            }), 8);
        };
        readAnswer.run();
        if (updates) {
            showUpdatingAnswerDialog(dialog, readAnswer);
            if (CourseLinks.assignmentKey(facts.link()) == null && facts.kind() == Intake.Kind.HOMEWORK) CourseSyncJob.schedule(this);
        } else dialog.show();
    }

    private void addAnswerFields(LinearLayout panel, AlertDialog dialog, List<AgendaItemQuery.Answer> answers,
                                 AgendaItemQuery.Facts facts, AgendaItemQuery question, boolean fromQuery) {
        for (var answer : answers) {
            var line = ui.text(answer.text(), 14, ui.colors.ink(), false);
            line.setTextIsSelectable(true);
            ui.add(panel, line, 8);
            if (answer.section() != null) {
                ui.add(panel, ui.button("查看" + answer.section().label, false, () -> {
                    dialog.dismiss();
                    openAnswerDetails(facts.ref(), answer.section(), fromQuery);
                }), 4);
            }
            var action = answer.evidence();
            if (action != null) ui.add(panel, ui.button(action.label(), false,
                    () -> showTimeEvidence(question, facts, action)), 4);
        }
    }

    private void showTimeEvidence(AgendaItemQuery question, AgendaItemQuery.Facts shown, AgendaItemQuery.EvidenceAction action) {
        var current = store.answer(question, shown.ref(), preferences);
        if (current == null || !java.util.Objects.equals(current.basis(), shown.basis())) {
            toast(AgendaItemQuery.PROOF_UPDATED);
            return;
        }
        var item = store.rememberedEntry(current.ref());
        var body = dialogContent();
        if (item != null && action.proof().kind() == DeadlineBasis.Kind.COURSE_DETAIL) {
            var work = store.workDetail(item);
            if (work != null) {
                if (work.deadline() != null) {
                    var deadline = ui.text("截止时间 " + DeadlineEdit.display(current.basis().date(), ZoneId.systemDefault()),
                            14, ui.colors.ink(), false);
                    deadline.setTextIsSelectable(true);
                    ui.add(body, deadline, 0);
                }
                if (!work.overview().isEmpty()) {
                    var quote = ui.text(work.overview(), 14, ui.colors.ink(), false);
                    quote.setTextIsSelectable(true);
                    ui.add(body, quote, work.deadline() == null ? 0 : 6);
                }
            }
        } else if (item != null && action.proof().evidenceKey() != null) {
            store.evidence(item.id()).stream().filter(source -> source.key().equals(action.proof().evidenceKey())).findFirst()
                    .ifPresent(source -> fillOriginals(body, item, List.of(source)));
        }
        if (body.getChildCount() == 0) ui.add(body, ui.text(AgendaItemQuery.PROOF_UNAVAILABLE, 14, ui.colors.muted(), false), 0);
        new AlertDialog.Builder(this).setTitle(action.label()).setView(scrollDialog(body))
                .setPositiveButton(AgendaItemQuery.RETURN_TO_ANSWER, null).show();
    }

    private void showUpdatingAnswerDialog(AlertDialog dialog, Runnable update) {
        courseAnswerUpdates.add(update);
        dialog.setOnDismissListener(window -> courseAnswerUpdates.remove(update));
        dialog.show();
    }

    private void addCourseAnswerAction(LinearLayout row, AgendaSelection.Ref ref, CourseChecks.Detail check, long now) {
        if (check == null || check.action() == null
                || !check.pendingLink() && !courseReviewable(store.rememberedEntry(ref), check.provider(), now)) return;
        ui.add(row, ui.button(check.actionLabel(), false, () -> checkCourseAnswer(ref)), 4);
    }

    private boolean courseReviewable(InboxStore.Entry item, Provider provider, long now) {
        return item != null && CourseReview.target(provider, item.link(), item.updated(), item.due(),
                CourseReview.cutoff(now, ZoneId.systemDefault())) != null;
    }

    private void checkCourseAnswer(AgendaSelection.Ref ref) {
        long now = System.currentTimeMillis();
        var item = store.rememberedEntry(ref);
        var rule = preferences.rule();
        var check = courses.checkDetail(item, rule, checkingCourse, now);
        if (check == null || check.action() == null || !check.pendingLink() && !courseReviewable(item, check.provider(), now)) return;
        var provider = check.provider();
        if (!courses.tracksAssignments(rule, provider)) return;
        var notice = check.pendingLink() ? courses.noticeReview(item, rule, now) : null;
        if (check.pendingLink() && notice == null) return;
        if (check.action() != CourseChecks.Action.REVIEW) {
            if (notice != null) LinkRouter.connectForNotice(this, notice.target(), ref, now);
            else LinkRouter.connect(this, provider);
            return;
        }
        if (courseDiscovery != null || resolvingAnswer) { toast("正在核对课程，稍后可重试。"); return; }
        CourseSyncJob.beginInteractive(this, this, provider);
        if (notice != null) {
            beginAnswerCheck(provider, notice, null, null);
            return;
        }
        resolvingAnswer = true;
        checkingCourse = provider;
        courseAnswersChanged.run();
        String key = CourseLinks.assignmentKey(item.link());
        int lookup = ++answerLookup;
        CourseSync.resolveTarget(this, item.link(), resolved -> {
            if (lookup != answerLookup || isDestroyed() || isFinishing()) return;
            resolvingAnswer = false;
            var current = store.rememberedEntry(ref);
            if (!courseReviewable(current, provider, System.currentTimeMillis()) || !courses.tracksAssignments(preferences.rule(), provider)
                    || CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(current.link())) == 0) {
                finishAnswerCheck();
                return;
            }
            String list = CourseLinks.assignmentListFor(key, resolved.list()) ? resolved.list() : null;
            beginAnswerCheck(provider, null, list, key);
        });
    }

    private void beginAnswerCheck(Provider provider, CourseSync.NoticeReview notice, String list, String key) {
        try {
            courseDiscovery = new CourseDiscovery(this, provider, notice, report -> {
                if (list != null && report.state() == CourseSync.State.LOGIN) {
                    courses.record(provider, report, CourseProgress.scope(preferences.rule(), provider));
                }
                finishAnswerCheck();
            });
            checkingCourse = provider;
            if (list == null) courseDiscovery.start();
            else courseDiscovery.startAssignmentList(list, key);
            courseAnswersChanged.run();
        } catch (java.io.IOException | RuntimeException unavailable) {
            if (courseDiscovery != null) courseDiscovery.close();
            if (notice != null) CourseSync.saveNoticeAssessments(this, List.of(notice),
                    new app.easyddl.core.CourseBackfill.Coverage(), true, refs -> CourseSyncJob.schedule(this));
            finishAnswerCheck();
            toast("课程网页暂不可用，可重试。");
        }
    }

    private void finishAnswerCheck() {
        courseDiscovery = null;
        checkingCourse = null;
        CourseSyncJob.endInteractive(this, this);
        courseAnswersChanged.run();
    }

    private void openAnswerDetails(AgendaSelection.Ref ref, WorkBrief.Section section) {
        openAnswerDetails(ref, section, false);
    }

    private void openAnswerDetails(AgendaSelection.Ref ref, WorkBrief.Section section, boolean fromQuery) {
        if (fromQuery) leaveAgenda(ref);
        var item = store.rememberedEntry(ref);
        if (item == null) { toast(AgendaItemQuery.UNAVAILABLE); return; }
        switchDetails(item.id(), () -> {
            dayFilter = null;
            showDetails(item.id(), null);
            revealAnswerSection(item, section);
        });
    }

    private void revealAnswerSection(InboxStore.Entry item, WorkBrief.Section section) {
        if (section == null) return;
        showAssignmentInformation(true);
        var viewport = scroll;
        viewport.post(() -> {
            if (scroll != viewport || openedId != item.id()) return;
            View heading = viewport.findViewWithTag(section);
            if (heading == null) return;
            var bounds = new android.graphics.Rect();
            heading.getDrawingRect(bounds);
            viewport.offsetDescendantRectToMyCoords(heading, bounds);
            viewport.scrollTo(0, bounds.top);
        });
    }

    private void presentDeadline(AgendaReference.Choices<DeadlineEdit.Target> targets, DeadlineEdit edit) {
        var zone = ZoneId.systemDefault();
        chooseItem(targets, DeadlineFollowUp.CHOOSE, target -> "\n" + DeadlineEdit.display(target.current(), zone),
                target -> confirmDeadline(target, edit));
    }

    private void presentItemAction(AgendaReference.Choices<AgendaReference.Item> targets, AgendaAction edit) {
        var eligible = targets.matching(item -> AgendaItemAction.applies(edit, item));
        if (eligible.choices().isEmpty()) { toast(AgendaItemAction.NO_CHANGE); return; }
        chooseItem(eligible, AgendaItemAction.CHOOSE, target -> {
            if (target instanceof AgendaReminder.Target reminder) return "\n" + Reminders.date(reminder.due());
            var state = (AgendaStatus.Target) target;
            return (state.done() ? "\n已处理" : "\n待办") + (state.due() == null ? "" : " · " + Reminders.date(state.due()));
        }, target -> {
            if (edit instanceof AgendaReminder reminder && target instanceof AgendaReminder.Target item) previewReminder(reminder, List.of(item));
            else if (edit instanceof AgendaStatus state && target instanceof AgendaStatus.Target item) previewStatus(state, List.of(item));
        });
    }

    private <T extends AgendaReference.Item> void chooseItem(AgendaReference.Choices<T> targets, String heading,
            java.util.function.Function<T, String> caption, java.util.function.Consumer<T> selected) {
        if (!targets.choose()) {
            selected.accept(targets.choices().get(0).target());
            return;
        }
        var labels = targets.choices().stream().map(choice -> choice.position() + ". " + agendaItemTitle(choice.target())
                + caption.apply(choice.target())).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle(heading)
                .setItems(labels, (dialog, position) -> selected.accept(targets.choices().get(position).target()))
                .setNegativeButton("取消", null).show();
    }

    private String agendaItemTitle(AgendaReference.Item target) {
        var item = store.find(target.ref().id());
        return item == null || !item.title().equals(target.title()) ? target.title() : title(item);
    }

    private void confirmDeadline(DeadlineEdit.Target target, DeadlineEdit edit) {
        new AlertDialog.Builder(this).setTitle("确认校正截止时间")
                .setMessage(target.preview(agendaItemTitle(target), edit, ZoneId.systemDefault())).setNegativeButton("取消", null)
                .setPositiveButton("应用", (dialog, button) -> {
                    try {
                        if (!store.applyDeadline(target, edit)) { toast(AgendaSelection.STALE); return; }
                        dayFilter = null;
                        openDetails(target.ref().id());
                        toast(edit.date() == null ? "已恢复来源时间" : "已校正截止时间");
                    } catch (android.database.sqlite.SQLiteException failed) {
                        toast("无法在本机保存截止时间。");
                    }
                }).show();
    }

    private void presentPlan(InstructionPlan plan) {
        if (plan.action() instanceof InterfaceStyle.Change change && intakePage()) {
            previewAppearance(change);
        } else if (plan.action() instanceof UcasLecturePortal.Request request && intakePage()) {
            IntakeAction next = plan.query() != null ? new IntakeAction("查看事项结果", () -> showAgenda(plan))
                    : plan.hasRuleChanges() ? new IntakeAction("查看规则预览", () -> confirmPlan(plan)) : null;
            readCampusLectures(request, false, next);
        } else if (plan.memoryProposal() != null) presentMemory(plan);
        else if (plan.action() instanceof AgendaReminder reminder) showAgendaReminder(reminder);
        else if (plan.action() instanceof AgendaStatus edit) showAgendaStatus(edit);
        else if (plan.query() != null) showAgenda(plan);
        else confirmPlan(plan);
    }

    private void presentMemory(InstructionPlan plan) {
        presentMemory(plan, null, () -> {});
    }

    private void presentMemory(InstructionPlan plan, Runnable dismiss, Runnable saved) {
        var proposal = plan.memoryProposal();
        if (proposal.readsNotes()) {
            instructionMemory(() -> {});
            return;
        }
        var content = dialogContent();
        ui.add(content, ui.text(proposal.preview(), 14, ui.colors.ink(), false), 0);
        var builder = new AlertDialog.Builder(this).setTitle(InstructionMemory.PREVIEW).setView(scrollDialog(content))
                .setNegativeButton("取消", null).setPositiveButton("保存", (window, button) -> executor.execute(() -> {
                    String result;
                    boolean applied = false;
                    try {
                        applied = preferences.applyPlan(plan, null);
                        result = applied ? InstructionMemory.CHANGED : InstructionMemory.STALE;
                    }
                    catch (Exception error) { result = instructionError(error); }
                    String message = result;
                    boolean success = applied;
                    main.post(() -> {
                        if (isDestroyed()) return;
                        if (success) saved.run();
                        toast(message);
                    });
                }));
        if (dismiss != null) builder.setNeutralButton(AgendaHabits.DISMISS, (window, button) -> dismiss.run());
        builder.show();
    }

    private void suggestAgendaDefault(AgendaHabits.Candidate habit, View entry) {
        var today = LocalDate.now();
        var plan = preferences.agendaDefaultPreview(habit, today);
        Runnable hide = () -> entry.setVisibility(View.GONE);
        if (plan == null) { hide.run(); return; }
        presentMemory(plan, () -> executor.execute(() -> {
            try {
                preferences.dismissAgendaDefault(habit, today);
                main.post(hide);
            } catch (Exception error) {
                main.post(() -> { if (!isDestroyed()) toast(instructionError(error)); });
            }
        }), hide);
    }

    private void returnToAgenda() {
        var query = preferences.recentAgenda();
        var previous = preferences.agendaSelection();
        if (query == null || previous == null) { toast(AgendaSelection.NO_RETURN); return; }
        var template = previous.template() == null ? query : previous.template();
        showAgenda(InstructionPlan.queryOnly(preferences.ruleSnapshot(), template, AgendaSelection.RETURN), query, previous);
    }

    private void showAgenda(InstructionPlan plan) { showAgenda(plan, plan.query(), null); }

    private void showAgenda(InstructionPlan plan, AgendaQuery query, AgendaSelection prior) {
        showAgenda(plan, query, prior, prior == null && intakePage() && intakeReplyExpected);
    }

    private void showAgenda(InstructionPlan plan, AgendaQuery query, AgendaSelection prior, boolean inline) {
        dates.clear();
        displays.clear();
        long now = System.currentTimeMillis();
        var zone = ZoneId.systemDefault();
        var today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        var roster = CourseChatGroups.roster(this);
        var indexed = new LinkedHashMap<Long, Timeline.Point>();
        var refs = new LinkedHashMap<Long, AgendaSelection.Ref>();
        var entries = new LinkedHashMap<Long, ItemActions.Entry>();
        var facts = new ArrayList<AgendaQuery.Fact>();
        var names = query.usesApplicationTargets() ? preferences.appNoticeNames() : Map.<String, String>of();
        var resolution = AppAgenda.resolve(query, names, preferences.appQueryLinks());
        var active = resolution.query();
        var changes = active.usesActivity() ? store.agendaActivity() : java.util.Map.<Long, List<AgendaActivity>>of();
        var receipts = store.syncedReceipts();
        boolean scoped = active.usesTargets();
        for (var item : store.all()) {
            var point = point(item);
            indexed.put(item.id(), point);
            var originals = store.evidence(item.id());
            if (!originals.isEmpty()) {
                refs.put(item.id(), new AgendaSelection.Ref(item.id(), originals.get(0).key()));
                var entry = itemEntry(item, originals);
                if (entry != null) entries.put(item.id(), entry);
            } else {
                var ref = store.itemRef(item.id());
                if (ref != null) refs.put(item.id(), ref);
            }
            facts.add(agendaFact(item, point, roster, originals, scoped, names.keySet(), changes.getOrDefault(item.id(), List.of()),
                    receipts.getOrDefault(item.id(), Map.of())));
        }
        var results = active.results(facts, now, zone);
        for (var match : results) refs.computeIfPresent(match.fact().id(), (id, ref) -> ref.withActivity(match.activityKey()));
        var template = plan.query();
        var selection = new AgendaSelection(results.stream().map(match -> refs.get(match.fact().id())).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toList()), template);
        var habit = results.isEmpty() || prior != null ? null : AgendaHabits.candidate(plan);
        boolean suggest = false;
        try { suggest = preferences.rememberAgenda(query.anchor(today), selection, habit, today); }
        catch (Exception unavailable) { toast("无法保存最近查询。"); }
        renderQueryReturn();
        String summary = (prior != null && template.anchor(today).equals(query) ? template : query).summary();
        String sourceNote = resolution.note();
        if (inline) {
            var lines = new ArrayList<String>();
            lines.add(summary + " · " + results.size() + " 项");
            if (!sourceNote.isEmpty()) lines.add(sourceNote);
            if (results.isEmpty()) lines.add(active.emptyText(facts));
            for (var match : results.subList(0, Math.min(results.size(), 5))) {
                var found = match.fact();
                String details = match.caption(indexed.get(found.id()), today, zone);
                lines.add(found.displayTitle() + (details.isBlank() ? "" : "\n" + details));
            }
            var actions = new ArrayList<IntakeAction>();
            actions.add(new IntakeAction("查看完整结果", () -> showAgenda(plan, query, prior, false)));
            if (plan.hasRuleChanges()) actions.add(new IntakeAction("预览规则", () -> confirmPlan(plan)));
            intakeReply(String.join("\n\n", lines), actions);
            return;
        }
        var pane = dialogContent();
        ui.add(pane, ui.text(summary + " · " + results.size() + " 项", 13, ui.colors.muted(), false), 0);
        if (!sourceNote.isEmpty()) ui.add(pane, ui.text(sourceNote, 13, ui.colors.muted(), false), 8);
        var builder = new AlertDialog.Builder(this).setTitle("事项查询").setView(pane).setNegativeButton("关闭", null)
                .setNeutralButton("继续问", (dialog, action) -> instructionDialog());
        if (plan.hasRuleChanges()) builder.setPositiveButton("预览规则", (dialog, which) -> confirmPlan(plan));
        var dialog = builder.create();
        if (!resolution.intents().isEmpty()) ui.add(pane, ui.button(AppAgenda.LINK_APPLICATION, false,
                () -> linkAgendaApplication(dialog, resolution.intents(), () -> showAgenda(plan, query, prior))), 6);
        var save = ui.button(SavedAgendaQuery.SAVE, false, () -> saveAgendaQuery(template, ""));
        if (results.isEmpty()) {
            ui.add(pane, ui.text(active.emptyText(facts), 14, ui.colors.ink(), false), 9);
            ui.add(pane, save, 8);
            dialog.show();
            return;
        }
        var rows = new ArrayList<ItemEntryRow>();
        for (var match : results) {
            var found = match.fact();
            String details = match.caption(indexed.get(found.id()), today, zone);
            rows.add(new ItemEntryRow(found.displayTitle(), details, refs.get(found.id()), entries.get(found.id())));
        }
        var list = itemEntryList(rows, dialog, true, (view, index) -> openListedDetails(dialog, rows.get(index).ref(), true));
        pane.addView(list, new LinearLayout.LayoutParams(-1, ui.dp(Math.min(360, results.size() * 72))));
        if (suggest) {
            var actions = ui.row();
            actions.addView(save);
            ui.marginButton(actions, ui.button(AgendaHabits.SAVE, false, view -> suggestAgendaDefault(habit, view)));
            ui.add(pane, actions, 8);
        } else ui.add(pane, save, 8);
        dialog.show();
        if (prior != null) {
            var ids = results.stream().map(match -> match.fact().id()).collect(java.util.stream.Collectors.toList());
            int start = prior.returnIndex(ids, ref -> {
                var item = store.rememberedEntry(ref);
                return item == null ? -1 : item.id();
            }, now);
            list.setSelection(start);
        }
    }

    private void linkAgendaApplication(AlertDialog owner, List<AgendaSource> intents, Runnable refresh) {
        if (intents.size() == 1) {
            chooseAgendaApplication(owner, intents.get(0), refresh);
            return;
        }
        var labels = intents.stream().map(AgendaSource::label).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle(AppAgenda.LINK_APPLICATION)
                .setItems(labels, (dialog, index) -> chooseAgendaApplication(owner, intents.get(index), refresh))
                .setNegativeButton("取消", null).show();
    }

    private void chooseAgendaApplication(AlertDialog owner, AgendaSource source, Runnable refresh) {
        var choices = AppAgenda.linkChoices(preferences.appNoticeNames(), preferences.appNotices().keySet());
        var labels = new ArrayList<String>();
        labels.add(AppAgenda.AUTOMATIC_MATCH);
        choices.forEach(app -> labels.add(app.caption()));
        String previous = preferences.appQueryLinks().get(source.key());
        int[] selected = {previous == null ? 0 : -1};
        for (int index = 0; index < choices.size(); index++) if (choices.get(index).identity().equals(previous)) selected[0] = index + 1;
        var editor = new AlertDialog.Builder(this).setTitle("对应「" + source.label() + "」")
                .setSingleChoiceItems(labels.toArray(new String[0]), selected[0], (dialog, index) -> selected[0] = index)
                .setNegativeButton("取消", null).setNeutralButton("去汇入应用", (dialog, which) -> {
                    owner.dismiss();
                    composeInstruction(null, null, "汇入「" + source.label() + "」的");
                }).setPositiveButton("保存", null).show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int index = selected[0];
            if (index < 0) { toast("请选择本机应用。"); return; }
            try {
                preferences.linkQuerySource(source, index == 0 ? "" : choices.get(index - 1).identity());
                editor.dismiss();
                owner.dismiss();
                refresh.run();
            } catch (IllegalArgumentException | IllegalStateException failure) {
                toast("无法保存本机应用对应关系。请重新核对来源。");
            }
        });
    }

    private AgendaQuery.Fact agendaFact(InboxStore.Entry item, Timeline.Point point, CourseRoster roster, List<InboxStore.Evidence> originals,
                                        boolean scoped, Set<String> apps, List<AgendaActivity> changes, Map<ItemRules.Source, Long> syncedReceipts) {
        var origins = new ArrayList<AgendaQuery.Origin>();
        for (var record : originals) {
            var source = record.web() ? ItemRules.Source.WEB : ItemRules.Source.valueOf(record.source().name());
            origins.add(new AgendaQuery.Origin(source, record.context(), record.timestamp(),
                    scoped ? store.agendaReceipts(record, apps) : Map.of(),
                    source == ItemRules.Source.APP ? record.body() : ""));
        }
        return new AgendaQuery.Fact(item.id(), store.itemFacts(item, roster, point.deadline() ? point.day() : null, originals),
                title(item), origins, item.general().allDay() == null ? exactDate(item) : null,
                item.completedAt(), item.done(), item.submitted(),
                item.general().status() == GeneralItems.Status.CANCELLED, item.demo(),
                item.general().status() == GeneralItems.Status.SOURCE_MISSING, changes, syncedReceipts);
    }

    private void showAgendaReminder(AgendaReminder edit) {
        var selection = preferences.agendaSelection();
        if (selection == null) { toast(AgendaSelection.MISSING); return; }
        long now = System.currentTimeMillis();
        var targets = selection.targets(ref -> store.reminderTarget(ref, now)).stream().filter(edit::applies)
                .collect(java.util.stream.Collectors.toList());
        if (targets.isEmpty()) { toast("上次查到的事项中没有需要修改且截止时间明确的待办。"); return; }
        previewReminder(edit, targets);
    }

    private void previewReminder(AgendaReminder edit, List<AgendaReminder.Target> targets) {
        var rows = new ArrayList<String>();
        for (var target : targets) {
            rows.add(agendaItemTitle(target) + (target.kind() == Intake.Kind.SCHEDULE ? " · 开始 " : " · 截止 ")
                    + Reminders.date(target.due()));
        }
        previewAgendaAction("设置事项提醒", edit.description(), rows, "应用提醒", "已更新 " + targets.size() + " 项提醒",
                () -> store.applyReminder(targets, edit));
    }

    private void addDeadlineNotice(LinearLayout body, InboxStore.Entry entry, HomeworkDates.Date date) {
        String notice = DeadlinePresentation.reminderNotice(date, System.currentTimeMillis(), ZoneId.systemDefault());
        if (!notice.isEmpty()) ui.add(body, ui.text(notice, 12, ui.colors.muted(), false), 4);
        else addDetailReminder(body, entry);
    }

    private void addCorrectionAction(LinearLayout body, InboxStore.Entry entry) {
        if (entry.done() || entry.submitted() || !DeadlineEdit.eligible(entry.kind(), entry.general())) return;
        ui.add(body, ui.actionRow(ui.quietButton("校正截止时间", () -> {
            var target = store.deadlineTarget(entry.id());
            if (target == null) toast(AgendaSelection.STALE);
            else composeInstruction(target);
        })), 4);
    }

    private void addDetailReminder(LinearLayout body, InboxStore.Entry entry) {
        if (entry.done() || dateUnconfirmed(entry)) return;
        long now = System.currentTimeMillis();
        var times = store.reminderTimes(entry, preferences.reminderSettings(), itemRoster).stream()
                .filter(at -> at > now).map(Reminders::date).collect(java.util.stream.Collectors.toList());
        if (!times.isEmpty()) {
            String label = entry.demo() ? "示例提醒  " : "提醒时间  ";
            ui.add(body, ui.text(label + String.join("、", times), 12, ui.colors.muted(), false), 4);
        } else if (Integer.valueOf(0).equals(entry.reminderOverride())) {
            ui.add(body, ui.text("此事项的时间提醒已关闭", 12, ui.colors.muted(), false), 4);
        }
    }

    private void showAgendaStatus(AgendaStatus edit) {
        var selection = preferences.agendaSelection();
        if (selection == null) { toast(AgendaSelection.MISSING); return; }
        var targets = selection.targets(store::statusTarget).stream().filter(edit::applies)
                .collect(java.util.stream.Collectors.toList());
        if (targets.isEmpty()) { toast("上次查询的结果中没有可「" + edit.description() + "」的事项。"); return; }
        previewStatus(edit, targets);
    }

    private void previewStatus(AgendaStatus edit, List<AgendaStatus.Target> targets) {
        var rows = new ArrayList<String>();
        var refs = new ArrayList<AgendaSelection.Ref>();
        for (var target : targets) {
            rows.add(agendaItemTitle(target) + (target.due() == null ? "" : " · " + Reminders.date(target.due()))
                    + (target.sample() ? " · 示例" : ""));
            refs.add(target.ref());
        }
        String applied = edit.applied(targets.size());
        previewAgendaAction("处理事项", edit.description(), rows, edit.description(), applied, () -> {
            if (!store.applyStatus(targets, edit)) return false;
            openedId = -1;
            dayFilter = null;
            axisScroll = -1;
            inboxScroll = 0;
            render(false);
            return true;
        }, () -> offerUndo(applied, edit.undoLabel(), () -> undoStatus(refs, edit)));
    }

    private void previewAgendaAction(String heading, String description, List<String> rows, String confirm, String success,
                                     java.util.function.BooleanSupplier apply) {
        previewAgendaAction(heading, description, rows, confirm, success, apply, null);
    }

    private void previewAgendaAction(String heading, String description, List<String> rows, String confirm, String success,
                                     java.util.function.BooleanSupplier apply, Runnable appliedAction) {
        var body = dialogContent();
        ui.add(body, ui.text(description + " · " + rows.size() + " 项", 14, ui.colors.ink(), true), 0);
        for (String row : rows) ui.add(body, ui.text(row, 14, ui.colors.ink(), false), 7);
        new AlertDialog.Builder(this).setTitle(heading).setView(scrollDialog(body)).setNegativeButton("取消", null)
                .setPositiveButton(confirm, (dialog, action) -> {
                    try {
                        if (!apply.getAsBoolean()) { toast(AgendaSelection.STALE); return; }
                        if (appliedAction != null) appliedAction.run();
                        else toast(success);
                    } catch (RuntimeException unavailable) { toast("无法保存这次更改，请重试。"); }
                }).show();
    }

    private InboxStore.Entry openedItem() {
        var opened = preferences.recentlyOpened();
        return opened == null || !opened.recent(System.currentTimeMillis()) ? null : store.rememberedEntry(opened.ref());
    }

    private InboxStore.Entry discussedItem(AgendaSelection.Opened reference) {
        return reference == null || !reference.recent(System.currentTimeMillis()) ? null : store.rememberedEntry(reference.ref());
    }

    private void instructionMemory(Runnable cleared) {
        var memory = preferences.ruleSnapshot().memory();
        var previous = preferences.recentAgenda();
        var opened = openedItem();
        var discussion = preferences.discussion();
        var discussed = discussion == null ? null : discussedItem(discussion.item());
        String summary = memory.summary(previous, opened == null ? "" : title(opened),
                discussed == null ? "" : discussion.summary(title(discussed)));
        var body = dialogContent();
        var text = ui.text(summary, 14, ui.colors.ink(), false);
        text.setTextIsSelectable(true);
        var builder = new AlertDialog.Builder(this).setTitle("汇入 · 记忆").setView(scrollDialog(body)).setNegativeButton("完成", null);
        if (!memory.notes().isEmpty()) builder.setNeutralButton("忘记一条", (view, action) -> new AlertDialog.Builder(this)
                .setTitle("选择要忘记的长期记忆").setNegativeButton("取消", null)
                .setItems(memory.notes().toArray(new String[0]), (picker, which) ->
                        editInstructionMemory(new InstructionMemory.NoteEdit(true, memory.notes().get(which))))
                .show());
        if (!memory.isEmpty() || previous != null || preferences.recentlyOpened() != null || preferences.recentlyDiscussed() != null)
            builder.setPositiveButton("清除记忆", (view, action) -> new AlertDialog.Builder(this)
                .setTitle("清除记忆").setMessage(InstructionMemory.CLEAR_PROMPT).setNegativeButton("取消", null)
                .setPositiveButton("清除记忆", (confirm, which) -> executor.execute(() -> {
                    try {
                        preferences.clearInstructionMemory();
                        main.post(() -> {
                            if (isDestroyed()) return;
                            cleared.run();
                            renderQueryReturn();
                            toast("记忆已清除。");
                        });
                    } catch (IllegalStateException unavailable) {
                        main.post(() -> { if (!isDestroyed()) toast(unavailable.getMessage()); });
                    }
                })).show());
        var dialog = builder.create();
        if (!memory.savedQueries().isEmpty()) ui.add(body, ui.button(SavedAgendaQuery.LIST, false, () -> {
            dialog.dismiss();
            showSavedQueries();
        }), 0);
        ui.add(body, text, memory.savedQueries().isEmpty() ? 0 : 9);
        dialog.show();
    }

    private void saveAgendaQuery(AgendaQuery query, String initial) {
        var body = dialogContent();
        var shareable = AppAgenda.shareable(query, preferences.appNoticeNames());
        var share = new android.widget.CheckBox(this);
        share.setText(SavedAgendaQuery.SHARE_APPLICATION_QUERY);
        ui.add(body, ui.text(query.summary(), 13, ui.colors.muted(), false), 0);
        var name = field(SavedAgendaQuery.NAME_HINT, initial, 1);
        name.setSelection(name.length());
        ui.add(body, name, 7);
        if (shareable != null && !shareable.equals(query)) ui.add(body, share, 4);
        var editor = new AlertDialog.Builder(this).setTitle(SavedAgendaQuery.SAVE).setView(body)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                var entry = new SavedAgendaQuery(name.getText().toString(), share.isChecked() ? shareable : query);
                var previous = preferences.ruleSnapshot().memory().savedQuery(entry.name());
                if (previous != null && !previous.equals(entry)) {
                    new AlertDialog.Builder(this).setTitle(SavedAgendaQuery.REPLACE).setMessage(entry.replacement(previous))
                            .setNegativeButton("取消", null).setPositiveButton("替换", (dialog, which) -> editAgendaQuery(previous, entry, editor)).show();
                } else editAgendaQuery(previous, entry, editor);
            } catch (IllegalArgumentException invalid) { name.setError(invalid.getMessage()); }
        });
    }

    private void showSavedQueries() {
        var choices = preferences.ruleSnapshot().memory().savedQueries();
        if (choices.isEmpty()) { toast(SavedAgendaQuery.MISSING); return; }
        new AlertDialog.Builder(this).setTitle(SavedAgendaQuery.LIST).setNegativeButton("关闭", null)
                .setItems(choices.stream().map(SavedAgendaQuery::name).toArray(String[]::new), (dialog, index) -> {
                    var selected = choices.get(index);
                    new AlertDialog.Builder(this).setTitle(selected.name()).setMessage(selected.query().summary())
                            .setNegativeButton("关闭", null).setNeutralButton("移除", (view, action) ->
                                    new AlertDialog.Builder(this).setTitle(SavedAgendaQuery.REMOVE).setMessage(selected.caption())
                                            .setNegativeButton("取消", null)
                                            .setPositiveButton("移除", (confirmation, which) -> editAgendaQuery(selected, null, null)).show())
                            .setPositiveButton("打开查询", (view, action) -> {
                                var snapshot = preferences.ruleSnapshot();
                                var latest = snapshot.memory().savedQuery(selected.name());
                                if (latest == null) toast(SavedAgendaQuery.STALE);
                                else showAgenda(InstructionPlan.queryOnly(snapshot, latest.query(), latest.name()));
                            }).show();
                }).show();
    }

    private void editAgendaQuery(SavedAgendaQuery previous, SavedAgendaQuery updated, AlertDialog editor) {
        if (editor != null) editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        executor.execute(() -> {
            String failure = null;
            try { preferences.editSavedQuery(previous, updated); }
            catch (Exception error) { failure = instructionError(error); }
            String message = failure;
            main.post(() -> {
                if (isDestroyed()) return;
                if (editor != null && editor.isShowing()) {
                    if (message == null) editor.dismiss();
                    else editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                }
                toast(message != null ? message : updated == null ? SavedAgendaQuery.REMOVED : SavedAgendaQuery.SAVED);
            });
        });
    }

    private void previewSavedQuery(SavedAgendaQuery previous, SavedAgendaQuery updated) {
        if (previous.equals(updated)) {
            toast(SavedQueryEdit.UNCHANGED);
            return;
        }
        new AlertDialog.Builder(this).setTitle(SavedQueryEdit.PREVIEW).setMessage(updated.replacement(previous))
                .setNegativeButton("取消", null)
                .setPositiveButton(SavedQueryEdit.APPLY, (dialog, which) -> editAgendaQuery(previous, updated, null)).show();
    }

    private void editInstructionMemory(InstructionMemory.NoteEdit edit) {
        executor.execute(() -> {
            String result;
            try { result = preferences.editInstructionMemory(edit); }
            catch (Exception error) { result = instructionError(error); }
            String message = result;
            main.post(() -> { if (!isDestroyed()) toast(message); });
        });
    }

    private void stopChatRule() {
        var current = preferences.rule();
        var targets = ChatGroups.stopTargets(current);
        if (targets.isEmpty()) return;
        var labels = targets.stream().map(ChatGroups.StopTarget::summary).toArray(String[]::new);
        ui.styleSettingsDialog(new AlertDialog.Builder(this).setTitle("停止一条群聊汇入").setItems(labels, (dialog, which) ->
                confirmPlan(InstructionPlan.intakeOnly(preferences.ruleSnapshot(), ModelRules.Draft.stopping(current, targets.get(which)), "")))
                .setNegativeButton("取消", null).show());
    }

    private String previewIntake(ModelRules.Draft draft, IntakeConnections.Setup initial) {
        var plan = initial.connections();
        String website = plan.feedPreview().isEmpty() ? "" :
                "网页汇入 · " + (plan.web() ? "确认后读取\n" : "确认后保存范围\n") + plan.feedPreview();
        if (draft == null) return website;
        var previews = new ArrayList<String>();
        for (var candidate : draft.suggestions()) {
            previews.add(candidate.preview());
        }
        boolean stopping = draft.stop() != null;
        String summary = stopping ? draft.stop().summary() + "\n\n已收录事项会保留，其他规则继续生效。" :
                "来源接通后，EasyDDL会持续收集符合范围的信息。\n\n" + ruleSummary(initial.rule())
                + (initial.rule().currentQqCourses() ? "\n\n使用国科大在线课程目录核对系统通知中的 QQ 群。" : "");
        if (plan.course() == IntakeConnections.Course.CHAOXING && !Provider.CHAOXING.active()) {
            summary += "\n\n" + IntakeConnections.CHAOXING_PAUSED;
        }
        String merge = stopping ? "" : IntakeConnections.homeworkMergeSummary(initial.rule());
        if (!merge.isEmpty()) summary += "\n\n" + merge;
        return summary + (website.isEmpty() ? "" : "\n\n" + website)
                + (previews.isEmpty() ? "" : "\n\n建议的公开网页 · 确认后验证\n" + String.join("\n\n", previews));
    }

    private void confirmPlan(InstructionPlan plan) {
        confirmPlan(plan, null);
    }

    private void removeItemRule() {
        var before = preferences.ruleSnapshot();
        var choices = before.items().removableActions(before.applications());
        if (choices.isEmpty()) return;
        String[] labels = choices.stream().map(ItemRules.ActionRemoval::label).toArray(String[]::new);
        ui.styleSettingsDialog(new AlertDialog.Builder(this).setTitle(ItemRules.REMOVE_ACTION)
                .setItems(labels, (dialog, index) -> confirmPlan(new InstructionPlan(before, null, "",
                        before.items().remove(choices.get(index)))))
                .setNegativeButton("取消", null).show());
    }

    private void confirmPlan(InstructionPlan plan, IntakeProbe.Sample sample) {
        confirmPlan(plan, sample, List.of());
    }

    private void confirmPlan(InstructionPlan plan, IntakeProbe.Sample sample, List<AppNotice.Change> apps) {
        if (!preferences.ruleSnapshot().equals(plan.before())) { toast("规则设置已变化，请重新生成。"); return; }
        IntakeConnections.Setup setup;
        try { setup = plan.prepare(!apps.isEmpty()); }
        catch (IllegalArgumentException invalid) { toast(invalid.getMessage()); return; }
        if (setup == null && !plan.changesItems()) { toast("事项规则已是此设置。"); return; }
        var sections = new ArrayList<String>();
        if (!apps.isEmpty()) sections.add(AppNotice.previewSummary(apps, true));
        var course = setup != null && (setup.connections().web() || setup.connections().needsCalendarAddress())
                ? IntakeConnections.Course.NONE : IntakeConnections.courseAddition(plan.intakeText());
        var overview = apps.isEmpty() && intakePage() && sample == null ? IntakeOverview.of(plan, setup) : null;
        if (setup != null) {
            String preview = overview == null ? plan.addressPreview(setup) : overview.details(setup.rule());
            if (preview.isEmpty()) preview = course == IntakeConnections.Course.NONE ? previewIntake(plan.intake(), setup)
                    : IntakeConnections.courseAdditionPreview(course, setup.rule());
            if (!preview.isEmpty()) sections.add(preview);
            if (plan.intake() == null) {
                String groups = plan.chatFilterPreview(setup);
                if (!groups.isEmpty()) sections.add(groups);
            }
        }
        if (plan.group() != null) {
            String hint = plan.group().exclusive(setup.rule()) ?
                    "\n该群使用专属范围。该平台通过带群标识的通知汇入。" : "";
            sections.add("群聊汇入\n" + plan.group().preview() + hint);
        }
        IntakeProbe.Report original = null;
        if (plan.adjustment() != null) {
            var adjustment = plan.adjustment();
            sections.add(adjustment.preview());
            var target = adjustment.target();
            if (!target.group().isEmpty() && setup.rule().hasExclusiveChatScope(target.source())
                    && !plan.before().intake().hasExclusiveChatScope(target.source())) {
                sections.add("该群使用专属范围。该平台通过带群标识的通知汇入。");
            }
            long now = System.currentTimeMillis();
            var zone = ZoneId.systemDefault();
            var patterns = preferences.homeworkPatterns();
            original = store.probe(sample, plan.before().intake(), plan.before().feeds(), patterns, now, zone, List.of());
            var proposed = store.probe(sample, setup.rule(), setup.feeds(), patterns, now, zone, List.of());
            sections.add(adjustment.samplePreview(original, proposed));
        }
        if (plan.changesItems()) sections.add((sections.isEmpty() ? "" : "事项规则\n") + previewItemRules(plan.before().items(), plan.items()));
        boolean stopping = plan.stoppingOnly();
        String heading = setup == null ? "应用事项规则" : plan.changesItems() ? "确认规则" : stopping ? "确认停止汇入" : "确认汇入范围";
        var examples = stopping || plan.adjustment() != null ? null : new IntakeExamples(plan.before().intake(), plan.before().feeds(),
                setup == null ? plan.before().intake() : setup.rule(), setup == null ? plan.before().feeds() : setup.feeds(), apps);
        if (intakePage() && sample == null && original == null) {
            // A plan in this composer is not applied yet. Keep the submitted user text
            // as its draft until confirmation, even if the user briefly changes pages.
            if (intakeReplyExpected && !intakeConversation.latestMessage().isBlank()) {
                intakeDraft = intakeConversation.latestMessage();
                localIntakeDraft.edited(intakeDraft);
            }
            intakePreview = new IntakePreview(intakeDraft, overview, List.copyOf(sections), examples,
                    () -> applyIntakePlan(plan, setup, course, apps));
            intakeReply(INTAKE_PREVIEW_READY, List.of());
            revealIntakePreview();
            return;
        }
        var dialog = intakeReview(heading, String.join("\n\n", sections), examples)
                .setNegativeButton("取消", null).setPositiveButton("应用", (window, which) -> applyIntakePlan(plan, setup, course, apps));
        if (original != null) {
            var match = original.match();
            dialog.setNeutralButton("继续修改", (window, action) ->
                    editProbeScope(sample, match, plan.requirement(), plan.adjustment().target().index()));
        }
        dialog.show();
    }

    private void applyIntakePlan(InstructionPlan plan, IntakeConnections.Setup setup, IntakeConnections.Course course) {
        applyIntakePlan(plan, setup, course, List.of());
    }

    private void applyIntakePlan(InstructionPlan plan, IntakeConnections.Setup setup, IntakeConnections.Course course, List<AppNotice.Change> apps) {
        applyIntakePlan(plan, setup, course, apps, null);
    }

    private void previewApplicationDeadline(AppDeadlineRequest request,
                                             AppDeadlineLearning.Suggestion suggestion, InstructionPlan plan) {
        var summary = dialogContent();
        ui.add(summary, ui.text(request.preview(suggestion), 15, ui.colors.ink(), false), 0);
        new AlertDialog.Builder(this).setTitle("确认截止规则").setView(scrollDialog(summary)).setNegativeButton("取消", null)
                .setPositiveButton("应用规则", (dialog, which) -> applyIntakePlan(plan, null, IntakeConnections.Course.NONE, List.of(),
                        () -> suggestion.equals(store.suggestApplicationDeadline(request, System.currentTimeMillis())))).show();
    }

    private void applyIntakePlan(InstructionPlan plan, IntakeConnections.Setup setup, IntakeConnections.Course course,
                                 List<AppNotice.Change> apps, java.util.function.BooleanSupplier evidenceCurrent) {
        if (!actions.begin(INTAKE_APPLY)) return;
        executor.execute(() -> {
            try {
                if (evidenceCurrent != null && !evidenceCurrent.getAsBoolean()) {
                    main.post(() -> {
                        if (isDestroyed() || isFinishing()) return;
                        finishIntakePreview(AppDeadlineRequest.STALE);
                        toast(AppDeadlineRequest.STALE);
                    });
                    return;
                }
                boolean applied = preferences.applyPlan(plan, setup, apps);
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    finishIntakePreview(applied ? setup == null ? "事项规则已应用。" : "汇入规则已应用。" : "汇入范围已变化，请重新核对。");
                    if (!applied) { toast("汇入范围已变化，请重新核对。"); return; }
                    if (setup == null) {
                        Reminders.schedule(this);
                        render(true);
                        toast("事项规则已应用。");
                        return;
                    }
                    String message = course != IntakeConnections.Course.NONE ? ""
                            : plan.changesItems() ? "规则已应用。" : "汇入规则已更新";
                    ruleChanged(plan.before().intake(), setup.rule(), message);
                    if (!apps.isEmpty()) refreshNotificationConnection();
                    if (!plan.stoppingOnly()) {
                        if (apps.isEmpty() && course != IntakeConnections.Course.NONE && !intakePage()) openAddedCourse(course);
                        else connectIntakeSources(apps.isEmpty() ? setup.connections() : setup.connections().withNotifications(), plan.awaitsWebAddress());
                    }
                });
            } catch (Exception invalid) {
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    finishIntakePreview("无法保存规则，请重试。");
                    toast("无法保存规则，请重试。");
                });
            } finally {
                actions.end(INTAKE_APPLY);
            }
        });
    }

    private void finishIntakePreview(String message) {
        if (!applyingIntakePreview) return;
        applyingIntakePreview = false;
        intakeConversation.reply(message);
        if (intakePage()) {
            render(true);
            followIntakeEnd();
        }
    }

    private void ruleChanged(Intake.Rule previous, Intake.Rule proposal) {
        ruleChanged(previous, proposal, "汇入规则已更新");
    }

    private void openCourseCoverage(Provider provider) {
        var rule = preferences.rule();
        if (courses.tracksAssignments(rule, provider) || CourseSync.rosterOnly(rule, provider)) {
            LinkRouter.connect(this, provider);
            return;
        }
        addCourseHomework(IntakeConnections.Course.valueOf(provider.name()));
    }

    private void addCourseHomework(IntakeConnections.Course course) {
        if (course == IntakeConnections.Course.CHAOXING && !Provider.CHAOXING.active()) {
            if (intakeOpen) intakeReply(IntakeConnections.CHAOXING_PAUSED, List.of());
            else toast(IntakeConnections.CHAOXING_PAUSED);
            return;
        }
        if (course == IntakeConnections.Course.CHOOSE) {
            chooseCourse("选择要汇入作业的平台", provider -> addCourseHomework(IntakeConnections.Course.valueOf(provider.name())));
            return;
        }
        var plan = InstructionPlan.local(IntakeConnections.courseAdditionInstruction(course), preferences.ruleSnapshot());
        applyIntakePlan(plan, plan.prepare(), course);
    }

    private void chooseCourse(String heading, java.util.function.Consumer<Provider> selected) {
        if (COURSE_PLATFORMS.size() == 1) { selected.accept(COURSE_PLATFORMS.get(0)); return; }
        var labels = COURSE_PLATFORMS.stream().map(provider -> provider.label).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle(heading).setItems(labels, (dialog, index) -> selected.accept(COURSE_PLATFORMS.get(index)))
                .setNegativeButton("取消", null).show();
    }

    private void openAddedCourse(IntakeConnections.Course course) {
        if (course == IntakeConnections.Course.NONE) return;
        if (course == IntakeConnections.Course.CHOOSE) {
            var known = COURSE_PLATFORMS.stream().filter(courses::hasSession).collect(java.util.stream.Collectors.toList());
            if (known.size() == 1) { LinkRouter.connect(this, known.get(0)); return; }
            chooseCourse("连接课程平台", provider -> LinkRouter.connect(this, provider));
            return;
        }
        LinkRouter.connect(this, course == IntakeConnections.Course.UCAS ? Provider.UCAS : Provider.CHAOXING);
    }

    private void ruleChanged(Intake.Rule previous, Intake.Rule proposal, String message) {
        boolean courseScopeChanged = !CourseProgress.scope(previous).equals(CourseProgress.scope(proposal));
        if (courseScopeChanged) {
            if (courseDiscovery != null) {
                courseDiscovery.close();
                courseDiscovery = null;
                checkingCourse = null;
            }
            CourseSyncJob.schedule(this);
        }
        replayNotificationsAfterRules(previous, proposal);
        Reminders.schedule(this);
        HomeworkLearningJob.request(this);
        WebFeedJob.schedule(this, false);
        render(true);
        if (!message.isEmpty()) toast(message);
    }

    private List<IntakeAction> intakeConnectionActions(IntakeFollowUp.Reply reply) {
        var actions = new ArrayList<IntakeAction>();
        for (var step : reply.steps()) actions.add(switch (step) {
            case SIGN_IN -> new IntakeAction("登录国科大在线", () -> LinkRouter.connect(this, Provider.UCAS), true);
            case ALLOW -> new IntakeAction("授权通知访问", this::enableCapture);
            case ENABLE -> new IntakeAction("开启通知采集", this::enableCapture);
            case RECONNECT -> new IntakeAction("重新接入通知", this::enableCapture);
            case FEED -> new IntakeAction(PendingWebAddress.FILL, this::manageFeeds);
            case ADDRESS -> new IntakeAction(PendingWebAddress.FILL, () -> editSourceAddress(false));
            case CALENDAR -> new IntakeAction(InstructionPlan.CALENDAR_ADDRESS, () -> editSourceAddress(true));
            case EXAMPLE -> new IntakeAction("填入示例", () -> fillIntake(InstructionPlan.INTAKE_EXAMPLE));
            case CHECK -> new IntakeAction("检查全部", () -> { openSourcesPage(); checkAllSources(); });
            case SOURCES -> new IntakeAction("查看来源", this::openSourcesPage);
        });
        return List.copyOf(actions);
    }

    private void connectIntakeSources(IntakeConnections plan, boolean awaitsWebAddress) {
        var next = IntakeFollowUp.from(plan, awaitsWebAddress);
        if (intakePage() && intakeReplyExpected && !intakeConversation.isEmpty()) {
            intakeFollowUp = next;
            render(true);
            followIntakeEnd();
            return;
        }
        var current = next.current(this, preferences, courses, notificationSourcesConfigured(preferences.rule()));
        var actions = intakeConnectionActions(current);
        if (actions.isEmpty()) return;
        if (intakePage()) { intakeReply(current.text(), actions); return; }
        var content = dialogContent();
        var dialog = new AlertDialog.Builder(this).setTitle("接入信息源").setView(content).setNegativeButton("关闭", null).create();
        for (var action : actions) ui.add(content, ui.button(action.label(), false, () -> {
            dialog.dismiss();
            action.action().run();
        }), 6);
        dialog.show();
    }

    private void editSourceAddress(boolean calendar) {
        var snapshot = preferences.ruleSnapshot();
        if (calendar) {
            if (snapshot.calendarAddressPending()) showSourceAddress(snapshot, null);
        } else choosePendingWebAddress(snapshot, selected -> showSourceAddress(snapshot, selected));
    }

    private void choosePendingWebAddress(InstructionPlan.Snapshot snapshot, java.util.function.Consumer<PendingWebAddress.Entry> chosen) {
        var entries = snapshot.pendingWebAddresses();
        if (entries.size() == 1) chosen.accept(entries.get(0));
        if (entries.size() < 2) return;
        var labels = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) labels[i] = entries.get(i).choice(i);
        new AlertDialog.Builder(this).setTitle("选择待接入的网页").setItems(labels, (dialog, which) -> chosen.accept(entries.get(which)))
                .setNegativeButton("取消", null).show();
    }

    private void showSourceAddress(InstructionPlan.Snapshot snapshot, PendingWebAddress.Entry selected) {
        boolean calendar = selected == null;
        var content = dialogContent();
        var input = field("https://", "", 1);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        ui.formField(content, calendar ? "日历地址" : "网页或 RSS 地址", input, 0);
        if (!calendar) ui.add(content, ui.text(selected.scope().summary(), CAPTION_SIZE, ui.colors.muted(), false), SPACING_SMALL);
        var dialog = new AlertDialog.Builder(this).setTitle(calendar ? InstructionPlan.CALENDAR_ADDRESS : PendingWebAddress.FILL).setView(scrollDialog(content))
                .setNegativeButton("取消", null).setPositiveButton(calendar ? "接入日历" : "接入网页", null).create();
        dialog.show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                var plan = calendar ? InstructionPlan.resumeCalendar(input.getText().toString(), snapshot)
                        : InstructionPlan.resumeWebAddress(input.getText().toString(), snapshot, selected);
                var setup = plan.prepare();
                dialog.dismiss();
                applyIntakePlan(plan, setup, IntakeConnections.Course.NONE);
            } catch (IllegalArgumentException invalid) { input.setError(invalid.getMessage()); }
        });
    }

    private void manageFeeds() {
        var urls = preferences.webFeeds();
        var content = dialogContent();
        var input = field("每行一个 HTTPS 网页或日历地址", String.join("\n", urls), 4);
        ui.formField(content, "网页与日历地址", input, 0);
        var lines = WebFeedJob.checks(this).describe(urls, preferences.rule(), Reminders::date);
        if (!lines.isEmpty()) {
            var checks = ui.column();
            ui.add(checks, ui.text(String.join("\n", lines), CAPTION_SIZE, ui.colors.muted(), false), 0);
            addSettingsDisclosure(content, "网页检查详情", checks);
        }
        var dialog = new AlertDialog.Builder(this).setTitle("网页汇入").setView(scrollDialog(content))
                .setNegativeButton("取消", null).setNeutralButton("立即更新", (popup, which) -> requestFeedUpdate())
                .setPositiveButton("保存并更新", null).show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                var feeds = FeedReader.addresses(input.getText().toString());
                view.setEnabled(false);
                executor.execute(() -> {
                    try {
                        preferences.saveWebFeeds(feeds);
                        main.post(() -> {
                            if (isDestroyed() || isFinishing()) return;
                            dialog.dismiss();
                            if (feeds.isEmpty()) WebFeedJob.schedule(this, false);
                            else requestFeedUpdate();
                            render(true);
                        });
                    } catch (IllegalArgumentException | IllegalStateException invalid) {
                        main.post(() -> {
                            if (!dialog.isShowing()) return;
                            view.setEnabled(true);
                            input.setError(invalid.getMessage());
                        });
                    }
                });
            } catch (IllegalArgumentException invalid) { input.setError(invalid.getMessage()); }
        });
    }

    private void managePendingWebsites() {
        var waiting = preferences.pendingWebsites();
        if (waiting.isEmpty()) return;
        boolean enabled = preferences.rule().sources().contains(Intake.Source.IMPORT);
        var content = dialogContent();
        var dialog = new AlertDialog.Builder(this).setTitle("待接入网页").setNegativeButton("关闭", null).create();
        for (var site : waiting) {
            if (content.getChildCount() > 0) ui.line(content, SPACING_MEDIUM);
            var source = ui.column();
            ui.add(source, ui.text(site.summary(enabled, Reminders::date), 14, ui.colors.ink(), true), 0);
            ui.add(source, ui.text(FeedChecks.label(site.candidate().address()), 12, ui.colors.muted(), false), 3);
            var actions = ui.actionRow();
            actions.addView(ui.button(PendingWebsites.CORRECT_ADDRESS, true, () -> {
                dialog.dismiss();
                correctPendingWebsite(site);
            }));
            if (enabled) actions.addView(ui.quietButton("重试", () -> editPendingWebsite(dialog, site.id(), true)));
            actions.addView(ui.quietButton("移除", () -> editPendingWebsite(dialog, site.id(), false)));
            ui.add(source, actions, 4);
            ui.add(content, source, 10);
        }
        dialog.setView(scrollDialog(content));
        dialog.show();
        ui.styleSettingsDialog(dialog);
    }

    private void correctPendingWebsite(PendingWebsites.Pending site) {
        var candidate = site.candidate();
        var content = dialogContent();
        ui.add(content, ui.text(candidate.publisher() + " · " + candidate.scope().summary(), 14, ui.colors.ink(), true), 0);
        var input = field("https://", candidate.address(), 1);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSelectAllOnFocus(true);
        ui.formField(content, "公开官网或栏目的 HTTPS 地址", input, SPACING_MEDIUM);
        var dialog = new AlertDialog.Builder(this).setTitle(PendingWebsites.CORRECT_ADDRESS).setView(scrollDialog(content))
                .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                var plan = InstructionPlan.correctWebsiteAddress(input.getText().toString(), preferences.ruleSnapshot(), site.id());
                dialog.dismiss();
                applyIntakePlan(plan, plan.prepare(), IntakeConnections.Course.NONE);
            } catch (IllegalArgumentException invalid) { input.setError(invalid.getMessage()); }
        });
    }

    private void editPendingWebsite(AlertDialog dialog, String id, boolean retry) {
        try { preferences.editPendingWebsite(id, retry); }
        catch (IllegalStateException unavailable) { toast(unavailable.getMessage()); return; }
        WebFeedJob.scheduleVerification(this, false);
        dialog.dismiss();
        render(true);
    }

    private void requestFeedUpdate() {
        var feeds = preferences.webFeeds();
        if (feeds.isEmpty()) toast("请先添加网页源或日历地址。");
        else if (preferences.rule().activeWebFeeds(feeds).isEmpty()) toast("目前没有启用的更新源。");
        else toast(WebFeedJob.schedule(this, true) ? "已安排网页更新" : "暂时无法安排网页更新");
    }

    private static String sourceName(Intake.Source source) {
        return source == Intake.Source.IMPORT ? "网页 / 导入" : source.label;
    }

    private void editRule() {
        Intake.Rule current = preferences.rule();
        LinearLayout content = dialogContent();
        if (!current.scopes().isEmpty()) ui.add(content, ui.text("修改来源、类别或关键词后，会统一收录范围。各来源的排除词继续生效。", 12, ui.colors.muted(), false), 0);
        ui.add(content, settingsHeading("自动采集来源", SECTION_SIZE), SPACING_SMALL);
        List<CheckBox> sourceChecks = new ArrayList<>();
        var standardSources = List.copyOf(Intake.Source.standard());
        for (Intake.Source source : standardSources) {
            String name = source == Intake.Source.CHAOXING ? current.courseSourceLabel() : sourceName(source);
            CheckBox check = check(name, current.sources().contains(source));
            sourceChecks.add(check);
        }
        addSettingsChoices(content, sourceChecks);
        ui.line(content, SPACING_SMALL);
        ui.add(content, settingsHeading("自动收录类型", SECTION_SIZE), SPACING_MEDIUM);
        List<CheckBox> kindChecks = new ArrayList<>();
        for (Intake.Kind kind : KINDS) {
            CheckBox check = check(kind.label, current.kinds().contains(kind));
            kindChecks.add(check);
        }
        addSettingsChoices(content, kindChecks);
        ui.line(content, SPACING_SMALL);
        ui.add(content, settingsHeading("提醒", BODY_SIZE), SPACING_MEDIUM);
        EditText hours = field("提前小时数，0 表示关闭", Integer.toString(current.reminderHours()), 1);
        hours.setInputType(InputType.TYPE_CLASS_NUMBER);
        ui.formField(content, "截止前的提醒小时数", hours, SPACING_SMALL);
        ui.add(content, ui.text("填 0 关闭提前提醒。", CAPTION_SIZE, ui.colors.muted(), false), 4);
        CheckBox changed = check("确认改期后提醒", current.notifyChanges());
        ui.add(content, changed, 3);
        ui.line(content, SPACING_SMALL);
        ui.add(content, settingsHeading("关键词", BODY_SIZE), SPACING_MEDIUM);
        EditText keywords = field("例如：高数、项目协作", String.join("、", current.keywords()), 1);
        ui.formField(content, "收录词 · 留空时不限", keywords, SPACING_SMALL);
        EditText excluded = field("例如：推广、拼团", String.join("、", current.excludedKeywords()), 1);
        ui.formField(content, "通用排除词 · 任一匹配即跳过", excluded, SPACING_MEDIUM);
        CheckBox clearAdditions = check("清除追加的群聊范围", false);
        if (!current.chatAdditions().isEmpty()) ui.add(content, clearAdditions, 3);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("编辑汇入规则").setView(scrollDialog(content))
                .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int offset;
            try {
                offset = Integer.parseInt(hours.getText().toString());
                if (offset < 0 || offset > 168) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                hours.setError("输入 0 到 168 小时。");
                return;
            }
            EnumSet<Intake.Source> sources = EnumSet.noneOf(Intake.Source.class);
            EnumSet<Intake.Kind> kinds = EnumSet.noneOf(Intake.Kind.class);
            for (int i = 0; i < sourceChecks.size(); i++) if (sourceChecks.get(i).isChecked()) sources.add(standardSources.get(i));
            for (int i = 0; i < kindChecks.size(); i++) if (kindChecks.get(i).isChecked()) kinds.add(KINDS[i]);
            if (kinds.isEmpty()) {
                toast("请至少选择一个收录类型。");
                return;
            }
            try {
                var filter = Intake.keywords(keywords.getText().toString());
                var exclusions = Intake.keywords(excluded.getText().toString());
                var edit = preferences.editCommon(sources, kinds, offset, changed.isChecked(), filter, exclusions, clearAdditions.isChecked());
                dialog.dismiss();
                ruleChanged(edit.before(), edit.after());
            } catch (IllegalArgumentException invalid) {
                keywords.setError(invalid.getMessage());
            }
        });
    }

    private void addSettingsChoices(LinearLayout content, List<CheckBox> checks) {
        var config = getResources().getConfiguration();
        boolean twoColumns = config.screenWidthDp >= 360 && config.fontScale <= 1.2f;
        if (!twoColumns) {
            for (var choice : checks) ui.add(content, choice, 0);
            return;
        }
        for (int index = 0; index < checks.size(); index += 2) {
            var row = ui.row();
            ui.weight(row, checks.get(index));
            ui.weight(row, index + 1 < checks.size() ? checks.get(index + 1) : new View(this));
            ui.add(content, row, 0);
        }
    }

    private void configureModel() { showModelSettings(null); }

    private void showModelSettings(Runnable returnToDraft) {
        ModelClient.Configuration config = model.configuration();
        LinearLayout content = dialogContent();
        EditText url = field("HTTPS 地址，例如 https://服务商域名/v1", config.url(), 1);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText name = field("模型名称", config.model(), 1);
        String keyHint = "API Key（如服务端需要）";
        EditText key = field(model.usesSavedKey(config.url()) ? "此地址已有 API Key" : keyHint, "", 1);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setSaveEnabled(false);
        ui.formField(content, "接口地址", url, 0);
        ui.formField(content, "模型名称", name, SPACING_MEDIUM);
        ui.formField(content, "API Key", key, SPACING_MEDIUM);
        ui.add(content, ui.text("支持 Chat Completions 接口。更换接口地址时请重新填写 API Key。", CAPTION_SIZE, ui.colors.muted(), false), SPACING_SMALL);
        var state = ui.text(ModelConnection.TEST_HINT, CAPTION_SIZE, ui.colors.muted(), false);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var test = ui.button(ModelConnection.TEST, false, (View.OnClickListener) null);
        var discover = ui.quietButton("获取模型列表", (View.OnClickListener) null);
        ui.line(content, SPACING_LARGE);
        ui.add(content, ui.actionRow(test, discover), SPACING_SMALL);
        var status = ui.panel(ui.colors.rail());
        status.setBackground(ui.shape(ui.colors.rail(), ui.colors.rail(), BUTTON_RADIUS));
        ui.add(status, state, 0);
        ui.add(content, status, 4);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("配置模型").setView(scrollDialog(content)).setNegativeButton("取消", null)
                .setNeutralButton("清除配置", null).setPositiveButton("保存", null).show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> ui.styleSettingsDialog(new AlertDialog.Builder(this)
                .setTitle("清除模型配置？").setMessage("会移除本机保存的接口地址、模型名称和 API Key。")
                .setNegativeButton("取消", null).setPositiveButton("清除", (prompt, which) -> {
                    model.clear();
                    dialog.dismiss();
                    render(true);
                }).show()));
        var running = new Future<?>[1];
        dialog.setOnDismissListener(ignored -> {
            if (running[0] != null) running[0].cancel(true);
            key.getText().clear();
            if (returnToDraft != null && !isFinishing() && !isDestroyed()) returnToDraft.run();
        });
        var reset = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                setModelStatus(state, ModelConnection.TEST_HINT, ui.colors.muted());
                if (text == url.getText()) key.setHint(model.usesSavedKey(text.toString()) ? "此地址已有 API Key" : keyHint);
            }
            @Override public void afterTextChanged(android.text.Editable text) {}
        };
        for (var field : List.of(url, name, key)) field.addTextChangedListener(reset);
        java.util.function.Consumer<Boolean> request = listModels -> {
            String address = url.getText().toString();
            String identifier = name.getText().toString();
            String typed = key.getText().toString();
            var fields = List.of(url, name, key, discover, test, dialog.getButton(AlertDialog.BUTTON_POSITIVE),
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL));
            fields.forEach(field -> field.setEnabled(false));
            setModelStatus(state, listModels ? "正在获取模型列表…" : ModelConnection.TESTING, ui.colors.ink());
            running[0] = executor.submit(() -> {
                List<String> models = List.of();
                String result;
                boolean success;
                try {
                    if (listModels) {
                        models = model.listModels(address, typed);
                        result = "已获取模型列表。选好后可测试连接。";
                    } else {
                        model.testConnection(address, identifier, typed);
                        result = ModelConnection.READY;
                    }
                    success = true;
                } catch (Exception invalid) {
                    result = invalid instanceof ModelConnection.Failure || invalid instanceof IllegalArgumentException ? invalid.getMessage()
                            : listModels ? "无法获取模型列表，请检查模型设置。" : "无法完成连接测试，请检查模型设置。";
                    success = false;
                }
                var available = models;
                String message = result;
                boolean passed = success;
                runOnUiThread(() -> {
                    if (!dialog.isShowing() || isDestroyed()) return;
                    running[0] = null;
                    fields.forEach(field -> field.setEnabled(true));
                    if (!address.contentEquals(url.getText()) || !identifier.contentEquals(name.getText())
                            || !typed.contentEquals(key.getText())) return;
                    setModelStatus(state, message, passed ? ui.colors.green() : ui.colors.urgentText());
                    if (!available.isEmpty()) {
                        ui.styleSettingsDialog(new AlertDialog.Builder(this).setTitle("选择模型")
                                .setSingleChoiceItems(available.toArray(new String[0]), available.indexOf(identifier), (picker, index) -> {
                                    name.setText(available.get(index));
                                    picker.dismiss();
                                }).setNegativeButton("取消", null).show());
                    }
                });
            });
        };
        discover.setOnClickListener(view -> request.accept(true));
        test.setOnClickListener(view -> request.accept(false));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                model.configure(url.getText().toString(), name.getText().toString(), key.getText().toString());
                dialog.dismiss();
                render(true);
                toast("模型配置已保存");
            } catch (Exception invalid) {
                setModelStatus(state, invalid instanceof IllegalArgumentException ? invalid.getMessage() : "无法保存 API Key。", ui.colors.urgentText());
            }
        });
    }

    private void setModelStatus(TextView state, String message, int color) {
        state.setTextColor(color);
        state.setText(message);
    }

    private void importDialog(String shared, String subject) {
        if (isFinishing() || isDestroyed()) return;
        LinearLayout content = dialogContent();
        EditText raw = field("粘贴消息、聊天记录或 HTTPS 链接", shared, 4);
        EditText origin = field("来源标题（选填）", subject == null ? "" : subject, 1);
        Spinner categoryPicker = new Spinner(this);
        String[] names = {"自动识别", "作业", "报名", "资料", "其他主题"};
        var adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names);
        categoryPicker.setAdapter(adapter);
        categoryPicker.setContentDescription("事项类型");
        ui.formField(content, "原文或链接", raw, 0);
        ui.formField(content, "来源标题（选填）", origin, SPACING_MEDIUM);
        ui.add(content, settingsHeading("事项类型", SECTION_SIZE), SPACING_MEDIUM);
        categoryPicker.setMinimumHeight(ui.dp(48));
        ui.add(content, categoryPicker, 3);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("导入信息").setView(scrollDialog(content))
                .setNegativeButton("取消", null).setPositiveButton("收录", null).show();
        ui.styleSettingsDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> confirmAssignmentLeave(() -> {
            int position = categoryPicker.getSelectedItemPosition();
            Intake.Kind chosen = position <= 0 ? null : KINDS[position - 1];
            PastedMessages.Prepared prepared;
            List<InboxStore.Result> results;
            try {
                prepared = PastedMessages.prepare(raw.getText().toString(), Intake.Source.IMPORT, origin.getText().toString(),
                        chosen, System.currentTimeMillis(), ZoneId.systemDefault(), preferences.rule(), preferences.homeworkPatterns(), store::importedOriginal);
                results = store.captureImport(prepared);
            } catch (IllegalArgumentException invalid) {
                raw.setError(invalid.getMessage());
                return;
            } catch (android.database.sqlite.SQLiteException failure) {
                raw.setError("保存本机数据失败，可以重试。");
                return;
            }
            var items = results.stream().map(InboxStore.Result::id).filter(id -> id >= 0).distinct()
                    .filter(id -> store.find(id) != null).collect(java.util.stream.Collectors.toList());
            dialog.dismiss();
            if (!items.isEmpty()) {
                settingsOpen = false;
                openedId = items.size() == 1 ? items.get(0) : -1;
                completionAnchor = null;
                render(false);
            }
            int captured = (int) results.stream().filter(InboxStore.Result::added).count();
            int skipped = (int) results.stream().filter(result -> result.id() < 0).count();
            if (prepared.dated() || items.isEmpty()) toast(prepared.receipt(captured, results.size() - captured - skipped, skipped));
        }));
    }

    private void withdrawIntakePreview() {
        if (intakePreview == null) return;
        intakePreview = null;
        if (intakePreviewRegion != null) intakePreviewRegion.setVisibility(View.GONE);
        intakePreviewCard = null;
        intakePreviewRegion = null;
        intakeConversation.withdrawPreview(INTAKE_PREVIEW_READY);
        intakeReplyExpected = false;
        if (INTAKE_PREVIEW_READY.equals(intakeMessage)) intakeMessage = "";
    }

    private void adjustIntakePreview(boolean focus) {
        if (intakePreview == null) return;
        withdrawIntakePreview();
        // The review omits the composer. Restore it when leaving that layout,
        // but preserve the existing editor, cursor and keyboard when already editing.
        if (intakeEditor == null) render(true);
        if (focus && intakeEditor != null) intakeEditor.requestFocus();
    }

    private void loadDemo() {
        if (store.all().stream().noneMatch(InboxStore.Entry::demo)) addDemoItems();
        openedId = -1;
        settingsOpen = false;
        render(false);
    }

    private void addDemoItems() {
        DemoAgenda.notices(System.currentTimeMillis(), ZoneId.systemDefault()).forEach(this::addDemoNotice);
    }

    private void addDemoNotice(DemoAgenda.Notice notice) {
        store.capture(notice.source(), notice.group(), notice.text(), notice.received(), null, true);
    }

    private void postDemoChange() {
        addDemoNotice(DemoAgenda.extension(System.currentTimeMillis(), ZoneId.systemDefault()));
        render(true);
    }

    private LinearLayout dialogContent() {
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(22), ui.dp(9), ui.dp(22), ui.dp(6));
        return content;
    }

    private ScrollView scrollDialog(View body) {
        ScrollView wrapper = new ScrollView(this);
        wrapper.addView(body);
        return wrapper;
    }

    private void openFeedback() {
        if (feedback != null) return;
        feedback = new FeedbackDialog(this, ui, field("描述一下你遇到的问题", "", 4), () -> feedback = null);
        feedback.show();
    }

    private EditText field(String hint, String initial, int lines) {
        EditText input = new EditText(this);
        input.setTextColor(ui.colors.ink());
        input.setHintTextColor(ui.colors.muted());
        input.setTextSize(ui.style.font(BODY_SIZE));
        input.setHint(hint);
        input.setText(initial);
        input.setSingleLine(lines == 1);
        if (lines > 1) {
            input.setMinLines(lines);
            input.setGravity(Gravity.TOP | Gravity.START);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        }
        input.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        return input;
    }

    private CheckBox check(String label, boolean selected) {
        CheckBox check = new CheckBox(this);
        check.setText(label);
        check.setChecked(selected);
        check.setMinHeight(ui.dp(48));
        return check;
    }

    private String ruleSummary(Intake.Rule rule) {
        String timing = rule.reminderHours() == 0 ? "默认关闭截止提醒" : "默认提前 " + rule.reminderHours() + " 小时提醒";
        if (!rule.scopes().isEmpty() || !rule.chatGroups().isEmpty() || !rule.webScopes().isEmpty() || rule.currentQqCourses() || !rule.chatAdditions().isEmpty()) {
            return String.join("\n", rule.sourceSummaries()) + "\n" + timing + (rule.notifyChanges() ? " · 改期提醒" : "");
        }
        var sources = new ArrayList<String>();
        var kinds = new ArrayList<String>();
        for (Intake.Source source : rule.sources()) sources.add(source == Intake.Source.CHAOXING ? rule.courseSourceLabel() : sourceName(source));
        for (Intake.Kind kind : rule.kinds()) if (kind != Intake.Kind.OTHER || !rule.topicKeywords().isEmpty()) kinds.add(kind.label);
        return (sources.isEmpty() ? "仅手动导入" : String.join("、", sources)) + " · " +
                (kinds.isEmpty() ? "无自动收录类型" : String.join("、", kinds)) + " · " + timing
                + (rule.notifyChanges() ? " · 改期提醒" : "")
                + (rule.keywords().isEmpty() ? "" : "\n关键词  " + String.join("、", rule.keywords()))
                + (rule.topicKeywords().isEmpty() ? "" : "\n主题词  " + String.join("、", rule.topicKeywords()))
                + (rule.excludedKeywords().isEmpty() ? "" : "\n排除  " + String.join("、", rule.excludedKeywords()));
    }

    private void toast(String message) {
        // Replace the previous short status so an undo result never sits behind a stale "done" toast.
        if (currentToast != null) currentToast.cancel();
        currentToast = Toast.makeText(this, message, Toast.LENGTH_SHORT);
        currentToast.show();
    }
}
