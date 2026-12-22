package app.easyddl.android;

import app.easyddl.core.SourceStatistics;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

public final class SourceCheckSummaryCases {
    public static void main(String[] args) {
        var zone = ZoneId.of("UTC");
        long now = Instant.parse("2026-12-22T14:00:00Z").toEpochMilli();
        long beforeWeek = Instant.parse("2026-12-20T00:00:00Z").toEpochMilli();
        var failed = new SourceStatistics.Connection("web:synthetic", true, true, true,
                SourceStatistics.Health.ATTENTION, now, 0, false);
        var empty = SourceStatistics.compute(now, zone, beforeWeek, List.of(failed), List.of(), List.of());
        check(empty.weekCoverageComplete() && empty.weekNewItems() == 0 && empty.automaticHealthyCount() == 0);
        check(SourceCheckSummary.weeklyScope(empty.weekCoverageComplete(), empty.trackingStartedAt() > 0,
                empty.weekNewItems()).contains("不代表来源没有更新"));
        check(SourceCheckSummary.weeklyScope(false, true, 0).contains("不完整"));
        check(SourceCheckSummary.weeklyScope(false, false, 0).contains("尚无"));
        check(SourceCheckSummary.weeklyScope(true, true, 3).contains("不是本次检查结果"));
        System.out.println("SourceCheckSummary: 5 assertions passed");
    }

    private static void check(boolean expected) {
        if (!expected) throw new AssertionError("Local history was presented as remote feed status");
    }
}
