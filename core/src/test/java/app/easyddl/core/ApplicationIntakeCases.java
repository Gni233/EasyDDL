package app.easyddl.core;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ApplicationIntakeCases {
    public static void main(String[] args) throws Exception {
        String approval = "帮我留意钉钉里的采购审批，排除转发";
        String meeting = "飞书有新的项目例会就收进来";
        String homework = "QQ 群「飞书程序设计」发的新作业也一起收进来";
        String text = approval + "，" + meeting + "，" + homework;
        var input = ApplicationIntake.input(text, List.of("钉钉", "飞书", "com.fixture.unrelated", "未提及的本机应用"));
        require(input != null && input.needsRouting(AppNotice.requests(text)), "free-form request needs model routing");
        verifyLocal(input);
        var planned = input.model("fixture", request -> {
            var payload = new JSONObject(request.getJSONArray("messages").getJSONObject(1).getString("content"));
            require(payload.getString("instruction").equals(text) && payload.getJSONArray("candidates").length() == 3
                    && !payload.toString().contains("com.fixture.unrelated") && !payload.toString().contains("未提及的本机应用"),
                    "only quoted user mentions reach the routing model");
            return response(approval, meeting, homework);
        });
        require(planned.get(0).name().equals("钉钉") && planned.get(0).filters().contains("排除转发")
                        && planned.get(1).name().equals("飞书") && planned.get(2).dedicated(),
                "routes keep each application and its original scope separate");
        var before = new InstructionPlan.Snapshot(Intake.Rule.defaults(), List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var drafts = List.of(new AppNotice.Draft("first.package", "钉钉", planned.get(0).filters(), null),
                new AppNotice.Draft("second.package", "飞书", planned.get(1).filters(), null));
        var combined = AppNotice.combined(planned, drafts, before, null, draft -> draft.identity().equals("first.package")
                ? new Intake.Scope(EnumSet.of(Intake.Kind.OTHER), List.of(), List.of("转发"), List.of("采购审批"))
                : new Intake.Scope(EnumSet.of(Intake.Kind.SCHEDULE), List.of("项目")));
        require(combined.apps().size() == 2 && combined.apps().get(0).after().scope().excludedKeywords().equals(List.of("转发"))
                && combined.plan().prepare(true).rule().chatRoutes(Intake.Source.QQ, "飞书程序设计").stream().anyMatch(route ->
                    route.groups(Intake.Source.QQ).contains("飞书程序设计") && route.kinds().equals(Set.of(Intake.Kind.HOMEWORK))),
                "validated spans feed the existing confirmed intake planner");

        reject(input, response(approval, meeting));
        reject(input, response("帮我留意钉钉里的采购审批", meeting, homework));
        reject(input, response(approval + "，" + meeting, meeting, homework));
        reject(input, response("帮我留意其他应用的采购审批", meeting, homework));
        require(input.model("fixture", request -> "{\"routes\":[]}").isEmpty(), "unsupported intent falls back to existing routing");

        String normal = "汇入钉钉的审批通知，飞书的会议提醒";
        require(!ApplicationIntake.input(normal, List.of("钉钉", "飞书")).needsRouting(AppNotice.requests(normal)),
                "an exact local plan avoids an extra model request");
        String partial = "汇入钉钉的审批通知，飞书有新的项目会议就收进来";
        require(ApplicationIntake.input(partial, List.of("钉钉", "飞书")).needsRouting(AppNotice.requests(partial)),
                "a partial local plan must not discard the second source");
        require(ApplicationIntake.input(partial, List.of("钉钉", "飞书")).local().size() == 2,
                "a recognized first scope can be combined with a free-form second scope locally");
        require(ApplicationIntake.input("查看钉钉以前汇入的审批还有哪些", List.of("钉钉")) == null
                && ApplicationIntake.input("帮我停止汇入钉钉的审批", List.of("钉钉")) == null
                && ApplicationIntake.input("跟进 MyAppPro 的通知", List.of("MyApp")) == null,
                "queries, stopping and approximate application names stay on the existing path");

        String calendar = "https://calendar.example.org/team.ics?token=local-only";
        var withAddress = ApplicationIntake.input("帮我留意钉钉的采购审批，日历 " + calendar, List.of("钉钉"));
        var addressPlan = withAddress.model("fixture", request -> {
            require(!request.toString().contains("local-only") && !request.toString().contains("calendar.example.org"), "addresses are kept local");
            return response("帮我留意钉钉的采购审批", "日历 【链接1】");
        });
        require(AppNotice.dedicatedInstruction(addressPlan).contains(calendar), "a validated connector restores its own local address");
        verifySharedScopes(before);
        verifySharedChatFilter();
        verifyDedicatedSharedScopes();
        verifySharedLists();
        verifySharedKeywords();
        verifyConjunctiveKeywords();
        verifyFirstNamedChatIntake();
        verifyFirstConnectorIntake();
        verifyUnquotedChatTargets();
        System.out.println("PASS routed application spans, individually specified and shared scopes, source coverage, link masking and merged intake preview");
    }

    private static void verifyFirstNamedChatIntake() throws Exception {
        String instruction = "汇入 QQ 群「C 语言」的作业、微信群「物理实验」的作业和审批样例的审批通知";
        String name = "审批样例";
        String identity = "fixture.approval";
        var requests = ApplicationIntake.input(instruction, List.of(name)).local();
        var app = requests.stream().filter(request -> !request.dedicated()).findFirst().orElseThrow();
        var drafts = List.of(new AppNotice.Draft(identity, name, app.filters(), null));
        var defaults = Intake.Rule.defaults();
        var fresh = new InstructionPlan.Snapshot(defaults, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty(),
                false, List.of(), java.util.Map.of(), true);
        var preview = AppNotice.localCombined(requests, fresh, drafts);
        var setup = preview.plan().prepare(true);
        var selected = setup.rule();
        require(preview.plan().before().equals(fresh) && setup.connections().notifications() && selected.sources().isEmpty(),
                "only the selected scopes participate when the first confirmed instruction names groups and an app");
        require(preview.apps().getFirst().after().identity().equals(identity)
                        && preview.apps().getFirst().after().scope().topicKeywords().equals(List.of("审批")),
                "the existing app scope remains attached to the selected identity");
        for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
            String group = source == Intake.Source.QQ ? "C 语言" : "物理实验";
            var route = selected.chatRoutes(source, group);
            require(route.size() == 1 && route.getFirst().kinds().equals(Set.of(Intake.Kind.HOMEWORK))
                            && selected.chatRoutes(source, group + "交流").isEmpty() && selected.chatRoutes(source, "").isEmpty(),
                    "automation only has a homework route for the exact group");
        }

        var existing = Intake.interpret("汇入 QQ 的报名、微信的资料、学习通的作业", defaults);
        for (var saved : List.of(defaults, existing)) {
            var before = new InstructionPlan.Snapshot(saved, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
            var updated = AppNotice.localCombined(requests, before, drafts).plan().prepare(true).rule();
            for (var source : saved.sources()) require(updated.forSource(source).equals(saved.forSource(source)),
                    "existing base rules, including explicitly saved defaults, remain available");
        }

        String broad = "汇入 QQ 的作业、微信群「物理实验」的作业和审批样例的审批通知";
        var explicitBroad = ApplicationIntake.input(broad, List.of(name)).local();
        var broadRule = AppNotice.localCombined(explicitBroad, fresh, drafts).plan().prepare(true).rule();
        require(!broadRule.chatRoutes(Intake.Source.QQ, "其他群").isEmpty(), "an explicit broad source stays available");
    }

    private static void verifyFirstConnectorIntake() {
        var defaults = Intake.Rule.defaults();
        var fresh = new InstructionPlan.Snapshot(defaults, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty(),
                false, List.of(), java.util.Map.of(), true);
        var existing = new InstructionPlan.Snapshot(defaults, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var qq = Intake.Source.QQ;
        var wechat = Intake.Source.WECHAT;
        String separate = "汇入 QQ 群「C 语言」的作业、微信群「物理实验」的作业";
        String joined = "汇入 QQ 群「C 语言」和微信群「物理实验」的作业";
        for (String text : List.of(separate, joined, "只" + separate, "只" + joined)) {
            var preview = connectorPlan(text, fresh);
            var rule = preview.prepare().rule();
            require(preview.before().equals(fresh) && rule.sources().isEmpty(), "plan retains the actual unmodified snapshot");
            require(rule.chatRoutes(qq, "C 语言").size() == 1 && rule.chatRoutes(wechat, "物理实验").size() == 1
                            && rule.chatRoutes(qq, "").isEmpty() && rule.chatRoutes(wechat, "陌生群").isEmpty(),
                    "ordinary and exclusive first commands scope local connector intake to the two named groups");
        }
        var single = connectorPlan("只汇入指定 QQ 群「C 语言」的作业", fresh).prepare().rule();
        require(!single.chatRoutes(qq, "C 语言").isEmpty() && single.chatRoutes(qq, "C 语言旁听").isEmpty()
                        && !single.usesSource(wechat), "a first single-group command keeps only its exact scope");
        require(!connectorPlan(joined, existing).prepare().rule().chatRoutes(wechat, "已授权的其他群").isEmpty(),
                "a saved or previously authorized platform scope stays available for an ordinary addition");
        for (String text : List.of(separate, "只" + separate)) {
            var course = connectorPlan(text + "和学习通的作业", fresh).prepare();
            require(course.connections().course() == IntakeConnections.Course.CHAOXING && course.rule().courseHomework()
                            && course.rule().chatRoutes(wechat, "").isEmpty(), "a separately requested course is kept alongside named groups");
        }
        var words = connectorPlan(joined + "，关键词是指针，排除转发", fresh).prepare().rule();
        require(words.chatRoutes(qq, "C 语言").stream().anyMatch(route -> route.keywords().equals(List.of("指针"))
                        && route.excludedKeywords().contains("转发")), "named chat keeps specific keywords and exclusions");
        var term = connectorPlan("汇入本学期 QQ 课程群作业，再收微信群「物理实验」的作业", fresh).prepare().rule();
        require(term.usesAutomaticQqCourses() && term.chatRoutes(wechat, "").isEmpty(),
                "the current-term QQ match remains when adding an exact WeChat group");
    }

    private static InstructionPlan connectorPlan(String instruction, InstructionPlan.Snapshot before) {
        var input = ApplicationIntake.input(instruction, List.of());
        var requests = input == null ? List.<AppNotice.Request>of() : input.local();
        return requests.isEmpty() ? InstructionPlan.local(instruction, before)
                : AppNotice.localCombined(requests, before, List.of()).plan();
    }

    private static void verifyUnquotedChatTargets() throws Exception {
        var defaults = Intake.Rule.defaults();
        var fresh = new InstructionPlan.Snapshot(defaults, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty(),
                false, List.of(), java.util.Map.of(), true);
        var existing = new InstructionPlan.Snapshot(defaults, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var qq = Intake.Source.QQ;
        var wechat = Intake.Source.WECHAT;
        String exact = "只汇入指定 QQ 群 C 语言作业";
        for (String text : List.of(exact, "汇入 QQ 群 C 语言 的 作业", "汇入 QQ 群「C 语言」的作业")) {
            var rule = connectorPlan(text, fresh).prepare().rule();
            require(rule.chatRoutes(qq, "C 语言").stream().anyMatch(route -> route.kinds().equals(Set.of(Intake.Kind.HOMEWORK)))
                            && rule.chatRoutes(qq, "C 语言旁听").isEmpty() && rule.chatRoutes(qq, "").isEmpty(),
                    "clear bare and quoted names produce the same verified QQ scope");
        }
        var modeled = InstructionPlan.model("fixture", exact, fresh, ignored -> {
            throw new AssertionError("a completely grounded command does not require a model fallback");
        });
        require(modeled.prepare().rule().chatRoutes(qq, "其他群").isEmpty(), "the same exact local scope is used in model mode");
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        var modeledAddition = InstructionPlan.model("fixture", "再收 QQ 群 C 语言的作业", fresh, input -> {
            String scope = input.getJSONArray("messages").getJSONObject(1).getString("content");
            require(scope.contains("「C 语言」"), "model routing and compilation see the grounded exact name");
            return switch (requests.getAndIncrement()) {
                case 0 -> "{\"routes\":[\"INTAKE\"]}";
                case 1 -> "{\"additions\":[{\"source\":\"QQ\",\"groups\":[\"C 语言\"],\"kinds\":[\"HOMEWORK\"],\"keywords\":[]}]}";
                default -> throw new AssertionError("unexpected model stage");
            };
        }).prepare().rule();
        require(requests.get() == 2 && modeledAddition.chatRoutes(qq, "C 语言").size() == 1
                        && modeledAddition.chatRoutes(qq, "").isEmpty(), "modeled intake also retains only the named target");
        for (String uncertain : List.of("只汇入指定 QQ 群的作业", "只汇入指定 QQ 群 C 语言或者软件测试的作业",
                "汇入 QQ 群 C 语言作业", "汇入 QQ 群「C 语言的作业")) {
            try {
                AppNotice.requests(uncertain);
                throw new AssertionError("unclear group target reached the ordinary application router");
            } catch (IllegalArgumentException expected) { require(expected.getMessage().contains("完整群名"), "single recovery hint"); }
            try {
                InstructionPlan.model("fixture", uncertain, fresh, ignored -> {
                    throw new AssertionError("unclear group target reached the configured model");
                });
                throw new AssertionError("unclear group target produced a rule");
            } catch (IllegalArgumentException expected) { require(expected.getMessage().contains("完整群名"), "same hint in model mode"); }
        }
        for (String general : List.of("汇入所有 QQ 群的作业", "汇入QQ群作业", "汇入 QQ 群最近发布的作业")) {
            require(!connectorPlan(general, fresh).prepare().rule().chatRoutes(qq, "其他群").isEmpty(),
                    "an explicitly platform-wide or plainly generic message retains its scope");
        }
        var additive = connectorPlan("再收 QQ 群 C 语言的作业", existing).prepare().rule();
        require(additive.forSource(qq).equals(defaults.forSource(qq)), "an existing authorized broad route stays available during an addition");
        var course = connectorPlan("汇入 QQ 群 C 语言的作业和学习通的作业", fresh).prepare();
        require(course.connections().course() == IntakeConnections.Course.CHAOXING && course.rule().chatRoutes(qq, "其他群").isEmpty(),
                "the other explicit connector remains in the same confirmation");
        var homeworkGroup = connectorPlan("汇入 QQ 群 作业交流 的作业", fresh).prepare().rule();
        require(homeworkGroup.chatRoutes(qq, "作业交流").size() == 1 && homeworkGroup.chatRoutes(qq, "其他群").isEmpty(),
                "an explicit linker preserves topic words inside a group name");
        var filter = connectorPlan("汇入微信群 物理实验的作业，关键词是光路，排除转发", fresh).prepare().rule();
        require(filter.chatRoutes(wechat, "物理实验").stream().anyMatch(route -> route.keywords().equals(List.of("光路"))
                        && route.excludedKeywords().equals(List.of("转发"))), "the unquoted name does not absorb filters");
        var term = connectorPlan("汇入本学期 QQ 课程群作业，再收微信群 物理实验的作业", fresh).prepare().rule();
        require(term.usesAutomaticQqCourses() && term.chatRoutes(wechat, "别的实验群").isEmpty(),
                "semester matching and unrelated-group rejection coexist");
    }

    private static void verifyLocal(ApplicationIntake.Input input) {
        var local = input.local();
        require(local.size() == 3 && local.get(0).name().equals("钉钉") && local.get(1).name().equals("飞书")
                && local.get(2).dedicated(), "natural notification requests can be fully segmented without a model");
        var before = new InstructionPlan.Snapshot(Intake.interpret("汇入微信的资料", Intake.Rule.defaults()), List.of(), List.of(),
                ItemRules.empty(), InstructionMemory.empty());
        var approval = new AppNotice.Draft("approval", "钉钉", local.get(0).filters(), null);
        var meeting = new AppNotice.Draft("meetings", "飞书", local.get(1).filters(), null);
        var combined = AppNotice.localCombined(local, before, List.of(approval, meeting));
        var approvalScope = combined.apps().get(0).after().scope();
        var meetingScope = combined.apps().get(1).after().scope();
        require(approvalScope.topicKeywords().equals(List.of("采购审批")) && approvalScope.excludedKeywords().equals(List.of("转发"))
                && meetingScope.kinds().equals(Set.of(Intake.Kind.SCHEDULE)) && meetingScope.keywords().equals(List.of("项目例会")),
                "local fallback retains literal topics, category and exclusion words");
        require(new AppNotice.Draft("approval", "钉钉", "采购审批，排除转发", null).local().equals(approvalScope),
                "directly named applications can keep the same topic and exclusions without a model");
        var updated = combined.plan().prepare(true).rule();
        require(updated.chatRoutes(Intake.Source.QQ, "飞书程序设计").stream().anyMatch(route ->
                route.groups(Intake.Source.QQ).contains("飞书程序设计") && route.kinds().equals(Set.of(Intake.Kind.HOMEWORK)))
                && updated.forSource(Intake.Source.WECHAT).equals(before.intake().forSource(Intake.Source.WECHAT)),
                "local fallback also retains named group and other source scope");
        for (String uncertain : List.of("帮我留意钉钉里的设备审批，飞书里需要负责人确认的会议也一起收进来",
                "帮我留意钉钉的采购审批，QQ 只收第八次作业", "留意钉钉的审批和会议", "帮我留意钉钉的采购审批排除历史审批",
                "帮我留意钉钉的审批，另外火鸟出新会议也跟进")) {
            var unresolved = ApplicationIntake.input(uncertain, List.of("钉钉", "飞书"));
            require(unresolved != null && unresolved.local().isEmpty(), "unclear constraints cannot produce a partial local intake");
        }
    }

    private static void verifySharedScopes(InstructionPlan.Snapshot before) throws Exception {
        var names = List.of("钉钉", "飞书", "企业微信");
        String simple = "钉钉和飞书的审批都帮我收一下";
        var simpleInput = ApplicationIntake.input(simple, names);
        require(simpleInput.needsRouting(AppNotice.requests(simple)) && simpleInput.local().size() == 2
                        && simpleInput.local().stream().allMatch(request -> request.filters().equals("审批通知")),
                "one trailing scope applies to both exact application names");

        String quoted = "帮我留意「钉钉」、飞书以及「企业微信」的采购审批，排除转发，QQ 的新作业也都收进来";
        var local = ApplicationIntake.input(quoted, names).local();
        require(local.stream().map(AppNotice.Request::name).toList().equals(List.of("钉钉", "飞书", "企业微信", "QQ"))
                        && local.get(3).dedicated() && !local.get(2).dedicated(),
                "quoted names and a separate connector retain their identities");
        var current = new AppNotice.Binding("first", "钉钉",
                new Intake.Scope(EnumSet.of(Intake.Kind.OTHER), List.of(), List.of("提醒测试")));
        var appDrafts = List.of(new AppNotice.Draft("first", "钉钉", local.get(0).filters(), current),
                new AppNotice.Draft("second", "飞书", local.get(1).filters(), null),
                new AppNotice.Draft("third", "企业微信", local.get(2).filters(), null));
        var preview = AppNotice.localCombined(local, before, appDrafts);
        require(preview.apps().stream().allMatch(change -> change.after().scope().topicKeywords().equals(List.of("采购审批"))
                        && change.after().scope().excludedKeywords().contains("转发"))
                        && preview.apps().get(0).after().scope().excludedKeywords().contains("提醒测试")
                        && preview.apps().get(1).after().scope().excludedKeywords().equals(List.of("转发"))
                        && preview.plan().prepare(true).rule().forSource(Intake.Source.QQ).kinds().equals(Set.of(Intake.Kind.HOMEWORK)),
                "all named applications receive the common subject and exclusion while retaining their individual existing rules");

        var namedGroup = ApplicationIntake.input("帮我留意钉钉和 QQ 群「活动组」的报名", names).local();
        require(namedGroup.size() == 2 && namedGroup.get(0).filters().equals("报名")
                        && AppNotice.dedicatedInstruction(namedGroup).contains("QQ 群「活动组」的报名"),
                "the shared topic also reaches a compatible named chat group");
        var separate = ApplicationIntake.input("帮我留意钉钉的审批与飞书的项目例会", names).local();
        require(separate.size() == 2 && separate.get(0).filters().equals("审批通知")
                        && separate.get(1).filters().endsWith("项目例会"),
                "individual scopes still stay with their source");
        for (String uncertain : List.of("帮我留意钉钉，飞书的审批", "帮我留意钉钉和飞书有新的项目会议就收进来",
                "帮我留意钉钉和火鸟和飞书的审批", "帮我留意钉钉和飞书的审批和资料",
                "帮我留意钉钉和 QQ 群「活动组」的采购审批", "帮我留意 \"钉钉\"飞书\"的审批")) {
            require(ApplicationIntake.input(uncertain, names).local().isEmpty(), "an unexplained or incompatible scope cannot be partly saved");
        }

        String phrase = "帮我留意钉钉和飞书的需要负责人确认的采购审批，排除转发";
        var complex = ApplicationIntake.input(phrase, names);
        require(complex.local().isEmpty(), "the local parser leaves a complex condition intact for the model");
        var routed = complex.model("fixture", request -> {
            require(request.getJSONArray("messages").getJSONObject(0).getString("content").contains("\"sources\":[1,2]"),
                    "the model receives the contract for a shared scope");
            return shared(phrase, 1, 2);
        });
        var complexDrafts = List.of(new AppNotice.Draft("first", "钉钉", routed.get(0).filters(), current),
                new AppNotice.Draft("second", "飞书", routed.get(1).filters(), null));
        var combined = AppNotice.combined(routed, complexDrafts, before, null, draft -> {
            require(draft.requirement().equals("的需要负责人确认的采购审批，排除转发")
                            && draft.currentScope().excludedKeywords().contains("提醒测试") == draft.identity().equals("first"),
                    "each application receives the full shared wording and its own existing scope");
            return new Intake.Scope(EnumSet.of(Intake.Kind.OTHER), List.of("负责人确认"), List.of("转发"), List.of("采购审批"));
        });
        require(combined.apps().size() == 2 && combined.apps().get(0).after().scope().keywords().equals(List.of("负责人确认"))
                        && combined.apps().get(0).after().scope().equals(combined.apps().get(1).after().scope()),
                "the model can compile the common qualifiers for both sources");
        var zone = java.time.ZoneId.of("Asia/Shanghai");
        var timestamp = java.time.Instant.parse("2026-06-01T04:00:00Z").toEpochMilli();
        for (var change : combined.apps()) {
            var binding = change.after();
            require(binding.candidate(binding.label(), "采购审批需负责人确认，明天 16:00 截止。", timestamp, zone, List.of()) != null
                            && binding.candidate(binding.label(), "采购审批明天 16:00 截止。", timestamp, zone, List.of()) == null
                            && binding.candidate(binding.label(), "负责人确认会议安排，明天 16:00 截止。", timestamp, zone, List.of()) == null
                            && binding.candidate(binding.label(), "转发采购审批，负责人确认。", timestamp, zone, List.of()) == null,
                    "the confirmed application scope requires both positive filters and still honors exclusions");
        }
        reject(complex, shared(phrase, 2, 1));
        reject(complex, shared(phrase.substring(0, phrase.indexOf('，')), 1, 2));
        reject(complex, response("帮我留意钉钉", "飞书的需要负责人确认的采购审批，排除转发"));
        String unrelated = "帮我留意钉钉的采购审批和飞书的项目例会";
        reject(ApplicationIntake.input(unrelated, names), shared(unrelated, 1, 2));
        String url = "帮我留意钉钉和飞书的采购审批 https://example.org/private";
        reject(ApplicationIntake.input(url, names), shared("帮我留意钉钉和飞书的采购审批 【链接1】", 1, 2));
    }

    private static String shared(String text, int... sources) throws Exception {
        var ids = new JSONArray();
        for (int source : sources) ids.put(source);
        return new JSONObject().put("routes", new JSONArray().put(new JSONObject().put("text", text)
                .put("sources", ids))).toString();
    }

    private static void verifySharedChatFilter() throws Exception {
        var qq = Intake.Source.QQ;
        var wechat = Intake.Source.WECHAT;
        var event = Intake.Kind.EVENT;
        var homework = Intake.Kind.HOMEWORK;
        var reference = Intake.Kind.REFERENCE;
        var current = Intake.interpret("汇入QQ的报名和作业，微信的资料", Intake.Rule.defaults())
                .withFilterWords(List.of("广告"), List.of()).withChatAdditions(List.of(
                        new ChatGroups.Addition(qq, List.of("活动组", "其他组"),
                                new Intake.Scope(EnumSet.of(event), List.of("校园"), List.of("撤销")))));
        var before = new InstructionPlan.Snapshot(current, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var catalog = List.of("钉钉");
        String phrase = "钉钉和 QQ 群『活动组』的报名都收，排除转发";
        var input = ApplicationIntake.input(phrase, catalog);
        var requests = input.local();
        require(requests.size() == 2 && requests.get(1).chatFilter() != null
                && requests.get(1).chatFilter().group().equals("活动组"), "common exclusion is bound to the exact named group");
        var drafts = List.of(new AppNotice.Draft("office", "钉钉", requests.getFirst().filters(), null));
        var preview = AppNotice.localCombined(requests, before, drafts);
        var setup = preview.plan().prepare(true);
        var applied = setup.rule();
        require(setup.connections().notifications() && setup.connections().course() == IntakeConnections.Course.NONE
                        && preview.plan().chatFilterPreview(setup).contains("QQ群「活动组」")
                        && preview.plan().chatFilterPreview(setup).contains("转发")
                        && preview.apps().getFirst().after().scope().excludedKeywords().equals(List.of("转发")),
                "the single preview shows both the app and the named group exclusion");
        require(allows(applied, qq, "活动组", event, "校园报名开始")
                        && !allows(applied, qq, "活动组", event, "转发校园报名")
                        && allows(applied, qq, "活动组", homework, "转发本周作业")
                        && allows(applied, qq, "其他组", event, "转发校园报名")
                        && applied.chatRoutes(qq, "其他组").stream().anyMatch(route ->
                                route.keywords().equals(List.of("校园")) && route.excludedKeywords().contains("撤销"))
                        && applied.forSource(wechat).equals(current.forSource(wechat)),
                "each existing registration route for the selected group honors the exclusion while other gates and groups are preserved");
        var remembered = preview.plan().remember(setup);
        require(!remembered.turns().isEmpty() && remembered.turns().getLast().applied().contains("排除 转发")
                        && !remembered.turns().getLast().chatIds().isEmpty(),
                "the successful scope is recorded with its group identity");
        require(requests.get(1).chatFilter().apply(applied).equals(applied), "repeating a confirmed filter is idempotent");
        require(input.model("fixture", ignored -> shared(phrase, 1, 2)).get(1).chatFilter().equals(requests.get(1).chatFilter()),
                "a grounded shared model route produces the same typed restriction");

        String mixed = "帮我留意钉钉、QQ 群「活动组」和微信群「校园报名」的报名，排除转发，学习通的新作业也都收进来";
        var filters = ApplicationIntake.input(mixed, catalog).local();
        var alongside = AppNotice.localCombined(filters, before, drafts).plan().prepare(true);
        require(alongside.connections().course() == IntakeConnections.Course.CHAOXING
                        && allows(alongside.rule(), wechat, "校园报名", event, "报名开始")
                        && !allows(alongside.rule(), wechat, "校园报名", event, "转发校内报名")
                        && alongside.rule().forSource(wechat).kinds().equals(Set.of(reference))
                        && alongside.rule().chatOverride(wechat, "校园报名") == null,
                "a new named group scope can be enabled alongside a separate course source without affecting default chat rules");
        for (String unclear : List.of("帮我留意钉钉和 QQ 的报名，排除转发", "帮我留意钉钉和 QQ 群「活动组」的报名，排除「广告、转发」")) {
            require(ApplicationIntake.input(unclear, catalog).local().isEmpty(), "this shared form requires an exact group and one literal exclusion");
        }
    }

    private static boolean allows(Intake.Rule rule, Intake.Source source, String group, Intake.Kind kind, String body) {
        return rule.chatRoutes(source, group).stream().anyMatch(route -> route.accepts(source, kind, group, body));
    }

    private static void verifyDedicatedSharedScopes() throws Exception {
        var qq = Intake.Source.QQ;
        var wechat = Intake.Source.WECHAT;
        var event = Intake.Kind.EVENT;
        var reference = Intake.Kind.REFERENCE;
        var current = Intake.interpret("汇入 QQ 的报名和作业，微信的报名，学习通作业", Intake.Rule.defaults());
        var before = new InstructionPlan.Snapshot(current, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        String phrase = "QQ 群『校内活动组』和微信群「校内活动组」的报名都收，排除转发";
        var joined = ApplicationIntake.input(phrase, List.of());
        require(joined != null && joined.needsRouting(AppNotice.requests(phrase)), "a shared connector scope requires no installed application");
        var requests = joined.local();
        require(requests.size() == 2 && requests.stream().allMatch(AppNotice.Request::dedicated)
                        && requests.get(0).chatFilter().source() == qq && requests.get(1).chatFilter().source() == wechat,
                "same-title groups are independently matched by platform");
        var preview = AppNotice.localCombined(requests, before, List.of());
        var setup = preview.plan().prepare();
        String labels = preview.plan().chatFilterPreview(setup);
        require(preview.apps().isEmpty() && labels.contains("QQ群「校内活动组」") && labels.contains("微信群「校内活动组」")
                        && labels.contains("转发"),
                "both connectors are shown in a single review");
        for (var source : List.of(qq, wechat)) {
            require(allows(setup.rule(), source, "校内活动组", event, "报名开始")
                            && !allows(setup.rule(), source, "校内活动组", event, "转发报名")
                            && allows(setup.rule(), source, "其他活动组", event, "转发报名"),
                    "the exclusion only affects the named group on its own platform");
        }
        require(allows(setup.rule(), qq, "校内活动组", Intake.Kind.HOMEWORK, "转发作业")
                        && setup.rule().forSource(Intake.Source.CHAOXING).equals(current.forSource(Intake.Source.CHAOXING))
                        && setup.connections().course() == IntakeConnections.Course.NONE,
                "previous homework collection and unrelated course source survive the update");
        require(preview.plan().remember(setup).turns().getLast().chatIds().size() == 2,
                "confirmed history distinguishes both group targets");
        require(joined.model("fixture", ignored -> shared(phrase, 1, 2)).equals(requests), "the model may ground a connector-only route");
        reject(joined, "{\"routes\":[]}");
        reject(joined, shared(phrase.substring(0, phrase.indexOf('，')), 1, 2));

        var ordinary = ApplicationIntake.input("汇入QQ和微信的报名和资料", List.of()).local();
        var ordinarySetup = AppNotice.localCombined(ordinary, before, List.of()).plan().prepare();
        require(ordinarySetup.rule().forSource(qq).kinds().equals(Set.of(event, reference))
                        && ordinarySetup.rule().forSource(wechat).kinds().equals(Set.of(event, reference))
                        && ordinarySetup.rule().forSource(Intake.Source.CHAOXING).equals(current.forSource(Intake.Source.CHAOXING)),
                "two positive categories go to both connectors while preserving the course collection");
        String misleadingTitles = "汇入 QQ 群「课程作业」和微信群『讲座报名』的资料";
        var titles = AppNotice.localCombined(ApplicationIntake.input(misleadingTitles, List.of()).local(), before, List.of())
                .plan().prepare().rule().chatAdditions();
        require(titles.size() == 2 && titles.stream().allMatch(addition -> addition.scope().kinds().equals(Set.of(reference))),
                "words inside group names never become requested categories");
        var calendar = ApplicationIntake.input("汇入 QQ 和日历的会议", List.of()).local();
        var calendarSetup = AppNotice.localCombined(calendar, before, List.of()).plan().prepare();
        require(calendarSetup.rule().forSource(qq).kinds().equals(Set.of(Intake.Kind.SCHEDULE))
                        && calendarSetup.connections().needsCalendarAddress(),
                "a shared schedule uses the proper calendar connection request");

        String singled = "汇入 QQ 群「校内活动组」的报名，排除转发";
        require(ApplicationIntake.input(singled, List.of()).local().getFirst().chatFilter() != null,
                "an explicitly named group can use the same local exclusion without a second source");
        require(ApplicationIntake.input("汇入QQ作业，微信的报名", List.of()) == null,
                "independent connector clauses keep the established instruction path");
        String reminder = "汇入QQ和微信的报名，截止前一天提醒";
        require(ApplicationIntake.input(reminder, List.of()) == null
                        && InstructionPlan.local(reminder, before).prepare().rule().reminderHours() == 24,
                "shared phrasing with a separate reminder retains the established reminder parser");
        require(ApplicationIntake.input("汇入QQ和微信的设备维护通知", List.of()) == null,
                "the existing model compiler can still interpret a custom topic");
        for (String unsupported : List.of("汇入 QQ 和日历的报名", "汇入 QQ 和学习通的资料",
                "QQ 群「校内活动组」和 QQ 群『校内活动组』的报名都收，排除转发")) {
            var invalid = ApplicationIntake.input(unsupported, List.of());
            require(invalid.local().isEmpty(), "incompatible or duplicate targets cannot produce a partial local plan");
            reject(invalid, shared(unsupported, 1, 2));
        }
    }

    private static void verifySharedLists() throws Exception {
        var qq = Intake.Source.QQ;
        var wechat = Intake.Source.WECHAT;
        var signup = Intake.Kind.EVENT;
        var reference = Intake.Kind.REFERENCE;
        var homework = Intake.Kind.HOMEWORK;
        var kinds = EnumSet.of(signup, reference);
        var words = List.of("转发", "广告");
        var original = Intake.interpret("汇入 QQ 的报名和作业，微信的报名和资料，学习通作业", Intake.Rule.defaults())
                .withChatAdditions(List.of(new ChatGroups.Addition(qq, List.of("校内活动组", "其他群"),
                        new Intake.Scope(EnumSet.of(signup), List.of("校内"), List.of("撤回")))));
        var before = new InstructionPlan.Snapshot(original, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        String text = "钉钉、QQ 群『校内活动组』和微信群「校内活动组」的报名、资料都收，排除「转发」和广告";
        var input = ApplicationIntake.input(text, List.of("钉钉"));
        var requests = input.local();
        require(requests.size() == 3 && requests.subList(1, 3).stream().allMatch(request ->
                        request.chatFilter().kinds().equals(kinds) && request.chatFilter().exclusions().equals(words)),
                "all named groups receive the full category and exclusion lists");
        require(input.model("fixture", ignored -> shared(text, 1, 2, 3)).equals(requests),
                "a grounded model route compiles the same complete lists");
        reject(input, shared(text.substring(0, text.lastIndexOf('和')), 1, 2, 3));
        var drafts = List.of(new AppNotice.Draft("office", "钉钉", requests.getFirst().filters(), null));
        var combined = AppNotice.localCombined(requests, before, drafts);
        var setup = combined.plan().prepare(true);
        var app = combined.apps().getFirst().after().scope();
        require(app.kinds().equals(kinds) && app.excludedKeywords().equals(words), "the application uses both category and exclusion words");
        var updated = setup.rule();
        for (var source : List.of(qq, wechat)) for (var kind : kinds) {
            require(allows(updated, source, "校内活动组", kind, "校内新消息")
                            && !allows(updated, source, "校内活动组", kind, "校内转发消息")
                            && !allows(updated, source, "校内活动组", kind, "校内广告消息")
                            && updated.chatRoutes(source, "校内活动组").stream().filter(route -> route.kinds().contains(kind))
                                    .allMatch(route -> route.excludedKeywords().containsAll(words)),
                    "all selected routes use both exclusions, including the group's newly enabled category");
        }
        require(allows(updated, qq, "校内活动组", homework, "转发作业")
                        && allows(updated, qq, "其他群", signup, "校内广告报名")
                        && updated.chatRoutes(qq, "校内活动组").stream().anyMatch(route -> route.kinds().contains(signup)
                                && route.keywords().equals(List.of("校内")) && route.excludedKeywords().contains("撤回")),
                "unselected categories, other groups and existing narrow rules retain their conditions");
        require(requests.get(1).chatFilter().apply(updated).equals(updated), "reapplying the list does not duplicate routes");
        String details = combined.plan().chatFilterPreview(setup);
        require(details.contains("报名") && details.contains("资料") && details.contains("转发") && details.contains("广告"),
                "the group preview shows effective categories and filter words");

        var termRule = Intake.interpret("汇入QQ本学期课程群的作业和报名，微信的报名", Intake.Rule.defaults());
        var term = new InstructionPlan.Snapshot(termRule, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var termPreview = AppNotice.localCombined(requests, term, drafts);
        require(termRule.chatRoutes(qq, "校内活动组").stream().anyMatch(Intake.Rule::currentQqCourses),
                "the fixture uses automatic semester course verification");
        var protectedSetup = termPreview.plan().prepare(true);
        var protectedRule = protectedSetup.rule();
        var protectedRoutes = protectedRule.chatRoutes(qq, "校内活动组");
        require(protectedRoutes.stream().filter(route -> route.kinds().contains(homework)).allMatch(route ->
                        route.currentQqCourses() && route.groups(qq).equals(List.of("校内活动组")) && route.excludedKeywords().isEmpty())
                        && protectedRoutes.stream().anyMatch(Intake.Rule::currentQqCourses)
                        && protectedRule.namedHomeworkGroups(qq).isEmpty()
                        && termPreview.plan().chatFilterPreview(protectedSetup).contains("作业按本学期课程核对"),
                "the rewired group preserves automatic homework verification and the stronger proof is visible");
        require(allows(protectedRule, qq, "校内活动组", signup, "校内报名")
                        && !allows(protectedRule, qq, "校内活动组", signup, "转发校内报名")
                        && protectedRule.chatRoutes(qq, "其他群").stream().anyMatch(Intake.Rule::currentQqCourses),
                "filtering non-homework leaves default course coverage running");
        var restored = protectedRule.withChatAdditions(ModelRules.decodeChatAdditions(ModelRules.encodeChatAdditions(protectedRule)));
        require(restored.equals(protectedRule), "the exact course guard survives local settings reload");
        var groupAddition = restored.chatAdditions().stream().filter(addition -> addition.source() == qq
                        && addition.groups().equals(List.of("校内活动组")) && addition.scope().kinds().contains(signup))
                .findFirst().orElseThrow();
        var changed = new RememberedGroup(qq, "校内活动组", groupAddition.scope(), groupAddition);
        var adjusted = changed.apply(restored, new Intake.Scope(EnumSet.of(signup), List.of(), List.of("广告")));
        require(adjusted.chatRoutes(qq, "校内活动组").stream().anyMatch(Intake.Rule::currentQqCourses),
                "a later edit to the remembered registration scope preserves the independent homework check");
        verifyCourseProof(restored);
        verifyCourseScopeSync(protectedRule);
        var homeworkFilter = ApplicationIntake.input("汇入 QQ 群「校内活动组」的作业和报名，排除广告", List.of());
        var revised = AppNotice.localCombined(homeworkFilter.local(), term, List.of()).plan().prepare().rule();
        require(revised.chatRoutes(qq, "校内活动组").stream().anyMatch(route -> route.currentQqCourses()
                        && route.excludedKeywords().contains("广告") && route.kinds().equals(Set.of(homework))),
                "a direct edit to the homework filter also keeps its course verification");

        String quoted = "QQ 群「校内活动组」和微信群「校内活动组」的报名和资料都收，排除「面试和讲座」以及Ad、ad";
        var standalone = ApplicationIntake.input(quoted, List.of()).local();
        require(standalone.stream().allMatch(request -> request.chatFilter().exclusions().equals(List.of("面试和讲座", "Ad"))),
                "a conjunction inside a quoted phrase stays literal and duplicate words are normalized");
        String overflow = "QQ 群「校内活动组」和微信群「校内活动组」的报名都收，排除甲、乙、丙、丁、戊、己、庚、辛、壬";
        try {
            ApplicationIntake.input(overflow, List.of());
            throw new AssertionError("a ninth exclusion should not be accepted");
        } catch (IllegalArgumentException rejected) {
            require(rejected.getMessage().contains("8 个排除词"), "saved exclusion limits apply to the whole local list");
        }
    }

    private static void verifySharedKeywords() throws Exception {
        var qq = Intake.Source.QQ;
        var wechat = Intake.Source.WECHAT;
        var signup = Intake.Kind.EVENT;
        var reference = Intake.Kind.REFERENCE;
        var group = "活动组";
        var oldScope = new Intake.Scope(EnumSet.of(signup), List.of("旧条件"), List.of("撤回"));
        var original = Intake.interpret("汇入QQ本学期课程群的作业和报名，微信的报名", Intake.Rule.defaults())
                .withChatAdditions(List.of(new ChatGroups.Addition(qq, List.of(group, "其他群"), oldScope)));
        var before = new InstructionPlan.Snapshot(original, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var words = List.of("校内", "竞赛");
        String scope = "的报名、资料都收，关键词是校内或者竞赛，排除转发、广告";
        String text = "钉钉、QQ 群「活动组」和微信群「活动组」" + scope;
        var input = ApplicationIntake.input(text, List.of("钉钉"));
        var requests = input.local();
        require(requests.size() == 3 && requests.subList(1, 3).stream().allMatch(part -> part.chatFilter().keywords().equals(words)),
                "a shared keyword list reaches all named chat sources");
        require(input.model("fixture", ignored -> shared(text, 1, 2, 3)).equals(requests), "grounded model routing retains the keywords");
        reject(input, shared(text.substring(0, text.indexOf('，')), 1, 2, 3));
        var draft = new AppNotice.Draft("office", "钉钉", requests.getFirst().filters(), null);
        var combined = AppNotice.localCombined(requests, before, List.of(draft));
        var binding = combined.apps().getFirst().after();
        require(binding.scope().keywords().equals(words) && AppNotice.decode(AppNotice.encode(java.util.Map.of("office", binding)))
                .get("office").equals(binding), "application keywords persist with the binding");
        var setup = combined.plan().prepare(true);
        var rule = setup.rule();
        for (var source : List.of(qq, wechat)) for (var kind : List.of(signup, reference)) {
            require(allows(rule, source, group, kind, "校内更新") && allows(rule, source, group, kind, "竞赛更新")
                            && !allows(rule, source, group, kind, "旧条件更新") && !allows(rule, source, group, kind, "转发竞赛更新")
                            && !allows(rule, source, group, kind, "校内广告"),
                    "each targeted route enforces the same any-keyword condition and exclusions");
        }
        require(rule.chatRoutes(qq, "其他群").stream().anyMatch(route -> route.kinds().contains(signup)
                                && route.keywords().equals(oldScope.keywords()) && route.excludedKeywords().equals(oldScope.excludedKeywords()))
                        && rule.chatRoutes(qq, group).stream().anyMatch(Intake.Rule::currentQqCourses)
                        && rule.chatRoutes(qq, group).stream().anyMatch(route -> route.kinds().contains(signup)
                                && route.excludedKeywords().contains("撤回") && route.keywords().equals(words)),
                "other groups, original exclusions and the homework course gate are preserved");
        require(requests.get(1).chatFilter().apply(rule).equals(rule) && rule.withChatAdditions(
                        ModelRules.decodeChatAdditions(ModelRules.encodeChatAdditions(rule))).equals(rule),
                "the updated routes are idempotent and survive settings reload");
        var memory = InstructionMemory.stored(combined.plan().remember(setup).encoded());
        require(combined.plan().chatFilterPreview(setup).contains("关键词 校内、竞赛")
                        && memory.turns().getFirst().applied().contains("关键词 校内、竞赛"),
                "the applied keywords appear in preview and persisted instruction memory");

        String clear = "汇入 QQ 群「活动组」和微信群「活动组」的报名，不限关键词";
        var filtered = new InstructionPlan.Snapshot(rule, List.of(), List.of(), ItemRules.empty(), memory);
        var removal = AppNotice.localCombined(ApplicationIntake.input(clear, List.of()).local(), filtered, List.of()).plan();
        var cleared = removal.prepare(true);
        require(allows(cleared.rule(), qq, group, signup, "普通更新") && !allows(cleared.rule(), qq, group, signup, "转发更新")
                        && !allows(cleared.rule(), qq, group, reference, "普通更新")
                        && removal.chatFilterPreview(cleared).contains("不限关键词"),
                "explicit clearing changes only the selected category and preserves exclusions");

        String topic = "钉钉和飞书的设备审批都收，排除转发，关键词为「校内和竞赛」或QQ";
        var apps = ApplicationIntake.input(topic, List.of("钉钉", "飞书"));
        var appRequests = apps.local();
        require(appRequests.size() == 2 && apps.model("fixture", ignored -> shared(topic, 1, 2)).equals(appRequests),
                "app name and connector words inside the keyword clause are literals");
        var device = new AppNotice.Draft("office", "钉钉", appRequests.getFirst().filters(), null);
        var deviceBinding = device.confirm(device.local()).after();
        var route = deviceBinding.route(List.of());
        require(route.accepts(Intake.Source.APP, Intake.Kind.OTHER, "钉钉", "校内和竞赛设备审批待确认")
                        && route.accepts(Intake.Source.APP, Intake.Kind.OTHER, "钉钉", "QQ设备审批待确认")
                        && !route.accepts(Intake.Source.APP, Intake.Kind.OTHER, "钉钉", "设备审批待确认")
                        && !route.accepts(Intake.Source.APP, Intake.Kind.OTHER, "钉钉", "校内和竞赛通知"),
                "a custom application topic and an explicit keyword are both required");

        String named = "汇入 QQ 群「活动组」和微信群「活动组」的报名，";
        for (String invalid : List.of("关键词是校内且竞赛", "关键词是", "关键词是校内或", "关键词是校内，关键词是竞赛",
                "关键词是甲、乙、丙、丁、戊、己、庚、辛、壬")) {
            try {
                ApplicationIntake.input(named + invalid, List.of());
                throw new AssertionError("invalid keyword clause fell through: " + invalid);
            } catch (IllegalArgumentException rejected) {
                require(rejected.getMessage().contains("关键词"), "malformed explicit keywords receive feedback");
            }
        }
    }

    private static void verifyConjunctiveKeywords() throws Exception {
        var qq = Intake.Source.QQ;
        var wx = Intake.Source.WECHAT;
        var event = Intake.Kind.EVENT;
        String group = "学校活动";
        var base = Intake.interpret("汇入QQ本学期课程群的作业和报名，微信的报名，网页的报名", Intake.Rule.defaults());
        String named = "QQ 群「学校活动」和微信群「学校活动」的报名都收";
        var initial = new InstructionPlan.Snapshot(base, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var any = ApplicationIntake.input(named + "，关键词是校内或竞赛，排除转发", List.of());
        var old = AppNotice.localCombined(any.local(), initial, List.of()).plan().prepare().rule();
        String request = "钉钉、" + named + "，排除广告，同时包含校内和竞赛";
        var input = ApplicationIntake.input(request, List.of("钉钉"));
        var routes = input.local();
        require(routes.size() == 3 && input.model("fixture", ignored -> shared(request, 1, 2, 3)).equals(routes),
                "both local and model routing preserve the explicit conjunction");
        reject(input, shared(request.substring(0, request.lastIndexOf('，')), 1, 2, 3));
        var before = new InstructionPlan.Snapshot(old, List.of(), List.of(), ItemRules.empty(), InstructionMemory.empty());
        var app = new AppNotice.Draft("office", "钉钉", routes.getFirst().filters(), null);
        var combined = AppNotice.localCombined(routes, before, List.of(app));
        var setup = combined.plan().prepare();
        var rule = setup.rule();
        require(allows(old, qq, group, event, "校内报名") && allows(old, qq, group, event, "竞赛报名"),
                "the legacy positive list still matches either word");
        for (var source : List.of(qq, wx)) {
            require(allows(rule, source, group, event, "校内竞赛报名") && !allows(rule, source, group, event, "校内报名")
                            && !allows(rule, source, group, event, "竞赛报名") && !allows(rule, source, group, event, "转发校内竞赛报名")
                            && !allows(rule, source, group, event, "校内竞赛广告"),
                    "both terms are required in each named chat and exclusions still win");
            var filter = rule.chatRoutes(source, group).stream().filter(route -> route.kinds().contains(event)).findFirst().orElseThrow();
            require(filter.admission(source, event, group, "校内报名", "").word().equals("竞赛")
                            && !NotificationReplay.scope(rule, source).equals(NotificationReplay.scope(old, source)),
                    "the missing term is identified and the import cache scope changes");
        }
        require(rule.chatRoutes(qq, group).stream().anyMatch(Intake.Rule::currentQqCourses)
                        && rule.chatRoutes(qq, "别的群").stream().anyMatch(Intake.Rule::currentQqCourses)
                        && combined.plan().chatFilterPreview(setup).contains("同时包含 校内、竞赛")
                        && combined.plan().remember(setup).turns().getFirst().applied().contains("同时包含 校内、竞赛"),
                "the original course verification is kept and applied memory records the conjunction");
        var saved = rule.withChatAdditions(ModelRules.decodeChatAdditions(ModelRules.encodeChatAdditions(rule)));
        require(saved.equals(rule), "the group condition persists locally");
        var office = combined.apps().getFirst().after();
        var binding = AppNotice.decode(AppNotice.encode(java.util.Map.of("office", office))).get("office");
        var application = binding.route(List.of()).forSource(Intake.Source.APP);
        require(binding.equals(office) && application.accepts(Intake.Source.APP, event, "通知", "校内竞赛报名")
                && !application.accepts(Intake.Source.APP, event, "通知", "竞赛报名"), "the application condition survives a reload");
        var later = ScopeAdjustment.localScope(rule, binding.scope(), "添加排除词「转发」");
        var switched = ScopeAdjustment.localScope(rule, later, "关键词改为校内或竞赛");
        require(later.requireAllKeywords() && !ScopeAdjustment.localScope(rule, later, "不限关键词").requireAllKeywords()
                        && !switched.requireAllKeywords() && switched.keywords().equals(later.keywords()),
                "other edits retain the conjunction and users can clear or replace it with either matching term");
        var website = "https://example.org/events";
        var web = rule.withWebScopes(java.util.Map.of(website, later));
        var restored = web.withWebScopes(ModelRules.decodeWebScopes(ModelRules.encodeWebScopes(web))).forWeb(website);
        require(restored.accepts(Intake.Source.IMPORT, event, "通知", "校内竞赛报名")
                        && !restored.accepts(Intake.Source.IMPORT, event, "通知", "校内报名"),
                "the same rule applies to a locally edited website after reload");
        String meeting = "汇入钉钉的项目例会，同时包含研发和评审";
        var meetingFilter = ApplicationIntake.input(meeting, List.of("钉钉")).local().getFirst().filters();
        var meetingScope = new AppNotice.Draft("office", "钉钉", meetingFilter, null).local();
        require(meetingScope.requireAllKeywords() && meetingScope.keywords().equals(List.of("项目例会", "研发", "评审")),
                "an explicit meeting name remains one of the required conditions");
        try {
            ApplicationIntake.input(named + "，同时包含校内或竞赛", List.of());
            throw new AssertionError("a disjunction cannot silently become a conjunction");
        } catch (IllegalArgumentException rejected) {
            require(rejected.getMessage().contains("同时包含"), "mixed operators produce a direct explanation");
        }

        var device = java.util.UUID.randomUUID();
        var workspace = java.util.UUID.randomUUID();
        String secret = SyncEnvelope.newRecoveryKey();
        var older = SyncState.empty().edit(device, java.util.Map.of(), Set.of(), new SyncRules(old, ItemRules.empty()));
        require(older.encode().getInt("format") < 8, "legacy any-word states keep the original format");
        var state = SyncState.empty().edit(device, java.util.Map.of(), Set.of(), new SyncRules(rule, ItemRules.empty()));
        require(state.encode().getInt("format") == 8, "portable conjunctions require format eight");
        var received = SyncEnvelope.open(workspace, secret, SyncEnvelope.seal(workspace, secret, state)).rules().restoreIntake(web);
        require(received.equals(web) && !allows(received, qq, group, event, "校内报名"),
                "the receiving device preserves its local webpages and continues enforcing both chat terms");
        try {
            SyncState.decode(state.encode().put("format", 7));
            throw new AssertionError("a payload cannot disguise the new mode as a legacy format");
        } catch (IllegalArgumentException rejected) {
            require(rejected.getMessage().contains("数据不匹配"), "mismatched versions are rejected before applying intake");
        }
    }

    private static void verifyCourseProof(Intake.Rule rule) {
        var source = Intake.Source.QQ;
        String group = "校内活动组";
        String body = "程序设计练习作业\n请在明天19:00前提交作业。";
        var zone = java.time.ZoneId.of("Asia/Shanghai");
        long time = java.time.Instant.parse("2026-11-30T03:00:00Z").toEpochMilli();
        var candidate = Intake.parse(source, group, body, time, zone, Intake.Kind.HOMEWORK);
        boolean rejectedAsUnverified = false;
        boolean acceptedAsVerified = false;
        for (var route : IntakeProbe.notification(rule, source, group, group, body, time, zone, candidate, ignored -> false)) {
            require(!route.match().included(), "a group title alone is not enough to take a protected assignment");
            rejectedAsUnverified |= route.match().cause() == IntakeProbe.Cause.COURSE_GROUP;
        }
        for (var route : IntakeProbe.notification(rule, source, group, group, body, time, zone, candidate, ignored -> true)) {
            acceptedAsVerified |= route.match().included() && route.rule().currentQqCourses();
        }
        require(rejectedAsUnverified && acceptedAsVerified, "the guarded import distinguishes missing and confirmed course evidence");
    }

    private static void verifyCourseScopeSync(Intake.Rule rule) throws Exception {
        var device = java.util.UUID.randomUUID();
        var workspace = java.util.UUID.randomUUID();
        String secret = SyncEnvelope.newRecoveryKey();
        var state = SyncState.empty().edit(device, java.util.Map.of(), Set.of(), new SyncRules(rule, ItemRules.empty()));
        require(state.encode().getInt("format") == 7, "guarded rules require the upgraded sync format");
        var received = SyncEnvelope.open(workspace, secret, SyncEnvelope.seal(workspace, secret, state));
        require(received.rules().intake().equals(rule), "the encrypted sync round trip preserves the course condition");
        try {
            SyncState.decode(state.encode().put("format", 1));
            throw new AssertionError("older formats cannot declare a newer course condition");
        } catch (IllegalArgumentException rejected) {
            require(rejected.getMessage().contains("数据不匹配"), "a mismatched format cannot apply the course rule");
        }
    }

    private static String response(String... parts) throws Exception {
        var routes = new JSONArray();
        for (int index = 0; index < parts.length; index++) routes.put(new JSONObject().put("source", index + 1).put("text", parts[index]));
        return new JSONObject().put("routes", routes).toString();
    }

    private static void reject(ApplicationIntake.Input input, String answer) throws Exception {
        try { input.model("fixture", ignored -> answer); }
        catch (IllegalArgumentException invalid) { return; }
        throw new AssertionError("unattributed or incomplete model result must be rejected");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
