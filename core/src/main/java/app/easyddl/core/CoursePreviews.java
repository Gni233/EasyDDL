package app.easyddl.core;

import java.net.URI;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
        return details != null && (!details.prompts().isBlank() || !details.files().isEmpty() || !details.images().isEmpty()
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
        return new WorkBrief(overview, prompts, WorkAttachments.fromPage(work, attachments));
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
                WorkAttachments.fromPage(result, detailText(result, "attachments", 3000)));
        return new Detail(work, exactDeadline(result, expectedKey, zone));
    }

    public static Detail readAssignmentContent(JSONObject raw, String reference, String page, ZoneId zone) {
        String key = CourseLinks.assignmentKey(reference);
        if (!assignmentContentPage(reference, page)) return null;
        return readDetail(raw, key, zone);
    }

    public static boolean assignmentContentPage(String reference, String page) {
        String key = CourseLinks.assignmentKey(reference);
        String observed = CourseLinks.assignmentKey(page);
        return CourseLinks.studyPage(page) && (CourseLinks.assignmentMatch(key, observed) == 2 || CourseLinks.issuedAnswerOf(key, observed));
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
        private static final int MAX_ATTEMPTS = 256;
        private static final long RECENT = Duration.ofDays(7).toMillis();
        private static final long RESERVATION = Duration.ofSeconds(30).toMillis();
        private static final String FILE = "course-preview-attempts.tsv";
        private static final HashMap<Path, Attempts> OPEN = new HashMap<>();

        private record Attempt(long at, String course) {}

        private final LinkedHashMap<String, Attempt> checked = new LinkedHashMap<>();
        private final LinkedHashMap<String, Attempt> reservations = new LinkedHashMap<>();
        private final Path file;
        private boolean loaded;

        public Attempts() { file = null; }

        Attempts(Path directory) { file = directory.resolve(FILE); }

        public static synchronized Attempts forDirectory(Path directory) {
            return OPEN.computeIfAbsent(directory.toAbsolutePath().normalize(), Attempts::new);
        }

        public synchronized boolean ready(String reference, long now) {
            refresh(now);
            String key = CourseLinks.assignmentFingerprint(reference);
            return key != null && eligible(key, now);
        }

        private boolean eligible(String key, long now) {
            var previous = checked.get(key);
            return !reservations.containsKey(key) && (previous == null || now < previous.at || now - previous.at >= RETRY);
        }

        synchronized List<String> orderCourses(CourseLinks.Provider provider, Set<String> courses, long now) {
            refresh(now);
            var recent = new HashMap<String, Long>();
            for (var attempt : checked.values()) {
                if (attempt.course != null && attempt.at <= now) recent.merge(attempt.course, attempt.at, Math::max);
            }
            return courses.stream().sorted(Comparator.comparingLong((String course) -> recent.getOrDefault(courseKey(provider, course), 0L))
                    .thenComparing(Comparator.naturalOrder())).collect(Collectors.toList());
        }

        private static String courseKey(CourseLinks.Provider provider, String course) {
            return CourseProgress.hash(provider.name() + ':' + course);
        }

        private static String courseKey(String reference) {
            String target = CourseLinks.assignmentCourseTarget(reference);
            if (!CourseReview.exactClass(target)) return null;
            var provider = CourseLinks.Provider.UCAS.accepts(reference) ? CourseLinks.Provider.UCAS : CourseLinks.Provider.CHAOXING;
            return courseKey(provider, target);
        }

        public synchronized List<Request> select(List<Request> offered, int remaining, long now) {
            refresh(now);
            int limit = Math.min(remaining, LIMIT);
            if (limit <= 0 || offered.isEmpty()) return List.of();
            record Ready(Request request, String key, long lastAttempt) {}
            var ordered = new ArrayList<Ready>();
            for (var request : offered) {
                String key = CourseLinks.assignmentFingerprint(request.candidate.reference);
                if (key == null || !eligible(key, now)) continue;
                var previous = checked.get(key);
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
                reservations.put(key, new Attempt(now, courseKey(request.candidate.reference)));
            }
            while (reservations.size() > MAX_ATTEMPTS) reservations.remove(reservations.keySet().iterator().next());
            return List.copyOf(selected);
        }

        public synchronized void dispatched(List<String> references, long now) {
            refresh(now);
            boolean changed = false;
            for (String reference : references) {
                String key = CourseLinks.assignmentFingerprint(reference);
                var reserved = reservations.remove(key);
                if (reserved == null) continue;
                checked.remove(key);
                checked.put(key, new Attempt(now, reserved.course));
                changed = true;
            }
            while (checked.size() > MAX_ATTEMPTS) checked.remove(checked.keySet().iterator().next());
            if (changed) save();
        }

        private void refresh(long now) {
            if (!loaded) {
                loaded = true;
                load(now);
            }
            reservations.values().removeIf(attempt -> now - attempt.at >= RESERVATION);
            if (checked.values().removeIf(attempt -> now - attempt.at >= RECENT)) save();
        }

        private void load(long now) {
            if (file == null) return;
            try {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 65_536) return;
                try (var input = Files.newBufferedReader(file)) {
                    for (String line; checked.size() < MAX_ATTEMPTS && (line = input.readLine()) != null;) {
                        var fields = line.split("\t", -1);
                        if (fields.length != 3 || !CourseProgress.validKey(fields[0]) || !fields[1].matches("[0-9]{1,17}")
                                || !fields[2].isEmpty() && !CourseProgress.validKey(fields[2])) continue;
                        long at = Long.parseLong(fields[1]);
                        if (at > 0 && at <= now) checked.put(fields[0], new Attempt(at, fields[2].isEmpty() ? null : fields[2]));
                    }
                }
            } catch (IOException unavailable) { }
        }

        private void save() {
            if (file == null) return;
            try {
                Path temporary = Files.createTempFile(file.getParent(), "course-preview-attempts-", ".tmp");
                try {
                    try (var output = Files.newBufferedWriter(temporary)) {
                        for (var row : checked.entrySet()) {
                            var attempt = row.getValue();
                            output.write(row.getKey() + "\t" + attempt.at + "\t" + (attempt.course == null ? "" : attempt.course));
                            output.newLine();
                        }
                    }
                    try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                    catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING); }
                } finally { Files.deleteIfExists(temporary); }
            } catch (IOException unavailable) { }
        }
    }
}
