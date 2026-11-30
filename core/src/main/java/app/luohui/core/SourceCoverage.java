package app.luohui.core;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.regex.Pattern;

public final class SourceCoverage {
    public static final String HEADING = "汇入状态";
    public static final String LIMIT = "这里只能核对接入、汇入范围和已有的检查记录。单条消息是否送达或符合规则，需要原通知或原文。";
    private static final Pattern QUOTED = Pattern.compile("「[^」]*」|『[^』]*』|“[^”]*”|\"[^\"]*\"");
    private static final Pattern STATUS = Pattern.compile("(?:汇入|来源|接入|连接|同步|采集)[ ·-]*状态|接通了?[吗没]|是否(?:已)?(?:接入|连接|同步)"
            + "|(?:连接|接入|同步|收录|补查|汇入)(?:正常(?:吗)?|得怎么样|了[吗没]|了没有|成功了吗)"
            + "|(?:最近|上次|上回).{0,20}(?:同步|检查|更新|补查).{0,12}(?:何时|什么时候|哪天|几点|了吗|了没)"
            + "|(?:何时|什么时候|哪天|几点).{0,20}(?:同步|检查|更新|补查)");
    private static final Pattern MISSING = Pattern.compile("(?:为什么|怎么|为何).{0,35}(?:没(?:有)?|未|收不到|看不到).{0,22}"
            + "(?:收[到进录]|汇入|同步|读到|更新|作业|消息|通知|事项|日程)|没(?:有)?(?:收[到进录]|汇入|同步|读到)|收不到|看不到");
    private static final Pattern WRITE = Pattern.compile("^(?:请|帮我|我想)?\\s*(?:暂停|停止|删除|关闭|开启|设置|修改|调整|重新(?:接入|连接|登录|同步)?"
            + "|立即(?:同步|更新|补查)|汇入(?![ ·-]*状态|正常)|收录(?!状态|正常)|收集|跟进|再收|只收|改成|把|将|添加)");
    private static final Pattern NEXT = Pattern.compile("(?:同时|顺便|然后|并且|并|再|[，,。；;\\n])\\s*(?:把|将|暂停|停止|删除|关闭|开启|立即同步|重新连接|设置|修改)");
    private static final Pattern ITEM_POINTER = Pattern.compile("^(?:请问)?\\s*(?:第[零一二三四五六七八九十两0-9]+[条项个]|这(?:一)?[条项]|刚才那(?:一)?[条项])");
    private static final Pattern ABOUT_STATUS = Pattern.compile("(?:有哪些|有什么|查(?:看|找)?).{0,30}(?:关于|有关).{0,24}(?:状态|同步).{0,20}(?:通知|事项|消息|资料)");

    public enum Target {
        QQ, WECHAT, COURSES, CHAOXING, UCAS, WEB, CALENDAR, NOTIFICATIONS
    }

    public record Query(Set<Target> targets, boolean diagnosing) {
        public Query { targets = Set.copyOf(targets); }
        public boolean shows(Target target) {
            return targets.isEmpty() ? target != Target.CHAOXING && target != Target.UCAS && target != Target.NOTIFICATIONS
                    : targets.contains(target);
        }
    }

    private SourceCoverage() {}

    public static Query read(String raw) {
        String phrase = QUOTED.matcher(Intake.normalize(raw)).replaceAll(" ");
        if (WRITE.matcher(phrase).find() || NEXT.matcher(phrase).find() || ITEM_POINTER.matcher(phrase).find()
                || ABOUT_STATUS.matcher(phrase).find()) return null;
        var targets = EnumSet.noneOf(Target.class);
        if (Intake.QQ_SOURCE.matcher(phrase).find()) targets.add(Target.QQ);
        if (phrase.contains("微信")) targets.add(Target.WECHAT);
        if (phrase.contains("学习通")) targets.add(Target.CHAOXING);
        if (phrase.contains("国科大在线")) targets.add(Target.UCAS);
        if (!targets.contains(Target.CHAOXING) && !targets.contains(Target.UCAS)
                && (phrase.contains("课程平台") || phrase.contains("课程同步"))) targets.add(Target.COURSES);
        if (phrase.contains("网页") || phrase.contains("网站") || phrase.contains("rss")) targets.add(Target.WEB);
        if (phrase.contains("日历")) targets.add(Target.CALENDAR);
        if (phrase.contains("系统通知") || phrase.contains("通知权限") || phrase.contains("通知采集")) targets.add(Target.NOTIFICATIONS);
        boolean missing = MISSING.matcher(phrase).find();
        if (STATUS.matcher(phrase).find() || missing && (!targets.isEmpty() || phrase.contains("汇入") || phrase.contains("作业"))) {
            return new Query(targets, missing);
        }
        return null;
    }

    public static String chatRange(Intake.Rule route, Intake.Source source) {
        var groups = route.groups(source);
        String name = groups.isEmpty() ? "默认范围" : "群聊「" + String.join("」「", groups) + "」";
        if (route.kinds().isEmpty()) return name + " · 当前未选事项类型";
        var scope = new Intake.Scope(route.kinds(), route.keywords(), route.excludedKeywords(), route.topicKeywords());
        return name + " · " + scope.summary() + (route.currentQqCourses() ? " · 作业按本学期课程群匹配" : "");
    }

    public static List<String> web(boolean calendar, Intake.Rule rule, List<FeedChecks.SourceStatus> sources,
                                   List<PendingWebsites.Pending> pending, String schedule, LongFunction<String> date) {
        var selected = sources.stream().filter(source -> source.calendar() == calendar).collect(java.util.stream.Collectors.toList());
        boolean enabled = rule.sources().contains(Intake.Source.IMPORT);
        boolean waiting = !calendar && !pending.isEmpty();
        String activity;
        if (selected.isEmpty() && !waiting) activity = calendar ? "尚未添加日历" : "尚未添加网页源";
        else if (selected.stream().noneMatch(FeedChecks.SourceStatus::active) && !enabled) activity = "汇入已暂停";
        else if (selected.isEmpty()) activity = "等待网页接入";
        else activity = schedule;
        var lines = new ArrayList<String>();
        lines.add(activity);
        selected.forEach(source -> lines.add(source.text()));
        if (waiting) pending.forEach(site -> lines.add(site.summary(enabled, date)));
        return List.copyOf(lines);
    }

    public static List<String> calendars(Intake.Rule rule, List<FeedChecks.SourceStatus> sources, String schedule,
                                         LongFunction<String> date, boolean awaitingAddress) {
        if (awaitingAddress && sources.stream().noneMatch(FeedChecks.SourceStatus::calendar)) return List.of(InstructionPlan.CALENDAR_WAITING);
        var details = web(true, rule, sources, List.of(), schedule, date);
        if (!awaitingAddress) return details;
        var lines = new ArrayList<>(details);
        lines.add(InstructionPlan.CALENDAR_WAITING);
        return List.copyOf(lines);
    }

    public static List<String> websites(Intake.Rule rule, List<FeedChecks.SourceStatus> sources, List<PendingWebsites.Pending> checking,
                                        String schedule, LongFunction<String> date, List<PendingWebAddress.Entry> awaitingAddress) {
        var details = web(false, rule, sources, checking, schedule, date);
        if (awaitingAddress.isEmpty()) return details;
        var waiting = PendingWebAddress.summaries(awaitingAddress);
        if (checking.isEmpty() && sources.stream().allMatch(FeedChecks.SourceStatus::calendar)) return waiting;
        var lines = new ArrayList<>(details);
        lines.addAll(waiting);
        return List.copyOf(lines);
    }
}
