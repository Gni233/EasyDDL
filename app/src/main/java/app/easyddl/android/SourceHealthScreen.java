package app.easyddl.android;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import app.easyddl.core.AgendaSource;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.CourseDeadlineReview;
import app.easyddl.core.CourseProgress;
import app.easyddl.core.FeedChecks;
import app.easyddl.core.FeedRefresh;
import app.easyddl.core.Intake;
import app.easyddl.core.InstructionPlan;
import app.easyddl.core.IntakeConnections;
import app.easyddl.core.NotificationReplay;
import app.easyddl.core.SourceStatistics;
import app.easyddl.core.SourceStatistics.Connection;
import app.easyddl.core.SourceStatistics.Health;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static app.easyddl.core.VisualMetrics.*;

final class SourceHealthScreen {
    record Actions(Runnable onCheckAll, Runnable onUpdates, Runnable onSettings, java.util.function.Consumer<Row> onRecover,
                   java.util.function.Consumer<Provider> onDeadlineReview, java.util.function.Consumer<Provider> onCourse) {}
    enum RecoveryKind { COURSE, CHAT, APP, NOTIFICATIONS, WEB, PENDING_WEB, CALENDAR_ADDRESS }
    record Recovery(RecoveryKind kind, String key, String caption) {}
    record Row(String label, String type, String status, String coverage, Connection connection, Recovery recovery) {}
    record Snapshot(List<Row> rows, SourceStatistics.Snapshot statistics, Map<String, Integer> deadlineGaps,
                    int saveFailures) {
        Snapshot { rows = List.copyOf(rows); deadlineGaps = Map.copyOf(deadlineGaps); }
    }

    private SourceHealthScreen() {}

    static List<Row> connections(Context app, Preferences preferences, InstructionPlan.Snapshot snapshot) {
        var rule = snapshot.intake();
        var rows = new ArrayList<Row>();
        readCourses(app, rule, snapshot.implicitIntakeDefaults(), rows);
        readNotifications(app, preferences, rule, snapshot.implicitIntakeDefaults(), rows);
        readWeb(app, preferences, rule, snapshot.feeds(), rows);
        rows.sort(Comparator.comparingInt(row -> priority(row.connection().recentHealth())));
        return rows;
    }

    static Snapshot read(Context context) {
        var app = context.getApplicationContext();
        var preferences = new Preferences(app);
        var rows = connections(app, preferences, preferences.ruleSnapshot());
        var connections = rows.stream().map(Row::connection).collect(java.util.stream.Collectors.toList());
        long now = System.currentTimeMillis();
        var zone = ZoneId.systemDefault();
        var history = new SourceIntakeHistory.Input(0, List.of(), List.of());
        var deadlineGaps = new HashMap<String, Integer>();
        try (var inbox = new InboxStore(app)) {
            history = inbox.sourceIntakeHistory(now, zone);
            for (var provider : CourseLinks.ACTIVE_PROVIDERS) {
                String key = "course:" + provider.name();
                if (rows.stream().anyMatch(row -> row.connection().key().equals(key))) {
                    deadlineGaps.put(key, inbox.courseDeadlineGaps(provider, now).size());
                }
            }
        } catch (android.database.sqlite.SQLiteException unavailable) {
            android.util.Log.w("EasyDdl", "Could not read local intake statistics.");
        }
        var statistics = SourceStatistics.compute(now, zone, history.startedAt(), connections, history.originals(), history.items());
        return new Snapshot(rows, statistics, deadlineGaps, preferences.notificationSaveFailures());
    }

