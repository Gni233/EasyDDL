package app.luohui.core;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.regex.Pattern;

/** Converts the data owned by sync without using the source fields to reconstruct local evidence. */
public final class SyncFields {
    private static final Pattern DOCUMENT = Pattern.compile("(?i).+\\.(?:pdf|docx?|pptx?|xlsx?|od[stp]|zip|rar|7z|epub|txt|md|csv)");
    private static final Pattern FULL_DATE = Pattern.compile("(?<![0-9])[0-9]{4}[-./年][0-9]{1,2}[-./月][0-9]{1,2}(?![0-9])");
    private static final String OFFICIAL_REGISTRATION = "EVENT\narticle\n";

    public record Applied(Long due, DeadlineEdit.Saved correction, GeneralItems.State general, boolean done,
                          Long completedAt, boolean submitted) {}
    public record ActionOriginal(String body, String link, long observedAt, String publicOrigin, boolean inspectedArticle) {
        public ActionOriginal(String body, String link, long observedAt, String publicOrigin) { this(body, link, observedAt, publicOrigin, false); }
        public ActionOriginal(String body, String link, long observedAt) { this(body, link, observedAt, "", false); }
    }

    private SyncFields() {}

    public static boolean actionKind(Intake.Kind kind) {
        return kind == Intake.Kind.EVENT || kind == Intake.Kind.REFERENCE || kind == Intake.Kind.SCHEDULE;
    }

    public static String actionKey(Intake.Kind kind, String body, String link, long observedAt, ZoneId zone) {
        return actionKey(kind, body, link, observedAt, zone, "");
    }

    public static String actionKey(Intake.Kind kind, String body, String link, long observedAt, ZoneId zone, String publicOrigin) {
        return actionKey(kind, body, link, observedAt, zone, publicOrigin, false);
    }

    public static String actionKey(Intake.Kind kind, String body, String link, long observedAt, ZoneId zone, String publicOrigin,
                                   boolean inspectedArticle) {
        if (!actionKind(kind) || observedAt <= 0 || body.length() > 12_000) return null;
        String address = GeneralItems.linkKey(link);
        if (address == null) return null;
        var page = URI.create(address);
        boolean official = !publicOrigin.isEmpty() && publicOrigin.equals(GeneralItems.origin(address))
                && page.getRawFragment() == null && page.getRawQuery() == null;
        if (kind == Intake.Kind.EVENT) {
            var occurrence = SignupMatch.linked(body, link, observedAt, zone);
            if (occurrence != null) return kind.name() + "\n" + address + "\n" + occurrence.title() + "\n" + occurrence.deadline();
            if (!official || !inspectedArticle) return null;
            String[] original = body.split("\\R", 3);
            if (original.length < 3 || !address.equals(GeneralItems.linkKey(original[1]))) return null;
            String title = SignupMatch.reviewTitle(original[0]);
            return title == null ? null : OFFICIAL_REGISTRATION + address + "\n" + title;
        }
        if (kind == Intake.Kind.SCHEDULE) {
            if (!official) return null;
            var timing = FeedReader.withoutLinks(body);
            String title = ScheduleMatch.headline(body, Intake.itemTitle(timing));
            var key = ScheduleMatch.key(title, address, ScheduleMatch.announcedStart(title, timing, observedAt, zone, FULL_DATE));
            return key == null ? null : kind.name() + "\n" + key.address() + "\n" + key.title() + "\n" + key.begins();
        }
        if (!official && !DOCUMENT.matcher(page.getRawPath()).matches()) return null;
        String title = Intake.normalize(Intake.itemTitle(body));
        if (title.endsWith("…") || title.codePoints().filter(Character::isLetterOrDigit).count() < 5 || title.equals("分享的链接")) return null;
        return kind.name() + "\n" + address + "\n" + title;
    }

    static boolean officialRegistrationKey(String key) { return key.startsWith(OFFICIAL_REGISTRATION); }

