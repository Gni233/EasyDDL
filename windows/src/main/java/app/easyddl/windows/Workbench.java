package app.easyddl.windows;

import app.easyddl.core.ActionGuard;
import app.easyddl.core.CustomAppearance;
import app.easyddl.core.CampusLectures;
import app.easyddl.core.UcasLecturePortal;

import app.easyddl.core.AgentPrompt;
import app.easyddl.core.DemoAgenda;
import app.easyddl.core.Intake;
import app.easyddl.core.AnnouncementHistory;
import app.easyddl.core.ItemActions;
import app.easyddl.core.GeneralItems;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseMedia;
import app.easyddl.core.CourseRoster;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.CourseReview;
import app.easyddl.core.CourseBackfill;
import app.easyddl.core.CourseChecks;
import app.easyddl.core.PendingCourseReceipts;
import app.easyddl.core.CourseNoticeChecks;
import app.easyddl.core.SubmissionQuestion;
import app.easyddl.core.FeedChecks;
import app.easyddl.core.SourceCoverage;
import app.easyddl.core.SourceStatistics;
import app.easyddl.core.SyncRules;
import app.easyddl.core.IntakeExamples;
import app.easyddl.core.IntakeOverview;
import app.easyddl.core.InterfaceStyle;
import app.easyddl.core.UpdateSession;
import app.easyddl.core.IntakeFeedback;
import app.easyddl.core.IntakeProbe;
import app.easyddl.core.ScopeAdjustment;
import app.easyddl.core.NotificationReplay;
import app.easyddl.core.FeedReader;
import app.easyddl.core.FeedRefresh;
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
import app.easyddl.core.AgendaActivity;
import app.easyddl.core.AgendaUpdate;
import app.easyddl.core.AgendaAction;
import app.easyddl.core.AgendaItemAction;
import app.easyddl.core.AgendaItemQuery;
import app.easyddl.core.WidgetAgenda;
import app.easyddl.core.WorkBrief;
import app.easyddl.core.WorkAttachments;
import app.easyddl.core.CoursePreviews;
import app.easyddl.core.CourseDeadlineReview;
import app.easyddl.core.AgendaReference;
import app.easyddl.core.AgendaReminder;
import app.easyddl.core.AgendaSelection;
import app.easyddl.core.AgendaStatus;
import app.easyddl.core.AppNotice;
import app.easyddl.core.AppDeadlineRequest;
import app.easyddl.core.ApplicationIntake;
import app.easyddl.core.ModelRules;
import app.easyddl.core.ModelUsage;
import app.easyddl.core.PublicWebSuggestions;
import app.easyddl.core.PendingWebsites;
import app.easyddl.core.PendingWebAddress;
import app.easyddl.core.PastedMessages;
import app.easyddl.core.ChatGroups;
import app.easyddl.core.HomeworkPatterns;
import app.easyddl.core.HomeworkDates;
import app.easyddl.core.DeadlineBasis;
import app.easyddl.core.DeadlinePresentation;
import app.easyddl.core.DeadlineEdit;
import app.easyddl.core.harness.Harness;
import app.easyddl.core.harness.Transcript;
import app.easyddl.core.DuplicateQuestion;
import app.easyddl.core.DuplicateResolution;
import app.easyddl.core.DeadlineFollowUp;
import app.easyddl.core.ItemRules;
import app.easyddl.core.Timeline;
import app.easyddl.core.Intake.Kind;
import app.easyddl.core.Intake.Rule;
import app.easyddl.core.Intake.Source;
import app.easyddl.core.OnboardingState.Evidence;
import app.easyddl.core.SpotlightGeometry.Rect;
import app.easyddl.windows.ChaoxingConnect.Provider;
import app.easyddl.windows.DesktopInbox.Channel;
import app.easyddl.windows.DesktopInbox.Item;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Point;
import java.awt.MouseInfo;
import java.awt.CardLayout;
import java.awt.Rectangle;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyboardFocusManager;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.Window;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.Scrollable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.plaf.basic.BasicSplitPaneDivider;
import javax.swing.plaf.basic.BasicSplitPaneUI;

import static app.easyddl.windows.Theme.*;
import static app.easyddl.core.VisualMetrics.*;

public final class Workbench {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("M 月 d 日 HH:mm", Locale.SIMPLIFIED_CHINESE);
    private static final List<Channel> CHAT_SOURCES = List.of(Channel.WECHAT, Channel.QQ);

    private final DesktopInbox inbox;
    private final DesktopModel model;
    private final WindowsNotifications notifications = new WindowsNotifications();
    private final WindowsApplicationNotices applicationNotices;
    private final ChaoxingConnect chaoxing;
    private final CourseSync courseSync;
    private final CourseNoticeChecks courseNoticeChecks;
    private final PendingCourseReceipts pendingCourseReceipts;
    private final DesktopSync deviceSync;
    private final FeedChecks feedChecks;
    private final ZoneId zone;
    private final DesktopAppearance appearance;
    private final JFrame frame = new JFrame("EasyDDL");
    private final DesktopDeadlineCard desktopDeadlineCard;
    private JPanel desktopCardPrompt;
    private final JPanel desktopCardSlot = new JPanel(new BorderLayout());
    private boolean recommendationTried;
    private JButton desktopCardToggle;
    private JCheckBox desktopCardPin;
    private JLabel desktopCardState;
    private final IntakePage intakePage = new IntakePage(this::submitPageDraft, this::cancelIntakeDraft, this::configureIntakeModel,
            this::newIntakeConversation);
    private SwingWorker<?, ?> intakeWorker;
    private IntakePage.Submission pageSubmission;
    private record AgentSession(DesktopModel.Configuration configuration, IntakePage.Context context, Transcript transcript) {}
    private AgentSession agentSession;
    private int agentConfigurationRevision;
    private final JLabel status = label("", 12, MUTED, false);
    private final JLabel nearestDeadline = label("", BODY_TEXT_SIZE, INK, false);
    private List<DeadlinePresentation.Entry> deadlineEntries = List.of();
    private long nearestDeadlineRef = -1;
    private LocalDate selectedAxisDay;
    private LocalDate nearestAxisDay;
    private final JTextArea summary = SettingsView.status("");
    private final JLabel learnedStatus = label("", 13, MUTED, false);
    private final JTextArea notificationState = SettingsView.status("系统通知已暂停");
    private final JTextArea notificationReplayState = SettingsView.status("");
    private record NotificationRead(String scope, long at) {}
    private final Map<Source, NotificationRead> notificationReadAt = new EnumMap<>(Source.class);
    private final Map<String, NotificationRead> applicationReadAt = new HashMap<>();
    private final JTextArea webState = SettingsView.status("");
    private final JButton pendingWebButton = button("待接入网页", false, event -> managePendingWebsites());
    private final JButton pendingCalendarButton = button(InstructionPlan.CALENDAR_ADDRESS, false, event -> editSourceAddress(true));
    private final JButton pendingWebAddressButton = button(PendingWebAddress.FILL, false, event -> editSourceAddress(false));
    private final JButton stopChatButton = button("停止一条群聊汇入", false, event -> stopChatRule());
    private final JButton notificationButton = button("开启系统通知", false, event -> toggleNotifications());
    private final DefaultListModel<Item> rows = new DefaultListModel<>();
    private int firstWaitingDate = -1, hoveredEntry = -1;
    private final JList<Item> list = new JList<>(rows) {
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
    };
    private final AgendaSearch search = new AgendaSearch();
    private AgendaPosition beforeSearch;
    private final JButton searchToggle = searchButton();
    private final JPanel inboxActions = row(PAPER, FlowLayout.RIGHT);
    private final JPanel recoveredActions = row(PAPER, FlowLayout.RIGHT);
    private final Theme.RevealPanel actionFeedback = new Theme.RevealPanel() {
        @Override protected void paintComponent(Graphics canvas) {
            paintRounded(canvas, 0, 0, getWidth(), getHeight(), BUTTON_RADIUS + 2, PANEL, EDGE);
            super.paintComponent(canvas);
        }
    };
    private final Timer actionFeedbackTimer = new Timer(10_000, event -> hideActionFeedback());
    private final ActionGuard actions = new ActionGuard();
    private boolean intakeGuardAdopted;
    private JScrollPane detailScroll;
    private JPanel detailPane;
    private final FloatingNavigation navigation = new FloatingNavigation(this::openItems, this::draft, this::openSources);
    private final OnboardingState onboarding;
    private final WindowsLoginLaunch loginLaunch;
    private boolean firstRun;
    private WorkbenchPages workspace;
    private app.easyddl.core.OnboardingState guide;
    private boolean guideReplay;
    private boolean guideSuspended;
    private Welcome firstImport;
    private JComponent agendaPanes;
    private JButton desktopCardPromptAdd;
    private JPanel notificationPrompt;
    private JButton notificationPromptButton;
    private final Timer guideTimer = new Timer(900, event -> guideTick());
    private final JButton queryReturnButton = button(AgendaSelection.RETURN, false, event -> returnToAgenda());
    private final JButton checkAllButton = checkButton();
    private final JButton settingsButton = button("设置", false, event -> openSettings());
    private final JButton headerMore = moreButton(event -> {
        var anchor = (JButton) event.getSource();
        headerMenu(checkAllButton.isEnabled(), choice -> checkAllSources(), choice -> openSettings())
                .show(anchor, 0, anchor.getHeight() + 4);
    });

    static JPopupMenu headerMenu(boolean checkEnabled, java.awt.event.ActionListener checkAll,
                                 java.awt.event.ActionListener settings) {
        var menu = roundedMenu();
        var check = menuAction("检查全部", checkAll);
        check.setEnabled(checkEnabled);
        menu.add(check);
        menu.add(menuAction("设置", settings));
        return menu;
    }
    private final JPanel dateAxis = panel(PAPER);
    private final JPanel dateSlice = new JPanel(null);
    private final JPanel dateStrip = new JPanel(null) {
        @Override public boolean isOptimizedDrawingEnabled() { return false; }
        @Override protected void paintChildren(Graphics graphics) {
            super.paintChildren(graphics);
            paintDatePulse(graphics);
        }
    };
    private final JButton allDates = button("全部日期", false, event -> clearDate());
    private JScrollPane dateScroll;
    private JPanel dateTail;
    private Timeline.Layout dateLayout;
    private Map<LocalDate, Integer> dateBranchRightEdges = Map.of();
    private Map<String, String> courseOpenActions = Map.of();
    private Map<String, String> previousAxisCourseActions = Map.of();
    private JButton todayNode;
    private LocalDate previousTimelineToday;
    private final Theme.WheelFocus agendaWheel = new Theme.WheelFocus();
    private int datePulseX = -1;
    private boolean rapidDatePulse;
    private long datePulseStart;
    private final Timer datePulse = new Timer(15, event -> tickDatePulse());
    private final Timer axisReveal = new Timer(15, event -> tickAxisReveal());
    private int axisRevealFrom, axisRevealTo;
    private long axisRevealStarted;
    private final java.util.Map<Long, DeadlineBasis> dates = new java.util.HashMap<>();
    private final Map<JComponent, List<Item>> axisDeadlineColors = new HashMap<>();
    private final List<DeadlineCaption> detailDeadlineColors = new ArrayList<>();
    private final List<DateNode> axisNodes = new ArrayList<>();
    private Theme.DeadlineCard detailDeadlineCard;
    private long shownDetail = -1;
    private final java.util.Map<Long, ItemRules.Display> displays = new java.util.HashMap<>();
    private ItemRules previousItemRules = ItemRules.empty();
    private CourseRoster itemRoster;
    private LocalDate dayFilter;
    private RecoveredView recoveredView;
    private UpdateReview updateReview;
    private List<Timeline.Day> previousDays = List.of();
    private java.util.Map<LocalDate, List<Item>> previousBranches = java.util.Map.of();
    private java.util.Map<LocalDate, List<Item>> previousCompleted = java.util.Map.of();
    private int dateHeight = 70;
    private int dateRow = AgendaLayout.AXIS_ROW;
    private final DetailViewport details = new DetailViewport();
    private InlineAssignmentPane inlineAssignment;
    private AssignmentSummaryPane assignmentSummary;
    private final CourseMediaPane courseMedia;
    private final java.util.EnumMap<WorkBrief.Section, Component> workSections = new java.util.EnumMap<>(WorkBrief.Section.class);
    private Process workContentRead;
    private String workContentAddress;
    private static final long WORK_CONTENT_RETRY = java.time.Duration.ofMinutes(5).toMillis();
    private final Map<String, Long> workContentAttempts = new HashMap<>();
    private final Timer workContentTimer = new Timer(6_000, event -> preloadWorkContent());
    private final Timer syncTimer = new Timer(3500, event -> {
        checkPendingWebsite();
        refreshDueFeeds();
    });
    private final Timer reminderTimer = new Timer(30_000, event -> reminders());
    private final Timer reminderDue = new Timer(0, event -> reminders());
    private final Timer courseTimer = new Timer(30_000, event -> refreshCourses(false));
    private final Timer homeworkTimer = new Timer(45_000, event -> learnHomework());
    private final LinkedHashMap<Channel, ChatSettings> chatSettings = new LinkedHashMap<>();
    private Channel channel;
    private long selected = -1;
    private long axisSelected = -1;
    private long expandedOriginals = -1;
    private boolean rendering;
    private boolean syncing;
    private AllSourcesCheck allSources;
    private SwingWorker<Void, FeedRefresh.Result<WebFeeds.Loaded>> webRefresh;
    private CompletableFuture<Void> webRun;
    private Map<FeedRefresh.Target, CompletableFuture<FeedRefresh.Report>> webReports = Map.of();
    private Runnable namedWebCoverageChanged;

    record AgendaPosition(LocalDate day, long selected, AgendaSelection.Ref item, boolean openedFromAxis, long originals,
                                  Point axis, Point list, Point detail) {}
    private record RecoveredView(AgendaSelection selection, AgendaPosition previous) {}
    private record UpdateReview(AgendaSelection.Ref item, AgendaPosition previous, AgendaUpdate.Position position) {}
    private PendingWebsites.Pending checkingWebsite;
    private boolean modelBusy;
    private Channel runningChat;
    private Rule runningChatRule;
    private boolean learning;
    private long nextLearning;
    private long courseRetryAfter;
    private int notificationAttempt;
    private boolean notificationAllowed;
    private NamedApplicationCheck namedApplicationCheck;
    private final EnumMap<Source, String> waitingNotificationReplay = new EnumMap<>(Source.class);
    private Map<Source, String> runningNotificationReplay = Map.of();
    private TrayIcon tray;
    private ResidentTray resident;
    private final Timer standbyTimer = new Timer(30_000, event -> prepareStandby());
    private Runnable stopActivationWatch = () -> {};
    private boolean handingOff;
    private record ReminderKey(long item, long at, long deadline) {
        static ReminderKey of(DesktopInbox.DueReminder due) {
            return new ReminderKey(due.item().id(), due.at(), due.deadline());
        }
    }
    private final Set<ReminderKey> inFlight = new java.util.HashSet<>();
    private TrayMenu trayMenu;
    private JDialog settingsWindow;
    private SettingsView.Group settingsGroup = SettingsView.Group.GENERAL;
    private SettingsView settingsView;
    private JLabel modelSettingState;
    private SourceStatisticsWindow sourceStatisticsWindow;
    private JDialog connectionsWindow;
    private CourseRun courseRun;
    private final Map<CourseBackfill.Target, Boolean> queuedNoticeReviews = new LinkedHashMap<>();
    private final CoursePreviews.Attempts previewAttempts;
    private enum CourseRecovery { NONE, SOURCE, DETAIL }
    private record CourseWindow(Provider provider, CourseRecovery recovery, Consumer<String> feedback) {}
    private CourseWindow queuedCourseWindow;
    private ReturnReview returnReview;
    private final WindowsUpdates updates;
    private UpdateSession.InstallAction installationAfterExit;
    private final List<Runnable> itemAnswerUpdates = new ArrayList<>();

    Workbench(DesktopInbox inbox, ZoneId zone) {
        this(CompletableFuture.completedFuture(inbox), zone, DesktopAppearance.read(inbox.directory()));
        render(-1);
    }

    private Workbench(CompletableFuture<DesktopInbox> loading, ZoneId zone, DesktopAppearance appearance) {
        this.inbox = loading.join();
        this.appearance = appearance;
        this.updates = new WindowsUpdates(inbox.directory(), frame, this::exitForUpdate,
                () -> !guideActive() && (settingsWindow == null || !settingsWindow.isShowing()));
        this.onboarding = new OnboardingState(inbox.directory());
        this.loginLaunch = WindowsLoginLaunch.current();
        this.firstRun = onboarding.shouldShow(Files.exists(inbox.directory().resolve("inbox.properties")));
        this.guide = new app.easyddl.core.OnboardingState(readGuideStep());
        this.model = new DesktopModel(inbox.directory());
        this.courseMedia = new CourseMediaPane(inbox.directory(), status::setText);
        this.applicationNotices = new WindowsApplicationNotices(inbox);
        this.courseSync = new CourseSync(inbox.directory());
        this.previewAttempts = CoursePreviews.Attempts.forDirectory(inbox.directory());
        this.courseNoticeChecks = new CourseNoticeChecks(inbox.directory(), zone);
        this.pendingCourseReceipts = new PendingCourseReceipts(inbox.directory());
        this.deviceSync = new DesktopSync(inbox, this::synced, () -> sourceRecoveryTargets().size(), this::openSourceRecovery);
        this.feedChecks = new FeedChecks(inbox.directory());
        this.zone = zone;
        this.chaoxing = new ChaoxingConnect(zone);
        this.desktopDeadlineCard = new DesktopDeadlineCard(frame, inbox.directory(),
                this::desktopCardEntries, this::openDesktopCardItem, this::openDesktopCardSubmission,
                this::updateDesktopCardSettings);
        for (Channel channel : CHAT_SOURCES) chatSettings.put(channel, new ChatSettings(inbox.directory(), channel));
        refreshCourseOpenActions(System.currentTimeMillis());
        build();
    }

    public static void main(String[] args) {
        if ((args.length == 2 || args.length == 3) && args[0].equals("--write-icon")
                || args.length == 2 && args[0].equals("--write-msix-icons")) {
            try {
                Path output = Path.of(args[1]);
                if (args[0].equals("--write-icon")) {
                    writeWindowsIcon(output, args.length == 3 ? Path.of(args[2]) : null);
                } else {
                    writeMsixIcons(output);
                }
                return;
            } catch (IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }
        boolean background = WindowsLoginLaunch.backgroundRequested(args) || DesktopStandby.backgroundAction(args);
        String appData = System.getenv("LOCALAPPDATA");
        Path defaultDirectory = appData == null ? Path.of(System.getProperty("user.home"), ".easyddl") : Path.of(appData, "EasyDdl");
        Path directory = Path.of(System.getProperty("easyddl.data", defaultDirectory.toString()));
        if ((args.length == 0 || background)
                && PortableUpdates.forward(directory, System.getProperty("easyddl.version", ""), background)) return;
        final DesktopInstance instance;
        try {
            instance = DesktopInstance.acquire(directory, background);
            if (instance == null) return;
        } catch (IOException failure) {
            JOptionPane.showMessageDialog(null, "无法访问本机数据目录。\n" + failure.getMessage(),
                    "EasyDDL", JOptionPane.ERROR_MESSAGE);
            return;
        }
        // Only the owner reads/migrates the store. Disk work and Swing construction can overlap.
        ZoneId zone = ZoneId.systemDefault();
        var loading = CompletableFuture.supplyAsync(() -> {
            try { return new DesktopInbox(directory.resolve("inbox.properties"), zone); }
            catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
        });
        var appearance = DesktopAppearance.read(directory);
        var profile = InterfaceStyle.read(directory);
        var palette = profile.palette(appearance.palette());
        SwingUtilities.invokeLater(() -> {
            install(palette, profile);
            try {
                Workbench app = new Workbench(loading, zone, appearance);
                app.frame.addWindowListener(new WindowAdapter() {
                    @Override public void windowClosed(WindowEvent event) {
                        app.shutdown();
                        try {
                            instance.close();
                        } catch (IOException ignored) {}
                        app.installAfterExit();
                    }
                });
                var resume = DesktopStandby.read(directory);
                app.resume(resume, args, background);
                DesktopStandby.clear(directory);
                app.stopActivationWatch = instance::stopListening;
                long started = System.nanoTime();
                instance.listen(request -> SwingUtilities.invokeLater(() -> {
                    if (!app.handingOff) app.activate(resume, request, System.nanoTime() - started);
                    else try { DesktopInstance.signal(directory); } catch (IOException ignored) {}
                }));
                PortableUpdates.recordStarted(directory, System.getProperty("easyddl.version", ""));
            } catch (java.util.concurrent.CompletionException failure) {
                try { instance.close(); } catch (IOException ignored) {}
                if (!(failure.getCause() instanceof java.io.UncheckedIOException cause)) throw failure;
                JOptionPane.showMessageDialog(null, "无法打开本机数据目录，文件可能被占用或不可写。\n数据目录："
                        + directory + "\n" + cause.getCause().getMessage(), "EasyDDL", JOptionPane.ERROR_MESSAGE);
            }
        });
    }

    private static void writeLogo(Path destination, int size) throws IOException {
        ImageIO.write(icon(size), "png", destination.toFile());
    }

    private static void writeMsixIcons(Path destination) throws IOException {
        Files.createDirectories(destination);
        writeLogo(destination.resolve("StoreLogo.png"), 50);
        writeLogo(destination.resolve("Square44x44Logo.png"), 44);
        writeLogo(destination.resolve("Square150x150Logo.png"), 150);
        for (int size : List.of(16, 20, 24, 30, 32, 36, 40, 48, 60, 64, 72, 80, 96, 256)) {
            String target = "Square44x44Logo.targetsize-" + size;
            for (String variant : List.of("", "_altform-unplated", "_altform-lightunplated")) {
                writeLogo(destination.resolve(target + variant + ".png"), size);
            }
        }
    }

    private static void writeWindowsIcon(Path destination, Path resources) throws IOException {
        if (resources != null) Files.createDirectories(resources);
        var sizes = WINDOWS_ICON_SIZES;
        var directory = ByteBuffer.allocate(6 + 16 * sizes.size()).order(ByteOrder.LITTLE_ENDIAN);
        directory.putShort((short) 0).putShort((short) 1).putShort((short) sizes.size());
        var frames = new ArrayList<byte[]>(sizes.size());
        int offset = directory.capacity();
        for (int size : sizes) {
            var png = new ByteArrayOutputStream();
            ImageIO.write(icon(size), "png", png);
            byte[] pixels = png.toByteArray();
            frames.add(pixels);
            if (resources != null) Files.write(resources.resolve(size + ".png"), pixels);
            directory.put((byte) size).put((byte) size).putShort((short) 0);
            directory.putShort((short) 1).putShort((short) 32).putInt(pixels.length).putInt(offset);
            offset += pixels.length;
        }
        try (var output = Files.newOutputStream(destination)) {
            output.write(directory.array());
            for (byte[] frame : frames) output.write(frame);
        }
    }

    JFrame window() {
        return frame;
    }

    void show() { show(false); }

    private void resume(DesktopStandby.Resume view, String[] args, boolean background) {
        if (view == null || firstRun || inbox.recovery() != null) {
            render(-1);
            show(background);
            return;
        }
        for (var screen : java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
            var bounds = screen.getDefaultConfiguration().getBounds();
            if (bounds.contains(view.bounds().x + 55, view.bounds().y + 12)) {
                frame.setBounds(view.bounds());
                break;
            }
        }
        if (view.closeCard(args) && desktopDeadlineCard.enabled()) desktopDeadlineCard.toggle();
        desktopDeadlineCard.resumePosition(view.movedCard(args), view.rows().size());
        // Choose the right item before the first layout. Rendering the default and then
        // the saved selection could flash a different assignment and start its prefetch.
        var position = view.position();
        var requested = view.requestedRow(args);
        if (requested != null) {
            var target = inbox.rememberedItem(requested);
            render(target == null ? -1 : target.id());
        } else if (view.date().equals(LocalDate.now(zone))
                && (position.item() == null || inbox.rememberedItem(position.item()) != null)) {
            restoreAgendaPosition(position);
        } else render(-1);
        show(background, true);
        if (view.state() != 0) frame.setExtendedState(view.state());
        if (requested != null) openRequestedRow(view, args);
    }

    private boolean openRequestedRow(DesktopStandby.Resume view, String[] args) {
        var row = view.requestedRow(args);
        if (row == null) return false;
        if (args[0].equals("--resident-answer")) openDesktopCardSubmission(row);
        else openDesktopCardItem(row);
        return true;
    }

    private void activate(DesktopStandby.Resume view, String[] request, long elapsedNanos) {
        // A native click can arrive while a scheduled cold start already holds instance.lock.
        // Honour only the short-lived card handoff; ordinary relaunches still just focus.
        if (request.length != 0 && view != null && elapsedNanos < java.util.concurrent.TimeUnit.SECONDS.toNanos(30)) {
            if (view.closeCard(request)) {
                if (desktopDeadlineCard.enabled()) desktopDeadlineCard.toggle();
                return;
            }
            Point moved = view.movedCard(request);
            if (moved != null) {
                desktopDeadlineCard.resumePosition(moved, view.rows().size());
                return;
            }
            if (visibleDialog() == null && !guideActive() && openRequestedRow(view, request)) return;
        }
        restoreMainWindow();
    }

    void show(boolean background) {
        show(background, false);
    }

    private void show(boolean background, boolean resuming) {
        // build() or the saved session already set the final bounds. Do not pack a second,
        // preferred-size layout first, especially with a long semester on the timeline.
        if (!frame.isDisplayable()) frame.addNotify();
        frame.validate();
        desktopDeadlineCard.start();
        installTray();
        startResident();
        frame.setVisible(WindowsLoginLaunch.shouldShowWindow(background, firstRun, tray != null) || inbox.recovery() != null);
        if (firstRun && frame.isShowing()) SwingUtilities.invokeLater(this::enterGuide);
        if (frame.isShowing()) SwingUtilities.invokeLater(this::maybeRecommendDesktopCard);
        if (inbox.recovery() != null) SwingUtilities.invokeLater(this::showRecoveryNotice);
        SwingUtilities.invokeLater(frame::repaint);
        reminderTimer.setInitialDelay(2500);
        reminderTimer.start();
        syncTimer.setInitialDelay(3500);
        syncTimer.setRepeats(false);
        syncTimer.start();
        homeworkTimer.setInitialDelay(5000);
        homeworkTimer.start();
        try { courseSync.restoreLegacy(inbox.items()); }
        catch (IOException unavailable) { status.setText("课程连接状态暂时无法保存。"); }
        courseTimer.setInitialDelay(6500);
        courseTimer.start();
        workContentTimer.setInitialDelay(700);
        workContentTimer.start();
        deviceSync.start(resuming);
        updates.start();
        if (Files.isRegularFile(inbox.directory().resolve("notifications.enabled"))) startNotifications(false);
        standbyTimer.setInitialDelay(60_000);
        if (!frame.isShowing()) standbyTimer.restart();
    }

    private void showRecoveryNotice() {
        var recovery = inbox.recovery();
        if (recovery == null) return;
        String problem = recovery.unreadable() ? "本机事项文件无法解析，已新建空列表。"
                : recovery.skipped() > 0 ? inbox.items().isEmpty()
                ? "有 " + recovery.skipped() + " 条事项无法读取，已新建空列表。"
                : "有 " + recovery.skipped() + " 条事项无法读取，已跳过，其余事项正常显示。"
                : "部分本机设置无法读取，已恢复默认值。";
        status.setText("部分本机数据无法读取，原文件已保留。");
        String backup = recovery.backup().toString();
        int separator = Math.max(backup.lastIndexOf('\\'), backup.lastIndexOf('/'));
        if (separator > 0) backup = backup.substring(0, separator + 1) + "\n" + backup.substring(separator + 1);
        var message = new JTextArea(problem + "\n\n原文件已保留为：\n" + backup
                + "\n\n数据目录：\n" + inbox.directory()
                + "\n\n需要找回时可先备份该文件，再将 .corrupt 文件改回 inbox.properties 后重启。");
        message.setEditable(false);
        message.setOpaque(false);
        message.setLineWrap(true);
        message.setWrapStyleWord(false);
        message.setFont(font(13, false));
        message.setForeground(INK);
        message.setColumns(48);
        message.setBorder(null);
        JOptionPane.showMessageDialog(frame, message, "EasyDDL 数据恢复", JOptionPane.WARNING_MESSAGE);
    }

    private void build() {
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                // A new installation with unfinished setup should not start working in the background.
                if (firstRun) requestExit();
                else if (hasTray()) hideToTray();
                else requestExit();
            }
        });
        frame.addWindowFocusListener(new WindowAdapter() {
            @Override public void windowLostFocus(WindowEvent event) {
                // Dialogs, course login and system permission prompts pause the guide instead of
                // stacking a second dim layer on top of them.
                if (guideActive() && workspace != null && guideBlockedByDialog()) {
                    guideSuspended = true;
                    if (spotlight() != null) spotlight().pause();
                }
            }

            @Override public void windowGainedFocus(WindowEvent event) {
                if (guideActive()) SwingUtilities.invokeLater(Workbench.this::refreshGuide);
            }
        });
        frame.addWindowStateListener(event -> {
            if (!hasTray() && (event.getOldState() & JFrame.ICONIFIED) != 0
                    && (event.getNewState() & JFrame.ICONIFIED) == 0)
                inlineAssignment.showing(workspace.is(WorkbenchPages.Page.AGENDA));
        });
        watchGitHubReturn(frame);
        agendaWheel.watch(frame);
        frame.setIconImages(windowIcons());
        frame.setSize(1190, 760);
        frame.setMinimumSize(new Dimension(840, 575));
        frame.setLocationRelativeTo(null);
        workspace = new WorkbenchPages(navigation, content());
        frame.setContentPane(workspace);
        frame.getRootPane().registerKeyboardAction(event -> {
            if (!guideActive()) importText();
        }, KeyStroke.getKeyStroke(KeyEvent.VK_V,
                Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW);
        frame.getRootPane().registerKeyboardAction(event -> {
            if (guideActive()) return;
            showAgendaPage();
            if (workspace.is(WorkbenchPages.Page.AGENDA) && inboxActions.isShowing()) setSearchVisible(true);
        }, KeyStroke.getKeyStroke(KeyEvent.VK_F,
                Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW);
    }

    private void hideToTray() {
        inlineAssignment.showing(false);
        frame.setVisible(false);
        standbyTimer.restart();
        Path noticed = inbox.directory().resolve("background.noticed");
        if (Files.exists(noticed)) return;
        try {
            Files.createFile(noticed);
        } catch (IOException unavailable) {
            // Keep the explanation useful now and retry the marker on the next close.
        }
        // One-time background hint belongs to the system tray, not the persistent Agenda status line.
        trayNotice("EasyDDL 仍在运行", "关闭窗口后，卡片和提醒仍会按当前设置运行");
    }

    private boolean guideActive() { return firstRun || guideReplay; }

    private Path guideStepPath() { return inbox.directory().resolve("onboarding.step"); }

    private app.easyddl.core.OnboardingState.Step readGuideStep() {
        try {
            Path path = inbox.directory().resolve("onboarding.step");
            if (Files.isRegularFile(path)) {
                return app.easyddl.core.OnboardingState.parse(Files.readString(path),
                        app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK);
            }
        } catch (IOException ignored) {
            // A missing or unreadable step file simply restarts at the first thinking point.
        }
        return app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK;
    }

    private void persistGuideStep() {
        if (guideReplay) return;
        try {
            Files.createDirectories(inbox.directory());
            Files.writeString(guideStepPath(), app.easyddl.core.OnboardingState.write(guide.step()));
        } catch (IOException unavailable) {
            status.setText("引导进度暂时无法保存，重启后可能从更早一步继续。");
        }
    }

    /** Sample rows are deliberately not proof: the guide only advances on a real item. */
    private List<Item> guideItems() {
        return inbox.items().stream().filter(item -> !item.sample()).toList();
    }

    private Evidence guideEvidence() {
        return new Evidence(!guideItems().isEmpty(), desktopDeadlineCard.enabled(),
                notifications.running() && notificationAllowed);
    }

    private Spotlight spotlight() { return workspace == null ? null : workspace.spotlight(); }

    private void enterGuide() {
        if (!guideActive() || !frame.isShowing()) return;
        updates.hideNotice();
        guideSuspended = false;
        if (!guideReplay) {
            try {
                onboarding.markStarted();
            } catch (IOException unavailable) {
                status.setText("首次使用引导的进度暂时无法保存。");
            }
            guide = new app.easyddl.core.OnboardingState(
                    app.easyddl.core.OnboardingState.resume(readGuideStep(), guideEvidence()));
        } else {
            guide = new app.easyddl.core.OnboardingState(app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK);
        }
        appliedStep = null;
        guideTimer.start();
        applyGuideStep();
    }

    private app.easyddl.core.OnboardingState.Step appliedStep;
    private boolean appliedReplay;

    /** Idempotent refresh used by both the 900ms safety timer and window focus returns. */
    private void refreshGuide() {
        if (!guideActive() || workspace == null) return;
        if (guideBlockedByDialog() || !workspace.is(WorkbenchPages.Page.AGENDA)) {
            guideSuspended = true;
            if (spotlight() != null) spotlight().pause();
            return;
        }
        guideSuspended = false;
        if (!guideReplay) {
            var next = guide.afterRefresh(guideEvidence());
            if (next != guide.step()) {
                guide = new app.easyddl.core.OnboardingState(next);
                persistGuideStep();
            }
        }
        boolean stale = spotlight() == null || !spotlight().isVisible()
                || appliedStep != guide.step() || appliedReplay != guideReplay;
        if (stale) applyGuideStep();
    }

    private void guideTick() {
        if (!guideActive()) {
            guideTimer.stop();
            return;
        }
        refreshGuide();
    }

    private void applyGuideStep() {
        if (!guideActive() || !workspace.is(WorkbenchPages.Page.AGENDA)) return;
        appliedStep = guide.step();
        appliedReplay = guideReplay;
        var summary = guideSummary();
        var step = guide.step();
        desktopCardPrompt.setVisible(step == app.easyddl.core.OnboardingState.Step.DESKTOP_CARD);
        notificationPrompt.setVisible(step == app.easyddl.core.OnboardingState.Step.REMINDER);
        if (step == app.easyddl.core.OnboardingState.Step.DESKTOP_CARD) {
            desktopCardPrompt.revalidate();
            desktopCardPrompt.repaint();
        } else if (step == app.easyddl.core.OnboardingState.Step.REMINDER) {
            notificationPrompt.revalidate();
            notificationPrompt.repaint();
        }
        if (step == app.easyddl.core.OnboardingState.Step.DONE && !rows.isEmpty()) list.ensureIndexIsVisible(0);

        var view = spotlight() != null && appliedStep != null
                ? spotlight() : new Spotlight(new Spotlight.Callbacks() {
            @Override public void back() {
                guide.back(guideEvidence());
                persistGuideStep();
                applyGuideStep();
            }

            @Override public void skip() { finishGuide(); }

            @Override public void demo() {
                finishGuide();
                if (!guideActive()) sample();
            }

            @Override public void primary() {
                if (guide.step() == app.easyddl.core.OnboardingState.Step.DONE) {
                    finishGuide();
                } else if (guideReplay || guide.advance(guideEvidence())) {
                    if (guideReplay) guide.skip();
                    persistGuideStep();
                    applyGuideStep();
                } else {
                    status.setText("这一步还没有真实完成，可继续操作或跳过引导。");
                }
            }

            @Override public void beforeTarget() { pauseGuide(); }
        });
        switch (step) {
            case ADD_HOMEWORK -> view.welcome(courseEntry().label(), guideReplay || canContinue(), this::activateFirstImport);
            case DESKTOP_CARD -> view.stage("开启桌面卡片",
                    "关掉主窗口后，桌面上仍能看到最近的截止时间。",
                    true, canContinue() ? "继续" : null,
                    rectOf(desktopCardPromptAdd != null && desktopCardPromptAdd.isShowing() ? desktopCardPromptAdd : desktopCardPrompt),
                    () -> {
                        acceptDesktopCardRecommendation();
                        SwingUtilities.invokeLater(this::refreshGuide);
                    });
            case REMINDER -> view.stage("接收群聊通知",
                    "允许读取系统通知后，才能从微信和 QQ 通知中汇入作业。",
                    true, canContinue() ? "继续" : null,
                    rectOf(notificationPromptButton != null && notificationPromptButton.isShowing()
                            ? notificationPromptButton : notificationPrompt),
                    this::activateGuideReminders);
            case DONE -> view.stage("最近截止",
                    summary.completionText("通知读取"),
                    true, "完成",
                    this::firstRowRect,
                    this::finishGuide);
        }
        workspace.showSpotlight(view);
    }

    private boolean canContinue() {
        if (guideReplay) return true;
        return guideEvidence().satisfies(guide.step());
    }

    private void activateFirstImport() {
        courseEntry().connect().run();
        SwingUtilities.invokeLater(this::refreshGuide);
    }

    private void activateGuideReminders() {
        if (notifications.running()) {
            SwingUtilities.invokeLater(this::refreshGuide);
            return;
        }
        startNotifications(true, true, feedback -> SwingUtilities.invokeLater(this::refreshGuide));
    }

    private void pauseGuide() {
        guideSuspended = true;
        if (spotlight() != null) spotlight().pause();
    }

    private boolean guideBlockedByDialog() {
        for (Window window : Window.getWindows()) {
            if (window instanceof java.awt.Dialog dialog && dialog.isShowing()) return true;
        }
        return false;
    }

    private java.util.function.Supplier<Rect> rectOf(Component component) {
        return () -> {
            if (component == null || !component.isShowing() || spotlight() == null) return null;
            Point origin = SwingUtilities.convertPoint(component, 0, 0, spotlight());
            return new Rect(origin.x, origin.y, component.getWidth(), component.getHeight());
        };
    }

    private Rect firstRowRect() {
        if (rows.isEmpty()) {
            Component fallback = firstImport.connect.isShowing() ? firstImport.connect : list;
            return rectOf(fallback).get();
        }
        if (spotlight() == null) return null;
        Rectangle cell = list.getCellBounds(0, 0);
        if (cell == null) return null;
        Point origin = SwingUtilities.convertPoint(list, cell.x, cell.y, spotlight());
        return new Rect(origin.x, origin.y, cell.width, cell.height);
    }

    private app.easyddl.core.OnboardingState.Summary guideSummary() {
        var items = guideItems();
        long nearest = Long.MAX_VALUE;
        for (Item item : items) {
            if (!item.done() && item.due() != null && item.due() < nearest) nearest = item.due();
        }
        return app.easyddl.core.OnboardingState.summarize(items.size(),
                nearest == Long.MAX_VALUE ? "" : date(nearest),
                desktopDeadlineCard.enabled(), notifications.running() && notificationAllowed);
    }

    /**
     * Writes the completion marker before leaving the guide. A failed write keeps the guide and
     * never pretends the setup finished. Replaying from settings does not rewrite user data.
     */
    private void finishGuide() {
        if (!guideReplay && !onboarding.completed()) {
            try {
                onboarding.markComplete();
            } catch (IOException failure) {
                JOptionPane.showMessageDialog(frame, "无法保存首次使用设置，暂时不能继续。\n数据目录："
                        + inbox.directory() + "\n" + failure.getMessage(), "EasyDDL", JOptionPane.ERROR_MESSAGE);
                return;
            }
        }
        if (!guideReplay) onboarding.clearStarted();
        firstRun = false;
        guideReplay = false;
        guideTimer.stop();
        guideSuspended = false;
        if (desktopCardPrompt != null) desktopCardPrompt.setVisible(false);
        if (notificationPrompt != null) notificationPrompt.setVisible(false);
        workspace.hideSpotlight();
        showAgendaPage();
        status.setText(inbox.items().isEmpty()
                ? "已跳过引导 · 可随时在设置里重新查看"
                : "首次使用设置已完成 · 可在设置里重新查看");
        SwingUtilities.invokeLater(updates::showNotice);
    }

    /** Reopens the guide from the start without clearing inboxes, drafts or settings. */
    private void replayGuide() {
        if (guideActive()) return;
        if (workspace.is(WorkbenchPages.Page.AGENDA)) {
            if (!inlineAssignment.confirmLeave()) return;
            inlineAssignment.showing(false);
        }
        if (settingsWindow != null && settingsWindow.isDisplayable()) settingsWindow.dispose();
        guideReplay = true;
        guide = new app.easyddl.core.OnboardingState(app.easyddl.core.OnboardingState.Step.ADD_HOMEWORK);
        appliedStep = null;
        showAgendaPage();
        SwingUtilities.invokeLater(this::enterGuide);
    }

    private JPanel notificationPrompt() {
        var prompt = new JPanel(new BorderLayout(SPACING_MEDIUM, 0)) {
            @Override protected void paintComponent(Graphics canvas) {
                paintRounded(canvas, 0, 0, getWidth(), getHeight(), CARD_RADIUS, RAIL, EDGE);
            }
        };
        prompt.setOpaque(false);
        prompt.setBorder(BorderFactory.createEmptyBorder(7, 12, 7, 8));
        prompt.add(label("从系统通知汇入群聊作业", 13, INK, false), BorderLayout.CENTER);
        var actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, SPACING_SMALL, 0));
        actions.setOpaque(false);
        notificationPromptButton = button("允许读取通知", true, event -> activateGuideReminders());
        actions.add(notificationPromptButton);
        prompt.add(actions, BorderLayout.EAST);
        return prompt;
    }

    private void watchGitHubReturn(java.awt.Window window) {
        window.addWindowFocusListener(new WindowAdapter() {
            @Override public void windowGainedFocus(WindowEvent event) { deviceSync.returnedToWindow(); }
        });
    }

    private void openItems() {
        if (settingsWindow != null && settingsWindow.isDisplayable()) settingsWindow.dispose();
        showAgendaPage();
        if (recoveredView != null) restoreAgendaPosition();
        else if (updateReview != null) {
            var review = updateReview;
            updateReview = null;
            restoreAgendaPosition(review.previous());
        }
        list.requestFocusInWindow();
    }

    private void openSources() {
        openSourceStatistics();
    }

    private void showAgendaPage() { showWorkspace(WorkbenchPages.Page.AGENDA, null); }

    private void showIntakePage() { showWorkspace(WorkbenchPages.Page.INTAKE, intakePage); }

    private void showWorkspace(WorkbenchPages.Page page, JComponent body) {
        if (workspace.is(page)) return;
        if (workspace.is(WorkbenchPages.Page.AGENDA)) {
            if (!inlineAssignment.confirmLeave()) return;
            hideActionFeedback();
            inlineAssignment.showing(false);
        }
        agendaWheel.clear();
        workspace.show(page, body);
        if (page == WorkbenchPages.Page.AGENDA) {
            refreshDeadlineColors(System.currentTimeMillis());
            inlineAssignment.showing(true);
        }
    }

    private void openSettings() {
        openSettings(settingsGroup);
    }

    private void openSettings(SettingsView.Group group) {
        if (settingsWindow != null && settingsWindow.isDisplayable()) {
            if (settingsGroup != group) settingsView.show(group);
            settingsWindow.toFront();
            return;
        }
        settingsWindow = new JDialog(frame, "设置");
        watchGitHubReturn(settingsWindow);
        settingsWindow.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        settingsView = createSettingsView();
        settingsWindow.setContentPane(settingsView);
        settingsWindow.setMinimumSize(new Dimension(480, 365));
        var screen = frame.getGraphicsConfiguration().getBounds();
        settingsWindow.setSize(Math.min(655, screen.width - 50), Math.min(695, screen.height - 80));
        settingsWindow.setLocationRelativeTo(frame);
        settingsWindow.setVisible(true);
        settingsView.show(group);
        updateNotificationReplayStatus();
        updateChatStatuses();
        updateCourseStatus();
        updateWebStatus();
    }

    private SettingsView createSettingsView() {
        var view = new SettingsView(group -> settingsGroup = group);
        var general = view.group(SettingsView.Group.GENERAL);
        var connections = view.group(SettingsView.Group.SOURCES);
        var automation = view.group(SettingsView.Group.RULES);
        var services = view.group(SettingsView.Group.SERVICES);
        add(general, appearanceSettings(), SPACING_SMALL);
        add(general, desktopCardSettings(), SPACING_SMALL);
        add(general, backgroundSettings(), SPACING_SMALL);
        add(general, updates.settings(), SPACING_SMALL);
        add(general, quietButton(app.easyddl.core.Feedback.INVITATION,
                event -> WindowsFeedback.show(settingsOwner())), SPACING_SMALL);
        var examples = settingsCard("示例数据");
        var demo = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        demo.add(button("载入示例", false, event -> sample()));
        demo.add(button("清除示例", false, event -> clearSample()));
        demo.add(quietButton("使用引导", event -> replayGuide()));
        add(examples, demo, 0);
        add(general, examples, SPACING_SMALL);
        if (!hasTray()) add(general, quietButton("退出 EasyDDL", event -> requestExit()), SPACING_SMALL);
        add(general, label("EasyDDL · Windows " + System.getProperty("easyddl.version", "开发版"), CAPTION_SIZE, MUTED, false), 0);

        var notice = settingsCard("系统通知");
        add(notice, notificationState, 7);
        add(notice, notificationReplayState, 7);
        add(notice, notificationButton, 0);
        add(connections, notice, SPACING_SMALL);
        addApplicationNoticeSettings(connections);

        var web = settingsCard("网页汇入");
        add(web, webState, 7);
        var webActions = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        webActions.add(button("管理网页源", false, event -> manageFeeds(settingsWindow)));
        webActions.add(button("立即更新", false, event -> refreshFeeds(true)));
        webActions.add(pendingWebButton);
        webActions.add(pendingCalendarButton);
        webActions.add(pendingWebAddressButton);
        add(web, webActions, 0);
        add(connections, web, 0);

        var rules = settingsCard("汇入规则");
        add(rules, summary, 8);
        var intakeActions = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        intakeActions.add(button("编辑规则", false, event -> editRule()));
        intakeActions.add(stopChatButton);
        add(rules, intakeActions, 0);
        add(automation, rules, SPACING_SMALL);
        if (!inbox.itemRules().rules().isEmpty()) {
            var itemRules = settingsCard("事项规则");
            var currentRules = SettingsView.status(inbox.itemRules().summary());
            add(itemRules, currentRules, 6);
            add(itemRules, button(ItemRules.REMOVE_ACTION, false, event -> {
                removeItemRule();
                currentRules.setText(inbox.itemRules().summary());
                itemRules.setVisible(!inbox.itemRules().rules().isEmpty());
            }), 0);
            add(automation, itemRules, 0);
        }

        if (deviceSync.available()) {
            var devices = settingsCard("跨设备同步");
            add(devices, deviceSync.content(), 0);
            add(services, devices, SPACING_SMALL);
        }

        var toolsCard = settingsCard("模型");
        modelSettingState = label("", CAPTION_SIZE, MUTED, false);
        refreshModelSettingState();
        add(toolsCard, modelSettingState, SPACING_SMALL);
        updateLearnedStatus();
        add(toolsCard, learnedStatus, SPACING_SMALL);
        var tools = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        tools.add(button("配置模型", false, event -> configureModel(settingsWindow)));
        tools.add(button(ModelUsage.LABEL, false, event -> showModelUsage(settingsWindow)));
        tools.add(button(AgentPrompt.LABEL, false, event -> editAgentPrompt()));
        add(toolsCard, tools, 0);
        add(toolsCard, replyToneSettings(), SPACING_MEDIUM);
        add(services, toolsCard, 0);
        return view;
    }

    private void refreshModelSettingState() {
        if (modelSettingState == null) return;
        try {
            var configuration = model.configuration();
            modelSettingState.setText(configuration.configured() ? "已配置 · " + configuration.model() : "尚未配置模型");
        } catch (IOException unavailable) {
            modelSettingState.setText("无法读取模型设置");
        }
    }

    private Window settingsOwner() {
        return settingsWindow != null && settingsWindow.isShowing() && settingsWindow.isActive() ? settingsWindow : frame;
    }

    private JPanel appearanceSettings() {
        JPanel card = settingsCard("外观");
        var choice = new JComboBox<>(new DesktopAppearance[]{
                DesktopAppearance.SYSTEM, DesktopAppearance.LIGHT, DesktopAppearance.DARK});
        SettingsView.styleCombo(choice);
        var savedAppearance = DesktopAppearance.read(inbox.directory());
        if (savedAppearance == DesktopAppearance.LIME) {
            choice.setSelectedIndex(-1);
        } else choice.setSelectedItem(savedAppearance);
        choice.getAccessibleContext().setAccessibleName("配色");
        var message = label("", 12, MUTED, false);
        var options = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        options.add(choice);
        options.add(button("自定义配色", false, event -> editAppearance(message)));
        options.add(button("恢复默认外观", false, event -> {
            try {
                DesktopAppearance.SYSTEM.save(inbox.directory());
                InterfaceStyle.DEFAULT.save(inbox.directory());
                choice.setSelectedItem(DesktopAppearance.SYSTEM);
                message.setText("下次打开时生效");
            } catch (IOException unavailable) {
                message.setText("无法保存外观设置");
            }
        }));
        options.add(message);
        add(card, options, 0);
        Runnable describe = () -> {
            boolean customized = choice.getSelectedIndex() < 0 || !InterfaceStyle.DEFAULT.equals(InterfaceStyle.read(inbox.directory()));
            message.setText(customized ? "自定义外观" : choice.getSelectedItem() == appearance ? "" : "下次打开时生效");
        };
        describe.run();
        choice.addActionListener(event -> {
            try {
                ((DesktopAppearance) choice.getSelectedItem()).save(inbox.directory());
                message.setText("下次打开时生效");
            } catch (IOException unavailable) {
                message.setText("无法保存外观设置");
            }
        });
        return card;
    }

    private CustomAppearance currentAppearance() {
        var saved = InterfaceStyle.read(inbox.directory()).colors();
        return saved == null ? CustomAppearance.from(DesktopAppearance.read(inbox.directory()).palette()) : saved;
    }

    private void editAppearance(JLabel message) {
        var form = SettingsView.form();
        var fields = new ArrayList<JTextField>();
        var values = currentAppearance().values();
        for (int index = 0; index < values.size(); index++) {
            var field = new JTextField(values.get(index), 14);
            SettingsView.addField(form, CustomAppearance.LABELS.get(index), field);
            fields.add(field);
        }
        var status = label("", CAPTION_SIZE, urgentText, false);
        add(form, status, SPACING_SMALL);
        SettingsView.dialog(settingsOwner(), "自定义配色", form, 1, save -> {
            for (var listener : save.getActionListeners()) save.removeActionListener(listener);
            save.addActionListener(event -> {
                try {
                    var colors = CustomAppearance.parse(fields.get(0).getText(), fields.get(1).getText(), fields.get(2).getText());
                    InterfaceStyle.read(inbox.directory()).withColors(colors).save(inbox.directory());
                    message.setText("下次打开时生效");
                    SwingUtilities.getWindowAncestor(save).dispose();
                } catch (IllegalArgumentException invalid) { status.setText(invalid.getMessage()); }
                catch (IOException unavailable) { status.setText("暂时无法保存配色。"); }
            });
        }, "取消", "保存");
    }

    private JPanel backgroundSettings() {
        var card = settingsCard("后台运行");
        var message = SettingsView.status("托盘可用时，关闭主窗后，卡片、提醒和同步按设置继续运行。");
        var toggle = new JCheckBox("登录 Windows 后自动运行");
        toggle.setOpaque(false);
        toggle.setEnabled(loginLaunch.available());
        if (!loginLaunch.available()) {
            message.setText(message.getText() + "\n" + loginLaunch.unavailableReason());
        } else {
            try {
                toggle.setSelected(loginLaunch.isEnabled());
            } catch (IOException | InterruptedException failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                message.setText(message.getText() + "\n无法读取登录启动设置，请稍后重试。");
            }
        }
        toggle.addActionListener(event -> {
            boolean desired = toggle.isSelected();
            try {
                loginLaunch.setEnabled(desired);
                message.setText("托盘可用时，关闭主窗后，卡片、提醒和同步按设置继续运行。\n"
                        + (desired ? "已开启，登录后将在后台运行。" : "已关闭登录启动。"));
            } catch (IOException | InterruptedException failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                toggle.setSelected(!desired);
                message.setText("登录启动设置未更新。");
                String detail = failure.getMessage();
                JOptionPane.showMessageDialog(settingsOwner(), "无法更新登录启动设置。"
                                + (detail == null || detail.isBlank() ? "" : "\n" + detail),
                        "EasyDDL", JOptionPane.ERROR_MESSAGE);
            }
            message.revalidate();
        });
        var controls = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        controls.add(toggle);
        add(card, controls, 0);
        add(card, message, 0);
        return card;
    }

    private JPanel desktopCardSettings() {
        var card = settingsCard(DesktopDeadlineCard.TITLE);
        var controls = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        desktopCardToggle = button("", false, event -> desktopDeadlineCard.toggle());
        desktopCardPin = new JCheckBox("尝试固定到桌面");
        desktopCardPin.setOpaque(false);
        desktopCardPin.setToolTipText("尝试让卡片在按 Win+D 显示桌面时保留");
        desktopCardPin.addActionListener(event -> desktopDeadlineCard.pin(desktopCardPin.isSelected()));
        controls.add(desktopCardToggle);
        controls.add(desktopCardPin);
        add(card, controls, 0);
        desktopCardState = label("", 12, MUTED, false);
        add(card, desktopCardState, 0);
        updateDesktopCardSettings();
        return card;
    }

    private void updateDesktopCardSettings() {
        if (desktopCardToggle == null) return;
        boolean enabled = desktopDeadlineCard.enabled();
        desktopCardToggle.setText(enabled ? "关闭卡片" : "添加到桌面");
        desktopCardPin.setSelected(desktopDeadlineCard.pin());
        desktopCardPin.setEnabled(enabled);
        if (enabled && desktopCardPrompt != null) desktopCardPrompt.setVisible(false);
        String message = desktopDeadlineCard.message();
        desktopCardState.setText(message);
        desktopCardState.setVisible(!message.isEmpty());
    }

    private JPanel desktopCardPrompt() {
        var prompt = new JPanel(new BorderLayout(SPACING_MEDIUM, 0)) {
            @Override protected void paintComponent(Graphics canvas) {
                paintRounded(canvas, 0, 0, getWidth(), getHeight(), CARD_RADIUS, RAIL, EDGE);
            }
        };
        prompt.setOpaque(false);
        prompt.setBorder(BorderFactory.createEmptyBorder(3, 12, 3, 1));
        prompt.add(label("把最近 DDL 放到桌面", 13, INK, false), BorderLayout.CENTER);
        var actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, SPACING_SMALL, 0));
        actions.setOpaque(false);
        desktopCardPromptAdd = button("添加", true, event -> acceptDesktopCardRecommendation());
        desktopCardPromptAdd.setToolTipText("关闭窗口后，桌面卡片仍会显示最近的截止时间");
        actions.add(desktopCardPromptAdd);
        actions.add(quietButton("暂不", event -> dismissDesktopCardRecommendation()));
        prompt.add(actions, BorderLayout.EAST);
        return prompt;
    }

    private void maybeRecommendDesktopCard() {
        if (recommendationTried || desktopCardPrompt == null || firstRun || !frame.isVisible()
                || !desktopDeadlineCard.recommendationDue()) return;
        var rows = desktopCardEntries();
        if (!desktopDeadlineCard.shouldRecommend(firstRun, workspace.is(WorkbenchPages.Page.AGENDA), rows)) return;
        recommendationTried = true;
        if (!desktopDeadlineCard.claimRecommendation()) {
            status.setText("无法保存桌面卡片推荐状态。");
            return;
        }
        desktopCardPrompt.setVisible(true);
        desktopCardPrompt.revalidate();
        desktopCardPrompt.repaint();
    }

    private void acceptDesktopCardRecommendation() {
        boolean saved = desktopDeadlineCard.acceptRecommendation();
        desktopCardPrompt.setVisible(false);
        updateDesktopCardSettings();
        status.setText(saved ? "已添加到桌面。" : "桌面卡片已临时开启，但无法保存设置。");
    }

    private void dismissDesktopCardRecommendation() {
        boolean saved = desktopDeadlineCard.declineRecommendation();
        desktopCardPrompt.setVisible(false);
        updateDesktopCardSettings();
        if (!saved) status.setText("无法保存桌面卡片设置。");
    }

    /** Card arrow: open the same submission route as the detail primary action, else fall back to details. */
    private void openDesktopCardSubmission(AgendaSelection.Ref ref) {
        var item = ref == null ? null : inbox.rememberedItem(ref);
        if (item == null) {
            openDesktopCardItem(ref);
            status.setText("这条事项已移除或发生变化，已重新打开事项页。");
            return;
        }
        if (!DesktopDeadlineCard.submissionAvailable(true, item.done(), item.submitted(),
                item.general().status().sourceClosed(), item.link())) {
            openDesktopCardItem(ref);
            status.setText(item.done() || item.submitted() || item.general().status().sourceClosed()
                    ? "这条事项已处理或关闭，已打开详情。"
                    : "这条事项没有可用的提交入口，已打开详情。");
            return;
        }
        if (!selectDesktopCardItem(ref)) return;
        var current = inbox.item(item.id());
        if (current == null) {
            status.setText("这条事项已更新或移除，已在详情中重新读取。");
            return;
        }
        if (!DesktopDeadlineCard.submissionAvailable(true, current.done(), current.submitted(),
                current.general().status().sourceClosed(), current.link())) {
            status.setText("这条事项已更新，没有可用的提交入口，已在详情中显示。");
            return;
        }
        if (selected != current.id()) return;
        openItemLink(current);
    }

    private void showModelUsage(Window owner) {
        var form = SettingsView.form();
        var usage = wrapped(model.usage().describe(), SURFACE);
        usage.setColumns(32);
        usage.setFont(font(BODY_SIZE, false));
        add(form, usage, 0);
        SettingsView.dialog(owner, ModelUsage.LABEL, form, -1, "关闭");
    }

    private JPanel replyToneSettings() {
        var panel = SettingsView.form();
        var heading = label(AgentPrompt.TONE, BODY_SIZE, INK, true);
        add(panel, heading, 0);
        var choices = AgentPrompt.Tone.values();
        var tone = new javax.swing.JSlider(0, choices.length - 1, AgentPrompt.tone(inbox.directory()).ordinal());
        tone.setOpaque(false);
        tone.setMajorTickSpacing(1);
        tone.setSnapToTicks(true);
        tone.setPaintLabels(true);
        tone.setPaintTicks(true);
        tone.getAccessibleContext().setAccessibleName(AgentPrompt.TONE);
        var labels = new java.util.Hashtable<Integer, JLabel>();
        for (var choice : choices) labels.put(choice.ordinal(), label(choice.label, CAPTION_SIZE, BODY, false));
        tone.setLabelTable(labels);
        tone.setUI(new ReplyToneSlider(tone));
        tone.setMaximumSize(new Dimension(310, 52));
        add(panel, tone, 4);
        tone.addChangeListener(event -> {
            if (tone.getValueIsAdjusting()) return;
            try {
                var next = choices[tone.getValue()];
                if (AgentPrompt.tone(inbox.directory()) != next) {
                    AgentPrompt.saveTone(inbox.directory(), next);
                    agentSession = null;
                    agentConfigurationRevision++;
                }
            } catch (IOException unavailable) { status.setText("暂时无法保存回复风格。"); }
        });
        return panel;
    }

    private void editAgentPrompt() {
        var form = SettingsView.form();
        try {
            String defaults = AgentPrompt.WINDOWS;
            var editor = area(AgentPrompt.read(inbox.directory(), defaults), 13);
            editor.setColumns(38);
            editor.setCaretPosition(0);
            editor.getAccessibleContext().setAccessibleName(AgentPrompt.LABEL);
            SettingsView.styleField(editor);
            add(form, wrapped(AgentPrompt.HINT, SURFACE), SPACING_SMALL);
            add(form, scroll(editor), SPACING_SMALL);
            var actions = SettingsView.actions(SURFACE, FlowLayout.LEFT);
            actions.add(quietButton(AgentPrompt.RESET, event -> {
                editor.setText(defaults);
                editor.setCaretPosition(0);
                editor.requestFocusInWindow();
            }));
            add(form, actions, 0);
            while (SettingsView.dialog(settingsWindow, AgentPrompt.LABEL, form, 1, "取消", "保存") == 1) {
                try {
                    AgentPrompt.save(inbox.directory(), editor.getText(), defaults);
                    return;
                } catch (IllegalArgumentException invalid) {
                    JOptionPane.showMessageDialog(settingsWindow, invalid.getMessage());
                } catch (IOException unavailable) {
                    JOptionPane.showMessageDialog(settingsWindow, "无法保存提示词，请检查应用数据目录。");
                }
            }
        } catch (IOException unavailable) {
            JOptionPane.showMessageDialog(settingsWindow, "无法读取提示词。");
        }
    }

    private static JPanel settingsCard(String title) {
        return SettingsView.card(title);
    }

    /** Keep search, check-all and settings reachable when the window is too narrow for the full header. */
    private void fitHeaderActions(Container top) {
        if (top.getWidth() <= 0) return;
        int expanded = searchToggle.getPreferredSize().width + checkAllButton.getPreferredSize().width
                + settingsButton.getPreferredSize().width + 56;
        boolean compact = top.getWidth() < expanded + 700;
        if (headerMore.isVisible() == compact) return;
        headerMore.setVisible(compact);
        checkAllButton.setVisible(!compact);
        settingsButton.setVisible(!compact);
        top.revalidate();
        top.repaint();
    }

    private JPanel content() {
        var style = Theme.style();
        JPanel page = panel(PAPER);
        page.setBorder(BorderFactory.createEmptyBorder(style.gap(17), style.gap(26), 10, style.gap(26)));
        JPanel header = column(PAPER);
        JPanel top = panel(PAPER);
        top.setLayout(new BorderLayout() {
            @Override public void layoutContainer(Container target) {
                var right = getLayoutComponent(EAST);
                if (inboxActions.isVisible() && search.isVisible() && right != null) {
                    int other = right.getPreferredSize().width - search.getPreferredSize().width;
                    search.fitWidth(target.getWidth() - other - 8);
                }
                super.layoutContainer(target);
            }
        });
        var context = column(PAPER);
        context.add(javax.swing.Box.createVerticalGlue());
        nearestDeadline.setVisible(false);
        add(context, nearestDeadline, 0);
        status.setVisible(!status.getText().isBlank());
        status.addPropertyChangeListener("text", event -> {
            // A stale urgent/success tint must not leak onto an unrelated later status line.
            var previous = status.getForeground();
            if (previous != null && (previous.equals(GREEN) || previous.equals(urgentText))) {
                status.setForeground(MUTED);
            }
            status.setVisible(!status.getText().isBlank());
        });
        add(context, status, 0);
        context.add(javax.swing.Box.createVerticalGlue());
        top.add(context, BorderLayout.CENTER);
        JPanel actions = inboxActions;
        // Header actions rest on the paper surface; only their hover/press/focus feedback lifts them.
        for (var action : List.of(searchToggle, checkAllButton, settingsButton, headerMore)) action.setBackground(PAPER);
        checkAllButton.putClientProperty("quietBorder", Boolean.TRUE);
        settingsButton.putClientProperty("quietBorder", Boolean.TRUE);
        headerMore.putClientProperty("quietBorder", Boolean.TRUE);
        search.setVisible(false);
        actions.add(search);
        actions.add(searchToggle);
        search.registerKeyboardAction(event -> setSearchVisible(false), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_FOCUSED);
        queryReturnButton.setVisible(false);
        actions.add(queryReturnButton);
        actions.add(checkAllButton);
        actions.add(settingsButton);
        headerMore.setVisible(false);
        headerMore.setToolTipText("检查全部与设置");
        headerMore.getAccessibleContext().setAccessibleName("更多操作");
        actions.add(headerMore);
        top.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { fitHeaderActions(top); }
        });
        recoveredActions.add(label(AgendaSelection.RECOVERED, 15, INK, true));
        recoveredActions.add(button("返回", false, event -> restoreAgendaPosition()));
        recoveredActions.setVisible(false);
        var commands = row(PAPER, FlowLayout.RIGHT);
        desktopCardPrompt = desktopCardPrompt();
        desktopCardPrompt.setVisible(false);
        desktopCardSlot.setOpaque(false);
        desktopCardSlot.add(desktopCardPrompt);
        commands.add(desktopCardSlot);
        commands.add(actions);
        commands.add(recoveredActions);
        top.add(commands, BorderLayout.EAST);
        add(header, top, 6);
        notificationPrompt = notificationPrompt();
        notificationPrompt.setVisible(false);
        add(header, notificationPrompt, SPACING_SMALL);
        actionFeedback.setLayout(new FlowLayout(FlowLayout.LEFT, SPACING_SMALL, 0));
        actionFeedback.setOpaque(false);
        actionFeedback.setBorder(BorderFactory.createEmptyBorder(0, SPACING_MEDIUM, 0, 6));
        actionFeedback.getAccessibleContext().setAccessibleName("撤销提示");
        actionFeedback.setVisible(false);
        actionFeedbackTimer.setRepeats(false);
        search.onChange(() -> {
            if (beforeSearch == null && !search.query().isEmpty()) beforeSearch = agendaPosition();
            updateReview = null;
            if (search.query().isEmpty()) finishSearch();
            else render(selected);
        });

        dateAxis.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, EDGE),
                BorderFactory.createEmptyBorder(4, 1, 10, 1)));
        JPanel axisTools = column(SURFACE);
        axisTools.setOpaque(false);
        add(axisTools, allDates, 0);
        dateAxis.add(axisTools, BorderLayout.WEST);
        dateStrip.setBackground(PAPER);
        dateSlice.setBackground(PAPER);
        dateSlice.add(dateStrip);
        dateScroll = new JScrollPane(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        dateScroll.setViewport(new DateViewport());
        dateScroll.setViewportView(dateSlice);
        dateScroll.setBackground(PAPER);
        dateScroll.setBorder(BorderFactory.createEmptyBorder(0, 7, 0, 0));
        dateScroll.setPreferredSize(new Dimension(0, 117));
        dateScroll.getAccessibleContext().setAccessibleName("横向日期时间轴");
        dateScroll.setFocusable(true);
        KeyStroke todayKey = KeyStroke.getKeyStroke(KeyEvent.VK_HOME, KeyEvent.ALT_DOWN_MASK);
        int axisFocused = javax.swing.JComponent.WHEN_FOCUSED;
        int axisChildFocused = javax.swing.JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT;
        if (dateScroll.getInputMap(axisFocused).get(todayKey) == null && dateScroll.getInputMap(axisChildFocused).get(todayKey) == null) {
            java.awt.event.ActionListener todayAction = event -> returnToToday();
            dateScroll.registerKeyboardAction(todayAction, todayKey, axisFocused);
            dateScroll.registerKeyboardAction(todayAction, todayKey, axisChildFocused);
        }
        dateScroll.getHorizontalScrollBar().setUnitIncrement(DateCell.WIDTH);
        dateScroll.getVerticalScrollBar().setUnitIncrement(dateRow);
        styleScrollPane(dateScroll);
        installAxisKeys();
        installWheelNavigation(dateScroll, true, this::todayOffset, this::dateArrived, agendaWheel);
        frame.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent event) { resizeTimeline(); }
        });
        dateScroll.getViewport().setBackground(PAPER);
        dateScroll.getViewport().addComponentListener(new ComponentAdapter() {
            private int width;
            @Override public void componentResized(ComponentEvent event) {
                if (width == dateScroll.getViewport().getWidth()) return;
                width = dateScroll.getViewport().getWidth();
                resizeTimelineTail();
            }
        });
        dateAxis.add(dateScroll, BorderLayout.CENTER);
        switch (style.timeline()) {
            case "above" -> add(header, dateAxis, 10);
            case "below" -> {
                var axisFooter = column(PAPER);
                axisFooter.setBorder(BorderFactory.createEmptyBorder(0, 0, WorkbenchPages.SCROLL_CLEARANCE, 0));
                add(axisFooter, dateAxis, 0);
                page.add(axisFooter, BorderLayout.SOUTH);
            }
            default -> dateAxis.setVisible(false);
        }
        page.add(header, BorderLayout.NORTH);

        list.setName("inbox-list");
        list.getAccessibleContext().setAccessibleName("事项");
        list.setBackground(PAPER);
        list.setToolTipText("");
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(Math.max(50, Math.round(style.font(style.gap(58)))));
        // The list tracks its viewport. Otherwise BasicListUI renders the entire semester
        // just to find its preferred width, even when only a few rows fit on screen.
        list.setFixedCellWidth(320);
        list.setBorder(BorderFactory.createEmptyBorder(0, 0, WorkbenchPages.SCROLL_CLEARANCE, 0));
        list.setCellRenderer((widget, item, index, on, focus) ->
                entryRow(item, on, index >= 0 && index == hoveredEntry, focus, index >= 0 && index == firstWaitingDate));
        list.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !rendering) {
                long previous = selected;
                Item item = list.getSelectedValue();
                long next = item == null ? -1 : item.id();
                if (previous != next && !inlineAssignment.confirmLeave()) {
                    rendering = true;
                    try { list.setSelectedValue(inbox.item(previous), false); }
                    finally { rendering = false; }
                    return;
                }
                updateReview = null;
                axisSelected = -1;
                selected = next;
                if (item != null) rememberOpened(item.id());
                detail();
                syncAxisFocus();
                if (item != null) revealTimelineDay(axisDay(item.id()));
            }
        });
        var rowPointer = new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                int index = list.locationToIndex(event.getPoint());
                if (SwingUtilities.isLeftMouseButton(event) && index >= 0
                        && list.getCellBounds(index, index).contains(event.getPoint())) {
                    Item item = rows.get(index);
                    if (item.id() == selected) rememberOpened(item.id());
                }
            }
            @Override public void mouseMoved(MouseEvent event) {
                int index = list.locationToIndex(event.getPoint());
                hover(index >= 0 && list.getCellBounds(index, index).contains(event.getPoint()) ? index : -1);
            }
            @Override public void mouseExited(MouseEvent event) { hover(-1); }

            private void hover(int index) {
                if (hoveredEntry == index) return;
                var outgoing = hoveredEntry < 0 ? null : list.getCellBounds(hoveredEntry, hoveredEntry);
                hoveredEntry = index;
                var incoming = index < 0 ? null : list.getCellBounds(index, index);
                if (outgoing != null) list.repaint(outgoing);
                if (incoming != null) list.repaint(incoming);
            }
        };
        list.addMouseListener(rowPointer);
        list.addMouseMotionListener(rowPointer);
        installListKeys();
        JScrollPane detailScroll = scroll(details);
        this.detailScroll = detailScroll;
        installDetailKeys(detailScroll);
        installWheelNavigation(detailScroll, agendaWheel);
        detailScroll.setBorder(null);
        detailScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        detailScroll.getViewport().setBackground(SURFACE);
        details.addComponentListener(new ComponentAdapter() {
            private int width;
            @Override public void componentResized(ComponentEvent event) {
                if (width == details.getWidth()) return;
                width = details.getWidth();
                for (Component component : details.getComponents()) {
                    if (component instanceof JPanel pane) installDetailInsets(pane);
                    component.invalidate();
                }
                details.revalidate();
            }
        });
        JScrollPane timeline = scroll(list);
        installWheelNavigation(timeline, agendaWheel);
        timeline.setBorder(null);
        timeline.setBackground(PAPER);
        timeline.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        assignmentSummary = new AssignmentSummaryPane(detailScroll);
        inlineAssignment = new InlineAssignmentPane(assignmentSummary, inbox.directory(), zone, text -> status.setText(text.isEmpty() ? " " : text));
        // The undo bar floats inside the detail column, above the dock, and never pushes the list.
        var detailShell = new JLayeredPane() {
            @Override public void doLayout() {
                inlineAssignment.setBounds(0, 0, getWidth(), getHeight());
                if (actionFeedback.isVisible()) {
                    actionFeedback.setBounds(AgendaLayout.feedbackBounds(getWidth(), getHeight(),
                            actionFeedback.getPreferredSize().width));
                }
            }

            @Override public Dimension getPreferredSize() { return inlineAssignment.getPreferredSize(); }
            @Override public Dimension getMinimumSize() { return inlineAssignment.getMinimumSize(); }
        };
        detailShell.setLayout(null);
        detailShell.setOpaque(true);
        detailShell.setBackground(SURFACE);
        detailShell.add(inlineAssignment, JLayeredPane.DEFAULT_LAYER);
        detailShell.add(actionFeedback, JLayeredPane.PALETTE_LAYER);
        detailShell.setComponentZOrder(actionFeedback, 0);
        JSplitPane split = new JSplitPane(style.stacked() ? JSplitPane.VERTICAL_SPLIT : JSplitPane.HORIZONTAL_SPLIT,
                style.listFirst() ? timeline : detailShell, style.listFirst() ? detailShell : timeline);
        split.setName("agenda-panes");
        split.setUI(new BasicSplitPaneUI() {
            @Override public BasicSplitPaneDivider createDefaultDivider() {
                return new BasicSplitPaneDivider(this) {
                    @Override public void paint(Graphics g) { g.setColor(PAPER); g.fillRect(0, 0, getWidth(), getHeight()); }
                };
            }
        });
        split.setBorder(null);
        split.setDividerSize(style.gap(SPACING_SMALL));
        timeline.setMinimumSize(new Dimension(156, 65));
        inlineAssignment.setMinimumSize(new Dimension(320, 100));
        detailShell.setMinimumSize(new Dimension(320, 100));
        double ratio = style.listShare() / 100.0;
        if (!style.listFirst()) ratio = 1 - ratio;
        if (style.panes().equals(InterfaceStyle.DEFAULT.panes()) && style.listShare() == InterfaceStyle.DEFAULT.listShare()) {
            split.setResizeWeight(.33);
            split.setDividerLocation(AgendaLayout.DEFAULT_DIVIDER);
            split.addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent event) {
                    if (split.getWidth() <= 0) return;
                    split.removeComponentListener(this);
                    split.setDividerLocation(AgendaLayout.firstDivider(split.getWidth()));
                }
            });
        } else {
            split.setResizeWeight(ratio);
            double initial = ratio;
            split.addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent event) {
                    split.removeComponentListener(this);
                    split.setDividerLocation(initial);
                }
            });
        }
        var center = new JPanel(new CardLayout());
        center.setOpaque(false);
        agendaPanes = new AgendaWorkspace(split);
        firstImport = new Welcome(this::activateFirstImport,this::sample);
        firstImport.setBorder(BorderFactory.createEmptyBorder(0,0,WorkbenchPages.SCROLL_CLEARANCE,0));
        center.add(agendaPanes,"items");
        center.add(firstImport,"start");
        page.add(center);
        return page;
    }

    /** Keeps the agenda panes readable instead of stretching them across an ultra-wide window. */
    private static final class AgendaWorkspace extends JPanel {
        private final JComponent content;

        AgendaWorkspace(JComponent content) {
            super(null);
            this.content = content;
            setOpaque(true);
            setBackground(PAPER);
            add(content);
        }

        @Override public void doLayout() {
            int width = AgendaLayout.workspaceWidth(getWidth());
            content.setBounds(AgendaLayout.centeredInset(getWidth()), 0, width, getHeight());
        }

        @Override public Dimension getPreferredSize() { return content.getPreferredSize(); }
        @Override public Dimension getMinimumSize() { return content.getMinimumSize(); }
    }

    private void render(long preferred) {
        rendering = true;
        hoveredEntry = -1;
        dates.clear();
        displays.clear();
        itemRoster = inbox.itemRules().rules().isEmpty() ? null : CourseRoster.read(inbox.directory(), System.currentTimeMillis());
        inboxActions.setVisible(recoveredView == null);
        recoveredActions.setVisible(recoveredView != null);
        String query = Intake.normalize(search.query());
        List<Item> filtered = recoveredView != null ? recoveredView.selection().targets(inbox::rememberedItem, Item::id)
                : inbox.items().stream().filter(item -> (channel == null || item.evidence().stream().anyMatch(source -> source.channel() == channel))
                && (query.isEmpty() || Intake.normalize(title(item)).contains(query) || Intake.normalize(item.title()).contains(query) || item.evidence().stream().anyMatch(source ->
                        !source.approximate() && Intake.normalize(source.origin()).contains(query)))).toList();
        long now = System.currentTimeMillis();
        List<Item> pending = filtered.stream().filter(item -> !item.done())
                .sorted(java.util.Comparator.comparing((Item item) -> display(item).priority())
                        .thenComparingInt(item -> Timeline.scanOrder(axisOrder(item), now))
                        .thenComparing(this::axisOrder, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))).toList();
        deadlineEntries = pending.stream().filter(item -> !item.submitted())
                .map(item -> {
                    var deadline = displayedDeadline(item);
                    return deadline == null ? null
                            : new DeadlinePresentation.Entry(inbox.itemRef(item.id()), deadline);
                })
                .filter(java.util.Objects::nonNull).toList();
        refreshNearestDeadline(now);
        renderDates(pending, filtered.stream().filter(Item::done).toList());
        var visible = new ArrayList<Item>();
        var waiting = new ArrayList<Item>();
        for (var item : pending) {
            var point = point(item);
            if (dayFilter != null && !point.day().equals(dayFilter)) continue;
            (waitsForDate(item, point) ? waiting : visible).add(item);
        }
        firstWaitingDate = waiting.isEmpty() ? -1 : visible.size();
        visible.addAll(waiting);
        rows.clear();
        rows.addAll(visible);
        var reviewing = updateReview == null ? null : inbox.rememberedItem(updateReview.item());
        long wanted = reviewing == null ? preferred : reviewing.id();
        int index = -1;
        for (int i = 0; i < visible.size(); i++) if (visible.get(i).id() == wanted) index = i;
        boolean outsideSelectedDay = reviewing == null && preferred >= 0 && preferred == axisSelected && index < 0
                && pending.stream().anyMatch(item -> item.id() == preferred);
        if (reviewing == null && !outsideSelectedDay) axisSelected = -1;
        if (reviewing != null || outsideSelectedDay) {
            list.setSelectedIndex(index);
            revealRow(index);
            selected = wanted;
        } else if (filtered.stream().anyMatch(item -> item.done() && item.id() == preferred)) {
            list.clearSelection();
            selected = preferred;
        } else if (visible.isEmpty()) {
            selected = -1;
        } else {
            index = Math.max(0, index);
            list.setSelectedIndex(index);
            revealRow(index);
            selected = visible.get(index).id();
        }
        rendering = false;
        syncAxisFocus();
        renderUpdateCount();
        renderQueryReturn();
        summary.setText(describe(inbox.rule(), false));
        stopChatButton.setVisible(!inbox.rule().chatAdditions().isEmpty());
        detail();
        desktopDeadlineCard.refresh();
        if (nativeTray()) resident.publish(desktopCardEntries());
        maybeRecommendDesktopCard();
        for (var refresh : List.copyOf(itemAnswerUpdates)) refresh.run();
    }

    /**
     * Reveals an auto-selected row inside the part of the viewport that the floating dock does not
     * cover. A row already clear of the dock keeps the user's current scroll position.
     */
    private void revealRow(int index) {
        if (index < 0) return;
        var viewport = list.getParent() instanceof javax.swing.JViewport candidate ? candidate : null;
        var row = list.getCellBounds(index, index);
        var extent = viewport == null ? null : viewport.getExtentSize();
        if (viewport == null || row == null || extent.width <= 0 || extent.height <= 0) {
            list.ensureIndexIsVisible(index);
            return;
        }
        var safe = viewport.getViewRect();
        int covered = listDockCoverage(viewport);
        if (covered > 0) safe.height = Math.max(1, safe.height - covered - AgendaLayout.NAV_DOCK_GAP);
        int delta = AgendaLayout.scrollDeltaToClear(row, safe);
        if (delta == 0) return;
        int maximum = Math.max(0, viewport.getViewSize().height - extent.height);
        int y = Math.max(0, Math.min(maximum, viewport.getViewPosition().y + delta));
        if (y != viewport.getViewPosition().y) {
            viewport.setViewPosition(new Point(viewport.getViewPosition().x, y));
        }
    }

    /**
     * Keyboard continuity for the agenda: arrows move the list selection, Enter enters the reading
     * column, and Esc returns to the same row. Enter never activates an action by itself, so a
     * keyboard user can read before choosing what to do.
     */
    private void installListKeys() {
        int when = JComponent.WHEN_FOCUSED;
        list.getInputMap(when).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open-reading-column");
        list.getActionMap().put("open-reading-column", new javax.swing.AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) {
                if (list.getSelectedValue() == null) return;
                focusDetail();
            }
        });
    }

    private void installDetailKeys(JScrollPane pane) {
        pane.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "back-to-list");
        pane.getActionMap().put("back-to-list", new javax.swing.AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) { returnToList(); }
        });
    }

    /** Moves focus to the first real control in the detail column, keeping its scroll position. */
    private void focusDetail() {
        var control = firstControl(details);
        if (control != null && control.requestFocusInWindow()) return;
        if (detailScroll != null) {
            detailScroll.setFocusable(true);
            detailScroll.requestFocusInWindow();
        }
    }

    private static JComponent firstControl(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JButton button && button.isEnabled() && button.isShowing()) return button;
            if (child instanceof Container container) {
                var nested = firstControl(container);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private void returnToList() {
        int index = list.getSelectedIndex();
        list.requestFocusInWindow();
        if (index >= 0) {
            list.ensureIndexIsVisible(index);
            revealRow(index);
        }
    }

    /** Left/right walk the date axis in reading order; Home is the existing Alt+Home "today". */
    private void installAxisKeys() {
        int when = JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT;
        dateScroll.registerKeyboardAction(event -> stepAxisFocus(-1),
                KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), when);
        dateScroll.registerKeyboardAction(event -> stepAxisFocus(1),
                KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), when);
    }

    private void stepAxisFocus(int direction) {
        if (axisNodes.isEmpty()) return;
        var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        int index = -1;
        if (focus instanceof DateNode node) index = axisNodes.indexOf(node);
        else if (focus != null) {
            for (int i = 0; i < axisNodes.size(); i++) {
                if (SwingUtilities.isDescendingFrom(focus, axisNodes.get(i))) { index = i; break; }
            }
        }
        int next = AgendaKeyboard.axisStep(index, axisNodes.size(), direction);
        if (next < 0 || next >= axisNodes.size()) return;
        axisNodes.get(next).requestFocusInWindow();
    }

    private void focusAxisDay(LocalDate day) {
        if (day == null) return;
        for (var node : axisNodes) {
            if (node.day.date().equals(day) && node.requestFocusInWindow()) return;
        }
    }

    /** Actual painted dock area where it crosses the list viewport; zero when they do not meet. */
    private int listDockCoverage(javax.swing.JViewport viewport) {
        if (!list.isShowing() || !navigation.isShowing()) return 0;
        var area = navigation.surfaceArea();
        if (area == null || area.isEmpty()) return 0;
        var origin = SwingUtilities.convertPoint(navigation, 0, 0, viewport);
        area.translate(origin.x, origin.y);
        area.grow(2, 2);
        var visible = new Rectangle(0, 0, viewport.getWidth(), viewport.getHeight());
        return Math.min(AgendaLayout.dockOcclusion(visible, area), WorkbenchPages.SCROLL_CLEARANCE);
    }

    private List<WidgetAgenda.Row> desktopCardEntries() {
        var candidates = inbox.items().stream()
                .filter(item -> item.evidence().stream().anyMatch(evidence -> !evidence.approximate()))
                .filter(item -> !item.done() && !item.submitted() && !item.sample())
                .map(item -> new WidgetAgenda.Candidate(inbox.itemRef(item.id()), title(item), item.kind(), "",
                        displayedDeadline(item), item.general().status(), item.done(), item.submitted(),
                        dateUnconfirmed(item), item.sample())).toList();
        return WidgetAgenda.nextThree(candidates, System.currentTimeMillis(), zone);
    }

    private void openDesktopCardItem(AgendaSelection.Ref ref) {
        if (selectDesktopCardItem(ref)) inlineAssignment.returnToSummary();
    }

    private boolean selectDesktopCardItem(AgendaSelection.Ref ref) {
        restoreMainWindow();
        var item = ref == null ? null : inbox.rememberedItem(ref);
        if (item == null) {
            openItems();
            if (ref != null) {
                status.setText("这条事项已移除");
                desktopDeadlineCard.refresh();
            }
            return false;
        }
        if (settingsWindow != null && settingsWindow.isDisplayable()) settingsWindow.dispose();
        recoveredView = null;
        updateReview = null;
        dayFilter = null;
        channel = null;
        beforeSearch = null;
        search.reset();
        return openDetails(item.id());
    }

    private boolean showRecovered(List<AgendaSelection.Ref> refs) {
        var selection = new AgendaSelection(refs);
        var targets = selection.targets(inbox::rememberedItem, Item::id);
        if (targets.isEmpty()) return false;
        var previous = recoveredView != null ? recoveredView.previous() : updateReview == null ? agendaPosition() : updateReview.previous();
        updateReview = null;
        recoveredView = new RecoveredView(selection, previous);
        dayFilter = null;
        expandedOriginals = -1;
        previousDays = List.of();
        showAgendaPage();
        render(-1);
        var spans = targets.stream().map(item -> new TimelineFocus.Span(item.id(), point(item).day())).toList();
        var reveal = TimelineFocus.dayFor(spans, targets.getFirst().id());
        SwingUtilities.invokeLater(() -> revealTimelineDay(reveal));
        return true;
    }

    private void restoreAgendaPosition() {
        if (recoveredView == null) return;
        var previous = recoveredView.previous();
        recoveredView = null;
        restoreAgendaPosition(previous);
    }

    private AgendaPosition agendaPosition() {
        return new AgendaPosition(dayFilter, selected, selected < 0 ? null : inbox.itemRef(selected),
                selected >= 0 && axisSelected == selected, expandedOriginals,
                dateScroll.getViewport().getViewPosition(), ((javax.swing.JViewport) list.getParent()).getViewPosition(),
                ((javax.swing.JViewport) details.getParent()).getViewPosition());
    }

    private void restoreAgendaPosition(AgendaPosition previous) {
        dayFilter = previous.day();
        var item = previous.item() == null ? null : inbox.rememberedItem(previous.item());
        long preferred = item == null ? previous.selected() : item.id();
        axisSelected = previous.openedFromAxis() ? preferred : -1;
        expandedOriginals = item != null && previous.originals() == previous.selected() ? item.id() : previous.originals();
        render(preferred);
        var expectedRecovery = recoveredView;
        var expectedReview = updateReview;
        var expectedDay = dayFilter;
        var expectedChannel = channel;
        var expectedSearch = search.query();
        long expectedItem = selected;
        SwingUtilities.invokeLater(() -> {
            if (!frame.isDisplayable() || recoveredView != expectedRecovery || updateReview != expectedReview
                    || !java.util.Objects.equals(dayFilter, expectedDay) || channel != expectedChannel
                    || selected != expectedItem || !search.query().equals(expectedSearch)) return;
            // A restored window did not have final text widths or dock bounds when the
            // detail was built. Resolve them before clamping a saved reading position.
            if (detailPane != null) {
                installDetailInsets(detailPane);
                frame.validate();
            }
            restoreViewport(dateScroll.getViewport(), previous.axis());
            restoreViewport((javax.swing.JViewport) list.getParent(), previous.list());
            restoreViewport((javax.swing.JViewport) details.getParent(), previous.detail());
        });
    }

    private static void restoreViewport(javax.swing.JViewport viewport, Point position) {
        var content = viewport.getViewSize();
        var extent = viewport.getExtentSize();
        viewport.setViewPosition(new Point(Math.min(position.x, Math.max(0, content.width - extent.width)),
                Math.min(position.y, Math.max(0, content.height - extent.height))));
    }

    private void renderUpdateCount() {
        int count = inbox.updateCount();
        navigation.unread(count);
        if (sourceStatisticsWindow != null) sourceStatisticsWindow.unread(count);
    }

    private void renderQueryReturn() {
        var previous = inbox.agendaSelection();
        queryReturnButton.setVisible(previous != null && previous.canReturn(System.currentTimeMillis()));
    }

    private void showUpdates() {
        if (updateReview == null) showUpdates(null);
        else returnToUpdates();
    }

    private void returnToUpdates() {
        var review = updateReview;
        if (review == null) return;
        var item = inbox.rememberedItem(review.item());
        var position = item == null ? review.position() : new AgendaUpdate.Position(item.id(), review.position().index(), review.position().offset());
        updateReview = null;
        restoreAgendaPosition(review.previous());
        SwingUtilities.invokeLater(() -> {
            if (frame.isDisplayable()) {
                openSources();
                showUpdates(position);
            }
        });
    }

    private void showUpdates(AgendaUpdate.Position position) {
        var owner = frame;
        var pending = inbox.updates();
        if (pending.isEmpty()) {
            renderUpdateCount();
            if (workspace.is(WorkbenchPages.Page.SOURCES)) JOptionPane.showMessageDialog(frame, "暂无未读更新", AgendaUpdate.HEADING, JOptionPane.PLAIN_MESSAGE);
            else status.setText("暂无未读更新");
            return;
        }
        var memory = inbox.ruleSnapshot().memory();
        var focus = memory.focusedUpdates();
        long now = System.currentTimeMillis();
        var roster = focus == null ? null : CourseRoster.read(inbox.directory(), now);
        var names = focus != null && focus.query().usesApplicationTargets() ? applicationNotices.knownNames() : Map.<String, String>of();
        var focusedQuery = focus == null ? null : AppAgenda.resolve(focus.query(), names, applicationNotices.queryLinks()).query();
        boolean scoped = focusedQuery != null && focusedQuery.usesTargets();
        var updates = new ArrayList<AgendaUpdate.Row>();
        for (var mark : pending) {
            var item = inbox.item(mark.itemId());
            if (item == null) continue;
            var ref = inbox.itemRef(item.id());
            var event = mark.change() == null ? null : AgendaActivity.answer(mark.change(), inbox.activity(item.id()));
            boolean prioritized = focusedQuery != null && focusedQuery.relatesToUpdate(agendaFact(item, point(item), roster, scoped, names.keySet(), List.of()),
                    event, now, zone);
            updates.add(new AgendaUpdate.Row(mark, ref, title(item), event, prioritized, ref == null ? null : itemEntry(item)));
        }
        if (updates.isEmpty()) return;
        updates.sort(java.util.Comparator.comparing(AgendaUpdate.Row::focused).reversed());
        var list = new JList<>(updates.toArray(AgendaUpdate.Row[]::new)) {
            @Override public boolean getScrollableTracksViewportWidth() { return true; }
        };
        list.setCellRenderer((widget, value, index, selected, focused) -> updateRow(value, selected));
        list.setFixedCellHeight(51);
        list.setBackground(PAPER);
        list.getAccessibleContext().setAccessibleName(AgendaUpdate.HEADING);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int start = position == null ? 0 : position.in(updates);
        list.setSelectedIndex(start);
        var pane = scroll(list);
        pane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        pane.setPreferredSize(new Dimension(540, Math.min(330, updates.size() * list.getFixedCellHeight() + 4)));
        if (position != null) SwingUtilities.invokeLater(() -> {
            var cell = list.getCellBounds(start, start);
            if (cell != null) restoreViewport(pane.getViewport(), new Point(0, Math.max(0, cell.y - position.offset())));
        });
        var body = column(PAPER);
        if (focus != null) add(body, label(AgendaUpdate.focusLabel(focus), 13, MUTED, false), 8);
        add(body, pane, 0);
        addListedEntry(body, list, index -> updates.get(index).ref(), index -> updates.get(index).entry(), false);
        var choices = new ArrayList<>(List.of("查看详情", AgendaUpdate.REVIEWED, "关闭"));
        if (!memory.savedQueries().isEmpty()) choices.add(AgendaUpdate.FOCUS);
        int result = JOptionPane.showOptionDialog(owner, body, AgendaUpdate.HEADING, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, choices.toArray(), choices.getFirst());
        if (result == 0 && list.getSelectedIndex() >= 0) {
            int index = list.getSelectedIndex();
            var ref = updates.get(index).ref();
            var item = ref == null ? null : inbox.rememberedItem(ref);
            if (item == null) error(AgendaItemQuery.UNAVAILABLE);
            else {
                showAgendaPage();
                var cell = list.getCellBounds(index, index);
                int offset = cell == null ? 0 : cell.y - pane.getViewport().getViewPosition().y;
                updateReview = new UpdateReview(ref, agendaPosition(), new AgendaUpdate.Position(item.id(), index, offset));
                rememberOpened(item.id());
                render(item.id());
            }
        } else if (result == 1) {
            apply(() -> {
                inbox.reviewUpdates(pending.getFirst().sequence());
                renderUpdateCount();
            });
        } else if (result == 3) chooseUpdateFocus(memory);
    }

    private JPanel updateRow(AgendaUpdate.Row update, boolean selected) {
        var color = selected ? SELECTED : PAPER;
        var row = column(color);
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, EDGE),
                BorderFactory.createEmptyBorder(6, 12, 4, 12)));
        String caption = update.caption(zone);
        row.getAccessibleContext().setAccessibleName(update.title() + "，" + caption);
        add(row, label(update.title(), 14, INK, true), 2);
        add(row, label(caption, 12, MUTED, false), 0);
        return row;
    }

    private void addListedEntry(JPanel body, JList<?> list, java.util.function.IntFunction<AgendaSelection.Ref> refAt,
                                java.util.function.IntFunction<ItemActions.Entry> entryAt, boolean fromQuery) {
        var actions = row(PAPER, FlowLayout.LEFT);
        var open = button("", false, event -> {
            int index = list.getSelectedIndex();
            var entry = index < 0 ? null : entryAt.apply(index);
            if (entry == null) return;
            closeDialog(body);
            openItemEntry(refAt.apply(index), entry, fromQuery);
        });
        actions.add(open);
        Runnable update = () -> {
            int index = list.getSelectedIndex();
            var entry = index < 0 ? null : entryAt.apply(index);
            if (entry != null) open.setText(entry.label());
            actions.setVisible(entry != null);
        };
        list.addListSelectionListener(event -> { if (!event.getValueIsAdjusting()) update.run(); });
        update.run();
        add(body, actions, 5);
    }

    private ItemActions.Entry itemEntry(Item item) {
        if (item.kind() == Kind.HOMEWORK && !ChaoxingConnect.assignmentLink(item.link())) return null;
        var originals = item.kind() == Kind.EVENT ? item.evidence().stream().filter(record -> !record.approximate())
                .map(DesktopInbox.Evidence::body).toList() : List.<String>of();
        return ItemActions.entry(item.kind(), item.link(), item.submitted(), item.general().status(), originals);
    }

    private void leaveAgenda(AgendaSelection.Ref ref) {
        try { inbox.rememberAgendaDeparture(ref, System.currentTimeMillis()); }
        catch (IOException unavailable) { status.setText("无法保存查询位置。"); }
        renderQueryReturn();
    }

    private void openItemEntry(AgendaSelection.Ref ref, ItemActions.Entry entry, boolean fromQuery) {
        if (fromQuery) leaveAgenda(ref);
        var item = inbox.rememberedItem(ref);
        if (item == null) { error(AgendaItemQuery.UNAVAILABLE); return; }
        if (!entry.equals(itemEntry(item))) {
            openAnswerDetails(ref, null);
            status.setText(AgendaUpdate.ENTRY_CHANGED);
            return;
        }
        if (embeddedAssignment(item)) {
            if (openDetails(item.id())) openItemLink(item);
        }
        else {
            rememberOpened(item.id());
            openItemLink(item);
        }
    }

    private void chooseUpdateFocus(InstructionMemory memory) {
        var queries = memory.savedQueries();
        var labels = new ArrayList<>(List.of(AgendaUpdate.BY_TIME));
        queries.forEach(query -> labels.add(query.name()));
        var choices = new JList<>(labels.toArray(String[]::new));
        choices.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        var focus = memory.focusedUpdates();
        choices.setSelectedIndex(focus == null ? 0 : queries.indexOf(focus) + 1);
        var pane = scroll(choices);
        pane.setPreferredSize(new Dimension(350, Math.min(260, Math.max(72, labels.size() * 24))));
        if (!ask(AgendaUpdate.FOCUS, pane, "使用")) return;
        int index = choices.getSelectedIndex();
        if (index >= 0) followUpdates(index == 0 ? null : queries.get(index - 1), true);
    }

    private void followUpdates(SavedAgendaQuery focus, boolean reopen) {
        try {
            apply(() -> {
                inbox.followUpdates(focus);
                status.setText(AgendaUpdate.focusResult(focus));
                if (reopen) SwingUtilities.invokeLater(this::showUpdates);
            });
        } catch (IllegalArgumentException stale) { error(stale.getMessage()); }
    }

    private HomeworkDates.Date recoveredDate(Item item) {
        return recoveredBasis(item).date();
    }

    private DeadlineBasis recoveredBasis(Item item) {
        return dates.computeIfAbsent(item.id(), id -> inbox.recoveredDeadlineBasis(item, inbox.itemRules(), itemRoster));
    }

    private HomeworkDates.Date recoverDate(Item item, ItemRules rules, CourseRoster roster) {
        if (item.correctedDeadline() != null) return item.correctedDeadline();
        return inbox.recoveredDeadline(item, rules, roster);
    }

    private Long exactDate(Item item) {
        return HomeworkDates.exactTime(null, currentDate(item));
    }

    private HomeworkDates.Date currentDate(Item item) {
        return DeadlineBasis.effective(item.correctedDeadline(), () -> DeadlineBasis.source(item.due(), zone, () -> recoveredDate(item)));
    }

    private HomeworkDates.Date displayedDeadline(Item item) {
        return DeadlinePresentation.eligible(item.kind(), item.general().status(), dateUnconfirmed(item),
                item.general().allDay(), currentDate(item));
    }

    private void refreshNearestDeadline(long now) {
        var nearest = DeadlinePresentation.nearestItem(deadlineEntries.stream(), now, zone);
        nearestDeadline.setText(nearest == null ? "" : nearest.summary());
        nearestDeadline.setVisible(nearest != null);
        long ref = nearest == null ? -1 : nearest.ref().id();
        if (ref == nearestDeadlineRef) return;
        nearestDeadlineRef = ref;
        nearestAxisDay = axisDay(ref);
        if (dateStrip != null) dateStrip.repaint();
    }

    /** Keeps the axis emphasis tied to item ids even when the list reorders around them. */
    private void syncAxisFocus() {
        selectedAxisDay = axisDay(selected);
        nearestAxisDay = axisDay(nearestDeadlineRef);
        if (dateStrip != null) dateStrip.repaint();
    }

    private LocalDate axisDay(long id) {
        if (id <= 0) return null;
        var item = inbox.item(id);
        return item == null ? null : point(item).day();
    }

    private static boolean dateUnconfirmed(Item item) { return item.attention() && item.correctedDeadline() == null; }

    private boolean applicationDeadlineConflict(Item item) {
        return item.kind() == Kind.OTHER && item.correctedDeadline() == null && recoveredBasis(item).applicationConflict();
    }

    private boolean waitsForDate(Item item, Timeline.Point point) {
        return point.needsDeadline(item.kind()) || applicationDeadlineConflict(item);
    }

    private Timeline.Point point(Item item) {
        if (item.general().allDay() != null) return Timeline.allDay(item.general().allDay());
        var date = currentDate(item);
        if (date == null && item.general().status().awaitingDeadline()) return Timeline.pendingDeadline(item.updated(), zone);
        return date == null ? Timeline.point(null, item.updated(), zone) : date.point(zone);
    }

    private boolean refreshCourseOpenActions(long now) {
        var latest = CourseChecks.openActions(inbox.directory(), now, zone);
        if (latest.equals(courseOpenActions)) return false;
        courseOpenActions = latest;
        return true;
    }

    private String courseOpenAction(Item item) {
        if (item.kind() != Kind.HOMEWORK || item.sample() || item.done() || item.submitted()
                || item.general().status().sourceClosed()) return "";
        String key = CourseLinks.assignmentKey(item.link());
        return key == null ? "" : courseOpenActions.getOrDefault(key, "");
    }

    private String withCourseOpenAction(Item item, String caption) {
        String action = courseOpenAction(item);
        return action.isEmpty() ? caption : action + " · " + caption;
    }

    private Timeline.DeadlineStatus deadlineStatus(Item item, Timeline.Point point, long now) {
        boolean closed = item.general().status().sourceClosed();
        if (!closed && (dateUnconfirmed(item) || applicationDeadlineConflict(item))) return Timeline.DeadlineStatus.UNDATED;
        Long exact = item.general().allDay() == null ? exactDate(item) : null;
        return Timeline.deadlineStatus(point, exact, item.done() || item.submitted(), closed, now, zone);
    }

    private void colorAxisDeadline(JComponent component, List<Item> items, long now) {
        var state = Timeline.DeadlineStatus.PAST;
        for (Item item : items) {
            state = state.prominentWith(deadlineStatus(item, point(item), now));
        }
        boolean historical = items.stream().allMatch(this::historical);
        if (component instanceof DeadlineCaption caption) caption.color(state, historical);
        if (component instanceof DateNode date) {
            date.tone = state;
            date.historical = historical;
            date.repaint();
        }
    }

    /** Completed, submitted and source-closed items keep quiet marks even after their due time. */
    private boolean historical(Item item) {
        return item.done() || item.submitted() || item.general().status().sourceClosed();
    }

    private void setAxisDeadlineColor(JComponent control, List<Item> items) {
        axisDeadlineColors.put(control, items);
        colorAxisDeadline(control, items, System.currentTimeMillis());
    }

    private JLabel detailDeadlineCaption(String text, int size, boolean bold, Item item) {
        var caption = new DeadlineCaption(text, size, bold,
                deadlineStatus(item, point(item), System.currentTimeMillis()), historical(item));
        detailDeadlineColors.add(caption);
        return caption;
    }

    private void refreshDeadlineColors(long now) {
        refreshNearestDeadline(now);
        axisDeadlineColors.forEach((component, items) -> colorAxisDeadline(component, items, now));
        var shown = inbox.item(selected);
        if (shown != null) {
            var state = deadlineStatus(shown, point(shown), now);
            boolean historical = historical(shown);
            detailDeadlineColors.forEach(label -> label.color(state, historical));
            if (detailDeadlineCard != null) refreshDeadlineCard(shown, now, state);
        }
        list.repaint();
    }

    private void refreshDeadlineCard(Item item, long now, Timeline.DeadlineStatus state) {
        var date = displayedDeadline(item);
        if (date == null) return;
        var card = DeadlinePresentation.card(date, now, zone, state == Timeline.DeadlineStatus.URGENT);
        if (date.time() == null) card = new DeadlinePresentation.Card(card.time() + " · " + Timeline.TIME_PENDING, "");
        detailDeadlineCard.refresh(card, state, historical(item));
    }

    private JComponent knownDeadline(Item item, String caption, boolean original) {
        if (item.kind() != Kind.HOMEWORK || displayedDeadline(item) == null) return detailDeadlineCaption(caption, 14, false, item);
        long now = System.currentTimeMillis();
        detailDeadlineCard = new Theme.DeadlineCard(original);
        refreshDeadlineCard(item, now, deadlineStatus(item, point(item), now));
        return detailDeadlineCard;
    }

    private Long axisOrder(Item item) {
        if (item.general().allDay() != null) return item.general().allDay().atStartOfDay(zone).toInstant().toEpochMilli();
        var date = currentDate(item);
        return date == null ? null : date.order(zone);
    }

    private ItemRules.Facts itemFacts(Item item, CourseRoster roster) {
        var point = point(item);
        return inbox.itemFacts(item, roster, point.deadline() ? point.day() : null);
    }

    private ItemRules.Display display(Item item) {
        return displays.computeIfAbsent(item.id(), id -> inbox.itemRules().rules().isEmpty()
                ? new ItemRules.Display(item.title(), ItemRules.Priority.NORMAL) : inbox.itemRules().apply(itemFacts(item, itemRoster)));
    }

    private String title(Item item) { return display(item).title(); }

    private void clearDate() {
        updateReview = null;
        dayFilter = null;
        render(selected);
    }

    private void renderDates(List<Item> items, List<Item> processed) {
        LocalDate today = LocalDate.now(zone);
        var branches = new LinkedHashMap<LocalDate, List<Item>>();
        var points = new ArrayList<Timeline.Point>();
        for (Item item : items) {
            var point = point(item);
            if (waitsForDate(item, point)) continue;
            points.add(point);
            branches.computeIfAbsent(point.day(), ignored -> new ArrayList<>()).add(item);
        }
        var completed = new LinkedHashMap<LocalDate, List<Item>>();
        for (Item item : processed) {
            LocalDate date = Timeline.processedDay(item.completedAt(), item.correctedDeadline() == null ? item.due() : axisOrder(item),
                    item.updated(), today, zone);
            completed.computeIfAbsent(date, ignored -> new ArrayList<>()).add(item);
        }
        List<Timeline.Day> days = Timeline.days(points, completed.keySet(), today);
        if (dayFilter != null && !branches.containsKey(dayFilter)) dayFilter = null;
        allDates.setVisible(dayFilter != null);
        dateAxis.setVisible(!Theme.style().timeline().equals("hidden") && !days.isEmpty());
        if (dateAxis.getParent() instanceof JPanel parent && Theme.style().timeline().equals("below"))
            parent.setVisible(dateAxis.isVisible());
        boolean positionChanged = !today.equals(previousTimelineToday) || !days.equals(previousDays) || dateStrip.getComponentCount() == 0;
        boolean changed = positionChanged || rowSizeChanged() || !branches.equals(previousBranches) || !completed.equals(previousCompleted)
                || !inbox.itemRules().equals(previousItemRules) || !courseOpenActions.equals(previousAxisCourseActions);
        previousItemRules = inbox.itemRules();
        previousTimelineToday = today;
        previousDays = days;
        previousBranches = branches;
        previousCompleted = completed;
        previousAxisCourseActions = courseOpenActions;
        if (!changed) { dateStrip.repaint(); return; }
        int scroll = dateScroll.getHorizontalScrollBar().getValue();
        Integer previousAxis = axisPosition();
        var previousLayout = dateLayout;
        todayNode = null;
        axisNodes.clear();
        axisDeadlineColors.clear();
        dateStrip.removeAll();
        dateTail = null;
        dateLayout = null;
        dateBranchRightEdges = Map.of();
        datePulse.stop();
        datePulseX = -1;
        if (days.isEmpty()) {
            dateHeight = 70;
            dateSlice.setPreferredSize(new Dimension(0, 0));
            dateStrip.setSize(0, 0);
        } else {
            var layout = Timeline.layout(days, today, dayFilter == null ? today : dayFilter, DateCell.WIDTH);
            dateRow = AgendaLayout.timelineRow(frame.getHeight(), layout.upperRows() + layout.lowerRows());
            dateScroll.getVerticalScrollBar().setUnitIncrement(dateRow);
            int axisY = 24 + layout.upperRows() * dateRow;
            int height = axisY + 24 + layout.lowerRows() * dateRow;
            dateHeight = height + 17;
            int end = 0;
            for (Timeline.Slot slot : layout.slots()) {
                Timeline.Day day = slot.day();
                int gap = slot.left() - end;
                if (gap > 0) addAxisView(new DateGap(axisY), end, 0, gap, height);
                var cell = new DateCell(slot, today, branches.getOrDefault(day.date(), List.of()),
                        completed.getOrDefault(day.date(), List.of()), axisY);
                addAxisView(cell, slot.left(), 0, DateCell.WIDTH, height);
                axisNodes.add(cell.node);
                end = slot.left() + DateCell.WIDTH;
            }
            dateLayout = layout;
            dateTail = new DateGap(axisY);
            addAxisView(dateTail, end, 0, 0, height);
            int baseWidth = 2 * DateCell.WIDTH - DateCell.DOT_X - 12;
            var widthLimits = layout.branchWidthLimits(12);
            var rightEdges = new HashMap<LocalDate, Integer>();
            for (var slot : layout.slots()) {
                var dayItems = branches.getOrDefault(slot.day().date(), List.of());
                for (int i = 0; i < dayItems.size(); i++) {
                    int x = slot.left() + DateCell.DOT_X + 7;
                    var preview = axisItem(dayItems.get(i));
                    int itemWidth = Math.max(baseWidth,
                            Math.min(widthLimits.get(slot.day().date()), preview.getPreferredSize().width));
                    addAxisView(preview, x, axisItemTop(slot.above(), axisY, i), itemWidth, dateRow - 3);
                    rightEdges.merge(slot.day().date(), x + itemWidth, Math::max);
                }
            }
            dateBranchRightEdges = Map.copyOf(rightEdges);
            resizeTimelineTail();
            SwingUtilities.invokeLater(() -> {
                if (dateLayout != layout) return;
                resizeTimelineTail();
                dateScroll.validate();
                int offset = positionChanged ? layout.scrollAfterChange(previousLayout, scroll,
                        dateScroll.getViewport().getWidth(), dayFilter == null) : scroll;
                dateScroll.getHorizontalScrollBar().setValue(offset);
                alignDateAxis(previousAxis);
            });
        }
        dateStrip.revalidate();
        dateStrip.repaint();
        resizeTimeline();
    }

    private int todayOffset() {
        if (todayNode == null || dateLayout == null || dateScroll.getViewport().getWidth() <= 0) return -1;
        return Math.max(dateLayout.recentStart(), todayNode.getParent().getX() + DateCell.WIDTH / 2
                - dateScroll.getViewport().getWidth() / 2);
    }

    private void returnToToday() {
        int target = todayOffset();
        if (target < 0) return;
        var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        boolean focusOnAxis = focus == dateScroll
                || focus != null && SwingUtilities.isDescendingFrom(focus, dateScroll);
        dateScroll.getHorizontalScrollBar().setValue(target);
        if (focusOnAxis && (!todayNode.isEnabled() || !todayNode.requestFocusInWindow())) dateScroll.requestFocusInWindow();
    }

    private Integer axisPosition() {
        return dateLayout == null ? null : 24 + dateLayout.upperRows() * dateRow
                - dateScroll.getViewport().getViewPosition().y;
    }

    private void alignDateAxis(Integer previousAxis) {
        var viewport = dateScroll.getViewport();
        int axisY = 24 + dateLayout.upperRows() * dateRow;
        int target = previousAxis == null ? viewport.getHeight() * 2 / 3 : previousAxis;
        if (viewport.getHeight() > 0) restoreViewport(viewport, new Point(viewport.getViewPosition().x, Math.max(0, axisY - target)));
    }

    private boolean rowSizeChanged() {
        return dateLayout != null && dateRow != AgendaLayout.timelineRow(frame.getHeight(), dateLayout.upperRows() + dateLayout.lowerRows());
    }

    private void resizeTimeline() {
        if (rowSizeChanged()) {
            renderDates(previousBranches.values().stream().flatMap(List::stream).toList(),
                    previousCompleted.values().stream().flatMap(List::stream).toList());
            return;
        }
        int height = AgendaLayout.timelineHeight(frame.getHeight(), dateHeight);
        if (dateScroll.getPreferredSize().height != height) {
            dateScroll.setPreferredSize(new Dimension(0, height));
            dateAxis.revalidate();
        }
    }

    private void resizeTimelineTail() {
        if (dateTail == null || dateLayout == null) return;
        int width = dateLayout.tail(dateScroll.getViewport().getWidth(), dateBranchRightEdges);
        int height = dateTail.getHeight();
        dateTail.setSize(width, height);
        dateStrip.setBounds(0, 0, dateLayout.width() + width, height);
        var size = dateStrip.getSize();
        if (!dateSlice.getPreferredSize().equals(size)) {
            dateSlice.setPreferredSize(size);
            if (dateScroll.getViewport().getWidth() > 0) dateScroll.getViewport().setViewSize(size);
            dateSlice.revalidate();
        }
        dateSlice.repaint();
    }

    private void dateArrived(int offset, boolean rapid) {
        int today = todayOffset();
        if (today < 0 || !motionEnabled()) return;
        int day = (int) Math.round((offset - today) / (double) DateCell.WIDTH);
        int marker = todayNode.getParent().getX() + DateCell.DOT_X + day * DateCell.WIDTH;
        if (marker < 0 || marker >= dateStrip.getWidth()) return;
        repaintDatePulse();
        if (!rapid && dateLayout.slots().stream().anyMatch(slot -> slot.left() + DateCell.DOT_X == marker)) {
            datePulseX = -1;
            datePulse.stop();
            return;
        }
        datePulseX = marker;
        rapidDatePulse = rapid;
        datePulseStart = System.nanoTime();
        datePulse.start();
        repaintDatePulse();
    }

    private void tickDatePulse() {
        repaintDatePulse();
        if (datePulseProgress() < 1 && dateStrip.isShowing()) return;
        datePulseX = -1;
        datePulse.stop();
    }

    private double datePulseProgress() {
        return Math.min(1, (System.nanoTime() - datePulseStart) / (rapidDatePulse ? 110_000_000.0 : 210_000_000.0));
    }

    private float dateLabelScale(int marker) {
        var viewport = dateScroll.getViewport();
        int width = viewport.getWidth();
        if (width <= DateCell.WIDTH) return 1f;
        int today = todayNode == null ? viewport.getViewPosition().x : todayNode.getParent().getX() + DateCell.DOT_X;
        return timelineDateScale(marker, today, viewport.getViewPosition().x, width);
    }

    private void repaintDatePulse() {
        if (dateLayout == null || datePulseX < 0) return;
        dateStrip.repaint(datePulseX - 15, 24 + dateLayout.upperRows() * dateRow - 15, 30, 30);
    }

    private void paintDatePulse(Graphics canvas) {
        if (dateLayout == null || datePulseX < 0 || !motionEnabled()) return;
        double progress = datePulseProgress();
        if (progress >= 1) return;
        int y = 24 + dateLayout.upperRows() * dateRow;
        var graphics = (Graphics2D) canvas.create();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setComposite(java.awt.AlphaComposite.SrcOver.derive((float) ((rapidDatePulse ? .34 : .24) * (1 - progress))));
            graphics.setColor(ACCENT_TEXT);
            if (rapidDatePulse) graphics.fillRoundRect(datePulseX - 8, y + 6, 16, 3, 3, 3);
            else {
                double radius = 5 + 7 * revealProgress(progress);
                graphics.draw(new java.awt.geom.Ellipse2D.Double(datePulseX - radius, y - radius, 2 * radius, 2 * radius));
            }
        } finally { graphics.dispose(); }
    }

    private void addAxisView(Component view, int x, int y, int width, int height) {
        view.setBounds(x, y, width, height);
        dateStrip.add(view, 0);
    }

    private int axisItemTop(boolean above, int axisY, int index) {
        return above ? axisY - 22 - (index + 1) * dateRow : axisY + 22 + index * dateRow;
    }

    private void openAxisItem(Item item) {
        var viewport = (javax.swing.JViewport) list.getParent();
        var position = viewport.getViewPosition();
        axisSelected = item.id();
        var day = point(item).day();
        openDetails(item.id());
        restoreViewport(viewport, position);
        // Reveal only after the rebuilt axis has settled, and only for a day that still has a slot.
        SwingUtilities.invokeLater(() -> revealTimelineDay(day));
    }

    /** Pans to a stable day without inventing a position when the day is absent from the axis. */
    private void revealTimelineDay(LocalDate day) {
        if (day == null || dateLayout == null || dateScroll == null) return;
        Timeline.Slot target = null;
        for (var slot : dateLayout.slots()) {
            if (slot.day().date().equals(day)) {
                target = slot;
                break;
            }
        }
        if (target == null) return;
        var viewport = dateScroll.getViewport();
        int width = viewport.getWidth();
        if (width <= 0) return;
        int left = target.left();
        int right = left + DateCell.WIDTH;
        int position = viewport.getViewPosition().x;
        int margin = Math.max(8, DateCell.WIDTH / 2);
        if (left >= position + margin && right <= position + width - margin) return;
        var bar = dateScroll.getHorizontalScrollBar();
        int maximum = Math.max(0, bar.getMaximum() - bar.getVisibleAmount());
        int destination = Math.max(0, Math.min(maximum, left + DateCell.WIDTH / 2 - width / 2));
        axisReveal.stop();
        if (!motionEnabled()) {
            bar.setValue(destination);
            return;
        }
        axisRevealFrom = position;
        axisRevealTo = destination;
        axisRevealStarted = System.nanoTime();
        axisReveal.start();
    }

    private void tickAxisReveal() {
        if (dateScroll == null || !dateScroll.isShowing()) {
            axisReveal.stop();
            return;
        }
        float elapsed = Math.min(1f, (System.nanoTime() - axisRevealStarted) / (float) (MOTION_MILLIS * 1_000_000L));
        int value = axisRevealFrom + Math.round((axisRevealTo - axisRevealFrom) * (float) revealProgress(elapsed));
        dateScroll.getHorizontalScrollBar().setValue(value);
        if (elapsed >= 1f) axisReveal.stop();
    }

    private void rememberOpened(long id) {
        beforeSearch = null;
        try { inbox.rememberOpened(id, System.currentTimeMillis()); }
        catch (IOException unavailable) { status.setText("无法记住最近打开的事项。"); }
    }

    private boolean openDetails(long id) {
        if (selected != id && workspace.is(WorkbenchPages.Page.AGENDA) && !inlineAssignment.confirmLeave()) return false;
        showAgendaPage();
        updateReview = null;
        rememberOpened(id);
        render(id);
        return selected == id;
    }

    private void showCompleted(LocalDate date, List<Item> items) {
        if (items.size() == 1) {
            openDetails(items.getFirst().id());
            return;
        }
        JList<String> titles = new JList<>(items.stream().map(this::title).toArray(String[]::new));
        titles.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        titles.setSelectedIndex(0);
        titles.setVisibleRowCount(Math.min(items.size(), 9));
        if (ask(Timeline.label(date, LocalDate.now(zone)) + " · 已处理", scroll(titles), "查看事项")) {
            int index = titles.getSelectedIndex();
            if (index >= 0) openDetails(items.get(index).id());
        }
    }

    private static void selected(JButton control, boolean active) {
        control.setBackground(active ? SELECTED : RAIL);
        control.setForeground(active ? ACCENT_TEXT : INK);
        control.setSelected(active);
    }

    /**
     * Deadline colour hierarchy: open urgent/overdue stays red; the nearest future item keeps
     * OCHRE even while selected (selection is carried by the row surface); other selected rows use
     * INK; every remaining row follows BODY.
     */
    private Color listTimeColor(Item item, boolean selected, Timeline.DeadlineStatus status, boolean historical) {
        if (status == Timeline.DeadlineStatus.URGENT
                || status == Timeline.DeadlineStatus.PAST && !historical) return Theme.urgentText;
        if (item.id() == nearestDeadlineRef) return OCHRE;
        if (selected) return INK;
        return BODY;
    }

    private JPanel entryRow(Item item, boolean on, boolean hovered, boolean focus, boolean showWaitingSection) {
        var marker = point(item);
        long now = System.currentTimeMillis();
        var stateColor = deadlineStatus(item, marker, now);
        boolean historical = historical(item);
        boolean compact = list.getWidth() > 0 && list.getWidth() < 222;
        JPanel row = new JPanel(new BorderLayout(SPACING_MEDIUM, 0)) {
            @Override protected void paintComponent(Graphics canvas) {
                super.paintComponent(canvas);
                if (!on && !hovered && !focus) return;
                var graphics = (Graphics2D) canvas.create();
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int arc = BUTTON_RADIUS * 2;
                graphics.setColor(on ? SELECTED : RAIL);
                graphics.fillRoundRect(4, 2, getWidth() - 8, getHeight() - 4, arc, arc);
                if (focus) {
                    graphics.setColor(MUTED);
                    graphics.drawRoundRect(4, 2, getWidth() - 9, getHeight() - 5, arc, arc);
                }
                graphics.dispose();
            }
        };
        row.setOpaque(false);
        row.setBorder(BorderFactory.createEmptyBorder(showWaitingSection ? 4 : SPACING_SMALL, SPACING_LARGE,
                showWaitingSection ? 3 : SPACING_SMALL, SPACING_MEDIUM));
        JPanel meta = column(PAPER);
        meta.setOpaque(false);
        String fullTitle = title(item);
        String change = item.amended() ? "已改期" : item.general().status().label;
        String state = dateUnconfirmed(item) ? "待确认" : change;
        if (showWaitingSection) add(meta, label(Timeline.WAITING_FOR_DATE, SUPPORTING_TEXT_SIZE, MUTED, true), 0);
        add(meta, ellipsisLabel(fullTitle, ITEM_TITLE_SIZE, on ? INK : BODY, true), 2);
        var deadline = displayedDeadline(item);
        if (deadline != null) {
            var timing = DeadlinePresentation.row(deadline, now, zone, stateColor == Timeline.DeadlineStatus.URGENT);
            String timeText = deadline.approximate() && !timing.time().startsWith("约") ? "约 " + timing.time() : timing.time();
            String noteText = deadline.time() == null ? Timeline.TIME_PENDING : timing.note();
            String support = withCourseOpenAction(item, state);
            if (item.sample()) support = support.isEmpty() ? "示例" : support + " · 示例";
            String timingText = noteText.isBlank() ? timeText : timeText + " · " + noteText;
            row.setToolTipText("事项 " + fullTitle + " · " + timingText + (support.isEmpty() ? "" : " · " + support));
            Color timeColor = listTimeColor(item, on, stateColor, historical);
            if (compact) {
                var caption = new DeadlineCaption(timingText, CAPTION_SIZE, false, stateColor, historical);
                caption.setForeground(timeColor);
                add(meta, caption, 0);
                row.add(meta);
                return row;
            }
            if (!support.isEmpty()) add(meta, label(support, CAPTION_SIZE, MUTED, false), 0);
            var stamp = column(PAPER);
            stamp.setOpaque(false);
            var time = new DeadlineCaption(timeText, SECTION_SIZE, true, stateColor, historical);
            time.setForeground(timeColor);
            time.setHorizontalAlignment(JLabel.RIGHT);
            var note = label(noteText, CAPTION_SIZE, MUTED, false);
            note.setHorizontalAlignment(JLabel.RIGHT);
            stamp.setLayout(new java.awt.GridLayout(2, 1));
            stamp.add(time);
            stamp.add(note);
            row.add(stamp, BorderLayout.EAST);
            row.add(meta);
            return row;
        }
        String date = applicationDeadlineConflict(item) ? Timeline.CONFLICTING_DEADLINE
                : marker.scanTime(item.kind(), LocalDate.now(zone), dayFilter == null);
        String caption = date + (state.isEmpty() ? "" : "  ·  " + state) + (item.sample() ? "  ·  示例" : "");
        row.setToolTipText("事项 " + fullTitle + " · " + withCourseOpenAction(item, caption));
        add(meta, new DeadlineCaption(withCourseOpenAction(item, caption), 12, false, stateColor, historical), 0);
        row.add(meta);
        return row;
    }

    private void detail() {
        boolean changedItem = shownDetail != selected;
        shownDetail = selected;
        detailDeadlineColors.clear();
        detailDeadlineCard = null;
        if (expandedOriginals != selected) expandedOriginals = -1;
        workSections.clear();
        details.removeAll();
        JPanel pane = column(SURFACE);
        detailPane = pane;
        AssignmentDraftForm answer = null;
        installDetailInsets(pane);
        if (updateReview != null) add(pane, button(AgendaUpdate.RETURN, false, event -> returnToUpdates()), 10);
        Item item = inbox.item(selected);
        if (inlineAssignment != null) inlineAssignment.followSelection(embeddedAssignment(item) ? item.link() : null);
        boolean readingWorkContent = loadWorkContent(item);
        boolean empty = item == null && recoveredView == null && search.query().isBlank()
                && channel == null && dayFilter == null && inbox.items().isEmpty();
        if (empty) {
            var entry = courseEntry();
            firstImport.configure(entry.label(),entry.detail(),true);
        }
        var center = agendaPanes.getParent();
        ((CardLayout) center.getLayout()).show(center, empty ? "start" : "items");
        if (item == null) {
            if (recoveredView != null) {
                if (previousCompleted.isEmpty()) add(pane, label(AgendaSelection.RECOVERED_MISSING, 16, MUTED, false), 0);
            } else if (!search.query().isBlank() || channel != null || dayFilter != null) {
                add(pane, label(dayFilter != null && search.query().isBlank() && channel == null
                        ? "这一天没有待处理事项" : "没有匹配的待处理事项", 16, MUTED, false), 0);
                var recovery = detailActions();
                if (!search.query().isBlank()) {
                    recovery.add(button("清除搜索", false, event -> setSearchVisible(false)));
                }
                if (dayFilter != null) {
                    recovery.add(button("显示全部日期", false, event -> clearDate()));
                }
                if (channel != null) {
                    recovery.add(button("显示全部来源", false, event -> {
                        channel = null;
                        render(selected);
                    }));
                }
                add(pane, recovery, SPACING_SMALL);
            } else if (!empty) {
                add(pane, label("暂无待处理事项", 16, MUTED, false), 0);
            }
        } else {
            boolean cancelled = item.general().status() == GeneralItems.Status.CANCELLED;
            String courseAction = courseOpenAction(item);
            boolean originalDeadline = !courseAction.isEmpty()
                    && deadlineStatus(item, point(item), System.currentTimeMillis()) == Timeline.DeadlineStatus.PAST;
            String completion = ItemActions.state(item.kind(), item.done(), item.submitted(), item.general().status());
            add(pane, detailTitle(title(item)), 5);
            String detailState = item.sample() ? DemoAgenda.status(completion) : completion;
            if (!detailState.isEmpty()) {
                var state = item.general().status().awaitingDeadline()
                        ? detailDeadlineCaption(detailState, 12, false, item) : label(detailState, 12, MUTED, false);
                add(pane, state, 10);
            }
            var course = item.evidence().reversed().stream().filter(source -> source.channel() == Channel.CHAOXING
                    && !source.origin().isBlank()).findFirst().orElse(null);
            if (item.kind() == Kind.HOMEWORK && course != null && !title(item).startsWith(course.origin() + "：")) {
                add(pane, label(course.origin(), 13, MUTED, false), 4);
            }
            if (!cancelled && item.general().allDay() != null) {
                add(pane, knownDeadline(item, item.general().allDay() + "  全天", originalDeadline), 3);
            } else if (!cancelled && item.correctedDeadline() != null) {
                var correction = item.correctedDeadline();
                add(pane, knownDeadline(item, "截止  " + DeadlineEdit.display(correction, zone), originalDeadline), 3);
                var source = item.due() == null ? inbox.recoveredDeadline(item, inbox.itemRules(), itemRoster) : HomeworkDates.fromTime(item.due(), false, zone);
                String basis = "本机校正" + (source != null && !source.equals(correction) ? " · 来源 " + DeadlineEdit.display(source, zone) : "");
                add(pane, wrapped(basis, SURFACE), 6);
                addDetailReminder(pane, item);
            } else if (!cancelled && item.due() != null) {
                String when = item.kind() == Kind.SCHEDULE ? "开始" : item.kind() == Kind.OTHER ? "事项时间"
                        : item.kind() == Kind.EVENT ? "报名截止" : originalDeadline ? "原截止" : "截止";
                add(pane, knownDeadline(item, when + "  " + date(item.due()), originalDeadline), 3);
                addDetailReminder(pane, item);
            } else if (!cancelled && recoveredDate(item) != null) {
                var found = recoveredDate(item);
                String when = found.point(zone).recoveredCaption(item.kind());
                if (originalDeadline && when.startsWith("截止")) when = "原" + when;
                add(pane, knownDeadline(item, when, originalDeadline), 3);
                if (found.approximate()) {
                    add(pane, wrapped(DeadlinePresentation.APPROXIMATE_BASIS + "。"
                            + DeadlinePresentation.APPROXIMATE_REMINDER, PAPER), 6);
                } else if (found.time() == null) {
                    add(pane, wrapped("原文仅标明日期。" + DeadlinePresentation.DATE_ONLY_REMINDER, PAPER), 6);
                } else {
                    add(pane, label("根据已收录原文提取", 12, MUTED, false), 4);
                    addDetailReminder(pane, item);
                }
            } else if (!cancelled && !item.general().status().awaitingDeadline() && (item.kind() == Kind.HOMEWORK || item.kind() == Kind.EVENT)) {
                add(pane, detailDeadlineCaption(Timeline.WAITING_FOR_DATE, 13, false, item), 7);
            }
            if (item.done() && item.general().status().awaitingDeadline()) add(pane, label(item.general().status().label, 13, MUTED, false), 7);
            if (!cancelled && applicationDeadlineConflict(item)) add(pane, wrapped(Timeline.APP_DEADLINE_CONFLICT, PAPER), 8);
            else if (dateUnconfirmed(item)) add(pane, wrapped("来源时间冲突或信息不足，请核对下方原文。", PAPER), 8);

            if (!courseAction.isEmpty()) add(pane, label(courseAction, 13, ACCENT_TEXT, true), 3);
            if (item.sample() && item.kind() == Kind.HOMEWORK) {
                String instructions = DemoAgenda.instructions(item.evidence().stream().map(source -> source.body()));
                if (!instructions.isEmpty()) add(pane, wrapped(instructions, SURFACE), SPACING_LARGE);
            }
            JPanel actions = detailActions();
            boolean courseAssignment = !item.general().status().sourceClosed() && item.kind() == Kind.HOMEWORK
                    && ChaoxingConnect.assignmentLink(item.link());
            boolean localAssignment = embeddedAssignment(item) && !item.done() && !item.submitted();
            if (courseAssignment && !localAssignment) {
                actions.add(button(ItemActions.label(item.kind(), item.link(), item.submitted()), true, event -> openItemLink(item)));
            } else if (!localAssignment && !item.general().status().sourceClosed() && item.link() != null) {
                var entry = item.kind() == Kind.EVENT ? itemEntry(item) : null;
                String action = entry == null ? ItemActions.label(item.kind(), item.link()) : entry.label();
                actions.add(button(action + "  ↗", true, event -> openItemLink(item)));
            } else if (item.kind() == Kind.HOMEWORK && item.link() == null && !item.sample()
                    && item.updated() >= CourseReview.cutoff(System.currentTimeMillis(), zone)) {
                var platform = SourceCoverage.restoredCourseProvider(inbox.rule(), inbox.syncedReceipts(item.id()).keySet());
                if (platform != null) actions.add(button("从" + platform.label + "补齐作业", false,
                        event -> launchChaoxing(Provider.valueOf(platform.name()), false, CourseRecovery.DETAIL)));
            }
            if (item.sample() && !item.amended() && item.title().contains("多元函数")) {
                actions.add(button("模拟收到延期", false, event -> changeSample()));
            }
            for (Component button : actions.getComponents()) button.setFont(font(CAPTION_SIZE, false));
            if (actions.getComponentCount() != 0) add(pane, actions, SPACING_LARGE);
            var management = detailActions(true);
            if (!item.general().status().sourceClosed() && !item.submitted()) {
                management.add(button(item.done() ? "恢复待处理" : "标记已处理", false,
                        event -> changeDone(item, (JButton) event.getSource())));
            }
            JButton more = moreButton(event -> {
                var anchor = (JButton) event.getSource();
                var menu = roundedMenu();
                if (!item.done() && !item.submitted() && DeadlineEdit.eligible(item.kind(), item.general())) {
                    menu.add(menuAction("校正截止时间", choice -> {
                        var target = inbox.deadlineTarget(item.id());
                        if (target != null) draft(target);
                        else error(AgendaSelection.STALE);
                    }));
                }
                if (courseAssignment && !item.sample()) {
                    menu.add(menuAction("在独立作答窗口打开", choice -> openWork(item.id(), item.link())));
                }
                menu.add(menuAction("删除事项", choice -> delete(item)));
                menu.show(anchor, 0, anchor.getHeight() + 4);
            });
            more.getAccessibleContext().setAccessibleName("更多事项操作");
            management.add(more);
            for (Component button : management.getComponents()) button.setFont(font(CAPTION_SIZE, false));
            if (item.kind() == Kind.HOMEWORK) addWorkDetail(pane, item);
            if (missingWorkContent(item)) {
                add(pane, label(readingWorkContent ? "正在读取作业正文…" : "暂未读到作业正文。", 12, MUTED, false), 6);
            } else if (!item.sample() && item.kind() == Kind.HOMEWORK && item.workDetail() == null
                    && (item.link() == null || item.general().status().sourceClosed())) {
                add(pane, label(course == null ? "原文里没有提交链接。" : "同步课程作业后，可在这里打开作答窗口。", 12, MUTED, false), 8);
            }
            if (localAssignment) answer = inlineAssignment.localDraft(item.link(), action -> {
                if (!openInlineAssignment(item, action)) status.setText("暂时无法连接课程平台，草稿仍保留。");
            }, () -> openWork(item.id(), item.link()));
            if (!localAssignment && embeddedAssignment(item)) {
                var archive = inlineAssignment.archivedDraft(item.link());
                if (archive != null) add(pane, archive, 8);
            }
            add(pane, management, SPACING_MEDIUM);
            addOriginals(pane, item, course);
        }
        details.add(pane, BorderLayout.NORTH);
        assignmentSummary.showAnswer(answer);
        if (changedItem && details.getParent() instanceof javax.swing.JViewport viewport) {
            viewport.setViewPosition(new Point());
        }
        details.revalidate();
        details.repaint();
    }

    private int detailPadding() {
        var style = Theme.style();
        int width = details.getWidth();
        int padding = style.gap(Math.clamp(width / 14, SPACING_LARGE, 28));
        int reading = AgendaLayout.readingWidth(width, style.width());
        return Math.max(padding, (width - reading + 1) / 2);
    }

    private int detailWidth() { return details.getWidth() - 2 * detailPadding(); }

    private void installDetailInsets(JPanel pane) {
        int side = detailPadding();
        int bottom = SPACING_SMALL;
        if (Theme.style().timeline().equals("below")) bottom = SPACING_MEDIUM;
        else if (workspace != null && navigation.getParent() != null && details.getWidth() > 0) {
            int left = SwingUtilities.convertPoint(details, side, 0, navigation).x;
            boolean reading = selected >= 0 && expandedOriginals == selected;
            int contentWidth = Math.max(0, details.getWidth() - 2 * side);
            int rowWidth = reading ? contentWidth : Math.min(contentWidth, 158);
            int dockCenter = navigation.getWidth() / 2;
            int dockRadius = Math.min(dockCenter, 139);
            boolean controlsClear = selected >= 0 && !reading
                    && AgendaLayout.trailingActions(contentWidth, rowWidth, dockCenter - left);
            if (!controlsClear && left < dockCenter + dockRadius && left + rowWidth > dockCenter - dockRadius) {
                bottom = AgendaLayout.NAV_DETAIL_BOTTOM;
            }
        }
        bottom = AgendaLayout.feedbackInset(bottom, actionFeedback.isVisible());
        var prior = pane.getInsets();
        if (prior.left != side || prior.bottom != bottom) {
            pane.setBorder(BorderFactory.createEmptyBorder(Theme.style().gap(SPACING_LARGE), side, bottom, side));
        }
    }

    private JPanel detailActions() { return detailActions(false); }

    private JPanel detailActions(boolean footer) {
        var layout = new FlowLayout(FlowLayout.LEFT, 7, 3) {
            @Override public void layoutContainer(Container target) {
                int content = super.preferredLayoutSize(target).width - getHgap() * 2;
                boolean trailing = footer && navigation.getParent() != null && SwingUtilities.isDescendingFrom(target, details)
                        && AgendaLayout.trailingActions(target.getWidth(), Math.max(content, 158),
                        SwingUtilities.convertPoint(navigation, navigation.getWidth() / 2, 0, target).x);
                setAlignment(trailing ? FlowLayout.RIGHT : FlowLayout.LEFT);
                super.layoutContainer(target);
                for (Component child : target.getComponents()) {
                    if (child.isVisible()) child.setLocation(child.getX() + (trailing ? getHgap() : -getHgap()), child.getY());
                }
            }

            @Override public Dimension preferredLayoutSize(Container target) {
                var natural = super.preferredLayoutSize(target);
                int width = detailWidth();
                if (width <= 0 || natural.width <= width) return natural;
                int available = width - 2 * getHgap();
                int height = 2 * getVgap();
                int used = 0;
                int rowHeight = 0;
                for (var child : target.getComponents()) {
                    if (!child.isVisible()) continue;
                    var size = child.getPreferredSize();
                    if (used > 0 && used + size.width > available) {
                        height += rowHeight + getVgap();
                        used = 0;
                        rowHeight = 0;
                    }
                    used += size.width + getHgap();
                    rowHeight = Math.max(rowHeight, size.height);
                }
                return new Dimension(width, height + rowHeight);
            }
        };
        var actions = new JPanel(layout);
        actions.setBackground(SURFACE);
        return actions;
    }

    private JTextArea detailTitle(String value) {
        JTextArea title = new JTextArea() {
            @Override public Dimension getPreferredSize() {
                int width = detailWidth();
                if (width <= 0) return super.getPreferredSize();
                var text = getUI().getRootView(this);
                text.setSize(width, Short.MAX_VALUE);
                return new Dimension(width, (int) Math.ceil(text.getPreferredSpan(javax.swing.text.View.Y_AXIS)));
            }
        };
        title.setEditable(false);
        if (title.getCaret() instanceof javax.swing.text.DefaultCaret caret)
            caret.setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE);
        title.setText(value);
        title.setLineWrap(true);
        title.setWrapStyleWord(true);
        title.setFont(font(PAGE_TITLE_SIZE, true));
        title.setForeground(INK);
        title.setBackground(SURFACE);
        title.setMargin(new java.awt.Insets(0, 0, 0, 0));
        title.setBorder(null);
        return title;
    }

    private void addOriginals(JPanel pane, Item item, DesktopInbox.Evidence course) {
        List<DesktopInbox.Evidence> records = item.evidence().reversed();
        if (records.isEmpty()) return;
        boolean open = expandedOriginals == item.id();
        var originals = new Theme.RevealPanel();
        originals.setLayout(new javax.swing.BoxLayout(originals, javax.swing.BoxLayout.Y_AXIS));
        originals.setBackground(SURFACE);
        originals.setVisible(open);
        if (open) fillOriginals(originals, item, course, records);
        var provenance = column(SURFACE);
        provenance.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        provenance.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, EDGE), BorderFactory.createEmptyBorder(5, 0, 0, 0)));
        var toggle = new JButton(originalLabel(open, records.size()));
        toggle.putClientProperty("html.disable", true);
        toggle.setFont(font(12, false));
        toggle.setForeground(MUTED);
        toggle.setOpaque(false);
        toggle.setContentAreaFilled(false);
        toggle.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 5));
        toggle.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        toggle.addActionListener(event -> {
            boolean expand = !originals.isVisible();
            expandedOriginals = expand ? item.id() : -1;
            installDetailInsets(pane);
            if (expand && originals.getComponentCount() == 0) fillOriginals(originals, item, course, records);
            var viewport = details.getParent() instanceof javax.swing.JViewport candidate ? candidate : null;
            var position = viewport == null ? null : viewport.getViewPosition();
            var control = (JButton) event.getSource();
            control.setText(originalLabel(expand, records.size()));
            disclosure(control, expand);
            if (expand) {
                originals.setVisible(true);
                originals.reveal();
            } else {
                originals.collapse();
            }
            pane.revalidate();
            pane.repaint();
            // The disclosure changes height in place; the user's reading position stays put.
            if (viewport != null && position != null) {
                SwingUtilities.invokeLater(() -> {
                    if (viewport.isShowing()) viewport.setViewPosition(position);
                });
            }
        });
        disclosure(toggle, open);
        var sourceRow = detailActions(true);
        sourceRow.add(toggle);
        add(provenance, sourceRow, 2);
        add(provenance, originals, 0);
        add(pane, provenance, 0);
    }

    private static String originalLabel(boolean open, int count) {
        return (open ? "收起来源原文" : "展开来源原文") + " · " + count + " 条";
    }

    private void fillOriginals(JPanel pane, Item item, DesktopInbox.Evidence course, List<DesktopInbox.Evidence> records) {
        for (var source : records) {
            if (source.approximate()) continue;
            JPanel card = column(RAIL);
            card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 2, 0, 0, EDGE),
                    BorderFactory.createEmptyBorder(10, 12, 10, 12)));
            String name = source.copiedFromWechat() ? (course == null ? "群聊原文" : course.origin()) : source.origin();
            String origin = source.channel().label + (name.isEmpty() ? "" : " · " + name);
            add(card, label(origin, 12, ACCENT_TEXT, true), 4);
            add(card, label(date(source.time()), 11, MUTED, false), 5);
            add(card, wrapped(source.body(), RAIL), 0);
            if (source.link() != null && !source.link().equals(item.link())) {
                add(card, button("打开这条来源的链接", false, event -> {
                    if (ChaoxingConnect.assignmentLink(source.link())) openWork(item.id(), source.link());
                    else openLink(source.link());
                }), 0);
            }
            add(pane, card, 7);
        }
        var approximate = records.stream().filter(DesktopInbox.Evidence::approximate).toList();
        if (!approximate.isEmpty()) add(pane, button("查看旧版微信识别记录", false,
                event -> previousWechatRecognition(approximate)), 8);
    }

    private void previousWechatRecognition(List<DesktopInbox.Evidence> records) {
        String message = records.isEmpty() ? "没有旧版微信截图识别记录。" : records.stream()
                .map(source -> date(source.time()) + " · " + source.origin() + "\n" + source.body())
                .collect(java.util.stream.Collectors.joining("\n\n"));
        JTextArea text = area(message, 14);
        text.setColumns(48);
        text.setEditable(false);
        text.setCaretPosition(0);
        JOptionPane.showMessageDialog(frame, scroll(text), "旧版微信识别记录", JOptionPane.PLAIN_MESSAGE);
    }

    private void addWorkDetail(JPanel pane, Item item) {
        var work = item.workDetail();
        if (work == null) return;
        var brief = work.brief();
        addWorkSection(pane, WorkBrief.Section.OVERVIEW, brief.displayOverview(item.title()));
        addWorkSection(pane, WorkBrief.Section.PROMPTS, brief.displayPrompts());
        for (var image : brief.images()) {
            add(pane, courseMedia.image(image, () -> inlineAssignment.preview("作业图片", image.href())), 6);
        }
        var files = brief.files();
        if (files.isEmpty()) return;
        var heading = label("附件", SECTION_SIZE, INK, true);
        workSections.put(WorkBrief.Section.ATTACHMENTS, heading);
        var header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.add(heading, BorderLayout.WEST);
        header.add(label(files.size() + " 个文件", CAPTION_SIZE, MUTED, false), BorderLayout.EAST);
        add(pane, header, SPACING_SMALL);
        var attachments = new JPanel() {
            @Override protected void paintComponent(Graphics canvas) {
                paintRounded(canvas, 0, 0, getWidth(), getHeight(), CARD_RADIUS, PAPER, EDGE);
            }
        };
        attachments.setLayout(new javax.swing.BoxLayout(attachments, javax.swing.BoxLayout.Y_AXIS));
        attachments.setOpaque(false);
        attachments.setBorder(BorderFactory.createEmptyBorder(2, 1, 2, 1));
        boolean first = true;
        for (var file : files) {
            var card = new JPanel(new BorderLayout(SPACING_SMALL, 0));
            card.setOpaque(false);
            if (!first) {
                var divider = new JPanel();
                divider.setOpaque(false);
                divider.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createEmptyBorder(0, SPACING_MEDIUM, 0, SPACING_MEDIUM),
                        BorderFactory.createMatteBorder(1, 0, 0, 0, EDGE)));
                divider.setPreferredSize(new Dimension(0, 1));
                divider.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
                add(attachments, divider, 0);
            }
            first = false;
            card.setBorder(BorderFactory.createEmptyBorder(SPACING_SMALL, SPACING_MEDIUM, SPACING_SMALL, SPACING_SMALL));
            var info = column(PAPER);
            info.setOpaque(false);
            var name = wrapped(file.name(), PAPER);
            name.setOpaque(false);
            add(info, name, file.metadata().isEmpty() ? 0 : 3);
            if (!file.metadata().isEmpty()) add(info, label(file.metadata(), CAPTION_SIZE, MUTED, false), 0);
            card.add(info, BorderLayout.CENTER);
            var actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            actions.setOpaque(false);
            if (CourseMedia.previewable(file)) {
                String address = file.embedId().isEmpty() ? file.href() : CourseMedia.preview(item.link(), file);
                var preview = courseMedia.action("预览", file.name(), event -> inlineAssignment.preview(file.name(), address));
                actions.add(preview);
            }
            if (CourseMedia.downloadable(file)) {
                var download = courseMedia.action("下载", file.name(), event ->
                        courseMedia.download((JButton) event.getSource(), item.link(), file));
                actions.add(download);
            }
            if (actions.getComponentCount() > 0) {
                var controls = new JPanel(new java.awt.GridBagLayout());
                controls.setOpaque(false);
                controls.add(actions);
                card.add(controls, BorderLayout.EAST);
            }
            add(attachments, card, 0);
        }
        add(pane, attachments, SPACING_MEDIUM);
    }

    private static boolean missingWorkContent(Item item) {
        return embeddedAssignment(item) && (item.workDetail() == null || !item.workDetail().brief().hasAssignmentContent(item.title()));
    }

    private static boolean needsWorkContent(Item item) {
        return missingWorkContent(item) || embeddedAssignment(item) && item.workDetail() != null
                && !WorkAttachments.scanned(item.workDetail().attachments());
    }

    private boolean canReadWorkContent(Item item, long now) {
        if (!needsWorkContent(item)) return false;
        var provider = Provider.forAssignment(item.link());
        Long attempted = workContentAttempts.get(CourseLinks.assignmentKey(item.link()));
        return provider != null && provider.core().active() && (attempted == null || now < attempted
                || now - attempted >= WORK_CONTENT_RETRY);
    }

    private boolean loadWorkContent(Item item) {
        if (item != null && java.util.Objects.equals(workContentAddress, item.link()) && workContentRead != null) return true;
        long now = System.currentTimeMillis();
        if (!canReadWorkContent(item, now)) return false;
        return workContentRead != null || startWorkContent(item, now);
    }

    private void preloadWorkContent() {
        if (firstRun || !frame.isDisplayable() || workContentRead != null || courseRun != null || returnReview != null) return;
        long now = System.currentTimeMillis();
        workContentAttempts.values().removeIf(at -> now < at || now - at >= WORK_CONTENT_RETRY);
        var providers = readyCourseProviders().stream().filter(this::tracksCourseAssignments)
                .filter(provider -> courseSync.canResume(provider) && !chaoxing.assignmentOpen(provider)).toList();
        if (providers.isEmpty()) return;
        inbox.items().stream().filter(item -> !item.done() && !item.submitted() && canReadWorkContent(item, now)
                        && providers.contains(Provider.forAssignment(item.link())))
                .filter(item -> deadlineStatus(item, point(item), now) != Timeline.DeadlineStatus.PAST)
                .min(java.util.Comparator.<Item>comparingInt(item -> Timeline.scanOrder(axisOrder(item), now))
                        .thenComparing(this::axisOrder, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                        .thenComparing(java.util.Comparator.comparingLong(Item::updated).reversed()))
                .ifPresent(item -> startWorkContent(item, now));
    }

    private boolean startWorkContent(Item item, long now) {
        String address = item.link();
        String key = CourseLinks.assignmentKey(address);
        workContentAttempts.put(key, now);
        workContentAddress = address;
        try {
            var process = ChaoxingConnect.openAssignmentContent(inbox.directory(), address);
            workContentRead = process;
            Thread.ofVirtual().name("easyddl-assignment-content").start(() -> {
                CoursePreviews.Detail content = null;
                try { content = ChaoxingConnect.readAssignmentContent(process, address, zone); }
                catch (IOException unavailable) { }
                finally { if (process.isAlive()) process.destroy(); }
                var result = content;
                SwingUtilities.invokeLater(() -> apply(() -> {
                    if (workContentRead != process || !frame.isDisplayable()) return;
                    workContentRead = null;
                    workContentAddress = null;
                    var current = inbox.item(item.id());
                    if (current != null && CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(current.link())) == 2) {
                        boolean selectedWork = current.id() == selected;
                        if (result != null && (CoursePreviews.available(result.work(), current.title())
                                || WorkAttachments.scanned(result.work().attachments()) || result.deadline() != null)
                                && inbox.setWorkDetail(current.id(), new DesktopInbox.WorkDetail(result))) {
                            var updated = inbox.item(current.id());
                            if (selectedWork || !java.util.Objects.equals(inbox.deadlineBasis(current, itemRoster),
                                    inbox.deadlineBasis(updated, itemRoster))) previewChanged(agendaPosition());
                        } else if (selectedWork) detail();
                    }
                    if (frame.isShowing() && workspace.is(WorkbenchPages.Page.AGENDA)) loadWorkContent(inbox.item(selected));
                }));
            });
            return true;
        } catch (IOException unavailable) {
            workContentAddress = null;
            return false;
        }
    }

    private void stopWorkContent() {
        if (workContentRead != null) workContentRead.destroy();
        workContentRead = null;
        workContentAddress = null;
    }

    private void addWorkSection(JPanel pane, WorkBrief.Section section, String text) {
        if (text.isBlank()) return;
        var paragraph = wrapped(text, SURFACE);
        paragraph.setFont(font(BODY_SIZE, false));
        if (section == WorkBrief.Section.PROMPTS) workSections.put(section, paragraph);
        else {
            var heading = label(section.label, SECTION_SIZE, INK, true);
            workSections.put(section, heading);
            add(pane, heading, SPACING_SMALL);
        }
        add(pane, paragraph, SPACING_LARGE);
    }

    private void openItemLink(Item item) {
        if (item.kind() == Kind.HOMEWORK && ChaoxingConnect.assignmentLink(item.link())) {
            if (!openInlineAssignment(item, null)) {
                if (inlineAssignment.hasLocalDraft(item.link())) status.setText("内嵌作答暂不可用，草稿仍在事项摘要。可以重新打开作答区。");
                else openWork(item.id(), item.link());
            }
        } else openLink(item.link());
    }

    private static boolean embeddedAssignment(Item item) {
        return item != null && !item.sample() && item.kind() == Kind.HOMEWORK && !item.general().status().sourceClosed()
                && ChaoxingConnect.assignmentLink(item.link());
    }

    private boolean openInlineAssignment(Item item, String action) {
        if (!frame.isShowing() || !workspace.is(WorkbenchPages.Page.AGENDA) || selected != item.id() || !embeddedAssignment(item)) return false;
        hideActionFeedback();
        String link = item.link();
        var ref = inbox.itemRef(item.id());
        String key = CourseLinks.assignmentKey(link);
        var provider = Provider.forAssignment(link);
        return inlineAssignment.select(link, title(item), work -> rememberWorkDetails(ref, key, provider, work),
                receipt -> SwingUtilities.invokeLater(() -> apply(() -> saveWorkReceipt(ref, key, provider, receipt))),
                sentAt -> queueSubmittedReview(ref, key, sentAt),
                () -> apply(() -> queueReturnReview(ref, key, provider)), action);
    }

    private void openWork(long id, String link) { openWork(id, link, ""); }

    private void openWork(long id, String link, String attachment) {
        hideActionFeedback();
        var ref = inbox.itemRef(id);
        var provider = Provider.forAssignment(link);
        String key = CourseLinks.assignmentKey(link);
        try {
            boolean opened = chaoxing.openAssignment(inbox.directory(), link, attachment, work -> rememberWorkDetails(ref, key, provider, work),
                    receipt -> SwingUtilities.invokeLater(() -> apply(() -> {
                saveWorkReceipt(ref, key, provider, receipt);
            })), message -> SwingUtilities.invokeLater(() -> status.setText(message)),
                    sentAt -> queueSubmittedReview(ref, key, sentAt),
                    () -> SwingUtilities.invokeLater(() -> apply(() -> queueReturnReview(ref, key, provider))));
            status.setText(opened ? "正在打开作业详情…" : "该作业的作答窗口已打开。");
        } catch (IOException unavailable) {
            error(unavailable.getMessage());
        }
    }

    private void rememberWorkDetails(AgendaSelection.Ref ref, String key, Provider provider, DesktopInbox.WorkDetail work) {
        SwingUtilities.invokeLater(() -> apply(() -> {
            if (!frame.isDisplayable()) return;
            var item = returnedWork(ref, key, provider);
            if (item == null) return;
            var reading = agendaPosition();
            var bound = work.deadline() == null || CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(item.link())) == 2 ? work
                    : new DesktopInbox.WorkDetail(work.overview(), work.prompts(), work.attachments());
            if (inbox.setWorkDetail(item.id(), bound)) previewChanged(reading);
        }));
    }

    private void previewChanged(AgendaPosition reading) {
        restoreAgendaPosition(reading);
        reminders();
    }

    private Item returnedWork(AgendaSelection.Ref ref, String key, Provider provider) {
        var item = ref == null ? null : inbox.rememberedItem(ref);
        return item != null && !item.sample() && item.kind() == Kind.HOMEWORK && provider != null
                && provider.core().accepts(item.link()) && CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(item.link())) != 0 ? item : null;
    }

    private boolean saveWorkReceipt(AgendaSelection.Ref ref, String key, Provider provider, CourseChecks.Receipt receipt) throws IOException {
        if (!frame.isDisplayable()) return false;
        var item = returnedWork(ref, key, provider);
        if (item == null) return false;
        var reading = item.id() == selected ? agendaPosition() : null;
        long now = System.currentTimeMillis();
        if (!inbox.saveCourseReceipt(item, provider.core(), receipt, now)) return false;
        refreshCourseOpenActions(now);
        boolean submitted = receipt.status() == CourseChecks.Status.SUBMITTED;
        var updated = inbox.item(item.id());
        if (reading != null && !item.submitted() && updated != null && updated.submitted()) restoreAgendaPosition(reading);
        else render(selected);
        if (updated != item) reminders();
        updateCourseStatus();
        status.setText(submitted ? "课程平台已确认提交。" : receipt.reopens()
                ? "课程平台更新了该作业，可再次处理。" : "已核对该作业的提交状态。");
        return true;
    }

    private void sample() {
        apply(() -> {
            long first = inbox.loadSample(System.currentTimeMillis());
            channel = null;
            render(first);
            status.setText("示例已载入，可在高数作业详情里模拟延期。");
        });
    }

    private void clearSample() {
        apply(() -> {
            inbox.clearSamples();
            render(-1);
            status.setText("示例已清除。");
        });
    }

    private void changeSample() {
        apply(() -> {
            var result = inbox.sampleChange(System.currentTimeMillis());
            render(result.id());
            status.setText("示例截止时间和提醒时间已更新。");
        });
    }

    private record UndoPosition(AgendaPosition reading, long selectedAfter, LocalDate dayAfter,
                                String query, Channel source) {}

    private void changeDone(Item item, JButton control) {
        String key = "done:" + item.id();
        if (!actions.begin(key)) return;
        boolean wasDone = item.done();
        var ref = inbox.itemRef(item.id());
        var reading = agendaPosition();
        String previousText = control.getText();
        boolean returnToKeyboard = control.isFocusOwner();
        control.setEnabled(false);
        control.setText("处理中…");
        control.paintImmediately(0, 0, control.getWidth(), control.getHeight());
        var viewport = list.getParent() instanceof javax.swing.JViewport candidate ? candidate : null;
        var position = viewport == null ? null : viewport.getViewPosition();
        var previousDay = dayFilter;
        int selection = list.getSelectedIndex();
        // Let the pressed control paint "处理中…" before the local commit changes the list.
        SwingUtilities.invokeLater(() -> {
            try {
                int next = AgendaKeyboard.nextSelection(selection, rows.size(), wasDone);
                long preferred = wasDone ? item.id() : next >= 0 && next < rows.size() ? rows.get(next).id() : -1;
                boolean unchanged = item.equals(inbox.item(item.id()));
                if (unchanged) inbox.setDone(item.id(), !wasDone);
                var current = inbox.item(item.id());
                if (!unchanged || current == null || current.done() != !wasDone) {
                    control.setText(previousText);
                    control.setEnabled(true);
                    showActionFeedback(AgendaSelection.STALE, List.of(
                            new FeedbackAction("重试", () -> changeDone(item, control)),
                            new FeedbackAction("关闭", this::hideActionFeedback)), 0);
                    return;
                }
                if (updateReview == null && wasDone) dayFilter = null;
                render(preferred);
                if (!wasDone && viewport != null && java.util.Objects.equals(previousDay, dayFilter)) {
                    restoreViewport(viewport, position);
                }
                if (returnToKeyboard) list.requestFocusInWindow();
                if (ref != null) {
                    var origin = new UndoPosition(reading, selected, dayFilter, search.query(), channel);
                    showActionFeedback((wasDone ? "已恢复「" : "已处理「") + title(item) + "」",
                            List.of(new FeedbackAction("撤销", () -> undoDone(ref, item.kind(), !wasDone, origin))), 10_000);
                }
            } catch (IOException unavailable) {
                control.setText(previousText);
                control.setEnabled(true);
                showActionFeedback("没有完成「" + title(item) + "」", List.of(
                        new FeedbackAction("重试", () -> changeDone(item, control)),
                        new FeedbackAction("关闭", this::hideActionFeedback)), 0);
                error("保存本机数据失败。\n" + unavailable.getMessage());
            } finally {
                actions.end(key);
            }
        });
    }

    /**
     * Undo re-reads the current item and applies the inverse status. Reusing the pre-apply target
     * is deliberately refused by {@link DesktopInbox#applyStatus}, so a concurrent edit wins.
     */
    private void undoDone(AgendaSelection.Ref ref, Kind kind, boolean expectedDone, UndoPosition origin) {
        String key = "undo:" + ref.id();
        if (!actions.begin(key)) return;
        try {
            var fresh = inbox.statusTarget(ref);
            var current = inbox.rememberedItem(ref);
            if (fresh == null || current == null || current.done() != expectedDone) {
                showActionFeedback(AgendaSelection.STALE, List.of(new FeedbackAction("关闭", this::hideActionFeedback)), 0);
                return;
            }
            if (!inbox.applyStatus(List.of(fresh), new AgendaStatus(!expectedDone, kind))) {
                showActionFeedback(AgendaSelection.STALE, List.of(new FeedbackAction("关闭", this::hideActionFeedback)), 0);
                return;
            }
            boolean stayed = selected == origin.selectedAfter() && channel == origin.source()
                    && java.util.Objects.equals(dayFilter, origin.dayAfter()) && search.query().equals(origin.query());
            restoreAgendaPosition(stayed ? origin.reading() : agendaPosition());
            list.requestFocusInWindow();
            showActionFeedback((expectedDone ? "已恢复「" : "已重新处理「") + title(current) + "」",
                    List.of(new FeedbackAction("关闭", this::hideActionFeedback)), 6_000);
        } catch (IOException unavailable) {
            showActionFeedback("保存本机数据失败", List.of(
                    new FeedbackAction("重试", () -> undoDone(ref, kind, expectedDone, origin)),
                    new FeedbackAction("关闭", this::hideActionFeedback)), 0);
        } finally {
            actions.end(key);
        }
    }

    private record FeedbackAction(String label, Runnable action) {}

    /** One bounded inline banner: success keeps one undo for a short while, failure offers retry. */
    private void showActionFeedback(String message, List<FeedbackAction> choices, int autoHideMillis) {
        actionFeedbackTimer.stop();
        actionFeedback.removeAll();
        var text = label(message, 13, INK, false);
        text.setToolTipText(message);
        actionFeedback.add(text);
        for (var choice : choices) {
            actionFeedback.add(button(choice.label(), false, event -> {
                hideActionFeedback();
                choice.action().run();
            }));
        }
        actionFeedback.setVisible(true);
        actionFeedback.revalidate();
        actionFeedback.repaint();
        actionFeedback.reveal(0f, MOTION_MILLIS);
        refreshFeedbackClearance();
        if (autoHideMillis > 0) {
            actionFeedbackTimer.setInitialDelay(autoHideMillis);
            actionFeedbackTimer.restart();
        }
    }

    private void hideActionFeedback() {
        actionFeedbackTimer.stop();
        actionFeedback.setVisible(false);
        actionFeedback.settle();
        refreshFeedbackClearance();
        if (actionFeedback.getParent() != null) {
            actionFeedback.getParent().revalidate();
            actionFeedback.getParent().repaint();
        }
    }

    /** Gives the detail reading pane transient bottom room for the floating bar and the dock. */
    private void refreshFeedbackClearance() {
        if (detailPane == null) return;
        installDetailInsets(detailPane);
        if (actionFeedback.getParent() != null) {
            actionFeedback.getParent().revalidate();
            actionFeedback.getParent().repaint();
        }
    }

    private void delete(Item item) {
        if (ask("删除这项信息？", "这项信息及其来源原文会从本机移除。", "删除")) {
            apply(() -> {
                inbox.delete(item.id());
                if (item.kind() == Kind.HOMEWORK) inlineAssignment.discard(item.link());
                if (updateReview != null) returnToUpdates();
                else render(-1);
            });
        }
    }

    private void importText() {
        String paste = clipboard();
        JTextArea text = area(paste, 9);
        JTextField origin = new JTextField(32);
        JComboBox<Channel> sites = new JComboBox<>(new Channel[]{Channel.IMPORT, Channel.QQ, Channel.WECHAT});
        if (channel == Channel.WECHAT || channel == Channel.QQ) sites.setSelectedItem(channel);
        JComboBox<String> categories = new JComboBox<>(new String[]{"自动识别", "作业", "报名", "资料", "其他主题"});
        JPanel fields = column(PAPER);
        add(fields, label("消息、聊天记录或 HTTPS 链接", 13, ACCENT_TEXT, true), 5);
        add(fields, scroll(text), 9);
        JPanel selections = row(PAPER, FlowLayout.LEFT);
        selections.add(label("来源", 12, MUTED, false));
        selections.add(sites);
        selections.add(label("类型", 12, MUTED, false));
        selections.add(categories);
        add(fields, selections, 6);
        add(fields, label("来源标题或群名（选填）", 12, MUTED, false), 3);
        add(fields, origin, 0);
        while (ask("导入信息", fields, "收录")) {
            Channel source = (Channel) sites.getSelectedItem();
            Kind chosen = categories.getSelectedIndex() == 0 ? null : Kind.values()[categories.getSelectedIndex() - 1];
            PastedMessages.Prepared prepared;
            try {
                prepared = PastedMessages.prepare(text.getText(), source.source, origin.getText(), chosen,
                        System.currentTimeMillis(), zone, inbox.rule(), inbox.homeworkPatterns(), inbox::importedOriginal);
            } catch (IllegalArgumentException invalid) {
                error(invalid.getMessage());
                continue;
            }
            apply(() -> status.setText(capturePasted(prepared)));
            break;
        }
    }

    private String capturePasted(PastedMessages.Prepared prepared) throws IOException {
        Channel imported = Channel.valueOf(prepared.source().name());
        var results = inbox.capture(prepared.messages().stream()
                .map(message -> DesktopInbox.Input.pasted(imported, prepared, message)).toList());
        var items = results.stream().map(DesktopInbox.Result::id).filter(id -> id >= 0).distinct().toList();
        if (!items.isEmpty()) {
            channel = null;
            render(items.size() == 1 ? items.getFirst() : -1);
            if (inbox.rule().notifyChanges()) {
                results.stream().filter(DesktopInbox.Result::changed).map(DesktopInbox.Result::id).distinct()
                        .map(inbox::item).filter(java.util.Objects::nonNull)
                        .forEach(item -> notice("截止时间已更新", item.title()));
            }
            reminders();
        }
        int captured = (int) results.stream().filter(result -> result.added() || result.evidenceChanged()).count();
        int skipped = (int) results.stream().filter(result -> result.id() < 0).count();
        return prepared.receipt(captured, results.size() - captured - skipped, skipped);
    }

    private String clipboard() {
        try {
            var clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            return clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor) ? (String) clipboard.getData(DataFlavor.stringFlavor) : "";
        } catch (Exception unavailable) {
            return "";
        }
    }

    private String previewItemRules(ItemRules current, ItemRules draft) {
        var roster = CourseRoster.read(inbox.directory(), System.currentTimeMillis());
        return draft.preview(current, inbox.items().stream().filter(item -> !item.done()).map(item -> {
            var original = itemFacts(item, roster);
            var date = recoverDate(item, draft, roster);
            var projected = inbox.itemFacts(item, roster, date != null ? date.day() : item.due() == null ? null : point(item).day());
            return new ItemRules.PreviewItem(original, projected, item.reminderOverride());
        }));
    }

    private void draft() {
        var current = intakePage.context();
        composeDraft(current == null ? null : current.target(), current == null ? null : current.scope(), "");
    }

    private void draft(DeadlineEdit.Target target) { composeDraft(target, null, ""); }

    private record PendingConnections(IntakeConnections plan, Rule previous, Rule applied, boolean awaitsWebAddress) {}
    private PendingConnections pendingConnections;
    private record HealthReply(IntakePage.Submission turn, SourceCoverage.Query query, String text, List<String> controls) {}
    private HealthReply healthReply;

    private void composeDraft(DeadlineEdit.Target target, AgendaSelection.Ref scope, String initial) {
        var item = scope == null ? null : inbox.rememberedItem(scope);
        if (scope != null && item == null) {
            composeDraft(null, null, "");
            intakePage.feedback(AgendaItemQuery.UNAVAILABLE, false);
            return;
        }
        var context = new IntakePage.Context(target, scope);
        var prior = intakePage.context();
        boolean returning = context.general() && (prior == null || !prior.general()) && initial.isEmpty();
        intakePage.open(context, target != null ? target.title() : item != null ? title(item) : "想汇入或处理什么？", initial);
        refreshIntakeGuidance(context);
        refreshIntakeModel();
        showIntakePage();
        intakePage.resume();
        refreshHealthReply();
        if (returning && pendingConnections != null) {
            var pending = pendingConnections;
            if (pending.applied().equals(inbox.rule()))
                connectIntakeSources(pending.plan(), pending.previous(), pending.awaitsWebAddress(), true);
            else pendingConnections = null;
        }
    }

    private void refreshIntakeGuidance(IntakePage.Context context) {
        if (!context.general()) {
            intakePage.guidance(context.target() != null ? DeadlineEdit.HINT : AgendaItemQuery.CONTINUE_HINT,
                    List.of(new IntakePage.Shortcut("普通汇入", () -> composeDraft(null, null, ""))));
            intakePage.suggestion(null, null, null);
            return;
        }
        var previous = inbox.recentlyDiscussed();
        var discussed = discussedItem(previous);
        var tools = new ArrayList<IntakePage.Shortcut>();
        tools.add(new IntakePage.Shortcut("记忆", () -> instructionMemory(() -> refreshIntakeGuidance(context))));
        tools.add(new IntakePage.Shortcut("填入示例", () -> {
            if (!intakePage.text().isBlank()) {
                intakePage.feedback("输入框已有草稿。", false);
                return;
            }
            intakePage.fill(InstructionPlan.INTAKE_EXAMPLE);
        }));
        if (discussed != null) tools.add(new IntakePage.Shortcut(AgendaItemQuery.resumeLabel(title(discussed)), () -> {
            if (!previous.equals(inbox.recentlyDiscussed()) || discussedItem(previous) == null) {
                refreshIntakeGuidance(context);
                intakePage.feedback(AgendaItemQuery.UNAVAILABLE, false);
            } else {
                String current = intakePage.text();
                composeDraft(null, previous.ref(), current.equals(InstructionPlan.INTAKE_EXAMPLE) ? "" : current);
            }
        }));
        intakePage.guidance(discussed == null ? "" : AgendaItemQuery.DISCUSSION_HINT, tools);
        var feedback = InstructionPlan.readyForSuggestions(intakePage.text())
                ? IntakeFeedback.suggestion(inbox.directory(), inbox.rule(), applicationNotices.bindings(), System.currentTimeMillis()) : null;
        if (feedback == null) intakePage.suggestion(null, null, null);
        else intakePage.suggestion(feedback.message(), () -> reviewIntakeFeedback(feedback), () -> {
            if (IntakeFeedback.keep(inbox.directory(), feedback, System.currentTimeMillis())) intakePage.suggestion(null, null, null);
            else intakePage.feedback("无法保存这次选择，可重试。", false);
        });
    }

    private void refreshIntakeModel() {
        try { intakePage.presentation(model.configuration().configured()); }
        catch (IOException problem) {
            intakePage.presentation(false);
            intakePage.feedback("无法读取模型设置。", true);
        }
    }

    private void configureIntakeModel() {
        configureModel();
        refreshIntakeModel();
        intakePage.focusEditor();
    }

    private void cancelIntakeDraft() {
        if (intakePage.context() != null && intakePage.context().general()) pendingConnections = null;
        intakePage.discard();
        showAgendaPage();
    }

    private void newIntakeConversation() {
        pendingConnections = null;
        healthReply = null;
        if (intakeWorker != null) {
            var pending = intakeWorker;
            intakeWorker = null;
            pending.cancel(true);
            modelBusy = false;
            actions.end("intake:send");
            if (status.getText().equals("正在理解要求…")) status.setText("");
        }
        agentSession = null;
        intakePage.newConversation();
        composeDraft(null, null, "");
        intakePage.fill("");
    }

    private void submitPageDraft(IntakePage.Submission submitted) {
        if (!intakePage.current(submitted)) return;
        if (modelBusy || actions.running("intake:send")) {
            intakePage.feedback("上一条要求仍在处理中。", false);
            return;
        }
        if (!actions.begin("intake:send")) {
            intakePage.feedback("上一条要求仍在处理中。", false);
            return;
        }
        intakeGuardAdopted = false;
        try {
            submitPageDraftWhileClaimed(submitted);
        } finally {
            // A synchronous path releases the single-flight claim now; an async worker adopts it
            // and releases it from its EDT completion callback.
            if (!intakeGuardAdopted) actions.end("intake:send");
            intakeGuardAdopted = false;
        }
    }

    private void submitPageDraftWhileClaimed(IntakePage.Submission submitted) {
        healthReply = null;
        if (submitted.context().general()) pendingConnections = null;
        var target = submitted.context().target();
        var scope = submitted.context().scope();
        if (scope != null && inbox.rememberedItem(scope) == null) {
            intakePage.feedback(AgendaItemQuery.UNAVAILABLE, false);
            return;
        }
        if (target == null && scope == null && handleIntakeExample(submitted.text())) return;
        int limit = target == null ? 1000 : 200;
        if (submitted.text().isBlank() || submitted.text().length() > limit) {
            intakePage.feedback("请输入 1 至 " + limit + " 字的要求。", false);
            return;
        }
        if (!submitted.agent() && target == null && scope == null) {
            var lecture = UcasLecturePortal.local(submitted.text());
            if (lecture != null) {
                checkCampusLectures(submitted, lecture, false);
                return;
            }
        }
        DesktopModel.Configuration config;
        try { config = model.configuration(); }
        catch (IOException problem) {
            intakePage.feedback("无法读取模型设置。", true);
            return;
        }
        String text = submitted.text();
        var previous = pageSubmission;
        pageSubmission = submitted;
        try {
            if (!submitted.agent() && target == null && scope == null && CustomAppearance.requested(text)) {
                intakePage.feedback("开启 Agent 后，可以在这里调整外观。", !config.configured());
            } else if (!submitted.agent()) {
                submitIntakeDraft(target, scope, text, false, config, () -> composeDraft(target, scope, text));
            } else if (config.configured()) {
                runAgent(submitted, text, config, null, true);
            } else {
                intakePage.feedback("模型配置已变化，请重新配置后发送。", true);
            }
        } catch (IllegalArgumentException invalid) {
            intakePage.feedback(invalid.getMessage(), !config.configured() && invalid instanceof ModelConnection.SetupRequired);
        } finally {
            pageSubmission = previous;
        }
    }

    private boolean handleIntakeExample(String text) {
        String pasted = PastedMessages.intakeBody(text);
        if (pasted != null) {
            if (pasted.equals(IntakeExamples.PASTE_PLACEHOLDER)) {
                intakePage.answer("把原文粘贴到输入框，再发送就能收录。", List.of(
                        new IntakePage.Shortcut("填入粘贴示例", () -> intakePage.fill(IntakeExamples.PASTE_PLACEHOLDER + "\n自动处理"))));
                return true;
            }
            try {
                var prepared = PastedMessages.prepare(pasted, Source.IMPORT, "", null, System.currentTimeMillis(),
                        zone, inbox.rule(), inbox.homeworkPatterns(), inbox::importedOriginal);
                intakePage.answer(capturePasted(prepared), List.of(new IntakePage.Shortcut("查看事项", this::openItems)));
            } catch (IllegalArgumentException invalid) { intakePage.answer(invalid.getMessage()); }
            catch (IOException unavailable) { intakePage.answer("这段内容暂时无法保存，可以重试。"); }
            return true;
        }
        return false;
    }

    private void previewAppearance(InterfaceStyle.Change change) {
        var submission = pageSubmission;
        var base = DesktopAppearance.read(inbox.directory()).palette();
        try {
            InterfaceStyle.ensureReadable(change.after().palette(base));
        } catch (IllegalArgumentException unreadable) {
            intakePage.answer(unreadable.getMessage());
            return;
        }
        var preview = new AppearancePreview(change.after(), base);
        intakePage.answer(change.preview(), preview, List.of(new IntakePage.Shortcut("应用外观", () -> {
            if (submission == null || !intakePage.current(submission)) return;
            if (!actions.begin("appearance:apply")) return;
            try {
                intakePage.answer("正在应用外观…");
                if (!InterfaceStyle.read(inbox.directory()).equals(change.before())) {
                    intakePage.answer("外观设置已变化。预览没有覆盖后台改动，重新发送这条要求即可生成新预览。");
                    return;
                }
                change.after().save(inbox.directory());
                intakePage.answer("外观已应用，下次打开 EasyDDL 时生效。");
            } catch (IOException unavailable) {
                intakePage.answer("暂时无法保存外观，当前外观保持不变。");
            } finally {
                actions.end("appearance:apply");
            }
        }), new IntakePage.Shortcut("取消预览", () -> intakePage.answer("已取消预览，当前外观保持不变。"))));
    }

    private void checkCampusLectures(IntakePage.Submission submitted, UcasLecturePortal.Request request, boolean interactive) {
        if (!intakePage.current(submitted) || modelBusy) return;
        var previous = pageSubmission;
        pageSubmission = submitted;
        try {
            startModelDraft(() -> WindowsBridge.readLectures(inbox.directory(), interactive, request), read -> {
                if (read.pages() == null) {
                    var login = new IntakePage.Shortcut("登录国科大选课系统", () -> checkCampusLectures(submitted, request, true));
                    intakePage.answer(read.login() ? "登录国科大选课系统后继续查询" + request.label() + "。" : "暂时没能读到国科大选课系统的讲座页面。",
                            read.login() ? List.of(login) : List.of(login,
                                    new IntakePage.Shortcut("重试", () -> checkCampusLectures(submitted, request, false))));
                    return;
                }
                long now = System.currentTimeMillis();
                if (request.checkSchedule()) finishCampusLectures(submitted, request, UcasLecturePortal.compare(read.pages(), request, now));
                else intakePage.answer(UcasLecturePortal.answer(read.pages(), request, now));
            }, () -> {});
        } finally { pageSubmission = previous; }
    }

    private void finishCampusLectures(IntakePage.Submission submitted, UcasLecturePortal.Request request, CampusLectures.Check checked) {
        var reviewed = checked.result();
        if (request.importItems() && !reviewed.free().isEmpty()) {
            int count = reviewed.free().size();
            intakePage.answer(checked.status() + "\n将汇入 " + count + " 场不撞课讲座，待核对 " + reviewed.unverified() + " 场。",
                    List.of(new IntakePage.Shortcut("确认汇入 " + count + " 场", () -> {
                        if (!intakePage.current(submitted)) return;
                        apply(() -> {
                            String saved = capturePasted(reviewed.toImport(request.humanities()));
                            intakePage.answer(saved + "\n待核对 " + reviewed.unverified() + " 场。",
                                    List.of(new IntakePage.Shortcut("查看事项", this::openItems)));
                        });
                    }), new IntakePage.Shortcut("暂不汇入", () -> intakePage.answer("已保留查询结果，没有汇入事项。"))));
        } else {
            var titles = reviewed.free().stream().limit(8).map(message -> message.candidate().title()).toList();
            intakePage.answer(checked.status() + (titles.isEmpty() ? "" : "\n" + String.join("\n", titles)));
        }
    }

    private void runAgent(IntakePage.Submission submitted, String text, DesktopModel.Configuration config,
                          AgentEffort effort, boolean mayRequestEffort) {
        int revision = agentConfigurationRevision;
        var current = agentSession;
        var conversation = current != null && config.equals(current.configuration()) && submitted.context().equals(current.context())
                ? current.transcript().copy() : new Transcript();
        String message = focused(submitted) + text;
        startModelDraft(() -> HarnessRunner.run(model, config, inbox, zone, message, text, conversation, effort, mayRequestEffort), result -> {
            if (revision != agentConfigurationRevision) return;
            var proposal = result.proposal();
            if (proposal != null && proposal.edit() instanceof AgentEffort requested) {
                intakePage.answer(proposal.summary(), List.of(
                        new IntakePage.Shortcut("用 " + requested.parameter() + " 继续", () -> continueAgent(submitted, config, revision, requested)),
                        new IntakePage.Shortcut("保持当前", () -> continueAgent(submitted, config, revision, null))));
                return;
            }
            agentSession = new AgentSession(config, submitted.context(), conversation);
            boolean requestsRulePreview = proposal != null && proposal.tool().equals("propose_rule_plan");
            boolean finishedExample = proposal == null && result.stopReason().equals("final") && text.equals(InstructionPlan.INTAKE_EXAMPLE);
            if (requestsRulePreview || finishedExample) {
                var context = submitted.context();
                planInstruction(text, inbox.ruleSnapshot(), true, config, () -> composeDraft(context.target(), context.scope(), text));
            } else presentAgentResult(result, text);
        }, () -> {});
    }

    private void continueAgent(IntakePage.Submission submitted, DesktopModel.Configuration config,
                               int revision, AgentEffort effort) {
        if (modelBusy || !intakePage.current(submitted) || revision != agentConfigurationRevision) return;
        intakePage.answer("继续处理这条要求。");
        var previous = pageSubmission;
        pageSubmission = submitted;
        try { runAgent(submitted, submitted.text(), config, effort, false); }
        finally { pageSubmission = previous; }
    }

    private static String focused(IntakePage.Submission submitted) {
        var context = submitted.context();
        if (context == null) return "";
        if (context.target() != null) {
            var target = context.target();
            return "（当前打开的事项 id=" + target.ref().id() + "，标题「" + target.title().replaceAll("\\R", " ") + "」。）\n";
        }
        if (context.scope() != null) return "（当前关注的事项 id=" + context.scope().id() + "。）\n";
        return "";
    }

    private void presentAgentResult(Harness.Result result, String text) {
        var proposal = result.proposal();
        if (proposal == null) {
            var source = HarnessWorkspace.missingDatedChatNotice(text);
            if (source == null) intakePage.answer(result.answer(), sourceHealthActions(SourceCoverage.read(text)));
            else offerChatHistory(Channel.valueOf(source.name()), result.answer());
            return;
        }
        if (proposal.edit() instanceof UcasLecturePortal.Request request) {
            checkCampusLectures(pageSubmission, request, false);
        } else if (proposal.edit() instanceof InterfaceStyle.Change change) {
            previewAppearance(change);
        } else if (proposal.edit() instanceof DeadlineEdit edit && proposal.target() instanceof DeadlineEdit.Target target) {
            presentDeadline(singleDeadline(target), edit);
        } else if (proposal.edit() instanceof AgendaStatus status && proposal.target() instanceof AgendaStatus.Target target) {
            presentItemAction(singleItem(target), status);
        } else if (proposal.edit() instanceof AgendaReminder reminder && proposal.target() instanceof AgendaReminder.Target target) {
            presentItemAction(singleItem(target), reminder);
        } else if ("propose_chat_check".equals(proposal.tool()) && proposal.target() instanceof Source source
                && proposal.edit() instanceof Rule route && (source == Source.QQ || source == Source.WECHAT)) {
            var chat = Channel.valueOf(source.name());
            boolean full = source == HarnessWorkspace.missingDatedChatNotice(text);
            intakePage.answer(proposal.summary(), List.of(new IntakePage.Shortcut("查看范围并确认", () ->
                    requestChatHistory(chat, route, null, message -> intakePage.answer(message), full))));
        }
    }

    private List<IntakePage.Shortcut> sourceHealthActions(SourceCoverage.Query requested) {
        if (requested == null) return List.of();
        var actions = new ArrayList<IntakePage.Shortcut>();
        var rule = inbox.rule();
        var course = courseSync.snapshot(Provider.UCAS);
        if ((requested.shows(SourceCoverage.Target.UCAS) || requested.shows(SourceCoverage.Target.COURSES))
                && needsCourse(Provider.UCAS) && (course == null || course.problem() == ChaoxingConnect.State.LOGIN)) {
            actions.add(new IntakePage.Shortcut("登录国科大在线", () -> launchChaoxing(Provider.UCAS, false)));
        }
        boolean requestsNotifications = requested.shows(SourceCoverage.Target.NOTIFICATIONS)
                || requested.shows(SourceCoverage.Target.WECHAT) || requested.shows(SourceCoverage.Target.QQ);
        if (requestsNotifications && (toastScope(rule, Source.WECHAT) || toastScope(rule, Source.QQ) || !applicationNotices.bindings().isEmpty())
                && !notificationReady()) {
            actions.add(new IntakePage.Shortcut("接入系统通知", () -> startNotifications(true, true, message -> intakePage.answer(message))));
        }
        actions.add(new IntakePage.Shortcut("查看来源", this::openSourceStatistics));
        return List.copyOf(actions);
    }

    private void offerChatHistory(Channel chat, String answer) {
        if (inbox.rule().chatRoutes(chat.source).isEmpty()) {
            intakePage.answer(answer, List.of(new IntakePage.Shortcut("设置" + chat.label + "汇入", () -> manageChat(chat))));
        } else {
            intakePage.answer(answer, List.of(new IntakePage.Shortcut("核对" + chat.label + "近 4 个月历史",
                    () -> chooseChatHistory(chat, true, message -> intakePage.answer(message)))));
        }
    }

    private static AgendaReference.Choices<DeadlineEdit.Target> singleDeadline(DeadlineEdit.Target target) {
        return new AgendaReference.Choices<>(List.of(new AgendaReference.Choice<>(1, target)), false);
    }

    private static AgendaReference.Choices<AgendaReference.Item> singleItem(AgendaReference.Item target) {
        return new AgendaReference.Choices<>(List.of(new AgendaReference.Choice<>(1, target)), false);
    }

    private void submitIntakeDraft(DeadlineEdit.Target target, AgendaSelection.Ref scope, String text,
                                   boolean remote, DesktopModel.Configuration config, Runnable retry) {
        long now = System.currentTimeMillis();
        if (target == null && ModelUsage.requestsReport(text)) { showModelUsage(frame); return; }
        if (target == null && AgendaSelection.returnRequest(text)) { returnToAgenda(); return; }
        if (target == null) {
            var duplicate = DuplicateQuestion.read(text, scope != null);
            if (duplicate != null) { reviewDuplicates(duplicate, scope); return; }
            if (remote && DuplicateQuestion.mightAskModel(text, scope != null)) {
                startModelDraft(() -> model.duplicateQuestion(config, text, scope != null),
                        request -> reviewDuplicates(request, scope), retry);
                return;
            }
        }
        if (target == null && scope == null) {
            var snapshot = inbox.ruleSnapshot();
            var learning = AppDeadlineRequest.read(text, snapshot.applications());
            if (learning != null) {
                previewApplicationDeadline(learning, snapshot, text, now);
                return;
            }
            if (InstructionPlan.applicationItemRule(text, snapshot)) {
                planInstruction(text, snapshot, remote, config, retry);
                return;
            }
            var course = IntakeConnections.courseAddition(text);
            if (course != IntakeConnections.Course.NONE) { addCourseHomework(course); return; }
            if (openApplicationInstruction(text, remote, config, retry)) return;
            String savedName = SavedAgendaQuery.saveName(text);
            if (savedName != null) {
                var recent = inbox.agendaSelection();
                if (recent == null || recent.template() == null) throw new IllegalArgumentException(SavedAgendaQuery.MISSING);
                saveAgendaQuery(frame, recent.template(), savedName);
                return;
            }
            if (SavedAgendaQuery.opensList(text)) {
                showSavedQueries();
                return;
            }
            var applications = applicationNotices.knownNames();
            var narrowed = AppAgenda.followUp(text, applications, applicationNotices.queryLinks(), inbox.recentAgenda());
            if (narrowed != null) {
                showAgenda(InstructionPlan.queryOnly(snapshot, narrowed, text));
                return;
            }
            var application = AppAgenda.read(text, snapshot, applications);
            if (application != null) {
                AgendaQuery query;
                try { query = application.local(); }
                catch (IllegalArgumentException specific) {
                    if (!remote) throw specific;
                    startModelDraft(() -> model.applicationQuery(config, application, LocalDate.now(zone), snapshot.memory()),
                            result -> showAgenda(InstructionPlan.queryOnly(snapshot, result, text)),
                            retry);
                    return;
                }
                showAgenda(InstructionPlan.queryOnly(snapshot, query, text));
                return;
            }
            var defaultEdit = AgendaDefaults.readEdit(text);
            if (defaultEdit != null) {
                if (remote) startModelDraft(() -> AgendaDefaults.propose(defaultEdit, snapshot,
                                query -> model.instructionPlan(config, query, snapshot, null)), this::presentPlan,
                        retry);
                else presentPlan(AgendaDefaults.propose(defaultEdit, snapshot, query -> InstructionPlan.local(query, snapshot)));
                return;
            }
            var defaultQuery = AgendaDefaults.lookup(text, snapshot.memory());
            if (defaultQuery != null) {
                showAgenda(InstructionPlan.queryOnly(snapshot, defaultQuery, text));
                return;
            }
            var focus = AgendaUpdate.focusRequest(text, snapshot.memory());
            if (focus != null) {
                followUpdates(focus.query(), false);
                return;
            }
            var edit = SavedQueryEdit.read(text, snapshot.memory());
            if (edit != null) {
                if (remote) startModelDraft(() -> edit.propose(query -> model.instructionPlan(config, query, snapshot, null)),
                        updated -> previewSavedQuery(edit.previous(), updated), retry);
                else previewSavedQuery(edit.previous(), edit.propose(query -> InstructionPlan.local(query, snapshot)));
                return;
            }
            if (InstructionMemory.readsNotes(text)) {
                instructionMemory(() -> {});
                return;
            }
            var note = InstructionMemory.noteEdit(text);
            if (note != null && (!remote || !note.forget() || inbox.ruleSnapshot().memory().notes().contains(note.note()))) {
                apply(() -> status.setText(inbox.editInstructionMemory(note)));
                return;
            }
        }
        var probe = target == null && scope == null ? IntakeProbe.read(text) : null;
        if (probe != null) {
            startIntakeProbe(probe);
            return;
        }
        var addressPlan = target == null && scope == null ? InstructionPlan.addressFollowUp(text, inbox.ruleSnapshot()) : null;
        if (addressPlan != null) { presentPlan(addressPlan); return; }
        var named = target == null && scope == null
                ? SourceCoverage.named(text, applicationNotices.knownNames(), inbox.feeds(), inbox.rule()) : null;
        if (named != null) { showNamedSourceCoverage(named); return; }
        var coverage = target == null && scope == null ? SourceCoverage.read(text) : null;
        if (coverage != null) {
            showSourceCoverage(coverage);
            return;
        }
        String resumedText = target == null && scope == null ? AgendaItemQuery.discussionQuestion(text) : null;
        if (resumedText != null) {
            var previous = inbox.recentlyDiscussed();
            if (discussedItem(previous) == null) throw new IllegalArgumentException(AgendaItemQuery.DISCUSSION_MISSING);
            askAboutItem(resumedText, previous.ref(), now, remote, config, retry);
            return;
        }
        var discussion = inbox.discussion();
        var previousFields = discussion == null || !discussion.item().recent(now)
                ? List.<AgendaItemQuery.Field>of() : discussion.fieldsFor(scope);
        var more = scope == null ? null : AgendaItemQuery.followUp(text, previousFields);
        if (more != null) {
            showItemAnswer(more, scope);
            return;
        }
        var question = target == null ? AgendaItemQuery.read(text) : null;
        if (question != null) {
            presentItemQuery(question, inbox.questionTargets(question, now));
            return;
        }
        if (target == null && scope == null) {
            var submission = SubmissionQuestion.read(text);
            if (submission != null) { showSubmissionAnswers(submission); return; }
            if (remote && SubmissionQuestion.mightAskModel(text)) {
                startModelDraft(() -> model.submissionQuestion(config, text), this::showSubmissionAnswers, retry);
                return;
            }
        }
        var action = target == null ? AgendaItemAction.read(text, scope != null) : null;
        if (action != null) {
            var items = inbox.itemTargets(action, scope, now);
            if (remote) startModelDraft(() -> model.itemAction(config, action), edit -> presentItemAction(items, edit), retry);
            else presentItemAction(items, action.local());
            return;
        }
        var followUp = target == null ? DeadlineFollowUp.read(text, scope != null) : null;
        var targets = target != null ? DeadlineFollowUp.bound(target) : followUp == null ? null
                : followUp.resolve(scope, inbox.recentlyOpened(), inbox.agendaSelection(), now, inbox::deadlineTarget);
        if (targets != null) {
            var phrase = followUp == null ? text : followUp.phrase();
            if (remote) startModelDraft(() -> model.deadline(config, phrase, now, zone),
                    edit -> presentDeadline(targets, edit), retry);
            else presentDeadline(targets, DeadlineEdit.local(phrase, now, zone));
        } else if (scope != null) {
            if (!remote) throw new IllegalArgumentException(AgendaItemQuery.CONTINUE_HELP);
            if (inbox.rememberedItem(scope) == null) throw new IllegalArgumentException(AgendaItemQuery.UNAVAILABLE);
            startModelDraft(() -> model.itemQuestion(config, text, previousFields), query -> showItemAnswer(query, scope), retry);
        } else {
            planInstruction(text, inbox.ruleSnapshot(), remote, config, retry);
        }
        return;
    }

    private void planInstruction(String text, InstructionPlan.Snapshot snapshot, boolean remote, DesktopModel.Configuration config,
                                 Runnable retry) {
        var previous = inbox.recentAgenda();
        if (remote) startModelDraft(() -> model.instructionPlan(config, text, snapshot, previous), this::presentPlan, retry);
        else presentPlan(InstructionPlan.local(text, snapshot, previous));
    }

    private void previewApplicationDeadline(AppDeadlineRequest request, InstructionPlan.Snapshot before,
                                            String instruction, long now) {
        request.requireNewRule(before.items());
        var suggestion = inbox.suggestApplicationDeadline(request, now);
        if (suggestion == null) throw new IllegalArgumentException(AppDeadlineRequest.NOT_ENOUGH_EVIDENCE);
        var plan = request.plan(before, suggestion, instruction);
        var summary = area(request.preview(suggestion), 6);
        summary.setEditable(false);
        summary.setCaretPosition(0);
        if (!ask("确认截止规则", scroll(summary), "应用规则")) return;
        if (!before.equals(inbox.ruleSnapshot())
                || !suggestion.equals(inbox.suggestApplicationDeadline(request, System.currentTimeMillis()))) {
            error(AppDeadlineRequest.STALE);
            return;
        }
        applyIntakePlan(plan, null, IntakeConnections.Course.NONE);
    }

    private void askAboutItem(String text, AgendaSelection.Ref ref, long now, boolean remote,
                              DesktopModel.Configuration config, Runnable retry) {
        var discussion = inbox.discussion();
        var previousFields = discussion == null || !discussion.item().recent(now)
                ? List.<AgendaItemQuery.Field>of() : discussion.fieldsFor(ref);
        var local = AgendaItemQuery.followUp(text, previousFields);
        if (local != null) showItemAnswer(local, ref);
        else if (remote) startModelDraft(() -> model.itemQuestion(config, text, previousFields), query -> showItemAnswer(query, ref), retry);
        else throw new IllegalArgumentException(AgendaItemQuery.CONTINUE_HELP);
    }

    private void showNamedSourceCoverage(SourceCoverage.Named named) {
        if (named.source() == Source.IMPORT) {
            showNamedWebCoverage(named);
            return;
        }
        var rule = inbox.rule();
        var lines = new ArrayList<String>();
        var feedback = IntakeFeedback.suggestion(inbox.directory(), rule, applicationNotices.bindings(), named, System.currentTimeMillis());
        String caption;
        Runnable action;
        int connectionLine = -1;
        if (named.chat()) {
            var chat = Channel.valueOf(named.source().name());
            var routes = SourceCoverage.namedChatRoutes(rule, named);
            lines.add(SourceCoverage.namedChatRange(routes, named));
            var probe = new IntakeProbe.Request(IntakeProbe.Source.valueOf(named.source().name()), named.identity(), "");
            caption = IntakeProbe.ACTION;
            action = () -> editIntakeProbe(probe, null);
            if (routes.isEmpty()) {
                caption = "调整该群范围";
                action = () -> composeDraft(null, null, "汇入 " + named.heading() + "的");
            } else if (routes.size() == 1 && routes.getFirst().groups(named.source()).size() == 1
                    && ChatGroups.key(routes.getFirst().groups(named.source()).getFirst()).equals(ChatGroups.key(named.identity()))) {
                var route = routes.getFirst();
                var coverage = chatStatus(chat, route, rule.forSource(chat.source));
                lines.addAll(coverage.lines());
                if (coverage.recovery() == ChatRecovery.NONE) {
                    caption = "补收该群历史";
                    action = () -> requestChatHistory(chat, route, named.heading());
                } else {
                    caption = coverage.recovery().caption(chat);
                    action = () -> openChatClient(chat);
                    feedback = null;
                }
            }
        } else {
            var binding = applicationNotices.bindings().get(named.identity());
            lines.add(binding == null ? "当前未汇入该应用通知。" : binding.scope().summary());
            String name = named.identity().isEmpty() ? named.label() : named.identity();
            caption = binding == null ? "接入该应用通知" : "调整该应用范围";
            action = () -> composeDraft(null, null, "汇入应用「" + name + "」的");
            if (binding != null && (named.kind() == null || binding.scope().kinds().contains(named.kind()))) {
                connectionLine = lines.size();
                lines.add(notificationState.getText().lines().findFirst().orElse("系统通知暂未接入"));
            }
        }
        lines.add(named.source() == Source.APP ? applicationReplayDetail(named)
                : SourceCoverage.retained(inbox.recentSourceOriginal(named), this::date));
        if (connectionLine >= 0) {
            showApplicationRecheck(named, lines, connectionLine, feedback, action);
            return;
        }
        if (feedback != null) {
            var suggestion = feedback;
            lines.add(suggestion.message());
            caption = IntakeFeedback.REVIEW;
            action = () -> reviewIntakeFeedback(suggestion);
        }
        var summary = area(String.join("\n", lines), Math.min(12, Math.max(4, lines.size() + 1)));
        summary.setEditable(false);
        String[] buttons = {caption, "关闭"};
        if (JOptionPane.showOptionDialog(frame, scroll(summary), named.heading() + " · " + SourceCoverage.HEADING, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, buttons, "关闭") == 0) action.run();
    }

    private void showNamedWebCoverage(SourceCoverage.Named named) {
        String address = named.identity();
        var summary = area("", 5);
        summary.setEditable(false);
        var run = new JButton("检查来源");
        var recovered = recoveredButton();
        var close = new JButton("关闭");
        var pane = new JOptionPane(scroll(summary), JOptionPane.PLAIN_MESSAGE, JOptionPane.DEFAULT_OPTION, null,
                new Object[]{run, recovered, close}, close);
        var dialog = pane.createDialog(frame, named.heading() + " · " + SourceCoverage.HEADING);
        var message = new String[1];
        Runnable update = () -> {
            var rule = inbox.rule();
            boolean configured = inbox.feeds().contains(address);
            String coverage = configured ? feedChecks.coverage(List.of(address), rule, this::date).getFirst().text()
                    : "当前未接入这个网页源。";
            summary.setText(coverage + "\n" + SourceCoverage.retained(inbox.recentSourceOriginal(named), this::date)
                    + (message[0] == null || message[0].isEmpty() ? "" : "\n\n" + message[0]));
            summary.setCaretPosition(0);
            run.setText(!configured || !rule.usesWeb(address) ? "管理网页源" : rule.calendarFeed(address) ? "检查该日历" : "检查该网页");
        };
        namedWebCoverageChanged = update;
        close.addActionListener(event -> dialog.dispose());
        run.addActionListener(event -> {
            var rule = inbox.rule();
            if (!inbox.feeds().contains(address) || !rule.usesWeb(address)) {
                dialog.dispose();
                manageFeeds();
                return;
            }
            run.setEnabled(false);
            bindRecovered(recovered, dialog, List.of());
            message[0] = "正在检查来源…";
            update.run();
            recheckWebSource(FeedRefresh.Target.from(rule, address), dialog::isShowing).thenAccept(report -> {
                if (!dialog.isShowing()) return;
                message[0] = report.feedback();
                update.run();
                bindRecovered(recovered, dialog, report.refs());
                run.setEnabled(true);
            });
        });
        update.run();
        dialog.setVisible(true);
        if (namedWebCoverageChanged == update) namedWebCoverageChanged = null;
        dialog.dispose();
    }

    private JButton recoveredButton() {
        var button = new JButton(AgendaSelection.VIEW_RECOVERED);
        button.setVisible(false);
        return button;
    }

    private void bindRecovered(JButton button, JDialog dialog, List<AgendaSelection.Ref> refs) {
        for (var listener : button.getActionListeners()) button.removeActionListener(listener);
        button.setVisible(!refs.isEmpty());
        if (!refs.isEmpty()) button.addActionListener(event -> {
            if (showRecovered(refs)) dialog.dispose();
            else {
                button.setVisible(false);
                JOptionPane.showMessageDialog(dialog, AgendaSelection.RECOVERED_MISSING);
            }
        });
    }

    private void showApplicationRecheck(SourceCoverage.Named named, List<String> lines, int connectionLine,
                                         IntakeFeedback.Suggestion feedback, Runnable adjust) {
        showNotificationRecheck(named, lines, connectionLine, feedback, adjust, false);
    }

    private void showNotificationRecheck(SourceCoverage.Named named, List<String> lines, int connectionLine,
                                          IntakeFeedback.Suggestion feedback, Runnable adjust, boolean startCheck) {
        int retainedLine = lines.size() - 1;
        if (feedback != null) lines.add(feedback.message());
        var summary = area(String.join("\n", lines), Math.max(5, lines.size() + 2));
        summary.setEditable(false);
        var run = new JButton(recheckCaption(named));
        var recovered = recoveredButton();
        var close = new JButton("关闭");
        var review = new JButton(feedback == null ? "调整范围" : IntakeFeedback.REVIEW);
        Object[] options = named.chatPlatform() ? new Object[]{run, recovered, close} : new Object[]{run, review, recovered, close};
        var pane = new JOptionPane(scroll(summary), JOptionPane.PLAIN_MESSAGE, JOptionPane.DEFAULT_OPTION, null, options, close);
        var dialog = pane.createDialog(frame, named.heading() + " · " + SourceCoverage.HEADING);
        close.addActionListener(event -> dialog.dispose());
        review.addActionListener(event -> {
            dialog.dispose();
            if (feedback == null) adjust.run();
            else reviewIntakeFeedback(feedback);
        });
        var check = new NamedApplicationCheck(named, dialog, (message, caption) -> {
            if (named.chatPlatform()) {
                lines.set(0, SourceCoverage.namedChatRange(SourceCoverage.namedChatRoutes(inbox.rule(), named), named));
                lines.set(retainedLine, notificationReplayDetail(inbox.rule(), named.source()));
            } else {
                var binding = applicationNotices.bindings().get(named.identity());
                lines.set(0, binding == null ? "当前未汇入该应用通知。" : binding.scope().summary());
                lines.set(retainedLine, applicationReplayDetail(named));
            }
            lines.set(connectionLine, notificationState.getText().lines().findFirst().orElse("系统通知暂未接入"));
            String detail = String.join("\n", lines);
            summary.setText(lines.get(retainedLine).lines().anyMatch(message::equals) ? detail : detail + "\n\n" + message);
            summary.setCaretPosition(0);
            if (caption != null) run.setText(caption);
            run.setEnabled(caption != null);
        }, refs -> bindRecovered(recovered, dialog, refs));
        namedApplicationCheck = check;
        run.addActionListener(event -> check.start());
        dialog.addWindowFocusListener(new WindowAdapter() {
            @Override public void windowLostFocus(WindowEvent event) { check.leftWindow(); }
            @Override public void windowGainedFocus(WindowEvent event) { check.returnedToWindow(); }
        });
        if (startCheck) SwingUtilities.invokeLater(() -> { if (dialog.isShowing()) check.start(); });
        try {
            dialog.setVisible(true);
        } finally {
            check.cancel();
            if (namedApplicationCheck == check) namedApplicationCheck = null;
            dialog.dispose();
        }
    }

    private boolean notificationReady() { return notificationAllowed && notifications.running(); }

    private String recheckCaption(SourceCoverage.Named named) {
        if (!notificationReady()) return "接入通知并补查";
        return named.chatPlatform() ? "补查" + named.heading() : "补查该应用通知";
    }

    private final class NamedApplicationCheck {
        private final SourceCoverage.Named named;
        private final JDialog dialog;
        private final java.util.function.BiConsumer<String, String> view;
        private final java.util.function.Consumer<List<AgendaSelection.Ref>> recovered;
        private final Timer expiration = new Timer((int) NotificationReplay.REQUEST_LIFETIME,
                event -> finish("这次补查已过期，可重新发起。"));
        private NotificationReplay.NamedRequest request;
        private SwingWorker<java.util.concurrent.Callable<NotificationReplay.Check>, Void> read;
        private boolean offerSettings;
        private boolean waitingForSettings;
        private boolean leftForSettings;
        private boolean checkingSettings;

        NamedApplicationCheck(SourceCoverage.Named named, JDialog dialog, java.util.function.BiConsumer<String, String> view,
                              java.util.function.Consumer<List<AgendaSelection.Ref>> recovered) {
            this.named = named;
            this.dialog = dialog;
            this.view = view;
            this.recovered = recovered;
            expiration.setRepeats(false);
        }

        void start() {
            recovered.accept(List.of());
            if (request == null) {
                request = NotificationReplay.NamedRequest.begin(named, inbox.rule(), applicationNotices.bindings(), System.currentTimeMillis());
                if (request == null) { finish("这个来源的汇入范围已更新。"); return; }
                expiration.restart();
            }
            if (!valid()) return;
            if (notificationReady()) {
                read();
            } else if (offerSettings) {
                waitingForSettings = true;
                leftForSettings = false;
                view.accept("开启权限后回到这里，会自动补查当前应用。", null);
                if (!openNotificationPermissionSettings()) finish("请在 Windows 设置中搜索「通知访问权限」。");
            } else {
                view.accept("连接后会自动补查当前应用。", null);
                startNotifications(true, false);
            }
        }

        void leftWindow() { if (waitingForSettings) leftForSettings = true; }

        void returnedToWindow() {
            if (!leftForSettings || !waitingForSettings || !valid()) return;
            leftForSettings = false;
            waitingForSettings = false;
            checkingSettings = true;
            view.accept("正在核对通知权限…", null);
            if (notificationReady()) read();
            else startNotifications(false, false);
        }

        boolean connectionChanged(String code) {
            if (request == null || !dialog.isShowing() || waitingForSettings) return false;
            if (code.equals("ALLOWED")) {
                if (read == null) read();
            } else if (code.equals("DENIED") || code.equals("NEEDS_PERMISSION")) {
                offerSettings = true;
                if (checkingSettings && valid()) {
                    checkingSettings = false;
                    waitingForSettings = true;
                    view.accept("系统通知权限尚未开启。开启后回到这里会继续补查。", "打开系统设置");
                } else if (request != null) finish("系统通知权限尚未开启。");
            } else if (code.equals("NEEDS_PACKAGE")) {
                finish("请从开始菜单打开EasyDDL的 Windows 通知版，再发起补查。");
            } else {
                finish("系统通知暂未接入，可重试。");
            }
            return true;
        }

        private boolean valid() {
            if (request == null) return false;
            if (request.remaining(System.currentTimeMillis()) == 0) finish("这次补查已过期，可重新发起。");
            else if (!request.matches(inbox.rule(), applicationNotices.bindings())
                    || named.chatPlatform() && !toastScope(inbox.rule(), named.source())) finish("这个来源的汇入范围已更新。");
            else return true;
            return false;
        }

        private void read() {
            if (!valid()) return;
            offerSettings = false;
            var attempt = request;
            int connection = notificationAttempt;
            String toastRange = named.chatPlatform() ? NotificationReplay.scope(inbox.rule(), named.source()) : "";
            view.accept("正在补查系统留存通知…", null);
            read = new SwingWorker<>() {
                @Override protected java.util.concurrent.Callable<NotificationReplay.Check> doInBackground() throws Exception {
                    if (named.chatPlatform()) {
                        var source = named.source();
                        var snapshot = WindowsNotifications.snapshot(Set.of(source));
                        return () -> settleNotificationReplay(Map.of(source, toastRange), snapshot).get(source);
                    }
                    var snapshot = WindowsNotifications.snapshotApplication(named.identity());
                    return () -> settleApplicationReplay(attempt, snapshot);
                }

                @Override protected void done() {
                    if (request != attempt || !dialog.isShowing()) return;
                    read = null;
                    if (!valid()) return;
                    String result = "本次补查未完成，可重试。";
                    List<AgendaSelection.Ref> refs = List.of();
                    try {
                        var save = get();
                        var check = connection == notificationAttempt && notificationReady() ? save.call() : null;
                        if (check != null) {
                            result = check.describe(Workbench.this::date);
                            refs = check.refs();
                        }
                    } catch (InterruptedException cancelled) {
                        Thread.currentThread().interrupt();
                    } catch (Exception unavailable) {
                        System.err.println("Could not recheck a notification source.");
                    }
                    finish(result);
                    recovered.accept(refs);
                }
            };
            read.execute();
        }

        private void finish(String message) {
            cancel();
            view.accept(message, !notificationReady() && offerSettings ? "打开系统设置" : recheckCaption(named));
            recovered.accept(List.of());
        }

        void cancel() {
            request = null;
            waitingForSettings = false;
            leftForSettings = false;
            checkingSettings = false;
            expiration.stop();
            if (read != null) {
                read.cancel(true);
                read = null;
            }
        }
    }

    private Set<SourceCoverage.Target> sourceRecoveryTargets() {
        var rule = inbox.rule();
        return SourceCoverage.recoveryTargets(rule, platform -> {
            var provider = Provider.valueOf(platform.name());
            return (courseRun == null || courseRun.provider != provider || courseRun.cancelled) && !courseSync.canResume(provider);
        }, (source, route) -> chatNeedsConnection(source == Source.QQ ? Channel.QQ : Channel.WECHAT, rule, route));
    }

    private boolean chatNeedsConnection(Channel chat, Rule rule, Rule route) {
        var base = rule.forSource(chat.source);
        if (toastScope(rule, chat.source) && route.equals(base)) return !notificationAllowed && !notifications.running();
        var settings = chatSettings.get(chat);
        if (settings.opening || runningChat == chat && route.equals(runningChatRule)) return false;
        var saved = settings.coverage(route, base);
        return saved.plan() == null || !saved.plan().matches(route, settings.course(route), currentCourseRoster(route))
                || ChatRecovery.from(saved) != ChatRecovery.NONE;
    }

    private void openSourceRecovery() {
        var targets = sourceRecoveryTargets();
        if (targets.isEmpty()) { deviceSync.refreshSources(); return; }
        showSourceCoverage(new SourceCoverage.Query(targets, false), true);
    }

    private void openSourceStatistics() {
        if (settingsWindow != null && settingsWindow.isDisplayable()) settingsWindow.dispose();
        if (sourceStatisticsWindow == null) sourceStatisticsWindow = new SourceStatisticsWindow(zone, this::sourceStatistics,
                this::draft, this::showUpdates, this::checkAllSources, deviceSync.sourceActions());
        showWorkspace(WorkbenchPages.Page.SOURCES, sourceStatisticsWindow.component());
        sourceStatisticsWindow.unread(inbox.updateCount());
        sourceStatisticsWindow.refreshSoon();
    }

    private void refreshSourceStatistics() {
        if (sourceStatisticsWindow != null) sourceStatisticsWindow.refreshSoon();
        if (healthReply != null) SwingUtilities.invokeLater(this::refreshHealthReply);
    }

    private void refreshHealthReply() {
        if (healthReply == null || !workspace.is(WorkbenchPages.Page.INTAKE)) return;
        if (!intakePage.current(healthReply.turn())) { healthReply = null; return; }
        replyWithSourceHealth(healthReply.turn(), healthReply.query());
    }

    private List<SourceStatisticsWindow.Source> sourceConnections(long now) {
        var sources = new ArrayList<SourceStatisticsWindow.Source>();
        var rule = inbox.rule();
        boolean configured = !inbox.ruleSnapshot().implicitIntakeDefaults();
        boolean courseListed = false;
        for (var provider : Provider.activeProviders()) {
            if (!needsCourse(provider) || rule.courseProviders().isEmpty() && courseSync.snapshot(provider) == null
                    && !rule.courseCatalogOnly(provider.core())) continue;
            sources.add(courseStatistics(provider, now));
            courseListed = true;
        }
        if (!courseListed) {
            boolean selected = configured && rule.courseHomework(Provider.UCAS.core());
            sources.add(unconnectedSource("course:" + Provider.UCAS.name(), Provider.UCAS.label, "国", "课程平台", selected,
                    selected ? "本机尚未连接。" : "尚未设置课程汇入。",
                    courseActions(Provider.UCAS, selected)));
        }
        for (var chat : List.of(Channel.QQ, Channel.WECHAT)) {
            if (configured && !rule.chatRoutes(chat.source).isEmpty()) sources.add(chatStatistics(chat, rule, now));
            else sources.add(unconnectedSource("notification:" + chat.source.name(), chat.label,
                    chat == Channel.QQ ? "Q" : "微", "群聊", false, "尚未设置群聊汇入。",
                    List.of(new SourceStatisticsWindow.Action("设置汇入", this::draft))));
        }
        var apps = applicationNotices.bindings();
        for (var app : apps.values().stream().sorted(java.util.Comparator.comparing(AppNotice.Binding::label)).toList()) {
            var named = new SourceCoverage.Named(Source.APP, app.identity(), app.label());
            var requested = NotificationReplay.NamedRequest.begin(named, rule, apps, now);
            var saved = applicationCoverage(requested);
            var check = saved == null ? null : saved.latest();
            long read = saved == null ? 0 : saved.lastBodyReadAt();
            long attempt = check == null ? read : Math.max(read, check.at());
            var presentation = notificationPresentation(check, read, "等待系统提供该应用的通知正文");
            sources.add(sourceRow(named.key(), app.label(), "应", "应用通知", notificationReady(), true, presentation.health(),
                    presentation.status(), read, attempt, 0, presentation.health() == SourceStatisticsWindow.Health.HEALTHY,
                    presentation.detail(), app.scope().summary(),
                    "查看通知接入", () -> showNamedSourceCoverage(named)));
        }
        sources.addAll(webStatistics(rule));
        if (!inbox.pendingWebAddresses().isEmpty()) sources.add(sourceRow("web:pending", "待接入网页", "网", "网页",
                false, false, SourceStatisticsWindow.Health.ACTION, "填写来源地址后才能检查。", 0, 0, 0, false,
                "", "", PendingWebAddress.FILL, () -> editSourceAddress(false)));
        if (inbox.calendarAddressPending()) sources.add(sourceRow("calendar:pending", "待接入日历", "历", "日历",
                false, false, SourceStatisticsWindow.Health.ACTION, "填写日历地址后才能检查。", 0, 0, 0, false,
                "", "", InstructionPlan.CALENDAR_ADDRESS, () -> editSourceAddress(true)));
        return sources;
    }

    private SourceStatisticsWindow.View sourceStatistics() {
        long now = System.currentTimeMillis();
        var sources = sourceConnections(now);
        var history = inbox.sourceIntakeHistory();
        var coverage = SourceStatistics.compute(now, zone, history.startedAt(), sources.stream().map(SourceStatisticsWindow.Source::connection).toList(),
                history.originals(), history.items());
        var rows = sources.stream().map(source -> source.withRecent(coverage.sources().get(source.connection().key()).days())).toList();
        return new SourceStatisticsWindow.View(coverage.connectedCount(), coverage.automaticHealthyCount(), coverage.weekOriginals(),
                coverage.weekNewItems(), coverage.weekCoverageComplete(), rows);
    }

    private List<SourceStatisticsWindow.Source> webStatistics(Rule rule) {
        var addresses = inbox.feeds();
        var checks = feedChecks.health(addresses, rule);
        var descriptions = feedChecks.coverage(addresses, rule, this::date);
        var rows = new ArrayList<SourceStatisticsWindow.Source>();
        for (int index = 0; index < addresses.size(); index++) {
            String address = addresses.get(index);
            var check = checks.get(address);
            var detail = descriptions.get(index);
            var health = switch (check.health()) {
                case HEALTHY -> SourceStatisticsWindow.Health.HEALTHY;
                case PAUSED -> SourceStatisticsWindow.Health.PAUSED;
                case CHECKING -> SourceStatisticsWindow.Health.ATTENTION;
                case ATTENTION -> check.latestAttempt() == FeedChecks.Attempt.PERMISSION_REQUIRED
                        ? SourceStatisticsWindow.Health.ACTION : SourceStatisticsWindow.Health.ATTENTION;
                case UNKNOWN -> check.lastSuccessAt() == 0 ? SourceStatisticsWindow.Health.FIRST : SourceStatisticsWindow.Health.WAITING;
            };
            String statement = switch (health) {
                case HEALTHY -> "当前范围的后台检查已开启。";
                case PAUSED -> "当前规则已暂停这个来源。";
                case ACTION -> "该来源需要重新授权。";
                case ATTENTION -> check.latestAttempt() == FeedChecks.Attempt.PARTIAL ? "检查已完成一部分，仍有内容待核对。"
                        : detail.text();
                default -> "等待按当前范围完成检查。";
            };
            String coverage = check.calendarDetail().strip();
            if (coverage.isEmpty() && check.announcements() >= 0) coverage = "读取公告 " + check.announcements() + " 条";
            if (check.coverage() == FeedChecks.Coverage.PREVIOUS && !coverage.isEmpty()) coverage = "先前范围 · " + coverage;
            String name = FeedChecks.label(address);
            var named = new SourceCoverage.Named(Source.IMPORT, address, name);
            rows.add(sourceRow(named.key(), name, detail.calendar() ? "历" : "网", detail.calendar() ? "日历" : "网页",
                    check.lastSuccessAt() > 0, check.active(), health, statement, check.lastSuccessAt(), check.lastAttemptAt(),
                    0, check.currentCoverage(), coverage, rule.forWeb(address).filterScope().summary(),
                    "查看检查与设置", () -> showNamedSourceCoverage(named)));
        }
        return List.copyOf(rows);
    }

    private SourceStatisticsWindow.Source courseStatistics(Provider provider, long now) {
        var saved = courseSync.snapshot(provider);
        var report = saved == null ? null : saved.report();
        String scope = courseScope(provider);
        String scopeHash = CourseProgress.hash(scope);
        boolean current = report != null && scopeHash.equals(saved.reportScope());
        var completion = saved == null ? null : saved.completion();
        boolean confirmed = completion != null && completion.matches(scopeHash);
        boolean running = courseRun != null && courseRun.provider == provider && !courseRun.cancelled && !courseRun.finished
                && scope.equals(courseRun.scope);
        var problem = saved == null ? null : saved.problem();
        boolean connected = saved != null && problem != ChaoxingConnect.State.LOGIN
                && (report != null || saved.lastCheckedAt() > 0);
        boolean automatic = courseSync.rememberLogin();
        var health = running ? SourceStatisticsWindow.Health.CHECKING
                : !connected ? SourceStatisticsWindow.Health.ACTION
                : !automatic ? SourceStatisticsWindow.Health.PAUSED
                : problem != null || current && report.partial() ? SourceStatisticsWindow.Health.ATTENTION
                : report == null ? SourceStatisticsWindow.Health.FIRST
                : !current || !confirmed ? SourceStatisticsWindow.Health.WAITING : SourceStatisticsWindow.Health.HEALTHY;
        String coverage = saved == null ? "" : saved.coverage(scopeHash);
        long success = completion == null ? 0 : completion.at();
        long next = courseSync.nextCheck(provider, now, scope);
        var target = provider == Provider.UCAS ? SourceCoverage.Target.UCAS : SourceCoverage.Target.CHAOXING;
        int gaps = inbox.courseDeadlineGaps(provider.core(), now).size();
        return sourceRow("course:" + provider.name(), provider.label, provider == Provider.UCAS ? "国" : "学", "课程平台",
                connected, automatic, health, courseStatus(provider).lines().findFirst().orElse(""), success, saved == null ? 0 : saved.lastAttemptAt(),
                next > now && next < Long.MAX_VALUE ? next : 0, confirmed, coverage,
                tracksCourseAssignments(provider) ? "课程作业与提交状态" : "匹配本学期课程群所用的课程目录",
                "查看课程连接", () -> showSourceCoverage(new SourceCoverage.Query(Set.of(target), false)))
                .withActions(courseActions(provider, tracksCourseAssignments(provider)))
                .withDeadlineReview(gaps, () -> showCourseDeadlineReview(provider));
    }

    private List<SourceStatisticsWindow.Action> courseActions(Provider provider, boolean tracksHomework) {
        var actions = new ArrayList<SourceStatisticsWindow.Action>();
        actions.add(new SourceStatisticsWindow.Action("打开课程平台", () -> launchChaoxing(provider, false)));
        if (tracksHomework) {
            actions.add(new SourceStatisticsWindow.Action("立即同步课程", courseRun == null && returnReview == null,
                    () -> launchChaoxing(provider, true)));
        } else {
            actions.add(new SourceStatisticsWindow.Action(IntakeConnections.ADD_COURSE,
                    () -> addCourseHomework(IntakeConnections.Course.valueOf(provider.name()))));
        }
        if (Provider.activeProviders().size() > 1) actions.add(new SourceStatisticsWindow.Action("切换平台", this::openChaoxing));
        return actions;
    }

    private void showCourseDeadlineReview(Provider provider) {
        var gaps = inbox.courseDeadlineGaps(provider.core(), System.currentTimeMillis());
        if (gaps.isEmpty()) {
            refreshSourceStatistics();
            SettingsView.dialog(frame, CourseDeadlineReview.HEADING, SettingsView.status(CourseDeadlineReview.CLEAR), 0, "关闭");
            return;
        }
        chooseItem(CourseDeadlineReview.choices(gaps), provider.label + " · " + CourseDeadlineReview.HEADING,
                gap -> " · " + gap.reason().label, gap -> openAnswerDetails(gap.ref(), null));
    }

    private SourceStatisticsWindow.Source chatStatistics(Channel chat, Rule rule, long now) {
        var source = chat.source;
        var routes = rule.chatRoutes(source);
        var base = rule.forSource(source);
        var settings = chatSettings.get(chat);
        boolean fromNotifications = toastScope(rule, source) && routes.contains(base);
        var savedNotice = fromNotifications ? NotificationReplay.checkedCoverage(inbox.directory(), rule, source) : null;
        var replay = savedNotice == null ? null : savedNotice.latest();
        long read = fromNotifications ? lastNotificationBody(rule, source, savedNotice) : 0;
        long attempt = replay == null ? read : Math.max(read, replay.at());
        boolean connected = fromNotifications && notificationReady();
        boolean automatic = fromNotifications;
        var presentation = fromNotifications ? notificationPresentation(replay, read, "等待系统提供" + chat.label + "通知正文") : null;
        var health = presentation == null ? SourceStatisticsWindow.Health.HEALTHY : presentation.health();
        String status = presentation != null ? presentation.status() : "群聊历史按需检查。";
        if (connected && NotificationReplay.scope(rule, source).equals(runningNotificationReplay.get(source))) {
            health = SourceStatisticsWindow.Health.CHECKING;
            status = "正在补查系统保留的通知";
        }
        var ranges = new ArrayList<String>();
        var actual = new ArrayList<String>();
        if (presentation != null) actual.add(presentation.detail());
        for (var route : routes) ranges.add(SourceCoverage.chatRange(route, source));
        for (var route : routes) {
            var saved = settings.coverage(route, base);
            var roster = currentCourseRoster(route);
            boolean current = saved.plan() != null && saved.plan().matches(route, settings.course(route), roster);
            boolean successful = current && saved.checkedAt() > 0;
            boolean needsClient = current && saved.needsClient();
            connected |= successful && !needsClient;
            if (successful) read = Math.max(read, saved.checkedAt());
            boolean running = runningChat == chat && route.equals(runningChatRule);
            var routeHealth = running ? SourceStatisticsWindow.Health.CHECKING
                    : needsClient ? SourceStatisticsWindow.Health.ACTION
                    : settings.failed || successful && saved.lastPartial() ? SourceStatisticsWindow.Health.ATTENTION
                    : SourceStatisticsWindow.Health.MANUAL;
            boolean reportsHistory = !fromNotifications || !route.equals(base) || successful || needsClient || running || settings.failed;
            if (reportsHistory && routeHealth.priority() > health.priority()) health = routeHealth;
            actual.addAll(chatStatus(chat, route, base).lines());
        }
        var target = chat == Channel.QQ ? SourceCoverage.Target.QQ : SourceCoverage.Target.WECHAT;
        var controls = new ArrayList<SourceStatisticsWindow.Action>();
        controls.add(new SourceStatisticsWindow.Action("补收聊天历史", runningChat == null, () -> chooseChatHistory(chat, false, null)));
        controls.add(new SourceStatisticsWindow.Action("同步设置", () -> manageChat(chat)));
        if (routes.stream().anyMatch(route -> settings.coverage(route, base).needsClient())) {
            controls.add(new SourceStatisticsWindow.Action(chatOpenLabel(chat), !settings.opening, () -> openChatClient(chat)));
        }
        return sourceRow("notification:" + source.name(), chat.label, chat == Channel.QQ ? "Q" : "微", "群聊", connected, automatic,
                health, status,
                read, Math.max(read, attempt), 0, health == SourceStatisticsWindow.Health.HEALTHY,
                String.join("\n", actual), String.join("\n", ranges), "查看群聊连接",
                () -> showSourceCoverage(new SourceCoverage.Query(Set.of(target), false))).withActions(controls);
    }

    private SourceStatisticsWindow.Health notificationHealth(boolean verified) {
        if (notificationReady()) return verified ? SourceStatisticsWindow.Health.HEALTHY : SourceStatisticsWindow.Health.FIRST;
        return notifications.running() ? SourceStatisticsWindow.Health.CHECKING : SourceStatisticsWindow.Health.ACTION;
    }

    private record NotificationPresentation(SourceStatisticsWindow.Health health, String status, String detail) {}

    private NotificationPresentation notificationPresentation(NotificationReplay.Check check, long read, String waiting) {
        var health = notificationHealth(read > 0);
        String status = notificationStatusLine();
        boolean latestCheck = check != null && check.at() >= read;
        if (notificationReady() && latestCheck) {
            if (check.outcome() != NotificationReplay.Outcome.CHECKED) {
                health = SourceStatisticsWindow.Health.ATTENTION;
                status = check.outcome() == NotificationReplay.Outcome.PARTIAL ? "部分已读" : "暂未能读取通知";
            } else if (check.count().readable() == 0) {
                health = SourceStatisticsWindow.Health.WAITING;
                status = "暂无留存正文";
            }
        }
        String detail = latestCheck ? check.describe(this::date) : read > 0 ? SourceCoverage.READABLE_NOTICE : waiting;
        return new NotificationPresentation(health, status, detail);
    }

    private String notificationStatusLine() {
        return notificationState.getText().lines().findFirst().orElse("系统通知尚未接入");
    }

    private static SourceStatisticsWindow.Source sourceRow(String key, String name, String marker, String kind, boolean connected,
            boolean automatic, SourceStatisticsWindow.Health health, String status, long success, long attempt, long next,
            boolean currentCoverage, String coverage, String scope, String action, Runnable open) {
        var connection = new SourceStatistics.Connection(key, true, connected, automatic, health.shared(), attempt, success, currentCoverage);
        return new SourceStatisticsWindow.Source(connection, name, marker, kind, health, status, next, coverage, scope,
                List.of(), action, open, null, List.of());
    }

    private static SourceStatisticsWindow.Source unconnectedSource(String key, String name, String marker, String kind,
            boolean configured, String status, List<SourceStatisticsWindow.Action> controls) {
        var health = configured ? SourceStatisticsWindow.Health.ACTION : SourceStatisticsWindow.Health.WAITING;
        var connection = new SourceStatistics.Connection(key, configured, false, false, health.shared(), 0, 0, false);
        return new SourceStatisticsWindow.Source(connection, name, marker, kind, health, status, 0, "", "",
                List.of(), null, null, null, controls);
    }

    private void showSourceCoverage(SourceCoverage.Query query) { showSourceCoverage(query, false); }

    private void replyWithSourceHealth(IntakePage.Submission turn, SourceCoverage.Query query) {
        long now = System.currentTimeMillis();
        var sources = sourceConnections(now).stream().filter(source -> source.connection().configured()).toList();
        String text = SourceStatistics.brief(now, sources.stream()
                .map(source -> new SourceStatistics.NamedConnection(source.name(), source.connection())).toList());
        var actions = new ArrayList<IntakePage.Shortcut>();
        if (sources.isEmpty()) {
            actions.add(new IntakePage.Shortcut("填入示例", () -> intakePage.fill(InstructionPlan.INTAKE_EXAMPLE)));
        } else {
            for (var provider : Provider.activeProviders()) {
                if (sources.stream().anyMatch(source -> source.connection().key().equals("course:" + provider.name())
                        && source.health() == SourceStatisticsWindow.Health.ACTION) && !courseSync.canResume(provider)) {
                    actions.add(new IntakePage.Shortcut("登录" + provider.label, () -> launchChaoxing(provider, false)));
                }
            }
            if (!notifications.running() && (!applicationNotices.bindings().isEmpty() || sources.stream().anyMatch(source ->
                    source.connection().automatic() && source.connection().key().startsWith("notification:")))) {
                actions.add(new IntakePage.Shortcut("授权通知访问", () -> startNotifications(true, true)));
            }
            if (!inbox.pendingWebAddresses().isEmpty())
                actions.add(new IntakePage.Shortcut(PendingWebAddress.FILL, () -> editSourceAddress(false)));
            if (inbox.calendarAddressPending())
                actions.add(new IntakePage.Shortcut(InstructionPlan.CALENDAR_ADDRESS, () -> editSourceAddress(true)));
            if (actions.isEmpty() && allSources == null) actions.add(new IntakePage.Shortcut("检查全部", () -> {
                openSources();
                checkAllSources();
            }));
        }
        actions.add(new IntakePage.Shortcut("查看来源", this::openSources));
        actions.add(new IntakePage.Shortcut(IntakeProbe.ACTION, () -> editIntakeProbe(IntakeProbe.Request.from(query), null)));
        var next = new HealthReply(turn, query, text, actions.stream().map(IntakePage.Shortcut::label).toList());
        if (next.equals(healthReply)) return;
        healthReply = next;
        intakePage.answer(text, actions);
    }

    private void showSourceCoverage(SourceCoverage.Query query, boolean recovering) {
        if (!recovering && replyingInIntake() && query.targets().isEmpty() && !query.diagnosing()) {
            replyWithSourceHealth(pageSubmission, query);
            return;
        }
        var body = column(PAPER);
        var rule = inbox.rule();
        if (recovering) add(body, wrapped(SourceCoverage.RECOVERY_HINT, PAPER), 9);
        if (query.diagnosing()) add(body, wrapped(SourceCoverage.LIMIT, PAPER), 9);
        if (query.shows(SourceCoverage.Target.NOTIFICATIONS)) {
            String checks = notificationReplayDetails(rule);
            addCoverage(body, "系统通知", notificationState.getText() + (checks.isEmpty() ? "" : "\n" + checks),
                    "查看通知设置", () -> openSettings(SettingsView.Group.SOURCES));
        }
        for (var chat : CHAT_SOURCES) {
            var target = chat == Channel.QQ ? SourceCoverage.Target.QQ : SourceCoverage.Target.WECHAT;
            if (!query.shows(target)) continue;
            var routes = recovering ? SourceCoverage.recoveryChatRoutes(rule, chat.source).stream()
                    .filter(route -> chatNeedsConnection(chat, rule, route)).toList() : rule.chatRoutes(chat.source);
            if (routes.isEmpty()) {
                if (recovering) continue;
                addCoverage(body, chat.label, "未纳入当前汇入规则", "调整汇入范围", () -> composeDraft(null, null, "汇入" + chat.label + "的"));
                continue;
            }
            var card = settingsCard(chat.label);
            var summary = wrapped(chatCoverage(chat, routes), SURFACE);
            add(card, summary, 6);
            var actions = row(SURFACE, FlowLayout.LEFT);
            var named = routes.stream().filter(route -> namedChatRoute(chat, route)).toList();
            if (recovering && !notifications.running() && toastScope(rule, chat.source) && routes.contains(rule.forSource(chat.source))) {
                actions.add(button("接入系统通知", false, event -> {
                    closeDialog(body);
                    SwingUtilities.invokeLater(() -> {
                        if (!sourceRecoveryTargets().contains(target) || !toastScope(inbox.rule(), chat.source)) return;
                        var source = SourceCoverage.Named.chatNotifications(chat.source);
                        showNotificationRecheck(source, new ArrayList<>(List.of(SourceCoverage.namedChatRange(
                                SourceCoverage.namedChatRoutes(inbox.rule(), source), source), notificationState.getText(),
                                notificationReplayDetail(inbox.rule(), chat.source))), 1, null, () -> {}, true);
                    });
                }));
            } else if (!recovering && notificationAllowed && toastScope(rule, chat.source)) {
                actions.add(button("补查保留通知", false, event -> recheckRetained(chat, summary, (JButton) event.getSource())));
            } else if (!toastScope(rule, chat.source) && named.isEmpty()) {
                actions.add(button("补收聊天历史", false, event -> {
                    closeDialog(body);
                    SwingUtilities.invokeLater(() -> requestChatHistory(chat, recovering ? routes.getFirst() : null,
                            recovering ? chat.label + "群聊" : null));
                }));
            }
            var base = rule.forSource(chat.source);
            ChatRecovery recovery = ChatRecovery.NONE;
            for (var route : routes) {
                var coverage = chatStatus(chat, route, base);
                if (coverage.recovery() == ChatRecovery.OPEN || recovery == ChatRecovery.NONE) recovery = coverage.recovery();
            }
            if (recovery != ChatRecovery.NONE) {
                actions.add(button(recovery.caption(chat), false, event -> {
                    closeDialog(body);
                    SwingUtilities.invokeLater(() -> openChatClient(chat));
                }));
            }
            actions.add(button("查看同步设置", false, event -> {
                closeDialog(body);
                SwingUtilities.invokeLater(() -> manageChat(chat));
            }));
            add(card, actions, 0);
            for (var route : named) {
                add(card, scopedChatButton(chat, route, () -> {
                    closeDialog(body);
                    SwingUtilities.invokeLater(() -> requestChatHistory(chat, route, recovering ? chat.label + "群聊" : null));
                }), 5);
            }
            add(body, card, 8);
        }
        if (query.shows(SourceCoverage.Target.COURSES)) {
            if (recovering) addCoverage(body, "课程平台", "本机尚未连接", "选择课程平台", () -> {
                if (!sourceRecoveryTargets().contains(SourceCoverage.Target.COURSES)) return;
                var provider = chooseCourse("连接课程平台");
                if (provider != null && sourceRecoveryTargets().contains(SourceCoverage.Target.COURSES)) {
                    launchChaoxing(provider, false, CourseRecovery.SOURCE);
                }
            });
            else {
                boolean tracks = readyCourseProviders().stream().anyMatch(this::tracksCourseAssignments);
                addCoverage(body, "课程平台", courseStatus(), tracks ? "打开课程平台" : IntakeConnections.ADD_COURSE,
                        tracks ? this::openCourseWindow : () -> addCourseHomework(IntakeConnections.Course.CHOOSE));
            }
        }
        for (var provider : Provider.activeProviders()) {
            var target = provider == Provider.UCAS ? SourceCoverage.Target.UCAS : SourceCoverage.Target.CHAOXING;
            if (!query.shows(target)) continue;
            if (recovering) {
                var saved = courseSync.snapshot(provider);
                String caption = (saved != null && saved.problem() == ChaoxingConnect.State.LOGIN ? "重新登录" : "连接") + provider.label;
                addCoverage(body, provider.label, courseStatus(provider), caption, () -> {
                    if (sourceRecoveryTargets().contains(target)) launchChaoxing(provider, false, CourseRecovery.SOURCE);
                });
                continue;
            }
            boolean enabled = tracksCourseAssignments(provider);
            var card = addCoverage(body, provider.label, courseStatus(provider), enabled ? "打开" + provider.label : IntakeConnections.ADD_COURSE,
                    () -> {
                        if (tracksCourseAssignments(provider)) launchChaoxing(provider, false);
                        else addCourseHomework(provider == Provider.UCAS ? IntakeConnections.Course.UCAS : IntakeConnections.Course.CHAOXING);
                    });
            if (!enabled && inbox.rule().courseCatalogOnly(provider.core())) {
                add(card, button("连接课程目录", false, event -> {
                    closeDialog(body);
                    SwingUtilities.invokeLater(() -> launchChaoxing(provider, false));
                }), 4);
            }
        }
        boolean web = query.shows(SourceCoverage.Target.WEB);
        boolean calendar = query.shows(SourceCoverage.Target.CALENDAR);
        if (web || calendar) {
            var sources = feedChecks.coverage(inbox.feeds(), rule, this::date);
            String schedule = syncing ? "正在检查" : "运行期间约每 15 分钟检查";
            if (web) {
                var waiting = inbox.pendingWebAddresses();
                var card = addCoverage(body, "网页", String.join("\n", SourceCoverage.websites(rule, sources, inbox.pendingWebsites(), schedule,
                        this::date, waiting)), waiting.isEmpty() ? "管理网页源" : PendingWebAddress.FILL,
                        waiting.isEmpty() ? this::manageFeeds : () -> editSourceAddress(false));
                if (!waiting.isEmpty()) add(card, button(PendingWebAddress.CANCEL, false, event -> {
                    closeDialog(body);
                    SwingUtilities.invokeLater(() -> {
                        var snapshot = inbox.ruleSnapshot();
                        var selected = choosePendingWebAddress(snapshot);
                        if (selected != null) confirmPlan(InstructionPlan.cancelWebAddress(snapshot, selected));
                    });
                }), 5);
            }
            if (calendar) {
                boolean waiting = inbox.calendarAddressPending();
                var card = addCoverage(body, "日历", String.join("\n", SourceCoverage.calendars(rule, sources, schedule, this::date, waiting)),
                        waiting ? InstructionPlan.CALENDAR_ADDRESS : "管理网页与日历", waiting ? () -> editSourceAddress(true) : this::manageFeeds);
                if (waiting) add(card, button(InstructionPlan.CANCEL_CALENDAR_ADDRESS, false, event -> {
                    closeDialog(body);
                    SwingUtilities.invokeLater(() -> cancelPendingCalendar());
                }), 5);
            }
        }
        var viewport = new DetailViewport();
        viewport.add(body, BorderLayout.CENTER);
        var pane = scroll(viewport);
        int height = Math.max(180, Math.min(460, body.getPreferredSize().height + 12));
        pane.setPreferredSize(new Dimension(565, height));
        var request = IntakeProbe.Request.from(query);
        boolean canProbe = !recovering && (request.source() != null || query.targets().isEmpty() || query.diagnosing());
        if (!recovering && replyingInIntake()) {
            intakePage.answer("这是当前的来源检查情况。", body, canProbe
                    ? List.of(new IntakePage.Shortcut(IntakeProbe.ACTION, () -> editIntakeProbe(request, null))) : List.of());
            return;
        }
        String[] buttons = canProbe ? new String[]{IntakeProbe.ACTION, "关闭"} : new String[]{"关闭"};
        int choice = JOptionPane.showOptionDialog(frame, pane, SourceCoverage.HEADING, JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE,
                null, buttons, "关闭");
        if (canProbe && choice == 0) editIntakeProbe(request, null);
    }

    private String chatCoverage(Channel chat) {
        return chatCoverage(chat, inbox.rule().chatRoutes(chat.source));
    }

    private String chatCoverage(Channel chat, List<Rule> routes) {
        var rule = inbox.rule();
        var lines = new ArrayList<String>();
        String notification = notificationState.getText().lines().findFirst().orElse("");
        if (routes.stream().anyMatch(route -> !route.groups(chat.source).isEmpty())) {
            lines.add(notification + " · 指定群消息由聊天历史补收");
        } else if (routes.stream().anyMatch(Rule::currentQqCourses)) {
            lines.add(notification + " · 本学期课程群作业由聊天历史补收");
        } else lines.add(notification + " · 覆盖系统提供的通知正文");
        String replay = notificationReplayDetail(rule, chat.source);
        if (!replay.isEmpty()) lines.add(replay);
        var base = rule.forSource(chat.source);
        for (var route : routes) {
            lines.add(SourceCoverage.chatRange(route, chat.source));
            lines.addAll(chatStatus(chat, route, base).lines());
        }
        return String.join("\n", lines);
    }

    private void recheckRetained(Channel chat, JTextArea summary, JButton button) {
        var rule = inbox.rule();
        Source source = chat.source;
        if (!notificationAllowed || !toastScope(rule, source)) {
            summary.setText(chatCoverage(chat));
            button.setEnabled(false);
            return;
        }
        long requestedAt = System.currentTimeMillis();
        String scope = NotificationReplay.scope(rule, source);
        button.setEnabled(false);
        if (!scope.equals(runningNotificationReplay.get(source))) queueNotificationReplay(Map.of(source, scope), rule);
        var completion = new Timer(150, null);
        completion.addActionListener(event -> {
            if (!button.isShowing()) { completion.stop(); return; }
            if (notificationAllowed && (scope.equals(runningNotificationReplay.get(source))
                    || scope.equals(waitingNotificationReplay.get(source)))) return;
            completion.stop();
            var current = inbox.rule();
            var result = NotificationReplay.checked(inbox.directory(), current, source);
            String detail = chatCoverage(chat);
            summary.setText(result != null && result.at() >= requestedAt && result.scope().equals(scope) ? detail : "本次补查未完成\n" + detail);
            button.setEnabled(notificationAllowed && toastScope(current, source));
        });
        completion.start();
    }

    private void startIntakeProbe(IntakeProbe.Request request) {
        if (request.source() != null && !request.body().isBlank()) {
            showIntakeProbe(new IntakeProbe.Sample(request.source(), request.origin(), request.body(), null));
        } else editIntakeProbe(request, null);
    }

    private void editIntakeProbe(IntakeProbe.Request request, LocalDate sent) {
        var fields = column(PAPER);
        var source = new JComboBox<>(IntakeProbe.Source.values());
        source.setSelectedItem(request.source());
        add(fields, label("来源", 13, MUTED, false), 3);
        add(fields, source, 6);
        var origin = new JTextField(request.origin(), 34);
        add(fields, label("群名、课程名或网页源地址（选填）", 13, MUTED, false), 3);
        add(fields, origin, 6);
        var date = new JTextField(sent == null ? "" : sent.toString(), 12);
        add(fields, label("发送或发布日期（选填，YYYY-MM-DD）", 13, MUTED, false), 3);
        add(fields, date, 6);
        var body = area(request.body(), 7);
        add(fields, label("原文", 13, MUTED, false), 3);
        add(fields, scroll(body), 0);
        while (ask(IntakeProbe.HEADING, fields, "检查")) {
            try {
                var sample = new IntakeProbe.Sample((IntakeProbe.Source) source.getSelectedItem(), origin.getText(), body.getText(),
                        IntakeProbe.date(date.getText(), LocalDate.now(zone)));
                showIntakeProbe(sample);
                return;
            } catch (IllegalArgumentException invalid) { error(invalid.getMessage()); }
        }
    }

    private void showIntakeProbe(IntakeProbe.Sample sample) {
        showIntakeProbe(sample, probe(sample));
    }

    private void showIntakeProbe(IntakeProbe.Sample sample, IntakeProbe.Report result) {
        if (!result.sections().isEmpty()) {
            showProbeSections(sample, result.sections());
            return;
        }
        boolean found = result.storedIds().size() == 1;
        boolean missing = result.storedIds().isEmpty();
        var buttons = new ArrayList<>(List.of("关闭", "补充信息"));
        if (found) buttons.add("查看已收录事项");
        else if (missing) buttons.add("调整汇入范围");
        int choice = JOptionPane.showOptionDialog(frame, wrapped(result.text(), PAPER), IntakeProbe.RESULT,
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, buttons.toArray(String[]::new), buttons.getFirst());
        if (choice == 1) SwingUtilities.invokeLater(() -> editIntakeProbe(new IntakeProbe.Request(sample.source(),
                sample.origin(), sample.body()), sample.sent()));
        if (choice == 2 && found) {
            var ref = inbox.itemRef(result.storedIds().getFirst());
            if (ref != null) openAnswerDetails(ref, null);
        } else if (choice == 2 && missing) SwingUtilities.invokeLater(() -> editProbeScope(sample, result.match(), null, -1));
    }

    private void showProbeSections(IntakeProbe.Sample sample, List<IntakeProbe.Section> sections) {
        var list = new JList<>(sections.stream().map(IntakeProbe.Section::row).toArray(String[]::new));
        var renderer = new javax.swing.DefaultListCellRenderer();
        renderer.putClientProperty("html.disable", true);
        list.setCellRenderer(renderer);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setSelectedIndex(0);
        var pane = scroll(list);
        pane.setPreferredSize(new Dimension(560, Math.min(300, Math.max(80, sections.size() * 27))));
        var buttons = new String[]{"关闭", "补充信息", "查看核对详情"};
        int choice = JOptionPane.showOptionDialog(frame, pane, IntakeProbe.RESULT, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, buttons, buttons[0]);
        if (choice == 1) SwingUtilities.invokeLater(() -> editIntakeProbe(new IntakeProbe.Request(sample.source(),
                sample.origin(), sample.body()), sample.sent()));
        if (choice == 2 && list.getSelectedIndex() >= 0) {
            var section = sections.get(list.getSelectedIndex());
            SwingUtilities.invokeLater(() -> showIntakeProbe(section.sample(), section.report()));
        }
    }

    private IntakeProbe.Report probe(IntakeProbe.Sample sample) {
        var rule = inbox.rule();
        var feeds = inbox.feeds();
        var patterns = inbox.homeworkPatterns();
        long now = System.currentTimeMillis();
        return IntakeProbe.inspect(sample, now, zone,
                section -> probe(section, rule, feeds, patterns, now, inbox.findOriginal(section)));
    }

    private IntakeProbe.Report probe(IntakeProbe.Sample sample, Rule rule, List<String> feeds, HomeworkPatterns.Rules patterns,
                                     long now, List<Long> found) {
        if (!sample.source().chat()) return IntakeProbe.textual(sample, found, rule, feeds, patterns, now, zone);
        if (!found.isEmpty()) return new IntakeProbe.Report(null, found, List.of());
        var chat = Channel.valueOf(sample.source().name());
        var source = chat.source;
        var settings = chatSettings.get(chat);
        var base = rule.forSource(source);
        var stamp = sample.time(now, zone);
        var since = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4);
        var group = sample.origin();
        IntakeProbe.Match result = null;
        for (var route : rule.chatRoutes(source, group)) {
            var checked = IntakeProbe.history(route, source, group, sample.body(), stamp, zone, since, patterns);
            if (checked.included() && checked.candidate().kind() == Kind.HOMEWORK) {
                String course = settings.course(route);
                boolean matched = ChatHistory.groupMatchesCourse(chat, group, course);
                if (route.currentQqCourses()) {
                    var saved = settings.coverage(route, base);
                    var roster = currentCourseRoster(route);
                    matched = saved.plan() != null && saved.plan().matches(route, course, roster) && saved.bindings().values().stream()
                            .anyMatch(name -> ChatGroups.key(name).equals(ChatGroups.key(group)));
                }
                if (!matched) checked = new IntakeProbe.Match(checked.candidate(), group.isEmpty()
                        ? IntakeProbe.Cause.GROUP_REQUIRED : IntakeProbe.Cause.COURSE_GROUP);
            }
            result = IntakeProbe.strongest(result, checked);
            if (result.included()) break;
        }
        if (result == null) {
            var notice = IntakeProbe.recognize(source, group, sample.body(), stamp, zone, patterns, null);
            result = IntakeProbe.noChatRoute(rule, source, group, notice.candidate());
        }
        var notes = new ArrayList<String>();
        if (sample.sent() == null && result.candidate() != null && result.candidate().kind() == Kind.HOMEWORK) {
            notes.add("未填发送日期，无法核对原消息是否在最近四个月。");
        }
        notes.add("这里核对群聊补查的筛选规则。实际收录还取决于客户端是否读到这条消息。");
        return new IntakeProbe.Report(result, List.of(), notes);
    }

    private void editProbeScope(IntakeProbe.Sample sample, IntakeProbe.Match match, String draft, int previous) {
        var before = inbox.ruleSnapshot();
        try {
            var targets = ScopeAdjustment.Target.forSample(sample, match, before);
            var config = model.configuration();
            var body = column(PAPER);
            var selected = new JComboBox<>(targets.stream().map(ScopeAdjustment.Target::choice).toArray(String[]::new));
            if (targets.size() == 1) add(body, wrapped(targets.getFirst().choice(), PAPER), 7);
            else {
                selected.setSelectedIndex(previous >= 0 && previous < targets.size() ? previous : -1);
                add(body, selected, 7);
            }
            var input = area(draft != null ? draft : targets.size() == 1 ? ScopeAdjustment.suggestion(match, targets.getFirst()) : "", 3);
            input.setColumns(37);
            add(body, scroll(input), 5);
            add(body, label(ScopeAdjustment.EXAMPLE, 12, MUTED, false), 3);
            while (ask(ScopeAdjustment.EDIT, body, "预览规则")) {
                int index = selected.getSelectedIndex();
                if (index < 0) { error("这个群有多个范围，请选择要修改的一条。"); continue; }
                String text = input.getText().strip();
                if (text.isEmpty() || text.length() > 500) { error("请输入 1 至 500 字的范围调整要求。"); continue; }
                var target = targets.get(index);
                Runnable retry = () -> editProbeScope(sample, match, text, index);
                InstructionPlan plan;
                try {
                    plan = ScopeAdjustment.local(before, target, text);
                } catch (IllegalArgumentException invalid) {
                    error(invalid.getMessage());
                    continue;
                }
                if (plan != null) confirmPlan(plan, sample);
                else if (config.configured()) startModelDraft(() -> model.adjustScope(config, before, target, text),
                        ready -> confirmPlan(ready, sample), retry);
                else { error(ScopeAdjustment.LOCAL_HELP); continue; }
                return;
            }
        } catch (IllegalArgumentException | IOException unavailable) { error(unavailable.getMessage()); }
    }

    private JPanel addCoverage(JPanel body, String name, String text, String label, Runnable open) {
        var card = settingsCard(name);
        add(card, wrapped(text, SURFACE), 6);
        add(card, button(label, false, event -> {
            SwingUtilities.getWindowAncestor(body).dispose();
            SwingUtilities.invokeLater(open);
        }), 0);
        add(body, card, 8);
        return card;
    }

    private void presentItemQuery(AgendaItemQuery question, AgendaReference.Choices<AgendaItemQuery.Target> targets) {
        chooseItem(targets, AgendaItemQuery.CHOOSE, AgendaItemQuery.Target::caption, target -> showItemAnswer(question, target.ref()));
    }

    private void reviewDuplicates(DuplicateQuestion question, AgendaSelection.Ref scope) {
        try {
            long now = System.currentTimeMillis();
            var selection = question.resolve(scope, inbox.recentlyOpened(), inbox.agendaSelection(), now, inbox::duplicateTarget);
            if (selection.other() != null) {
                var comparison = inbox.duplicatePreview(selection.first(), selection.other(), now);
                if (comparison == null) { error(DuplicateQuestion.STALE); return; }
                if (selection.action() == DuplicateQuestion.Action.MERGE && comparison.canMerge()) confirmDuplicateMerge(comparison);
                else if (selection.action() == DuplicateQuestion.Action.KEEP && !comparison.same() && !comparison.separate()) {
                    if (ask(DuplicateResolution.KEEP, comparison.summary(), DuplicateResolution.KEEP)) keepDuplicatePair(comparison);
                }
                else showDuplicatePair(comparison);
                return;
            }
            var found = inbox.duplicateReview(selection.first(), now);
            if (found == null) { error(DuplicateQuestion.STALE); return; }
            var panel = column(PAPER);
            if (found.matches().isEmpty()) add(panel, wrapped(DuplicateResolution.EMPTY, PAPER), 0);
            for (var match : found.matches()) {
                var target = match.other();
                add(panel, label(agendaItemTitle(target) + DuplicateResolution.caption(target, zone), 13, INK, true), 4);
                add(panel, button("核对", false, event -> {
                    var comparison = inbox.duplicatePreview(match.first().ref(), target.ref(), System.currentTimeMillis());
                    if (comparison == null) { error(DuplicateQuestion.STALE); return; }
                    showDuplicatePair(comparison);
                    var current = inbox.duplicatePreview(match.first().ref(), target.ref(), System.currentTimeMillis());
                    if (current == null || current.same() || current.separate()) {
                        var window = SwingUtilities.getWindowAncestor(panel);
                        if (window != null) window.dispose();
                    }
                }), 4);
            }
            if (found.limited()) add(panel, label(DuplicateResolution.LIMITED, 12, MUTED, false), 8);
            JOptionPane.showMessageDialog(frame, scroll(panel), DuplicateResolution.HEADING, JOptionPane.PLAIN_MESSAGE);
        } catch (IllegalArgumentException unavailable) { error(unavailable.getMessage()); }
    }

    private void showDuplicatePair(DuplicateResolution.Preview comparison) {
        var panel = column(PAPER);
        var first = comparison.match().first();
        var other = comparison.match().other();
        add(panel, wrapped(agendaItemTitle(first) + DuplicateResolution.caption(first, zone)
                + "\n" + agendaItemTitle(other) + DuplicateResolution.caption(other, zone)
                + "\n\n" + comparison.summary(), PAPER), 0);
        if (comparison.same()) {
            add(panel, button("查看事项", false, event -> {
                var window = SwingUtilities.getWindowAncestor(panel);
                if (window != null) window.dispose();
                openAnswerDetails(first.ref(), null);
            }), 5);
        } else {
            add(panel, button(DuplicateResolution.ORIGINAL_FIRST, false, event -> showDuplicateOriginal(panel, first.ref())), 5);
            add(panel, button(DuplicateResolution.ORIGINAL_SECOND, false, event -> showDuplicateOriginal(panel, other.ref())), 4);
        }
        var options = new ArrayList<>(List.of("关闭"));
        if (comparison.canMerge()) options.add(DuplicateResolution.MERGE);
        if (!comparison.same() && !comparison.separate()) options.add(DuplicateResolution.KEEP);
        if (comparison.canMerge() || !comparison.same() && !comparison.separate()) options.add("继续说");
        int choice = JOptionPane.showOptionDialog(frame, panel, DuplicateResolution.HEADING, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options.toArray(), options.getFirst());
        if (choice <= 0) return;
        switch (options.get(choice)) {
            case DuplicateResolution.MERGE -> confirmDuplicateMerge(comparison);
            case DuplicateResolution.KEEP -> keepDuplicatePair(comparison);
            case "继续说" -> replyToDuplicatePair(comparison);
        }
    }

    private void showDuplicateOriginal(Component owner, AgendaSelection.Ref ref) {
        var item = inbox.rememberedItem(ref);
        if (item == null) { error(DuplicateQuestion.STALE); return; }
        var body = column(PAPER);
        var originals = item.evidence().stream().filter(source -> !source.approximate()).toList();
        if (originals.isEmpty()) add(body, label(AgendaItemQuery.PROOF_UNAVAILABLE, 13, MUTED, false), 0);
        else fillOriginals(body, item, null, originals);
        var content = scroll(body);
        content.setPreferredSize(new Dimension(440, 300));
        JOptionPane.showOptionDialog(owner, content, title(item), JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE,
                null, new Object[]{AgendaItemQuery.RETURN_TO_ANSWER}, AgendaItemQuery.RETURN_TO_ANSWER);
    }

    private void replyToDuplicatePair(DuplicateResolution.Preview comparison) {
        var field = new javax.swing.JTextField(27);
        var panel = column(PAPER);
        add(panel, label(DuplicateResolution.REPLY, 12, MUTED, false), 0);
        add(panel, field, 5);
        if (!ask("汇入 · 继续说", panel, "继续")) { showDuplicatePair(comparison); return; }
        var action = DuplicateQuestion.pairReply(field.getText());
        if (action == DuplicateQuestion.Action.MERGE && comparison.canMerge()) confirmDuplicateMerge(comparison);
        else if (action == DuplicateQuestion.Action.KEEP && !comparison.separate()) keepDuplicatePair(comparison);
        else {
            error(comparison.canMerge() ? DuplicateResolution.REPLY : comparison.summary());
            showDuplicatePair(comparison);
        }
    }

    private void keepDuplicatePair(DuplicateResolution.Preview comparison) {
        apply(() -> {
            if (inbox.keepDuplicates(comparison, System.currentTimeMillis())) status.setText(DuplicateResolution.KEPT);
            else error(DuplicateQuestion.STALE);
        });
    }

    private void confirmDuplicateMerge(DuplicateResolution.Preview comparison) {
        var first = comparison.match().first();
        var other = comparison.match().other();
        String kept = agendaItemTitle(comparison.firstAuthority() ? first : other);
        var prompt = wrapped("归并到「" + kept + "」，保留两条的原文及已有入口。"
                + (comparison.choose() ? "\n\n第一条 · " + comparison.first().describe(zone)
                + "\n第二条 · " + comparison.other().describe(zone) : ""), PAPER);
        Object[] options = comparison.choose() ? new Object[]{"返回", DuplicateResolution.KEEP_FIRST, DuplicateResolution.KEEP_SECOND}
                : new Object[]{"返回", DuplicateResolution.MERGE};
        int choice = JOptionPane.showOptionDialog(frame, prompt, DuplicateResolution.MERGE, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        if (choice <= 0) { showDuplicatePair(comparison); return; }
        apply(() -> {
            var result = inbox.mergeDuplicates(comparison, comparison.choose() ? choice : 0, System.currentTimeMillis());
            if (result == null) error(DuplicateQuestion.STALE);
            else {
                if (inbox.agendaSelection() != null) leaveAgenda(first.ref());
                openAnswerDetails(result, null);
                status.setText(DuplicateResolution.MERGED);
            }
        });
    }

    private boolean replyingInIntake() {
        return pageSubmission != null && intakePage.current(pageSubmission) && workspace.is(WorkbenchPages.Page.INTAKE);
    }

    private static void closeDialog(Component content) {
        if (SwingUtilities.getWindowAncestor(content) instanceof JDialog dialog) dialog.dispose();
    }

    private void showSubmissionAnswers(SubmissionQuestion question) {
        if (question == null) { error(SubmissionQuestion.ASK_NAME); return; }
        var body = column(PAPER);
        var matches = inbox.submissionMatches(question, System.currentTimeMillis());
        var visibleAnswers = new LinkedHashMap<JPanel, AgendaSelection.Ref>();
        for (var match : matches) {
            var row = column(PAPER);
            add(body, row, 10);
            if (match.options().size() == 1) {
                var ref = match.options().getFirst().ref();
                visibleAnswers.put(row, ref);
                showSubmissionAnswer(row, ref);
            }
            else {
                add(row, wrapped(match.term() + (match.options().isEmpty() ? "\n" + SubmissionQuestion.MISSING : ""), PAPER), 4);
                if (!match.options().isEmpty()) {
                    add(row, button("选择作业", false, event -> chooseItem(match.choices(), "选择「" + match.term() + "」的作业",
                            item -> (item.course().isEmpty() ? "" : " · " + item.course()) + (item.due() == null ? "" : " · " + date(item.due())),
                            item -> {
                                visibleAnswers.put(row, item.ref());
                                showSubmissionAnswer(row, item.ref());
                            })), 0);
                }
            }
        }
        if (replyingInIntake()) {
            intakePage.answer("查到的提交状态", body, List.of());
            return;
        }
        var pane = scroll(body);
        pane.setPreferredSize(new Dimension(475, Math.min(455, 142 * matches.size())));
        Runnable refresh = () -> visibleAnswers.forEach(this::showSubmissionAnswer);
        itemAnswerUpdates.add(refresh);
        try { JOptionPane.showMessageDialog(frame, pane, SubmissionQuestion.HEADING, JOptionPane.PLAIN_MESSAGE); }
        finally { itemAnswerUpdates.remove(refresh); }
    }

    private void showSubmissionAnswer(JPanel row, AgendaSelection.Ref ref) {
        long now = System.currentTimeMillis();
        var facts = inbox.answer(SubmissionQuestion.ITEM, ref, now);
        row.removeAll();
        if (facts == null) add(row, wrapped(AgendaItemQuery.UNAVAILABLE, PAPER), 0);
        else {
            var check = courseCheckDetail(inbox.rememberedItem(facts.ref()), now);
            var answer = SubmissionQuestion.ITEM.answer(facts, zone, null, check).getFirst().text();
            add(row, wrapped(agendaItemTitle(facts) + "\n" + answer, PAPER), 0);
            var action = courseAnswerAction(facts.ref(), check, now);
            if (action != null) add(row, action, 5);
        }
        row.revalidate();
        row.repaint();
    }

    private void showItemAnswer(AgendaItemQuery question, AgendaSelection.Ref ref) {
        long now = System.currentTimeMillis();
        var facts = inbox.answer(question, ref, now);
        if (facts == null) { error(AgendaItemQuery.UNAVAILABLE); return; }
        try { inbox.rememberDiscussed(facts.ref(), now, question.fields()); }
        catch (IOException unavailable) { status.setText("暂无法保存这次问答的事项。"); }
        boolean asksEntry = question.asks(AgendaItemQuery.Field.ENTRY);
        boolean asksSubmission = question.asks(AgendaItemQuery.Field.SUBMISSION);
        boolean asksCourse = asksEntry || asksSubmission || question.asks(AgendaItemQuery.Field.TIME) || question.asksTimeBasis();
        var item = asksCourse ? inbox.rememberedItem(facts.ref()) : null;
        var entry = asksEntry && item != null ? itemEntry(item) : null;
        var check = asksCourse && (asksSubmission || CourseLinks.assignmentKey(facts.link()) == null)
                ? courseCheckDetail(item, now) : null;
        boolean fromQuery = question.reference() != null && question.reference().query();
        var answers = question.answer(facts, zone, entry, check);
        var message = itemAnswerText(facts, answers);
        var sections = answers.stream().map(AgendaItemQuery.Answer::section).filter(java.util.Objects::nonNull).distinct().toList();
        if (replyingInIntake()) {
            var links = new ArrayList<IntakePage.Shortcut>();
            links.add(new IntakePage.Shortcut("查看详情", () -> {
                if (fromQuery) leaveAgenda(facts.ref());
                openAnswerDetails(facts.ref(), null);
            }));
            for (var section : sections) {
                links.add(new IntakePage.Shortcut("查看" + section.label, () -> {
                    if (fromQuery) leaveAgenda(facts.ref());
                    openAnswerDetails(facts.ref(), section);
                }));
            }
            var supporting = column(PAPER);
            if (asksCourse) fillAnswerActions(supporting, facts.ref(), entry, check, now, fromQuery);
            if (question.asksTimeBasis()) fillTimeProofActions(supporting, question, facts, answers);
            intakePage.answer(message, supporting, links);
            return;
        }
        var actions = new ArrayList<>(List.of("继续问", "查看详情", "关闭"));
        sections.forEach(section -> actions.add("查看" + section.label));
        var text = wrapped(message, PAPER);
        javax.swing.JComponent content = text;
        if (!sections.isEmpty() || question.asksTimeBasis()) {
            text.setColumns(42);
            text.setRows(Math.min(16, message.split("\\R").length + 2));
            content = scroll(text);
        }
        JPanel answerActions = asksCourse ? column(PAPER) : null;
        JPanel proofActions = question.asksTimeBasis() ? column(PAPER) : null;
        if (answerActions != null || proofActions != null) {
            var body = column(PAPER);
            add(body, content, 0);
            if (proofActions != null) {
                add(body, proofActions, 3);
                fillTimeProofActions(proofActions, question, facts, answers);
            }
            if (answerActions != null) {
                add(body, answerActions, 3);
                fillAnswerActions(answerActions, facts.ref(), entry, check, now, fromQuery);
            }
            content = body;
        }
        Runnable refresh = () -> {
            long currentTime = System.currentTimeMillis();
            var current = inbox.answer(question, facts.ref(), currentTime);
            if (answerActions != null) answerActions.removeAll();
            if (proofActions != null) proofActions.removeAll();
            if (current == null) text.setText(AgendaItemQuery.UNAVAILABLE);
            else {
                var currentItem = asksCourse ? inbox.rememberedItem(current.ref()) : null;
                var latest = asksCourse && (asksSubmission || CourseLinks.assignmentKey(current.link()) == null)
                        ? courseCheckDetail(currentItem, currentTime) : null;
                var currentEntry = asksEntry && currentItem != null ? itemEntry(currentItem) : null;
                var currentAnswers = question.answer(current, zone, currentEntry, latest);
                String refreshed = itemAnswerText(current, currentAnswers);
                if (!text.getText().equals(refreshed)) text.setText(refreshed);
                if (proofActions != null) fillTimeProofActions(proofActions, question, current, currentAnswers);
                if (answerActions != null) fillAnswerActions(answerActions, current.ref(), currentEntry, latest, currentTime, fromQuery);
            }
            if (answerActions != null) { answerActions.revalidate(); answerActions.repaint(); }
            if (proofActions != null) { proofActions.revalidate(); proofActions.repaint(); }
        };
        if (answerActions != null || proofActions != null) itemAnswerUpdates.add(refresh);
        if (check != null && check.pendingLink() && check.noticeCheck() == null && check.action() == CourseChecks.Action.REVIEW) {
            SwingUtilities.invokeLater(() -> {
                if (!text.isShowing()) return;
                var target = pendingCourseTarget(inbox.rememberedItem(facts.ref()), System.currentTimeMillis());
                if (target != null && courseSync.canResume(Provider.valueOf(target.provider().name()))) requestNoticeReview(target, false);
            });
        }
        int selection;
        try {
            selection = JOptionPane.showOptionDialog(frame, content, AgendaItemQuery.HEADING,
                    JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, actions.toArray(String[]::new), actions.getFirst());
        } finally { itemAnswerUpdates.remove(refresh); }
        if (selection == 0) {
            SwingUtilities.invokeLater(() -> composeDraft(null, facts.ref(), ""));
        } else if (selection == 1 || selection >= 3) {
            if (fromQuery) leaveAgenda(facts.ref());
            openAnswerDetails(facts.ref(), selection == 1 ? null : sections.get(selection - 3));
        }
    }

    private void fillAnswerActions(JPanel pane, AgendaSelection.Ref ref, ItemActions.Entry entry, CourseChecks.Detail check,
                                   long now, boolean fromQuery) {
        var action = courseAnswerAction(ref, check, now);
        if (action != null) add(pane, action, 0);
        if (entry != null) add(pane, button(entry.label(), false, event -> {
            closeDialog(pane);
            openItemEntry(ref, entry, fromQuery);
        }), 6);
    }

    private void fillTimeProofActions(JPanel pane, AgendaItemQuery question, AgendaItemQuery.Facts facts,
                                      List<AgendaItemQuery.Answer> answers) {
        for (var answer : answers) {
            var action = answer.evidence();
            if (action != null) add(pane, button(action.label(), false,
                    event -> showTimeEvidence(pane, question, facts, action)), 4);
        }
    }

    private void showTimeEvidence(Component owner, AgendaItemQuery question, AgendaItemQuery.Facts shown,
                                  AgendaItemQuery.EvidenceAction action) {
        var current = inbox.answer(question, shown.ref(), System.currentTimeMillis());
        if (current == null || !java.util.Objects.equals(current.basis(), shown.basis())) {
            JOptionPane.showMessageDialog(owner, AgendaItemQuery.PROOF_UPDATED);
            return;
        }
        var item = inbox.rememberedItem(current.ref());
        var body = column(PAPER);
        if (item != null && action.proof().kind() == DeadlineBasis.Kind.COURSE_DETAIL && item.workDetail() != null) {
            var work = item.workDetail();
            var verified = current.basis().date();
            if (verified != null && work.deadline() != null && work.deadline().equals(verified.exactTime())) {
                add(body, label("作业详情截止  " + date(work.deadline()), 14, INK, false), 0);
            }
            if (!work.overview().isBlank()) add(body, wrapped(work.overview(), PAPER), body.getComponentCount() == 0 ? 0 : 10);
        } else if (item != null && action.proof().evidenceKey() != null) {
            item.evidence().stream().filter(source -> !source.approximate() && source.key().equals(action.proof().evidenceKey()))
                    .findFirst().ifPresent(source -> fillOriginals(body, item, null, List.of(source)));
        }
        if (body.getComponentCount() == 0) add(body, label(AgendaItemQuery.PROOF_UNAVAILABLE, 13, MUTED, false), 0);
        var pane = scroll(body);
        pane.setPreferredSize(new Dimension(430, 280));
        Object[] options = {AgendaItemQuery.RETURN_TO_ANSWER};
        JOptionPane.showOptionDialog(owner, pane, action.label(), JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
    }

    private String itemAnswerText(AgendaItemQuery.Facts facts, List<AgendaItemQuery.Answer> answers) {
        return agendaItemTitle(facts) + (answers.isEmpty() ? "" : "\n\n" + answers.stream().map(AgendaItemQuery.Answer::text)
                .collect(java.util.stream.Collectors.joining("\n\n")));
    }

    private JButton courseAnswerAction(AgendaSelection.Ref ref, CourseChecks.Detail check, long now) {
        if (check == null || check.action() == null
                || !check.pendingLink() && !courseReviewable(inbox.rememberedItem(ref), check.provider(), now)) return null;
        return button(check.actionLabel(), false, event -> checkCourseAnswer(ref));
    }

    private boolean courseReviewable(Item item, CourseLinks.Provider provider, long now) {
        return item != null && CourseReview.target(provider, item.link(), item.updated(), item.due(), CourseReview.cutoff(now, zone)) != null;
    }

    private void checkCourseAnswer(AgendaSelection.Ref ref) {
        long now = System.currentTimeMillis();
        var item = inbox.rememberedItem(ref);
        var check = courseCheckDetail(item, now);
        if (check == null || check.action() == null || !check.pendingLink() && !courseReviewable(item, check.provider(), now)) return;
        var provider = Provider.valueOf(check.provider().name());
        if (check.pendingLink()) {
            var target = pendingCourseTarget(item, now);
            if (target != null) requestNoticeReview(target, !courseSync.canResume(provider));
            return;
        }
        if (!tracksCourseAssignments(provider)) return;
        if (check.action() == CourseChecks.Action.REVIEW && courseSync.canResume(provider) && returnReviewClass(item, provider, now) != null) {
            apply(() -> {
                pendingCourseReceipts.add(ref, CourseLinks.assignmentKey(item.link()), now, false);
                refreshCourses(false);
            });
            return;
        }
        launchChaoxing(provider, check.action() == CourseChecks.Action.REVIEW && courseRun == null);
    }

    private CourseChecks.Detail courseCheckDetail(Item item, long now) {
        if (item == null || item.sample() || item.kind() != Kind.HOMEWORK) return null;
        boolean pendingLink = CourseLinks.assignmentKey(item.link()) == null;
        if (pendingLink) return noticeCheckDetail(item, now);
        var provider = Provider.forAssignment(item.link());
        if (provider == null || !provider.core().active()) return null;
        var saved = courseSync.snapshot(provider);
        CourseChecks.Condition condition;
        if (!inbox.rule().courseHomework(provider.core()) && !courseReviewable(item, provider.core(), now)) {
            condition = CourseChecks.Condition.OUTSIDE;
        } else if (courseRun != null && courseRun.notice == null && courseRun.provider == provider && !courseRun.finished && !courseRun.cancelled
                || returnReview != null && returnReview.provider == provider && !returnReview.cancelled
                && CourseLinks.assignmentMatch(returnReview.request.key(), CourseLinks.assignmentKey(item.link())) != 0) {
            condition = CourseChecks.Condition.CHECKING;
        } else if (saved == null) condition = CourseChecks.Condition.CONNECT;
        else if (saved.problem() == ChaoxingConnect.State.LOGIN) condition = CourseChecks.Condition.LOGIN;
        else if (!courseSync.rememberLogin()) condition = CourseChecks.Condition.PAUSED;
        else if (saved.problem() != null || saved.report() != null && saved.report().partial()) condition = CourseChecks.Condition.UNAVAILABLE;
        else condition = CourseChecks.Condition.WAITING;
        return CourseChecks.detail(inbox.directory(), provider.core(), item.link(), now, zone, condition);
    }

    private CourseChecks.Detail noticeCheckDetail(Item item, long now) {
        var target = pendingCourseTarget(item, now);
        if (target == null) return null;
        var provider = Provider.valueOf(target.provider().name());
        var saved = courseSync.snapshot(provider);
        var check = courseNoticeChecks.get(inbox.courseNoticeKey(item, target, courseScope(provider)), now);
        CourseChecks.Condition condition;
        if (courseRun != null && courseRun.notice != null && target.equals(courseRun.notice.target())
                && !courseRun.finished && !courseRun.cancelled) condition = CourseChecks.Condition.CHECKING;
        else if (saved == null) condition = CourseChecks.Condition.CONNECT;
        else if (saved.problem() == ChaoxingConnect.State.LOGIN) condition = CourseChecks.Condition.LOGIN;
        else if (!courseSync.rememberLogin()) condition = CourseChecks.Condition.PAUSED;
        else condition = CourseChecks.Condition.WAITING;
        return new CourseChecks.Detail(target.provider(), null, condition, true, check);
    }

    private CourseBackfill.Target pendingCourseTarget(Item item, long now) {
        if (item == null || item.updated() < CourseReview.cutoff(now, zone)) return null;
        var roster = CourseRoster.read(inbox.directory(), now);
        var target = inbox.courseBackfillTarget(item.id(), verifiedCourseGroups(roster), now);
        if (target == null || !target.provider().active() || !CourseReview.exactClass(target.course())) return null;
        var provider = Provider.valueOf(target.provider().name());
        return inbox.rule().courseHomework(target.provider()) || CourseReview.includes(reviewCourses(provider), target.course())
                ? target : null;
    }

    private void openAnswerDetails(AgendaSelection.Ref ref, WorkBrief.Section section) {
        var item = inbox.rememberedItem(ref);
        if (item == null) { error(AgendaItemQuery.UNAVAILABLE); return; }
        dayFilter = null;
        channel = null;
        beforeSearch = null;
        search.reset();
        openDetails(item.id());
        if (section == null) return;
        SwingUtilities.invokeLater(() -> {
            var heading = workSections.get(section);
            var viewport = SwingUtilities.getAncestorOfClass(JScrollPane.class, details);
            if (selected == item.id() && heading != null && viewport instanceof JScrollPane pane) {
                int top = SwingUtilities.convertPoint(heading, 0, 0, details).y;
                pane.getVerticalScrollBar().setValue(top);
            }
        });
    }

    private void presentDeadline(AgendaReference.Choices<DeadlineEdit.Target> targets, DeadlineEdit edit) {
        chooseItem(targets, DeadlineFollowUp.CHOOSE, target -> " · " + DeadlineEdit.display(target.current(), zone),
                target -> confirmDeadline(target, edit));
    }

    private void presentItemAction(AgendaReference.Choices<AgendaReference.Item> targets, AgendaAction edit) {
        var eligible = targets.matching(item -> AgendaItemAction.applies(edit, item));
        if (eligible.choices().isEmpty()) { error(AgendaItemAction.NO_CHANGE); return; }
        chooseItem(eligible, AgendaItemAction.CHOOSE, target -> {
            if (target instanceof AgendaReminder.Target reminder) return " · " + date(reminder.due());
            var state = (AgendaStatus.Target) target;
            return (state.done() ? " · 已处理" : " · 待办") + (state.due() == null ? "" : " · " + date(state.due()));
        }, target -> {
            if (edit instanceof AgendaReminder reminder && target instanceof AgendaReminder.Target item) previewReminder(reminder, List.of(item));
            else if (edit instanceof AgendaStatus state && target instanceof AgendaStatus.Target item) previewStatus(state, List.of(item));
        });
    }

    private <T extends AgendaReference.Item> void chooseItem(AgendaReference.Choices<T> targets, String heading,
            java.util.function.Function<T, String> caption, java.util.function.Consumer<T> selected) {
        if (!targets.choose()) {
            selected.accept(targets.choices().getFirst().target());
            return;
        }
        var options = targets.choices().stream().map(choice -> new AgendaChoiceView.Option(
                choice.position() + ". " + agendaItemTitle(choice.target()),
                caption.apply(choice.target()).replaceFirst("^\\s*·\\s*", "").strip())).toList();
        int index = AgendaChoiceView.choose(settingsOwner(), heading, options);
        if (index >= 0) selected.accept(targets.choices().get(index).target());
    }

    private String agendaItemTitle(AgendaReference.Item target) {
        var item = inbox.item(target.ref().id());
        return item == null || !item.title().equals(target.title()) ? target.title() : title(item);
    }

    private void confirmDeadline(DeadlineEdit.Target target, DeadlineEdit edit) {
        var preview = SettingsView.status(target.preview(agendaItemTitle(target), edit, zone));
        preview.setFont(font(BODY_SIZE, false));
        preview.setForeground(INK);
        if (SettingsView.dialog(frame, "确认校正截止时间", preview, 1, "取消", "应用") != 1) return;
        try {
            if (!inbox.applyDeadline(target, edit)) { error(AgendaSelection.STALE); return; }
            long id = target.ref().id();
            dates.remove(id);
            if (dayFilter != null && !point(inbox.item(id)).day().equals(dayFilter)) dayFilter = null;
            channel = null;
            beforeSearch = null;
            search.reset();
            openDetails(id);
            status.setText(edit.date() == null ? "已恢复来源时间" : "已校正截止时间");
        } catch (IOException problem) {
            error("无法在本机保存截止时间。");
        }
    }

    private DesktopInbox.Item discussedItem(AgendaSelection.Opened reference) {
        return reference == null || !reference.recent(System.currentTimeMillis()) ? null : inbox.rememberedItem(reference.ref());
    }

    private void instructionMemory(Runnable cleared) {
        var memory = inbox.ruleSnapshot().memory();
        var previous = inbox.recentAgenda();
        var opened = inbox.openedItem(System.currentTimeMillis());
        var discussed = discussedItem(inbox.recentlyDiscussed());
        String summary = memory.summary(previous, opened == null ? "" : title(opened),
                discussed == null ? "" : inbox.discussion().summary(title(discussed)));
        var text = SettingsView.status(summary);
        text.setFont(font(BODY_SIZE, false));
        text.setForeground(INK);
        var choices = new ArrayList<String>();
        choices.add("完成");
        if (!memory.savedQueries().isEmpty()) choices.add(SavedAgendaQuery.LIST);
        if (!memory.notes().isEmpty()) choices.add("忘记一条");
        if (!memory.isEmpty() || previous != null || inbox.recentlyOpened() != null || inbox.recentlyDiscussed() != null) choices.add("清除记忆");
        int choice = SettingsView.dialog(frame, "汇入 · 记忆", text, 0, choices.toArray(String[]::new));
        if (choice < 0) return;
        if (choices.get(choice).equals(SavedAgendaQuery.LIST)) showSavedQueries();
        else if (choices.get(choice).equals("忘记一条")) {
            var notes = new JList<>(memory.notes().toArray(String[]::new));
            var renderer = new javax.swing.DefaultListCellRenderer();
            renderer.putClientProperty("html.disable", true);
            notes.setCellRenderer(renderer);
            notes.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            var picker = scroll(notes);
            picker.setPreferredSize(new Dimension(480, Math.min(168, 35 * memory.notes().size())));
            if (SettingsView.dialog(frame, "选择要忘记的长期记忆", picker, 1, forget -> {
                forget.setEnabled(false);
                notes.addListSelectionListener(event -> forget.setEnabled(notes.getSelectedIndex() >= 0));
            }, "取消", "忘记") == 1 && notes.getSelectedValue() != null) {
                var change = new InstructionMemory.NoteEdit(true, notes.getSelectedValue());
                try { apply(() -> status.setText(inbox.editInstructionMemory(change))); }
                catch (IllegalArgumentException missing) { error(missing.getMessage()); }
            }
        } else if (choices.get(choice).equals("清除记忆") && SettingsView.dialog(frame, "清除记忆",
                SettingsView.status(InstructionMemory.CLEAR_PROMPT), 0, "取消", "清除记忆") == 1) {
            apply(() -> {
                inbox.clearInstructionMemory();
                renderQueryReturn();
                cleared.run();
            });
        }
    }

    private void saveAgendaQuery(java.awt.Component owner, AgendaQuery query, String initial) {
        var body = column(PAPER);
        var input = new JTextField(initial, 24);
        var shareable = AppAgenda.shareable(query, applicationNotices.knownNames());
        var share = new javax.swing.JCheckBox(SavedAgendaQuery.SHARE_APPLICATION_QUERY);
        share.setOpaque(false);
        add(body, wrapped(query.summary(), PAPER), 6);
        add(body, label(SavedAgendaQuery.NAME_HINT, 12, MUTED, false), 4);
        add(body, input, 0);
        if (shareable != null && !shareable.equals(query)) add(body, share, 7);
        while (JOptionPane.showOptionDialog(owner, body, SavedAgendaQuery.SAVE, JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{"保存", "取消"}, "保存") == 0) {
            try {
                var entry = new SavedAgendaQuery(input.getText(), share.isSelected() ? shareable : query);
                var previous = inbox.ruleSnapshot().memory().savedQuery(entry.name());
                if (previous != null && !previous.equals(entry) && JOptionPane.showOptionDialog(owner,
                        wrapped(entry.replacement(previous), PAPER), SavedAgendaQuery.REPLACE, JOptionPane.OK_CANCEL_OPTION,
                        JOptionPane.PLAIN_MESSAGE, null, new String[]{"替换", "取消"}, "取消") != 0) return;
                editAgendaQuery(previous, entry);
                return;
            } catch (IllegalArgumentException invalid) { error(invalid.getMessage()); }
        }
    }

    private void showSavedQueries() {
        var choices = inbox.ruleSnapshot().memory().savedQueries();
        if (choices.isEmpty()) { error(SavedAgendaQuery.MISSING); return; }
        var list = new JList<>(choices.stream().map(entry -> entry.name() + " · " + entry.query().summary()).toArray(String[]::new));
        var renderer = new javax.swing.DefaultListCellRenderer();
        renderer.putClientProperty("html.disable", true);
        list.setCellRenderer(renderer);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setSelectedIndex(0);
        var body = scroll(list);
        body.setPreferredSize(new Dimension(510, Math.min(255, Math.max(70, choices.size() * 28))));
        int action = JOptionPane.showOptionDialog(frame, body, SavedAgendaQuery.LIST, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{"打开查询", "移除", "关闭"}, "打开查询");
        int index = list.getSelectedIndex();
        if (index < 0 || action < 0 || action > 1) return;
        var selected = choices.get(index);
        if (action == 0) {
            var snapshot = inbox.ruleSnapshot();
            var latest = snapshot.memory().savedQuery(selected.name());
            if (latest == null) error(SavedAgendaQuery.STALE);
            else showAgenda(InstructionPlan.queryOnly(snapshot, latest.query(), latest.name()));
        } else if (ask(SavedAgendaQuery.REMOVE, wrapped(selected.caption(), PAPER), "移除")) {
            editAgendaQuery(selected, null);
        }
    }

    private void previewSavedQuery(SavedAgendaQuery previous, SavedAgendaQuery updated) {
        if (previous.equals(updated)) {
            status.setText(SavedQueryEdit.UNCHANGED);
            return;
        }
        var description = wrapped(updated.replacement(previous), PAPER);
        description.setColumns(48);
        if (ask(SavedQueryEdit.PREVIEW, description, SavedQueryEdit.APPLY)) editAgendaQuery(previous, updated);
    }

    private void editAgendaQuery(SavedAgendaQuery previous, SavedAgendaQuery updated) {
        try {
            apply(() -> {
                inbox.editSavedQuery(previous, updated);
                status.setText(updated == null ? SavedAgendaQuery.REMOVED : SavedAgendaQuery.SAVED);
            });
        } catch (IllegalArgumentException stale) { error(stale.getMessage()); }
    }

    private <T> void startModelDraft(java.util.concurrent.Callable<T> read,
                                     java.util.function.Consumer<T> show, Runnable onFailure) {
        var submitted = pageSubmission;
        boolean adopted = actions.running("intake:send");
        if (!adopted && !actions.begin("intake:send")) {
            if (submitted != null) intakePage.feedback("上一条要求仍在处理中。", false);
            return;
        }
        intakeGuardAdopted = true;
        if (submitted != null) intakePage.busy(true);
        modelBusy = true;
        status.setText("正在理解要求…");
        var worker = new SwingWorker<T, Void>() {
            @Override protected T doInBackground() throws Exception {
                return read.call();
            }

            @Override protected void done() {
                try {
                    if (isCancelled()) {
                        if (submitted != null) intakePage.busy(false);
                        modelBusy = false;
                        return;
                    }
                    modelBusy = false;
                    if (submitted != null) {
                        if (intakeWorker == this) intakeWorker = null;
                        intakePage.busy(false);
                        if (status.getText().equals("正在理解要求…")) status.setText("");
                    }
                    if (!frame.isDisplayable()) return;
                    if (submitted == null) present();
                    else intakePage.deliver(submitted, this::present);
                } finally {
                    actions.end("intake:send");
                }
            }

            private void present() {
                var previous = pageSubmission;
                pageSubmission = submitted;
                try {
                    status.setText("");
                    show.accept(get());
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException invalid) {
                    status.setText("无法完成这条要求，可以尝试本地处理。");
                    Throwable cause = invalid.getCause();
                    if (submitted != null) {
                        boolean connection = cause instanceof ModelConnection.Failure;
                        intakePage.feedback(connection || cause instanceof IllegalArgumentException ? cause.getMessage()
                                : "无法验证模型结果。可调整表述或使用本地处理。", connection);
                    } else if (cause instanceof ModelConnection.Failure failure) {
                        int choice = JOptionPane.showOptionDialog(frame, failure.getMessage(), "模型连接", JOptionPane.DEFAULT_OPTION,
                                JOptionPane.WARNING_MESSAGE, null, new String[]{"返回草稿", "配置模型", "关闭"}, "返回草稿");
                        if (choice == 1) configureModel();
                        if (choice == 0 || choice == 1) SwingUtilities.invokeLater(onFailure);
                    } else {
                        error(cause instanceof IllegalArgumentException ? cause.getMessage() : "无法验证模型结果。可调整表述或使用本地处理。");
                        SwingUtilities.invokeLater(onFailure);
                    }
                } finally {
                    pageSubmission = previous;
                }
            }
        };
        if (submitted != null) intakeWorker = worker;
        worker.execute();
    }

    private void presentPlan(InstructionPlan plan) {
        if (plan.action() instanceof UcasLecturePortal.Request request && pageSubmission != null) {
            checkCampusLectures(pageSubmission, request, false);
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
        var preview = wrapped(proposal.preview(), PAPER);
        preview.setColumns(38);
        var options = dismiss == null ? new String[]{"保存", "取消"} : new String[]{"保存", AgendaHabits.DISMISS, "取消"};
        int choice = JOptionPane.showOptionDialog(frame, preview, InstructionMemory.PREVIEW, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        if (dismiss != null && choice == 1) dismiss.run();
        if (choice == 0) apply(() -> {
            if (inbox.applyPlan(plan, null)) {
                status.setText(InstructionMemory.CHANGED);
                saved.run();
            }
            else error(InstructionMemory.STALE);
        });
    }

    private void suggestAgendaDefault(AgendaHabits.Candidate habit, JButton entry) {
        var today = LocalDate.now(zone);
        var plan = inbox.agendaDefaultPreview(habit, today);
        Runnable hide = () -> entry.setVisible(false);
        if (plan == null) { hide.run(); return; }
        presentMemory(plan, () -> apply(() -> {
            inbox.dismissAgendaDefault(habit, today);
            hide.run();
        }), hide);
    }

    private void returnToAgenda() {
        var query = inbox.recentAgenda();
        var previous = inbox.agendaSelection();
        if (query == null || previous == null) { error(AgendaSelection.NO_RETURN); return; }
        var template = previous.template() == null ? query : previous.template();
        showAgenda(InstructionPlan.queryOnly(inbox.ruleSnapshot(), template, AgendaSelection.RETURN), query, previous);
    }

    private void showAgenda(InstructionPlan plan) { showAgenda(plan, plan.query(), null); }

    private void showAgenda(InstructionPlan plan, AgendaQuery query, AgendaSelection prior) {
        dates.clear();
        displays.clear();
        long now = System.currentTimeMillis();
        var today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        var roster = CourseRoster.read(inbox.directory(), now);
        var indexed = new LinkedHashMap<Long, Timeline.Point>();
        var refs = new LinkedHashMap<Long, AgendaSelection.Ref>();
        var facts = new ArrayList<AgendaQuery.Fact>();
        var names = query.usesApplicationTargets() ? applicationNotices.knownNames() : Map.<String, String>of();
        var resolution = AppAgenda.resolve(query, names, applicationNotices.queryLinks());
        var active = resolution.query();
        boolean scoped = active.usesTargets();
        boolean changes = active.usesActivity();
        for (Item item : inbox.items()) {
            var point = point(item);
            indexed.put(item.id(), point);
            if (!item.evidence().isEmpty()) refs.put(item.id(), new AgendaSelection.Ref(item.id(), item.evidence().getFirst().key()));
            else {
                var ref = inbox.itemRef(item.id());
                if (ref != null) refs.put(item.id(), ref);
            }
            facts.add(agendaFact(item, point, roster, scoped, names.keySet(), changes ? inbox.activity(item.id()) : List.of()));
        }
        var results = active.results(facts, now, zone);
        for (var match : results) refs.computeIfPresent(match.fact().id(), (id, ref) -> ref.withActivity(match.activityKey()));
        var template = plan.query();
        var selection = new AgendaSelection(results.stream().map(match -> refs.get(match.fact().id())).filter(java.util.Objects::nonNull).toList(), template);
        var habit = results.isEmpty() || prior != null ? null : AgendaHabits.candidate(plan);
        boolean suggest = false;
        try { suggest = inbox.rememberAgenda(query.anchor(today), selection, habit, today); }
        catch (IOException unavailable) { status.setText("无法保存最近查询。"); }
        renderQueryReturn();
        var body = column(PAPER);
        String summary = (prior != null && template.anchor(today).equals(query) ? template : query).summary() + " · " + results.size() + " 项";
        boolean inline = replyingInIntake();
        if (!inline && query.alternatives().isEmpty()) add(body, label(summary, 13, INK, false), 8);
        else if (!inline) {
            var description = wrapped(summary, PAPER);
            description.setColumns(48);
            add(body, description, 8);
        }
        String sourceNote = resolution.note();
        if (!sourceNote.isEmpty()) add(body, wrapped(sourceNote, PAPER), 8);
        if (!resolution.intents().isEmpty()) add(body, button(AppAgenda.LINK_APPLICATION, false, event -> {
            var owner = SwingUtilities.getWindowAncestor((java.awt.Component) event.getSource());
            linkAgendaApplication(owner, resolution.intents(), () -> showAgenda(plan, query, prior));
        }), 6);
        JList<String> matches = new JList<>(results.stream().map(match -> {
            var item = match.fact();
            String caption = match.caption(indexed.get(item.id()), today, zone);
            return item.displayTitle() + (caption.isEmpty() ? "" : "   ·   " + caption);
        }).toArray(String[]::new));
        var renderer = new javax.swing.DefaultListCellRenderer();
        renderer.putClientProperty("html.disable", true);
        matches.setCellRenderer(renderer);
        matches.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int start = prior == null ? 0 : prior.returnIndex(results.stream().map(match -> match.fact().id()).toList(), ref -> {
            var item = inbox.rememberedItem(ref);
            return item == null ? -1 : item.id();
        }, now);
        if (!results.isEmpty()) matches.setSelectedIndex(start);
        matches.setVisibleRowCount(Math.min(12, results.size()));
        if (results.isEmpty()) add(body, label(active.emptyText(facts), 13, MUTED, false), 0);
        else {
            add(body, scroll(matches), 0);
            var entries = new LinkedHashMap<Long, ItemActions.Entry>();
            for (var match : results) {
                long id = match.fact().id();
                var item = inbox.item(id);
                if (item != null && refs.containsKey(id)) {
                    var entry = itemEntry(item);
                    if (entry != null) entries.put(id, entry);
                }
            }
            addListedEntry(body, matches, index -> refs.get(results.get(index).fact().id()), index -> entries.get(results.get(index).fact().id()), true);
            matches.ensureIndexIsVisible(start);
        }
        var save = button(SavedAgendaQuery.SAVE, false, event ->
                saveAgendaQuery(SwingUtilities.getWindowAncestor((java.awt.Component) event.getSource()), template, ""));
        if (suggest) {
            var actions = row(PAPER, FlowLayout.LEFT);
            actions.add(save);
            actions.add(button(AgendaHabits.SAVE, false, event -> suggestAgendaDefault(habit, (JButton) event.getSource())));
            add(body, actions, 8);
        } else add(body, save, 8);
        if (inline) {
            var links = new ArrayList<IntakePage.Shortcut>();
            if (!results.isEmpty()) links.add(new IntakePage.Shortcut("查看详情", () -> {
                int index = matches.getSelectedIndex();
                if (index < 0) return;
                var ref = refs.get(results.get(index).fact().id());
                if (ref == null) error(AgendaItemQuery.UNAVAILABLE);
                else {
                    leaveAgenda(ref);
                    openAnswerDetails(ref, null);
                }
            }));
            if (plan.hasRuleChanges()) {
                var expected = pageSubmission;
                links.add(new IntakePage.Shortcut("预览规则", () -> {
                    if (!intakePage.current(expected)) return;
                    var previous = pageSubmission;
                    pageSubmission = expected;
                    try { confirmPlan(plan); }
                    finally { pageSubmission = previous; }
                }));
            }
            intakePage.answer(summary, body, links);
            return;
        }
        var buttons = new ArrayList<String>();
        if (!results.isEmpty()) buttons.add("查看详情");
        if (plan.hasRuleChanges()) buttons.add("预览规则");
        buttons.add("继续问");
        buttons.add("关闭");
        int action = JOptionPane.showOptionDialog(frame, body, "事项查询", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, buttons.toArray(), buttons.getFirst());
        if (action < 0) return;
        if (buttons.get(action).equals("继续问")) SwingUtilities.invokeLater(this::draft);
        if (buttons.get(action).equals("预览规则")) confirmPlan(plan);
        if (buttons.get(action).equals("查看详情") && matches.getSelectedIndex() >= 0) {
            var ref = refs.get(results.get(matches.getSelectedIndex()).fact().id());
            if (ref == null) error(AgendaItemQuery.UNAVAILABLE);
            else {
                leaveAgenda(ref);
                openAnswerDetails(ref, null);
            }
        }
    }

    private void linkAgendaApplication(java.awt.Window owner, List<AgendaSource> intents, Runnable refresh) {
        AgendaSource source = intents.getFirst();
        if (intents.size() > 1) {
            var labels = intents.stream().map(AgendaSource::label).toList();
            var chosen = JOptionPane.showInputDialog(owner, "选择清单里要对应的来源。", AppAgenda.LINK_APPLICATION,
                    JOptionPane.PLAIN_MESSAGE, null, labels.toArray(), labels.getFirst());
            if (chosen == null) return;
            source = intents.get(labels.indexOf(chosen));
        }
        var choices = AppAgenda.linkChoices(applicationNotices.knownNames(), applicationNotices.bindings().keySet());
        var labels = new ArrayList<String>();
        labels.add(AppAgenda.AUTOMATIC_MATCH);
        choices.forEach(app -> labels.add(app.caption()));
        var selected = new javax.swing.JComboBox<>(labels.toArray(String[]::new));
        var previous = applicationNotices.queryLinks().get(source.key());
        if (previous != null) {
            selected.setSelectedIndex(-1);
            for (int i = 0; i < choices.size(); i++) if (choices.get(i).identity().equals(previous)) selected.setSelectedIndex(i + 1);
        }
        var content = column(PAPER);
        add(content, label("查询来源 · " + source.label(), 13, INK, false), 8);
        add(content, selected, 0);
        int action = JOptionPane.showOptionDialog(owner, content, AppAgenda.LINK_APPLICATION, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{"保存", "去汇入应用", "取消"}, "保存");
        if (action == 1) {
            owner.dispose();
            String draft = "汇入「" + source.label() + "」的";
            SwingUtilities.invokeLater(() -> composeDraft(null, null, draft));
        } else if (action == 0) {
            int index = selected.getSelectedIndex();
            if (index < 0) { error("请选择本机应用。"); return; }
            try {
                applicationNotices.linkQuerySource(source, index == 0 ? "" : choices.get(index - 1).identity());
                owner.dispose();
                SwingUtilities.invokeLater(refresh);
            } catch (IOException | IllegalArgumentException failure) { error("无法保存本机应用对应关系。请重新核对来源。"); }
        }
    }

    private AgendaQuery.Fact agendaFact(Item item, Timeline.Point point, CourseRoster roster, boolean scoped,
                                        Set<String> apps, List<AgendaActivity> changes) {
        var origins = item.evidence().stream().filter(source -> !source.approximate())
                .map(source -> new AgendaQuery.Origin(ItemRules.Source.valueOf(source.channel().name()), source.origin(), source.time(),
                        scoped ? inbox.agendaReceipts(source, apps) : Map.of(),
                        source.channel() == Channel.APP ? source.body() : "")).toList();
        return new AgendaQuery.Fact(item.id(), inbox.itemFacts(item, roster, point.deadline() ? point.day() : null),
                title(item), origins, item.general().allDay() == null ? exactDate(item) : null,
                item.completedAt(), item.done(), item.submitted(),
                item.general().status() == GeneralItems.Status.CANCELLED, item.sample(),
                item.general().status() == GeneralItems.Status.SOURCE_MISSING, changes, inbox.syncedReceipts(item.id()));
    }

    private void showAgendaReminder(AgendaReminder edit) {
        var selection = inbox.agendaSelection();
        if (selection == null) { error(AgendaSelection.MISSING); return; }
        long now = System.currentTimeMillis();
        var targets = selection.targets(ref -> inbox.reminderTarget(ref, now)).stream().filter(edit::applies).toList();
        if (targets.isEmpty()) { error("上次查到的事项中没有需要修改且截止时间明确的待办。"); return; }
        previewReminder(edit, targets);
    }

    private void previewReminder(AgendaReminder edit, List<AgendaReminder.Target> targets) {
        var rows = targets.stream().map(target -> agendaItemTitle(target)
                + (target.kind() == Kind.SCHEDULE ? " · 开始 " : " · 截止 ") + date(target.due())).toList();
        if (!previewAgendaAction("设置事项提醒", edit.description(), rows, "应用提醒")) return;
        apply(() -> {
            if (!inbox.applyReminder(targets, edit)) { error(AgendaSelection.STALE); return; }
            render(selected);
            status.setText("已更新 " + targets.size() + " 项提醒");
        });
    }

    private void showAgendaStatus(AgendaStatus edit) {
        var selection = inbox.agendaSelection();
        if (selection == null) { error(AgendaSelection.MISSING); return; }
        var targets = selection.targets(inbox::statusTarget).stream().filter(edit::applies).toList();
        if (targets.isEmpty()) { error("上次查询的结果中没有可「" + edit.description() + "」的事项。"); return; }
        previewStatus(edit, targets);
    }

    private void previewStatus(AgendaStatus edit, List<AgendaStatus.Target> targets) {
        var rows = targets.stream().map(target -> agendaItemTitle(target)
                + (target.due() == null ? "" : " · " + date(target.due())) + (target.sample() ? " · 示例" : "")).toList();
        if (!previewAgendaAction("处理事项", edit.description(), rows, edit.description())) return;
        if (!actions.begin("status:batch")) return;
        try {
            if (!inbox.applyStatus(targets, edit)) {
                showActionFeedback(AgendaSelection.STALE, List.of(
                        new FeedbackAction("重新查询", () -> showAgendaStatus(edit)),
                        new FeedbackAction("关闭", this::hideActionFeedback)), 0);
                return;
            }
            dayFilter = null;
            render(-1);
            showActionFeedback(edit.applied(targets.size()), List.of(
                    new FeedbackAction(edit.undoLabel(), () -> undoStatusBatch(targets, edit))), 10_000);
        } catch (IOException unavailable) {
            showActionFeedback("保存本机数据失败", List.of(
                    new FeedbackAction("重试", () -> showAgendaStatus(edit)),
                    new FeedbackAction("关闭", this::hideActionFeedback)), 0);
        } finally {
            actions.end("status:batch");
        }
    }

    /** Batch undo projects every original ref again and applies the inverse to the current rows. */
    private void undoStatusBatch(List<AgendaStatus.Target> targets, AgendaStatus edit) {
        if (!actions.begin("undo:batch")) return;
        try {
            var fresh = new ArrayList<AgendaStatus.Target>();
            for (var target : targets) {
                var current = target == null ? null : inbox.statusTarget(target.ref());
                if (current == null) {
                    showActionFeedback(AgendaSelection.STALE, List.of(
                            new FeedbackAction("关闭", this::hideActionFeedback)), 0);
                    return;
                }
                fresh.add(current);
            }
            var reverse = edit.reverse();
            if (!inbox.applyStatus(fresh, reverse)) {
                showActionFeedback(AgendaSelection.STALE, List.of(
                        new FeedbackAction("关闭", this::hideActionFeedback)), 0);
                return;
            }
            render(-1);
            showActionFeedback(reverse.applied(fresh.size()),
                    List.of(new FeedbackAction("关闭", this::hideActionFeedback)), 6_000);
        } catch (IOException unavailable) {
            showActionFeedback("保存本机数据失败", List.of(
                    new FeedbackAction("重试", () -> undoStatusBatch(targets, edit)),
                    new FeedbackAction("关闭", this::hideActionFeedback)), 0);
        } finally {
            actions.end("undo:batch");
        }
    }

    private boolean previewAgendaAction(String heading, String description, List<String> rows, String confirm) {
        var body = column(PAPER);
        add(body, label(description + " · " + rows.size() + " 项", 14, INK, true), 8);
        JTextArea lines = area(String.join("\n", rows), Math.min(10, rows.size()));
        lines.setEditable(false);
        lines.setCaretPosition(0);
        add(body, scroll(lines), 0);
        return ask(heading, body, confirm);
    }

    private void stopChatRule() {
        var current = inbox.rule();
        var targets = ChatGroups.stopTargets(current);
        if (targets.isEmpty()) return;
        var form = SettingsView.form();
        var choices = new JComboBox<>(targets.toArray(ChatGroups.StopTarget[]::new));
        SettingsView.styleCombo(choices);
        var heading = label("选择要停止的群聊范围", SECTION_SIZE, INK, true);
        heading.setLabelFor(choices);
        add(form, heading, SPACING_MEDIUM);
        add(form, choices, 0);
        if (SettingsView.dialog(settingsOwner(), "停止一条群聊汇入", form, 1, "取消", "继续") == 1
                && choices.getSelectedItem() instanceof ChatGroups.StopTarget target) {
            confirmPlan(InstructionPlan.intakeOnly(inbox.ruleSnapshot(), ModelRules.Draft.stopping(current, target), ""));
        }
    }

    private String previewIntake(ModelRules.Draft draft, IntakeConnections.Setup initial) {
        var connections = initial.connections();
        String website = connections.feedPreview().isEmpty() ? "" :
                "网页汇入 · " + (connections.web() ? "确认后读取\n" : "确认后保存范围\n") + connections.feedPreview();
        if (draft == null) return website;
        boolean stopping = draft.stop() != null;
        String preview = stopping ? draft.stop().summary() + "\n\n已收录事项会保留，其他规则继续生效。" :
                "来源接通后，EasyDDL会持续收集符合范围的信息。\n\n" + describe(initial.rule(), true);
        if (connections.course() == IntakeConnections.Course.CHAOXING && !Provider.CHAOXING.core().active()) {
            preview += "\n\n" + IntakeConnections.CHAOXING_PAUSED;
        }
        String merge = stopping ? "" : IntakeConnections.homeworkMergeSummary(initial.rule());
        if (!merge.isEmpty()) preview += "\n\n" + merge;
        if (!website.isEmpty()) preview += "\n\n" + website;
        if (!draft.suggestions().isEmpty()) {
            preview += "\n\n建议的公开网页 · 确认后验证\n" + String.join("\n\n",
                    draft.suggestions().stream().map(PublicWebSuggestions.Candidate::preview).toList());
        }
        return preview;
    }

    private void confirmPlan(InstructionPlan plan) {
        confirmPlan(plan, null);
    }

    private void removeItemRule() {
        var before = inbox.ruleSnapshot();
        var choices = before.items().removableActions(before.applications());
        if (choices.isEmpty()) return;
        var list = new JList<>(choices.stream().map(ItemRules.ActionRemoval::label).toArray(String[]::new));
        var renderer = new javax.swing.DefaultListCellRenderer();
        renderer.putClientProperty("html.disable", true);
        list.setCellRenderer(renderer);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setVisibleRowCount(Math.min(8, choices.size()));
        var picker = scroll(list);
        picker.setPreferredSize(new Dimension(548, Math.min(230, list.getPreferredScrollableViewportSize().height + 26)));
        list.setFixedCellHeight(32);
        if (SettingsView.dialog(settingsOwner(), ItemRules.REMOVE_ACTION, picker, 1, "取消", "继续") == 1 && list.getSelectedIndex() >= 0) {
            confirmPlan(new InstructionPlan(before, null, "", before.items().remove(choices.get(list.getSelectedIndex()))));
        }
    }

    private void confirmPlan(InstructionPlan plan, IntakeProbe.Sample sample) {
        confirmPlan(plan, sample, List.of());
    }

    private void confirmPlan(InstructionPlan plan, IntakeProbe.Sample sample, List<AppNotice.Change> apps) {
        if (!inbox.ruleSnapshot().equals(plan.before())) { error("规则设置已变化，请重新生成。"); return; }
        IntakeConnections.Setup setup;
        try { setup = plan.prepare(!apps.isEmpty()); }
        catch (IllegalArgumentException invalid) { error(invalid.getMessage()); return; }
        if (setup == null && !plan.changesItems()) {
            if (pageSubmission != null) intakePage.feedback("事项规则已是此设置。", false);
            else status.setText("事项规则已是此设置。");
            return;
        }
        var sections = new ArrayList<String>();
        if (!apps.isEmpty()) sections.add(AppNotice.previewSummary(apps, true));
        var overview = apps.isEmpty() && pageSubmission != null ? IntakeOverview.of(plan, setup) : null;
        var course = IntakeConnections.courseAddition(plan.intakeText());
        if (setup != null) {
            if (setup.connections().web() || setup.connections().needsCalendarAddress()) course = IntakeConnections.Course.NONE;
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
                    "\n该群使用专属范围。该平台缺少群名的通知改由群聊补收核对。" : "";
            sections.add("群聊汇入\n" + plan.group().preview() + hint);
        }
        IntakeProbe.Report original = null;
        boolean sampleMatches = true;
        if (plan.adjustment() != null) {
            var adjustment = plan.adjustment();
            sections.add(adjustment.preview());
            var target = adjustment.target();
            if (!target.group().isEmpty() && setup.rule().hasExclusiveChatScope(target.source())
                    && !plan.before().intake().hasExclusiveChatScope(target.source())) {
                sections.add("该群使用专属范围。该平台缺少群名的通知改由群聊补收核对。");
            }
            long now = System.currentTimeMillis();
            var patterns = inbox.homeworkPatterns();
            original = probe(sample, plan.before().intake(), plan.before().feeds(), patterns, now, List.of());
            var proposed = probe(sample, setup.rule(), setup.feeds(), patterns, now, List.of());
            sampleMatches = proposed.match().included();
            sections.add(adjustment.samplePreview(original, proposed));
        }
        if (plan.changesItems()) sections.add((sections.isEmpty() ? "" : "事项规则\n") + previewItemRules(plan.before().items(), plan.items()));
        boolean stopping = plan.stoppingOnly();
        String heading = setup == null ? "应用事项规则" : plan.changesItems() ? "确认规则" : stopping ? "确认停止汇入" : "确认汇入范围";
        String preview = String.join("\n\n", sections);
        var summary = area(preview, (int) Math.min(14L, Math.max(5L, preview.lines().count() + 1L)));
        summary.setEditable(false);
        summary.setCaretPosition(0);
        if (plan.adjustment() == null) {
            var examples = new IntakeExamples(plan.before().intake(), plan.before().feeds(),
                    setup == null ? plan.before().intake() : setup.rule(), setup == null ? plan.before().feeds() : setup.feeds(), apps);
            var submitted = pageSubmission;
            if (submitted != null && intakePage.current(submitted)) {
                var platform = course;
                var evidence = intakeRuleCards(sections, stopping ? null : examples);
                intakePage.review(submitted, heading, overview, evidence, stopping ? null : intakeSamples(examples),
                        () -> applyIntakePlan(plan, setup, platform, apps, submitted));
                return;
            }
            var evidence = stopping ? scroll(summary) : intakeReview(summary, examples);
            if (!ask(heading, evidence, "应用")) return;
        } else {
            var buttons = new String[]{"应用", "继续修改", "取消"};
            int option = JOptionPane.showOptionDialog(frame, scroll(summary), heading, JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE,
                    null, buttons, buttons[sampleMatches ? 0 : 1]);
            if (option == 1) {
                var match = original.match();
                SwingUtilities.invokeLater(() -> editProbeScope(sample, match, plan.requirement(), plan.adjustment().target().index()));
            }
            if (option != 0) return;
        }
        applyIntakePlan(plan, setup, course, apps);
    }

    private void applyIntakePlan(InstructionPlan plan, IntakeConnections.Setup setup, IntakeConnections.Course course) {
        applyIntakePlan(plan, setup, course, List.of());
    }

    private void applyIntakePlan(InstructionPlan plan, IntakeConnections.Setup setup, IntakeConnections.Course course, List<AppNotice.Change> apps) {
        applyIntakePlan(plan, setup, course, apps, null);
    }

    private void applyIntakePlan(InstructionPlan plan, IntakeConnections.Setup setup, IntakeConnections.Course course,
                                 List<AppNotice.Change> apps, IntakePage.Submission submitted) {
        boolean stopping = plan.stoppingOnly();
        apply(() -> {
            if (!inbox.applyPlan(plan, setup, apps)) {
                if (submitted != null) intakePage.staleReview("汇入范围已变化，请重新核对。");
                else error("汇入范围已变化，请重新核对。");
                return;
            }
            if (submitted != null) intakePage.applied(submitted, setup == null ? "事项规则已应用。" : "汇入规则已应用。");
            if (!apps.isEmpty()) restartApplicationNotifications();
            if (setup == null) {
                render(selected);
                status.setText("事项规则已应用。");
                reminders();
                return;
            }
            ruleSaved(plan.before().intake(), setup.rule(), stopping, stopping ? null : () -> {
                var qq = chatSettings.get(Channel.QQ);
                if (ChatGroups.allGroups(Source.QQ, plan.intakeText()) && !qq.course.isBlank()) apply(() -> qq.setCourse(""));
                if (apps.isEmpty() && course != IntakeConnections.Course.NONE && !workspace.is(WorkbenchPages.Page.INTAKE)) openAddedCourse(course);
                else connectIntakeSources(setup.connections(), plan.before().intake(), plan.awaitsWebAddress());
            });
            if (plan.changesItems()) status.setText("规则已应用。");
        });
    }

    private void connectIntakeSources(IntakeConnections plan, Rule previous, boolean awaitsWebAddress) {
        connectIntakeSources(plan, previous, awaitsWebAddress, false);
    }

    private void connectIntakeSources(IntakeConnections plan, Rule previous, boolean awaitsWebAddress, boolean restoring) {
        if (connectionsWindow != null) connectionsWindow.dispose();
        boolean inline = workspace.is(WorkbenchPages.Page.INTAKE);
        JPanel form = column(PAPER);
        if (!inline) form.setBorder(BorderFactory.createEmptyBorder(17, 19, 12, 19));
        var rule = inbox.rule();
        var scopedChats = new EnumMap<Channel, List<Rule>>(Channel.class);
        for (Channel chat : CHAT_SOURCES) {
            var earlier = previous.chatRoutes(chat.source).stream().map(route -> NotificationReplay.scope(route, chat.source))
                    .collect(java.util.stream.Collectors.toSet());
            var changed = rule.chatRoutes(chat.source).stream()
                    .filter(route -> route.kinds().contains(Kind.HOMEWORK) || namedChatRoute(chat, route))
                    .filter(route -> !earlier.contains(NotificationReplay.scope(route, chat.source))
                            || plan.notifications() && chatSettings.get(chat).coverage(route, rule.forSource(chat.source)).checkedAt() == 0)
                    .toList();
            if (!changed.isEmpty()) scopedChats.put(chat, changed);
        }
        boolean needsNotifications = plan.notifications() && NotificationReplay.SOURCES.stream().anyMatch(source ->
                toastScope(rule, source) && (scopedChats.isEmpty() || !NotificationReplay.scope(rule.forSource(source), source)
                        .equals(NotificationReplay.scope(previous.forSource(source), source))));
        boolean needsQqCatalog = (plan.notifications() || plan.course() != IntakeConnections.Course.NONE)
                && inbox.rule().usesAutomaticQqCourses() && currentCourseRoster(inbox.rule()) == null;
        Provider course = switch (plan.course()) {
            case UCAS -> Provider.UCAS;
            case CHAOXING -> needsQqCatalog ? Provider.UCAS : null;
            case CHOOSE -> rule.courseHomework(Provider.UCAS.core()) || needsQqCatalog ? Provider.UCAS : null;
            case NONE -> needsQqCatalog ? Provider.UCAS : null;
        };
        boolean needsLogin = course != null && (courseRun == null || courseRun.background) && !courseSync.canResume(course);
        boolean askNotifications = needsNotifications && !notifications.running();
        if (askNotifications && Files.isRegularFile(inbox.directory().resolve("notifications.enabled"))) {
            if (!restoring) startNotifications(false);
            askNotifications = false;
        }
        if (needsLogin || askNotifications) {
            var links = SettingsView.actions(PAPER, FlowLayout.LEFT);
            add(form, links, 0);
            if (needsLogin) addConnectionAction(form, links, inline, button("登录" + course.label, true, null),
                    feedback -> launchChaoxing(course, false, CourseRecovery.NONE, feedback));
            if (askNotifications) addConnectionAction(form, links, inline, button("授权通知访问", !needsLogin, null),
                    feedback -> startNotifications(true, true, feedback));
        }
        scopedChats.forEach((chat, routes) -> addChatConnectionActions(form, inline, chat, routes));
        if (plan.web()) {
            if (!inbox.feeds().isEmpty()) {
                if (!restoring) refreshDueFeeds();
            }
            else if (plan.needsFeedAddress() && !awaitsWebAddress) add(form, button(PendingWebAddress.FILL, false, event -> manageFeeds()), 7);
        }
        if (awaitsWebAddress) add(form, button(PendingWebAddress.FILL, false, event -> {
            if (connectionsWindow != null) connectionsWindow.dispose();
            editSourceAddress(false);
        }), 7);
        if (plan.needsCalendarAddress()) add(form, button(InstructionPlan.CALENDAR_ADDRESS, false, event -> {
            if (connectionsWindow != null) connectionsWindow.dispose();
            editSourceAddress(true);
        }), 7);
        if (inline) pendingConnections = form.getComponentCount() == 0 ? null
                : new PendingConnections(plan, previous, rule, awaitsWebAddress);
        if (form.getComponentCount() == 0) return;
        if (inline) {
            String chats = scopedChats.keySet().stream().map(chat -> chat.label).collect(java.util.stream.Collectors.joining("和"));
            String message = "规则已保存。" + (needsLogin || askNotifications || scopedChats.isEmpty() ? "连接后会自动汇入。" : "");
            if (!scopedChats.isEmpty()) {
                var today = LocalDate.now(zone);
                message += "\n建议补查" + chats + "从 " + ChatHistory.homeworkStart(today, null)
                        + " 到今天的群消息。开始前可以核对范围。";
            }
            intakePage.connections(message, form);
            return;
        }
        connectionsWindow = new JDialog(frame, "接入信息源");
        connectionsWindow.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var size = form.getPreferredSize();
        if (size.height > 420) {
            var choices = scroll(form);
            choices.setPreferredSize(new Dimension(size.width + 18, 420));
            connectionsWindow.setContentPane(choices);
        } else connectionsWindow.setContentPane(form);
        connectionsWindow.pack();
        connectionsWindow.setLocationRelativeTo(frame);
        connectionsWindow.setVisible(true);
    }

    private void addConnectionAction(JPanel form, JPanel links, boolean inline, JButton button, Consumer<Consumer<String>> start) {
        links.add(button);
        if (!inline) {
            button.addActionListener(event -> start.accept(null));
            return;
        }
        var state = wrapped("", PAPER);
        state.setFont(font(CAPTION_SIZE, false));
        state.setForeground(MUTED);
        state.setVisible(false);
        add(form, state, 3);
        button.addActionListener(event -> start.accept(message -> {
            state.setText(message);
            state.setVisible(true);
            form.revalidate();
            form.repaint();
        }));
    }

    private void addChatConnectionActions(JPanel form, boolean inline, Channel chat, List<Rule> routes) {
        var links = SettingsView.actions(PAPER, FlowLayout.LEFT);
        add(form, links, 0);
        for (var route : routes) {
            addConnectionAction(form, links, inline, scopedChatButton(chat, route, null),
                    feedback -> requestChatHistory(chat, route, null, feedback));
        }
        addConnectionAction(form, links, inline, quietButton(chatOpenLabel(chat), null), feedback -> openChatClient(chat, feedback));
    }

    private static boolean namedChatRoute(Channel chat, Rule route) {
        return !route.groups(chat.source).isEmpty() || route.currentQqCourses();
    }

    private JButton scopedChatButton(Channel chat, Rule route, Runnable onClick) {
        var groups = route.groups(chat.source);
        String first = route.currentQqCourses() ? "本学期课程群" : groups.isEmpty() ? "规则覆盖的群聊" : groups.getFirst();
        int length = first.codePointCount(0, first.length());
        String group = length > 24 ? first.substring(0, first.offsetByCodePoints(0, 24)) + "…" : first;
        if (groups.size() > 1) group += "等 " + groups.size() + " 个群";
        var action = button("补收 " + chat.label + " · " + group, false, onClick == null ? null : event -> onClick.run());
        action.setToolTipText(SourceCoverage.chatRange(route, chat.source));
        return action;
    }

    private void configureModel() {
        configureModel(frame);
    }

    private void configureModel(Window owner) {
        DesktopModel.Configuration current;
        try {
            current = model.configuration();
        } catch (IOException problem) {
            error("无法读取模型设置。");
            return;
        }
        JPanel form = SettingsView.form();
        JTextField address = new JTextField(current.endpoint(), 35);
        JTextField modelName = new JTextField(current.model(), 35);
        JPasswordField secret = new JPasswordField(35);
        JCheckBox clear = new JCheckBox("清除该地址的已保存密钥");
        clear.setOpaque(false);
        boolean savedKey = model.hasKey(current);
        String keyPrompt = "按服务要求填写，密钥由 Windows 当前用户加密保存。";
        var keyLabel = label(savedKey ? "已保存密钥，留空保留。" : keyPrompt, CAPTION_SIZE, MUTED, false);
        var endpointHint = label("支持 Chat Completions，本机地址可用 HTTP。", CAPTION_SIZE, MUTED, false);
        add(form, endpointHint, SPACING_MEDIUM);
        SettingsView.addField(form, "接口地址", address);
        SettingsView.addField(form, "模型标识", modelName);
        SettingsView.addField(form, "API Key", secret);
        add(form, keyLabel, SPACING_SMALL);
        add(form, clear, SPACING_MEDIUM);
        var connectionState = wrapped(ModelConnection.TEST_HINT, RAIL);
        connectionState.setBorder(BorderFactory.createEmptyBorder(SPACING_SMALL, SPACING_MEDIUM, SPACING_SMALL, SPACING_MEDIUM));
        connectionState.setRows(2);
        var discover = button("获取模型列表", false, null);
        var test = button(ModelConnection.TEST, false, null);
        class Request {
            SwingWorker<List<String>, Void> pending;
            long revision;

            void finish() {
                pending = null;
                discover.setEnabled(true);
                test.setEnabled(true);
            }

            void edited() {
                revision++;
                finish();
                keyLabel.setText(savedKey && !clear.isSelected() && current.matchesAddress(address.getText())
                        ? "已保存密钥，留空保留。" : keyPrompt);
                connectionState.setForeground(MUTED);
                connectionState.setText(ModelConnection.TEST_HINT);
            }
        }
        var requests = new Request();
        java.util.function.Consumer<Boolean> submit = listModels -> {
            String target = address.getText();
            String identifier = modelName.getText();
            char[] typed = secret.getPassword();
            boolean clearSaved = clear.isSelected();
            long revision = requests.revision;
            discover.setEnabled(false);
            test.setEnabled(false);
            connectionState.setForeground(INK);
            connectionState.setText(listModels ? "正在获取模型列表…" : ModelConnection.TESTING);
            requests.pending = new SwingWorker<>() {
                @Override protected List<String> doInBackground() throws Exception {
                    try {
                        if (listModels) return model.listModels(target, typed, clearSaved);
                        model.testConnection(target, identifier, typed, clearSaved);
                        return List.of();
                    }
                    finally { Arrays.fill(typed, '\0'); }
                }

                @Override protected void done() {
                    if (requests.pending != this || !form.isShowing()) return;
                    requests.finish();
                    try {
                        var models = get();
                        if (!listModels) connectionState.setText(ModelConnection.READY);
                        else {
                            var selected = chooseModel(SwingUtilities.getWindowAncestor(form), models, identifier);
                            if (requests.revision != revision || !form.isShowing()) return;
                            if (selected == null) connectionState.setText(ModelConnection.TEST_HINT);
                            else {
                                modelName.setText(selected);
                                connectionState.setText("已选模型，可以测试连接。");
                            }
                        }
                    } catch (InterruptedException cancelled) {
                        Thread.currentThread().interrupt();
                    } catch (ExecutionException invalid) {
                        var cause = invalid.getCause();
                        connectionState.setForeground(urgentText);
                        connectionState.setText(cause instanceof ModelConnection.Failure || cause instanceof IllegalArgumentException
                                ? cause.getMessage() : listModels ? "无法获取模型列表，可以手动填写。" : "无法完成连接测试，请检查模型设置。");
                    }
                }
            };
            requests.pending.execute();
        };
        discover.addActionListener(event -> submit.accept(true));
        test.addActionListener(event -> submit.accept(false));
        var actions = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        actions.add(discover);
        actions.add(test);
        add(form, actions, 4);
        add(form, connectionState, 0);
        var reset = new javax.swing.event.DocumentListener() {
            private void edited() { requests.edited(); }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { edited(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { edited(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { edited(); }
        };
        for (var field : List.of(address, modelName, secret)) field.getDocument().addDocumentListener(reset);
        clear.addActionListener(event -> requests.edited());
        while (true) {
            boolean save = SettingsView.dialog(owner, "配置模型", form, 1, "取消", "保存") == 1;
            requests.edited();
            if (!save) {
                secret.setText("");
                return;
            }
            char[] typed = secret.getPassword();
            String problem;
            try {
                model.configure(address.getText(), modelName.getText(), typed, clear.isSelected());
                agentSession = null;
                agentConfigurationRevision++;
                refreshModelSettingState();
                status.setText("模型设置已保存。");
                return;
            } catch (IllegalArgumentException invalid) {
                problem = invalid.getMessage();
            } catch (Exception failure) {
                problem = "无法保存模型设置或密钥。";
            } finally {
                Arrays.fill(typed, '\0');
                secret.setText("");
            }
            connectionState.setForeground(urgentText);
            connectionState.setText(problem);
        }
    }

    private static String chooseModel(Window owner, List<String> models, String current) {
        var choices = new JList<>(models.toArray(String[]::new));
        var renderer = new javax.swing.DefaultListCellRenderer();
        renderer.putClientProperty("html.disable", true);
        choices.setCellRenderer(renderer);
        choices.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        choices.setVisibleRowCount(Math.min(8, models.size()));
        choices.setSelectedValue(models.contains(current) ? current : models.getFirst(), true);
        choices.setFixedCellHeight(32);
        int selected = SettingsView.dialog(owner, "选择模型", scroll(choices), 1, "取消", "使用模型");
        return selected == 1 ? choices.getSelectedValue() : null;
    }

    private void toggleNotifications() {
        if (notifications.running()) {
            notificationAttempt++;
            notificationAllowed = false;
            waitingNotificationReplay.clear();
            notifications.stop();
            apply(() -> Files.deleteIfExists(inbox.directory().resolve("notifications.enabled")));
            setNotificationStatus("采集暂停", false);
            if (namedApplicationCheck != null) namedApplicationCheck.connectionChanged("PAUSED");
            return;
        }
        startNotifications(true);
    }

    private void startNotifications(boolean ask) {
        startNotifications(ask, true);
    }

    private void startNotifications(boolean ask, boolean includeRetained) {
        startNotifications(ask, includeRetained, null);
    }

    private void startNotifications(boolean ask, boolean includeRetained, Consumer<String> feedback) {
        if (notifications.running()) {
            if (feedback != null) feedback.accept(notificationAllowed ? "系统通知已接入。" : "等待 Windows 确认通知权限。");
            return;
        }
        int attempt = ++notificationAttempt;
        notificationAllowed = false;
        notificationReadAt.clear();
        applicationReadAt.clear();
        setNotificationStatus("正在检查 Windows 通知权限…", false);
        if (feedback != null) feedback.accept("正在等待 Windows 确认通知权限…");
        notificationButton.setText("取消连接");
        try {
            notifications.start(ask, includeRetained, applicationNotices.bindings().keySet(), state -> SwingUtilities.invokeLater(() -> {
                if (attempt != notificationAttempt || !frame.isDisplayable()) return;
                notificationAllowed = state.code().equals("ALLOWED") && notifications.running();
                if (!notificationAllowed) waitingNotificationReplay.clear();
                switch (state.code()) {
                    case "ALLOWED" -> {
                        if (!notifications.running()) return;
                        setNotificationStatus("系统通知已接入", true);
                        apply(() -> Files.writeString(inbox.directory().resolve("notifications.enabled"), "true"));
                        startNotificationReplay();
                    }
                    case "NEEDS_PACKAGE" -> setNotificationStatus("需从开始菜单打开通知版", false);
                    case "DENIED", "NEEDS_PERMISSION" -> {
                        setNotificationStatus("Windows 通知权限未授权", false);
                        apply(() -> Files.deleteIfExists(inbox.directory().resolve("notifications.enabled")));
                    }
                    case "DISCONNECTED" -> {
                        setNotificationStatus("系统通知接入已断开 · 可重新接入", false);
                        notificationButton.setText("重新接入通知");
                    }
                    default -> setNotificationStatus("通知接入失败，可重试", false);
                }
                if (feedback != null) feedback.accept(notificationState.getText());
                if (namedApplicationCheck != null && namedApplicationCheck.connectionChanged(state.code())) return;
                if (ask && state.code().equals("NEEDS_PACKAGE")) {
                    JOptionPane.showMessageDialog(frame, "请安装EasyDDL的 Windows 通知版 MSIX，再从开始菜单打开EasyDDL开启采集。",
                            "Windows 通知采集", JOptionPane.INFORMATION_MESSAGE);
                } else if (ask && state.code().equals("DENIED") && ask("Windows 通知权限", "系统未授予通知访问权限。", "打开系统设置")) {
                    if (!openNotificationPermissionSettings()) error("请在 Windows 设置中搜索「通知访问权限」。");
                }
            }), message -> SwingUtilities.invokeLater(() -> {
                if (attempt == notificationAttempt) receiveNotification(message);
            }), message -> SwingUtilities.invokeLater(() -> {
                if (attempt == notificationAttempt) receiveApplicationNotice(message);
            }));
        } catch (IOException failure) {
            setNotificationStatus("无法加载通知接入组件", false);
            if (feedback != null) feedback.accept(notificationState.getText());
            if (namedApplicationCheck != null) namedApplicationCheck.connectionChanged("ERROR");
        }
    }

    private static boolean openNotificationPermissionSettings() {
        try {
            Desktop.getDesktop().browse(URI.create("ms-settings:privacy-notifications"));
            return true;
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private boolean openApplicationInstruction(String text, boolean remote, DesktopModel.Configuration config, Runnable retry) {
        var requests = AppNotice.requests(text);
        var applicationRequests = requests.stream().filter(request -> !request.dedicated()).toList();
        boolean flexible = ApplicationIntake.mayRoute(text);
        if (applicationRequests.isEmpty() && !flexible) return false;
        var connectorInput = flexible ? ApplicationIntake.input(text, List.of()) : null;
        if (connectorInput != null) {
            var local = connectorInput.local();
            if (!local.isEmpty()) {
                presentApplicationDraft(AppNotice.localCombined(local, inbox.ruleSnapshot(), List.of()));
                return true;
            }
        }
        boolean explicit = applicationRequests.stream().anyMatch(AppNotice.Request::explicit);
        List<WindowsApplicationNotices.App> catalog;
        try { catalog = WindowsApplicationNotices.installed(WindowsApplicationNotices.catalog()); }
        catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return true;
        } catch (Exception unavailable) {
            if (connectorInput != null) throw new IllegalArgumentException(ApplicationIntake.LOCAL_HELP);
            if (!explicit) return false;
            throw new IllegalArgumentException("暂时无法读取开始菜单里的应用。");
        }
        var bindings = applicationNotices.bindings();
        if (flexible) {
            var names = new ArrayList<String>();
            for (var app : catalog) { names.add(app.name()); names.add(app.identity()); }
            var input = ApplicationIntake.input(text, names);
            if (input != null && input.needsRouting(requests)) {
                var snapshot = inbox.ruleSnapshot();
                var local = input.local();
                if (!local.isEmpty()) {
                    presentApplicationDraft(AppNotice.localCombined(local, snapshot,
                            applicationDrafts(local, catalog, bindings)));
                    return true;
                }
                if (!remote) throw new IllegalArgumentException(ApplicationIntake.LOCAL_HELP);
                var previous = inbox.recentAgenda();
                startModelDraft(() -> {
                    var routed = model.applicationIntake(config, input);
                    if (routed.isEmpty()) {
                        var fallback = model.instructionPlan(config, text, snapshot, previous);
                        return (Runnable) () -> presentPlan(fallback);
                    }
                    var drafts = applicationDrafts(routed, catalog, bindings);
                    var combined = AppNotice.combined(routed, drafts, snapshot, (instruction, planning) -> model.instructionPlan(config, instruction, planning, null),
                            draft -> model.appNoticeScope(config, draft.requirement(), draft.currentScope(), snapshot.memory()));
                    return (Runnable) () -> presentApplicationDraft(combined);
                }, Runnable::run, retry);
                return true;
            }
        }
        var drafts = applicationDrafts(applicationRequests, catalog, bindings);
        if (drafts.isEmpty()) return false;
        String dedicated = AppNotice.dedicatedInstruction(requests);
        if (!dedicated.isEmpty()) {
            var snapshot = inbox.ruleSnapshot();
            if (remote) {
                startModelDraft(() -> {
                    var plan = AppNotice.dedicatedPlan(dedicated, snapshot, (instruction, planning) -> model.instructionPlan(config, instruction, planning, null));
                    var changes = AppNotice.preview(drafts, draft -> model.appNoticeScope(config, draft.requirement(), draft.currentScope(), snapshot.memory()));
                    return new AppNotice.Combined(plan, changes);
                }, combined -> confirmPlan(combined.plan(), null, combined.apps()), retry);
            } else {
                var combined = AppNotice.localCombined(requests, snapshot, drafts);
                confirmPlan(combined.plan(), null, combined.apps());
            }
            return true;
        }
        var changes = new ArrayList<AppNotice.Change>();
        for (var draft : drafts) {
            var local = draft.local();
            if (local == null) {
                if (!remote) throw new IllegalArgumentException("「" + draft.label() + "」 · " + AppNotice.NEEDED_SCOPE);
                break;
            }
            changes.add(draft.confirm(local));
        }
        if (changes.size() == drafts.size()) confirmApplicationNotices(changes);
        else {
            var memory = inbox.ruleSnapshot().memory();
            startModelDraft(() -> AppNotice.preview(drafts, draft -> model.appNoticeScope(config, draft.requirement(), draft.currentScope(), memory)),
                    this::confirmApplicationNotices, retry);
        }
        return true;
    }

    private List<AppNotice.Draft> applicationDrafts(List<AppNotice.Request> requests, List<WindowsApplicationNotices.App> catalog,
                                                     Map<String, AppNotice.Binding> bindings) {
        var appRequests = requests.stream().filter(request -> !request.dedicated()).toList();
        var matches = appRequests.stream().map(request -> WindowsApplicationNotices.matching(catalog, request.name())).toList();
        if (appRequests.stream().noneMatch(AppNotice.Request::explicit) && matches.stream().allMatch(List::isEmpty)) return List.of();
        var drafts = new ArrayList<AppNotice.Draft>();
        var identities = new java.util.HashSet<String>();
        for (int index = 0; index < appRequests.size(); index++) {
            var request = appRequests.get(index);
            var apps = matches.get(index);
            if (apps.isEmpty()) throw new IllegalArgumentException("开始菜单里找不到应用「" + request.name() + "」。");
            if (apps.size() > 1) throw new IllegalArgumentException("「" + request.name() + "」有同名应用，请用应用标识指定。" + apps.stream()
                    .map(WindowsApplicationNotices.App::identity).collect(java.util.stream.Collectors.joining("、")));
            var app = apps.getFirst();
            if (!identities.add(app.identity())) throw new IllegalArgumentException("请把「" + app.name() + "」的条件写在同一段。");
            drafts.add(new AppNotice.Draft(app.identity(), app.name(), request.filters(), bindings.get(app.identity())));
        }
        return drafts;
    }

    private void presentApplicationDraft(AppNotice.Combined draft) {
        if (draft.plan() == null) confirmApplicationNotices(draft.apps());
        else confirmPlan(draft.plan(), null, draft.apps());
    }

    private void confirmApplicationNotices(List<AppNotice.Change> changes) {
        String title = changes.size() == 1 ? "汇入「" + changes.getFirst().after().label() + "」通知" : "汇入应用通知";
        var summary = area(AppNotice.previewSummary(changes), 5);
        summary.setEditable(false);
        var examples = new IntakeExamples(inbox.rule(), inbox.feeds(), inbox.rule(), inbox.feeds(), changes);
        if (!ask(title, intakeReview(summary, examples), "开始汇入")) return;
        try {
            if (!applicationNotices.change(changes)) { error("应用范围已变化，请重新核对。"); return; }
            restartApplicationNotifications();
        } catch (Exception unavailable) { error("无法保存应用通知范围。"); }
    }

    private void reviewIntakeFeedback(IntakeFeedback.Suggestion feedback) {
        if (feedback.application()) {
            var change = feedback.applicationChange(applicationNotices.bindings(), inbox.rule());
            if (change != null) { confirmApplicationNotices(List.of(change)); return; }
        } else {
            var plan = feedback.groupPlan(inbox.ruleSnapshot());
            if (plan != null) { confirmPlan(plan, null); return; }
        }
        error("汇入范围已变化，请重新核对。");
    }

    private javax.swing.JComponent intakeReview(JTextArea summary, IntakeExamples examples) {
        if (!examples.available()) return scroll(summary);
        var panel = new JPanel(new BorderLayout(0, 6));
        panel.add(scroll(summary), BorderLayout.CENTER);
        var controls = new JPanel(new BorderLayout(0, 4));
        var toggle = new JButton(IntakeExamples.SHOW);
        var sample = area("", 7);
        sample.setEditable(false);
        var detail = scroll(sample);
        detail.setVisible(false);
        controls.add(toggle, BorderLayout.NORTH);
        controls.add(detail, BorderLayout.CENTER);
        panel.add(controls, BorderLayout.SOUTH);
        toggle.addActionListener(event -> {
            boolean show = !detail.isVisible();
            if (show && sample.getText().isEmpty()) {
                long now = System.currentTimeMillis();
                sample.setText(examples.inspect(inbox.intakeOriginals(IntakeExamples.since(now, zone), examples.appIdentities()),
                        inbox.homeworkPatterns(), now, zone));
                sample.setCaretPosition(0);
            }
            detail.setVisible(show);
            toggle.setText(show ? IntakeExamples.HIDE : IntakeExamples.SHOW);
            var window = SwingUtilities.getWindowAncestor(panel);
            if (window instanceof JDialog) window.pack();
            else panel.revalidate();
        });
        return panel;
    }

    private JPanel intakeRuleCards(List<String> sections, IntakeExamples examples) {
        var block = column(SURFACE);
        var changes = examples == null ? List.<IntakeExamples.Change>of() : examples.chatChanges();
        for (var change : changes) {
            var card = column(PANEL);
            card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE), BorderFactory.createEmptyBorder(9, 11, 9, 11)));
            add(card, label(change.source(), 13, INK, true), 5);
            add(card, reviewText("目前 · " + change.before(), PANEL, INK), 4);
            add(card, reviewText("应用后 · " + change.after(), PANEL, ACCENT_TEXT), 0);
            add(block, card, 7);
        }
        for (var section : sections) {
            if (section.isBlank()) continue;
            add(block, reviewText(section, SURFACE, changes.isEmpty() ? INK : MUTED), 9);
        }
        return block;
    }

    private static JTextArea reviewText(String value, java.awt.Color background, java.awt.Color foreground) {
        var text = new JTextArea(value) {
            @Override public Dimension getPreferredSize() {
                int width = getWidth() > 0 ? getWidth() : 260;
                var root = getUI().getRootView(this);
                root.setSize(width, Integer.MAX_VALUE);
                return new Dimension(width, (int) Math.ceil(root.getPreferredSpan(javax.swing.text.View.Y_AXIS)) + 2);
            }
        };
        text.setFont(font(12, false));
        text.setBackground(background);
        text.setForeground(foreground);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setEditable(false);
        text.setFocusable(false);
        text.setBorder(null);
        text.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent event) { text.revalidate(); }
        });
        return text;
    }

    private JPanel intakeSamples(IntakeExamples examples) {
        if (!examples.available() || !inbox.hasIntakeOriginals(IntakeExamples.since(System.currentTimeMillis(), zone))) return null;
        var panel = column(SURFACE);
        var preview = column(SURFACE);
        preview.setVisible(false);
        var toggle = button(IntakeExamples.SHOW, false, event -> {
            var trigger = (JButton) event.getSource();
            if (!preview.isVisible() && preview.getComponentCount() == 0) {
                long now = System.currentTimeMillis();
                var checked = examples.inspectRows(inbox.intakeOriginals(IntakeExamples.since(now, zone), examples.appIdentities()),
                        inbox.homeworkPatterns(), now, zone);
                renderIntakeSamples(preview, checked);
            }
            preview.setVisible(!preview.isVisible());
            trigger.setText(preview.isVisible() ? IntakeExamples.HIDE : IntakeExamples.SHOW);
            panel.revalidate();
        });
        add(panel, toggle, 5);
        add(panel, preview, 0);
        return panel;
    }

    private void renderIntakeSamples(JPanel target, IntakeExamples.Inspection inspection) {
        var rows = inspection.rows();
        if (rows.isEmpty()) {
            add(target, label("暂无可核对的近期原文。", 12, MUTED, false), 0);
            return;
        }
        var filters = row(SURFACE, FlowLayout.LEFT);
        var results = column(SURFACE);
        var choices = new ArrayList<JButton>();
        long included = rows.stream().filter(IntakeExamples.Example::included).count();
        for (int index = 0; index < 3; index++) {
            int filter = index;
            String caption = switch (index) {
                case 1 -> "将汇入 " + included;
                case 2 -> "会跳过 " + (rows.size() - included);
                default -> "全部 " + rows.size();
            };
            var choice = button(caption, false, event -> {
                for (var option : choices) {
                    boolean active = option == event.getSource();
                    option.setSelected(active);
                    option.setBackground(active ? SELECTED : SURFACE);
                    option.setForeground(active ? ACCENT_TEXT : INK);
                }
                showIntakeSampleRows(results, rows, filter);
            });
            choice.setFont(font(12, true));
            choice.setBorder(BorderFactory.createEmptyBorder(5, 9, 5, 9));
            choices.add(choice);
            filters.add(choice);
        }
        add(target, filters, 4);
        add(target, results, 0);
        choices.getFirst().doClick(0);
    }

    private void showIntakeSampleRows(JPanel target, List<IntakeExamples.Example> rows, int filter) {
        target.removeAll();
        for (var item : rows) {
            if (filter != 0 && item.included() != (filter == 1)) continue;
            var card = column(item.included() ? SURFACE : PANEL);
            card.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
            add(card, label(item.source(), 12, MUTED, true), 3);
            add(card, reviewText(item.excerpt(), card.getBackground(), INK), 3);
            add(card, reviewText(item.outcome(), card.getBackground(), item.included() ? GREEN : MUTED), 0);
            add(target, card, 3);
        }
        if (target.getComponentCount() == 0) add(target, label("此分类暂无样例。", 12, MUTED, false), 0);
        target.revalidate();
        target.repaint();
    }

    private void restartApplicationNotifications() {
        boolean connected = notificationAllowed && notifications.running();
        notifications.stop();
        startNotifications(!connected);
    }

    private void addApplicationNoticeSettings(JPanel setup) {
        var bindings = applicationNotices.bindings().values();
        if (bindings.isEmpty()) return;
        var card = settingsCard("应用通知");
        for (var binding : bindings.stream().sorted(java.util.Comparator.comparing(AppNotice.Binding::label)).toList()) {
            add(card, SettingsView.status(binding.label() + " · " + binding.scope().summary()), 6);
            add(card, button("停止汇入「" + binding.label() + "」", false, event -> {
                if (!ask("停止汇入「" + binding.label() + "」", binding.scope().summary(), "停止汇入")) return;
                try {
                    if (!applicationNotices.change(binding, null)) { error("应用范围已变化，请重新核对。"); return; }
                    if (notifications.running()) {
                        notifications.stop();
                        startNotifications(false);
                    }
                    settingsWindow.dispose();
                    openSettings();
                } catch (Exception unavailable) { error("无法保存应用通知范围。"); }
            }), 3);
        }
        add(setup, card, 9);
    }

    private void receiveApplicationNotice(WindowsNotifications.AppToast message) {
        if (!frame.isDisplayable() || !notificationAllowed) return;
        var bindings = applicationNotices.bindings();
        var binding = bindings.get(WindowsApplicationNotices.key(message.identity()));
        if (binding == null) return;
        if (!message.body().isBlank()) {
            long now = System.currentTimeMillis();
            var named = new SourceCoverage.Named(Source.APP, binding.identity(), binding.label());
            var request = NotificationReplay.NamedRequest.begin(named, inbox.rule(), bindings, now);
            if (request != null) {
                applicationReadAt.put(binding.identity(), new NotificationRead(request.scope(), now));
                try { NotificationReplay.rememberApplicationBody(inbox.directory(), request, now); }
                catch (IOException unavailable) { System.err.println("Could not save application notice body coverage."); }
                refreshSourceStatistics();
            }
        }
        apply(() -> {
            var selectedBefore = inbox.itemRef(selected);
            var result = inbox.captureApplication(binding, message);
            if (!result.added() && !result.evidenceChanged()) return;
            renderAfterNotification(selectedBefore);
            if (!result.added()) return;
            setNotificationStatus("系统通知已接入\n本次最近收录 · " + binding.label() + " · " + date(System.currentTimeMillis()), true);
            if (result.changed() && inbox.rule().notifyChanges()) notice("截止时间已更新", inbox.item(result.id()).title());
            reminders();
        });
    }

    private void renderAfterNotification(AgendaSelection.Ref selectedBefore) {
        var current = selectedBefore == null ? null : inbox.rememberedItem(selectedBefore);
        render(current == null ? selected : current.id());
    }

    private void receiveNotification(DesktopInbox.Input message) {
        var source = message.channel().source;
        var rule = inbox.rule();
        if (!frame.isDisplayable() || !notificationAllowed || !toastScope(rule, source)) return;
        if (!message.body().isBlank()) {
            long now = System.currentTimeMillis();
            String scope = NotificationReplay.scope(rule, source);
            notificationReadAt.put(source, new NotificationRead(scope, now));
            try { NotificationReplay.rememberBody(inbox.directory(), source, scope, now); }
            catch (IOException unavailable) { System.err.println("Could not save notification body coverage."); }
            updateNotificationReplayStatus();
        }
        if (!passesToastContext(message)) return;
        apply(() -> {
            var result = inbox.capture(message);
            if (!result.added()) return;
            render(selected);
            setNotificationStatus("系统通知已接入\n本次最近收录 · " + message.channel().label + " · " + date(System.currentTimeMillis()), true);
            if (result.changed() && inbox.rule().notifyChanges()) notice("截止时间已更新", inbox.item(result.id()).title());
            reminders();
        });
    }

    private boolean passesToastContext(DesktopInbox.Input message) {
        // A Windows toast has a display label but no group identity. Scoped captures use the chat reader.
        if (!toastScope(inbox.rule(), message.channel().source)) return false;
        if (ChatGroups.supports(message.channel().source)) {
            var candidate = Intake.parse(message.channel().source, message.origin(), message.body(), message.time(), zone, null);
            boolean learned = !HomeworkPatterns.question(message.body()) && inbox.homeworkPatterns().recognizes(message.body());
            boolean homework = candidate != null && candidate.kind() == Kind.HOMEWORK
                    || learned && (candidate == null || candidate.kind() == Kind.OTHER);
            if (homework && message.channel() == Channel.QQ && inbox.rule().currentQqCourses()) return false;
            String course = chatSettings.get(Channel.QQ).course(inbox.rule());
            if (homework && ((!HomeworkPatterns.announcement(message.body()) && !learned)
                    || Instant.ofEpochMilli(message.time()).atZone(zone).toLocalDate().isBefore(LocalDate.now(zone).minusMonths(4))
                    || !ChatHistory.groupMatchesCourse(message.channel(), message.origin(), course))) return false;
        }
        return true;
    }

    static boolean toastScope(Rule rule, Source source) {
        if (!NotificationReplay.SOURCES.contains(source)) return false;
        var range = rule.forSource(source);
        return range.sources().contains(source) && !range.kinds().isEmpty() && rule.groups(source).isEmpty()
                && !rule.hasExclusiveChatScope(source)
                && !(source == Source.QQ && rule.currentQqCourses() && range.kinds().equals(EnumSet.of(Kind.HOMEWORK)));
    }

    private void queueNotificationReplay(Map<Source, String> changed, Rule proposed) {
        if (!notificationAllowed && !notifications.running()) return;
        changed.forEach((source, scope) -> {
            if (toastScope(proposed, source)) waitingNotificationReplay.put(source, scope);
        });
        startNotificationReplay();
    }

    private void startNotificationReplay() {
        if (!notificationAllowed || !runningNotificationReplay.isEmpty()) return;
        Rule current = inbox.rule();
        waitingNotificationReplay.entrySet().removeIf(entry -> !toastScope(current, entry.getKey())
                || !entry.getValue().equals(NotificationReplay.scope(current, entry.getKey())));
        if (waitingNotificationReplay.isEmpty()) return;
        var requested = Map.copyOf(waitingNotificationReplay);
        waitingNotificationReplay.clear();
        runningNotificationReplay = requested;
        int attempt = notificationAttempt;
        updateNotificationReplayStatus();
        new SwingWorker<WindowsNotifications.Snapshot, Void>() {
            @Override protected WindowsNotifications.Snapshot doInBackground() throws Exception {
                return WindowsNotifications.snapshot(requested.keySet());
            }

            @Override protected void done() {
                runningNotificationReplay = Map.of();
                if (!frame.isDisplayable()) return;
                try {
                    if (attempt != notificationAttempt || !notificationAllowed) return;
                    WindowsNotifications.Snapshot snapshot;
                    try { snapshot = get(); }
                    catch (ExecutionException unavailable) { snapshot = WindowsNotifications.Snapshot.UNAVAILABLE; }
                    settleNotificationReplay(requested, snapshot);
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                } catch (IOException unavailable) {
                    System.err.println("Could not save notification replay coverage.");
                } finally {
                    updateNotificationReplayStatus();
                    startNotificationReplay();
                }
            }
        }.execute();
    }

    Map<Source, NotificationReplay.Check> settleNotificationReplay(Map<Source, String> requested, WindowsNotifications.Snapshot snapshot) throws IOException {
        var live = new EnumMap<Source, String>(Source.class);
        var rule = inbox.rule();
        requested.forEach((source, scope) -> {
            if (toastScope(rule, source) && scope.equals(NotificationReplay.scope(rule, source))) live.put(source, scope);
        });
        if (live.isEmpty()) return Map.of();
        var messages = snapshot.available() ? snapshot.messages().stream().filter(message -> live.containsKey(message.channel().source)).toList()
                : List.<DesktopInbox.Input>of();
        var accepted = messages.stream().filter(this::passesToastContext)
                .sorted(java.util.Comparator.comparingLong(DesktopInbox.Input::time)).toList();
        var saved = inbox.capture(accepted);
        var added = new EnumMap<Source, Integer>(Source.class);
        var refs = new EnumMap<Source, List<AgendaSelection.Ref>>(Source.class);
        for (int index = 0; index < saved.size(); index++) {
            var result = saved.get(index);
            var source = accepted.get(index).channel().source;
            if (result.added()) added.merge(source, 1, Integer::sum);
            if (!result.refs().isEmpty()) refs.computeIfAbsent(source, ignored -> new ArrayList<>()).addAll(result.refs());
        }
        long now = System.currentTimeMillis();
        var checks = new EnumMap<Source, NotificationReplay.Check>(Source.class);
        for (var entry : live.entrySet()) {
            var source = entry.getKey();
            int readable = (int) messages.stream().filter(message -> message.channel().source == source).count();
            var outcome = !snapshot.available() ? NotificationReplay.Outcome.UNAVAILABLE
                    : snapshot.partial().contains(source) ? NotificationReplay.Outcome.PARTIAL : NotificationReplay.Outcome.CHECKED;
            var check = new NotificationReplay.Check(entry.getValue(), now, outcome,
                    new NotificationReplay.Count(readable, added.getOrDefault(source, 0)), refs.getOrDefault(source, List.of()));
            NotificationReplay.remember(inbox.directory(), source, check);
            checks.put(source, check);
        }
        if (saved.stream().anyMatch(result -> result.added() || result.changed())) {
            render(selected);
            reminders();
        }
        refreshSourceStatistics();
        return checks;
    }

    NotificationReplay.Check settleApplicationReplay(NotificationReplay.NamedRequest request,
                                                       WindowsNotifications.AppSnapshot snapshot) throws IOException {
        var bindings = applicationNotices.bindings();
        var named = request.named();
        if (named.source() != Source.APP || !request.matches(inbox.rule(), bindings)) return null;
        var opened = inbox.itemRef(selected);
        var before = inbox.items();
        var check = snapshot.available() ? inbox.replayApplication(bindings.get(named.identity()), snapshot, named)
                : new NotificationReplay.Check(named.key(), System.currentTimeMillis(), NotificationReplay.Outcome.UNAVAILABLE,
                        NotificationReplay.Count.NONE);
        try { NotificationReplay.rememberApplication(inbox.directory(), request, check); }
        finally {
            if (!before.equals(inbox.items())) renderAfterNotification(opened);
            if (check.count().added() > 0) reminders();
            refreshSourceStatistics();
        }
        return check;
    }

    private void learnHomework() {
        if (learning || modelBusy || runningChat != null) return;
        var training = inbox.homeworkPatterns().training(inbox.homeworkCorpus(), inbox.syncedCutoffLabels());
        DesktopModel.Configuration configuration;
        try {
            applyLearnedPatterns(training.local());
            if (!training.request().usable() || System.currentTimeMillis() < nextLearning) return;
            configuration = model.configuration();
        } catch (Exception unavailable) { return; }
        if (!configuration.configured()) return;
        learning = true;
        new SwingWorker<HomeworkPatterns.Rules, Void>() {
            @Override protected HomeworkPatterns.Rules doInBackground() throws Exception { return model.learnHomework(configuration, training.request()); }
            @Override protected void done() {
                learning = false;
                if (!frame.isDisplayable()) return;
                try {
                    var learned = get();
                    if (inbox.homeworkPatterns().equals(training.local()) && inbox.homeworkCorpus().equals(training.observed())) {
                        applyLearnedPatterns(training.finish(learned));
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (Exception unavailable) {
                    nextLearning = System.currentTimeMillis() + 2 * 60_000;
                }
            }
        }.execute();
    }

    private void applyLearnedPatterns(HomeworkPatterns.Rules learned) throws Exception {
        var previous = inbox.homeworkPatterns();
        if (previous.equals(learned)) return;
        inbox.saveHomeworkPatterns(learned);
        render(selected);
        updateLearnedStatus();
        updateChatStatuses();
        queueNotificationReplay(NotificationReplay.learnedHomework(inbox.rule(), previous, learned), inbox.rule());
        if (!learned.timing().equals(previous.timing())) reminders();
    }

    private void updateLearnedStatus() {
        int count = inbox.homeworkPatterns().count();
        learnedStatus.setText(count == 0 ? "连接模型后会从已核对的通知学习" : "已保存 " + count + " 条通知规则");
    }

    private void manageChat(Channel chat) {
        var routes = inbox.rule().chatRoutes(chat.source);
        if (routes.isEmpty()) {
            var form = SettingsView.form();
            add(form, label("当前汇入规则尚未加入" + chat.label + "。", BODY_SIZE, INK, false), 0);
            if (SettingsView.dialog(settingsOwner(), chat.label + "群聊", form, 1, "关闭", "设置汇入") == 1) draft();
            return;
        }
        ChatSettings settings = chatSettings.get(chat);
        Rule rule = routes.getFirst();
        var saved = settings.coverage(rule, inbox.rule().forSource(chat.source));
        String course = settings.course(rule);
        CourseRoster roster = currentCourseRoster(rule);
        boolean current = saved.plan() != null && saved.plan().matches(rule, course, roster);
        boolean recheck = current && saved.newHomeworkShapes(rule, inbox.homeworkPatterns());
        long last = current ? saved.checkedAt() : 0;
        var groups = new ArrayList<String>();
        for (String requested : rule.groups(chat.source)) {
            String key = ChatGroups.key(requested);
            String title = saved.bindings().get(key);
            if (saved.ambiguous().contains(key)) groups.add(requested + " · 有同名或多个匹配");
            else if (title != null && saved.missing().contains(key)) groups.add(title + " · 等待重新核对");
            else if (title != null) groups.add(title + " · 曾从客户端确认");
            else groups.add(requested + " · 等待客户端确认");
        }
        if (rule.currentQqCourses() && current && roster != null) {
            groups.addAll(new java.util.TreeSet<>(saved.bindings().values()));
            if (!saved.ambiguous().isEmpty()) groups.add("部分课程找到多个群，等待明确匹配。");
        }
        for (var extra : routes.subList(1, routes.size())) {
            var coverage = settings.coverage(extra, inbox.rule().forSource(chat.source));
            groups.add(String.join("、", extra.groups(chat.source)) + " · "
                    + (coverage.checkedAt() > 0 ? "上次补查 " + date(coverage.checkedAt()) : "等待补查"));
        }
        String info = "系统通知在后台汇入。聊天历史由你主动补收，搜索过程会在客户端显示。"
                + (rule.kinds().contains(Kind.HOMEWORK) ? "\n首次作业补查覆盖最近 4 个月，之后接着上一次完整补查继续。" : "")
                + (!course.isBlank() ? "\nQQ 作业课程 · " + course : "")
                + (rule.currentQqCourses() ? roster == null ? "\n等待从国科大在线核对本学期课程目录。" : "\n核对学期 · " + roster.term() : "")
                + (groups.isEmpty() ? "" : "\n" + String.join("\n", groups))
                + (current && saved.newest() > 0 ? "\n最近收录的消息时间 · " + date(saved.newest()) : "")
                + (recheck ? "\n已学到新作业样式，等待重新补查。" : "")
                + (current && !recheck && saved.coveredThrough() != null ? "\n最近一次完整的作业补查 · " + saved.coveredThrough() : "")
                + (current && saved.state().equals("NOT_OPEN") ? "\n等待 " + chat.label + " 主窗口打开" : "")
                + (current && saved.state().equals("LOGIN_REQUIRED") ? "\n等待在 " + chat.label + " 登录" : "")
                + (current && saved.wechatCoverage() != null ? "\n" + saved.wechatCoverage().summary() : "")
                + (last > 0 ? "\n上次补查 · " + date(last) : "");
        boolean legacyCourse = chat == Channel.QQ && rule.groups(chat.source).isEmpty() && !rule.currentQqCourses();
        var form = SettingsView.form();
        var coverage = wrapped(info, SURFACE);
        coverage.setColumns(38);
        add(form, coverage, 0);
        int choice = SettingsView.dialog(settingsOwner(), chat.label + "群聊同步", form, -1, "关闭",
                legacyCourse ? "修改作业课程" : chat == Channel.QQ ? "调整汇入" : "查看旧识别", "补收聊天历史");
        if (choice == 2) requestChatHistory(chat);
        if (choice == 1 && legacyCourse) editQqCourse(settings);
        if (choice == 1 && chat == Channel.QQ && !legacyCourse) draft();
        if (choice == 1 && chat == Channel.WECHAT) previousWechatRecognition(inbox.previousWechatRecognition());
    }

    private void requestChatHistory(Channel chat) {
        requestChatHistory(chat, null);
    }

    private void requestChatHistory(Channel chat, Rule selected) {
        requestChatHistory(chat, selected, null);
    }

    private void requestChatHistory(Channel chat, Rule selected, String resultSource) {
        requestChatHistory(chat, selected, resultSource, null);
    }

    private void requestChatHistory(Channel chat, Rule selected, String resultSource, Consumer<String> feedback) {
        requestChatHistory(chat, selected, resultSource, feedback, false);
    }

    private void chooseChatHistory(Channel chat, boolean full, Consumer<String> feedback) {
        var routes = inbox.rule().chatRoutes(chat.source);
        if (routes.isEmpty()) { manageChat(chat); return; }
        if (routes.size() == 1) { requestChatHistory(chat, routes.getFirst(), null, feedback, full); return; }
        var ranges = routes.stream().map(route -> SourceCoverage.chatRange(route, chat.source)).toArray();
        var range = JOptionPane.showInputDialog(frame, "选择要补查的汇入范围。", chat.label + "聊天历史",
                JOptionPane.PLAIN_MESSAGE, null, ranges, ranges[0]);
        if (range != null) requestChatHistory(chat, routes.get(java.util.Arrays.asList(ranges).indexOf(range)), null, feedback, full);
    }

    private void requestChatHistory(Channel chat, Rule selected, String resultSource, Consumer<String> feedback, boolean full) {
        if (selected != null && !inbox.rule().chatRoutes(chat.source).contains(selected)) {
            sourceActionStatus(feedback, "群聊范围已更新，请从来源页继续。");
            if (connectionsWindow != null) connectionsWindow.dispose();
            return;
        }
        if (feedback != null && selected != null && selected.currentQqCourses() && currentCourseRoster(selected) == null) {
            feedback.accept("还没读到本学期课程。请先登录国科大在线，待课程同步后再补收 QQ。");
            return;
        }
        var details = new ArrayList<Object>();
        if (selected != null) {
            var range = area(SourceCoverage.chatRange(selected, chat.source), 3);
            range.setColumns(36);
            range.setEditable(false);
            details.add(scroll(range));
            if (selected.kinds().contains(Kind.HOMEWORK)) {
                var today = LocalDate.now(zone);
                var previous = chatSettings.get(chat).coverage(selected, inbox.rule().forSource(chat.source));
                details.add("作业日期范围 · " + ChatHistory.homeworkStart(today, full ? null : previous.coveredThrough()) + " 至 " + today);
            }
        }
        details.add("EasyDDL将在客户端搜索聊天记录，操作会显示在屏幕上。");
        if (feedback != null) feedback.accept("等待你确认是否补收聊天历史。");
        if (ask(chat.label + "聊天历史", details.toArray(), "开始补收")) {
            syncChat(chat, selected, resultSource, feedback, full);
        } else if (feedback != null) feedback.accept("未开始补收。");
    }

    private void editQqCourse(ChatSettings settings) {
        JTextField field = new JTextField(settings.course, 24);
        var form = SettingsView.form();
        var hint = wrapped("填写本学期课程或群名的一部分，EasyDDL 会在 QQ 群名册中匹配。留空可从所有 QQ 群补收作业。", SURFACE);
        hint.setColumns(34);
        add(form, hint, SPACING_MEDIUM);
        SettingsView.addField(form, "课程或群名", field);
        if (SettingsView.dialog(settingsOwner(), "QQ 作业课程", form, 1, "取消", "保存") != 1) return;
        String value = field.getText().strip();
        if (value.length() > 60 || value.codePoints().anyMatch(Character::isISOControl)) {
            error("请使用 60 字以内的课程或群名。");
            return;
        }
        apply(() -> {
            settings.setCourse(value);
            status.setText("QQ 作业课程范围已保存。");
            updateChatStatuses();
        });
    }

    private void updateChatStatuses() {
        refreshSourceStatistics();
        deviceSync.refreshSources();
    }

    private enum ChatRecovery {
        NONE, OPEN;

        static ChatRecovery from(ChatHistory.Saved saved) { return saved.needsClient() ? OPEN : NONE; }

        String caption(Channel chat) { return chatOpenLabel(chat); }
    }

    private record ChatStatus(List<String> lines, ChatRecovery recovery) {}

    private ChatStatus chatStatus(Channel chat, Rule rule, Rule base) {
        var settings = chatSettings.get(chat);
        var saved = settings.coverage(rule, base);
        String course = settings.course(rule);
        CourseRoster roster = currentCourseRoster(rule);
        boolean current = saved.plan() != null && saved.plan().matches(rule, course, roster);
        var learned = inbox.homeworkPatterns();
        boolean recheck = current && saved.newHomeworkShapes(rule, learned);
        boolean running = runningChat == chat && rule.equals(runningChatRule);
        var recovery = current && !running ? ChatRecovery.from(saved) : ChatRecovery.NONE;
        var lines = new ArrayList<String>();
        if (running) lines.add("正在补查群聊");
        else if (recovery == ChatRecovery.OPEN) lines.add(chatProblem(saved.state()));
        else if (recheck) lines.add("已学到新作业样式 · 可补查历史消息");
        else if (settings.failed) lines.add("群聊补查失败 · 可重试");
        else if (current && !saved.state().isEmpty() && !saved.state().equals("DONE")) lines.add(chatProblem(saved.state()));
        else lines.add("聊天历史 · 按需补收");
        if (current) {
            if (saved.checkedAt() > 0) lines.add("上次检查 " + date(saved.checkedAt())
                    + (saved.checkedGroups() >= 0 ? " · " + saved.checkedGroups() + " 个群" : "")
                    + (saved.lastPartial() ? " · 部分历史待核对" : ""));
            if (saved.wechatCoverage() != null) lines.add(saved.wechatCoverage().summary());
            if (!recheck && saved.pass() != null) lines.add("本轮已核对 " + saved.pass().finished() + "/" + saved.pass().depths().size() + " 个关键词");
            if (!recheck && saved.coveredThrough() != null) lines.add("最近完整补查 " + saved.coveredThrough() + " · 作业近 4 个月");
        } else if (!running) lines.add("当前范围尚无补查记录");
        if (rule.currentQqCourses()) lines.add(roster == null ? "等待国科大在线课程目录" : roster.term() + " · 自动匹配课程群"
                + (current ? " · 已确认 " + saved.bindings().size() + " 个" : ""));
        return new ChatStatus(lines, recovery);
    }

    private static String chatOpenLabel(Channel chat) { return chat == Channel.QQ ? "打开 QQ" : "打开微信"; }

    private void openChatClient(Channel chat) {
        openChatClient(chat, null);
    }

    private void openChatClient(Channel chat, Consumer<String> feedback) {
        var settings = chatSettings.get(chat);
        if (feedback != null) feedback.accept("正在打开" + chat.label + "…");
        if (settings.opening) return;
        settings.opening = true;
        updateChatStatuses();
        new SwingWorker<WindowsBridge.ChatOpen, Void>() {
            @Override protected WindowsBridge.ChatOpen doInBackground() throws Exception { return WindowsBridge.openChat(chat); }

            @Override protected void done() {
                settings.opening = false;
                if (!frame.isDisplayable()) return;
                try {
                    switch (get()) {
                        case STARTED -> sourceActionStatus(feedback, "已请求打开" + chat.label + "。");
                        case NOT_FOUND -> sourceActionError(feedback, "Windows 开始菜单中找不到可用的" + chat.label + "入口。请先打开电脑版客户端，再回到 EasyDDL 补收。");
                        case FAILED -> sourceActionError(feedback, "暂时无法打开" + chat.label + "。可以从 Windows 开始菜单启动客户端。");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException unavailable) {
                    sourceActionError(feedback, "暂时无法打开" + chat.label + "。可以从 Windows 开始菜单启动客户端。");
                } finally {
                    updateChatStatuses();
                }
            }
        }.execute();
    }

    private void sourceActionStatus(Consumer<String> feedback, String message) {
        status.setText(message);
        if (feedback != null) feedback.accept(message);
    }

    private void sourceActionError(Consumer<String> feedback, String message) {
        if (feedback == null) error(message);
        else sourceActionStatus(feedback, message);
    }

    private static String chatProblem(String state) {
        return switch (state) {
            case "NOT_OPEN" -> "打开对应的电脑版客户端后继续";
            case "LOGIN_REQUIRED" -> "在对应的电脑版客户端登录后继续";
            case "BUSY" -> "等待电脑空闲";
            case "OCR_UNAVAILABLE" -> "本机缺少中文文字识别组件";
            case "CLIPBOARD_UNAVAILABLE" -> "暂时无法保护剪贴板内容 · 可重试";
            case "FOCUS" -> "客户端需要切到前台";
            case "INTERRUPTED" -> "补查已中断 · 进度可继续";
            case "GROUPS_UNAVAILABLE" -> "等待 QQ 主窗口提供群聊名册";
            case "COURSE_NOT_FOUND" -> "QQ 群名册尚未匹配课程";
            case "GROUP_SCOPE_PENDING" -> "指定群聊等待核对";
            case "SEARCH_UNAVAILABLE" -> "客户端搜索暂不可用 · 可重试";
            default -> "群聊补查失败 · 可重试";
        };
    }

    private void syncChat(Channel chat, Rule requestedRoute, String resultSource, Consumer<String> feedback, boolean full) {
        if (runningChat != null) {
            sourceActionStatus(feedback, "已有群聊正在补查，请稍后重试。");
            return;
        }
        Rule base = inbox.rule().forSource(chat.source);
        ChatSettings settings = chatSettings.get(chat);
        var learned = inbox.homeworkPatterns();
        var next = inbox.rule().chatRoutes(chat.source).stream().filter(route -> requestedRoute == null || route.equals(requestedRoute))
                .map(route -> new ChatCheck(route, settings.fileFor(route, base),
                        settings.coverage(route, base), settings.course(route), currentCourseRoster(route)))
                .min(java.util.Comparator.comparingLong(check -> check.saved().checkedAt())).orElse(null);
        if (next == null) {
            if (requestedRoute != null) sourceActionStatus(feedback, "群聊范围已更新，请从来源页继续。");
            return;
        }
        Rule current = next.rule();
        var saved = next.saved();
        runningChat = chat;
        runningChatRule = current;
        settings.failed = false;
        updateChatStatuses();
        sourceActionStatus(feedback, "正在查找" + chat.label + "群消息…");
        new SwingWorker<ChatHistory.Scan, Void>() {
            @Override protected ChatHistory.Scan doInBackground() throws Exception {
                return ChatHistory.sync(model, chat, current, next.course(), next.roster(), zone, saved, learned,
                        false, !current.equals(base), full);
            }

            @Override protected void done() {
                runningChat = null;
                runningChatRule = null;
                if (!frame.isDisplayable()) return;
                try {
                    ChatHistory.Scan scan = get();
                    var updated = scan.progress();
                    if (!inbox.rule().chatRoutes(chat.source).contains(current)
                            || !updated.plan().matches(current, settings.course(current), currentCourseRoster(current))
                            || !updated.plan().currentLearning(current, inbox.homeworkPatterns())) {
                        if (feedback != null) feedback.accept("群聊范围已变化，请重新补收这条规则。");
                        return;
                    }
                    // Use the new group evidence while keeping the saved cursor at the last successful import.
                    var results = inbox.captureChatHistory(scan.messages(), next.path(), updated);
                    IntakeFeedback.observe(inbox.directory(), scan.feedback(), System.currentTimeMillis());
                    long imported = results.stream().filter(DesktopInbox.Result::added).count();
                    if (!updated.equals(saved)) {
                        settings.record(next.path(), updated);
                    }
                    if (imported > 0) render(selected);
                    String summary = switch (scan.state()) {
                        case "DONE" -> "补收"
                                + " · 检查 " + scan.groups() + " 个群 · 收录 " + imported + " 条"
                                + (scan.partial() ? " · 部分历史未覆盖" : "");
                        default -> chatProblem(scan.state());
                    };
                    sourceActionStatus(feedback, chat.label + " · " + summary);
                    if (imported > 0) reminders();
                    if (resultSource != null && imported > 0) {
                        var refs = results.stream().flatMap(result -> result.refs().stream()).toList();
                        if (!refs.isEmpty()) SwingUtilities.invokeLater(() -> showRecoveryResults(resultSource, summary, refs));
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException | IOException failure) {
                    settings.failed = true;
                    sourceActionStatus(feedback, chat.label + "群聊补收失败，可重试。");
                } finally {
                    updateChatStatuses();
                }
            }
        }.execute();
    }

    private void showRecoveryResults(String source, String summary, List<AgendaSelection.Ref> refs) {
        if (!frame.isDisplayable()) return;
        Object[] actions = {AgendaSelection.VIEW_RECOVERED, "关闭"};
        if (JOptionPane.showOptionDialog(frame, summary, source + " · " + SourceCoverage.HEADING,
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, actions, actions[1]) == 0 && !showRecovered(refs)) {
            status.setText(AgendaSelection.RECOVERED_MISSING);
        }
    }

    private CourseRoster currentCourseRoster(Rule rule) {
        return rule.usesAutomaticQqCourses() ? CourseRoster.read(inbox.directory(), System.currentTimeMillis()) : null;
    }

    private record ChatCheck(Rule rule, Path path, ChatHistory.Saved saved, String course, CourseRoster roster) {}

    private static final class ChatSettings {
        private final Path planFile;
        private final Path courseFile;
        private ChatHistory.Saved saved;
        private final java.util.Map<Path, ChatHistory.Saved> extraCoverage = new java.util.HashMap<>();
        private boolean failed;
        private boolean opening;
        private String course = "";

        ChatSettings(Path directory, Channel chat) {
            planFile = ChatHistory.historyFile(directory, chat.source);
            courseFile = chat == Channel.QQ ? directory.resolve("qq-homework-course.txt") : null;
            saved = ChatHistory.read(planFile);
            if (courseFile != null) {
                try { course = Files.readString(courseFile).strip(); } catch (IOException ignored) {}
            }
        }

        String course(Rule rule) { return rule.kinds().contains(Kind.HOMEWORK) && rule.groups(Source.QQ).isEmpty() && !rule.currentQqCourses() ? course : ""; }

        Path fileFor(Rule route, Rule base) {
            return ChatHistory.coverageFile(planFile, route, base);
        }

        ChatHistory.Saved coverage(Rule route, Rule base) {
            Path file = fileFor(route, base);
            return file.equals(planFile) ? saved : extraCoverage.computeIfAbsent(file, ChatHistory::read);
        }

        void record(Path file, ChatHistory.Saved value) throws IOException {
            ChatHistory.save(file, value);
            if (file.equals(planFile)) saved = value;
            else extraCoverage.put(file, value);
        }

        void setCourse(String value) throws IOException {
            Files.writeString(courseFile, value);
            course = value;
        }

    }

    private void setNotificationStatus(String text, boolean active) {
        notificationState.setText(text);
        notificationState.setForeground(active ? GREEN : MUTED);
        notificationButton.setText(active ? "暂停系统通知" : "开启系统通知");
        updateNotificationReplayStatus();
        deviceSync.refreshSources();
    }

    private String notificationReplayDetail(Rule rule, Source source) {
        String scope = NotificationReplay.scope(rule, source);
        if (notificationAllowed && (scope.equals(waitingNotificationReplay.get(source)) || scope.equals(runningNotificationReplay.get(source)))) {
            return "正在补查系统保留的通知";
        }
        var saved = NotificationReplay.checkedCoverage(inbox.directory(), rule, source);
        var previous = saved == null ? null : saved.latest();
        String result = previous == null ? "" : previous.describe(this::date);
        long read = toastScope(rule, source) ? lastNotificationBody(rule, source, saved) : 0;
        if (read == 0) return result;
        String body = "最近读到正文 · " + date(read);
        return result.isEmpty() ? body : body + "\n" + result;
    }

    private String applicationReplayDetail(SourceCoverage.Named named) {
        String originals = SourceCoverage.retained(inbox.recentSourceOriginal(named), this::date);
        if (named.kind() != null) return originals;
        var request = NotificationReplay.NamedRequest.begin(named, inbox.rule(), applicationNotices.bindings(), System.currentTimeMillis());
        var saved = applicationCoverage(request);
        if (saved == null) return originals;
        var lines = new ArrayList<String>();
        if (saved.lastBodyReadAt() > 0) lines.add("最近读到正文 · " + date(saved.lastBodyReadAt()));
        if (saved.latest() != null) lines.add(saved.latest().describe(this::date));
        lines.add(originals);
        return String.join("\n", lines);
    }

    private NotificationReplay.Coverage applicationCoverage(NotificationReplay.NamedRequest request) {
        if (request == null) return null;
        var saved = NotificationReplay.checkedApplication(inbox.directory(), request);
        var live = applicationReadAt.get(request.named().identity());
        if (live == null || !live.scope().equals(request.scope())
                || saved != null && live.at() <= saved.lastBodyReadAt()) return saved;
        return new NotificationReplay.Coverage(saved == null ? null : saved.latest(), live.at());
    }

    private long lastNotificationBody(Rule rule, Source source, NotificationReplay.Coverage saved) {
        var live = notificationReadAt.get(source);
        long current = live != null && live.scope().equals(NotificationReplay.scope(rule, source)) ? live.at() : 0;
        return saved == null ? current : Math.max(current, saved.lastBodyReadAt());
    }

    private String notificationReplayDetails(Rule rule) {
        var details = new ArrayList<String>();
        for (var source : NotificationReplay.SOURCES) {
            String detail = notificationReplayDetail(rule, source);
            if (!detail.isEmpty()) details.add(source.label + " · " + detail);
        }
        return String.join("\n", details);
    }

    private void updateNotificationReplayStatus() {
        refreshSourceStatistics();
        if (settingsWindow == null || !settingsWindow.isDisplayable()) return;
        String text = notificationReplayDetails(inbox.rule());
        notificationReplayState.setText(text);
        notificationReplayState.setVisible(!text.isEmpty());
    }

    private void openChaoxing() {
        String prompt = inbox.rule().courseHomework() ? "选择课程平台。登录后会自动收录可提交的作业。" : "选择要查看的课程平台。";
        var available = readyCourseProviders();
        var provider = available.isEmpty() ? chooseCourse(prompt) : chooseCourse(prompt, available);
        if (provider != null) launchChaoxing(provider, false);
    }

    private Provider chooseCourse(String prompt) {
        return chooseCourse(prompt, Provider.activeProviders());
    }

    private Provider chooseCourse(String prompt, List<Provider> providers) {
        if (providers.size() == 1) return providers.getFirst();
        var platforms = new ArrayList<String>();
        for (var provider : providers) platforms.add(provider.label);
        platforms.add("取消");
        int choice = JOptionPane.showOptionDialog(frame, prompt, "连接课程平台",
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, platforms.toArray(), platforms.getFirst());
        return choice < 0 || choice >= providers.size() ? null : providers.get(choice);
    }

    private void openCourseWindow() {
        var available = readyCourseProviders();
        var known = available.stream().filter(provider -> courseSync.snapshot(provider) != null).toList();
        if (available.size() == 1) launchChaoxing(available.getFirst(), false);
        else if (known.size() == 1) launchChaoxing(known.getFirst(), false);
        else openChaoxing();
    }

    private void addCourseHomework(IntakeConnections.Course course) {
        if (course == IntakeConnections.Course.CHAOXING && !Provider.CHAOXING.core().active()) {
            if (workspace.is(WorkbenchPages.Page.INTAKE)) intakePage.feedback(IntakeConnections.CHAOXING_PAUSED, false);
            else status.setText(IntakeConnections.CHAOXING_PAUSED);
            return;
        }
        if (course == IntakeConnections.Course.CHOOSE) {
            var provider = chooseCourse("选择要持续汇入作业的平台。登录后会自动检查作业。");
            if (provider == null) return;
            course = IntakeConnections.Course.valueOf(provider.name());
        }
        var plan = InstructionPlan.local(IntakeConnections.courseAdditionInstruction(course), inbox.ruleSnapshot());
        applyIntakePlan(plan, plan.prepare(), course);
    }

    private void openAddedCourse(IntakeConnections.Course course) {
        switch (course) {
            case UCAS -> launchChaoxing(Provider.UCAS, courseSync.canResume(Provider.UCAS));
            case CHAOXING -> launchChaoxing(Provider.CHAOXING, courseSync.canResume(Provider.CHAOXING));
            case CHOOSE -> openCourseWindow();
            case NONE -> { }
        }
    }

    private Set<String> reviewCourses(Provider provider) {
        var rule = inbox.rule();
        if (rule.courseHomework(provider.core())) return Set.of();
        long now = System.currentTimeMillis();
        var targets = new java.util.HashSet<>(inbox.reviewCourses(provider.core(), now));
        if (provider == Provider.UCAS && rule.courseCatalogOnly(provider.core())) {
            var roster = CourseRoster.read(inbox.directory(), now);
            CourseReview.addCurrentTargets(targets, inbox.reviewChatCourseNotices(verifiedCourseGroups(roster), now));
        }
        return Set.copyOf(targets);
    }

    private Map<String, String> verifiedCourseGroups(CourseRoster roster) {
        var rule = inbox.rule();
        return ChatHistory.verifiedCourseGroups(rule, roster,
                (source, route) -> chatSettings.get(Channel.valueOf(source.name())).coverage(route, rule.forSource(source)));
    }

    private boolean needsCourse(Provider provider) {
        return tracksCourseAssignments(provider) || inbox.rule().courseCatalogOnly(provider.core());
    }

    private boolean tracksCourseAssignments(Provider provider) {
        return inbox.rule().courseHomework(provider.core()) || !reviewCourses(provider).isEmpty();
    }

    private List<Provider> readyCourseProviders() { return Provider.activeProviders().stream().filter(this::needsCourse).toList(); }

    private String courseScope(Provider provider) { return CourseReview.scope(inbox.rule(), provider.core(), reviewCourses(provider)); }

    private void queueReturnReview(AgendaSelection.Ref ref, String key, Provider provider) throws IOException {
        if (!frame.isDisplayable()) return;
        var item = returnedWork(ref, key, provider);
        long now = System.currentTimeMillis();
        if (item == null || returnReviewClass(item, provider, now) == null) return;
        pendingCourseReceipts.add(ref, key, now, true);
        refreshCourses(false);
    }

    private boolean queueSubmittedReview(AgendaSelection.Ref ref, String key, long sentAt) {
        if (ref == null || key == null) return false;
        try {
            pendingCourseReceipts.addSubmission(ref, key, sentAt);
            return true;
        } catch (IOException unavailable) {
            SwingUtilities.invokeLater(() -> status.setText("本次提交的后续核对暂时无法保存。"));
            return false;
        }
    }

    private String returnReviewClass(Item item, Provider provider, long now) {
        String course = CourseReview.target(provider.core(), item.link(), item.updated(), item.due(), CourseReview.cutoff(now, zone));
        return course != null && course.contains("/") ? course : null;
    }

    private boolean startReturnReview(long now) throws IOException {
        for (var request : pendingCourseReceipts.ordered()) {
            if (request.earliest() > now) break;
            var ref = request.work().ref();
            var remembered = inbox.rememberedItem(ref);
            var provider = remembered == null ? null : Provider.forAssignment(remembered.link());
            if (provider != null && !provider.core().active()) continue;
            var item = returnedWork(ref, request.key(), provider);
            String course = item == null ? null : returnReviewClass(item, provider, now);
            String currentKey = item == null ? null : CourseLinks.assignmentKey(item.link());
            if (course == null || request.expired(now) || request.submittedOnly()
                    && CourseLinks.assignmentMatch(request.key(), currentKey) != 2
                    && !CourseLinks.issuedAnswerOf(request.key(), currentKey)) {
                pendingCourseReceipts.finish(request, true, now);
                continue;
            }
            var prior = request.submittedOnly() ? CourseChecks.exactReceipt(inbox.directory(), provider.core(), request.key(), now, zone)
                    : CourseChecks.detail(inbox.directory(), provider.core(), item.link(), now, zone, null).receipt();
            if (request.accepts(prior)
                    && (prior.status() != CourseChecks.Status.SUBMITTED || item.submitted())
                    && (!prior.reopens() || !item.submitted())) {
                pendingCourseReceipts.finish(request, true, now);
                continue;
            }
            if (!courseSync.canResume(provider) || chaoxing.assignmentOpen(provider)) continue;
            var run = new ReturnReview(request, provider, course, CourseProgress.scope(inbox.rule(), provider.core()));
            try {
                if (!chaoxing.open(inbox.directory(), provider, true, false, true, Set.of(course), null, List.of(),
                        new ChaoxingConnect.Observer() {
                    @Override public void scan(ChaoxingConnect.Scan scan) {
                        SwingUtilities.invokeLater(() -> {
                            if (!currentReturnReview(run) || !scan.statusOnly()) return;
                            var checked = scan.classRead();
                            if (checked != null && checked.target().course().equals(run.course)) run.coverage.add(checked);
                        });
                    }
                    @Override public void report(ChaoxingConnect.Report report) {
                        if (report.scanned() > 0) SwingUtilities.invokeLater(() -> apply(() -> saveReturnReview(run)));
                    }
                    @Override public void state(ChaoxingConnect.State state) {
                        if (state == ChaoxingConnect.State.LOGIN) SwingUtilities.invokeLater(() -> apply(() -> {
                            if (!currentReturnReview(run)) return;
                            courseSync.failed(provider, state, courseScope(provider), System.currentTimeMillis());
                            run.needsLogin = true;
                        }));
                    }
                    @Override public void closed() { SwingUtilities.invokeLater(() -> returnReviewClosed(run)); }
                })) return false;
            } catch (IOException unavailable) {
                pendingCourseReceipts.finish(request, false, now);
                continue;
            }
            returnReview = run;
            updateCourseStatus();
            return true;
        }
        return false;
    }

    private boolean currentReturnReview(ReturnReview run) {
        return returnReview == run && !run.cancelled && frame.isDisplayable() && courseSync.rememberLogin()
                && pendingCourseReceipts.current(run.request)
                && run.scope.equals(CourseProgress.scope(inbox.rule(), run.provider.core()));
    }

    private void saveReturnReview(ReturnReview run) throws IOException {
        if (!currentReturnReview(run) || run.received) return;
        var provider = run.provider.core();
        var rows = run.coverage.rows(new CourseBackfill.Target(provider, run.course));
        var proof = run.request.submittedOnly() ? CourseChecks.submittedRowReceipt(provider, run.request.key(), rows)
                : CourseChecks.rowReceipt(provider, run.request.key(), rows);
        if (proof == null) {
            if (run.request.submittedOnly()) return;
            var item = returnedWork(run.request.work().ref(), run.request.key(), run.provider);
            if (item != null) {
                long now = System.currentTimeMillis();
                String key = CourseLinks.assignmentKey(item.link());
                long checkedAt = CourseChecks.unconfirmedAt(provider, key, rows);
                if (checkedAt >= run.request.work().at()
                        && CourseChecks.recordUnconfirmed(inbox.directory(), provider, key, checkedAt, now, zone)) {
                    refreshCourseOpenActions(now);
                    render(selected);
                    status.setText("已核对正式作业列表，平台未提供明确的提交回执。");
                }
            }
            return;
        }
        if (!run.request.accepts(proof)) return;
        if (saveWorkReceipt(run.request.work().ref(), run.request.key(), run.provider, proof)) {
            pendingCourseReceipts.finish(run.request, true, System.currentTimeMillis());
            run.received = true;
        }
    }

    private void returnReviewClosed(ReturnReview run) {
        if (returnReview != run) return;
        boolean current = currentReturnReview(run);
        returnReview = null;
        if (!frame.isDisplayable()) return;
        if (current && !run.needsLogin && !run.received) apply(() -> pendingCourseReceipts.finish(run.request, false, System.currentTimeMillis()));
        var queued = queuedCourseWindow;
        queuedCourseWindow = null;
        if (queued == null) refreshCourses(false);
        else launchChaoxing(queued.provider(), false, queued.recovery(), queued.feedback());
        updateCourseStatus();
    }

    private void requestNoticeReview(CourseBackfill.Target target, boolean interactive) {
        if (courseRun != null && courseRun.notice != null && target.equals(courseRun.notice.target())
                && !courseRun.finished && !courseRun.cancelled) return;
        queuedNoticeReviews.merge(target, interactive, (first, second) -> first || second);
        startNoticeReview(System.currentTimeMillis());
    }

    private boolean startNoticeReview(long now) {
        if (courseRun != null || returnReview != null) return false;
        var queue = queuedNoticeReviews.entrySet().iterator();
        while (queue.hasNext()) {
            var next = queue.next();
            var target = next.getKey();
            var provider = Provider.valueOf(target.provider().name());
            boolean interactive = next.getValue();
            if (chaoxing.assignmentOpen(provider)) continue;
            queue.remove();
            if (!target.provider().active()) continue;
            var reviewed = reviewCourses(provider);
            if (!inbox.rule().courseHomework(target.provider()) && !CourseReview.includes(reviewed, target.course())
                    || !interactive && !courseSync.canResume(provider)) continue;
            var scope = CourseReview.scope(inbox.rule(), target.provider(), reviewed);
            var keys = inbox.courseNoticeKeys(target, verifiedCourseGroups(CourseRoster.read(inbox.directory(), now)), scope, now);
            if (keys.isEmpty()) continue;
            // A current-term target requires the exact course and class in the native course picker.
            var classes = Set.of("@" + target.course());
            var run = new CourseRun(provider, !interactive, CourseRecovery.NONE, inbox.rule(), reviewed, classes, new NoticeReview(target, keys));
            try {
                if (!chaoxing.open(inbox.directory(), provider, !interactive, false, true, classes, null, List.of(), noticeObserver(run))) continue;
            } catch (IOException unavailable) {
                apply(() -> courseNoticeChecks.record(keys.values(), CourseNoticeChecks.Result.INCOMPLETE, now));
                updateCourseStatus();
                continue;
            }
            courseRun = run;
            updateCourseStatus();
            return true;
        }
        return false;
    }

    private ChaoxingConnect.Observer noticeObserver(CourseRun run) {
        return new ChaoxingConnect.Observer() {
            @Override public void scan(ChaoxingConnect.Scan scan) {
                onCourseEvent(run, () -> {
                    var read = scan.classRead();
                    if (!scan.statusOnly() || scan.partial() || read == null || !read.target().equals(run.notice.target())) {
                        run.partial = true;
                    } else run.classCoverage.add(read);
                });
            }

            @Override public void report(ChaoxingConnect.Report report) {
                onCourseEvent(run, () -> {
                    run.finished = true;
                    long now = System.currentTimeMillis();
                    if (report.scanned() > 0) courseSync.connected(run.provider, run.scope, now);
                    saveNoticeReview(run, report.scanned() == 1 && report.total() == 1 && !report.partial() && !run.partial
                            && run.classCoverage.complete(run.notice.target()), now);
                    updateCourseStatus();
                });
            }

            @Override public void state(ChaoxingConnect.State state) {
                onCourseEvent(run, () -> {
                    run.finished = state != ChaoxingConnect.State.SCANNING;
                    if (!run.finished) {
                        run.noticeSettled = false;
                        run.partial = false;
                        run.storageFailed = false;
                        run.classCoverage.clear();
                    } else if (state == ChaoxingConnect.State.LOGIN) {
                        courseSync.failed(run.provider, state, run.scope, System.currentTimeMillis());
                    }
                    updateCourseStatus();
                });
            }

            @Override public void closed() { SwingUtilities.invokeLater(() -> courseClosed(run)); }
        };
    }

    private void saveNoticeReview(CourseRun run, boolean complete, long now) throws IOException {
        if (run.storageFailed || run.noticeSettled) return;
        var target = run.notice.target();
        var groups = verifiedCourseGroups(CourseRoster.read(inbox.directory(), now));
        var keys = inbox.courseNoticeKeys(target, groups, run.scope, now);
        keys.entrySet().removeIf(entry -> !entry.getValue().equals(run.notice.keys().get(entry.getKey())));
        if (!complete || keys.isEmpty()) {
            courseNoticeChecks.record(keys.values(), CourseNoticeChecks.Result.INCOMPLETE, now);
        } else {
            var rows = run.classCoverage.rows();
            var checked = inbox.reviewCourseNotices(rows, groups, keys.keySet());
            if (!checked.refs().isEmpty()) {
                inbox.recordCourseChecks(target.provider(), rows, now);
                refreshCourseOpenActions(now);
                var unbound = inbox.courseNoticeKeys(target, groups, run.scope, now);
                keys.keySet().retainAll(unbound.keySet());
                render(selected);
                reminders();
            }
            var outcomes = new LinkedHashMap<String, CourseNoticeChecks.Result>();
            keys.forEach((id, key) -> outcomes.put(key, checked.unconfirmed().contains(id)
                    ? CourseNoticeChecks.Result.STATUS_UNCONFIRMED : CourseNoticeChecks.Result.NO_UNIQUE_MATCH));
            courseNoticeChecks.record(outcomes, now);
        }
        run.noticeSettled = true;
    }

    private void refreshCourses(boolean requested) {
        if (!requested && allSources != null && allSources.hasCourses()) return;
        if (courseRun != null || returnReview != null) return;
        long now = System.currentTimeMillis();
        var available = readyCourseProviders();
        if (requested) {
            var homework = available.stream().filter(this::tracksCourseAssignments).toList();
            if (homework.isEmpty()) { addCourseHomework(IntakeConnections.Course.CHOOSE); return; }
            var selected = homework.size() == 1 ? homework.getFirst() : chooseCourse("选择要同步作业的平台。", homework);
            if (selected != null) launchChaoxing(selected, true);
            return;
        }
        if (now < courseRetryAfter) return;
        if (startNoticeReview(now)) return;
        try { if (startReturnReview(now)) return; }
        catch (IOException unavailable) { status.setText("待核对作业暂时无法保存。"); }
        var next = available.stream().filter(provider -> !chaoxing.assignmentOpen(provider)
                        && courseSync.nextCheck(provider, now, courseScope(provider)) <= now)
                .min(java.util.Comparator.comparingLong(provider -> courseSync.nextCheck(provider, now, courseScope(provider))));
        next.ifPresent(provider -> launchChaoxing(provider, true));
    }

    private void launchChaoxing(Provider provider, boolean background) {
        launchChaoxing(provider, background, CourseRecovery.NONE);
    }

    private void launchChaoxing(Provider provider, boolean background, CourseRecovery recovery) {
        launchChaoxing(provider, background, recovery, null);
    }

    private void launchChaoxing(Provider provider, boolean background, CourseRecovery recovery, Consumer<String> feedback) {
        if (!provider.core().active()) return;
        if (feedback != null) feedback.accept("正在打开" + provider.label + "登录页…");
        if (returnReview != null) {
            if (!background) {
                queuedCourseWindow = new CourseWindow(provider, recovery, feedback);
                returnReview.cancelled = true;
                chaoxing.interruptBackground();
            }
            return;
        }
        if (courseRun != null) {
            if (!background && courseRun.handedOff && courseRun.provider == provider) {
                sourceActionStatus(feedback, "已登录" + provider.label + "，正在后台同步。");
            } else if (!background && courseRun.background) {
                queuedCourseWindow = new CourseWindow(provider, recovery, feedback);
                courseRun.cancelled = true;
                chaoxing.interruptBackground();
            } else if (!background && courseRun.provider != provider) {
                queuedCourseWindow = new CourseWindow(provider, recovery, feedback);
                sourceActionStatus(feedback, "关闭当前课程窗口后，将打开" + provider.label + "。");
            } else if (!background) {
                queuedCourseWindow = null;
                sourceActionStatus(feedback, "课程平台已打开，请切换到登录窗口。");
            }
            return;
        }
        var reviewed = reviewCourses(provider);
        boolean catalogOnly = !inbox.rule().courseHomework(provider.core()) && reviewed.isEmpty();
        var tracked = provider == Provider.UCAS && !catalogOnly && reviewed.isEmpty()
                ? inbox.reviewCourses(provider.core(), System.currentTimeMillis()) : reviewed;
        var run = new CourseRun(provider, background, recovery, inbox.rule(), reviewed, tracked, null);
        try {
            var journal = courseSync.progress(provider);
            var checkpoint = background && !catalogOnly ? journal.read(run.retryScope, System.currentTimeMillis()) : null;
            if (!background) {
                journal.clear();
            }
            var priority = catalogOnly || !reviewed.isEmpty() ? List.<String>of()
                    : inbox.deadlinePreviewCourses(provider.core(), System.currentTimeMillis(), previewAttempts);
            if (!chaoxing.open(inbox.directory(), provider, background, catalogOnly, !reviewed.isEmpty(), tracked,
                    checkpoint, priority, new ChaoxingConnect.Observer() {
                @Override public void handoff() {
                    SwingUtilities.invokeLater(() -> {
                        if (courseRun != run || !frame.isDisplayable() || run.cancelled) return;
                        run.handedOff = true;
                        if (!run.scope.equals(courseScope(provider))) {
                            run.cancelled = true;
                            chaoxing.interruptBackground();
                            return;
                        }
                        sourceActionStatus(feedback, "已登录" + provider.label + "，正在后台同步。");
                    });
                }

                @Override public void catalog(String term, List<CourseRoster.Card> cards) {
                    onCourseEvent(run, () -> {
                        if (provider != Provider.UCAS) return;
                        run.roster = CourseRoster.fromCatalog(term, cards, System.currentTimeMillis());
                    });
                }

                @Override public void scan(ChaoxingConnect.Scan scan) {
                    onCourseEvent(run, () -> {
                        run.lastStoredClass = null;
                        run.batchItems = Map.of();
                        run.approvedPreviews = Map.of();
                        run.partial |= scan.partial();
                        if (catalogOnly) return;
                        run.batchItems = receiveCourseScan(scan, run);
                        run.classCoverage.add(scan.classRead());
                        if (scan.backfill() != null) {
                            run.backfillCourses++;
                            run.backfill.addAll(scan.backfill());
                        } else run.backfillIncomplete = true;
                        if (!scan.partial() && scan.classRead() != null && scan.classRead().rows() != null) {
                            run.lastStoredClass = scan.classRead().target();
                        }
                    });
                }

                @Override public void preview(List<CoursePreviews.Candidate> candidates, int remaining,
                                              java.util.function.Consumer<List<String>> reply) {
                    SwingUtilities.invokeLater(() -> {
                        if (courseRun != run || run.cancelled || !frame.isDisplayable()
                                || catalogOnly || !reviewed.isEmpty() || !run.scope.equals(courseScope(provider))) { reply.accept(List.of()); return; }
                        var offered = new ArrayList<CoursePreviews.Request>();
                        long now = System.currentTimeMillis();
                        var roster = inbox.itemRules().rules().isEmpty() ? null : CourseRoster.read(inbox.directory(), now);
                        for (var candidate : candidates) {
                            String key = CourseLinks.assignmentKey(candidate.reference());
                            Long id = run.batchItems.get(key);
                            if (id == null) continue;
                            var priority = inbox.workPreviewPriority(id, key, roster);
                            if (priority != null) offered.add(new CoursePreviews.Request(id, candidate, priority));
                        }
                        var approved = new LinkedHashMap<String, Long>();
                        for (var request : previewAttempts.select(offered, remaining, now)) {
                            approved.put(request.candidate().reference(), request.id());
                        }
                        run.approvedPreviews = approved;
                        reply.accept(List.copyOf(approved.keySet()));
                    });
                }

                @Override public void previewStarted(List<String> references) {
                    onCourseEvent(run, () -> previewAttempts.dispatched(references.stream().filter(run.approvedPreviews::containsKey).toList(),
                            System.currentTimeMillis()));
                }

                @Override public void previewResult(String reference, CoursePreviews.Detail work) {
                    onCourseEvent(run, () -> {
                        Long id = run.approvedPreviews.get(reference);
                        if (id == null || !run.scope.equals(courseScope(provider))) return;
                        var reading = agendaPosition();
                        if (inbox.saveWorkPreview(id, CourseLinks.assignmentKey(reference), work)) previewChanged(reading);
                    });
                }

                @Override public void checkpoint(Provider source, String catalog, String course) {
                    onCourseEvent(run, () -> {
                        var target = run.lastStoredClass;
                        run.lastStoredClass = null;
                        if (source != provider || target == null) return;
                        if (run.retryCatalog == null) run.retryCatalog = catalog;
                        if (run.retryCatalog.equals(catalog)) run.finishedClasses.put(course, target);
                    });
                }

                @Override public void report(ChaoxingConnect.Report report) {
                    onCourseEvent(run, () -> {
                        run.finished = true;
                        run.reported |= report.confirmsCoverage();
                        run.message = "";
                        boolean partial = report.partial() || run.partial;
                        saveCourseBackfill(run, !partial && !run.backfillIncomplete
                                && report.scanned() == report.total() && report.total() == run.backfillCourses, partial);
                        if (run.storageFailed) courseSync.failed(run.provider, ChaoxingConnect.State.ERROR, run.scope, System.currentTimeMillis());
                        else courseSync.record(new ChaoxingConnect.Report(report.provider(), report.term(), report.scanned(),
                                report.total(), partial, report.unverified()), run.scope, System.currentTimeMillis());
                        if (run.roster != null) {
                            run.roster.save(inbox.directory());
                            updateChatStatuses();
                        }
                        run.partial = false;
                        if (run.handedOff) sourceActionStatus(feedback, run.storageFailed ? "课程同步结果无法保存。"
                                : partial ? "已同步 " + report.scanned() + " 门课程，部分课程待核对。"
                                : "已同步 " + report.scanned() + " 门课程。");
                        updateCourseStatus();
                    });
                }

                @Override public void state(ChaoxingConnect.State state) {
                    onCourseEvent(run, () -> {
                        run.message = courseMessage(state);
                        run.finished = state != ChaoxingConnect.State.SCANNING;
                        if (!run.finished) {
                            run.partial = false;
                            run.storageFailed = false;
                            run.backfill.clear();
                            run.classCoverage.clear();
                            run.backfillCourses = 0;
                            run.backfillIncomplete = false;
                            run.roster = null;
                            run.retryCatalog = null;
                            run.finishedClasses.clear();
                            run.lastStoredClass = null;
                        } else if (run.background || run.handedOff || state == ChaoxingConnect.State.LOGIN) {
                            if (state == ChaoxingConnect.State.LOGIN) run.finishedClasses.clear();
                            courseSync.failed(run.provider, state, run.scope, System.currentTimeMillis());
                        }
                        if (!run.background && run.finished) sourceActionStatus(feedback, run.message);
                        updateCourseStatus();
                    });
                }

                @Override public void closed() {
                    SwingUtilities.invokeLater(() -> {
                        if (courseRun == run && feedback != null && !run.reported && !run.storageFailed) {
                            if (run.cancelled || !run.finished) feedback.accept(run.handedOff ? "课程同步已中断，可重试。" : "已返回 EasyDDL，登录还未完成。");
                        }
                        courseClosed(run);
                    });
                }
            })) {
                if (feedback != null) feedback.accept("课程平台正在运行，请稍后重试。");
                return;
            }
            courseRun = run;
            if (!background) status.setText("正在打开课程平台…");
            updateCourseStatus();
        } catch (IOException unavailable) {
            if (background) apply(() -> courseSync.failed(provider, ChaoxingConnect.State.ERROR, run.scope, System.currentTimeMillis()));
            else sourceActionError(feedback, "无法启动课程网页组件，可重试。");
            updateCourseStatus();
        }
    }

    private void onCourseEvent(CourseRun run, IoAction action) {
        SwingUtilities.invokeLater(() -> {
            if (courseRun != run || !frame.isDisplayable() || run.cancelled || !run.scope.equals(courseScope(run.provider))) return;
            try { action.run(); }
            catch (IOException unavailable) {
                courseRetryAfter = System.currentTimeMillis() + 5 * 60_000;
                run.storageFailed = true;
                run.message = "课程同步结果无法保存。";
                updateCourseStatus();
            }
        });
    }

    private void courseClosed(CourseRun run) {
        if (courseRun != run) return;
        courseRun = null;
        if (!frame.isDisplayable()) return;
        if (run.notice != null) {
            if (!run.cancelled && run.scope.equals(courseScope(run.provider))) apply(() -> saveNoticeReview(run, false, System.currentTimeMillis()));
            var queued = queuedCourseWindow;
            queuedCourseWindow = null;
            if (queued == null) refreshCourses(false);
            else launchChaoxing(queued.provider(), false, queued.recovery(), queued.feedback());
            updateCourseStatus();
            return;
        }
        if (!run.cancelled && run.scope.equals(courseScope(run.provider))) apply(() -> saveCourseBackfill(run, false, true));
        if ((run.background || run.handedOff) && !run.cancelled && !run.finished && run.scope.equals(courseScope(run.provider))) {
            apply(() -> courseSync.failed(run.provider, ChaoxingConnect.State.ERROR, run.scope, System.currentTimeMillis()));
        }
        var queued = queuedCourseWindow;
        queuedCourseWindow = null;
        if (queued != null) launchChaoxing(queued.provider(), false, queued.recovery(), queued.feedback());
        else {
            if (run.background || run.cancelled || !run.scope.equals(courseScope(run.provider))) refreshCourses(false);
            else if (!startNoticeReview(System.currentTimeMillis())) apply(() -> startReturnReview(System.currentTimeMillis()));
            updateCourseStatus();
            if (run.recovery != CourseRecovery.NONE && run.reported && !run.cancelled && !run.storageFailed
                    && run.scope.equals(courseScope(run.provider))) {
                showCourseRecovery(run);
            }
        }
    }

    private void saveCourseBackfill(CourseRun run, boolean completeRun, boolean saveProgress) throws IOException {
        var rows = completeRun ? List.copyOf(run.backfill) : run.classCoverage.rows();
        var exactRows = Set.copyOf(run.classCoverage.rows());
        run.backfill.clear();
        if (!run.storageFailed && (exactRows.stream().anyMatch(CourseBackfill.Work::identityOnly)
                || rows.stream().anyMatch(CourseBackfill.Work::canBind))) {
            var refs = inbox.bindCourseBackfillRefs(rows, verifiedCourseGroups(run.roster), completeRun, exactRows);
            if (!refs.isEmpty()) {
                long now = System.currentTimeMillis();
                inbox.recordCourseChecks(run.provider.core(), rows, now);
                refreshCourseOpenActions(now);
                if (run.recovery != CourseRecovery.NONE) run.recovered.addAll(refs);
                render(selected);
                reminders();
            }
        }
        if (!run.storageFailed && saveProgress && !run.finishedClasses.isEmpty()
                && run.retryScope.equals(CourseReview.retryScope(inbox.rule(), run.provider.core(), reviewCourses(run.provider)))) {
            var courses = new java.util.HashSet<String>();
            run.finishedClasses.forEach((key, target) -> { if (run.classCoverage.complete(target)) courses.add(key); });
            if (!courses.isEmpty()) courseSync.recordCheckpoints(run.provider, run.scope, run.retryScope,
                    run.retryCatalog, courses, System.currentTimeMillis());
        }
        run.finishedClasses.clear();
        run.classCoverage.clear();
    }

    private void showCourseRecovery(CourseRun run) {
        var source = run.provider.label;
        var items = new AgendaSelection(run.recovered).targets(inbox::rememberedItem, Item::id);
        if (items.isEmpty()) { status.setText(source + " · 已检查，暂无新增"); return; }
        if (run.recovery == CourseRecovery.DETAIL && selected > 0 && items.stream().anyMatch(item -> item.id() == selected)) {
            render(selected);
            status.setText(source + " · 已补齐这项作业的来源");
            return;
        }
        showRecoveryResults(source, "本次补查更新了 " + items.size() + " 项", run.recovered);
    }

    private void updateCourseStatus() {
        refreshSourceStatistics();
        deviceSync.refreshSources();
        for (var refresh : List.copyOf(itemAnswerUpdates)) refresh.run();
        if (frame.isDisplayable() && selected < 0 && inbox.items().isEmpty()) detail();
    }

    private record CourseEntry(String label,String detail,Runnable connect) {}

    private CourseEntry courseEntry() {
        var rule = inbox.rule();
        if (!rule.courseHomework() || rule.courseProviders().size() != 1 || !rule.courseProviders().iterator().next().active()) {
            return new CourseEntry(app.easyddl.core.GuideLight.CONNECT, "",
                    () -> addCourseHomework(IntakeConnections.Course.UCAS));
        }
        var provider = Provider.valueOf(rule.courseProviders().iterator().next().name());
        var saved = courseSync.snapshot(provider);
        String scope = CourseProgress.hash(courseScope(provider));
        String action = "继续连接" + provider.label;
        String explanation = "";
        if (saved != null && scope.equals(saved.scopeHash())) {
            if (saved.problem() == ChaoxingConnect.State.LOGIN) {
                action = "登录" + provider.label;
            } else if (saved.problem() != null) {
                action = "重试" + provider.label;
                explanation = courseMessage(saved.problem());
            } else if (saved.report() != null && scope.equals(saved.reportScope())) {
                var report = saved.report();
                action = "重新检查" + provider.label;
                if (report.partial() || report.scanned() != report.total() || !report.unverified().isEmpty()) {
                    explanation = "已检查 " + report.scanned() + " / " + report.total() + " 门课，仍有课程待核对";
                } else if (report.total() > 0) explanation = "上次检查了 " + report.scanned() + " 门课，未发现待汇入的作业";
                else explanation = "当前学期没有读到课程";
            }
        }
        return new CourseEntry(action, explanation, () -> launchChaoxing(provider, false));
    }

    private String courseStatus() {
        var providers = readyCourseProviders();
        if (providers.isEmpty()) return "课程作业未纳入当前汇入规则";
        return providers.stream().map(provider -> provider.label + " · " + courseStatus(provider))
                .collect(java.util.stream.Collectors.joining("\n\n"));
    }

    private String courseStatus(Provider provider) {
        CourseSync.Snapshot saved = courseSync.snapshot(provider);
        String scope = courseScope(provider);
        String scopeHash = CourseProgress.hash(scope);
        var run = courseRun != null && courseRun.provider == provider && !courseRun.cancelled
                && courseRun.scope.equals(scope) && (!courseRun.finished || !courseRun.message.isEmpty()) ? courseRun : null;
        boolean enabled = needsCourse(provider);
        String activity;
        if (!enabled) activity = "课程作业未纳入当前汇入规则";
        else if (run != null && !run.message.isEmpty()) activity = run.message;
        else if (run != null && run.notice != null) activity = "正在核对群作业对应的班级";
        else if (run != null) activity = run.background ? "正在后台检查课程" : "课程窗口已打开";
        else if (returnReview != null && returnReview.provider == provider) activity = "正在核对作答回执";
        else if (saved == null) activity = "课程平台尚未连接";
        else if (!courseSync.rememberLogin()) activity = "记住登录已关闭，自动同步暂停";
        else if (saved.problem() != null) activity = courseMessage(saved.problem());
        else if (!saved.scopeHash().isEmpty() && !saved.scopeHash().equals(scopeHash)) activity = "汇入范围已更新 · 等待核对";
        else if (saved.report() == null) activity = "等待首次完成课程核对";
        else if (scopeHash.equals(saved.reportScope()) && saved.report().partial()) activity = "部分课程待核对";
        else activity = "自动检查已开启";
        String text = activity;
        if (saved != null) {
            var completion = saved.completion();
            if (completion != null) text += "\n上次完整检查成功 · " + date(completion.at());
            else if (saved.report() == null && saved.lastCheckedAt() > 0) text += "\n上次保存进度 · " + date(saved.lastCheckedAt());
            String coverage = saved.coverage(scopeHash);
            if (!coverage.isEmpty()) text += "\n" + coverage;
        }
        if (!reviewCourses(provider).isEmpty()) text += "\n核对已收录作业的提交状态";
        else if (inbox.rule().courseCatalogOnly(provider.core())) text += "\n用于匹配已汇入的课程群";
        if (run == null && saved != null && enabled && courseSync.canResume(provider)) {
            long now = System.currentTimeMillis();
            long planned = courseSync.nextCheck(provider, now, scope);
            long earliest = Math.max(planned, courseRetryAfter);
            text += earliest > now ? "\n最早 " + date(earliest) + " · 运行期间复查" : "\n等待下一次自动检查";
        }
        return text;
    }

    private static String courseMessage(ChaoxingConnect.State state) {
        return switch (state) {
            case SCANNING -> "正在检查可读取的课程和作业。";
            case LOGIN -> "请在课程窗口登录后继续。";
            case LOAD_FAILED -> "课程网页加载失败，稍后重试。";
            case CATALOG_UNKNOWN -> "课程列表未能确认，稍后重试。";
            case TIMEOUT -> "课程检查已超时，稍后重试。";
            case ERROR -> "课程同步中断，稍后重试。";
        };
    }

    private static final class ReturnReview {
        final PendingCourseReceipts.Request request;
        final Provider provider;
        final String course;
        final String scope;
        final CourseBackfill.Coverage coverage = new CourseBackfill.Coverage();
        boolean received, cancelled, needsLogin;

        ReturnReview(PendingCourseReceipts.Request request, Provider provider, String course, String scope) {
            this.request = request;
            this.provider = provider;
            this.course = course;
            this.scope = scope;
        }
    }

    private record NoticeReview(CourseBackfill.Target target, Map<Long, String> keys) {}

    private static final class CourseRun {
        final Provider provider;
        final boolean background;
        final CourseRecovery recovery;
        final String scope;
        final String retryScope;
        final Set<String> reviewedCourses;
        final Set<String> trackedCourses;
        Map<String, Long> batchItems = Map.of();
        Map<String, Long> approvedPreviews = Map.of();
        final List<CourseBackfill.Work> backfill = new ArrayList<>();
        final List<AgendaSelection.Ref> recovered = new ArrayList<>();
        final CourseBackfill.Coverage classCoverage = new CourseBackfill.Coverage();
        final Map<String, CourseBackfill.Target> finishedClasses = new LinkedHashMap<>();
        int backfillCourses;
        boolean backfillIncomplete;
        CourseRoster roster;
        final NoticeReview notice;
        boolean noticeSettled;
        boolean cancelled, finished, reported, partial, storageFailed, handedOff;
        CourseBackfill.Target lastStoredClass;
        String retryCatalog;
        String message = "";

        CourseRun(Provider provider, boolean background, CourseRecovery recovery, Intake.Rule rule,
                  Set<String> reviewedCourses, Set<String> trackedCourses, NoticeReview notice) {
            this.provider = provider;
            this.background = background;
            this.recovery = recovery;
            scope = CourseReview.scope(rule, provider.core(), reviewedCourses);
            retryScope = CourseReview.retryScope(rule, provider.core(), reviewedCourses);
            this.reviewedCourses = reviewedCourses;
            this.trackedCourses = trackedCourses;
            this.notice = notice;
        }
    }

    private Map<String, Long> receiveCourseScan(ChaoxingConnect.Scan scan, CourseRun run) throws IOException {
        if (!frame.isDisplayable()) return Map.of();
        var reading = agendaPosition();
        Item before = inbox.item(reading.selected());
        boolean statusOnly = scan.statusOnly() || !run.reviewedCourses.isEmpty();
        var results = statusOnly ? List.<DesktopInbox.Result>of() : inbox.captureCourse(scan.inputs(), run.roster);
        if (run.recovery != CourseRecovery.NONE) results.forEach(result -> run.recovered.addAll(result.refs()));
        long now = System.currentTimeMillis();
        boolean reconciled = inbox.reconcileCourse(scan, run.provider.core(), run.trackedCourses, statusOnly, now);
        if (!scan.partial()) {
            var rows = scan.backfill();
            if (statusOnly && rows != null) {
                rows = rows.stream().filter(work -> {
                    var course = CourseReview.target(run.provider.core(), work.address(), work.observedAt(), null,
                            CourseReview.cutoff(now, zone));
                    return CourseReview.includes(run.trackedCourses, course);
                }).toList();
            }
            inbox.recordCourseChecks(run.provider.core(), rows, now);
        }
        boolean actionsChanged = refreshCourseOpenActions(now);
        Item after = inbox.item(reading.selected());
        boolean justSubmitted = before != null && !before.submitted() && after != null && after.submitted();
        boolean keepReading = justSubmitted || actionsChanged && before != null;
        if (statusOnly) {
            if (keepReading) restoreAgendaPosition(reading);
            else if (reconciled || actionsChanged) render(selected);
            if (reconciled) reminders();
            return Map.of();
        }
        long added = results.stream().filter(DesktopInbox.Result::added).count();
        long unchanged = results.stream().filter(result -> result.id() >= 0 && !result.added()).count();
        long excluded = results.size() - added - unchanged;
        if (keepReading) restoreAgendaPosition(reading);
        else if (added > 0 || reconciled || actionsChanged || results.stream().anyMatch(DesktopInbox.Result::evidenceChanged)) {
            render(selected);
        }
        String source = scan.courses().size() == 1 ? scan.courses().getFirst() : "当前作业页";
        if (!run.background || added > 0) status.setText("课程作业 · " + source + " · 检查 " + scan.inspected() + " 条 · 收录 " + added
                + " · 已有 " + unchanged + (excluded > 0 ? " · 未纳入 " + excluded : "")
                + (scan.partial() ? " · 部分内容未能确认" : ""));
        if (inbox.rule().notifyChanges()) {
            for (var result : results) if (result.changed()) notice("截止时间已更新", inbox.item(result.id()).title());
        }
        if (added > 0 || reconciled) reminders();
        var references = new LinkedHashMap<String, Long>();
        for (int i = 0; i < results.size(); i++) {
            var key = CourseLinks.assignmentKey(scan.inputs().get(i).courseWork().link());
            if (key != null && results.get(i).id() >= 0) references.put(key, results.get(i).id());
        }
        return references;
    }

    private void editRule() {
        Rule current = inbox.rule();
        JPanel panel = SettingsView.form();
        JPanel sources = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        LinkedHashMap<Source, JCheckBox> sourceOptions = new LinkedHashMap<>();
        for (Source source : Source.standard()) {
            String name = switch (source) {
                case IMPORT -> "网页 / 导入";
                case CHAOXING -> current.courseSourceLabel();
                default -> source.label;
            };
            JCheckBox option = new JCheckBox(name, current.sources().contains(source));
            option.setOpaque(false);
            sourceOptions.put(source, option);
            sources.add(option);
        }
        JPanel types = SettingsView.actions(SURFACE, FlowLayout.LEFT);
        LinkedHashMap<Kind, JCheckBox> kindOptions = new LinkedHashMap<>();
        for (Kind type : Kind.values()) {
            JCheckBox option = new JCheckBox(type.label, current.kinds().contains(type));
            option.setOpaque(false);
            kindOptions.put(type, option);
            types.add(option);
        }
        JTextField keywords = new JTextField(String.join("、", current.keywords()), 32);
        JTextField excluded = new JTextField(String.join("、", current.excludedKeywords()), 32);
        JTextField hours = new JTextField(Integer.toString(current.reminderHours()), 6);
        JCheckBox change = new JCheckBox("确认改期后提醒", current.notifyChanges());
        JCheckBox clearAdditions = new JCheckBox("清除追加的群聊范围");
        change.setOpaque(false);
        clearAdditions.setOpaque(false);
        add(panel, label("来源", SECTION_SIZE, INK, true), 4);
        add(panel, sources, 8);
        add(panel, label("类型", SECTION_SIZE, INK, true), 4);
        add(panel, types, 10);
        SettingsView.addField(panel, "关键词（用顿号分隔，留空不限）", keywords);
        SettingsView.addField(panel, "通用排除词（任一匹配即跳过）", excluded);
        SettingsView.addField(panel, "提前多少小时提醒（0 表示关闭）", hours);
        add(panel, change, 0);
        if (!current.chatAdditions().isEmpty()) add(panel, clearAdditions, 0);
        var validation = wrapped("", SURFACE);
        validation.setForeground(urgentText);
        validation.setVisible(false);
        add(panel, validation, 0);
        while (SettingsView.dialog(settingsOwner(), "编辑汇入规则", panel, 1, "取消", "保存规则") == 1) {
            try {
                EnumSet<Source> sourceValues = EnumSet.noneOf(Source.class);
                sourceOptions.forEach((source, option) -> { if (option.isSelected()) sourceValues.add(source); });
                EnumSet<Kind> kindValues = EnumSet.noneOf(Kind.class);
                kindOptions.forEach((type, option) -> { if (option.isSelected()) kindValues.add(type); });
                if (sourceValues.isEmpty() || kindValues.isEmpty()) throw new IllegalArgumentException("请至少保留一个来源和类型。");
                int value = Integer.parseInt(hours.getText().trim());
                if (value < 0 || value > 168) throw new NumberFormatException();
                var updated = inbox.rule().editCommon(sourceValues, kindValues, value, change.isSelected(),
                        Intake.keywords(keywords.getText()), Intake.keywords(excluded.getText()));
                if (clearAdditions.isSelected()) updated = updated.withChatAdditions(List.of());
                saveRule(updated, inbox.feeds(), inbox.pendingWebsites());
                return;
            } catch (NumberFormatException invalid) {
                validation.setText("请输入 0 到 168 小时。");
            } catch (IllegalArgumentException invalid) {
                validation.setText(invalid.getMessage());
            }
            validation.setVisible(true);
        }
    }

    private void saveRule(Rule proposal, List<String> feeds, List<PendingWebsites.Pending> waiting) {
        apply(() -> {
            Rule previous = inbox.rule();
            inbox.saveRule(proposal, feeds, waiting);
            ruleSaved(previous, proposal, false, null);
        });
    }

    private void ruleSaved(Rule previous, Rule proposal, boolean stopping, Runnable connected) throws IOException {
        boolean courseScopeChanged = !CourseProgress.scope(previous).equals(CourseProgress.scope(proposal));
        render(selected);
        status.setText(stopping ? "已停止这条群聊汇入。" : "汇入规则已更新。");
        if (courseScopeChanged) invalidateCourseRules();
        updateCourseStatus();
        updateChatStatuses();
        updateWebStatus();
        if (!stopping) checkPendingWebsite();
        reminders();
        if (connected != null) connected.run();
        if (!stopping) intakeNotificationsChanged(NotificationReplay.changed(previous, proposal), proposal);
        updateNotificationReplayStatus();
        if (courseScopeChanged) refreshCourses(false);
        scheduleWebRefresh(3500);
    }

    private void invalidateCourseRules() {
        courseRetryAfter = 0;
        if (courseRun != null && (courseRun.background || courseRun.handedOff || courseRun.notice != null)
                && !courseRun.scope.equals(courseScope(courseRun.provider))) {
            courseRun.cancelled = true;
            if (courseRun.background || courseRun.handedOff) chaoxing.interruptBackground();
        }
    }

    private void intakeNotificationsChanged(Map<Source, String> changes, Rule rule) {
        queueNotificationReplay(changes, rule);
    }

    private void synced(SyncRules.SourceChanges changes) {
        if (!frame.isDisplayable()) return;
        if (changes.courses()) invalidateCourseRules();
        render(selected);
        updateCourseStatus();
        updateChatStatuses();
        updateWebStatus();
        if (changes.web()) {
            checkPendingWebsite();
            scheduleWebRefresh(3500);
        }
        if (changes.courses()) refreshCourses(false);
        if (changes.notifications().isEmpty()) return;
        var rule = inbox.rule();
        if (!notifications.running() && changes.notifications().keySet().stream().anyMatch(source -> toastScope(rule, source))
                && Files.isRegularFile(inbox.directory().resolve("notifications.enabled"))) {
            startNotifications(false, false);
        }
        intakeNotificationsChanged(changes.notifications(), rule);
    }

    private void manageFeeds() {
        manageFeeds(frame);
    }

    private void manageFeeds(Window owner) {
        JTextArea addresses = area(String.join("\n", inbox.feeds()), 5);
        JPanel panel = SettingsView.form();
        var addressLabel = label("每行填写一个 HTTPS 网页或日历地址", CAPTION_SIZE, INK, true);
        addressLabel.setLabelFor(addresses);
        add(panel, addressLabel, SPACING_SMALL);
        SettingsView.styleField(addresses);
        addresses.setBackground(SURFACE);
        var addressScroll = scroll(addresses);
        addressScroll.setBorder(null);
        addressScroll.getViewport().setBackground(SURFACE);
        add(panel, addressScroll, SPACING_SMALL);
        var checks = feedChecks.describe(inbox.feeds(), inbox.rule(), this::date);
        if (!checks.isEmpty()) add(panel, wrapped(String.join("\n", checks), SURFACE), SPACING_SMALL);
        var validation = wrapped("", SURFACE);
        validation.setForeground(urgentText);
        validation.setVisible(false);
        add(panel, validation, 0);
        int choice;
        while ((choice = SettingsView.dialog(owner, "网页汇入", panel, 2, "取消", "更新已保存的网页源", "保存并更新")) > 0) {
            if (choice == 1) {
                refreshFeeds(true);
                return;
            }
            try {
                List<String> normalized = FeedReader.addresses(addresses.getText());
                apply(() -> {
                    inbox.saveFeeds(normalized);
                    refreshFeeds(true);
                });
                return;
            } catch (IllegalArgumentException invalid) {
                validation.setText(invalid.getMessage());
                validation.setVisible(true);
            }
        }
    }

    private void updateWebStatus() {
        refreshSourceStatistics();
        if (namedWebCoverageChanged != null) namedWebCoverageChanged.run();
        if (settingsWindow == null || !settingsWindow.isDisplayable()) return;
        List<String> feeds = inbox.feeds();
        boolean enabled = inbox.rule().sources().contains(Source.IMPORT);
        var waiting = inbox.pendingWebsites();
        pendingWebButton.setVisible(!waiting.isEmpty());
        pendingCalendarButton.setVisible(inbox.calendarAddressPending());
        var awaitingWeb = inbox.pendingWebAddresses();
        pendingWebAddressButton.setVisible(!awaitingWeb.isEmpty());
        String activity = inbox.rule().activeWebFeeds(feeds).isEmpty() && !enabled && (!feeds.isEmpty() || !waiting.isEmpty()) ? "网页汇入已暂停"
                : feeds.isEmpty() ? waiting.isEmpty() ? "尚未添加网页源" : "等待网页接入"
                : syncing ? "正在检查网页源" : "运行期间约每 15 分钟检查";
        var details = new ArrayList<>(feedChecks.describe(feeds, inbox.rule(), this::date));
        if (inbox.calendarAddressPending()) details.add(InstructionPlan.CALENDAR_WAITING);
        details.addAll(PendingWebAddress.summaries(awaitingWeb));
        for (var site : waiting) details.add(enabled && site.equals(checkingWebsite)
                ? site.candidate().publisher() + " · 正在核对" : site.summary(enabled, this::date));
        webState.setText(activity + (details.isEmpty() ? "" : "\n" + String.join("\n", details)));
    }

    private void editSourceAddress(boolean calendar) {
        var snapshot = inbox.ruleSnapshot();
        if (calendar && !snapshot.calendarAddressPending()) return;
        var selected = calendar ? null : choosePendingWebAddress(snapshot);
        if (!calendar && selected == null) return;
        var input = new JTextField(36);
        var form = column(PAPER);
        add(form, label(calendar ? "日历提供的 HTTPS 地址" : "网页或 RSS 源的 HTTPS 地址", 13, INK, false), 6);
        add(form, input, 0);
        if (!calendar) add(form, wrapped(selected.scope().summary(), PAPER), 6);
        while (ask(calendar ? InstructionPlan.CALENDAR_ADDRESS : PendingWebAddress.FILL, form, calendar ? "接入日历" : "接入网页")) {
            try {
                var plan = calendar ? InstructionPlan.resumeCalendar(input.getText(), snapshot)
                        : InstructionPlan.resumeWebAddress(input.getText(), snapshot, selected);
                applyIntakePlan(plan, plan.prepare(), IntakeConnections.Course.NONE);
                return;
            } catch (IllegalArgumentException invalid) { error(invalid.getMessage()); }
        }
    }

    private PendingWebAddress.Entry choosePendingWebAddress(InstructionPlan.Snapshot snapshot) {
        var entries = snapshot.pendingWebAddresses();
        if (entries.size() < 2) return entries.isEmpty() ? null : entries.get(0);
        var labels = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) labels[i] = entries.get(i).choice(i);
        var options = new JList<>(labels);
        options.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        if (!ask("选择待接入的网页", scroll(options), "继续") || options.getSelectedIndex() < 0) return null;
        return entries.get(options.getSelectedIndex());
    }

    private void cancelPendingCalendar() {
        if (inbox.calendarAddressPending()) confirmPlan(InstructionPlan.local(InstructionPlan.CANCEL_CALENDAR_ADDRESS, inbox.ruleSnapshot()));
    }

    private void managePendingWebsites() {
        var waiting = inbox.pendingWebsites();
        if (waiting.isEmpty()) return;
        boolean enabled = inbox.rule().sources().contains(Source.IMPORT);
        var choices = new JList<>(waiting.stream().map(site -> site.summary(enabled, this::date)
                + " · " + FeedChecks.label(site.candidate().address())).toArray(String[]::new));
        choices.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        choices.setSelectedIndex(0);
        String correct = PendingWebsites.CORRECT_ADDRESS;
        var options = enabled ? new String[]{correct, "重试", "移除", "关闭"} : new String[]{correct, "移除", "关闭"};
        int option = JOptionPane.showOptionDialog(frame, new JScrollPane(choices), "待接入网页", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, "关闭");
        if (option < 0 || option == options.length - 1 || choices.getSelectedIndex() < 0) return;
        var site = waiting.get(choices.getSelectedIndex());
        if (option == 0) {
            correctPendingWebsite(site);
            return;
        }
        apply(() -> {
            inbox.editPendingWebsite(site.id(), "重试".equals(options[option]));
            updateWebStatus();
            checkPendingWebsite();
        });
    }

    private void correctPendingWebsite(PendingWebsites.Pending site) {
        var candidate = site.candidate();
        var form = column(PAPER);
        var input = new JTextField(candidate.address(), 38);
        input.selectAll();
        add(form, wrapped(candidate.publisher() + " · " + candidate.scope().summary(), PAPER), 5);
        add(form, label("公开官网或栏目的 HTTPS 地址", 13, INK, false), 5);
        add(form, input, 0);
        while (ask(PendingWebsites.CORRECT_ADDRESS, form, "保存")) {
            try {
                var plan = InstructionPlan.correctWebsiteAddress(input.getText(), inbox.ruleSnapshot(), site.id());
                applyIntakePlan(plan, plan.prepare(), IntakeConnections.Course.NONE);
                return;
            } catch (IllegalArgumentException invalid) { error(invalid.getMessage()); }
        }
    }

    private void checkPendingWebsite() {
        if (checkingWebsite != null || !inbox.rule().sources().contains(Source.IMPORT)) return;
        var site = PendingWebsites.next(inbox.pendingWebsites());
        if (site == null || site.nextCheck() > System.currentTimeMillis()) return;
        checkingWebsite = site;
        updateWebStatus();
        new SwingWorker<PendingWebsites.Attempt, Void>() {
            @Override protected PendingWebsites.Attempt doInBackground() throws InterruptedException {
                return PendingWebsites.check(site, WebFeeds::open);
            }

            @Override protected void done() {
                checkingWebsite = null;
                if (!frame.isDisplayable()) return;
                try {
                    var attempt = get();
                    if (inbox.completeWebsite(attempt, System.currentTimeMillis())) refreshFeeds(false, List.of(attempt.verified().address()));
                    checkPendingWebsite();
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                } catch (IOException | ExecutionException unavailable) {
                    status.setText("暂时无法保存网页核对状态。");
                }
                updateWebStatus();
            }
        }.execute();
    }

    private JButton searchButton() {
        var toggle = quietButton("", event -> setSearchVisible(!search.isVisible()));
        toggle.setIcon(new javax.swing.Icon() {
            @Override public int getIconWidth() { return 16; }
            @Override public int getIconHeight() { return 16; }
            @Override public void paintIcon(Component component, Graphics canvas, int x, int y) {
                var g = (Graphics2D) canvas.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setStroke(new java.awt.BasicStroke(1.4f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
                g.setColor(search.isVisible() || toggle.getModel().isRollover() ? INK : MUTED);
                g.drawOval(x + 1, y + 1, 10, 10);
                g.drawLine(x + 10, y + 10, x + 14, y + 14);
                g.dispose();
            }
        });
        toggle.getAccessibleContext().setAccessibleName("搜索事项");
        toggle.setToolTipText("搜索事项 (Ctrl+F)");
        return toggle;
    }

    private void finishSearch() {
        var position = beforeSearch;
        beforeSearch = null;
        if (position != null) restoreAgendaPosition(position);
        else render(selected);
    }

    private void setSearchVisible(boolean visible) {
        if (!visible) {
            boolean filtered = !search.query().isEmpty();
            search.reset();
            if (filtered) finishSearch();
        }
        search.setVisible(visible);
        desktopCardSlot.setVisible(!visible);
        String action = visible ? "关闭搜索" : "搜索事项";
        searchToggle.getAccessibleContext().setAccessibleName(action);
        searchToggle.setToolTipText(visible ? "关闭搜索 (Esc)" : "搜索事项 (Ctrl+F)");
        inboxActions.revalidate();
        if (visible) SwingUtilities.invokeLater(() -> {
            if (!search.isShowing()) return;
            frame.validate();
            search.requestFocusInWindow();
        });
        else searchToggle.requestFocusInWindow();
    }

    private JButton checkButton() {
        var button = button("检查全部", false, event -> checkAllSources());
        var icon = new javax.swing.Icon() {
            @Override public int getIconWidth() { return 12; }
            @Override public int getIconHeight() { return 12; }
            @Override public void paintIcon(Component component, Graphics canvas, int x, int y) {
                var g = (Graphics2D) canvas.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setStroke(new java.awt.BasicStroke(1.4f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
                g.setColor(component.isEnabled() ? component.getForeground() : MUTED);
                g.drawArc(x + 1, y + 1, 10, 10, 40, 287);
                g.drawPolyline(new int[]{x + 7, x + 11, x + 11}, new int[]{y + 4, y + 4, y}, 3);
                g.dispose();
            }
        };
        button.setIcon(icon);
        button.setDisabledIcon(icon);
        button.setIconTextGap(6);
        button.setToolTipText("检查已接入的课程、系统通知、网页和日历");
        return button;
    }

    private void checkAllSources() {
        if (allSources != null || !frame.isDisplayable()) return;
        allSources = new AllSourcesCheck();
        allSources.start();
    }

    private enum SourceCheck {
        CHECKED("已检查"), PARTIAL("部分覆盖"), RECENT("刚检查"),
        CONNECT("待连接或授权"), BUSY("窗口占用"), RETRY("待重试"), CHANGED("范围已变");

        final String label;
        SourceCheck(String label) { this.label = label; }
    }

    private final class AllSourcesCheck {
        private final long startedAt = System.currentTimeMillis();
        private final int notificationConnection = notificationAttempt;
        private final LinkedHashMap<Provider, String> courses = new LinkedHashMap<>();
        private final EnumMap<Source, String> notices = new EnumMap<>(Source.class);
        private final java.util.ArrayDeque<NotificationReplay.NamedRequest> apps = new java.util.ArrayDeque<>();
        private final List<FeedRefresh.Target> feeds;
        private final EnumMap<SourceCheck, Integer> counts = new EnumMap<>(SourceCheck.class);
        private final Timer progress = new Timer(250, event -> advance());
        private SwingWorker<WindowsNotifications.AppSnapshot, Void> appRead;
        private CourseRun activeCourse;
        private int remaining;

        AllSourcesCheck() {
            var rule = inbox.rule();
            for (var provider : readyCourseProviders()) {
                if (courseSync.snapshot(provider) != null || rule.courseProviders().contains(provider.core())
                        || rule.courseCatalogOnly(provider.core()) || !reviewCourses(provider).isEmpty()) {
                    courses.put(provider, courseScope(provider));
                }
            }
            boolean connectedNotifications = notificationReady() || Files.isRegularFile(inbox.directory().resolve("notifications.enabled"));
            var defaultRule = Rule.defaults();
            for (var source : NotificationReplay.SOURCES) {
                if (!toastScope(rule, source)) continue;
                var scope = NotificationReplay.scope(rule, source);
                if (connectedNotifications || !scope.equals(NotificationReplay.scope(defaultRule, source))) notices.put(source, scope);
            }
            var bindings = applicationNotices.bindings();
            for (var binding : bindings.values()) {
                var named = new SourceCoverage.Named(Source.APP, binding.identity(), binding.label());
                var request = NotificationReplay.NamedRequest.begin(named, rule, bindings, startedAt);
                if (request != null) apps.addLast(request);
            }
            feeds = rule.activeWebFeeds(inbox.feeds()).stream().map(address -> FeedRefresh.Target.from(rule, address)).toList();
            remaining = courses.size() + notices.size() + apps.size() + feeds.size();
        }

        void start() {
            status.setForeground(MUTED);
            if (remaining == 0) {
                finish("还没有可检查的来源，可从「汇入」添加。");
                return;
            }
            status.setText("正在检查已接入的来源…");
            checkAllButton.setEnabled(false);
            if (sourceStatisticsWindow != null) sourceStatisticsWindow.checking(true, status.getText());
            if (canReadNotifications()) {
                var missing = new EnumMap<Source, String>(notices);
                missing.entrySet().removeIf(entry -> entry.getValue().equals(runningNotificationReplay.get(entry.getKey())));
                queueNotificationReplay(missing, inbox.rule());
            }
            if (!feeds.isEmpty() && webRun == null) refreshFeeds(false, feeds.stream().map(FeedRefresh.Target::address).toList(), false);
            for (var feed : feeds) {
                recheckWebSource(feed, this::active).whenComplete((report, unavailable) -> record(unavailable != null ? SourceCheck.RETRY : switch (report.state()) {
                    case CHECKED -> SourceCheck.CHECKED;
                    case STALE -> SourceCheck.CHANGED;
                    case FAILED, UNAVAILABLE -> SourceCheck.RETRY;
                }));
            }
            nextApplication();
            if (active()) {
                progress.start();
                advance();
            }
        }

        private boolean active() { return frame.isDisplayable() && allSources == this; }
        private boolean canReadNotifications() { return notificationConnection == notificationAttempt && notificationReady(); }
        boolean hasCourses() { return activeCourse != null || !courses.isEmpty(); }

        private void advance() {
            if (!active()) { progress.stop(); return; }
            var rule = inbox.rule();
            var pending = notices.entrySet().iterator();
            while (pending.hasNext()) {
                var entry = pending.next();
                var source = entry.getKey();
                var scope = entry.getValue();
                SourceCheck result;
                if (!toastScope(rule, source) || !scope.equals(NotificationReplay.scope(rule, source))) result = SourceCheck.CHANGED;
                else if (!canReadNotifications()) result = SourceCheck.CONNECT;
                else if (scope.equals(waitingNotificationReplay.get(source)) || scope.equals(runningNotificationReplay.get(source))) continue;
                else {
                    var check = NotificationReplay.checked(inbox.directory(), rule, source);
                    result = check == null || check.at() < startedAt ? SourceCheck.RETRY : notificationResult(check);
                }
                pending.remove();
                record(result);
            }
            advanceCourses();
            if (!hasCourses() && notices.isEmpty()) progress.stop();
        }

        private void nextApplication() {
            while (active() && !apps.isEmpty()) {
                var request = apps.removeFirst();
                var named = request.named();
                var bindings = applicationNotices.bindings();
                if (!request.matches(inbox.rule(), bindings)) record(SourceCheck.CHANGED);
                else if (!canReadNotifications()) record(SourceCheck.CONNECT);
                else {
                    var binding = bindings.get(named.identity());
                    appRead = new SwingWorker<>() {
                        @Override protected WindowsNotifications.AppSnapshot doInBackground() throws Exception {
                            return WindowsNotifications.snapshotApplication(binding.identity());
                        }

                        @Override protected void done() {
                            appRead = null;
                            if (!active()) return;
                            SourceCheck result = SourceCheck.RETRY;
                            try {
                                if (!canReadNotifications()) result = SourceCheck.CONNECT;
                                else if (!request.matches(inbox.rule(), applicationNotices.bindings())) result = SourceCheck.CHANGED;
                                else {
                                    var check = settleApplicationReplay(request, get());
                                    result = check == null ? SourceCheck.CHANGED : notificationResult(check);
                                }
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                            } catch (IOException | ExecutionException unavailable) {
                                System.err.println("Could not check retained application notifications.");
                            }
                            record(result);
                            nextApplication();
                        }
                    };
                    appRead.execute();
                    return;
                }
            }
        }

        private void advanceCourses() {
            if (activeCourse != null) {
                if (courseRun == activeCourse) return;
                var finished = activeCourse;
                activeCourse = null;
                record(courseResult(finished));
            }
            if (returnReview != null) return;
            if (courseRun != null) {
                if (courseRun.background) {
                    if (courseRun.notice == null && !courseRun.cancelled && courseRun.scope.equals(courses.get(courseRun.provider))) {
                        activeCourse = courseRun;
                        courses.remove(courseRun.provider);
                    }
                    return;
                }
                while (!courses.isEmpty()) {
                    courses.pollFirstEntry();
                    record(SourceCheck.BUSY);
                }
                return;
            }
            while (active() && !courses.isEmpty()) {
                var next = courses.pollFirstEntry();
                var provider = next.getKey();
                var scope = next.getValue();
                var saved = courseSync.snapshot(provider);
                long now = System.currentTimeMillis();
                if (!needsCourse(provider) || !scope.equals(courseScope(provider))) record(SourceCheck.CHANGED);
                else if (!courseSync.canResume(provider)) record(SourceCheck.CONNECT);
                else if (chaoxing.assignmentOpen(provider)) record(SourceCheck.BUSY);
                else if (now < courseRetryAfter || (saved.problem() != null || saved.report() != null && saved.report().partial())
                        && courseSync.nextCheck(provider, now, scope) > now) record(SourceCheck.RETRY);
                else if (saved.recentlyComplete(scope, now)) record(SourceCheck.RECENT);
                else {
                    launchChaoxing(provider, true);
                    if (courseRun != null) {
                        activeCourse = courseRun;
                        return;
                    }
                    record(SourceCheck.RETRY);
                }
            }
        }

        private SourceCheck courseResult(CourseRun run) {
            if (!run.scope.equals(courseScope(run.provider))) return SourceCheck.CHANGED;
            if (run.cancelled || run.storageFailed) return SourceCheck.RETRY;
            var saved = courseSync.snapshot(run.provider);
            if (saved != null && saved.problem() == ChaoxingConnect.State.LOGIN) return SourceCheck.CONNECT;
            if (saved == null || saved.problem() != null || saved.report() == null || !run.reported) return SourceCheck.RETRY;
            return saved.report().partial() || !saved.report().unverified().isEmpty() ? SourceCheck.PARTIAL : SourceCheck.CHECKED;
        }

        private SourceCheck notificationResult(NotificationReplay.Check check) {
            return switch (check.outcome()) {
                case CHECKED -> SourceCheck.CHECKED;
                case PARTIAL -> SourceCheck.PARTIAL;
                case UNAVAILABLE -> SourceCheck.RETRY;
            };
        }

        private void record(SourceCheck result) {
            if (!active()) return;
            counts.merge(result, 1, Integer::sum);
            if (--remaining != 0) return;
            var summary = new ArrayList<String>();
            counts.forEach((outcome, count) -> summary.add(count + " 个来源" + outcome.label));
            finish("本次检查 · " + String.join(" · ", summary));
        }

        private void finish(String message) {
            progress.stop();
            allSources = null;
            checkAllButton.setEnabled(true);
            status.setText(message);
            if (sourceStatisticsWindow != null) sourceStatisticsWindow.checking(false, message);
        }

        void cancel() {
            progress.stop();
            if (appRead != null) appRead.cancel(true);
        }
    }

    private void refreshFeeds(boolean requested) {
        refreshFeeds(requested, inbox.feeds());
    }

    private void refreshDueFeeds() {
        if (syncing || !frame.isDisplayable()) return;
        var due = feedChecks.plan(inbox.feeds(), inbox.rule(), System.currentTimeMillis()).due();
        if (due.isEmpty()) scheduleWebRefresh(3500);
        else refreshFeeds(false, due);
    }

    private void scheduleWebRefresh(int minimumDelay) {
        if (syncing || !frame.isDisplayable()) return;
        long now = System.currentTimeMillis();
        long next = feedChecks.plan(inbox.feeds(), inbox.rule(), now).nextCheck();
        long delay = next < 0 ? FeedChecks.INTERVAL : Math.min(FeedChecks.INTERVAL, Math.max(minimumDelay, next - now));
        syncTimer.setRepeats(false);
        syncTimer.setInitialDelay((int) delay);
        syncTimer.restart();
    }

    private void refreshFeeds(boolean requested, List<String> feeds) {
        refreshFeeds(requested, feeds, true);
    }

    private CompletableFuture<FeedRefresh.Report> recheckWebSource(FeedRefresh.Target target, BooleanSupplier wanted) {
        if (!wanted.getAsBoolean() || !frame.isDisplayable()) return CompletableFuture.completedFuture(FeedRefresh.Report.UNAVAILABLE);
        if (!inbox.feeds().contains(target.address()) || !target.matches(inbox.rule())) {
            return CompletableFuture.completedFuture(FeedRefresh.Report.STALE);
        }
        var matching = webReports.get(target);
        if (matching != null) return matching;
        if (webRun != null) return webRun.thenCompose(result -> recheckWebSource(target, wanted));
        refreshFeeds(false, List.of(target.address()), false);
        return webReports.getOrDefault(target, CompletableFuture.completedFuture(FeedRefresh.Report.UNAVAILABLE));
    }

    private void refreshFeeds(boolean requested, List<String> feeds, boolean followChanges) {
        updateWebStatus();
        if (syncing) return;
        var rule = inbox.rule();
        var targets = new LinkedHashMap<String, FeedRefresh.Target>();
        for (String source : rule.activeWebFeeds(inbox.feeds())) targets.put(source, FeedRefresh.Target.from(rule, source));
        var activeFeeds = feeds.stream().filter(targets::containsKey).toList();
        if (activeFeeds.isEmpty()) {
            if (requested) status.setText(feeds.isEmpty() ? "还没有添加网页源。" : "当前规则未包含网页来源。");
            return;
        }
        var selectedTargets = activeFeeds.stream().map(targets::get).toList();
        var reports = new LinkedHashMap<FeedRefresh.Target, CompletableFuture<FeedRefresh.Report>>();
        for (var target : selectedTargets) reports.put(target, new CompletableFuture<>());
        var followed = new LinkedHashMap<String, AnnouncementHistory.Scope>();
        for (var target : selectedTargets) {
            var scope = target.scope();
            followed.put(target.address(), scope.topicRule() == null ? scope
                    : scope.withFollowedTopics(inbox.followedTopics(target.address(), scope.topicRule())));
        }
        syncing = true;
        var finished = new CompletableFuture<Void>();
        webRun = finished;
        webReports = reports;
        syncTimer.stop();
        updateWebStatus();
        if (requested) status.setText("正在更新网页源…");
        webRefresh = new SwingWorker<>() {
            private long added;
            private int failed;
            private boolean storageUnavailable;

            @Override protected Void doInBackground() throws Exception {
                var routes = feedChecks.routes(activeFeeds);
                var histories = feedChecks.histories(activeFeeds);
                var articles = feedChecks.articles(activeFeeds);
                FeedRefresh.read(selectedTargets, target -> {
                    String source = target.address();
                    return WebFeeds.load(source, routes.get(source), histories.get(source), followed.get(source),
                            articles.getOrDefault(source, Map.of()), System.currentTimeMillis(), target.verified(), target.name());
                }, this::publish);
                return null;
            }

            @Override protected void process(List<FeedRefresh.Result<WebFeeds.Loaded>> results) {
                if (!frame.isDisplayable() || isCancelled()) return;
                for (var result : results) {
                    var configured = inbox.feeds();
                    var target = result.target();
                    var report = reports.get(target);
                    if (!configured.contains(target.address()) || !target.matches(inbox.rule())) {
                        report.complete(FeedRefresh.Report.STALE);
                        continue;
                    }
                    try {
                        if (result.loaded() == null) {
                            failed++;
                            feedChecks.record(configured, target, new FeedChecks.Result("", result.problem()), result.retryable(),
                                    System.currentTimeMillis());
                            report.complete(FeedRefresh.Report.FAILED);
                        } else {
                            var checked = saveWebFeed(configured, target, result.loaded());
                            added += checked.added();
                            report.complete(checked);
                        }
                    } catch (IOException unavailable) {
                        storageUnavailable = true;
                        if (result.loaded() != null) failed++;
                        report.complete(FeedRefresh.Report.UNAVAILABLE);
                    }
                }
                updateWebStatus();
            }

            @Override protected void done() {
                webRefresh = null;
                syncing = false;
                webReports = Map.of();
                webRun = null;
                List<String> changed = List.of();
                try {
                    if (!frame.isDisplayable() || isCancelled()) return;
                    get();
                    if (requested) status.setText("网页汇入 · 收录 " + added + " 条来源"
                            + (failed == 0 ? "" : " · " + failed + " 个源待重试"));
                    if (followChanges) {
                        var current = inbox.rule();
                        changed = current.activeWebFeeds(inbox.feeds()).stream()
                                .filter(source -> !targets.containsKey(source) || !targets.get(source).matches(current)).toList();
                    }
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException failed) {
                    storageUnavailable = true;
                    if (requested) status.setText("网页源更新失败。");
                } finally {
                    reports.values().forEach(report -> report.complete(FeedRefresh.Report.UNAVAILABLE));
                    finished.complete(null);
                    if (!changed.isEmpty()) refreshFeeds(requested, changed);
                    updateWebStatus();
                    scheduleWebRefresh(storageUnavailable ? 60_000 : 3500);
                }
            }
        };
        webRefresh.execute();
    }

    private FeedRefresh.Report saveWebFeed(List<String> configured, FeedRefresh.Target target, WebFeeds.Loaded loaded) throws IOException {
        var calendar = loaded.calendar();
        var before = calendar == null ? List.<Item>of() : inbox.items();
        var opened = selected < 0 ? null : inbox.itemRef(selected);
        var saved = inbox.capture(loaded.entries(), calendar == null ? List.of() : List.of(calendar));
        long added = saved.stream().filter(DesktopInbox.Result::added).count();
        if (added > 0 || saved.stream().anyMatch(DesktopInbox.Result::evidenceChanged)
                || calendar != null && !before.equals(inbox.items())) {
            var current = opened == null ? null : inbox.rememberedItem(opened);
            render(current == null ? selected : current.id());
        }
        if (inbox.rule().notifyChanges()) {
            for (long id : saved.stream().filter(DesktopInbox.Result::changed).map(DesktopInbox.Result::id).distinct().toList()) {
                Item item = inbox.item(id);
                if (item != null && !item.done()) notice(ItemActions.changeHeading(item.kind(), item.general().status()), item.title());
            }
        }
        String detail = calendar == null ? "" : calendar.summary(loaded.entries().size());
        var check = new FeedChecks.Result(loaded.address(), "", loaded.announcements(), loaded.history(), loaded.articles(), detail);
        if (calendar != null && (!calendar.canCheckAbsences() || !calendar.incompleteSeries().isEmpty())) check = check.withLimitedCoverage();
        feedChecks.record(configured, target, check, false, System.currentTimeMillis());
        reminders();
        return new FeedRefresh.Report(FeedRefresh.State.CHECKED, added, saved.stream().flatMap(result -> result.refs().stream()).toList());
    }

    private void openLink(String text) {
        try {
            URI uri = URI.create(text);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null) {
                error("这个链接无法安全打开。");
                return;
            }
            Desktop.getDesktop().browse(uri);
            status.setText("已交给 Windows 打开 " + uri.getHost());
        } catch (IOException | RuntimeException failure) {
            error("Windows 无法打开这个链接。");
        }
    }

    private void reminders() {
        long now = System.currentTimeMillis();
        reminderDue.stop();
        if (handingOff) return;
        if (refreshCourseOpenActions(now)) restoreAgendaPosition(agendaPosition());
        if (frame.isShowing() && workspace.is(WorkbenchPages.Page.AGENDA)) refreshDeadlineColors(now);
        if (nativeTray()) {
            resident.publish(desktopCardEntries());
            apply(() -> {
                var pending = inbox.pendingReminders(now);
                // A resumed desktop can arrive seconds before the due time. Avoid
                // waiting for the next tray heartbeat, and recheck the actual item then.
                long next = pending.stream().mapToLong(DesktopInbox.DueReminder::at)
                        .filter(at -> at > now).min().orElse(Long.MAX_VALUE);
                if (next - now <= reminderTimer.getDelay()) {
                    reminderDue.setRepeats(false);
                    reminderDue.setInitialDelay((int) Math.max(1, next - System.currentTimeMillis()));
                    reminderDue.restart();
                }
                for (var due : pending) {
                    if (due.at() > now) continue;
                    var key = ReminderKey.of(due);
                    if (!nativeTray() || !inFlight.add(key)) continue;
                    var notice = reminderNotice(due.item().kind(), title(due.item()), date(due.deadline()));
                    if (!resident.notify(trayTitle(notice.title()), notice.message(), () -> {
                        inFlight.remove(key);
                        // Revalidate when Explorer accepts delivery. A concurrent edit, completion
                        // or deadline change must never consume the replacement reminder.
                        apply(() -> inbox.deliverReminders(System.currentTimeMillis(), current -> key.equals(ReminderKey.of(current))));
                    })) inFlight.remove(key);
                }
            });
            return;
        }
        if (tray == null) return;
        apply(() -> inbox.deliverReminders(now, reminder -> {
            var item = reminder.item();
            return deliverReminder(reminderNotice(item.kind(), title(item), date(reminder.deadline())), this::offerTrayMessage);
        }));
    }

    private void addDetailReminder(JPanel pane, Item item) {
        if (item.done() || dateUnconfirmed(item)) return;
        long now = System.currentTimeMillis();
        if (Integer.valueOf(0).equals(item.reminderOverride())) {
            add(pane, label("此事项的时间提醒已关闭", 12, MUTED, false), 7);
            return;
        }
        var deadline = displayedDeadline(item);
        String notice = deadline == null ? "" : DeadlinePresentation.reminderNotice(deadline, now, zone);
        if (!notice.isEmpty()) {
            add(pane, label(notice, 12, MUTED, false), 7);
            return;
        }
        var times = inbox.reminderTimes(item, itemRoster).stream().filter(at -> at > now).map(this::date).toList();
        if (!times.isEmpty()) {
            var reminder = label((item.sample() ? "示例提醒  " : "提醒时间  ") + String.join("、", times), 12, MUTED, false);
            reminder.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 2));
            add(pane, reminder, 6);
        } else if (!item.sample() && inbox.hasReminderPlan(item, itemRoster)) {
            boolean defaults = item.reminderOverride() == null && !inbox.itemRules().hasReminderRules();
            add(pane, label((defaults ? "默认提醒时刻已过" : "提醒时刻已过") + "，未安排新的提醒。可在「更多」中校正截止时间。",
                    12, MUTED, false), 7);
        }
    }

    private boolean nativeTray() { return resident != null && resident.active(); }
    private boolean hasTray() { return tray != null || nativeTray(); }

    private void startResident() {
        resident = ResidentTray.connect(inbox.directory(), new ResidentTray.Events() {
            public void ready() {
                if (trayMenu != null) trayMenu.dispose();
                if (tray != null) SystemTray.getSystemTray().remove(tray);
                tray = null;
                reminderTimer.stop();
                reminders();
            }
            public void disconnected() {
                inFlight.clear();
                if (!frame.isDisplayable()) return;
                if (tray == null) installTray();
                if (tray == null && !frame.isShowing()) restoreMainWindow();
                reminderTimer.restart();
            }
            public void check() { reminders(); }
            public void activate() { restoreMainWindow(); }
            public void exit() { restoreMainWindow(); requestExit(); }
            public void open(AgendaSelection.Ref ref) {
                if (visibleDialog() != null || guideActive()) restoreMainWindow();
                else openDesktopCardItem(ref);
            }
        });
    }

    private void installTray() {
        if (!SystemTray.isSupported()) return;
        try {
            tray = new TrayIcon(icon(32), "EasyDDL");
            tray.setImageAutoSize(true);
            tray.addActionListener(event -> SwingUtilities.invokeLater(this::restoreMainWindow));
            tray.addMouseListener(new MouseAdapter() {
                @Override public void mouseReleased(MouseEvent event) {
                    if (event.isPopupTrigger() || SwingUtilities.isRightMouseButton(event)) {
                        var info = MouseInfo.getPointerInfo();
                        Point anchor = info == null ? event.getPoint() : info.getLocation();
                        SwingUtilities.invokeLater(() -> {
                            if (tray == null || !frame.isDisplayable()) return;
                            if (trayMenu != null) trayMenu.dispose();
                            trayMenu = new TrayMenu(anchor, Workbench.this::restoreMainWindow, () -> {
                                restoreMainWindow();
                                requestExit();
                            });
                        });
                    }
                }
            });
            SystemTray.getSystemTray().add(tray);
        } catch (java.awt.AWTException unavailable) {
            tray = null;
        }
    }

    private Window visibleDialog() {
        Window current = frame;
        while (true) {
            Window child = null;
            for (Window window : current.getOwnedWindows()) {
                if (window instanceof java.awt.Dialog && window.isShowing()
                        && (child == null || window.isActive())) child = window;
            }
            if (child == null) return current == frame ? null : current;
            current = child;
        }
    }

    private void restoreMainWindow() {
        if (!frame.isDisplayable()) return;
        standbyTimer.stop();
        refreshDeadlineColors(System.currentTimeMillis());
        frame.setVisible(true);
        frame.setExtendedState(frame.getExtendedState() & ~JFrame.ICONIFIED);
        var dialog = visibleDialog();
        Window target = dialog == null ? frame : dialog;
        target.toFront();
        target.requestFocus();
        if (dialog != null) return;
        inlineAssignment.showing(workspace.is(WorkbenchPages.Page.AGENDA));
        maybeRecommendDesktopCard();
    }

    private void requestExit() {
        if (frame.isDisplayable()) inlineAssignment.requestExit(chaoxing.hasUnsavedAssignment(), frame::dispose);
    }

    private void exitForUpdate(UpdateSession.InstallAction install) {
        if (!frame.isDisplayable()) return;
        inlineAssignment.requestExit(chaoxing.hasUnsavedAssignment(), () -> {
            installationAfterExit = install;
            frame.dispose();
        });
    }

    private void installAfterExit() {
        if (installationAfterExit == null) return;
        try { installationAfterExit.open(); }
        catch (IOException | RuntimeException unavailable) {
            JOptionPane.showMessageDialog(null, "暂时无法启动安装。重新打开 EasyDDL 后可重试。", "软件更新", JOptionPane.ERROR_MESSAGE);
        }
    }

    record ReminderNotice(String title, String message) {}

    static ReminderNotice reminderNotice(Kind kind, String itemTitle, String stamp) {
        String title = kind == Kind.SCHEDULE ? "日程即将开始"
                : kind == Kind.OTHER ? "事项时间将至" : "即将截止";
        return new ReminderNotice(title, itemTitle + " · " + stamp);
    }

    /** Deadline reminders carry tray content only; there is deliberately no inline status field. */
    static boolean deliverReminder(ReminderNotice notice, java.util.function.BiPredicate<String, String> trayNotice) {
        return trayNotice.test(trayTitle(notice.title()), notice.message());
    }

    static String trayTitle(String title) {
        return "EasyDDL · " + title;
    }

    private void notice(String title, String message) {
        notice(title, message, BODY);
    }

    private void notice(String title, String message, Color color) {
        status.setText(title + " · " + message);
        status.setForeground(color);
        trayNotice(title, message);
    }

    private void trayNotice(String title, String message) {
        offerTrayMessage(trayTitle(title), message);
    }

    private boolean offerTrayMessage(String title, String message) {
        if (nativeTray()) return resident.notify(title, message, null);
        if (tray == null) return false;
        try {
            tray.displayMessage(title, message, TrayIcon.MessageType.INFO);
            return true;
        } catch (IllegalStateException | SecurityException unavailable) {
            return false;
        }
    }

    // Never close an editor, discard conversation state or pause a live source to save memory.
    private boolean mayStandby() {
        return nativeTray() && !handingOff && frame.isDisplayable() && !frame.isShowing()
                && !guideActive() && visibleDialog() == null && desktopDeadlineCard.canStandby()
                && workspace.is(WorkbenchPages.Page.AGENDA) && !search.isVisible() && search.query().isEmpty()
                && recoveredView == null && updateReview == null && channel == null && !actionFeedback.isVisible()
                && agentSession == null && intakeWorker == null && intakePage.canStandby()
                && !modelBusy && !learning && runningChat == null && !syncing && allSources == null
                && (webRefresh == null || webRefresh.isDone()) && checkingWebsite == null
                && courseRun == null && returnReview == null && queuedCourseWindow == null
                && queuedNoticeReviews.isEmpty() && workContentRead == null && !courseMedia.busy()
                && !notifications.running() && !Files.exists(inbox.directory().resolve("notifications.enabled"))
                && inlineAssignment.canStandby() && chaoxing.canStandby() && !updates.busy()
                && installationAfterExit == null && deviceSync.nextCheck() >= 0 && inFlight.isEmpty();
    }

    private long nextWake() throws IOException {
        long now = System.currentTimeMillis();
        long next = Math.min(inbox.nextReminder(now), deviceSync.nextCheck());
        for (var provider : readyCourseProviders())
            next = Math.min(next, courseSync.nextCheck(provider, now, courseScope(provider)));
        for (var receipt : pendingCourseReceipts.ordered()) next = Math.min(next, receipt.earliest());
        long feeds = feedChecks.plan(inbox.feeds(), inbox.rule(), now).nextCheck();
        if (feeds >= 0) next = Math.min(next, feeds);
        var website = PendingWebsites.next(inbox.pendingWebsites());
        if (website != null) next = Math.min(next, website.nextCheck());
        if (nextLearning > now) next = Math.min(next, nextLearning);
        if (!inbox.items().isEmpty()) {
            next = Math.min(next, LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli());
            if (desktopDeadlineCard.enabled()) next = Math.min(next, ResidentCard.nextChange(desktopCardEntries(), now));
            for (var row : desktopCardEntries()) {
                Long due = row.deadline().exactTime();
                if (due != null) next = Math.min(next, due);
            }
        }
        return DesktopStandby.wake(now, next);
    }

    private void prepareStandby() {
        if (!mayStandby()) return;
        try {
            long wake = nextWake();
            if (wake < 0) return;
            var token = DesktopStandby.nonce();
            var rows = desktopCardEntries();
            var card = desktopDeadlineCard.standbyFrame(rows);
            if (card == null) return;
            resident.publish(rows);
            resident.prepareStandby(token, wake, card, () -> {
                if (!mayStandby()) return;
                try {
                    if (nextWake() != wake || !rows.equals(desktopCardEntries())
                            || desktopDeadlineCard.enabled() != !card.isEmpty()) return;
                    DesktopStandby.save(inbox.directory(), token, LocalDate.now(zone), frame.getBounds(),
                            frame.getExtendedState(), agendaPosition(), rows);
                } catch (IOException unavailable) { return; }
                handingOff = true;
                stopActivationWatch.run();
                resident.handOff();
                frame.dispose();
            });
        } catch (IOException unavailable) {
            // Without a complete schedule leave the regular Java timers in charge.
        }
    }

    private void shutdown() {
        standbyTimer.stop();
        if (resident != null) resident.close();
        if (spotlight() != null) spotlight().dispose();
        updates.close();
        guideTimer.stop();
        stopWorkContent();
        if (trayMenu != null) trayMenu.dispose();
        desktopDeadlineCard.stop();
        syncTimer.stop();
        if (allSources != null) {
            allSources.cancel();
            allSources = null;
        }
        if (webRefresh != null) webRefresh.cancel(true);
        reminderTimer.stop();
        reminderDue.stop();
        homeworkTimer.stop();
        courseTimer.stop();
        workContentTimer.stop();
        deviceSync.stop();
        notifications.stop();
        if (inlineAssignment != null) inlineAssignment.close();
        courseMedia.close();
        chaoxing.stop();
        if (tray != null) SystemTray.getSystemTray().remove(tray);
    }

    private String date(long value) {
        return TIME.format(Instant.ofEpochMilli(value).atZone(zone));
    }

    private static String describe(Rule rule, boolean detailed) {
        String offset = rule.reminderHours() == 0 ? "默认关闭截止提醒" : "默认提前 " + rule.reminderHours() + " 小时提醒";
        if (!rule.scopes().isEmpty() || !rule.chatGroups().isEmpty() || !rule.webScopes().isEmpty() || rule.currentQqCourses() || !rule.chatAdditions().isEmpty()) {
            String timing = offset + (detailed ? " · " + (rule.notifyChanges() ? "通知改期" : "关闭改期提醒") : "");
            return String.join(detailed ? "\n" : "  /  ", rule.sourceSummaries()) + (detailed ? "\n" : " · ") + timing;
        }
        String from = String.join("、", rule.sources().stream().map(source -> switch (source) {
            case IMPORT -> "网页 / 导入";
            case CHAOXING -> rule.courseSourceLabel();
            default -> source.label;
        }).toList());
        String types = String.join("、", rule.kinds().stream().map(item -> item.label).toList());
        String basics = from + " · " + types + " · " + offset;
        if (detailed) basics += "\n" + (rule.notifyChanges() ? "通知改期" : "关闭改期提醒");
        if (!rule.keywords().isEmpty()) basics += (detailed ? "\n" : " · ") + "关键词 " + String.join("、", rule.keywords());
        if (!rule.topicKeywords().isEmpty()) basics += (detailed ? "\n" : " · ") + "主题词 " + String.join("、", rule.topicKeywords());
        if (!rule.excludedKeywords().isEmpty()) basics += (detailed ? "\n" : " · ") + "排除 " + String.join("、", rule.excludedKeywords());
        return basics;
    }

    static JTextArea wrapped(String text, java.awt.Color back) {
        JTextArea plain = area("", 0);
        plain.setEditable(false);
        plain.setForeground(BODY);
        if (plain.getCaret() instanceof javax.swing.text.DefaultCaret caret)
            caret.setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE);
        plain.setText(text);
        plain.setColumns(0);
        plain.setOpaque(true);
        plain.setBackground(back);
        plain.setMargin(new java.awt.Insets(1, 0, 1, 0));
        plain.setBorder(null);
        return plain;
    }

    private static JScrollPane scroll(Component component) {
        JScrollPane pane = new JScrollPane(component);
        pane.setBorder(BorderFactory.createLineBorder(EDGE));
        pane.getViewport().setBackground(PAPER);
        pane.getVerticalScrollBar().setUnitIncrement(16);
        styleScrollPane(pane);
        return pane;
    }

    private static final class DetailViewport extends JPanel implements Scrollable {
        DetailViewport() {
            setLayout(new BorderLayout());
            setBackground(SURFACE);
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int axis, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int axis, int direction) { return Math.max(16, visible.height - 16); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }


    private final class DateCell extends JPanel {
        static final int WIDTH = 84;
        static final int DOT_X = 13;
        private final int axisY;
        private final int stemEnd;
        private final boolean past;
        private final boolean current;
        private final int dashPhase;
        private final DateNode node;

        DateCell(Timeline.Slot slot, LocalDate today, List<Item> pending, List<Item> completed, int axisY) {
            super(null);
            this.axisY = axisY;
            Timeline.Day day = slot.day();
            past = day.date().isBefore(today);
            current = day.date().equals(today);
            dashPhase = slot.left() % 9;
            setOpaque(false);
            stemEnd = day.count() == 0 ? axisY : axisItemTop(slot.above(), axisY, day.count() - 1) + 12;
            DateNode node = new DateNode(day, today, completed);
            this.node = node;
            var markerItems = pending.isEmpty() ? completed : pending;
            if (markerItems.isEmpty()) node.setForeground(past ? HISTORY_LINE : AXIS_LINE);
            else setAxisDeadlineColor(node, markerItems);
            if (current) todayNode = node;
            node.setBounds(0, axisY - 21, WIDTH, 42);
            add(node);
            if (!completed.isEmpty()) {
                String text = completed.size() == 1 ? ItemActions.state(true, completed.getFirst().submitted(),
                        completed.getFirst().general().status()) + " · " + title(completed.getFirst()) : "已处理 " + completed.size();
                JButton trace = new JButton(text);
                trace.putClientProperty("html.disable", true);
                trace.setForeground(MUTED);
                trace.setFont(font(SUPPORTING_TEXT_SIZE, false));
                trace.setContentAreaFilled(false);
                trace.setBorder(BorderFactory.createEmptyBorder());
                trace.setHorizontalAlignment(JButton.LEFT);
                trace.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
                trace.setToolTipText(text);
                trace.addActionListener(event -> showCompleted(day.date(), completed));
                trace.setBounds(DOT_X + 7, axisY + 4, WIDTH - DOT_X - 14, 17);
                add(trace, 0);
            }
        }

        @Override protected void paintComponent(Graphics g) {
            int historyEnd = past ? getWidth() : current ? DOT_X : 0;
            if (historyEnd > 0) {
                g.setColor(HISTORY_LINE);
                for (int x = -dashPhase; x < historyEnd; x += 9) {
                    if (x + 4 >= 0) g.drawLine(Math.max(0, x), axisY, Math.min(x + 4, historyEnd - 1), axisY);
                }
            }
            g.setColor(AXIS_LINE);
            if (historyEnd < getWidth()) g.drawLine(historyEnd, axisY, getWidth(), axisY);
            g.drawLine(DOT_X, axisY, DOT_X, stemEnd);
        }
    }

    private JButton axisItem(Item item) {
        var stamp = point(item);
        String timing = withCourseOpenAction(item, stamp.axisCaption(item.kind(), dateUnconfirmed(item),
                item.amended() || item.general().status() == GeneralItems.Status.RESCHEDULED));
        JButton preview = new JButton() {
            @Override protected void paintComponent(Graphics canvas) {
                boolean active = selected == item.id();
                if (active || getModel().isRollover() || hasFocus()) {
                    var g = (Graphics2D) canvas.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(active ? SELECTED : RAIL);
                    g.fillRoundRect(0, 0, getWidth(), getHeight() - 1, 6, 6);
                    if (hasFocus()) {
                        g.setColor(OCHRE);
                        g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 2, 6, 6);
                    }
                    g.dispose();
                }
                super.paintComponent(canvas);
            }
        };
        preview.setContentAreaFilled(false);
        preview.setFocusPainted(false);
        preview.setOpaque(false);
        preview.setRolloverEnabled(true);
        boolean single = dateRow == AgendaLayout.AXIS_SINGLE_LINE;
        preview.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, EDGE),
                BorderFactory.createEmptyBorder(1, 0, single ? 1 : 4, 0)));
        preview.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        preview.setLayout(single ? new BorderLayout(4, 0) : new java.awt.GridLayout(2, 1));
        String title = title(item);
        preview.add(ellipsisLabel(Timeline.previewTitle(item.kind(), title, item.general().articleDecision() && title.equals(item.title())),
                13, INK, selected == item.id()), BorderLayout.CENTER);
        String compactTime = timing;
        if (single && !stamp.time().isEmpty() && timing.equals(stamp.time() + " 截止")) compactTime = stamp.time();
        var caption = new DeadlineCaption(compactTime, SUPPORTING_TEXT_SIZE, false, Timeline.DeadlineStatus.UNDATED);
        setAxisDeadlineColor(caption, List.of(item));
        if (single && caption.getPreferredSize().width > 76)
            caption.setPreferredSize(new Dimension(76, caption.getPreferredSize().height));
        preview.add(caption, BorderLayout.EAST);
        preview.getAccessibleContext().setAccessibleName("打开事项 " + title + "，" + timing);
        preview.setToolTipText(title + " · " + timing);
        preview.addActionListener(event -> openAxisItem(item));
        return preview;
    }

    private static final class DateGap extends JPanel {
        private final int axisY;
        DateGap(int axisY) {
            this.axisY = axisY;
            setOpaque(false);
        }

        @Override protected void paintComponent(Graphics g) {
            g.setColor(AXIS_LINE);
            g.drawLine(0, axisY, getWidth(), axisY);
            var clip = g.getClipBounds();
            int start = clip == null ? 0 : clip.x;
            int end = clip == null ? getWidth() : Math.min(getWidth(), clip.x + clip.width);
            int step = DateCell.WIDTH;
            for (int x = start / step * step + DateCell.DOT_X; x < end; x += step) {
                if (x + 2 >= start) g.fillOval(x - 2, axisY - 2, 4, 4);
            }
        }
    }

    private static final class DateViewport extends javax.swing.JViewport {
        private static final int EDGE_FADE = 19;

        DateViewport() { setScrollMode(SIMPLE_SCROLL_MODE); }

        @Override protected void paintChildren(Graphics canvas) {
            super.paintChildren(canvas);
            var position = getViewPosition();
            var content = getViewSize();
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;
            int horizontal = Math.min(EDGE_FADE, width / 3);
            int vertical = Math.min(EDGE_FADE, height / 3);
            int left = Math.min(horizontal, position.x);
            int right = Math.min(horizontal, content.width - position.x - width);
            int top = Math.min(vertical, position.y);
            int bottom = Math.min(vertical, content.height - position.y - height);
            var g = (Graphics2D) canvas.create();
            var clear = new java.awt.Color(PAPER.getRed(), PAPER.getGreen(), PAPER.getBlue(), 0);
            if (left > 0) gradient(g, PAPER, clear, 0, 0, left, 0, 0, 0, left, height);
            if (right > 0) gradient(g, PAPER, clear, width, 0, width - right, 0, width - right, 0, right, height);
            if (top > 0) gradient(g, PAPER, clear, 0, 0, 0, top, 0, 0, width, top);
            if (bottom > 0) gradient(g, PAPER, clear, 0, height, 0, height - bottom, 0, height - bottom, width, bottom);
            g.dispose();
        }

        private static void gradient(Graphics2D g, java.awt.Color edge, java.awt.Color clear, int x1, int y1, int x2, int y2,
                                     int x, int y, int width, int height) {
            g.setPaint(new java.awt.GradientPaint(x1, y1, edge, x2, y2, clear));
            g.fillRect(x, y, width, height);
        }
    }

    private final class DateNode extends JButton {
        private final Timeline.Day day;
        private final String label;
        private final Timer focusFade = new Timer(15, event -> tickFocus());
        private Timeline.DeadlineStatus tone;
        private boolean historical = true;
        private float focusGlow;
        private long focusStarted;

        DateNode(Timeline.Day day, LocalDate today, List<Item> completed) {
            this.day = day;
            label = Timeline.label(day.date(), today);
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setRolloverEnabled(true);
            getAccessibleContext().setAccessibleName(label + (day.count() > 0 ? "，" + day.count() + " 项" : ""));
            setEnabled(day.count() > 0 || !completed.isEmpty());
            addActionListener(event -> {
                boolean keyboard = isFocusOwner();
                if (day.count() == 0) showCompleted(day.date(), completed);
                else {
                    updateReview = null;
                    axisSelected = -1;
                    beforeSearch = null;
                    dayFilter = day.date().equals(dayFilter) ? null : day.date();
                    render(selected);
                    if (keyboard) {
                        var chosen = dayFilter;
                        SwingUtilities.invokeLater(() -> {
                            if (chosen != null) focusAxisDay(chosen);
                            else if (dateScroll != null) dateScroll.requestFocusInWindow();
                        });
                    }
                }
            });
        }

        @Override protected void paintComponent(Graphics canvas) {
            var g = (Graphics2D) canvas.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int x = DateCell.DOT_X;
            boolean active = day.date().equals(dayFilter);
            boolean focused = day.date().equals(selectedAxisDay);
            boolean nearest = day.date().equals(nearestAxisDay);
            if (focused) {
                if (!motionEnabled()) {
                    focusGlow = 1;
                    focusFade.stop();
                } else if (focusGlow < 1 && !focusFade.isRunning()) {
                    focusStarted = System.nanoTime();
                    focusFade.start();
                }
            } else {
                focusGlow = 0;
                focusFade.stop();
            }
            if (active || getModel().isRollover() || hasFocus()) {
                g.setColor(active ? SELECTED : RAIL);
                g.fillRoundRect(x + 5, 3, getWidth() - x - 9, 17, 6, 6);
                if (hasFocus()) {
                    g.setColor(OCHRE);
                    g.drawRoundRect(x + 5, 3, getWidth() - x - 10, 16, 6, 6);
                }
            }
            boolean today = label.equals("今天");
            int radius = active || today ? 5 : day.count() > 0 ? 4 : 3;
            if (tone == null) {
                g.setColor(today ? INK : getForeground());
                g.fillOval(x - radius, 21 - radius, radius * 2, radius * 2);
            } else paintDeadlineMark(g, tone, historical, x - radius, 21 - radius, radius * 2);
            int ring = TimelineFocus.ringPriority(focused, nearest);
            if (ring > 0) {
                // Emphasis is a thin ring: never a larger urgent fill, and selection outranks nearest.
                var tint = ring == 2 ? ACCENT_TEXT : OCHRE;
                int alpha = Math.round(255 * (ring == 2 ? .18f + .27f * focusGlow : .42f));
                g.setColor(new Color(tint.getRed(), tint.getGreen(), tint.getBlue(), alpha));
                g.setStroke(new java.awt.BasicStroke(ring == 2 ? 1.4f : 1.1f));
                int ringRadius = radius + 3;
                g.draw(new java.awt.geom.Ellipse2D.Double(x - ringRadius, 21 - ringRadius,
                        ringRadius * 2, ringRadius * 2));
            }
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            var text = new java.awt.font.TextLayout(label, font(13, today || active), g.getFontRenderContext());
            int start = x + 8;
            double available = getWidth() - start - 3;
            double scale = Math.min(dateLabelScale(getParent().getX() + getX() + x), available / Math.max(1, text.getBounds().getMaxX()));
            g.setColor(today || active || focused ? INK : MUTED);
            if (scale > 0) {
                g.translate(start, 17);
                g.scale(scale, scale);
                text.draw(g, 0, 0);
            }
            g.dispose();
        }

        private void tickFocus() {
            if (!isShowing()) {
                focusFade.stop();
                return;
            }
            float elapsed = Math.min(1f, (System.nanoTime() - focusStarted) / (float) (MOTION_MILLIS * 1_000_000L));
            focusGlow = (float) revealProgress(elapsed);
            repaint();
            if (elapsed >= 1f) focusFade.stop();
        }

        @Override public void removeNotify() {
            focusFade.stop();
            super.removeNotify();
        }
    }

    private boolean ask(String title, Object body, String confirm) {
        return JOptionPane.showOptionDialog(frame, body, title, JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{confirm, "取消"}, confirm) == 0;
    }

    private void error(String message) {
        JOptionPane.showMessageDialog(frame, message, "EasyDDL", JOptionPane.ERROR_MESSAGE);
    }

    private void apply(IoAction action) {
        try {
            action.run();
        } catch (IOException problem) {
            error("保存本机数据失败。\n" + problem.getMessage());
        }
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }
}
