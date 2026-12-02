package app.luohui.windows;

import app.luohui.core.DeadlineEdit;
import app.luohui.core.DuplicateResolution;
import app.luohui.core.AgendaSource;
import app.luohui.core.AgendaSelection;
import app.luohui.core.ChatNoticeParts;
import app.luohui.core.CourseBackfill;
import app.luohui.core.CourseLinks;
import app.luohui.core.CourseReview;
import app.luohui.core.GeneralItems;
import app.luohui.core.Intake.Rule;
import app.luohui.core.Intake.Kind;
import app.luohui.core.HomeworkMatch;
import app.luohui.core.HomeworkNoticeParts;
import app.luohui.core.HomeworkPatterns;
import app.luohui.core.Intake;
import app.luohui.core.LocalSync;
import app.luohui.windows.DesktopInbox.Channel;
import app.luohui.windows.DesktopInbox.Evidence;
import app.luohui.windows.DesktopInbox.Item;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.time.ZoneId;
import java.util.UUID;
import java.util.function.LongPredicate;
import java.util.function.ToLongFunction;

final class HomeworkMerge {
    private HomeworkMerge() {}

    static boolean official(Item item) {
        if (item.identity() == null) return false;
        if (item.identity().contains(":chaoxing:")) return true;
        if (!LocalSync.isRestoredIdentity(item.identity())) return false;
        String assignment = CourseLinks.assignmentKey(item.link());
        return assignment != null && item.evidence().stream().anyMatch(evidence -> evidence.channel() == Channel.CHAOXING
                && !evidence.approximate() && CourseLinks.assignmentMatch(assignment, CourseLinks.assignmentKey(evidence.link())) > 0);
    }

    static Map<Long, Long> attachRestored(List<Item> items, UUID workspace, Set<DuplicateResolution.Pair> keptApart) {
        if (workspace == null) return Map.of();
        var restored = new HashMap<String, Item>();
        for (Item item : items) {
            if (!item.sample() && item.kind() == Kind.HOMEWORK && LocalSync.isRestoredIdentity(item.identity())) {
                restored.put(item.identity(), item);
            }
        }
        if (restored.isEmpty()) return Map.of();
        var redirects = new HashMap<Long, Long>();
        var updates = new LinkedHashMap<Long, Item>();
        for (Item item : items) {
            if (item.sample() || item.kind() != Kind.HOMEWORK || LocalSync.isRestoredIdentity(item.identity())
                    || item.evidence().stream().allMatch(Evidence::approximate)) continue;
            var anchor = restored.get(LocalSync.restoredAssignment(workspace, CourseLinks.assignmentKey(item.link())));
            if (anchor != null && !noticeEnvelope(item) && !separated(keptApart, anchor, item, redirects)) combine(anchor, item, updates, redirects);
        }
        if (!redirects.isEmpty()) {
            items.removeIf(item -> redirects.containsKey(item.id()));
            items.replaceAll(item -> updates.getOrDefault(item.id(), item));
        }
        return redirects;
    }

    record Reconciled(Map<Long, Long> redirects, Map<Long, Channel> archived) {}