    private static void readCourses(Context app, Intake.Rule rule, boolean implicit, List<Row> rows) {
        var courses = new CourseSync(app);
        for (var provider : CourseLinks.ACTIVE_PROVIDERS) {
            var course = courses.sourceHealth(provider, rule);
            if ((!course.active() || implicit) && !course.connected() && course.state().isEmpty()) {
                rows.add(new Row(provider.label, "课程平台", state(Health.UNKNOWN, "尚未设置汇入"), "", new Connection("course:" + provider.name(),
                        false, false, false, Health.UNKNOWN, 0, 0, false), null));
                continue;
            }
            boolean checking = CourseSyncJob.checkingAll(provider, course.scope());
            String current = CourseProgress.hash(course.scope());
            var attempt = course.attempt();
            var complete = course.complete();
            boolean verified = complete != null && complete.matches(current);
            var health = !course.active() ? Health.PAUSED : checking ? Health.CHECKING : switch (course.state()) {
                case "LOGIN", "UNAVAILABLE", "PARTIAL" -> Health.ATTENTION;
                case "READY" -> verified ? Health.HEALTHY : Health.UNKNOWN;
                default -> course.connected() ? Health.UNKNOWN : Health.ATTENTION;
            };
            String status = switch (health) {
                case PAUSED -> state(Health.PAUSED, "");
                case CHECKING -> state(Health.CHECKING, "");
                case HEALTHY -> state(Health.HEALTHY, "");
                case UNKNOWN -> state(Health.UNKNOWN, "");
                case ATTENTION -> state(Health.ATTENTION, switch (course.state()) {
                    case "LOGIN" -> "需重新登录";
                    case "UNAVAILABLE" -> "课程页不可用";
                    case "PARTIAL" -> "部分课程待核对";
                    default -> "需连接";
                });
            };
            var coverage = new ArrayList<String>(2);
            if (course.state().equals("PARTIAL") && attempt.matches(current) && attempt.hasCounts() && attempt.total() > 0) {
                coverage.add("本次核对 " + attempt.checked() + "/" + attempt.total() + " 门");
            }
            if (complete != null) coverage.add((verified ? "上次完整核对 " : "先前范围核对 ") + complete.checked() + "/" + complete.total()
                    + " 门" + (complete.term().isEmpty() ? "" : " · " + complete.term()));
            String caption = switch (health) {
                case ATTENTION -> switch (course.state()) {
                    case "LOGIN" -> "重新登录";
                    case "PARTIAL", "UNAVAILABLE" -> "继续检查";
                    default -> "连接";
                };
                case UNKNOWN -> "检查课程";
                default -> "";
            };
            rows.add(new Row(provider.label, "课程平台", status, String.join("\n", coverage), new Connection("course:" + provider.name(),
                    true, course.connected(), course.active(), health, attempt.matches(current) ? attempt.at() : 0,
                    complete == null ? 0 : complete.at(), health == Health.HEALTHY),
                    caption.isEmpty() ? null : new Recovery(RecoveryKind.COURSE, provider.name(), caption)));
        }
    }

    private static void readNotifications(Context app, Preferences preferences, Intake.Rule rule, boolean implicit, List<Row> rows) {
        boolean granted = NotificationCapture.granted(app);
        boolean connected = granted && NotificationCapture.isConnected();
        boolean enabled = preferences.capturing();
        var directory = app.getFilesDir().toPath();
        for (var source : NotificationReplay.SOURCES) {
            if (NotificationReplay.scope(rule, source).isEmpty()) continue;
            var body = preferences.notificationBody(source, rule);
            long admitted = preferences.lastNotification(source, rule);
            var saved = NotificationReplay.checkedCoverage(directory, rule, source);
            var check = saved == null ? null : saved.latest();
            if (implicit && body.latest() == 0 && saved == null && admitted == 0) continue;
            var replay = check == null ? NotificationCheck.NONE
                    : new NotificationCheck(check.at(), saved.lastBodyReadAt(),
                            check.outcome() == NotificationReplay.Outcome.UNAVAILABLE ? -1 : check.count().readable(), check.outcome());
            rows.add(notification("notification:" + source.name(), source.label, RecoveryKind.CHAT, source.name(), connected, granted, enabled, body, admitted, replay));
        }
        long now = System.currentTimeMillis();
        for (var binding : preferences.appNotices().values()) {
            var review = preferences.appNoticeReview(binding, now);
            var check = preferences.appNoticeCheck(review);
            var replay = check == null ? NotificationCheck.NONE
                    : new NotificationCheck(check.at(), check.lastBodyReadAt(), check.readable(),
                            check.complete() ? NotificationReplay.Outcome.CHECKED : NotificationReplay.Outcome.PARTIAL);
            rows.add(notification(AgendaSource.applicationKey(binding.identity()), binding.label(), RecoveryKind.APP, binding.identity(), connected, granted, enabled,
                    preferences.appNoticeBody(review), 0, replay));
        }
    }

    private record NotificationCheck(long at, long lastBodyReadAt, int readable, NotificationReplay.Outcome outcome) {
        static final NotificationCheck NONE = new NotificationCheck(0, 0, -1, null);
    }

