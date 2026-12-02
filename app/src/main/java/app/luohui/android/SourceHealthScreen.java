package app.luohui.android;

import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;
import app.luohui.core.AgendaSource;
import app.luohui.core.CourseLinks.Provider;
import app.luohui.core.FeedChecks;
import app.luohui.core.FeedRefresh;
import app.luohui.core.Intake;
import app.luohui.core.NotificationReplay;
import app.luohui.core.SourceStatistics;
import app.luohui.core.SourceStatistics.Connection;
import app.luohui.core.SourceStatistics.Health;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class SourceHealthScreen {
    record Actions(Runnable onCheckAll, Runnable onUpdates, Runnable onSettings) {}
    record Row(String label, String type, String status, String coverage, Connection connection) {}
    record Snapshot(List<Row> rows, SourceStatistics.Snapshot statistics) {
        Snapshot { rows = List.copyOf(rows); }
    }

    private SourceHealthScreen() {}

    static Snapshot read(Context context) {
        var app = context.getApplicationContext();
        var preferences = new Preferences(app);
        var snapshot = preferences.ruleSnapshot();
        var rule = snapshot.intake();
        var rows = new ArrayList<Row>();
        readCourses(app, rule, snapshot.implicitIntakeDefaults(), rows);
        readNotifications(app, preferences, rule, snapshot.implicitIntakeDefaults(), rows);
        readWeb(app, preferences, rule, snapshot.feeds(), rows);
        rows.sort(Comparator.comparingInt(row -> priority(row.connection().recentHealth())));
        var connections = rows.stream().map(Row::connection).collect(java.util.stream.Collectors.toList());
        long now = System.currentTimeMillis();
        var zone = ZoneId.systemDefault();
        var history = new SourceIntakeHistory.Input(0, List.of(), List.of());
        try (var inbox = new InboxStore(app)) {
            history = inbox.sourceIntakeHistory(now, zone);
        } catch (android.database.sqlite.SQLiteException unavailable) {
            android.util.Log.w("Luohui", "Could not read local intake statistics.");
        }
        var statistics = SourceStatistics.compute(now, zone, history.startedAt(), connections, history.originals(), history.items());
        return new Snapshot(rows, statistics);
    }

    private static void readCourses(Context app, Intake.Rule rule, boolean implicit, List<Row> rows) {
        var courses = new CourseSync(app);
        for (var provider : List.of(Provider.UCAS, Provider.CHAOXING)) {
            var course = courses.sourceHealth(provider, rule);
            if ((!course.active() || implicit) && !course.connected() && course.state().isEmpty()) continue;
            boolean checking = CourseSyncJob.checkingAll(provider, course.scope());
            var health = !course.active() ? Health.PAUSED : checking ? Health.CHECKING : switch (course.state()) {
                case "LOGIN", "UNAVAILABLE" -> Health.ATTENTION;
                case "PARTIAL" -> course.currentCoverage() ? Health.ATTENTION : Health.UNKNOWN;
                case "READY" -> course.currentCoverage() ? Health.HEALTHY : Health.UNKNOWN;
                default -> course.connected() ? Health.UNKNOWN : Health.ATTENTION;
            };
            String status = switch (health) {
                case PAUSED -> "已暂停";
                case CHECKING -> "检查中";
                case HEALTHY -> "正常";
                case UNKNOWN -> "等待检查";
                case ATTENTION -> switch (course.state()) {
                    case "LOGIN" -> "需重新登录";
                    case "UNAVAILABLE" -> "课程页不可用";
                    case "PARTIAL" -> "部分课程待核对";
                    default -> "需连接";
                };
            };
            String coverage = course.lastSuccessAt() == 0 ? "" : "核对 " + course.checked() + "/" + course.total() + " 门"
                    + (course.term().isEmpty() ? "" : " · " + course.term())
                    + (course.currentCoverage() ? "" : " · 先前范围");
            rows.add(new Row(provider.label, "课程平台", status, coverage, new Connection("course:" + provider.name(),
                    true, course.connected(), course.active(), health, 0, course.lastSuccessAt(), course.currentCoverage())));
        }
    }

    private static void readNotifications(Context app, Preferences preferences, Intake.Rule rule, boolean implicit, List<Row> rows) {
        boolean granted = NotificationCapture.granted(app);
        boolean connected = granted && NotificationCapture.isConnected();
        boolean enabled = preferences.capturing();
        var directory = app.getFilesDir().toPath();
        for (var source : NotificationReplay.SOURCES) {
            if (NotificationReplay.scope(rule, source).isEmpty()) continue;
            long body = preferences.lastNotificationBody(source);
            var check = NotificationReplay.checked(directory, rule, source);
            if (implicit && body == 0 && check == null && preferences.lastNotification(source) == 0) continue;
            long at = check == null ? 0 : check.at();
            var result = check == null ? null : check.outcome();
            long success = result == NotificationReplay.Outcome.CHECKED ? at : 0;
            int readable = check == null || result == NotificationReplay.Outcome.UNAVAILABLE ? -1 : check.count().readable();
            String label = source == Intake.Source.CHAOXING ? "学习通通知" : source.label;
            rows.add(notification("notification:" + source.name(), label, connected, granted, enabled, body, at, success, readable, result));
        }
        long now = System.currentTimeMillis();
        for (var binding : preferences.appNotices().values()) {
            var check = preferences.appNoticeCheck(preferences.appNoticeReview(binding, now));
            rows.add(notification(AgendaSource.applicationKey(binding.identity()), binding.label(), connected, granted, enabled,
                    preferences.lastAppNoticeBody(binding.identity()), check == null ? 0 : check.at(),
                    check == null ? 0 : check.lastSuccessAt(), check == null ? -1 : check.readable(),
                    check == null ? null : check.complete() ? NotificationReplay.Outcome.CHECKED : NotificationReplay.Outcome.PARTIAL));
        }
    }

    private static Row notification(String key, String label, boolean connected, boolean granted, boolean enabled, long lastBody,
                                    long lastAttempt, long lastSuccess, int readable, NotificationReplay.Outcome outcome) {
        Health health;
        String status;
        if (!granted) { health = Health.ATTENTION; status = "需授权"; }
        else if (!enabled) { health = Health.PAUSED; status = "已暂停"; }
        else if (!connected) { health = Health.ATTENTION; status = "通知等待连接"; }
        else if (lastBody < 0) { health = Health.ATTENTION; status = "最近通知无正文"; }
        else if (outcome == NotificationReplay.Outcome.PARTIAL) { health = Health.ATTENTION; status = "部分已读"; }
        else if (outcome == NotificationReplay.Outcome.UNAVAILABLE) { health = Health.ATTENTION; status = "暂未读到通知"; }
        else if (outcome == NotificationReplay.Outcome.CHECKED) { health = Health.HEALTHY; status = "正常"; }
        else { health = Health.UNKNOWN; status = "等待通知检查"; }
        String coverage = readable >= 0 ? "系统保留通知有正文 " + readable + " 条" : lastBody > 0 ? "已看到可读通知" : "";
        return new Row(label, "系统通知", status, coverage, new Connection(key, true, connected, enabled, health, lastAttempt,
                lastSuccess, outcome == NotificationReplay.Outcome.CHECKED));
    }

    private static void readWeb(Context app, Preferences preferences, Intake.Rule rule, List<String> feeds, List<Row> rows) {
        var checks = WebFeedJob.checks(app).health(feeds, rule);
        for (var entry : checks.entrySet()) {
            String address = entry.getKey();
            var check = entry.getValue();
            boolean checking = check.active() && WebFeedJob.checking(FeedRefresh.Target.from(rule, address));
            var health = checking ? Health.CHECKING : check.health();
            String status = switch (health) {
                case HEALTHY -> "正常";
                case CHECKING -> checking ? "检查中" : "部分已读";
                case ATTENTION -> check.latestAttempt() == FeedChecks.Attempt.PERMISSION_REQUIRED ? "需权限" : "检查失败";
                case PAUSED -> "已暂停";
                case UNKNOWN -> "等待检查";
            };
            boolean calendar = rule.calendarFeed(address);
            var named = rule.websiteNames().get(address);
            String label = named == null ? FeedChecks.label(address) : named.publisher();
            String coverage = calendar ? check.calendarDetail() : check.announcements() < 0 ? "" : "读取公告 " + check.announcements() + " 条";
            if (!coverage.isEmpty() && check.coverage() == FeedChecks.Coverage.PREVIOUS) coverage += " · 先前范围";
            rows.add(new Row(label, calendar ? "日历" : "网页", status, coverage, new Connection(AgendaSource.websiteKey(address),
                    true, check.lastSuccessAt() > 0, check.active(), health, check.lastAttemptAt(), check.lastSuccessAt(), check.currentCoverage())));
        }
        for (var pending : preferences.pendingWebsites()) {
            rows.add(waiting("pending:" + pending.id(), pending.candidate().publisher(), "网页", "待接入"));
        }
        if (preferences.calendarAddressPending()) rows.add(waiting("pending:calendar", "日历", "日历", "待补地址"));
    }

    private static Row waiting(String key, String label, String type, String status) {
        return new Row(label, type, status, "", new Connection(key, true, false, false, Health.ATTENTION, 0, 0, false));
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

    static void add(Paper ui, LinearLayout body, Snapshot view, int unreadUpdates, boolean checking, Actions actions) {
        var header = ui.row();
        ui.weight(header, ui.text("来源", 24, ui.colors.ink(), true));
        var refresh = ui.button(checking ? "检查中…" : "⟳ 检查全部", false, actions.onCheckAll());
        refresh.setEnabled(!checking);
        ui.marginButton(header, refresh);
        ui.add(body, header, 0);

        var links = ui.row();
        ui.weight(links, ui.button(unreadUpdates > 0 ? "更新 · " + unreadUpdates : "更新", false, actions.onUpdates()));
        ui.marginButton(links, ui.button("设置", false, actions.onSettings()));
        ui.add(body, links, 8);

        var statistics = view.statistics();
        var overview = ui.panel(ui.colors.surface());
        statPair(ui, overview, Integer.toString(statistics.connectedCount()), "已接入来源",
                Integer.toString(statistics.automaticHealthyCount()), "正常自动汇入", 0);
        statPair(ui, overview, week(statistics, statistics.weekOriginals()), "本周收录原文",
                week(statistics, statistics.weekNewItems()), "本周新增事项", 9);
        if (!statistics.weekCoverageComplete()) ui.add(overview,
                ui.text(statistics.trackingStartedAt() == 0 ? "本周收录时间待记录" : "本周仅统计已有时间记录的收录",
                        12, ui.colors.muted(), false), 5);
        ui.add(body, overview, 10);

        if (view.rows().isEmpty()) {
            ui.add(body, ui.text("还没有接入来源。可在「汇入」添加。", 14, ui.colors.muted(), false), 16);
            return;
        }
        for (var row : view.rows()) addSource(ui, body, row, statistics.sources().get(row.connection().key()), statistics.trackingStartedAt() > 0);
    }

    private static void statPair(Paper ui, LinearLayout overview, String first, String firstLabel,
                                 String second, String secondLabel, int top) {
        var row = ui.row();
        row.setGravity(Gravity.TOP);
        stat(ui, row, first, firstLabel);
        stat(ui, row, second, secondLabel);
        ui.add(overview, row, top);
    }

    private static void stat(Paper ui, LinearLayout row, String value, String label) {
        var view = ui.column();
        var number = ui.text(value, 21, ui.colors.ink(), true);
        number.setFontFeatureSettings("tnum");
        ui.add(view, number, 0);
        ui.add(view, ui.text(label, 12, ui.colors.muted(), false), 1);
        ui.weight(row, view);
    }

    private static String week(SourceStatistics.Snapshot statistics, int count) {
        String value = java.text.NumberFormat.getIntegerInstance().format(count);
        return statistics.weekCoverageComplete() ? value : count == 0 ? "—" : "≥ " + value;
    }

    private static void addSource(Paper ui, LinearLayout body, Row row, SourceStatistics.SourceSummary statistics, boolean tracked) {
        var card = ui.panel(ui.colors.surface());
        var title = ui.row();
        var name = ui.text(row.label(), 16, ui.colors.ink(), true);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ui.weight(title, name);
        int tint = row.connection().recentHealth() == Health.HEALTHY ? ui.colors.green()
                : row.connection().recentHealth() == Health.ATTENTION ? ui.colors.ochre() : ui.colors.muted();
        var status = ui.text(row.status(), 12, tint, true);
        status.setPadding(ui.dp(7), ui.dp(4), ui.dp(7), ui.dp(4));
        status.setBackground(ui.shape(ui.colors.rail(), ui.colors.rail(), 7));
        ui.marginButton(title, status);
        ui.add(card, title, 0);
        String coverage = row.coverage().isEmpty() ? row.type() : row.type() + " · " + row.coverage();
        ui.add(card, ui.text(coverage, 13, ui.colors.muted(), false), 3);
        long success = row.connection().lastSuccessAt();
        if (success > 0) ui.add(card, ui.text("最近成功 · " + Reminders.date(success), 12, ui.colors.muted(), false), 3);
        if (tracked && statistics != null && statistics.totalOriginals() > 0) {
            ui.add(card, ui.text("近 7 天已记录 " + statistics.totalOriginals() + " 条", 12, ui.colors.muted(), false), 3);
        }
        ui.add(body, card, 8);
    }
}
