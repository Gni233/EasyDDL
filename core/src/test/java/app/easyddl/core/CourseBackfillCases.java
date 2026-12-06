package app.easyddl.core;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public final class CourseBackfillCases {
    private static final long NOW = Instant.parse("2026-11-28T12:00:00Z").toEpochMilli();
    private static final String COURSE = "程序设计基础与实验（C语言）";
    private static final String GROUP = "26秋 C语言1班";
    private static final String CHAT = AgendaSource.groupKey(Intake.Source.QQ, GROUP);

    public static void main(String[] args) throws Exception {
        verifyClassBoundaries();
        verifyMisplacedNotices();
        verifyRestoredRows();
        var notice = local(3, "@全体成员作业 2 已发布", null, null, GROUP, CHAT);
        var first = local(1, "期中作业", link(49, 31), null, GROUP, CHAT);
        var second = local(2, "作业5", link(49, 35), null, GROUP, CHAT);
        var submitted = work(49, 32, "第2次作业", "已提交");
        var otherClass = work(50, 32, "第2次作业", "已提交");
        var group = List.of(first, second, notice);
        require(CourseBackfill.reviewTarget(group, notice.id(), ZoneOffset.UTC, NOW) == null,
                "a matching display name alone cannot expose a course check entry");
        var confirmedGroup = group.stream().map(item -> withConversation(item, "confirmed-qq-1")).toList();
        var courseTarget = new CourseBackfill.Target(CourseLinks.Provider.UCAS, "882/49");
        require(courseTarget.equals(CourseBackfill.reviewTarget(confirmedGroup, notice.id(), ZoneOffset.UTC, NOW)),
                "two distinct formal assignments in a verified conversation expose the same class");
        require(CourseBackfill.reviewTargets(confirmedGroup, ZoneOffset.UTC, NOW).equals(Map.of(notice.id(), courseTarget)),
                "class review enumerates the unresolved notices without including its formal anchors");
        var independent = List.of(confirmedGroup.get(0), confirmedGroup.get(1), withConversation(notice, "another-chat"));
        require(CourseBackfill.reviewTarget(independent, notice.id(), ZoneOffset.UTC, NOW) == null && match(independent, List.of(submitted)).isEmpty(),
                "a different identified conversation cannot borrow a matching group's class or ordinal-only assignment");
        require(match(group, List.of(otherClass, submitted)).get(3L).equals(submitted),
                "two formal items in the same chat identify the original class");
        require(match(List.of(first, notice), List.of(submitted)).isEmpty(), "a single forwarded reference cannot bind ordinal-only notices");
        var current = new CourseBackfill.Local(notice.id(), notice.address(), notice.due(), notice.proof(), notice.chats(), Set.of("882/49"));
        require(courseTarget.equals(CourseBackfill.reviewTarget(List.of(current), current.id(), ZoneOffset.UTC, NOW)),
                "the verified current catalog can expose the first linkless assignment");
        require(match(List.of(current), List.of(otherClass, submitted)).equals(java.util.Map.of(3L, submitted)),
                "a verified current class identifies the first notice without an existing platform item");
        require(match(List.of(current, local(4, "课堂练习", link(50, 38), null, GROUP, CHAT)), List.of(submitted)).isEmpty(),
                "a contrary official assignment outweighs a proposed group binding");
        var ambiguous = local(4, "课堂练习", link(50, 38), null, GROUP, CHAT);
        require(match(List.of(first, second, notice, ambiguous), List.of(submitted)).isEmpty(), "cross-class chat evidence remains ambiguous");
        require(CourseBackfill.reviewTarget(List.of(confirmedGroup.get(0), confirmedGroup.get(1), confirmedGroup.get(2),
                withConversation(ambiguous, "confirmed-qq-1")), notice.id(), ZoneOffset.UTC, NOW) == null,
                "conflicting class evidence withholds the course check entry");
        var alias = local(19, "期中作业", link(49, 31).replace("mooc.mooc.ucas", "mooc.ucas"), null, GROUP, CHAT);
        require(CourseBackfill.reviewTarget(List.of(confirmedGroup.get(0), withConversation(alias, "confirmed-qq-1"), confirmedGroup.get(2)),
                notice.id(), ZoneOffset.UTC, NOW) == null, "two official host variants of one assignment are still one anchor");
        var sameNumericScope = new CourseBackfill.Work(COURSE, submitted.title(), submitted.address().replace("mooc.mooc.ucas.edu.cn",
                "mooc1.chaoxing.com"), "已提交", submitted.deadline(), NOW);
        require(match(confirmedGroup, List.of(sameNumericScope)).isEmpty()
                && match(confirmedGroup, List.of(sameNumericScope, submitted)).equals(java.util.Map.of(3L, submitted)),
                "identical course and class numbers on another provider cannot supply the assignment");
        require(match(group, List.of(submitted, work(49, 42, "作业2", "待提交"))).isEmpty(),
                "a second open assignment with the same number prevents backfill");
        var open = work(49, 32, "第2次作业", "待提交");
        require(match(group, List.of(open)).equals(java.util.Map.of(3L, open)) && !open.submitted(),
                "an unopposed open row can supply the assignment link without setting submitted");
        var conflicting = CourseBackfill.confirmed(List.of(submitted, open), new CourseSubmission(Set.of()), Set.of(submitted.key()));
        require(match(group, conflicting).isEmpty() && match(group, List.of(open, submitted)).isEmpty(),
                "disagreement about the same assignment also prevents open backfill");
        require(match(group, List.of(work(49, 32, "第2次作业", "待核对"))).isEmpty(),
                "an unknown state cannot supply an entry on its own");
        var unsure = CourseBackfill.inspectMatches(confirmedGroup,
                List.of(work(49, 32, "第2次作业", "待核对"), work(49, 38, "第8次作业", "待核对")), ZoneOffset.UTC, NOW, false);
        require(unsure.bindings().isEmpty() && unsure.unconfirmed().equals(Set.of(notice.id())),
                "uncertain status applies only to a notice that could be this assignment");
        var unrelated = CourseBackfill.inspectMatches(confirmedGroup,
                List.of(work(49, 38, "第8次作业", "待核对")), ZoneOffset.UTC, NOW, false);
        require(unrelated.bindings().isEmpty() && unrelated.unconfirmed().isEmpty(),
                "unrelated history does not prevent reporting a fully read class with no unique match");
        verifyIdentityWithoutReceipt(confirmedGroup, group, notice);
        require(match(group, CourseBackfill.confirmed(List.of(submitted), new CourseSubmission(Set.of()), Set.of(submitted.key()))).isEmpty(),
                "a contradictory submission cannot be attached");
        var closed = work(49, 32, "第2次作业", "已截止");
        require(!match(group, List.of(closed)).get(3L).submitted(), "a deadline lapse is distinguishable from submitted");
        var generic = local(5, "关于作业的提交再和同学们强调一下", null, null, GROUP, CHAT);
        require(match(List.of(first, second, generic), List.of(submitted)).isEmpty(), "general instructions do not match a specific assignment");
        var deadline = Instant.parse("2026-11-29T18:00:00Z").toEpochMilli();
        var named = local(6, "双缝实验数据拟合", null, deadline, COURSE + "群", CHAT);
        require(match(List.of(named), List.of(work(49, 39, "双缝实验数据拟合", "已提交"))).containsKey(6L),
                "same precise date and distinct course and title can confirm a named notice");
        verifyPartialCoverage(confirmedGroup, named, submitted, otherClass);
        var directProof = HomeworkMatch.describe("改期作业", null, NOW,
                List.of(new HomeworkMatch.Original(GROUP, "请同学们核对作业入口\n" + submitted.address(), null, false, false)),
                HomeworkPatterns.Rules.empty());
        var direct = new CourseBackfill.Local(7, null, NOW, directProof, Set.of(CHAT));
        require(match(List.of(direct), List.of(otherClass, submitted)).equals(java.util.Map.of(7L, submitted)),
                "a unique official link in an original survives a mismatched local date");
        require(CourseBackfill.match(List.of(direct), List.of(submitted), ZoneOffset.UTC, NOW, false).equals(Map.of(7L, submitted)),
                "an exact original link can use its already verified complete class within a partial run");
        var earlier = new CourseBackfill.Work(COURSE, submitted.title(), submitted.address(), submitted.status(), "2026-02-01 18:00", NOW);
        require(match(group, List.of(earlier)).isEmpty(), "out-of-window archived deadlines do not bind recent notices");
        var page = new JSONObject().put("closedRows", new JSONArray().put(new JSONObject().put("status", "已提交")
                .put("title", "作业2").put("url", submitted.address()))).put("rows", new JSONArray());
        require(CourseBackfill.page(CourseLinks.Provider.UCAS, page, COURSE, NOW).size() == 1
                && CourseBackfill.page(CourseLinks.Provider.UCAS, page.put("unresolvedClosed", true), COURSE, NOW) == null,
                "an ambiguous closed list cannot confirm a new attachment");
        var term = "2026-2027 秋季学期";
        var roster = CourseRoster.fromCatalog(term, List.of(new CourseRoster.Card(COURSE, "882/49")), NOW);
        require("C语言".equals(roster.courseForGroup(GROUP)) && "882/49".equals(roster.targets().get("C语言"))
                && roster.courseForGroup("25秋 C语言1班") == null && roster.courseForGroup("C语言1班") == null,
                "only the verified term and unique catalog class can resolve the numbered course group");
        var duplicate = CourseRoster.fromCatalog(term, List.of(new CourseRoster.Card(COURSE, "882/49"),
                new CourseRoster.Card("C语言程序设计", "882/50")), NOW);
        require(duplicate.targets().isEmpty() && duplicate.courseForGroup(GROUP) == null, "same subject in two classes is unresolved");
        var location = java.nio.file.Files.createTempDirectory("course-roster-test");
        try {
            var legacy = CourseRoster.verified(term, List.of(COURSE), NOW);
            legacy.save(location);
            require(CourseRoster.read(location, NOW).equals(legacy), "name-only rosters still round trip");
            roster.save(location);
            require(CourseRoster.read(location, NOW).equals(roster) && legacy.scope().equals(roster.scope()),
                    "formal class survives reopening without resetting group verification");
        } finally {
            java.nio.file.Files.deleteIfExists(location.resolve("current-course-roster.properties"));
            java.nio.file.Files.delete(location);
        }
        var review = new java.util.HashSet<String>(Set.of("881/33"));
        CourseReview.addCurrentTargets(review, Set.of("882/49"));
        require(review.equals(Set.of("881/33", "@882/49")) && CourseReview.includes(review, "882/49")
                && !CourseReview.includes(review, "882/50") && !CourseReview.includes(review, "882"),
                "directory-only targets require an exact class in the current catalog");
        var chatsOnly = new Intake.Rule(EnumSet.of(Intake.Source.WECHAT), EnumSet.of(Intake.Kind.HOMEWORK), 24, true, List.of());
        var namedChat = chatsOnly.withChatSelection(chatsOnly, Map.of(Intake.Source.WECHAT, List.of(GROUP)), "");
        require(!chatsOnly.courseCatalogOnly(CourseLinks.Provider.UCAS) && namedChat.courseCatalogOnly(CourseLinks.Provider.UCAS)
                && !namedChat.courseCatalogOnly(CourseLinks.Provider.CHAOXING) && namedChat.courseGroup(Intake.Source.WECHAT, GROUP)
                && !namedChat.courseGroup(Intake.Source.QQ, GROUP) && !namedChat.courseGroup(Intake.Source.WECHAT, "别的群"),
                "only an explicit homework group's own platform can bootstrap its current class");
        require(!AgendaSource.conversationKey(Intake.Source.QQ, "same-id").equals(AgendaSource.conversationKey(Intake.Source.WECHAT, "same-id")),
                "a reused conversation identifier never proves a different source");
        System.out.println("PASS open and closed assignment backfill, class evidence, deadline fallback, and ambiguity guards");
    }

    private static void verifyClassBoundaries() {
        var expected = Set.of("882/49");
        require(HomeworkMatch.verifiedClassAllows(link(49, 32), expected), "verified class can use its formal assignment");
        require(!HomeworkMatch.verifiedClassAllows(link(50, 32), expected), "the same work number belongs to a different class");
        require(!HomeworkMatch.verifiedClassAllows(link(49, 32).replace("&clazzId=49", ""), expected),
                "a link with no class cannot inherit a verified linkless notice");
        require(HomeworkMatch.verifiedClassAllows(link(50, 32), Set.of()), "unverified context keeps the existing evidence rules");
        require(HomeworkMatch.verifiedClassesAgree(expected, Set.of("882/49"))
                && !HomeworkMatch.verifiedClassesAgree(expected, Set.of("882/50"))
                && !HomeworkMatch.verifiedClassesAgree(expected, Set.of("882/49", "882/50")),
                "two linkless conversations need the same unambiguous verified class");
    }

    private static void verifyMisplacedNotices() {
        var current = work(49, 32, "第2次作业", "待提交");
        var archive = work(50, 32, "第2次作业", "已提交");
        var duplicate = work(49, 42, "第2次作业", "待提交");
        var qq = new CourseBackfill.AttachedNotice("qq", archive.address(), CHAT, "882/49",
                local(1, "作业2", null, null, GROUP, CHAT).proof(), null);
        var wx = new CourseBackfill.AttachedNotice("wx", archive.address(), AgendaSource.groupKey(Intake.Source.WECHAT, GROUP),
                "882/49", local(2, "第2次作业已发布", null, null, GROUP, CHAT).proof(), current.due(ZoneOffset.UTC));
        var direct = new CourseBackfill.AttachedNotice("direct", archive.address(), CHAT, "882/49",
                HomeworkMatch.describe("作业2", null, NOW, List.of(new HomeworkMatch.Original(GROUP,
                        "作业2入口\n" + archive.address(), null, false, false)), HomeworkPatterns.Rules.empty()), null);
        var alreadyCorrect = new CourseBackfill.AttachedNotice("correct", current.address(), CHAT, "882/49", qq.proof(), null);
        var unknownClass = new CourseBackfill.AttachedNotice("unknown", archive.address(), CHAT, "882", qq.proof(), null);
        var differentDay = new CourseBackfill.AttachedNotice("day", archive.address(), CHAT, "882/49", qq.proof(),
                Instant.parse("2026-11-30T18:00:00Z").toEpochMilli());
        var stale = new CourseBackfill.AttachedNotice("stale", archive.address(), CHAT, "882/49",
                HomeworkMatch.describe("作业2", null, Instant.parse("2026-07-01T12:00:00Z").toEpochMilli(),
                        List.of(new HomeworkMatch.Original(GROUP, "作业2已发布", null, false, false)), HomeworkPatterns.Rules.empty()), null);
        var sources = List.of(qq, wx, direct, alreadyCorrect, unknownClass, differentDay, stale);
        require(CourseBackfill.misplacedNotices(sources, Set.of(current, archive), ZoneOffset.UTC, NOW)
                .equals(Map.of("qq", current, "wx", current)), "recover only recent linkless messages with an exact different class");
        require(CourseBackfill.misplacedNotices(sources, Set.of(current, duplicate), ZoneOffset.UTC, NOW).isEmpty(),
                "an unresolved duplicate in the same class never moves a previously attached source");
        require(CourseBackfill.misplacedNotices(sources, Set.of(archive), ZoneOffset.UTC, NOW).isEmpty(),
                "the wrong class list cannot replace a verified complete class list");
        require(CourseBackfill.attachedNotice("two", archive.address(), Intake.Source.QQ,
                new HomeworkMatch.Original(GROUP, "作业2已发布\n作业3已发布", null, false, false),
                "882/49", NOW, ZoneOffset.UTC) == null, "an original that covers two homework numbers moves as neither separate assignment");
    }

    private static void verifyRestoredRows() {
        var workspace = java.util.UUID.randomUUID();
        var rule = Intake.interpret("只汇入国科大在线作业", Intake.Rule.defaults()).withCourseProviders(Set.of(CourseLinks.Provider.UCAS));
        var submitted = work(49, 82, "第2次作业", "已提交");
        var otherClass = work(50, 82, "第2次作业", "已提交");
        String identity = LocalSync.restoredAssignment(workspace, submitted.key());
        var selected = CourseBackfill.restoredRows(workspace, List.of(submitted, submitted, otherClass), rule);
        require(selected.size() == 2 && selected.get(identity).equals(submitted),
                "archived rows retain the exact workspace, provider, course, class and assignment identity");
        var conflict = work(49, 82, "第2次作业", "待提交");
        require(CourseBackfill.restoredRows(workspace, List.of(submitted, conflict), rule).isEmpty(),
                "conflicting reads cannot restore an archived item");
        require(CourseBackfill.restoredRows(workspace, List.of(submitted), rule.withCourseProviders(Set.of(CourseLinks.Provider.CHAOXING))).isEmpty(),
                "disabled providers cannot reattach their archived rows");
    }

    private static CourseBackfill.Local local(long id, String title, String address, Long due, String group, String chat) {
        var originals = new java.util.ArrayList<HomeworkMatch.Original>();
        originals.add(new HomeworkMatch.Original(group, title, null, false, false));
        if (address != null) originals.add(new HomeworkMatch.Original(COURSE, title, address, true, false));
        return new CourseBackfill.Local(id, address, due, HomeworkMatch.describe(title, address, NOW, originals, HomeworkPatterns.Rules.empty()), Set.of(chat));
    }

    private static void verifyIdentityWithoutReceipt(List<CourseBackfill.Local> confirmed, List<CourseBackfill.Local> unverified,
                                                     CourseBackfill.Local notice) {
        var historical = work(49, 32, "第2次作业", "已完成");
        var rows = List.of(historical);
        var trusted = Set.of(historical);
        require(match(confirmed, rows).isEmpty(), "provider-wide rows alone do not establish a link for a general completed label");
        var result = CourseBackfill.inspectMatches(confirmed, rows, ZoneOffset.UTC, NOW, false, trusted);
        require(result.bindings().get(notice.id()).equals(historical) && !historical.submitted()
                        && CourseChecks.rowReceipt(CourseLinks.Provider.UCAS, historical.key(), rows) == null,
                "a complete exact class can establish a link and date independently of submission");
        require(CourseBackfill.inspectMatches(unverified, rows, ZoneOffset.UTC, NOW, true, trusted).bindings().isEmpty(),
                "a similar group name and old forwarded links cannot turn a general row into a trusted match");
        var competing = work(49, 42, "第2次作业", "已完成");
        require(CourseBackfill.inspectMatches(confirmed, List.of(historical, competing), ZoneOffset.UTC, NOW, false,
                        Set.of(historical, competing)).bindings().isEmpty(), "two records with the same number have no unique identity");
        var conflicting = new CourseBackfill.Work(historical.course(), historical.title(), historical.address(),
                "待提交", "2026-11-30 11:00", NOW);
        require(CourseBackfill.inspectMatches(confirmed, List.of(historical, conflicting), ZoneOffset.UTC, NOW, false,
                        Set.of(historical, conflicting)).bindings().isEmpty(), "conflicting snapshots do not supply a receipt or date");
    }

    private static void verifyPartialCoverage(List<CourseBackfill.Local> confirmed, CourseBackfill.Local byDate,
                                              CourseBackfill.Work submitted, CourseBackfill.Work otherClass) {
        var provider = CourseLinks.Provider.UCAS;
        String list = "https://mooc.mooc.ucas.edu.cn/work/worklist?courseId=882&clazzId=";
        var coverage = new CourseBackfill.Coverage();
        var rows = List.of(submitted, work(49, 39, "双缝实验数据拟合", "已提交"));
        coverage.add(CourseBackfill.classRead(provider, "882/49", List.of(list + 49, list + "49&page=2"), rows, true));
        coverage.add(CourseBackfill.classRead(provider, "882/50", List.of(list + 50), List.of(otherClass), false));
        var local = new java.util.ArrayList<>(confirmed);
        local.add(byDate);
        require(coverage.rows().equals(rows) && CourseBackfill.match(local, coverage.rows(), ZoneOffset.UTC, NOW, false)
                .equals(Map.of(3L, submitted)), "missing class cannot block a verified class, but title and date alone cannot use partial catalog results");
        require(CourseBackfill.classRead(provider, "882/49", List.of(list + 49, list + 50), rows, true).conflicting()
                && CourseBackfill.classRead(provider, "882/49", List.of(list + 49), List.of(otherClass), false).conflicting(),
                "cross-class pages and rows never attest a complete class");
        var unscoped = CourseBackfill.classRead(provider, "882/49", List.of("https://mooc.mooc.ucas.edu.cn/work/worklist?courseId=882"), rows, true);
        require(!unscoped.conflicting() && unscoped.rows() == null, "a list without a verified class stays eligible only for full-run matching");
        coverage.add(CourseBackfill.classRead(provider, "882/49", List.of(list + 49), rows, false));
        require(coverage.rows().isEmpty(), "another incomplete batch for the same class withholds independent write back");
    }

    private static CourseBackfill.Local withConversation(CourseBackfill.Local item, String conversation) {
        return new CourseBackfill.Local(item.id(), item.address(), item.due(), item.proof(), item.chats(), item.verifiedClasses(), Set.of(conversation));
    }

    private static CourseBackfill.Work work(int clazz, int id, String title, String status) {
        return new CourseBackfill.Work(COURSE, title, link(clazz, id), status, "2026-11-29 18:00", NOW);
    }

    private static String link(int clazz, int id) {
        return "https://mooc.mooc.ucas.edu.cn/work/task?courseId=882&clazzId=" + clazz + "&workId=" + id;
    }

    private static java.util.Map<Long, CourseBackfill.Work> match(List<CourseBackfill.Local> local, List<CourseBackfill.Work> rows) {
        return CourseBackfill.match(local, rows, ZoneOffset.UTC, NOW);
    }

    private static void require(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
