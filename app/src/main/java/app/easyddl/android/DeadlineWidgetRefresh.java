package app.easyddl.android;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Calculates desired refresh times, independent of Android's inexact alarm delivery. */
final class DeadlineWidgetRefresh {
    private static final long HOUR = TimeUnit.HOURS.toMillis(1);
    // WidgetAgenda colors exact deadlines using Timeline.upcomingSoon (inclusive 24h).
    private static final long URGENT_WINDOW = 24 * HOUR;

    private DeadlineWidgetRefresh() {}

    static long next(long now, ZoneId zone, List<Long> deadlines) {
        long result = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1)
                .atStartOfDay(zone).toInstant().toEpochMilli();

        // Countdown is shown only for the first eligible row; null denotes a date-only row.
        if (!deadlines.isEmpty()) {
            Long first = deadlines.get(0);
            if (first != null && first - now >= HOUR) {
                result = Math.min(result, now + (first - now) % HOUR + 1_000);
            }
        }
        for (Long deadline : deadlines) {
            if (deadline == null || deadline < now) continue;
            result = Math.min(result, deadline + 1_000);
            long becomesUrgent = deadline - URGENT_WINDOW;
            // Another visible row can change color before the first row's countdown or expiry.
            if (becomesUrgent > now) result = Math.min(result, becomesUrgent);
        }
        return result;
    }
}
