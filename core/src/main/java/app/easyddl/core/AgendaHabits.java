package app.easyddl.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Local evidence of repeated, successful category queries. */
public final class AgendaHabits {
    public static final String SAVE = "设为默认查询";
    public static final String DISMISS = "暂不提示";
    private static final int NEED_DAYS = 3;
    private static final int WINDOW = 14;
    private static final int LIMIT = 12;
    private static final Pattern REPLY = Pattern.compile("^(?:那|换成|改查|只看|再看|接着|继续)|上次|刚才");
    private static final Pattern KEY = Pattern.compile("[a-f0-9]{64}");

    private AgendaHabits() {}

    public record Candidate(Intake.Kind kind, AgendaQuery query, String key) {
        public boolean suggestedBy(InstructionMemory memory, LocalDate today) {
            return memory.suggestsAgendaDefault(this, today);
        }

        public InstructionPlan preview(InstructionPlan.Snapshot snapshot, InstructionMemory localMemory, LocalDate today) {
            return suggestedBy(localMemory, today) ? AgendaDefaults.preview(snapshot, kind, query) : null;
        }
    }

    record Observation(Intake.Kind kind, String key, List<LocalDate> days, LocalDate quietUntil) {
        boolean matches(Candidate candidate) { return kind == candidate.kind && key.equals(candidate.key); }
        boolean quiet(LocalDate today) { return quietUntil != null && today.isBefore(quietUntil); }
        List<LocalDate> recentDays(LocalDate today) {
            var start = today.minusDays(WINDOW - 1);
            return days.stream().filter(day -> !day.isBefore(start) && !day.isAfter(today)).collect(java.util.stream.Collectors.toList());
        }
    }

    public static Candidate candidate(InstructionPlan plan) {
        String text = plan.requirement().strip();
        var query = plan.query();
        if (query == null || plan.hasRuleChanges() || plan.items() != null || !AgendaQuery.reads(text) || AgendaDefaults.bareKind(text) != null
                || AgendaQuery.referencesPrevious(text) || REPLY.matcher(text).find() || plan.before().memory().savedQuery(text) != null
                || SavedAgendaQuery.requested(text, plan.before().memory()) != null) return null;
        var filters = query.filtersInOrder();
        var kinds = filters.get(0).kinds();
        if (kinds.size() != 1) return null;
        var kind = kinds.iterator().next();
        if (!AgendaDefaults.matchesKind(query, kind) || filters.stream().anyMatch(filter -> filter.period() == AgendaQuery.Period.RANGE
                || filter.dateBy() == AgendaQuery.DateBy.ACTIVITY)
                || filters.stream().allMatch(AgendaHabits::unqualified)) return null;
        var parts = filters.stream().map(AgendaHabits::filterKey).distinct().sorted().collect(java.util.stream.Collectors.toList());
        return new Candidate(kind, query, CourseProgress.hash(kind.name() + "\n" + new JSONArray(parts)));
    }

    private static boolean unqualified(AgendaQuery filter) {
        return filter.sources().isEmpty() && filter.target() == null && filter.keywords().isEmpty()
                && filter.dateBy() == AgendaQuery.DateBy.DEADLINE && filter.period() == AgendaQuery.Period.ANY
                && filter.status() == AgendaQuery.Status.OPEN;
    }

    private static String filterKey(AgendaQuery filter) {
        return new JSONArray().put(new JSONArray(filter.target() == null ? filter.sources().stream().map(Enum::name).sorted()
                        .collect(java.util.stream.Collectors.toList()) : List.of()))
                .put(filter.target() == null ? "" : filter.target().platform().name() + ":" + filter.target().key())
                .put(new JSONArray(filter.keywords().stream().map(Intake::normalize).distinct().sorted().collect(java.util.stream.Collectors.toList())))
                .put(filter.status().name()).put(filter.period().name()).put(filter.dateBy().name()).toString();
    }

    static List<Observation> observe(List<Observation> observations, Candidate candidate, LocalDate today) {
        var previous = find(observations, candidate);
        if (previous != null && (previous.quiet(today) || previous.days.contains(today))) return observations;
        var days = new ArrayList<LocalDate>();
        if (previous != null) days.addAll(previous.recentDays(today));
        if (days.size() == NEED_DAYS) days.remove(0);
        days.add(today);
        var next = new Observation(candidate.kind, candidate.key, List.copyOf(days), null);
        return replace(observations, next);
    }

    static boolean suggests(List<Observation> observations, Candidate candidate, LocalDate today) {
        var previous = find(observations, candidate);
        return previous != null && !previous.quiet(today) && previous.recentDays(today).size() == NEED_DAYS;
    }

    static List<Observation> dismiss(List<Observation> observations, Candidate candidate, LocalDate today) {
        var previous = find(observations, candidate);
        if (previous == null || previous.quiet(today) || previous.recentDays(today).size() < NEED_DAYS) return observations;
        return replace(observations, new Observation(previous.kind, previous.key, List.of(), today.plusDays(WINDOW)));
    }

    private static Observation find(List<Observation> observations, Candidate candidate) {
        return observations.stream().filter(row -> row.matches(candidate)).findFirst().orElse(null);
    }

    private static List<Observation> replace(List<Observation> observations, Observation changed) {
        var next = new ArrayList<Observation>();
        next.add(changed);
        for (var row : observations) {
            if (next.size() == LIMIT) break;
            if (row.kind != changed.kind || !row.key.equals(changed.key)) next.add(row);
        }
        return List.copyOf(next);
    }

    static JSONArray encoded(List<Observation> observations) throws Exception {
        var saved = new JSONArray();
        for (var row : observations) {
            var value = new JSONObject().put("kind", row.kind.name()).put("key", row.key)
                    .put("days", new JSONArray(row.days.stream().map(LocalDate::toString).collect(java.util.stream.Collectors.toList())));
            if (row.quietUntil != null) value.put("quietUntil", row.quietUntil.toString());
            saved.put(value);
        }
        return saved;
    }

    static List<Observation> stored(JSONArray saved) {
        if (saved == null) return List.of();
        var observations = new ArrayList<Observation>();
        for (int index = 0; index < Math.min(saved.length(), LIMIT); index++) {
            try {
                var value = saved.getJSONObject(index);
                var kind = Intake.Kind.valueOf(value.getString("kind"));
                var key = value.getString("key");
                var dates = value.getJSONArray("days");
                var quietUntil = value.has("quietUntil") ? LocalDate.parse(value.getString("quietUntil")) : null;
                if (kind == Intake.Kind.OTHER || !KEY.matcher(key).matches() || dates.length() > NEED_DAYS
                        || (dates.length() == 0) != (quietUntil != null)) continue;
                var days = new java.util.TreeSet<LocalDate>();
                for (int i = 0; i < dates.length(); i++) days.add(LocalDate.parse(dates.getString(i)));
                if (days.size() != dates.length()) continue;
                if (observations.stream().noneMatch(row -> row.kind == kind && row.key.equals(key))) {
                    observations.add(new Observation(kind, key, List.copyOf(days), quietUntil));
                }
            } catch (Exception invalid) {
                // A damaged observation does not affect user-confirmed memories.
            }
        }
        return List.copyOf(observations);
    }
}
