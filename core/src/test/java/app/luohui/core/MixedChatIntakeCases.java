package app.luohui.core;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

public final class MixedChatIntakeCases {
    private static final Intake.Source QQ = Intake.Source.QQ;
    private static final Intake.Source WECHAT = Intake.Source.WECHAT;
    private static final Intake.Source COURSE = Intake.Source.CHAOXING;
    private static final Intake.Source SITE = Intake.Source.IMPORT;
    private static final Intake.Kind HOMEWORK = Intake.Kind.HOMEWORK;
    private static final Intake.Kind EVENT = Intake.Kind.EVENT;
    private static final Intake.Kind REFERENCE = Intake.Kind.REFERENCE;
    private static final String OLD_WEB = "https://example.org/notices.atom";
    private static final String NEW_WEB = "https://another.example.org/resources.xml";
    private static final String CALENDAR = "https://calendar.example.org/personal.ics?token=fixture";

    public static void main(String[] args) throws Exception {
        var rule = new Intake.Rule(EnumSet.of(QQ, WECHAT, SITE, COURSE), EnumSet.of(HOMEWORK, EVENT, REFERENCE), 24, true,
                List.of(), Map.of(QQ, scope(HOMEWORK), WECHAT, scope(EVENT), COURSE, scope(HOMEWORK), SITE, scope(EVENT)),
                Map.of(QQ, List.of("旧课群"), WECHAT, List.of("旧报名群")), Map.of(), Set.of(), false,
                List.of("广告"), List.of(), List.of(), Map.of(), Set.of(CourseLinks.Provider.UCAS));
        var before = new InstructionPlan.Snapshot(rule, List.of(OLD_WEB), List.of(), ItemRules.empty(), InstructionMemory.empty());

        var local = InstructionPlan.local("再收 QQ 群「算法交流」的作业，微信群「活动讨论」的报名，同时汇入网页资料 " + NEW_WEB, before);
        var setup = local.prepare();
        check(setup, before);
        require(setup.rule().chatRoutes(QQ, "算法交流").get(0).kinds().equals(Set.of(HOMEWORK))
                && setup.rule().chatRoutes(WECHAT, "活动讨论").get(0).kinds().equals(Set.of(EVENT)),
                "each added group uses only its own category");
        require(setup.rule().chatRoutes(QQ, "旧课群").size() == 1 && setup.rule().chatRoutes(QQ, "其他群").isEmpty(),
                "old group and rejection of an unapproved group");
        var groupRoute = setup.rule().chatRoutes(QQ, "算法交流").get(0);
        require(!setup.rule().acceptsChatRoute(QQ, "其他群", groupRoute) && setup.rule().acceptsChatRoute(QQ, "算法交流", groupRoute),
                "writeback validates the independently added group again");
        require(Intake.localChatAddition("再收 QQ 群「微信联调」的作业").source() == QQ,
                "a platform name in a quoted group does not change the actual source");

        var modeled = new AtomicInteger();
        var model = InstructionPlan.model("fixture", "再收 QQ 群「算法交流」的作业，同时汇入网页资料 " + NEW_WEB, before, request -> {
            String user = request.getJSONArray("messages").getJSONObject(1).getString("content");
            return switch (modeled.getAndIncrement()) {
                case 0 -> "{\"routes\":[\"INTAKE\",\"INTAKE\"]}";
                case 1 -> {
                    require(user.contains("网页资料") && !user.contains("算法交流"), "site compiler receives its own request");
                    yield "{\"sources\":[\"IMPORT\"],\"kinds\":[\"REFERENCE\"],\"reminderHours\":24,\"notifyChanges\":true,\"keywords\":[]}";
                }
                case 2 -> {
                    require(user.contains("算法交流") && !user.contains("网页资料") && !user.contains(NEW_WEB),
                            "group compiler receives its own request");
                    yield "{\"additions\":[{\"source\":\"QQ\",\"groups\":[\"算法交流\"],\"kinds\":[\"HOMEWORK\"],\"keywords\":[]}]}";
                }
                default -> throw new AssertionError("unexpected model request");
            };
        });
        check(model.prepare(), before);
        require(modeled.get() == 3, "ordinary draft and chat additions each compiled");
        try {
            ModelRules.chatAdditions("{\"additions\":[{\"source\":\"QQ\",\"groups\":[\"算法交流\"],\"kinds\":[\"HOMEWORK\"],\"keywords\":[]}]}",
                    "再收 QQ 群「算法交流」的作业，再收微信群「活动讨论」的报名");
            throw new AssertionError("a named group was silently omitted");
        } catch (IllegalArgumentException incomplete) {
            require(incomplete.getMessage().contains("每个群"), "omitted group cannot be silently discarded");
        }

        var addedCalendar = InstructionPlan.local("再收 QQ 群「算法交流」的作业并汇入网页资料 " + NEW_WEB
                + "，同时接入日历 " + CALENDAR, before).prepare();
        require(addedCalendar.rule().calendarFeed(CALENDAR) && addedCalendar.feeds().equals(List.of(OLD_WEB, NEW_WEB, CALENDAR))
                && addedCalendar.rule().chatRoutes(QQ, "算法交流").size() == 1, "three source kinds in a single confirmation");

        var repeatBase = new InstructionPlan.Snapshot(setup.rule(), setup.feeds(), setup.pending(), before.items(), local.remember(setup));
        var repeat = InstructionPlan.local("再收 QQ 群「算法交流」的作业，汇入网页资料 " + NEW_WEB, repeatBase).prepare();
        require(repeat.rule().chatAdditions().size() == 2 && repeat.feeds().equals(setup.feeds()), "repeat confirms without duplicates");
        var change = InstructionPlan.local("只汇入网页资料 " + NEW_WEB + "，再收 QQ 群「算法交流」的作业", repeatBase).prepare();
        require(!change.rule().usesSource(WECHAT) && change.rule().chatRoutes(QQ, "算法交流").size() == 1,
                "explicit replacement still retains the independently asked chat scope");
        System.out.println("MixedChatIntakeCases passed");
    }

    private static void check(IntakeConnections.Setup setup, InstructionPlan.Snapshot before) {
        require(setup.connections().notifications() && setup.connections().web() && setup.feeds().equals(List.of(OLD_WEB, NEW_WEB)),
                "both connectors activated");
        require(setup.rule().forSource(QQ).equals(before.intake().forSource(QQ))
                && setup.rule().forSource(WECHAT).equals(before.intake().forSource(WECHAT))
                && setup.rule().forSource(COURSE).equals(before.intake().forSource(COURSE))
                && setup.rule().courseProviders().equals(before.intake().courseProviders()), "untouched scopes stay intact");
        require(setup.rule().forWeb(OLD_WEB).kinds().equals(Set.of(EVENT))
                && setup.rule().forWeb(NEW_WEB).kinds().equals(Set.of(REFERENCE))
                && setup.rule().chatRoutes(QQ, "算法交流").size() == 1, "per-feed rules and new group rules persist separately");
    }

    private static Intake.Scope scope(Intake.Kind kind) { return new Intake.Scope(EnumSet.of(kind), List.of()); }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
