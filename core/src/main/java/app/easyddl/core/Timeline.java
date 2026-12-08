package app.easyddl.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

public final class Timeline {
    /** A date is known but the clock was never stated. */
    public static final String TIME_PENDING = "时刻待确认";
    /** No usable date at all. */
    public static final String WAITING_FOR_DATE = "时间待确认";
    public static final String CONFLICTING_DEADLINE = "截止时间待核对";
    public static final String APP_DEADLINE_CONFLICT = "原文给出的截止时间不一致。可展开原文核对。";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M月d日");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final Pattern EVENT_NOTICE_TITLE = Pattern.compile("^.{0,40}?关于(?:举办|举行|承办|召开|开展)(.{2,80}?)(?:的通知|的公告)$");

    private Timeline() {}

    public record Point(LocalDate day, boolean deadline, String time, boolean approximate, boolean pendingDeadline) {
        public Point(LocalDate day, boolean deadline, String time) { this(day, deadline, time, false); }
        public Point(LocalDate day, boolean deadline, String time, boolean approximate) { this(day, deadline, time, approximate, false); }

        public String label(LocalDate today) { return Timeline.label(day, today); }
        public String basis() { return deadline ? "截止" : "收录"; }
        public String basis(Intake.Kind kind) { return deadline && kind == Intake.Kind.SCHEDULE ? "开始"
                : deadline && kind == Intake.Kind.OTHER ? "时间" : basis(); }

        public boolean needsDeadline(Intake.Kind kind) {
            return pendingDeadline || !deadline && kind == Intake.Kind.HOMEWORK;
        }

        public String axisTime(Intake.Kind kind) {
            if (pendingDeadline) return GeneralItems.Status.DEADLINE_PENDING.label;
            if (!deadline && kind == Intake.Kind.HOMEWORK) return "截止日期待确认";
            if (time.isEmpty()) return deadline ? TIME_PENDING : kind == Intake.Kind.OTHER ? "当天" : "当天" + basis(kind);
            String shown = approximate ? "约 " + time : time;
            return shown + (deadline && (kind == Intake.Kind.OTHER || kind == Intake.Kind.SCHEDULE) ? "" : " " + basis());
        }

        public String axisCaption(Intake.Kind kind, boolean review, boolean revised) {
            return (review ? "待确认 · " : revised ? "已改期 · " : "") + axisTime(kind);
        }

        public String scanTime(Intake.Kind kind, LocalDate today, boolean showDay) {
            if (pendingDeadline) return GeneralItems.Status.DEADLINE_PENDING.label;
            if (!deadline && kind == Intake.Kind.HOMEWORK) return axisTime(kind);
            if (!deadline) return label(today) + "收录";
            if (showDay && time.isEmpty()) return label(today) + (deadline ? " " + TIME_PENDING : kind == Intake.Kind.OTHER ? "" : " " + basis(kind));
            return (showDay ? label(today) + " " : "") + axisTime(kind);
        }

        public String recoveredCaption(Intake.Kind kind) {
            if (!time.isEmpty()) return day + " " + axisTime(kind);
            String heading = kind == Intake.Kind.EVENT ? "报名截止" : kind == Intake.Kind.OTHER ? "事项日期" : basis(kind);
            return heading + "  " + day + (deadline ? "（" + TIME_PENDING + "）" : "");
        }
    }

    public record Day(LocalDate date, int count) {}
    public record Slot(Day day, int left, boolean above) {}
    public record Rows(int upperRows, int lowerRows) {}