    static Reconciled reconcile(List<Item> items, HomeworkPatterns.Rules learned, Map<Long, Long> transfers,
                                Set<DuplicateResolution.Pair> keptApart, Map<String, String> checkedGroups, long cutoff,
                                long now, ZoneId zone, Rule rule, LongPredicate statusRecorded) {
        var assignments = new ArrayList<Work>();
        var notices = new ArrayList<Work>();
        var envelopes = new ArrayList<Work>();
        for (Item item : items) {
            if (!item.sample() && item.kind() == Kind.HOMEWORK && !item.evidence().isEmpty()) {
                var proof = describe(item, learned);
                var classes = proof.course() || CourseLinks.assignmentKey(item.link()) != null
                        ? Set.<String>of() : DesktopInbox.verifiedChatClasses(item, checkedGroups, cutoff);
                var work = new Work(item, proof, classes);
                if (proof.course()) assignments.add(work);
                else if (ambiguousNotice(item, proof)) envelopes.add(work);
                else notices.add(work);
            }
        }
        var redirects = new HashMap<Long, Long>();
        var updates = new LinkedHashMap<Long, Item>();
        var pending = new ArrayList<Work>();
        for (Work notice : notices) {
            Work anchor = uniqueMatch(notice, assignments);
            if (anchor != null && !separated(keptApart, anchor.item, notice.item, transfers)) {
                combine(anchor.item, notice.item, updates, redirects);
                transfers.put(notice.item.id(), anchor.item.id());
            } else pending.add(notice);
        }
        var standing = new ArrayList<Work>();
        // Let direct text determine the remaining card title before older recognition records are attached.
        pending.sort(Comparator.comparing((Work work) -> work.item.evidence().stream().allMatch(Evidence::approximate)));
        for (Work notice : pending) {
            Work anchor = uniqueMatch(notice, standing);
            if (anchor == null || separated(keptApart, anchor.item, notice.item, transfers)) standing.add(notice);
            else {
                combine(anchor.item, notice.item, updates, redirects);
                transfers.put(notice.item.id(), anchor.item.id());
                if (!notice.verifiedClasses.isEmpty() && anchor.verifiedClasses.isEmpty()) {
                    standing.set(standing.indexOf(anchor), new Work(anchor.item, anchor.proof, notice.verifiedClasses));
                }
            }
        }
        var archived = new LinkedHashMap<Long, Channel>();
        for (Work envelope : envelopes) {
            attachLinkedParts(envelope.item, assignments, updates, transfers, keptApart, cutoff, zone, rule, checkedGroups);
            var current = updates.getOrDefault(envelope.item.id(), envelope.item);
            if (!statusRecorded.test(current.id()) && untouchedEnvelope(current)) {
                var original = current.evidence().getFirst();
                var parts = ChatNoticeParts.split(original.channel().source, original.origin(), original.body(), original.time(), zone);
                if (original.time() >= cutoff && HomeworkNoticeParts.allLinked(parts) && allPartsPresent(parts, current, items, updates, redirects, transfers, keptApart)) {
                    updates.put(current.id(), DesktopInbox.withDone(current, true, false, now));
                    archived.put(current.id(), original.channel());
                }
            }
        }
        if (!updates.isEmpty()) {
            items.removeIf(item -> redirects.containsKey(item.id()));
            items.replaceAll(item -> updates.getOrDefault(item.id(), item));
        }
        return new Reconciled(redirects, archived);
    }

    private static boolean separated(Set<DuplicateResolution.Pair> keptApart, Item first, Item other, Map<Long, Long> redirects) {
        return DuplicateResolution.Pair.blocks(keptApart, first.id(), other.id(), id -> DesktopInbox.transferredId(id, redirects));
    }

    static boolean noticeEnvelope(Item item) {
        return item.kind() == Kind.HOMEWORK && !official(item)
                && item.evidence().stream().anyMatch(source -> source.channel() != Channel.CHAOXING && noticeEnvelope(source.body()))
                && item.evidence().stream().noneMatch(source -> verifiesAssignment(source, item.link()));
    }

    private static boolean verifiesAssignment(Evidence original, String link) {
        if (link == null || original.approximate() || HomeworkNoticeParts.hasDistinctHeadings(original.body())) return false;
        var addresses = Intake.assignmentLinks(original.body());
        return addresses.size() == 1 && DesktopInbox.sameWorkLink(link, addresses.getFirst());
    }

    private static boolean ambiguousNotice(Item item, HomeworkMatch.Proof proof) {
        return proof.links().size() > 1 || proof.links().isEmpty() && proof.signatures().size() > 1 || noticeEnvelope(item);
    }

    static boolean noticeEnvelope(String body) {
        return HomeworkNoticeParts.hasDistinctHeadings(body) || Intake.assignmentLinks(body).size() > 1;
    }

