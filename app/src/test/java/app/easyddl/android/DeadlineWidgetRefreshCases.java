package app.easyddl.android;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class DeadlineWidgetRefreshCases {
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final long MINUTE = TimeUnit.MINUTES.toMillis(1);
    private static final long HOUR = 60 * MINUTE;

    public static void main(String[] args) {
        long now = ms("2030-01-15T09:00:00Z");
        var two = List.of(now + 40 * MINUTE, now + 24 * HOUR + 10 * MINUTE);
        expect("a later row changes color before the first expires",
                now + 10 * MINUTE, DeadlineWidgetRefresh.next(now, UTC, two));
        expect("an inclusive boundary that has arrived does not requeue itself",
                now + 40 * MINUTE + 1_000, DeadlineWidgetRefresh.next(now + 10 * MINUTE, UTC, two));
        expect("countdown hour rollover stays active",
                now + 29 * MINUTE + 1_000,
                DeadlineWidgetRefresh.next(now, UTC, List.of(now + HOUR + 29 * MINUTE)));
        expect("exactly due stays through its display buffer",
                now + 1_000, DeadlineWidgetRefresh.next(now, UTC, List.of(now)));
        expect("past exact rows are ignored and a date-only first row does not invent an hourly alarm",
                now + 10 * MINUTE, DeadlineWidgetRefresh.next(now, UTC,
                        Arrays.asList(null, now - 1, now + 24 * HOUR + 10 * MINUTE)));
        expect("midnight wins before a later urgency change",
                ms("2030-01-16T00:00:00Z"),
                DeadlineWidgetRefresh.next(now, UTC, Arrays.asList(null, now + 72 * HOUR)));
        expect("empty: 23-hour spring day uses the next local midnight",
                ms("2027-03-15T04:00:00Z"), DeadlineWidgetRefresh.next(ms("2027-03-14T05:00:00Z"),
                        ZoneId.of("America/New_York"), List.of()));
        expect("empty: 25-hour fall day uses the next local midnight",
                ms("2027-11-08T05:00:00Z"), DeadlineWidgetRefresh.next(ms("2027-11-07T04:00:00Z"),
                        ZoneId.of("America/New_York"), List.of()));
        System.out.println("DeadlineWidgetRefresh: 8 alarm-target cases passed");
    }

    private static long ms(String instant) { return Instant.parse(instant).toEpochMilli(); }

    private static void expect(String label, long expected, long actual) {
        if (expected != actual) throw new AssertionError(label + ": expected " + Instant.ofEpochMilli(expected)
                + " but was " + Instant.ofEpochMilli(actual));
    }
}
