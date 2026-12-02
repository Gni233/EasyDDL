package app.luohui.core;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

public final class HomeworkNoticePartsCases {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime PUBLISHED = LocalDateTime.of(2026, 11, 30, 9, 0);
    private static final long SENT = PUBLISHED.atZone(ZONE).toInstant().toEpochMilli();
    private static final String FIRST = "第五次作业：链表，截止时间：明天 20:00。";
    private static final String SECOND = "第六次作业：队列，截止时间：后天 21:00。";
    private static final String NOTICE = "【C语言】作业安排如下：\n1. " + FIRST + "\n2. " + SECOND;

    public static void main(String[] args) {
        for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
            var parts = HomeworkNoticeParts.split(source, "C语言课程群", NOTICE, SENT, ZONE);
            require(parts.equals(List.of("【C语言】" + FIRST, "【C语言】" + SECOND)), "keep each passage and explicit course");
            var first = Intake.parse(source, "C语言课程群", parts.get(0), SENT, ZONE, null);
            var second = Intake.parse(source, "C语言课程群", parts.get(1), SENT, ZONE, null);
            require(first.due() == stamp(1, 20) && second.due() == stamp(2, 21), "resolve each relative deadline with the sent time");
            require(!first.key().equals(second.key()), "separate numbered assignments have distinct identities");
        }

        require(split("第1次实验报告：截止明天；第2次实验报告：截止后天").size() == 2,
                "date-only lab assignments can be separated by a semicolon");
        String firstLink = HomeworkPublicationCases.work(882, 50);
        String secondLink = HomeworkPublicationCases.work(882, 60);
        var linked = split(FIRST + "\n" + firstLink + "\n" + SECOND + "\n" + secondLink);
        require(linked.size() == 2 && Intake.assignmentLinks(linked.get(0)).equals(List.of(firstLink))
                && Intake.assignmentLinks(linked.get(1)).equals(List.of(secondLink)), "each formal action belongs to its own passage");
        require(split(FIRST + "\n" + firstLink + "\n" + SECOND + "\n" + firstLink).isEmpty(),
                "two headings pointing to the same formal assignment stay together");
        linkedWithoutDates(firstLink, secondLink);
        require(split(FIRST + "\n1. 第五题：写出过程\n2. 第六题：检查结果").isEmpty(), "exercise list stays together");
        require(split(FIRST + "\n第六次作业：日期待定").isEmpty(), "a date must belong to each passage");
        require(HomeworkNoticeParts.hasDistinctHeadings(FIRST + "\n第六次作业：日期待定")
                        && !HomeworkNoticeParts.hasDistinctHeadings("第五次作业：可以参考上次与第六次作业的说明。"),
                "independent headings remain distinguishable even without dates or links");
        require(split(FIRST + "\n第五次作业：截止时间：后天 21:00").isEmpty(), "repeated heading is the same assignment");
        require(split(FIRST + "\n" + SECOND + "\n以上作业统一在课程平台提交。").isEmpty(), "shared instructions have no unique owner");
        require(split(FIRST + "\n" + SECOND + " 截止时间：明天 20:00。").isEmpty(), "conflicting cutoffs stay unresolved");
        require(split(FIRST + "\n第六次作业延期到后天 21:00。").isEmpty(), "revision stays on the existing path");
        require(split("请问两项怎么交？\n" + FIRST + "\n" + SECOND).isEmpty(), "question is not a publication");
        require(HomeworkNoticeParts.split(Intake.Source.IMPORT, "粘贴", NOTICE, SENT, ZONE).isEmpty(), "manual intake keeps its existing behavior");
        System.out.println("PASS separate group assignments, relative and date-only deadlines, and ambiguous notice guards");
    }

    private static void linkedWithoutDates(String firstLink, String secondLink) {
        String first = "第五次作业：链表\n作答入口：" + firstLink;
        String second = "第六次作业：队列\n作答入口：" + secondLink;
        for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
            var parts = ChatNoticeParts.split(source, "C语言课程群", "【C语言】作业安排如下：\n1. " + first + "\n2. " + second, SENT, ZONE);
            require(HomeworkNoticeParts.allLinked(parts) && parts.size() == 2, "two exact course actions identify undated homework");
            var left = Intake.parse(source, "C语言课程群", parts.get(0).body(), SENT, ZONE, null);
            var right = Intake.parse(source, "C语言课程群", parts.get(1).body(), SENT, ZONE, null);
            require(left.due() == null && right.due() == null, "a bare link is not a calendar date");
            require(left.link().equals(firstLink) && right.link().equals(secondLink) && !left.key().equals(right.key()),
                    "each item keeps its own submission target and identity");
        }
        require(split(FIRST + "\n" + second).size() == 2, "a dated section and an exact-link section can stand on their own");
        require(split(first + "\n第六次作业：队列").isEmpty(), "an unlinked and undated section remains in the original notice");
        require(split(first + "\n" + second.replace(secondLink, firstLink.replace("clazzId", "classId").replace("/task", "/detail"))).isEmpty(),
                "a route or class field alias cannot make one formal assignment count twice");
        require(split(first + "\n" + second.replace("&clazzId=49", "")).isEmpty(), "a link without a class does not identify an undated task");
        require(split(first + "\n" + second.replace("clazzId=49", "clazzId=0")).isEmpty(),
                "a placeholder class is not a course assignment");
        require(split(first + "\n" + second.replace("workId=60", "answerId=0")).isEmpty(),
                "a placeholder submission ID does not identify an assignment");
    }

    private static List<String> split(String text) {
        return HomeworkNoticeParts.split(Intake.Source.QQ, "C语言课程群", text, SENT, ZONE);
    }

    private static long stamp(int days, int hour) {
        return PUBLISHED.plusDays(days).withHour(hour).atZone(ZONE).toInstant().toEpochMilli();
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