    private static Row notification(String key, String label, RecoveryKind kind, String identity, boolean connected, boolean granted, boolean enabled,
                                    Preferences.NotificationBody body, long admitted, NotificationCheck check) {
        long directRead = Math.max(body.lastReadAt(), admitted);
        long liveAttempt = Math.max(Math.abs(body.latest()), admitted);
        long lastAttempt = Math.max(check.at(), liveAttempt);
        long lastSuccess = Math.max(directRead, check.lastBodyReadAt());
        boolean latestCheck = check.outcome() != null && check.at() >= liveAttempt;
        Health health;
        String status;
        if (!granted) { health = Health.ATTENTION; status = state(health, "需授权"); }
        else if (!enabled) { health = Health.PAUSED; status = state(health, ""); }
        else if (!connected) { health = Health.ATTENTION; status = state(health, "通知等待连接"); }
        else if (latestCheck && check.outcome() == NotificationReplay.Outcome.PARTIAL) { health = Health.ATTENTION; status = state(health, "部分已读"); }
        else if (latestCheck && check.outcome() == NotificationReplay.Outcome.UNAVAILABLE) { health = Health.ATTENTION; status = state(health, "暂未读到通知"); }
        else if (latestCheck && check.readable() == 0) { health = Health.UNKNOWN; status = state(health, "暂无留存正文"); }
        else if (body.latest() < 0 && -body.latest() > lastSuccess) { health = Health.ATTENTION; status = state(health, "最近通知无正文"); }
        else if (lastSuccess > 0 && lastSuccess >= lastAttempt) { health = Health.HEALTHY; status = state(health, ""); }
        else { health = Health.UNKNOWN; status = state(health, "等待通知检查"); }
        String coverage = health == Health.HEALTHY && directRead > check.at() ? "最近已读到通知正文"
                : check.readable() >= 0 ? "系统保留通知有正文 " + check.readable() + " 条" : "";
        String caption = !granted ? "授权后补查" : !enabled ? "开启采集并补查" : !connected ? "重新接入并补查" : "补查通知";
        if (kind == RecoveryKind.NOTIFICATIONS) caption = "查看通知接入";
        return new Row(label, "系统通知", status, coverage, new Connection(key, true, connected, enabled, health, lastAttempt,
                lastSuccess, health == Health.HEALTHY),
                health == Health.HEALTHY ? null : new Recovery(kind, identity, caption));
    }

    private static void readWeb(Context app, Preferences preferences, Intake.Rule rule, List<String> feeds, List<Row> rows) {
        var checks = WebFeedJob.checks(app).health(feeds, rule);
        for (var entry : checks.entrySet()) {
            String address = entry.getKey();
            var check = entry.getValue();
            boolean checking = check.active() && WebFeedJob.checking(FeedRefresh.Target.from(rule, address));
            var health = checking ? Health.CHECKING : check.health();
            String status = switch (health) {
                case HEALTHY -> state(health, "");
                case CHECKING -> state(health, checking ? "" : "部分已读");
                case ATTENTION -> state(health, check.latestAttempt() == FeedChecks.Attempt.PERMISSION_REQUIRED ? "需权限" : "检查失败");
                case PAUSED -> state(health, "");
                case UNKNOWN -> state(health, "");
            };
            boolean calendar = rule.calendarFeed(address);
            var named = rule.websiteNames().get(address);
            String label = named == null ? FeedChecks.label(address) : named.publisher();
            String coverage = calendar ? check.calendarDetail() : check.announcements() < 0 ? "" : "读取公告 " + check.announcements() + " 条";
            if (!coverage.isEmpty() && check.coverage() == FeedChecks.Coverage.PREVIOUS) coverage += " · 先前范围";
            rows.add(new Row(label, calendar ? "日历" : "网页", status, coverage, new Connection(AgendaSource.websiteKey(address),
                    true, check.lastSuccessAt() > 0, check.active(), health, check.lastAttemptAt(), check.lastSuccessAt(), check.currentCoverage()),
                    health == Health.CHECKING || health == Health.HEALTHY ? null : new Recovery(RecoveryKind.WEB, address,
                    health == Health.PAUSED ? "管理来源" : "检查来源")));
        }
        for (var pending : preferences.pendingWebsites()) {
            rows.add(waiting("pending:" + pending.id(), pending.candidate().publisher(), "网页", "待接入",
                    new Recovery(RecoveryKind.PENDING_WEB, pending.id(), "校对网页地址")));
        }
        if (preferences.calendarAddressPending()) rows.add(waiting("pending:calendar", "日历", "日历", "待补地址",
                new Recovery(RecoveryKind.CALENDAR_ADDRESS, "", "填写日历地址")));
    }

    private static Row waiting(String key, String label, String type, String status, Recovery recovery) {
        return new Row(label, type, state(Health.ATTENTION, status), "",
                new Connection(key, true, false, false, Health.ATTENTION, 0, 0, false), recovery);
    }

    /** Canonical shared state word, plus the source-specific next step when there is one. */
    private static String state(Health health, String detail) {
        return detail == null || detail.isBlank() ? health.label : health.label + " · " + detail;
    }

