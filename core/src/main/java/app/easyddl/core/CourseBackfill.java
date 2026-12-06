package app.easyddl.core;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Matches verified course rows against homework already collected or restored. */
public final class CourseBackfill {
    private static final Set<String> OPEN = Set.of("未交", "未提交", "未完成", "待提交", "待作答", "待完成",
            "去作答", "继续作答", "可补交", "补交", "未作答", "待重做");
    private static final Set<String> SUBMITTED = Set.of("已交", "已提交", "已批阅", "待批阅", "待互评");
    private static final Set<String> CLOSED = Set.of("已截止", "已结束", "不可补交", "逾期未交");
    private enum Disposition { OPEN, SUBMITTED, CLOSED, UNKNOWN }

    public record Work(String course, String title, String address, String status, String deadline, long observedAt) {
        public String key() { return CourseLinks.assignmentKey(address); }
        public boolean submitted() { return SUBMITTED.contains(status); }
        public boolean canBind() { return disposition() != Disposition.UNKNOWN; }
        public boolean identityOnly() { return status.equals("已完成"); }
        private Disposition disposition() {
            if (OPEN.contains(status)) return Disposition.OPEN;
            if (SUBMITTED.contains(status)) return Disposition.SUBMITTED;
            if (CLOSED.contains(status)) return Disposition.CLOSED;
            return Disposition.UNKNOWN;
        }
        Work unconfirmed() { return new Work(course, title, address, "待核对", deadline, observedAt); }
        public String body() {
            return "【" + course + "】" + title + '\n' + status
                    + (deadline.isEmpty() ? "" : "\n截止时间 " + deadline) + '\n' + address;
        }
        public Long due(ZoneId zone) { return HomeworkDates.listTime(body(), observedAt, zone); }
        public String fingerprint() { return CourseProgress.hash("course-archive\n" + body()); }
    }

    public record Local(long id, String address, Long due, HomeworkMatch.Proof proof, Set<String> chats, Set<String> verifiedClasses,
                        Set<String> confirmedChats) {
        public Local(long id, String address, Long due, HomeworkMatch.Proof proof, Set<String> chats) {
            this(id, address, due, proof, chats, Set.of());
        }

        public Local(long id, String address, Long due, HomeworkMatch.Proof proof, Set<String> chats, Set<String> verifiedClasses) {
            this(id, address, due, proof, chats, verifiedClasses, Set.of());
        }
    }

    public record Target(CourseLinks.Provider provider, String course) {}
    public record ClassRead(Target target, List<Work> rows, boolean conflicting) {}
    public record Matches(Map<Long, Work> bindings, Set<Long> unconfirmed) {}
    public record AttachedNotice(String fingerprint, String ownerAddress, String group, String verifiedClass,
                                 HomeworkMatch.Proof proof, Long due) {}

    public static final class Coverage {
        private final Map<Target, List<Work>> complete = new LinkedHashMap<>();
        private final Set<Target> incomplete = new HashSet<>();

        public void add(ClassRead read) {
            if (read == null) return;
            if (read.rows == null || read.conflicting) {
                incomplete.add(read.target);
                complete.remove(read.target);
            } else if (!incomplete.contains(read.target)) {
                complete.computeIfAbsent(read.target, ignored -> new ArrayList<>()).addAll(read.rows);
            }
        }

        public boolean complete(Target target) { return complete.containsKey(target); }
        public List<Work> rows(Target target) { return List.copyOf(complete.getOrDefault(target, List.of())); }
        public List<Work> rows() { return complete.values().stream().flatMap(List::stream).collect(java.util.stream.Collectors.toList()); }
        public void clear() { complete.clear(); incomplete.clear(); }
    }

    private record ClassEvidence(Target target, boolean conflict) {}
    private record Candidate(Work work, HomeworkMatch.Proof proof, Target scope, Long due) {}
    private CourseBackfill() {}

    public static boolean openStatus(String status) { return OPEN.contains(status); }
    public static boolean closedStatus(String status) { return SUBMITTED.contains(status) || CLOSED.contains(status); }

    /** Archived rows may restore an existing synced assignment only through its full official identity. */
    public static Map<String, Work> restoredRows(UUID workspace, List<Work> rows, Intake.Rule rule) {
        if (workspace == null) return Map.of();
        var found = new LinkedHashMap<String, Work>();
        var conflicting = new HashSet<String>();
        for (var work : rows) {
            String key = work.key();
            if (!CourseLinks.fullAssignmentIdentity(key)) continue;
            String identity = LocalSync.restoredAssignment(workspace, key);
            var prior = found.putIfAbsent(identity, work);
            if (prior != null && (!prior.status.equals(work.status) || !prior.course.equals(work.course)
                    || !prior.title.equals(work.title) || !prior.deadline.equals(work.deadline))) conflicting.add(identity);
        }
        found.keySet().removeAll(conflicting);
        found.values().removeIf(work -> !closedStatus(work.status)
                || !java.util.Arrays.stream(CourseLinks.Provider.values()).anyMatch(provider ->
                        provider.accepts(work.address) && rule.courseHomework(provider))
                || !rule.accepts(Intake.Source.CHAOXING, Intake.Kind.HOMEWORK, work.course, work.body()));
        return found;
    }