    public static String confirmedAction(Intake.Kind kind, String link, Iterable<ActionOriginal> originals, ZoneId zone) {
        String address = GeneralItems.linkKey(link);
        if (!actionKind(kind) || address == null) return null;
        String match = null;
        for (var original : originals) {
            if (kind != Intake.Kind.EVENT && !address.equals(GeneralItems.linkKey(original.link()))) continue;
            var key = actionKey(kind, original.body(), link, original.observedAt(), zone, original.publicOrigin(), original.inspectedArticle());
            if (key == null) continue;
            if (match != null && !match.equals(key)) return null;
            match = key;
        }
        return match;
    }

    public static LocalSync.NativeItem project(Intake.Kind kind, String title, long received,
                                                HomeworkDates.Date sourceDate, HomeworkDates.Date correction,
                                                GeneralItems.State state, boolean done, Long completed, boolean submitted,
                                                Integer reminder, String link, Map<ItemRules.Source, Long> receipts, String actionKey) {
        var date = correction == null ? sourceDate : correction;
        var day = date == null ? state.allDay() : date.exactTime() == null && !date.approximate() ? date.day() : null;
        Long time = date == null ? null : date.exactTime();
        if (date != null && date.approximate()) {
            time = date.time();
            day = time == null ? date.day() : null;
        }
        var deadline = new SyncState.Deadline(time, day, time != null && date.approximate(), correction != null);
        var status = switch (state.status()) {
            case CANCELLED -> SyncState.Status.CANCELLED;
            case SOURCE_MISSING -> SyncState.Status.SOURCE_MISSING;
            default -> submitted ? SyncState.Status.SUBMITTED : done ? SyncState.Status.DONE : SyncState.Status.OPEN;
        };
        var titleForSync = title.isBlank() ? "未命名事项" : title.substring(0, Math.min(500, title.length()));
        var value = new SyncState.Item(new SyncState.Summary(kind, titleForSync, Math.max(1, received)), deadline,
                new SyncState.Completion(status, status == SyncState.Status.OPEN || completed == null || completed <= 0 ? null : completed),
                reminder, receipts);
        return new LocalSync.NativeItem(value, kind == Intake.Kind.HOMEWORK ? CourseLinks.assignmentKey(link) : null, actionKey);
    }

    public static Applied apply(LocalSync.Change change, Long due, DeadlineEdit.Saved correction, GeneralItems.State general,
                                boolean hasEvidence, boolean done, Long completed, boolean submitted, ZoneId zone, long now) {
        var day = general.deadlineDay();
        var calendar = general.calendar();
        var status = general.status();
        var deadline = change.incoming().deadline();
        if (change.deadlineChanged()) {
            if (deadline.corrected()) {
                var localDay = deadline.day() == null ? Instant.ofEpochMilli(deadline.time()).atZone(zone).toLocalDate() : deadline.day();
                correction = new DeadlineEdit.Saved(new DeadlineEdit(localDay, deadline.time()), now);
            } else {
                correction = null;
            }
        }
        // A synchronized correction carries no update to the underlying source date.
        if (!hasEvidence && !deadline.corrected() && (change.deadlineChanged() || change.summaryChanged())) {
            due = deadline.approximate() ? null : deadline.time();
            day = deadline.approximate() ? Instant.ofEpochMilli(deadline.time()).atZone(zone).toLocalDate() : deadline.day();
            if (change.incoming().summary().kind() == Intake.Kind.SCHEDULE && day != null) {
                calendar = new GeneralItems.CalendarSlot(day, 0);
                day = null;
            } else {
                calendar = null;
            }
        }
        if (change.completionChanged()) {
            var completion = change.incoming().completion();
            status = switch (completion.status()) {
                case CANCELLED -> GeneralItems.Status.CANCELLED;
                case SOURCE_MISSING -> GeneralItems.Status.SOURCE_MISSING;
                default -> status.sourceClosed() ? GeneralItems.Status.OPEN : status;
            };
            done = completion.status() != SyncState.Status.OPEN;
            completed = done ? completion.time() : null;
            submitted = completion.status() == SyncState.Status.SUBMITTED && change.incoming().summary().kind() == Intake.Kind.HOMEWORK;
        }
        var next = new GeneralItems.State(general.reference(), general.publisher(), general.decidedAt(), status,
                general.articleDecision(), calendar, day);
        return new Applied(due, correction, next, done, completed, submitted);
    }
}
