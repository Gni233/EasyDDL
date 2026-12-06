package app.easyddl.core;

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
        var baseWechat = rule.forSource(WECHAT);
        require(rule.acceptsChatRoute(WECHAT, "旧报名群", baseWechat)
                && !rule.acceptsChatRoute(WECHAT, "旧报名群的旁听群", baseWechat), "writeback requires the configured WeChat group on the base route");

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
        coordinatedSources(before);
        exclusionBeforeItemRules();
        bindExclusionsToNamedSources();
        System.out.println("MixedChatIntakeCases passed");
    }

    private static void exclusionBeforeItemRules() throws Exception {
        var before = new InstructionPlan.Snapshot(Intake.Rule.defaults(), List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        String instruction = "汇入国科大在线发布的作业，排除正文包含「广告」的作业；所有作业标题采用学科：作业的格式。";
        var calls = new AtomicInteger();
        var plan = InstructionPlan.model("fixture", instruction, before, request -> {
            var messages = request.getJSONArray("messages");
            String input = messages.getJSONObject(1).getString("content");
            if (calls.getAndIncrement() == 0) return "{\"routes\":[\"INTAKE\",\"ITEMS\",\"ITEMS\"]}";
            require(input.contains("排除正文包含「广告」的作业") && !input.contains("所有作业标题"), "compile quoted exclusions with their source");
            return "{\"sources\":[\"CHAOXING\"],\"kinds\":[\"HOMEWORK\"],\"reminderHours\":24,\"notifyChanges\":true,\"keywords\":[],"
                    + "\"scopes\":{\"CHAOXING\":{\"kinds\":[\"HOMEWORK\"],\"keywords\":[],\"excludedKeywords\":[\"广告\"]}}}";
        });
        var rule = plan.prepare().rule();
        require(calls.get() == 2 && plan.changesItems() && plan.items().rules().size() == 1
                && rule.courseHomework(CourseLinks.Provider.UCAS) && !rule.courseHomework(CourseLinks.Provider.CHAOXING)
                && !rule.accepts(COURSE, HOMEWORK, "材料科学", "广告\n作业") && rule.accepts(COURSE, HOMEWORK, "材料科学", "第3次作业"),
                "the two compiled changes retain the literal filter and scoped platform");
    }

    private static void bindExclusionsToNamedSources() throws Exception {
        var initial = Intake.Rule.defaults();
        String request = "汇入国科大在线发布的作业，同时汇入网页 " + NEW_WEB
                + " 上的报名，收录微信中的报名通知，排除正文包含「广告」的通知。";
        String reply = """
                {
                  "sources": ["CHAOXING", "WECHAT", "IMPORT"], "kinds": ["HOMEWORK", "EVENT"],
                  "reminderHours": 24, "notifyChanges": true, "keywords": [], "excludedKeywords": ["广告"],
                  "scopes": {"CHAOXING":{"kinds":["HOMEWORK"],"keywords":[],"excludedKeywords":["广告"]}},
                  "webScopes": {"1":{"kinds":["EVENT"],"keywords":[],"excludedKeywords":["广告"]}}
                }
                """;
        var actual = ModelRules.content(reply, initial, request).rule();
        require(actual.forSource(WECHAT).kinds().equals(Set.of(EVENT)) && actual.forSource(WECHAT).excludedKeywords().equals(List.of("广告"))
                        && actual.forSource(COURSE).excludedKeywords().isEmpty() && actual.forWeb(NEW_WEB).excludedKeywords().isEmpty(),
                "the quoted exclusion follows the exact source even when the model omitted that scope and copied the word elsewhere");
        var existing = initial.withFilterWords(List.of("广告"), List.of());
        require(ModelRules.content(reply, existing, request).rule().excludedKeywords().equals(List.of("广告")),
                "correcting a new draft must preserve an existing global exclusion");
        var both = ModelRules.content(reply, initial,
                "汇入国科大在线的作业，排除包含「广告」的作业，汇入网页 " + NEW_WEB
                        + " 上的报名，汇入微信报名，排除包含「广告」的通知").rule();
        require(both.forSource(COURSE).excludedKeywords().equals(List.of("广告")) && both.forSource(WECHAT).excludedKeywords().equals(List.of("广告"))
                        && both.forWeb(NEW_WEB).excludedKeywords().isEmpty(), "two explicitly requested scopes may use the same exclusion");
        var shared = ModelRules.content(reply, initial, request + "所有来源都排除包含「广告」的通知").rule();
        require(shared.excludedKeywords().equals(List.of("广告")), "an explicit global phrase is left to the common rule");
    }

    private static void coordinatedSources(InstructionPlan.Snapshot before) throws Exception {
        String instruction = "再收 QQ 群「项目讨论」的会议、微信群「活动通知」的报名以及网页资料 " + NEW_WEB + " 和我的日历 " + CALENDAR;
        var local = InstructionPlan.local(instruction, before).prepare();
        require(local.feeds().equals(List.of(OLD_WEB, NEW_WEB, CALENDAR)) && local.rule().calendarFeed(CALENDAR)
                && local.rule().forWeb(NEW_WEB).kinds().equals(Set.of(REFERENCE))
                && local.rule().forWeb(OLD_WEB).equals(before.intake().forWeb(OLD_WEB))
                && local.rule().chatRoutes(QQ, "项目讨论").getFirst().kinds().equals(Set.of(Intake.Kind.SCHEDULE))
                && local.rule().chatRoutes(WECHAT, "活动通知").getFirst().kinds().equals(Set.of(EVENT)),
                "coordinated sources use one shared verb with independent scopes");
        var reverse = InstructionPlan.local("汇入网页资料 " + NEW_WEB + " 和微信群「活动通知」的报名", before).prepare();
        require(reverse.rule().forWeb(NEW_WEB).kinds().equals(Set.of(REFERENCE))
                && reverse.rule().chatRoutes(WECHAT, "活动通知").getFirst().kinds().equals(Set.of(EVENT)),
                "a named group can continue a website command");
        for (String ending : List.of("和日历", "，我的日历")) {
            var missing = InstructionPlan.local("再收 QQ 群「项目讨论」的会议" + ending, before).prepare();
            require(missing.connections().needsCalendarAddress() && missing.rule().chatRoutes(QQ, "项目讨论").size() == 1
                    && missing.feeds().equals(before.feeds()), "missing calendar address does not block a connected source");
        }
        var topic = InstructionPlan.local("再收 QQ 群「日历和网页」的报名和日程", before).prepare();
        require(!topic.connections().needsCalendarAddress()
                && topic.rule().chatRoutes(QQ, "日历和网页").getFirst().kinds().equals(Set.of(EVENT, Intake.Kind.SCHEDULE)),
                "quoted names and an additional item category are not connector requests");

        var calls = new AtomicInteger();
        var model = InstructionPlan.model("fixture", instruction, before, request -> {
            String user = request.getJSONArray("messages").getJSONObject(1).getString("content");
            require(!user.contains("calendar.example.org") && !user.contains("token=fixture"), "only the app receives the calendar address");
            return switch (calls.getAndIncrement()) {
                case 0 -> "{\"routes\":[\"INTAKE\",\"INTAKE\",\"INTAKE\"]}";
                case 1 -> "{\"sources\":[\"IMPORT\"],\"kinds\":[\"REFERENCE\"],\"reminderHours\":24,\"notifyChanges\":true,\"keywords\":[]}";
                case 2 -> """
                        {"additions":[{"source":"QQ","groups":["项目讨论"],"kinds":["SCHEDULE"],"keywords":[]},
                                      {"source":"WECHAT","groups":["活动通知"],"kinds":["EVENT"],"keywords":[]}]}
                        """;
                default -> throw new AssertionError("unexpected request");
            };
        });
        require(calls.get() == 3 && model.prepare().feeds().equals(local.feeds()) && model.prepare().rule().equals(local.rule()),
                "the model and local compilation produce the same separately scoped intake");
        var privateOnly = InstructionPlan.model("fixture", "接入我的日历 " + CALENDAR, before, request -> {
            throw new AssertionError("an explicitly requested personal calendar does not require a model");
        }).prepare();
        require(privateOnly.rule().calendarFeed(CALENDAR) && privateOnly.feeds().equals(List.of(OLD_WEB, CALENDAR)),
                "natural possessive wording stays local");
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