    private static void attachLinkedParts(Item envelope, List<Work> assignments, Map<Long, Item> updates,
                                          Map<Long, Long> transfers, Set<DuplicateResolution.Pair> keptApart, long cutoff,
                                          ZoneId zone, Rule rule, Map<String, String> checkedGroups) {
        if (ChaoxingConnect.assignmentLink(envelope.link())) updates.put(envelope.id(), DesktopInbox.withoutWorkLink(envelope));
        for (Evidence original : envelope.evidence()) {
            if (original.approximate() || original.time() < cutoff) continue;
            var parts = ChatNoticeParts.split(original.channel().source, original.origin(), original.body(), original.time(), zone);
            if (!HomeworkNoticeParts.allLinked(parts)) continue;
            for (var part : parts) {
                if (!allowsPart(rule, original, part.body(), checkedGroups)) continue;
                String link = Intake.assignmentLinks(part.body()).getFirst();
                var exact = assignments.stream().filter(work -> DesktopInbox.sameWorkLink(work.item.link(), link)).limit(2).toList();
                if (exact.size() != 1 || separated(keptApart, exact.getFirst().item, envelope, transfers)) continue;
                var source = DesktopInbox.legacyWorkPart(original, part.body(), link);
                var target = updates.getOrDefault(exact.getFirst().item.id(), exact.getFirst().item);
                if (containsOriginal(target, source)) continue;
                var sources = new ArrayList<>(target.evidence());
                sources.add(source);
                updates.put(target.id(), DesktopInbox.withEvidence(target, sources.stream().sorted(Comparator.comparingLong(Evidence::time)).toList()));
            }
        }
    }

    private static boolean allowsPart(Rule rule, Evidence original, String body, Map<String, String> checkedGroups) {
        var source = original.channel().source;
        String group = AgendaSource.groupKey(source, original.origin());
        if (group.isEmpty() || !AgendaSource.receipts(original.provenance(), original.time()).containsKey(group)) return false;
        return rule.chatRoutes(source, original.origin()).stream().anyMatch(route -> (!route.currentQqCourses() || checkedGroups.containsKey(group))
                && route.accepts(source, Kind.HOMEWORK, original.origin(), body));
    }

    private static boolean untouchedEnvelope(Item item) {
        return item.evidence().size() == 1 && !item.evidence().getFirst().approximate()
                && !item.evidence().getFirst().provenance().isEmpty() && !item.done() && !item.submitted() && !item.amended()
                && item.due() == null && item.completedAt() == null && item.remindedFor() == null && item.reminderOverride() == null
                && item.localDeadline() == null && item.workDetail() == null && item.general().equals(GeneralItems.State.EMPTY);
    }

    private static boolean allPartsPresent(List<ChatNoticeParts.Part> parts, Item envelope, List<Item> items, Map<Long, Item> updates,
                                           Map<Long, Long> redirects, Map<Long, Long> transfers, Set<DuplicateResolution.Pair> keptApart) {
        var original = envelope.evidence().getFirst();
        for (var part : parts) {
            String link = Intake.assignmentLinks(part.body()).getFirst();
            var source = DesktopInbox.legacyWorkPart(original, part.body(), link);
            var targets = items.stream().filter(item -> item.id() != envelope.id() && item.kind() == Kind.HOMEWORK && !item.sample()
                            && !redirects.containsKey(item.id())).map(item -> updates.getOrDefault(item.id(), item))
                    .filter(item -> DesktopInbox.sameWorkLink(item.link(), link)).limit(2).toList();
            if (targets.size() != 1 || separated(keptApart, targets.getFirst(), envelope, transfers) || !containsOriginal(targets.getFirst(), source)) return false;
        }
        return true;
    }

    private static boolean containsOriginal(Item target, Evidence source) {
        return target.evidence().stream().anyMatch(entry -> entry.key().equals(source.key()) || entry.channel() == source.channel()
                && entry.origin().equals(source.origin()) && entry.body().equals(source.body()) && entry.time() == source.time());
    }

    private static Work uniqueMatch(Work notice, List<Work> choices) {
        Work best = null;
        int highest = 0;
        for (Work candidate : choices) {
            if (!exactAssignment(notice, candidate) && (!classAllows(notice, candidate) || !classAllows(candidate, notice)
                    || !HomeworkMatch.verifiedClassesAgree(notice.verifiedClasses, candidate.verifiedClasses))) continue;
            int score = HomeworkMatch.score(notice.proof, candidate.proof);
            if (score > highest) { best = candidate; highest = score; }
            else if (score > 0 && score == highest) best = null;
        }
        return best;
    }

