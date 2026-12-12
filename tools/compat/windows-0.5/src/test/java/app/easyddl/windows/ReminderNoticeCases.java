package app.easyddl.windows;

import app.easyddl.core.Intake.Kind;
import app.easyddl.core.ItemRules;
import app.easyddl.core.ReminderSchedule;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Deadline reminders stay on the tray and never occupy the agenda status line. */
public final class ReminderNoticeCases {
    public static void main(String[] args) throws Exception {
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
        check(Workbench.deliverReminder(homework, (title, message) -> tray.add(title + " | " + message)),
                "successful tray calls are acknowledged");
        check(!Workbench.deliverReminder(homework, (title, message) -> false), "an unavailable tray is not acknowledged");
        check(tray.size() == 1 && tray.get(0).equals(
                        "EasyDDL · 即将截止 | 高等数学 第 6 次作业 · 12月8日 17:46"),
                "a due reminder is delivered through the system tray unchanged");

        var components = Workbench.ReminderNotice.class.getRecordComponents();
        check(components.length == 2 && components[0].getName().equals("title")
                        && components[1].getName().equals("message"),
                "the reminder payload carries only tray content, with no inline status or color");

        verifyDelivery(false);
        verifyDelivery(true);
        System.out.println("PASS tray-only reminders, retry on unavailable delivery, and durable single and repeated receipts");
    }

    private static void verifyDelivery(boolean repeated) throws Exception {
        Path file = Files.createTempDirectory("easyddl-reminder-delivery-").resolve("inbox.properties");
        long due = Instant.parse("2027-01-15T20:00:00Z").toEpochMilli();
        var inbox = new DesktopInbox(file, ZoneOffset.UTC);
        inbox.capture(new DesktopInbox.Input(DesktopInbox.Channel.IMPORT, "离散数学",
                "第八章作业，2027年1月15日20:00截止", due - 2 * 86_400_000L, Kind.HOMEWORK, false, null));
        var settings = new Properties();
        try (var input = Files.newBufferedReader(file)) { settings.load(input); }
        settings.setProperty("rule.hours", "2");
        if (repeated) {
            var rules = ItemRules.local("所有作业提前 24 小时和 2 小时都提醒一次", ItemRules.empty());
            settings.setProperty("rule.itemRules", rules.json().toString());
        }
        try (var output = Files.newBufferedWriter(file)) { settings.store(output, null); }
        inbox = new DesktopInbox(file, ZoneOffset.UTC);
        var item = inbox.items().getFirst();
        var times = repeated ? List.of(ReminderSchedule.at(due, 1440), ReminderSchedule.at(due, 120))
                : List.of(ReminderSchedule.at(due, 120));
        check(inbox.reminderTimes(item, null).equals(times), "fixture uses the expected reminder schedule");
        for (long at : times) {
            check(inbox.nextReminder(at - 1) == at && inbox.dueReminders(at - 1).isEmpty(),
                    "a scheduled wake must not deliver or consume a future reminder");
            var pending = inbox.dueReminders(at);
            check(pending.size() == 1 && pending.equals(inbox.dueReminders(at)), "looking up a reminder has no side effect");
            inbox.deliverReminders(at, offer -> false);
            inbox = new DesktopInbox(file, ZoneOffset.UTC);
            check(inbox.dueReminders(at).equals(pending), "failed delivery is still due after reopening");
            inbox.deliverReminders(at, offer -> true);
            inbox = new DesktopInbox(file, ZoneOffset.UTC);
            check(inbox.dueReminders(at).isEmpty(), "successful delivery is acknowledged across restarts");
        }
        check(inbox.nextReminder(times.getLast()) == Long.MAX_VALUE, "no redundant wake after final reminder");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
