package app.easyddl.core;

import java.net.URI;
import java.util.Locale;

public final class ItemActions {
    private ItemActions() {}

    public static String label(Intake.Kind kind, String link) {
        return label(kind, link, false);
    }

    public static String label(Intake.Kind kind, String link, boolean submitted) {
        if (kind == Intake.Kind.EVENT) return "查看报名原文";
        if (kind == Intake.Kind.OTHER && ApprovalReceipts.identityForLink(link) != null) return "查看审批";
        if (kind != Intake.Kind.HOMEWORK) return kind.action;
        if (CourseLinks.assignmentKey(link) != null) return submitted ? "查看提交详情" : "作业详情与提交";
        if (!CourseLinks.coursePage(link)) return "打开作业原链接";
        var path = URI.create(link).getPath().toLowerCase(Locale.ROOT);
        if (path.isEmpty() || path.equals("/")) return "打开课程平台";
        return "打开作业原链接";
    }

    public record Entry(String label, String address) {}

    public static Entry entry(Intake.Kind kind, String link, boolean submitted, GeneralItems.Status status, Iterable<String> originals) {
        if (status.sourceClosed() || GeneralItems.linkKey(link) == null) return null;
        if (kind == Intake.Kind.HOMEWORK) {
            if (submitted || CourseLinks.assignmentKey(link) == null) return null;
            return new Entry(label(kind, link), link);
        }
        if (kind == Intake.Kind.EVENT) {
            String form = GeneralItems.signupKey(link);
            if (form != null) for (String original : originals) {
                var links = Intake.signupLinks(original);
                if (links.size() == 1 && form.equals(GeneralItems.signupKey(links.get(0)))) return new Entry(kind.action, link);
            }
            return new Entry(label(kind, link), link);
        }
        return new Entry(label(kind, link, submitted), link);
    }

    public static String state(boolean done, boolean submitted) {
        return submitted ? "已提交" : done ? "已处理" : "";
    }

    public static String state(boolean done, boolean submitted, GeneralItems.Status status) {
        return status.sourceClosed() || !done && status != GeneralItems.Status.OPEN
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