    private static boolean exactAssignment(Work first, Work second) {
        return first.proof.links().size() == 1 && second.proof.links().size() == 1
                && CourseLinks.assignmentMatch(first.proof.links().iterator().next(), second.proof.links().iterator().next()) == 2;
    }

    private static boolean classAllows(Work notice, Work other) {
        if (notice.verifiedClasses.isEmpty()) return true;
        if (other.item.link() == null && other.proof.course()) return false;
        return HomeworkMatch.verifiedClassAllows(other.item.link(), notice.verifiedClasses);
    }

    private static void combine(Item target, Item other, Map<Long, Item> updates, Map<Long, Long> redirects) {
        Item anchor = updates.getOrDefault(target.id(), target);
        var evidence = new LinkedHashMap<String, Evidence>();
        for (Evidence entry : anchor.evidence()) evidence.put(entry.key(), entry);
        for (Evidence entry : other.evidence()) evidence.putIfAbsent(entry.key(), entry);
        var originals = evidence.values().stream().sorted(Comparator.comparingLong(Evidence::time)).toList();
        boolean otherReliable = other.evidence().stream().anyMatch(entry -> !entry.approximate());
        Long due = anchor.due() == null && otherReliable ? other.due() : anchor.due();
        var local = DeadlineEdit.Saved.newer(anchor.localDeadline(), other.localDeadline());
        var correction = DeadlineEdit.corrected(local);
        Long effective = correction == null ? due : correction.exactTime();
        Long reminder = effective != null && effective.equals(other.remindedFor())
                ? other.remindedFor() : anchor.remindedFor();
        String link = anchor.link();
        if (link == null || !ChaoxingConnect.assignmentLink(link) && ChaoxingConnect.assignmentLink(other.link())) link = other.link();
        boolean official = official(anchor);
        boolean conflict = !official && otherReliable && anchor.due() != null && other.due() != null && !anchor.due().equals(other.due());
        Long completedAt = anchor.completedAt();
        if (other.completedAt() != null) {
            completedAt = completedAt == null ? other.completedAt() : Math.min(completedAt, other.completedAt());
        }
        var work = DesktopInbox.boundWorkDetail(anchor, link);
        if (work == null || DesktopInbox.sameWorkLink(other.link(), link)) {
            work = DesktopInbox.combineWorkDetail(work, DesktopInbox.boundWorkDetail(other, link));
        }
        updates.put(anchor.id(), new Item(anchor.id(), anchor.kind(), anchor.title(), anchor.identity(), due, link,
                Math.max(anchor.updated(), other.updated()), anchor.done() || other.done(), anchor.attention() || conflict,
                anchor.sample(), anchor.amended() || other.amended(), reminder, originals,
                work, completedAt,
                anchor.submitted() || other.submitted(), anchor.general(),
                anchor.reminderOverride() != null ? anchor.reminderOverride() : other.reminderOverride(), local));
        redirects.putIfAbsent(other.id(), anchor.id());
    }

    private static HomeworkMatch.Proof describe(Item item, HomeworkPatterns.Rules learned) {
        boolean platform = official(item);
        var originals = item.evidence().stream()
                .map(source -> new HomeworkMatch.Original(source.origin(), source.body(), source.link(),
                        platform && source.channel() == Channel.CHAOXING, source.approximate(), source.channel() == Channel.WEB)).toList();
        return HomeworkMatch.describe(item.title(), item.link(), item.updated(), originals, learned);
    }

    record BackfillChange(List<AgendaSelection.Ref> refs, Map<Long, Long> transfers, Set<Long> unconfirmed) {}

    record OriginalMove(long from, long to, Evidence original) {}
    private record OwnedOriginal(long itemId, Evidence evidence) {}

