package app.easyddl.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class SourceCoverage {
    public static final String HEADING = "汇入状态";
    public static final String RECOVERY_HINT = "规则已同步。以下来源需要在这台设备接入。";
    public static final String READABLE_NOTICE = "已读到通知正文";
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
    private static final Pattern READ_TIME = Pattern.compile("(?:最近|上次|上回|最后一次).{0,24}(?:读到|收到|收录|汇入).{0,18}(?:时间|何时|什么时候|哪天|几点|了吗|了没)"
            + "|(?:何时|什么时候|哪天|几点).{0,24}(?:读到|收到|收录|汇入)");
    private static final Pattern NAMED_CHANNEL = Pattern.compile("(应用|网页源?|网站|栏目|日历)\\s*([「『“\"]([^」』”\"\\r\\n]{1,120})[」』”\"])");
    private static final Pattern FEWER = Pattern.compile("(?:为什么|怎么|为何).{0,20}(?:少了|变少|漏了|没出现)");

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

    public static Set<Target> recoveryTargets(Intake.Rule rule, Predicate<CourseLinks.Provider> courseMissing,
                                               BiPredicate<Intake.Source, Intake.Rule> chatMissing) {
        var targets = EnumSet.noneOf(Target.class);
        for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
            if (recoveryChatRoutes(rule, source).stream().anyMatch(route -> chatMissing.test(source, route))) {
                targets.add(source == Intake.Source.QQ ? Target.QQ : Target.WECHAT);
            }
        }
        boolean needsCatalog = recoveryChatRoutes(rule, Intake.Source.QQ).stream().anyMatch(Intake.Rule::currentQqCourses);
        if (rule.courseHomework() && rule.courseProviders().isEmpty() && configuredBase(rule, Intake.Source.CHAOXING)
                && CourseLinks.ACTIVE_PROVIDERS.stream().allMatch(courseMissing) && !needsCatalog) {
            targets.add(Target.COURSES);
        }
        for (var provider : CourseLinks.ACTIVE_PROVIDERS) {
            boolean named = rule.courseHomework(provider) && rule.courseProviders().contains(provider);
            if ((named || provider == CourseLinks.Provider.UCAS && needsCatalog) && courseMissing.test(provider)) {
                targets.add(provider == CourseLinks.Provider.UCAS ? Target.UCAS : Target.CHAOXING);
            }
        }
        return targets;
    }

    public static List<Intake.Rule> recoveryChatRoutes(Intake.Rule rule, Intake.Source source) {
        var base = rule.forSource(source);
        boolean configured = configuredBase(rule, source) || !base.groups(source).isEmpty() || base.currentQqCourses();
        return rule.chatRoutes(source).stream()
                .filter(route -> !route.kinds().isEmpty() && (configured || !route.equals(base)))
                .collect(java.util.stream.Collectors.toList());
    }

    private static boolean configuredBase(Intake.Rule rule, Intake.Source source) {
        return !rule.sources().equals(Intake.Source.standard())
                || !rule.forSource(source).filterScope().equals(Intake.Rule.defaults().filterScope());
    }

    public static String recoveryLabel(int sources) { return "恢复来源 · " + sources + " 项"; }

    public static boolean recoveryAvailable(GitHubSyncSession.Status status) {
        return status != null && status.lastSuccess() > 0;
    }

    public static String notificationEvidence(long lastBody, long admitted, LongFunction<String> date) {
        if (lastBody < 0 && -lastBody > admitted) return "最近通知没有可读正文";
        if (admitted > 0) return "最近收录 " + date.apply(admitted);
        if (lastBody > 0) return READABLE_NOTICE;
        return "尚未读到可筛选的通知";
    }

    public static CourseLinks.Provider restoredCourseProvider(Intake.Rule rule, Set<ItemRules.Source> receipts) {
        if (!receipts.contains(ItemRules.Source.CHAOXING) || !rule.courseHomework() || rule.courseProviders().size() != 1) return null;
        return rule.courseProviders().stream().filter(CourseLinks.Provider::active).findFirst().orElse(null);
    }

    public record Named(Intake.Source source, String identity, String label, Intake.Kind kind) {
        public Named(Intake.Source source, String identity, String label) { this(source, identity, label, null); }
        public static Named chatNotifications(Intake.Source source) {
            if (!ChatGroups.supports(source)) throw new IllegalArgumentException("请选择 QQ 或微信。");
            return new Named(source, "", source.label);
        }

        public String key() {
            if (chatPlatform()) return "notification:" + source.name();
            return switch (source) {
                case APP -> AgendaSource.applicationKey(identity);
                case IMPORT -> AgendaSource.websiteKey(identity);
                default -> AgendaSource.groupKey(source, identity);
            };
        }

        public boolean chat() { return ChatGroups.supports(source); }
        public boolean chatPlatform() { return chat() && identity.isEmpty(); }

        public String heading() { return chatPlatform() ? source.label + "通知" : chat() ? source.label + "群「" + label + "」" : label; }
    }

    private record Mention(int start, int end, List<Named> sources) {}

    private SourceCoverage() {}

    public static Query read(String raw) {
        String phrase = QUOTED.matcher(Intake.normalize(raw)).replaceAll(" ");
        if (!allowsRead(phrase)) return null;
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

    public static Named named(String raw, Map<String, String> apps, List<String> feeds, Intake.Rule rule) {
        String phrase = QUOTED.matcher(Intake.normalize(FeedReader.withoutLinks(raw))).replaceAll(" ");
        if (phrase.length() > 1000 || !allowsRead(phrase) || !(STATUS.matcher(phrase).find() || MISSING.matcher(phrase).find()
                || READ_TIME.matcher(phrase).find() || FEWER.matcher(phrase).find())) return null;
        var matched = new LinkedHashMap<String, Named>();
        var groups = ChatGroups.NAMED_GROUP.matcher(raw);
        while (groups.find()) {
            String quoted = groups.group(1);
            String label = validLabel(quoted.substring(1, quoted.length() - 1));
            var source = Intake.normalize(groups.group()).startsWith("qq") ? Intake.Source.QQ : Intake.Source.WECHAT;
            put(matched, new Named(source, label, label));
        }
        var explicit = NAMED_CHANNEL.matcher(ChatGroups.withoutGroupNames(raw));
        while (explicit.find()) {
            String label = validLabel(explicit.group(3));
            put(matched, explicit.group(1).equals("应用") ? appNamed(label, apps) : siteNamed(label, feeds, rule));
        }
        var addresses = new java.util.LinkedHashSet<>(FeedReader.mentionedAddresses(raw));
        if (matched.isEmpty()) FeedReader.literalAddresses(raw).stream().filter(feeds::contains).forEach(addresses::add);
        for (String address : addresses) {
            put(matched, new Named(Intake.Source.IMPORT, address, websiteLabel(address, rule)));
        }
        if (matched.isEmpty()) {
            String text = Intake.normalize(FeedReader.withoutLinks(raw));
            var known = new LinkedHashMap<String, List<Named>>();
            for (var entry : apps.entrySet()) {
                if (AppNotice.builtIn(entry.getValue())) continue;
                var target = new Named(Intake.Source.APP, entry.getKey(), entry.getValue());
                addKnown(known, entry.getKey(), target);
                addKnown(known, entry.getValue(), target);
            }
            boolean qq = Intake.QQ_SOURCE.matcher(phrase).find();
            boolean wechat = phrase.contains("微信");
            for (var source : List.of(Intake.Source.QQ, Intake.Source.WECHAT)) {
                if (qq != wechat && (qq != (source == Intake.Source.QQ))) continue;
                var names = new java.util.LinkedHashSet<>(rule.groups(source));
                for (var addition : rule.chatAdditions()) if (addition.source() == source) names.addAll(addition.groups());
                for (String name : names) addKnown(known, name, new Named(source, name, name));
            }
            for (String address : feeds) {
                var target = new Named(Intake.Source.IMPORT, address, websiteLabel(address, rule));
                addKnown(known, target.label, target);
                var alias = rule.websiteNames().get(address);
                if (alias != null) addKnown(known, alias.publisher(), target);
            }
            var mentions = new ArrayList<Mention>();
            for (var entry : known.entrySet()) {
                String name = entry.getKey();
                String edge = "[a-z0-9_.!/]";
                String left = name.substring(0, 1).matches(edge) ? "(?<!" + edge + ")" : "";
                String right = name.substring(name.length() - 1).matches(edge) ? "(?!" + edge + ")" : "";
                var matches = Pattern.compile(left + Pattern.quote(name) + right).matcher(text);
                while (matches.find()) mentions.add(new Mention(matches.start(), matches.end(), entry.getValue()));
            }
            mentions.sort(java.util.Comparator.comparingInt((Mention item) -> item.end - item.start).reversed());
            var selected = new ArrayList<Mention>();
            for (var mention : mentions) {
                if (selected.stream().anyMatch(prior -> prior.start < mention.end && mention.start < prior.end)) continue;
                selected.add(mention);
                for (var target : mention.sources) put(matched, target);
            }
        }
        if (matched.size() > 1) throw new IllegalArgumentException("请用一个准确的群名、应用标识或网页地址指定要核对的来源。");
        var selected = matched.values().stream().findFirst().orElse(null);
        if (selected == null) return null;
        var kinds = Intake.literalKinds(phrase.replace(Intake.normalize(selected.label), " "));
        return kinds.size() == 1 ? new Named(selected.source, selected.identity, selected.label, kinds.iterator().next()) : selected;
    }

    private static void addKnown(Map<String, List<Named>> known, String raw, Named target) {
        String key = Intake.normalize(raw);
        if (!key.isEmpty()) known.computeIfAbsent(key, ignored -> new ArrayList<>()).add(target);
    }

    private static boolean allowsRead(String phrase) {
        return !WRITE.matcher(phrase).find() && !NEXT.matcher(phrase).find() && !ITEM_POINTER.matcher(phrase).find()
                && !ABOUT_STATUS.matcher(phrase).find();
    }

    private static Named appNamed(String label, Map<String, String> apps) {
        for (var app : apps.entrySet()) if (Intake.normalize(app.getKey()).equals(Intake.normalize(label))) {
            return new Named(Intake.Source.APP, app.getKey(), app.getValue());
        }
        var hits = apps.entrySet().stream().filter(entry -> Intake.normalize(entry.getValue()).equals(Intake.normalize(label)))
                .collect(java.util.stream.Collectors.toList());
        if (hits.size() > 1) throw new IllegalArgumentException("找到同名应用，请用包名或 Windows 应用标识指定。");
        if (hits.isEmpty()) return new Named(Intake.Source.APP, "", label);
        var hit = hits.get(0);
        return new Named(Intake.Source.APP, hit.getKey(), hit.getValue());
    }

    private static Named siteNamed(String label, List<String> feeds, Intake.Rule rule) {
        String name = Intake.normalize(label);
        var hits = feeds.stream().filter(address -> {
            var alias = rule.websiteNames().get(address);
            return Intake.normalize(websiteLabel(address, rule)).equals(name) || alias != null && Intake.normalize(alias.publisher()).equals(name);
        }).distinct().collect(Collectors.toList());
        if (hits.size() > 1) throw new IllegalArgumentException("找到同名网页，请写明要核对的网址。");
        if (hits.isEmpty()) return new Named(Intake.Source.IMPORT, "", label);
        var hit = hits.get(0);
        return new Named(Intake.Source.IMPORT, hit, websiteLabel(hit, rule));
    }

    private static String websiteLabel(String address, Intake.Rule rule) {
        var alias = rule.websiteNames().get(address);
        return alias == null ? FeedChecks.label(address) : alias.label();
    }

    private static String validLabel(String label) {
        String cleaned = label.strip();
        if (cleaned.isEmpty() || cleaned.length() > 120 || cleaned.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请写明要核对的来源名称。");
        }
        return cleaned;
    }

    private static void put(Map<String, Named> found, Named named) {
        found.putIfAbsent(named.source + "\n" + (named.key().isEmpty() ? Intake.normalize(named.label) : named.key()), named);
    }

    public static String retained(long time, LongFunction<String> date) {
        return time > 0 ? "最近留存原文的发送时间 · " + date.apply(time) : "本机暂无这一个来源的原文记录。";
    }

    public static List<Intake.Rule> namedChatRoutes(Intake.Rule rule, Named named) {
        if (named.chatPlatform()) return recoveryChatRoutes(rule, named.source);
        return Collections.unmodifiableList(rule.chatRoutes(named.source, named.identity).stream()
                .filter(route -> named.kind == null || route.kinds().contains(named.kind)).collect(Collectors.toList()));
    }

    public static String namedChatRange(List<Intake.Rule> routes, Named named) {
        if (named.chatPlatform()) return routes.isEmpty() ? "当前未汇入" + named.heading() + "。"
                : routes.stream().map(route -> chatRange(route, named.source)).distinct().collect(java.util.stream.Collectors.joining("\n"));
        if (routes.isEmpty()) return named.kind == null ? "当前规则未涵盖这个群。" : "当前规则未涵盖这个群的" + named.kind.label + "。";
        return routes.stream().map(route -> route.filterScope().summary()
                + (route.currentQqCourses() ? " · 作业按本学期课程群匹配" : "")).distinct().collect(java.util.stream.Collectors.joining("\n"));
    }

    public static String chatRange(Intake.Rule route, Intake.Source source) {
        var groups = route.groups(source);
        String name = groups.isEmpty() ? "默认范围" : "群聊「" + String.join("」「", groups) + "」";
        if (route.kinds().isEmpty()) return name + " · 当前未选事项类型";
        return name + " · " + route.filterScope().summary() + (route.currentQqCourses() ? " · 作业按本学期课程群匹配" : "");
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
