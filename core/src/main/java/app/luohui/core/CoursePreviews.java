package app.luohui.core;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import org.json.JSONObject;

public final class CoursePreviews {
    public static final int LIMIT = 3;
    private static final long RETRY = Duration.ofHours(3).toMillis();
    private static final Set<String> IDS = Set.of("courseid", "clazzid", "classid", "cpi",
            "workid", "answerid", "workanswerid", "workrelationid", "homeworkid");

    private CoursePreviews() {}

    public record Candidate(String reference, String url) {
        public JSONObject json() throws org.json.JSONException { return new JSONObject().put("reference", reference).put("url", url); }
    }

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

    public static final class Attempts {
        private final LinkedHashMap<String, Long> checked = new LinkedHashMap<>();

        public synchronized boolean reserve(Candidate candidate, long now) {
            String key = CourseLinks.assignmentKey(candidate.reference);
            Long previous = checked.get(key);
            if (previous != null && now >= previous && now - previous < RETRY) return false;
            checked.remove(key);
            checked.put(key, now);
            if (checked.size() > 256) checked.remove(checked.keySet().iterator().next());
            return true;
        }
    }
}