    static List<OriginalMove> misplacedOriginals(List<Item> items, Map<String, String> checkedGroups, Set<CourseBackfill.Work> exactRows,
                                                 ZoneId zone, long now, Set<DuplicateResolution.Pair> keptApart) {
        if (checkedGroups.isEmpty() || exactRows.isEmpty()) return List.of();
        var formal = items.stream().filter(HomeworkMerge::hasExactCourseOriginal).toList();
        var notices = new ArrayList<CourseBackfill.AttachedNotice>();
        var owners = new HashMap<String, OwnedOriginal>();
        long cutoff = CourseReview.cutoff(now, zone);
        for (var item : formal) {
            for (var original : item.evidence()) {
                String checked = DesktopInbox.verifiedChatClass(original, checkedGroups, cutoff);
                if (checked == null) continue;
                if (AgendaSource.receipts(original.provenance(), original.time()).keySet().stream()
                        .map(checkedGroups::get).anyMatch(target -> target != null && !target.equals(checked))) continue;
                String fingerprint = item.id() + ":" + original.key();
                var notice = CourseBackfill.attachedNotice(fingerprint, item.link(), original.channel().source,
                        new HomeworkMatch.Original(original.origin(), original.body(), original.link(), false, original.approximate()),
                        checked, original.time(), zone);
                if (notice != null) {
                    notices.add(notice);
                    owners.put(fingerprint, new OwnedOriginal(item.id(), original));
                }
            }
        }
        var moves = new ArrayList<OriginalMove>();
        CourseBackfill.misplacedNotices(notices, exactRows, zone, now).forEach((fingerprint, work) -> {
            var owner = owners.get(fingerprint);
            var matches = formal.stream().filter(item -> CourseLinks.assignmentMatch(work.key(), CourseLinks.assignmentKey(item.link())) > 0).toList();
            if (matches.size() != 1) return;
            var target = matches.getFirst();
            if (target.id() != owner.itemId() && CourseLinks.assignmentMatch(work.key(), CourseLinks.assignmentKey(target.link())) == 2
                    && !keptApart.contains(DuplicateResolution.Pair.of(owner.itemId(), target.id()))) {
                moves.add(new OriginalMove(owner.itemId(), target.id(), owner.evidence()));
            }
        });
        return List.copyOf(moves);
    }

