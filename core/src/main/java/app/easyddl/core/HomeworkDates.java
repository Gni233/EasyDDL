package app.easyddl.core;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public final class HomeworkDates {
    private static final String CALENDAR = "(?:\\d{4}[ \\t]*[年./-][ \\t]*)?\\d{1,2}[ \\t]*[月./-][ \\t]*\\d{1,2}(?!\\d)[ \\t]*[日号]?";
    private static final String OPTIONAL_CLOCK = "(?:[ \\t]*(?:t[ \\t]*)?" + Intake.CLOCK_TEXT + ")?";
    private static final String STAMP = CALENDAR + OPTIONAL_CLOCK;
    private static final Pattern LIST = Pattern.compile("^\\s*截止时间\\s+(" + STAMP + ")\\s*$", Pattern.MULTILINE);
    private static final Pattern CUTOFF = Pattern.compile("(?:截止|截至|结束)(?:时间|日期)?\\s*(?:为|至|到)?\\s*:?\\s*(" + STAMP + ")");
    private static final Pattern WINDOW = Pattern.compile("(?:作答|提交|开放)(?:时间|日期)\\s*:?\\s*" + STAMP
            + "\\s*(?:至|到|[~～–—])\\s*(" + STAMP + ")");
    private static final Pattern COUNTDOWN = Pattern.compile("^\\s*剩余\\s*(?:时间\\s*[:：]?\\s*)?"
            + "(?:(\\d{1,3})\\s*(?:天|日)\\s*)?(?:(\\d{1,4})\\s*(?:个\\s*)?小时\\s*)?"
            + "(?:(\\d{1,4})\\s*分钟\\s*)?(?:(\\d{1,2})\\s*秒\\s*)?\\(抓取时\\)\\s*$");
    static final String DATE_EXPRESSION = CALENDAR + "|(?:[上下本这])?(?:周|星期)[一二三四五六日天]|今天|今晚|明天|明晚|后天";
    private static final String NOTICE_VALUE = "((?:" + DATE_EXPRESSION + ")" + OPTIONAL_CLOCK + ")";
    private static final Pattern TIMING_VALUE = Pattern.compile("^((?:" + DATE_EXPRESSION + ")(" + OPTIONAL_CLOCK + "))$");
    private static final String NOTICE_DATE = "\\s*(?:是|为|在|至|到)?\\s*:?\\s*" + NOTICE_VALUE;
    private static final Pattern NOTICE = Pattern.compile("(?:截止|截至|到期|最晚)(?:时间|日期)?" + NOTICE_DATE);
    private static final Pattern BEFORE_SUBMISSION = Pattern.compile(NOTICE_VALUE + "[ \\t]*(?:之前|以前|前)[ \\t]*(?:请|须|要)?[ \\t]*"
            + "(?:提交|上交|上传|补交|发送至|发送到|发送给|发至|发给|交作业|交(?=[。；，！？\\s]|$))");
    private static final Pattern TRAILING_CUTOFF = Pattern.compile(NOTICE_VALUE
            + "[ \\t]*(?:截止|到期)(?=[。；，！？,;\\s]|$)");
    private static final Pattern UNCLEAR = Pattern.compile("暂定|待定|可能|预计|是否|如果|示例|原定|原先|原来|此前|先前|之前(?:说|通知|发布|定|要求|公布)");
    private static final String CUTOFF_WORD = "(?:截止|截至|到期|提交时间|上交时间|补交时间)(?:时间|日期)?";
    private static final String REVISION_VERB = "(?:延期|延后|推迟|延长|顺延|改期|改|调整|变更|提前|修改)";
    private static final String PREVIOUS_CUTOFF = "(?:\\s*(?:由|从|原定为?|原为)\\s*(?:" + DATE_EXPRESSION + ")" + OPTIONAL_CLOCK + "\\s*[,，]?)?";
    private static final String REVISION_PREFIX = "(?:(?:延期|延后|推迟|延长|顺延|改期|延)[ \\t]*(?:至|到|为|成)|"
            + CUTOFF_WORD + PREVIOUS_CUTOFF + "\\s*(?:现已|现在|现|已|将)?\\s*" + REVISION_VERB
            + "[ \\t]*(?:至|到|为|成)|(?:新的?|更新后的)截止(?:时间|日期)?(?:为|是)?)";
    private static final Pattern REVISION = Pattern.compile(REVISION_PREFIX + "\\s*:?\\s*" + NOTICE_VALUE);
    private static final Pattern REVISION_CUE = Pattern.compile(REVISION_PREFIX + "|延期|延后|推迟|改期|顺延|延长");
    private static final Pattern TENTATIVE_REVISION = Pattern.compile("[?？]|请问|是否|能否|可否|能不能|会不会|或许|可能|预计|暂定|待定|如果|"
            + "假如|建议|申请|希望|据说|听说|示例|或者|二选一|或(?=\\s*(?:" + DATE_EXPRESSION + "))"
            + "|(?:不|未|没有|并非)(?:再|会)?(?:延期|延后|延长|改期|推迟|调整)|以.*为准.*另行");
    private static final long MAX_COUNTDOWN = Duration.ofDays(125).toMillis();

    private HomeworkDates() {}

    public record Evidence(String body, long observedAt, ItemRules.Source source, String group, String key) {
        public Evidence(String body, long observedAt, ItemRules.Source source, String group) { this(body, observedAt, source, group, null); }
        public Evidence(String body, long observedAt, ItemRules.Source source) { this(body, observedAt, source, ""); }
    }
    /** The platform supplies a separately verified application key for each local original. */
    public record ApplicationEvidence(String applicationKey, Evidence original) {}
    private record MarkerField(ItemRules.Source source, Pattern syntax) {}

    public record RevisionDecision(Date date, boolean revised, boolean conflict, long changedAt, ItemRules.Source source, String evidenceKey) {
        public Long exactTime() { return date == null ? null : date.exactTime(); }
    }

    private record CourseReading(Date date, Evidence original) {}
    private record CourseBatch(long at, Date date, Evidence original, boolean conflict) {}

    /** Latest observation for display, and the last genuine transition for amendment precedence. */
    private record Formal(CourseBatch transition, CourseBatch latest, boolean conflict, boolean hadConflict) {
        Date date() { return transition.date(); }
        long transitioned() { return transition.at(); }
        long observedAt() { return latest.at(); }
        Evidence original() { return transition.original(); }
    }
    private record Notice(Date date, boolean unresolved) {}

    public record Date(LocalDate day, Long time, boolean approximate) {
        public Long exactTime() { return approximate ? null : time; }
        public Timeline.Point point(ZoneId zone) {
            return time == null ? new Timeline.Point(day, true, "", approximate) : new Timeline.Point(day, true,
                    Timeline.point(time, time, zone).time(), approximate);
        }

        public long order(ZoneId zone) {
            return time == null ? day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1 : time;
        }
    }

    public static Long exactTime(Long stored, Date recovered) {
        return stored != null || recovered == null ? stored : recovered.exactTime();
    }

    public static boolean revisionCue(String plain) { return REVISION_CUE.matcher(plain).find(); }

    public static Date revision(String body, long at, ZoneId zone) {
        String plain = Intake.normalize(Intake.withoutLinks(body));
        if (!revisionCue(plain) || TENTATIVE_REVISION.matcher(plain).find() || HomeworkPatterns.question(plain)
                || HomeworkMatch.signatures(plain).size() > 1 || Intake.assignmentLinks(body).size() > 1) return null;
        return read(REVISION, plain, at, zone);
    }

    /** Explicit chat deadlines, including date-only values, without choosing between competing dates. */
    public static Date noticeDeadline(String body, long at, ZoneId zone) {
        String plain = Intake.normalize(Intake.withoutLinks(body));
        if (HomeworkPatterns.question(body) || UNCLEAR.matcher(plain).find()
                || revisionCue(plain) || HomeworkNoticeParts.isCombinedNotice(body)) return null;
        return read(List.of(CUTOFF, NOTICE, BEFORE_SUBMISSION, TRAILING_CUTOFF), plain, at, zone);
    }

    public static RevisionDecision revisionDecision(Collection<Evidence> evidence, ZoneId zone) {
        return revisionDecision(evidence, zone, formal(evidence, zone));
    }

    private static RevisionDecision revisionDecision(Collection<Evidence> evidence, ZoneId zone, Formal course) {
        var originals = new HashMap<String, Evidence>();
        boolean established = false;
        for (var source : evidence) {
            if (source.source() == ItemRules.Source.CHAOXING) {
                established = true;
                continue;
            }
            if (combinedChat(source)) continue;
            var text = Intake.normalize(Intake.withoutLinks(source.body()));
            if (revisionCue(text)) {
                originals.merge(text, source, (left, right) -> left.observedAt() <= right.observedAt() ? left : right);
            } else if (!HomeworkPatterns.question(text)) established = true;
        }
        if (!established || originals.isEmpty()) return formalConflictDecision(course);
        long latest = Long.MIN_VALUE;
        Date target = null;
        Evidence publisher = null;
        boolean conflict = false;
        for (var source : originals.values()) {
            if (source.observedAt() < latest) continue;
            var next = revision(source.body(), source.observedAt(), zone);
            if (next == null) continue;
            if (source.observedAt() > latest) {
                latest = source.observedAt();
                target = next;
                publisher = source;
                conflict = false;
            } else if (!compatible(target, next)) conflict = true;
            else if (target.time() == null && next.time() != null || Objects.equals(target, next) && source.source().compareTo(publisher.source()) < 0) {
                target = next;
                publisher = source;
            }
        }
        if (target == null) return formalConflictDecision(course);
        if (course != null && !course.conflict() && (conflict || course.transitioned() >= latest)) {
            return new RevisionDecision(course.date(), false, false, course.transitioned(), ItemRules.Source.CHAOXING, course.original().key());
        }
        return conflict || course != null && course.conflict() && course.observedAt() >= latest
                ? new RevisionDecision(null, false, true, 0, publisher.source(), null)
                : new RevisionDecision(target, true, false, latest, publisher.source(), publisher.key());
    }

    public static boolean reobservedCourseChange(Collection<Evidence> previous, String body, long at, ZoneId zone) {
        var date = listDate(body, at, zone);
        if (date == null) return false;
        var last = formal(previous, zone);
        return last != null && at > last.observedAt() && (last.conflict()
                ? resolvesFormalConflict(last, date) : newFormalValue(last.date(), date));
    }

    /** A formal conflict must also reach intake when no chat amendment is present.
     * A later unambiguous course value clears the attention set by that conflict. */
    private static RevisionDecision formalConflictDecision(Formal course) {
        if (course == null) return null;
        if (course.conflict()) return new RevisionDecision(null, false, true, 0, ItemRules.Source.CHAOXING, null);
        if (!course.hadConflict()) return null;
        return new RevisionDecision(course.date(), false, false, course.transitioned(), ItemRules.Source.CHAOXING, course.original().key());
    }

    private static boolean resolvesFormalConflict(Formal previous, Date next) {
        // Repeating only the shared calendar day cannot settle competing exact clocks.
        // A new day or an explicitly stated clock is fresh disambiguating evidence.
        return next.time() != null || previous.date() == null || !previous.date().day().equals(next.day());
    }

    private static Formal formal(Collection<Evidence> evidence, ZoneId zone) {
        var batches = new java.util.TreeMap<Long, List<CourseReading>>();
        for (var source : evidence) {
            if (source.source() != ItemRules.Source.CHAOXING) continue;
            var date = listDate(source.body(), source.observedAt(), zone);
            if (date != null) batches.computeIfAbsent(source.observedAt(), ignored -> new ArrayList<>())
                    .add(new CourseReading(date, source));
        }
        Formal current = null;
        for (var entry : batches.entrySet()) {
            var next = courseBatch(entry.getKey(), entry.getValue());
            if (current == null || next.conflict()) {
                current = new Formal(next, next, next.conflict(), next.conflict());
            } else if (current.conflict()) {
                current = resolvesFormalConflict(current, next.date())
                        ? new Formal(next, next, false, true)
                        : new Formal(current.transition(), next, true, true);
            } else if (newFormalValue(current.date(), next.date())) {
                current = new Formal(next, next, false, current.hadConflict());
            } else {
                // A replay of an older value (or a less precise date on the same day) is
                // a new observation, not a new deadline change that supersedes a chat amendment.
                current = new Formal(current.transition(), next, false, current.hadConflict());
            }
        }
        return current;
    }

    private static CourseBatch courseBatch(long at, List<CourseReading> readings) {
        // Stable evidence attribution even when stores return the same batch in another order.
        readings.sort(Comparator.comparing(CourseReading::original,
                Comparator.comparing(Evidence::key, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Evidence::body).thenComparing(Evidence::group, Comparator.nullsLast(Comparator.naturalOrder()))));
        var selected = readings.get(0);
        LocalDate sharedDay = selected.date().day();
        boolean conflict = false;
        for (var row : readings) {
            if (!Objects.equals(sharedDay, row.date().day())) sharedDay = null;
            if (!compatible(selected.date(), row.date())) conflict = true;
            else if (selected.date().time() == null && row.date().time() != null) selected = row;
        }
        // Keep only the common calendar day internally; never return a disputed exact clock.
        Date date = conflict ? sharedDay == null ? null : new Date(sharedDay, null, false) : selected.date();
        return new CourseBatch(at, date, selected.original(), conflict);
    }

    private static boolean newFormalValue(Date previous, Date next) {
        return !compatible(previous, next) || previous.time() == null && next.time() != null;
    }

    static boolean compatible(Date left, Date right) {
        return left.day().equals(right.day()) && (left.time() == null || right.time() == null || Objects.equals(left.time(), right.time()));
    }

    static Long learningReference(Collection<Evidence> originals, Long detailDeadline, ZoneId zone) {
        var current = formal(originals, zone);
        if (current != null && current.conflict()) return null;
        var reference = current == null ? null : current.date();
        if (detailDeadline != null) reference = fromTime(detailDeadline, false, zone);
        if (reference == null || reference.exactTime() == null || reference.exactTime() <= 0) return null;
        boolean hasLocalCourse = false;
        for (var original : originals) {
            if (original.source() != ItemRules.Source.CHAOXING || original.observedAt() <= 0) continue;
            hasLocalCourse = true;
            var date = listDate(original.body(), original.observedAt(), zone);
            if (date != null && !compatible(date, reference)) return null;
        }
        if (!hasLocalCourse) return null;
        if (detailDeadline != null) {
            var revision = revisionDecision(originals, zone);
            if (revision != null && (revision.conflict() || !compatible(revision.date(), reference))) return null;
        }
        return reference.exactTime();
    }

    public static Date resolve(Collection<Evidence> evidence, String overview, long updated, ZoneId zone,
                               Collection<ItemRules.DeadlineMarker> markers) {
        return resolve(evidence, overview, updated, zone, markers, Set.of());
    }

    public static Date resolve(Collection<Evidence> evidence, String overview, long updated, ZoneId zone,
                               Collection<ItemRules.DeadlineMarker> markers, Set<HomeworkTiming.Rule> learned) {
        return explain(evidence, overview, updated, zone, markers, learned).date();
    }

    public static DeadlineBasis explain(Collection<Evidence> evidence, String overview, long updated, ZoneId zone,
                                        Collection<ItemRules.DeadlineMarker> markers, Set<HomeworkTiming.Rule> learned) {
        return explain(evidence, overview, null, updated, zone, markers, learned);
    }

    public static DeadlineBasis explain(Collection<Evidence> evidence, String overview, Long detailDeadline, long updated, ZoneId zone,
                                        Collection<ItemRules.DeadlineMarker> markers, Set<HomeworkTiming.Rule> learned) {
        var course = formal(evidence, zone);
        var revision = revisionDecision(evidence, zone, course);
        if (revision != null) return revision.conflict() ? DeadlineBasis.conflict()
                : new DeadlineBasis(revision.date(), List.of(new DeadlineBasis.Proof(
                        revision.revised() ? DeadlineBasis.Kind.REVISION : DeadlineBasis.Kind.COURSE_LIST, revision.source(), revision.evidenceKey())));
        Date fromDetail = detailDeadline == null ? labeled(overview, updated, zone)
                : compatibleCourseDetail(evidence, detailDeadline, zone);
        DeadlineBasis platform = course == null || course.conflict() ? null
                : DeadlineBasis.observed(course.latest().date(), DeadlineBasis.Kind.COURSE_LIST, course.latest().original());
        DeadlineBasis relative = null;
        long lastRelative = Long.MIN_VALUE;
        DeadlineBasis notice = null;
        boolean conflict = false;
        var learnedSources = new ArrayList<Evidence>();
        boolean unresolvedNotice = false;
        for (var source : evidence) {
            if (source.source == ItemRules.Source.CHAOXING) {
                String text = Intake.normalize(source.body());
                int start = text.indexOf('\n');
                if (start < 0) continue;
                Date clock = countdown(text, source.observedAt(), zone);
                if (clock != null && source.observedAt() >= lastRelative) {
                    relative = DeadlineBasis.observed(clock, DeadlineBasis.Kind.COUNTDOWN, source);
                    lastRelative = source.observedAt();
                }
            } else if (!combinedChat(source) && !HomeworkPatterns.question(source.body()) && !UNCLEAR.matcher(source.body()).find()
                    && !revisionCue(Intake.normalize(Intake.withoutLinks(source.body())))) {
                var reading = noticeDate(source, zone, markers, !learned.isEmpty());
                var date = reading.date();
                if (date != null) {
                    if (notice == null || notice.date().time == null && compatible(notice.date(), date)) {
                        notice = DeadlineBasis.observed(date, DeadlineBasis.Kind.NOTICE, source);
                    } else if (!compatible(notice.date(), date)) conflict = true;
                }
                if (reading.unresolved()) unresolvedNotice = true;
                if (!learned.isEmpty() && !source.group().isEmpty()) learnedSources.add(source);
            }
        }
        var learnedNotice = HomeworkTiming.homeworkDeadline(learnedSources, zone, learned);
        if (!conflict && !unresolvedNotice && learnedNotice.date() != null
                && (notice == null || notice.date().time() == null && compatible(notice.date(), learnedNotice.date()))) notice = learnedNotice;
        if (fromDetail != null && (platform == null || fromDetail.time != null
                && (detailDeadline == null || platform.date().time == null))) {
            platform = new DeadlineBasis(fromDetail, List.of(new DeadlineBasis.Proof(DeadlineBasis.Kind.COURSE_DETAIL,
                    ItemRules.Source.CHAOXING, null)));
        }
        if (platform != null && platform.date().time != null) return platform;
        var dateBasis = platform == null ? relative : platform;
        if (dateBasis != null) {
            if (!conflict && notice != null && notice.date().time != null && dateBasis.date().day.equals(notice.date().day)) {
                return new DeadlineBasis(notice.date(), List.of(dateBasis.proofs().get(0), notice.proofs().get(0)));
            }
            if (relative != null && dateBasis.date().day.equals(relative.date().day)) {
                return platform == null ? relative : new DeadlineBasis(relative.date(), List.of(platform.proofs().get(0), relative.proofs().get(0)));
            }
            return dateBasis;
        }
        if (conflict) return DeadlineBasis.conflict();
        if (notice != null) return notice;
        return learnedNotice.date() == null ? learnedNotice : DeadlineBasis.empty();
    }

    private static boolean combinedChat(Evidence original) {
        return (original.source() == ItemRules.Source.QQ || original.source() == ItemRules.Source.WECHAT)
                && HomeworkNoticeParts.isCombinedNotice(original.body());
    }

    private static Notice noticeDate(Evidence source, ZoneId zone, Collection<ItemRules.DeadlineMarker> markers, boolean checkUnresolved) {
        String body = Intake.normalize(source.body);
        var formats = new ArrayList<>(List.of(NOTICE, BEFORE_SUBMISSION, TRAILING_CUTOFF));
        for (var marker : markers) if (marker.source() == null || marker.source() == source.source) {
            formats.add(Pattern.compile(Pattern.quote(Intake.normalize(marker.text())) + NOTICE_DATE));
        }
        var date = read(formats, body, source.observedAt, zone);
        return new Notice(date, checkUnresolved && date == null && formats.stream().anyMatch(format -> format.matcher(body).find()));
    }

    static Date timingValue(String value, long at, ZoneId zone) {
        var match = TIMING_VALUE.matcher(value);
        if (!match.matches()) return null;
        String text = match.group(1).replace('t', ' ');
        var day = Intake.deadlineDay(text, at, zone);
        if (day == null) return null;
        if (match.group(2).isBlank()) return new Date(day, null, false);
        var time = Intake.deadline(text, at, zone);
        return time == null ? null : fromTime(time, false, zone);
    }

    public static Date markedDate(Collection<Evidence> originals, ZoneId zone, Collection<ItemRules.DeadlineMarker> markers) {
        return explainMarked(originals, zone, markers).date();
    }

    public static DeadlineBasis explainMarked(Collection<Evidence> originals, ZoneId zone, Collection<ItemRules.DeadlineMarker> markers) {
        if (markers.isEmpty()) return DeadlineBasis.empty();
        var fields = new ArrayList<MarkerField>();
        for (var marker : markers) {
            String label = Intake.normalize(marker.text()).replaceFirst("\\s*:$", "");
            if (label.isEmpty()) continue;
            fields.add(new MarkerField(marker.source(), Pattern.compile("^(?:[-*•·]\\s*)?" + Pattern.quote(label)
                    + "\\s*(?:[:=]|为|是|至|到)?\\s*(.+?)(?:以前|之前|前)?$")));
        }
        DeadlineBasis result = null;
        for (var original : originals) {
            var body = Intake.normalize(Intake.withoutLinks(original.body()));
            if (GeneralItems.question(body) || HomeworkPatterns.question(body)) continue;
            for (String clause : body.split("[。;；,，\\r\\n]+")) for (var field : fields) {
                if (field.source() != null && field.source() != original.source()) continue;
                var match = field.syntax().matcher(clause.strip());
                if (!match.matches()) continue;
                var date = timingValue(match.group(1).strip(), original.observedAt(), zone);
                if (date == null) continue;
                if (result != null && !compatible(result.date(), date)) return DeadlineBasis.conflict();
                if (result == null || result.date().time() == null) result = DeadlineBasis.observed(date, DeadlineBasis.Kind.RULE, original);
            }
        }
        return result == null ? DeadlineBasis.empty() : result;
    }

    public static DeadlineBasis explainApplicationMarked(Collection<ApplicationEvidence> originals, ZoneId zone, ItemRules rules, Intake.Kind kind) {
        if (kind != Intake.Kind.OTHER || !rules.hasApplicationDeadlineMarkers()) return DeadlineBasis.empty();
        DeadlineBasis result = DeadlineBasis.empty();
        Evidence selected = null;
        for (var receipt : originals) {
            var original = receipt.original();
            if (original == null || original.source() != ItemRules.Source.APP || original.observedAt() <= 0) continue;
            var markers = rules.applicationDeadlineMarkers(kind, receipt.applicationKey(), original.body());
            var match = explainMarked(List.of(original), zone, markers);
            if (match.proofs().isEmpty()) continue;
            if (match.date() == null) return DeadlineBasis.conflict(original, original);
            if (result.date() != null && !compatible(result.date(), match.date())) return DeadlineBasis.conflict(selected, original);
            if (result.date() == null || result.date().time() == null) {
                result = match;
                selected = original;
            }
        }
        return result;
    }

    public static Long detailTime(String overview, long observedAt, ZoneId zone) {
        var date = labeled(overview, observedAt, zone);
        return date == null ? null : date.time;
    }

    public static Long courseDetailTime(Collection<Evidence> evidence, Long detailDeadline, ZoneId zone) {
        if (detailDeadline == null || revisionDecision(evidence, zone) != null) return null;
        return compatibleCourseDetail(evidence, detailDeadline, zone) == null ? null : detailDeadline;
    }

    private static Date compatibleCourseDetail(Collection<Evidence> evidence, long detailDeadline, ZoneId zone) {
        if (detailDeadline <= 0) return null;
        var detail = fromTime(detailDeadline, false, zone);
        var course = formal(evidence, zone);
        return course == null || !course.conflict() && compatible(course.date(), detail) ? detail : null;
    }

    public static Long listTime(String body, long observedAt, ZoneId zone) {
        var date = listDate(body, observedAt, zone);
        return date == null ? null : date.time;
    }

    private static Date listDate(String body, long observedAt, ZoneId zone) {
        String text = Intake.normalize(body);
        int firstLine = text.indexOf('\n');
        return firstLine < 0 ? null : read(LIST, text.substring(firstLine), observedAt, zone);
    }

    public static String deduplicationText(String body) {
        int tail = body.lastIndexOf('\n');
        return tail >= 0 && COUNTDOWN.matcher(Intake.normalize(body.substring(tail + 1))).matches()
                ? body.substring(0, tail) + "\n倒计时" : body;
    }

    public static boolean newerCountdown(String previous, long previousAt, String incoming, long incomingAt, ZoneId zone) {
        if (incomingAt <= previousAt) return false;
        Date next = countdown(Intake.normalize(incoming), incomingAt, zone);
        if (next == null) return false;
        Date old = countdown(Intake.normalize(previous), previousAt, zone);
        if (old == null) return true;
        if (old.time == null || next.time == null) return !old.day.equals(next.day) || old.time == null && next.time != null;
        return Math.abs(next.time - old.time) > 2 * 60_000L;
    }

    private static Date labeled(String overview, long at, ZoneId zone) {
        if (overview == null || overview.isBlank()) return null;
        String text = Intake.normalize(overview);
        Date date = read(CUTOFF, text, at, zone);
        return date == null ? read(WINDOW, text, at, zone) : date;
    }

    private static Date read(Pattern format, String text, long at, ZoneId zone) {
        return read(List.of(format), text, at, zone);
    }

    private static Date read(Collection<Pattern> formats, String text, long at, ZoneId zone) {
        Date result = null;
        for (var format : formats) {
            var match = format.matcher(text);
            while (match.find()) {
                String value = match.group(1).replace('t', ' ');
                var day = Intake.deadlineDay(value, at, zone);
                if (day == null) continue;
                var time = Intake.deadline(value, at, zone);
                var date = time == null ? new Date(day, null, false) : fromTime(time, false, zone);
                if (result != null && (!result.day.equals(date.day) || result.time != null && date.time != null && !result.time.equals(date.time))) return null;
                if (result == null || result.time == null) result = date;
            }
        }
        return result;
    }

    public static boolean hasCountdown(String value) {
        return COUNTDOWN.matcher(Intake.normalize(value) + "(抓取时)").matches();
    }

    public static long observedAt(long capture, long received) {
        return capture > 0 && capture <= received && received - capture <= 5 * 60_000L ? capture : received;
    }

    private static Date countdown(String text, long observedAt, ZoneId zone) {
        int last = text.lastIndexOf('\n');
        if (last < 0) return null;
        var match = COUNTDOWN.matcher(text.substring(last + 1));
        if (!match.matches()) return null;
        long millis = Duration.ofDays(unit(match.group(1))).plusHours(unit(match.group(2)))
                .plusMinutes(unit(match.group(3))).plusSeconds(unit(match.group(4))).toMillis();
        if (millis <= 0 || millis > MAX_COUNTDOWN) return null;
        if (match.group(1) != null && match.group(2) == null || match.group(2) != null && match.group(3) == null) {
            return new Date(Instant.ofEpochMilli(observedAt + millis).atZone(zone).toLocalDate(), null, true);
        }
        long estimate = observedAt + millis;
        return fromTime(estimate - Math.floorMod(estimate, 60_000), true, zone);
    }

    private static int unit(String value) { return value == null ? 0 : Integer.parseInt(value); }

    public static Date fromTime(long time, boolean approximate, ZoneId zone) {
        return new Date(Instant.ofEpochMilli(time).atZone(zone).toLocalDate(), time, approximate);
    }
}