    private static int priority(Health health) {
        return switch (health) {
            case ATTENTION -> 0;
            case CHECKING -> 1;
            case UNKNOWN -> 2;
            case HEALTHY -> 3;
            case PAUSED -> 4;
        };
    }

    static void add(Paper ui, LinearLayout body, Snapshot view, int unreadUpdates, boolean checking, String feedback, Actions actions) {
        var header = ui.row();
        var heading = ui.text("来源", PAGE_TITLE_SIZE, ui.colors.ink(), true);
        ui.heading(heading);
        ui.weight(header, heading);
        var refresh = ui.button(checking ? "检查中…" : "⟳ 检查全部", false, actions.onCheckAll());
        refresh.setEnabled(!checking);
        ui.marginButton(header, refresh);
        ui.add(body, header, 0);

        var links = ui.row();
        links.addView(ui.quietButton(unreadUpdates > 0 ? "更新 · " + unreadUpdates : "更新", actions.onUpdates()));
        ui.marginButton(links, ui.quietButton("设置", actions.onSettings()));
        ui.add(body, links, 0);
        if (!feedback.isEmpty()) {
            var summary = ui.text("本次来源检查", SECTION_SIZE, ui.colors.ink(), true);
            ui.heading(summary);
            ui.add(body, summary, 7);
            var result = ui.text(feedback, 12, ui.colors.muted(), false);
            result.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
            ui.add(body, result, 3);
        }
        if (view.saveFailures() > 0) {
            var warning = ui.text("最近有 " + view.saveFailures() + " 条通知未能保存，请检查本机存储空间后重试。",
                    12, ui.colors.ochre(), false);
            warning.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
            ui.add(body, warning, 7);
        }

        var statistics = view.statistics();
        var overview = ui.panel(ui.colors.rail());
        overview.setBackground(ui.shape(ui.colors.rail(), ui.colors.rail(), CARD_RADIUS));
        var first = ui.row();
        first.setGravity(Gravity.TOP);
        stat(ui, first, Integer.toString(statistics.connectedCount()), "已接入来源");
        stat(ui, first, Integer.toString(statistics.automaticHealthyCount()), "正常自动汇入");
        ui.add(overview, first, 0);
        var configuration = body.getResources().getConfiguration();
        boolean wide = configuration.screenWidthDp >= 620 && configuration.fontScale < 1.25f;
        var second = wide ? first : ui.row();
        second.setGravity(Gravity.TOP);
        weekStat(ui, second, statistics, statistics.weekOriginals(), "本周收录原文");
        weekStat(ui, second, statistics, statistics.weekNewItems(), "本周本机新增");
        if (!wide) ui.add(overview, second, SPACING_MEDIUM);
        ui.add(overview, ui.text(SourceCheckSummary.weeklyScope(statistics.weekCoverageComplete(),
                statistics.trackingStartedAt() > 0, statistics.weekNewItems()), 12, ui.colors.muted(), false), 5);
        ui.add(body, overview, SPACING_SMALL);

        if (view.rows().isEmpty()) {
            ui.add(body, ui.text("还没有接入来源。可在「汇入」添加。", 14, ui.colors.muted(), false), 16);
            return;
        }
        var connections = ui.panel(ui.colors.surface());
        for (var row : view.rows()) {
            if (connections.getChildCount() > 0) ui.line(connections, 0);
            addSource(ui, connections, row, statistics.sources().get(row.connection().key()),
                    statistics.trackingStartedAt() > 0, view.deadlineGaps().getOrDefault(row.connection().key(), 0), actions);
        }
        ui.add(body, connections, SPACING_LARGE);
    }

    private static void stat(Paper ui, LinearLayout row, String value, String label) {
        stat(ui, row, value, label, "");
    }

