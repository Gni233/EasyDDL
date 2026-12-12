package app.easyddl.android;

import android.content.Context;
import android.os.Bundle;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.Intake;
import app.easyddl.core.IntakeConnections;
import app.easyddl.core.SourceStatistics;
import java.util.ArrayList;
import java.util.List;

/** Store only what was requested. Rebuild the appropriate controls from the live
 * permissions and current scope after a trip to Settings or a recreated Activity. */
record IntakeFollowUp(boolean notifications, boolean course, boolean feed, boolean address, boolean calendar, boolean status) {
    enum Step { SIGN_IN, ALLOW, ENABLE, RECONNECT, FEED, ADDRESS, CALENDAR, EXAMPLE, CHECK, SOURCES }
    record Reply(String text, List<Step> steps) {}

    static IntakeFollowUp sourceHealth() {
        return new IntakeFollowUp(false, false, false, false, false, true);
    }

    static IntakeFollowUp from(IntakeConnections plan, boolean address) {
        return new IntakeFollowUp(plan.notifications(), plan.course() == IntakeConnections.Course.UCAS
                || plan.course() == IntakeConnections.Course.CHOOSE,
                !address && plan.web() && plan.needsFeedAddress(), address, plan.needsCalendarAddress(), false);
    }

    Bundle save() {
        var state = new Bundle();
        state.putBoolean("notifications", notifications);
        state.putBoolean("course", course);
        state.putBoolean("feed", feed);
        state.putBoolean("address", address);
        state.putBoolean("calendar", calendar);
        state.putBoolean("status", status);
        return state;
    }

    static IntakeFollowUp restore(Bundle state) {
        return state == null ? null : new IntakeFollowUp(state.getBoolean("notifications"), state.getBoolean("course"),
                state.getBoolean("feed"), state.getBoolean("address"), state.getBoolean("calendar"), state.getBoolean("status"));
    }

    Reply current(Context context, Preferences preferences, CourseSync courses, boolean usesNotifications) {
        if (status) return healthReply(context.getApplicationContext(), preferences, courses);
        var rule = preferences.rule();
        boolean catalogNeeded = (notifications || course) && rule.currentQqCourses() && CourseChatGroups.roster(context) == null;
        boolean needsAccount = course && rule.courseHomework(Provider.UCAS) || catalogNeeded;
        var steps = new ArrayList<Step>();
        var connected = new ArrayList<String>();
        if (needsAccount) {
            if (courses.hasSession(Provider.UCAS)) connected.add("国科大在线");
            else steps.add(Step.SIGN_IN);
        }
        var chats = new ArrayList<String>();
        if (notifications && usesNotifications) {
            if (!addNotificationStep(context, preferences, steps)) connected.add("系统通知");
            for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
                if (rule.chatRoutes(source).stream().anyMatch(route -> route.kinds().contains(Intake.Kind.HOMEWORK))) {
                    chats.add(source.label);
                }
            }
        }
        if (feed && preferences.webFeeds().isEmpty()) steps.add(Step.FEED);
        if (address && !preferences.ruleSnapshot().pendingWebAddresses().isEmpty()) steps.add(Step.ADDRESS);
        if (calendar && preferences.calendarAddressPending()) steps.add(Step.CALENDAR);

        String text = "规则已保存。";
        if (!connected.isEmpty()) text += String.join("、", connected) + "已接入。";
        if (!steps.isEmpty()) text += connected.isEmpty() ? "连接后会自动汇入。" : "还可以继续接入下面的来源。";
        if (!chats.isEmpty()) text += "\n手机只能读取系统通知。建议用 Windows 版补查 "
                + String.join(" 和 ", chats) + " 近 4 个月的群消息，再同步到手机。";
        return new Reply(text, List.copyOf(steps));
    }

    private static boolean addNotificationStep(Context context, Preferences preferences, List<Step> steps) {
        if (!NotificationCapture.granted(context)) steps.add(Step.ALLOW);
        else if (!preferences.capturing()) steps.add(Step.ENABLE);
        else if (!NotificationCapture.isConnected()) steps.add(Step.RECONNECT);
        else return false;
        return true;
    }

    private static Reply healthReply(Context app, Preferences preferences, CourseSync courses) {
        var rows = SourceHealthScreen.connections(app, preferences, preferences.ruleSnapshot());
        var sources = new ArrayList<SourceStatistics.NamedConnection>();
        var steps = new ArrayList<Step>();
        boolean notifications = false;
        for (var row : rows) {
            var source = row.connection();
            if (!source.configured()) continue;
            sources.add(new SourceStatistics.NamedConnection(row.label(), source));
            var recovery = row.recovery();
            if (recovery == null) continue;
            switch (recovery.kind()) {
                case COURSE -> {
                    if (Provider.UCAS.name().equals(recovery.key()) && source.recentHealth() == SourceStatistics.Health.ATTENTION
                            && !courses.hasSession(Provider.UCAS)) steps.add(Step.SIGN_IN);
                }
                case CHAT, APP, NOTIFICATIONS -> notifications = true;
                case PENDING_WEB -> steps.add(Step.ADDRESS);
                case CALENDAR_ADDRESS -> steps.add(Step.CALENDAR);
                default -> {}
            }
        }
        if (sources.isEmpty()) steps.add(Step.EXAMPLE);
        if (notifications) addNotificationStep(app, preferences, steps);
        if (steps.isEmpty() && !IntakeCheckAll.checking()) steps.add(Step.CHECK);
        steps.add(Step.SOURCES);
        return new Reply(SourceStatistics.brief(System.currentTimeMillis(), sources), List.copyOf(steps));
    }
}