    public record Layout(List<Slot> slots, int width, int cellWidth, int anchor, int recentStart, int upperRows, int lowerRows) {
        public Map<LocalDate, Integer> branchWidthLimits(int sameSideGap) {
            if (cellWidth <= 0) return Map.of();
            int cap = (int) Math.min(Integer.MAX_VALUE, 11L * cellWidth / 4);
            int gap = Math.max(0, sameSideGap);
            var limits = new HashMap<LocalDate, Integer>();
            int nextAbove = -1;
            int nextBelow = -1;
            for (int i = slots.size() - 1; i >= 0; i--) {
                var slot = slots.get(i);
                if (slot.day.count <= 0) continue;
                int next = slot.above ? nextAbove : nextBelow;
                int limit = next < 0 ? cap : Math.max(0, Math.min(cap, next - slot.left - gap));
                limits.put(slot.day.date, limit);
                if (slot.above) nextAbove = slot.left;
                else nextBelow = slot.left;
            }
            return Map.copyOf(limits);
        }

        public Rows visibleRows(int viewportLeft, int viewportWidth) {
            return visibleRows(viewportLeft, viewportWidth, Map.of());
        }

        public Rows visibleRows(int viewportLeft, int viewportWidth, Map<LocalDate, Integer> branchRightEdges) {
            if (viewportWidth <= 0 || cellWidth <= 0) return new Rows(0, 0);
            long viewportRight = (long) viewportLeft + viewportWidth;
            int upper = 0;
            int lower = 0;
            for (Slot slot : slots) {
                if (slot.left >= viewportRight) break;
                if (slot.day.count <= 0) continue;
                long rightEdge = Math.max(slot.left + 2L * cellWidth, branchRightEdges.getOrDefault(slot.day.date, slot.left));
                if (rightEdge <= viewportLeft) continue;
                if (slot.above) upper = Math.max(upper, slot.day.count);
                else lower = Math.max(lower, slot.day.count);
            }
            return new Rows(upper, lower);
        }

        public int scrollStart(int viewport, boolean recentOnly) {
            return Math.max(recentOnly ? recentStart : 0, anchor + cellWidth / 2 - viewport / 2);
        }

        public int scrollAfterChange(Layout previous, int offset, int viewport, boolean recentOnly) {
            if (previous == null || offset == previous.scrollStart(viewport, recentOnly)) return scrollStart(viewport, recentOnly);
            // Keep the day at the leading edge when a user has scrolled away from the default view.
            var leading = previous.slots.get(0);
            for (var slot : previous.slots) {
                if (slot.left > offset) break;
                leading = slot;
            }
            for (int i = 0; i < slots.size(); i++) {
                var slot = slots.get(i);
                int compared = slot.day.date.compareTo(leading.day.date);
                if (compared > 0) return slot.left;
                if (compared == 0) {
                    int end = i + 1 < slots.size() ? slots.get(i + 1).left : width;
                    return Math.min(end - 1, slot.left + Math.max(0, offset - leading.left));
                }
            }
            return slots.get(slots.size() - 1).left;
        }

        public int tail(int viewport) {
            return tail(viewport, Map.of());
        }

        public int tail(int viewport, Map<LocalDate, Integer> branchRightEdges) {
            int itemRoom = slots.get(slots.size() - 1).day().count() > 0 ? cellWidth : 0;
            for (int edge : branchRightEdges.values()) itemRoom = Math.max(itemRoom, edge - width);
            return Math.max(itemRoom, recentStart + viewport - width);
        }
    }

    public static Point point(Long due, long received, ZoneId zone) {
        var local = Instant.ofEpochMilli(due == null ? received : due).atZone(zone);
        return new Point(local.toLocalDate(), due != null, CLOCK.format(local));
    }

    public static Point pendingDeadline(long changed, ZoneId zone) {
        var day = Instant.ofEpochMilli(changed).atZone(zone).toLocalDate();
        return new Point(day, false, "", false, true);
    }

    public static Point allDay(LocalDate day) { return new Point(day, true, "全天"); }

    public static String previewTitle(Intake.Kind kind, String title, boolean officialOriginal) {
        if (kind != Intake.Kind.EVENT || !officialOriginal) return title;
        var notice = EVENT_NOTICE_TITLE.matcher(title);
        return notice.matches() ? notice.group(1).trim() : title;
    }

    public static String label(LocalDate date, LocalDate today) {
        if (date.equals(today)) return "今天";
        if (date.equals(today.plusDays(1))) return "明天";
        if (date.equals(today.minusDays(1))) return "昨天";
        return DAY.format(date);
    }