    /** The established course label and the official identifiers both come from the inspected list. */
    public static Work read(CourseLinks.Provider provider, JSONObject row, String course, long observedAt) {
        if (provider == null || row == null || course.isBlank() || course.length() > 160 || observedAt <= 0) return null;
        String address = row.optString("url");
        if (!provider.accepts(address) || !CourseLinks.fullAssignmentIdentity(CourseLinks.assignmentKey(address))) return null;
        String title = row.optString("title").strip();
        String status = row.optString("status").strip();
        String deadline = row.optString("deadline").strip();
        if (title.isEmpty() || title.length() > 160 || status.isEmpty() || status.length() > 20 || deadline.length() > 65) return null;
        return new Work(course, title, address, status, deadline, observedAt);
    }

    public static List<Work> page(CourseLinks.Provider provider, JSONObject page, String course, long observedAt) {
        if (page.optBoolean("unresolvedClosed")) return null;
        var all = new ArrayList<Work>();
        for (String field : List.of("rows", "closedRows")) {
            var rows = page.optJSONArray(field);
            if (rows == null || rows.length() > 300) return null;
            for (int i = 0; i < rows.length(); i++) {
                var work = read(provider, rows.optJSONObject(i), course, observedAt);
                if (work == null) return null;
                all.add(work);
            }
        }
        return all;
    }

    public static List<Work> confirmed(List<Work> rows, CourseSubmission completion, Set<String> pending) {
        var known = new HashSet<>(completion.observed());
        known.addAll(assignmentKeys(rows));
        known.addAll(pending);
        return rows.stream().map(work -> {
            String key = work.key();
            boolean unconfirmed = CourseLinks.ambiguousAssignment(key, known)
                    || closedStatus(work.status) && CourseLinks.matchesUnambiguousAssignment(key, pending, known)
                    || work.submitted() && !completion.matches(key);
            return unconfirmed ? work.unconfirmed() : work;
        })
                .collect(java.util.stream.Collectors.toList());
    }

    static Set<String> assignmentKeys(List<Work> rows) {
        var keys = new HashSet<String>();
        for (Work row : rows) {
            String key = row.key();
            if (key != null) keys.add(key);
        }
        return keys;
    }

    /** A partial provider run can only bind a class whose selected class and every list page agree. */
    public static ClassRead classRead(CourseLinks.Provider provider, String catalogClass, List<String> pages, List<Work> rows, boolean complete) {
        if (!CourseReview.exactClass(catalogClass)) return null;
        var selected = new Target(provider, catalogClass);
        boolean exactLists = !pages.isEmpty();
        for (String page : pages) {
            if (!provider.accepts(page)) return new ClassRead(selected, null, true);
            String observed = CourseLinks.listCourseTarget(page);
            if (observed != null && !CourseReview.matches(catalogClass, observed)) return new ClassRead(selected, null, true);
            exactLists &= catalogClass.equals(observed);
        }
        if (rows.stream().anyMatch(row -> !selected.equals(target(row.address)))) {
            return new ClassRead(selected, null, true);
        }
        return new ClassRead(selected, exactLists && complete ? List.copyOf(rows) : null, false);
    }

    private static Map<String, Map<Target, Set<String>>> anchors(List<Local> local, long cutoff, boolean confirmedOnly) {
        var byChat = new HashMap<String, Map<Target, Set<String>>>();
        for (var item : local) {
            var chats = confirmedOnly ? item.confirmedChats : item.chats;
            if (!item.proof.course() || item.proof.updated() < cutoff || chats.isEmpty()) continue;
            String key = CourseLinks.assignmentKey(item.address);
            if (!CourseLinks.fullAssignmentIdentity(key) || item.proof.links().size() != 1
                    || !CourseLinks.matchesAssignment(key, item.proof.links())) continue;
            var scope = target(item.address);
            if (scope == null) continue;
            // Host aliases may refer to one assignment. Distinct course work identifiers count as anchors.
            String identity = scope.provider.name() + key.substring(key.indexOf('|'));
            for (var chat : chats) {
                var assignments = byChat.computeIfAbsent(chat, ignored -> new HashMap<>())
                        .computeIfAbsent(scope, ignored -> new HashSet<>());
                if (!CourseLinks.matchesAssignment(identity, assignments)) assignments.add(identity);
            }
        }
        return byChat;
    }