    private static void stat(Paper ui, LinearLayout row, String value, String label, String spokenValue) {
        var view = ui.column();
        groupForScreenReader(view);
        var number = ui.text(value, DEADLINE_TIME_SIZE, ui.colors.ink(), true);
        number.setFontFeatureSettings("tnum");
        if (!spokenValue.isEmpty()) {
            number.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo node) {
                    super.onInitializeAccessibilityNodeInfo(host, node);
                    // Keep the visual symbol and expose its meaning, not a guessed numeric total.
                    node.setText(spokenValue);
                }
            });
        }
        ui.add(view, number, 0);
        ui.add(view, ui.text(label, CAPTION_SIZE, ui.colors.muted(), false), 1);
        ui.weight(row, view);
    }

    private static void weekStat(Paper ui, LinearLayout row, SourceStatistics.Snapshot statistics, int count, String label) {
        String value = java.text.NumberFormat.getIntegerInstance().format(count);
        boolean complete = statistics.weekCoverageComplete();
        String visible = complete ? value : count == 0 ? "—" : "≥ " + value;
        String spoken = SourceCheckSummary.weeklyValueSpeech(complete, statistics.trackingStartedAt() > 0, count, value);
        stat(ui, row, visible, label, spoken);
    }

    private static void groupForScreenReader(LinearLayout view) {
        // Groups contain text only; recovery and course actions remain separate focus targets.
        if (android.os.Build.VERSION.SDK_INT >= 28) view.setScreenReaderFocusable(true);
        else view.setFocusable(true);
    }

    private static void addSource(Paper ui, LinearLayout body, Row row, SourceStatistics.SourceSummary statistics, boolean tracked,
                                  int deadlineGaps, Actions actions) {
        var card = ui.column();
        card.setPadding(0, ui.dp(SPACING_SMALL), 0, ui.dp(SPACING_SMALL));
        var details = ui.column();
        groupForScreenReader(details);
        var title = ui.row();
        var name = ui.text(row.label(), 16, ui.colors.ink(), true);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        int tint = row.connection().recentHealth() == Health.HEALTHY ? ui.colors.green()
                : row.connection().recentHealth() == Health.ATTENTION ? ui.colors.ochre() : ui.colors.muted();
        var status = ui.text(row.status(), CAPTION_SIZE, tint, true);
        status.setPadding(ui.dp(7), ui.dp(4), ui.dp(7), ui.dp(4));
        status.setBackground(ui.shape(ui.colors.rail(), ui.colors.rail(), BUTTON_RADIUS));
        int available = ui.dp(Math.min(680, body.getResources().getConfiguration().screenWidthDp) - 2 * SPACING_LARGE)
                - body.getPaddingLeft() - body.getPaddingRight();
        float needed = name.getPaint().measureText(row.label()) + status.getPaint().measureText(row.status()) + ui.dp(23);
        if (needed > available) {
            title.setOrientation(LinearLayout.VERTICAL);
            title.setGravity(Gravity.START);
            title.addView(name, new LinearLayout.LayoutParams(-1, -2));
            var label = new LinearLayout.LayoutParams(-2, -2);
            label.topMargin = ui.dp(3);
            title.addView(status, label);
        } else {
            ui.weight(title, name);
            ui.marginButton(title, status);
        }
        ui.add(details, title, 0);
        String coverage = row.coverage().isEmpty() ? row.type() : row.type() + " · " + row.coverage();
        ui.add(details, ui.text(coverage, 13, ui.colors.muted(), false), 3);
        long success = row.connection().lastSuccessAt();
        if (success > 0) ui.add(details, ui.text("最近成功 · " + Reminders.date(success), 12, ui.colors.muted(), false), 3);
        if (tracked && statistics != null && statistics.totalOriginals() > 0) {
            ui.add(details, ui.text("近 7 天已记录 " + statistics.totalOriginals() + " 条", 12, ui.colors.muted(), false), 3);
        }
        ui.add(card, details, 0);
        if (row.recovery() != null) {
            var button = ui.quietButton(row.recovery().caption(), () -> actions.onRecover().accept(row));
            button.setContentDescription(row.recovery().caption() + " · " + row.label());
            addSourceAction(ui, card, button);
        }
        if (row.connection().key().startsWith("course:") && row.recovery() == null) {
            var provider = Provider.valueOf(row.connection().key().substring("course:".length()));
            String caption = row.connection().connected() ? "打开课程平台" : IntakeConnections.ADD_COURSE;
            var button = ui.quietButton(caption, () -> actions.onCourse().accept(provider));
            button.setContentDescription(caption + " · " + row.label());
            addSourceAction(ui, card, button);
        }
        if (deadlineGaps > 0) {
            var provider = Provider.valueOf(row.connection().key().substring("course:".length()));
            String caption = CourseDeadlineReview.caption(deadlineGaps);
            var button = ui.quietButton(caption, () -> actions.onDeadlineReview().accept(provider));
            button.setContentDescription(caption + " · " + row.label());
            addSourceAction(ui, card, button);
        }
        ui.add(body, card, 0);
    }

    private static void addSourceAction(Paper ui, LinearLayout card, android.widget.Button button) {
        var bounds = new LinearLayout.LayoutParams(-2, -2);
        bounds.topMargin = ui.dp(3);
        card.addView(button, bounds);
    }
}