    public static int scanOrder(Long time, long now) {
        if (time == null) return 2;
        return time >= now ? 0 : 1;
    }

    public static boolean upcomingSoon(Long time, long now) {
        return time != null && time >= now && time - now <= 24L * 60 * 60_000;
    }

    public enum DeadlineStatus {
        PAST, UNDATED, COMPLETED, FUTURE, URGENT;

        public DeadlineStatus prominentWith(DeadlineStatus other) {
            return compareTo(other) >= 0 ? this : other;
        }
    }

    public static DeadlineStatus deadlineStatus(Point point, Long exactTime, boolean completed, boolean sourceClosed,
                                                long now, ZoneId zone) {
        if (sourceClosed) return DeadlineStatus.PAST;
        if (point.pendingDeadline() || !point.deadline()) return DeadlineStatus.UNDATED;
        if (exactTime != null) {
            if (exactTime < now) return DeadlineStatus.PAST;
            if (completed) return DeadlineStatus.COMPLETED;
            return upcomingSoon(exactTime, now) ? DeadlineStatus.URGENT : DeadlineStatus.FUTURE;
        }
        var today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        if (point.day().isBefore(today)) return DeadlineStatus.PAST;
        if (completed) return DeadlineStatus.COMPLETED;
        return point.day().equals(today) ? DeadlineStatus.URGENT : DeadlineStatus.FUTURE;
    }

    public static LocalDate processedDay(Long completedAt, Long due, long received, LocalDate today, ZoneId zone) {
        long time = completedAt != null ? completedAt : due == null ? received : Math.min(due, received);
        LocalDate day = point(null, time, zone).day();
        return day.isAfter(today) ? today : day;
    }

    public static List<Day> days(Collection<Point> points, Collection<LocalDate> processedDates, LocalDate today) {
        var counts = new TreeMap<LocalDate, Integer>();
        for (Point point : points) counts.merge(point.day(), 1, Integer::sum);
        for (LocalDate date : processedDates) counts.putIfAbsent(date, 0);
        if (!counts.isEmpty()) counts.putIfAbsent(today, 0);
        var days = new ArrayList<Day>(counts.size());
        counts.forEach((date, count) -> days.add(new Day(date, count)));
        return days;
    }

    public static int distance(LocalDate from, LocalDate to, int unitsPerDay) {
        return Math.toIntExact(ChronoUnit.DAYS.between(from, to) * unitsPerDay);
    }

    public static Layout layout(List<Day> days, LocalDate today, LocalDate target, int cellWidth) {
        var slots = new ArrayList<Slot>(days.size());
        LocalDate anchorDay = within(days, target);
        LocalDate cutoff = today.minusDays(7);
        LocalDate previous = days.get(0).date();
        int left = 0;
        int anchor = 0;
        int recentStart = 0;
        int upperRows = 0;
        int lowerRows = 0;
        boolean above = true;
        for (Day day : days) {
            LocalDate date = day.date();
            if (date.isAfter(today)) left += Math.max(0, distance(previous, date, cellWidth) - cellWidth);
            slots.add(new Slot(day, left, above));
            if (day.count() > 0) {
                if (above) upperRows = Math.max(upperRows, day.count());
                else lowerRows = Math.max(lowerRows, day.count());
                above = !above;
            }
            if (!date.isAfter(anchorDay)) anchor = left;
            if (date.isBefore(cutoff)) recentStart = left + cellWidth;
            left += cellWidth;
            previous = date;
        }
        return new Layout(List.copyOf(slots), left, cellWidth, anchor, recentStart, upperRows, lowerRows);
    }

    private static LocalDate within(List<Day> days, LocalDate date) {
        LocalDate first = days.get(0).date();
        LocalDate last = days.get(days.size() - 1).date();
        if (date.isBefore(first)) return first;
        return date.isAfter(last) ? last : date;
    }

}