    private static ClassEvidence classEvidence(Local item, Map<String, Map<Target, Set<String>>> byChat, Set<String> chats) {
        var scopes = new HashSet<Target>();
        for (String verified : item.verifiedClasses) scopes.add(new Target(CourseLinks.Provider.UCAS, verified));
        for (String chat : chats) {
            var known = byChat.get(chat);
            if (known == null) continue;
            if (known.size() > 1) return new ClassEvidence(null, true);
            known.forEach((scope, assignments) -> {
                if (assignments.size() >= 2 || !item.verifiedClasses.isEmpty()) scopes.add(scope);
            });
        }
        return new ClassEvidence(scopes.size() == 1 ? scopes.iterator().next() : null, scopes.size() > 1);
    }

    private static Target target(String address) {
        String scope = CourseLinks.assignmentCourseTarget(address);
        if (scope == null) return null;
        for (var provider : CourseLinks.Provider.values()) if (provider.accepts(address)) return new Target(provider, scope);
        return null;
    }

    private static boolean linkless(Local item, long cutoff) {
        return !item.proof.course() && !item.chats.isEmpty() && item.proof.updated() >= cutoff
                && CourseLinks.assignmentKey(item.address) == null;
    }

    public static Target reviewTarget(List<Local> local, long id, ZoneId zone, long now) {
        long cutoff = CourseReview.cutoff(now, zone);
        var item = local.stream().filter(candidate -> candidate.id == id).findFirst().orElse(null);
        if (item == null || !reviewable(item, cutoff)) return null;
        return reviewTarget(item, anchors(local, cutoff, false), anchors(local, cutoff, true));
    }

    public static Map<Long, Target> reviewTargets(List<Local> local, ZoneId zone, long now) {
        long cutoff = CourseReview.cutoff(now, zone);
        var broad = anchors(local, cutoff, false);
        var confirmed = anchors(local, cutoff, true);
        var targets = new LinkedHashMap<Long, Target>();
        for (var item : local) {
            if (!reviewable(item, cutoff)) continue;
            var target = reviewTarget(item, broad, confirmed);
            if (target != null) targets.put(item.id, target);
        }
        return targets;
    }

    private static boolean reviewable(Local item, long cutoff) {
        return linkless(item, cutoff) && item.proof.links().isEmpty() && HomeworkMatch.identifiesWork(item.proof);
    }

    private static Target reviewTarget(Local item, Map<String, Map<Target, Set<String>>> all,
                                       Map<String, Map<Target, Set<String>>> verified) {
        var broad = classEvidence(item, all, item.chats);
        if (broad.target == null || broad.conflict) return null;
        var confirmed = classEvidence(item, verified, item.confirmedChats);
        return broad.target.equals(confirmed.target) ? confirmed.target : null;
    }

    public static Map<Long, Work> match(List<Local> local, List<Work> rows, ZoneId zone, long now) {
        return match(local, rows, zone, now, true);
    }

    public static Map<Long, Work> match(List<Local> local, List<Work> rows, ZoneId zone, long now, boolean completeRun) {
        return inspectMatches(local, rows, zone, now, completeRun).bindings();
    }

    public static AttachedNotice attachedNotice(String fingerprint, String ownerAddress, Intake.Source source,
                                                HomeworkMatch.Original original, String verifiedClass, long observedAt,
                                                ZoneId zone) {
        if (original.approximate() || original.web() || !ChatGroups.supports(source)
                || HomeworkPatterns.question(original.body()) || HomeworkMatch.signatures(original.body()).size() > 1) return null;
        var candidate = Intake.parse(source, original.context(), original.body(), observedAt, zone, Intake.Kind.HOMEWORK);
        return new AttachedNotice(fingerprint, ownerAddress, AgendaSource.groupKey(source, original.context()), verifiedClass,
                HomeworkMatch.describe(candidate.title(), original.link(), observedAt, List.of(original), HomeworkPatterns.Rules.empty()),
                candidate.due());
    }

