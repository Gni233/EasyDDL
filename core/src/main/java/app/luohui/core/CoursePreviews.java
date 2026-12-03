package app.luohui.core;

import java.net.URI;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.json.JSONObject;

public final class CoursePreviews {
    public static final int LIMIT = 3;
    private static final long RETRY = Duration.ofHours(3).toMillis();
    private static final DateTimeFormatter ABSOLUTE_DEADLINE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    private static final Set<String> IDS = Set.of("courseid", "clazzid", "classid", "cpi",
            "workid", "answerid", "workanswerid", "workrelationid", "homeworkid");

    private CoursePreviews() {}

    public record Candidate(String reference, String url) {
        public JSONObject json() throws org.json.JSONException { return new JSONObject().put("reference", reference).put("url", url); }
    }

    public record Detail(WorkBrief work, Long deadline) {}

    public enum Priority { DEADLINE, DETAILS }

    public record Request(long id, Candidate candidate, Priority priority) {}

    public static Candidate candidate(String reference, String url) {
        var key = CourseLinks.assignmentKey(reference);
        if (key == null || !key.equals(CourseLinks.assignmentKey(url)) || !CourseLinks.studyPage(url)) return null;
        var uri = URI.create(url);
        if (uri.getRawFragment() != null || !uri.getPath().toLowerCase(Locale.ROOT)
                .matches(".*/(?:work|homework)/(?:detail|read|view)/?")) return null;
        for (String pair : uri.getRawQuery().split("&", -1)) {
            int equal = pair.indexOf('=');
            if (equal < 1 || !IDS.contains(pair.substring(0, equal).toLowerCase(Locale.ROOT))
                    || !pair.substring(equal + 1).matches("[a-zA-Z0-9_-]{1,100}")) return null;
        }
        return new Candidate(reference, url);
    }

    public static boolean available(WorkBrief details, String title) {
        return details != null && (!details.prompts().isBlank() || !details.attachments().isBlank()
                || !details.excerpt(WorkBrief.Section.OVERVIEW, title).isEmpty());
    }

    public static WorkBrief read(JSONObject result) {
        if (result == null) return null;
        var work = result.optJSONObject("work");
        if (work == null) return null;
        String overview = work.optString("overview", "").strip();
        String prompts = work.optString("prompts", "").strip();
        String attachments = work.optString("attachments", "").strip();
        if (overview.length() > 3000 || prompts.length() > 18_000 || attachments.length() > 3000) return null;
        return new WorkBrief(overview, prompts, attachments);
    }

    public static Detail read(JSONObject result, String expectedKey, ZoneId zone) {
        var work = read(result);
        if (work == null) return null;
        String reference = CourseLinks.assignmentKey(result.optString("reference"));
        if (CourseLinks.assignmentMatch(expectedKey, reference) != 2) return null;
        return new Detail(work, exactDeadline(result.optJSONObject("work"), expectedKey, zone));
    }

    public static Detail readDetail(JSONObject result, String expectedKey, ZoneId zone) {
        if (result == null) return null;
        var work = new WorkBrief(detailText(result, "overview", 3000), detailText(result, "prompts", 18_000),
                detailText(result, "attachments", 3000));
        return new Detail(work, exactDeadline(result, expectedKey, zone));
    }

    private static String detailText(JSONObject result, String field, int limit) {
        String text = result.optString(field).replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", " ").strip();
        return text.length() > limit ? text.substring(0, limit) : text;
    }

    private static Long exactDeadline(JSONObject result, String expectedKey, ZoneId zone) {
        String page = result.optString("deadlinePage");
        if (!CourseLinks.studyPage(page) || CourseLinks.assignmentMatch(expectedKey, CourseLinks.assignmentKey(page)) != 2) return null;
        String value = result.optString("deadline");
        if (value.length() != 16) return null;
        try {
            var time = LocalDateTime.parse(value, ABSOLUTE_DEADLINE);
            var offsets = zone.getRules().getValidOffsets(time);
            if (offsets.size() != 1) return null;
            long epoch = time.toInstant(offsets.get(0)).toEpochMilli();
            return epoch > 0 ? epoch : null;
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    public static final class Attempts {
        private record Attempt(long at, String course) {}

        private final LinkedHashMap<String, Attempt> checked = new LinkedHashMap<>();

        public synchronized boolean ready(String reference, long now) {
            String key = CourseLinks.assignmentKey(reference);
            return key != null && !coolingDown(checked.get(key), now);
        }

        private static boolean coolingDown(Attempt previous, long now) {
            return previous != null && now >= previous.at && now - previous.at < RETRY;
        }

        synchronized List<String> orderCourses(CourseLinks.Provider provider, Set<String> courses, long now) {
            var recent = new HashMap<String, Long>();
            for (var attempt : checked.values()) {
                if (attempt.course != null && attempt.at <= now) recent.merge(attempt.course, attempt.at, Math::max);
            }
            return courses.stream().sorted(Comparator.comparingLong((String course) -> recent.getOrDefault(courseKey(provider, course), 0L))
                    .thenComparing(Comparator.naturalOrder())).collect(Collectors.toList());
        }

        private static String courseKey(CourseLinks.Provider provider, String course) { return provider.name() + ':' + course; }

        private static String courseKey(String reference) {
            String target = CourseLinks.assignmentCourseTarget(reference);
            if (!CourseReview.exactClass(target)) return null;
            var provider = CourseLinks.Provider.UCAS.accepts(reference) ? CourseLinks.Provider.UCAS : CourseLinks.Provider.CHAOXING;
            return courseKey(provider, target);
        }

        public synchronized List<Request> select(List<Request> offered, int remaining, long now) {
            int limit = Math.min(remaining, LIMIT);
            if (limit <= 0 || offered.isEmpty()) return List.of();
            record Ready(Request request, String key, long lastAttempt) {}
            var ordered = new ArrayList<Ready>();
            for (var request : offered) {
                String key = CourseLinks.assignmentKey(request.candidate.reference);
                if (key == null) continue;
                var previous = checked.get(key);
                if (coolingDown(previous, now)) continue;
                ordered.add(new Ready(request, key, previous == null ? Long.MIN_VALUE : previous.at));
            }
            ordered.sort(Comparator.comparing((Ready ready) -> ready.request.priority).thenComparingLong(Ready::lastAttempt));
            var selected = new ArrayList<Request>(limit);
            var items = new HashSet<Long>();
            var keys = new HashSet<String>();
            for (var ready : ordered) {
                if (selected.size() >= limit) break;
                var request = ready.request;
                String key = ready.key;
                if (items.contains(request.id) || !keys.add(key)) continue;
                items.add(request.id);
                selected.add(request);
                checked.remove(key);
                checked.put(key, new Attempt(now, courseKey(request.candidate.reference)));
                if (checked.size() > 256) checked.remove(checked.keySet().iterator().next());
            }
            return List.copyOf(selected);
        }
    }
}
