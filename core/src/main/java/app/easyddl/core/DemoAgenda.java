package app.easyddl.core;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Local course notices for the opt-in demo. Keep links, reminders and accounts out of it. */
public final class DemoAgenda {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("M月d日", Locale.CHINA);

    public record Notice(Intake.Source source, String group, String text, long received) {}

    private DemoAgenda() {}

    public static String status(String completion) {
        return completion.isEmpty() ? "示例 · 不发送通知" : completion + " · 示例";
    }

    /** Demo notices keep instructions below the header. The deadline and any extension are shown separately. */
    public static String instructions(Stream<String> notices) {
        return notices.filter(body -> body.indexOf('\n') >= 0)
                .map(body -> body.substring(body.indexOf('\n') + 1).trim()).filter(line -> !line.isEmpty())
                .distinct().collect(Collectors.joining("\n"));
    }

    public static List<Notice> notices(long now, ZoneId zone) {
        var local = Instant.ofEpochMilli(now).atZone(zone);
        var first = local.toLocalDate().plusDays(local.getHour() >= 21 ? 1 : 0);
        var day = DATE.format(first);
        var next = DATE.format(first.plusDays(1));
        var later = DATE.format(first.plusDays(3));
        return List.of(
                new Notice(Intake.Source.QQ, "高数班群", "【高数】第 6 次作业 多元函数微分，" + day
                        + "晚上10点前提交。\n完成第 6 章第 3、5、8 题，写出求偏导的过程。", now - 5_000),
                new Notice(Intake.Source.WECHAT, "高等数学", "【高等数学】作业 06 多元函数微分，" + day
                        + " 22:00 截止。\n第 3、5、8 题请合并成一个 PDF。", now - 4_000),
                new Notice(Intake.Source.WECHAT, "大学英语 IV", "【大学英语】小组作业 英文摘要，" + day
                        + " 23:59 截止。\n用 150 个英文单词概括研究方法和结果，每组交一份。", now - 3_000),
                new Notice(Intake.Source.QQ, "C 语言课程群", "【C 语言】第 4 次作业 指针与数组，" + next
                        + " 18:00 截止。\n用指针实现数组逆序，附上两组测试结果。", now - 2_000),
                new Notice(Intake.Source.WECHAT, "基础物理实验", "【物理实验】驻波实验报告，" + next
                        + " 21:00 截止。\n画出共振频率与波长的关系图，附原始数据。", now - 1_000),
                new Notice(Intake.Source.QQ, "离散数学", "【离散数学】第 8 次作业 图与树，" + later
                        + " 23:00 截止。\n完成习题 8.2 第 2、4 题，标明最小生成树的总权重。", now));
    }

    public static Notice extension(long now, ZoneId zone) {
        var date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(5);
        return new Notice(Intake.Source.QQ, "高数班群", "【高数】第 6 次作业延期到 "
                + DATE.format(date) + "晚上10点。", now);
    }
}
