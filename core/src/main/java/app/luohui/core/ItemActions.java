package app.luohui.core;

import java.net.URI;
import java.util.Locale;

public final class ItemActions {
    private ItemActions() {}

    public static String label(Intake.Kind kind, String link) {
        if (kind != Intake.Kind.HOMEWORK) return kind.action;
        if (CourseLinks.assignmentKey(link) != null) return "作业详情与提交";
        if (!CourseLinks.coursePage(link)) return "打开作业原链接";
        var path = URI.create(link).getPath().toLowerCase(Locale.ROOT);
        if (path.isEmpty() || path.equals("/")) return "打开课程平台";
        return "打开作业原链接";
    }

    public static String state(boolean done, boolean submitted) {
        return submitted ? "已提交" : done ? "已处理" : "";
    }

    public static String state(boolean done, boolean submitted, GeneralItems.Status status) {
        return status == GeneralItems.Status.CANCELLED || !done && status != GeneralItems.Status.OPEN
                ? status.label : state(done, submitted);
    }

    public static String state(Intake.Kind kind, boolean done, boolean submitted, GeneralItems.Status status) {
        return kind == Intake.Kind.SCHEDULE && !done && status == GeneralItems.Status.REOPENED ? "已恢复" : state(done, submitted, status);
    }

    public static String changeHeading(GeneralItems.Status status) {
        return status == GeneralItems.Status.REOPENED ? "报名已恢复" : "截止时间已更新";
    }

    public static String changeHeading(Intake.Kind kind, GeneralItems.Status status) {
        return kind != Intake.Kind.SCHEDULE ? changeHeading(status) : status == GeneralItems.Status.REOPENED ? "日程已恢复" : "日程时间已更新";
    }
}