    /** Finds misplaced chat originals using only rows from fully read, exact classes. */
    public static Map<String, Work> misplacedNotices(List<AttachedNotice> originals, Set<Work> exactClassRows,
                                                     ZoneId zone, long now) {
        if (exactClassRows.isEmpty()) return Map.of();
        var detached = new ArrayList<Local>();
        for (int index = 0; index < originals.size(); index++) {
            var notice = originals.get(index);
            var owner = target(notice.ownerAddress());
            if (owner == null || owner.provider() != CourseLinks.Provider.UCAS || !CourseReview.exactClass(owner.course())
                    || !CourseLinks.fullAssignmentIdentity(CourseLinks.assignmentKey(notice.ownerAddress()))
                    || notice.group().isBlank() || !CourseReview.exactClass(notice.verifiedClass()) || owner.course().equals(notice.verifiedClass())
                    || !notice.proof().links().isEmpty() || !HomeworkMatch.identifiesWork(notice.proof())) continue;
            detached.add(new Local(index, null, notice.due(), notice.proof(), Set.of(notice.group()), Set.of(notice.verifiedClass())));
        }
        if (detached.isEmpty()) return Map.of();
        var matches = inspectMatches(detached, List.copyOf(exactClassRows), zone, now, false, exactClassRows);
        var result = new LinkedHashMap<String, Work>();
        matches.bindings().forEach((index, work) -> result.put(originals.get(index.intValue()).fingerprint(), work));
        return result;
    }

    public static Matches inspectMatches(List<Local> local, List<Work> rows, ZoneId zone, long now, boolean completeRun) {
        return inspectMatches(local, rows, zone, now, completeRun, Set.of());
    }

    /** Rows from a complete, exact class list can establish the link independently of a receipt. */
    public static Matches inspectMatches(List<Local> local, List<Work> rows, ZoneId zone, long now,
                                         boolean completeRun, Set<Work> exactClassRows) {
        long cutoff = CourseReview.cutoff(now, zone);
        var byChat = anchors(local, cutoff, false);
        var byConfirmedChat = anchors(local, cutoff, true);
        var candidates = new ArrayList<Candidate>();
        for (var row : rows) {
            var scope = target(row.address);
            if (scope == null || !CourseLinks.fullAssignmentIdentity(row.key())) continue;
            Long due = row.due(zone);
            if (due != null && due < cutoff) continue;
            var proof = HomeworkMatch.describe(row.title, row.address, row.observedAt,
                    List.of(new HomeworkMatch.Original(row.course, row.body(), row.address, true, false)), HomeworkPatterns.Rules.empty());
            candidates.add(new Candidate(row, proof, scope, due));
        }
        var result = new LinkedHashMap<Long, Work>();
        var unconfirmed = new HashSet<Long>();
        for (var item : local) {
            if (!linkless(item, cutoff)) continue;
            var evidence = classEvidence(item, byChat, item.chats);
            if (evidence.conflict) continue;
            var scope = evidence.target;
            if (!completeRun || !item.confirmedChats.isEmpty()) {
                var confirmed = classEvidence(item, byConfirmedChat, item.confirmedChats);
                if (confirmed.conflict || confirmed.target != null && scope != null && !confirmed.target.equals(scope)) continue;
                scope = confirmed.target;
            }
            Candidate match = null;
            boolean disagreement = false;
            for (var candidate : candidates) {
                boolean sameDay = item.due != null && candidate.due != null
                        && Instant.ofEpochMilli(item.due).atZone(zone).toLocalDate()
                        .equals(Instant.ofEpochMilli(candidate.due).atZone(zone).toLocalDate());
                boolean dateAgrees = item.due == null || candidate.due == null || sameDay;
                boolean exactLink = item.proof.links().size() == 1 && CourseLinks.matchesAssignment(candidate.work.key(), item.proof.links());
                boolean text = dateAgrees && item.proof.links().isEmpty() && (scope == null
                        ? completeRun && sameDay && HomeworkMatch.score(item.proof, candidate.proof) >= 45
                        : scope.equals(candidate.scope) && HomeworkMatch.sameWork(item.proof, candidate.proof));
                if (!(exactLink || text)) continue;
                if (match != null && !CourseLinks.matchesAssignment(candidate.work.key(), Set.of(match.work.key()))) {
                    match = null;
                    break;
                }
                if (match != null && (match.work.disposition() != candidate.work.disposition()
                        || match.due != null && candidate.due != null && !match.due.equals(candidate.due))) disagreement = true;
                if (match == null || candidate.due != null) match = candidate;
            }
            if (match == null) continue;
            boolean confirmedIdentity = match.work.identityOnly() && exactClassRows.contains(match.work)
                    && (match.scope.equals(reviewTarget(item, byChat, byConfirmedChat))
                    || item.proof.links().size() == 1
                    && CourseLinks.assignmentMatch(match.work.key(), item.proof.links().iterator().next()) == 2);
            if (!disagreement && (match.work.canBind() || confirmedIdentity)) result.put(item.id, match.work);
            else unconfirmed.add(item.id);
        }
        return new Matches(result, unconfirmed);
    }
}
