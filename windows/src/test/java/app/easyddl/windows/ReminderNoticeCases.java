package app.easyddl.windows;

import app.easyddl.core.Intake.Kind;

import java.util.ArrayList;

/** Deadline reminders stay on the tray and never occupy the agenda status line. */
public final class ReminderNoticeCases {
    public static void main(String[] args) {
        var homework = Workbench.reminderNotice(Kind.HOMEWORK, "高等数学 第 6 次作业", "12月8日 17:46");
        check(homework.title().equals("即将截止"), "homework keeps its deadline reminder heading");
        check(homework.message().equals("高等数学 第 6 次作业 · 12月8日 17:46"),
                "the system notification keeps the item and reminder time");
        check(Workbench.reminderNotice(Kind.EVENT, "报名", "12月9日 08:00").title().equals("即将截止"),
                "event deadlines keep their deadline reminder heading");
        check(Workbench.reminderNotice(Kind.SCHEDULE, "开课", "12月9日 08:00").title().equals("日程即将开始"),
                "schedule reminders keep their start-time copy");
        check(Workbench.reminderNotice(Kind.OTHER, "事项", "12月9日 08:00").title().equals("事项时间将至"),
                "ordinary item reminders keep their time copy");
        check(Workbench.trayTitle("即将截止").equals("EasyDDL · 即将截止"),
                "the tray notification keeps the EasyDDL title prefix");

        var tray = new ArrayList<String>();
        Workbench.deliverReminder(homework, (title, message) -> tray.add(title + " | " + message));
        check(tray.size() == 1 && tray.get(0).equals(
                        "EasyDDL · 即将截止 | 高等数学 第 6 次作业 · 12月8日 17:46"),
                "a due reminder is delivered through the system tray unchanged");

        var components = Workbench.ReminderNotice.class.getRecordComponents();
        check(components.length == 2 && components[0].getName().equals("title")
                        && components[1].getName().equals("message"),
                "the reminder payload carries only tray content, with no inline status or color");

        System.out.println("PASS reminders stay on the tray without touching the agenda status line");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