    private static boolean hasExactCourseOriginal(Item item) {
        if (item.sample() || item.kind() != Kind.HOMEWORK || !official(item)
                || !CourseLinks.Provider.UCAS.accepts(item.link())) return false;
        String key = CourseLinks.assignmentKey(item.link());
        return item.evidence().stream().anyMatch(original -> original.channel() == Channel.CHAOXING && !original.approximate()
                && CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(original.link())) == 2);
    }

    static List<CourseBackfill.Local> backfillLocals(List<Item> items, HomeworkPatterns.Rules learned, long cutoff,
                                                     Map<String, String> checkedGroups) {
        var candidates = new ArrayList<CourseBackfill.Local>();
        for (var item : items) {
            if (item.sample() || item.kind() != Kind.HOMEWORK || item.updated() < cutoff) continue;
            var proof = describe(item, learned);
            if (!proof.course() && ambiguousNotice(item, proof)) continue;
            var chats = new LinkedHashSet<String>();
            var confirmedChats = new LinkedHashSet<String>();
            for (var original : item.evidence()) {
                String group = original.approximate() ? "" : AgendaSource.groupKey(original.channel().source, original.origin());
                if (group.isEmpty()) continue;
                chats.add(group);
                if (original.time() >= cutoff && AgendaSource.receipts(original.provenance(), original.time()).containsKey(group)) {
                    confirmedChats.add(group);
                }
            }
            if (!chats.isEmpty()) candidates.add(new CourseBackfill.Local(item.id(), item.link(), item.due(), proof,
                    chats, checkedGroups.isEmpty() ? Set.of() : DesktopInbox.verifiedChatClasses(item, checkedGroups, cutoff), confirmedChats));
        }
        return candidates;
    }

    static BackfillChange attachBackfill(List<Item> items, List<CourseBackfill.Work> rows, HomeworkPatterns.Rules learned,
                                         ZoneId zone, long now, Map<String, String> checkedGroups, boolean completeRun, UUID workspace, Rule rule,
                                         Set<DuplicateResolution.Pair> keptApart, Set<Long> focusedItems, Set<CourseBackfill.Work> exactClassRows,
                                         ToLongFunction<Item> lastReopen) {
        long cutoff = CourseReview.cutoff(now, zone);
        if (items.stream().noneMatch(item -> !item.sample() && item.kind() == Kind.HOMEWORK && item.updated() >= cutoff
                && CourseLinks.assignmentKey(item.link()) == null)) return new BackfillChange(List.of(), Map.of(), Set.of());
        var current = new LinkedHashMap<Long, Item>();
        items.forEach(item -> current.put(item.id(), item));
        var transfers = new LinkedHashMap<Long, Long>();
        var refs = new ArrayList<AgendaSelection.Ref>();
        if (focusedItems == null) {
            var archived = CourseBackfill.restoredRows(workspace, rows, rule);
            current.replaceAll((id, item) -> {
                if (!LocalSync.isRestoredIdentity(item.identity()) || item.sample() || item.kind() != Kind.HOMEWORK
                        || item.updated() < cutoff || item.link() != null) return item;
                var work = archived.get(item.identity());
                return work == null ? item : attachCourseRow(item, work, zone, refs, lastReopen.applyAsLong(item));
            });
        }
        var candidates = backfillLocals(new ArrayList<>(current.values()), learned, cutoff, checkedGroups);
        var matches = CourseBackfill.inspectMatches(candidates, rows, zone, now, completeRun, exactClassRows);
        for (var binding : matches.bindings().entrySet()) {
            if (focusedItems != null && !focusedItems.contains(binding.getKey())) continue;
            var notice = current.get(binding.getKey());
            if (notice == null) continue;
            var work = binding.getValue();
            var anchors = current.values().stream().filter(item -> item.id() != notice.id() && !item.sample() && item.kind() == Kind.HOMEWORK
                    && CourseLinks.assignmentMatch(work.key(), CourseLinks.assignmentKey(item.link())) > 0).toList();
            if (anchors.size() > 1) continue;
            var anchor = notice;
            if (!anchors.isEmpty()) {
                if (separated(keptApart, anchors.getFirst(), notice, transfers)) continue;
                var combined = new HashMap<Long, Item>();
                combine(anchors.getFirst(), notice, combined, transfers);
                anchor = combined.get(anchors.getFirst().id());
                current.remove(notice.id());
            }
            current.put(anchor.id(), attachCourseRow(anchor, work, zone, refs, lastReopen.applyAsLong(anchor)));
        }
        if (!refs.isEmpty()) {
            items.clear();
            items.addAll(current.values());
        }
        return new BackfillChange(List.copyOf(refs), transfers, matches.unconfirmed());
    }

    private static Item attachCourseRow(Item anchor, CourseBackfill.Work work, ZoneId zone, List<AgendaSelection.Ref> refs, long lastReopen) {
        var originals = new ArrayList<>(anchor.evidence());
        String fingerprint = work.fingerprint();
        if (originals.stream().noneMatch(original -> original.key().equals(fingerprint))) {
            originals.add(new Evidence(Channel.CHAOXING, work.course(), work.body(), work.observedAt(), work.address(), fingerprint, false));
        }
        refs.add(new AgendaSelection.Ref(anchor.id(), fingerprint));
        String identity = LocalSync.isRestoredIdentity(anchor.identity()) || official(anchor) ? anchor.identity() : "live:chaoxing:work:" + work.address();
        String link = CourseLinks.assignmentKey(anchor.link()) == null ? work.address() : anchor.link();
        boolean submitted = anchor.submitted() || work.submitted() && work.observedAt() > lastReopen;
        Long completed = anchor.completedAt();
        if (submitted && completed == null) completed = work.observedAt();
        return new Item(anchor.id(), anchor.kind(), anchor.title(), identity, anchor.due() == null ? work.due(zone) : anchor.due(),
                link, anchor.updated(), anchor.done() || submitted, anchor.attention(), false, anchor.amended(), anchor.remindedFor(),
                List.copyOf(originals), anchor.workDetail(), completed, submitted, anchor.general(), anchor.reminderOverride(), anchor.localDeadline());
    }

    private record Work(Item item, HomeworkMatch.Proof proof, Set<String> verifiedClasses) {}
}
