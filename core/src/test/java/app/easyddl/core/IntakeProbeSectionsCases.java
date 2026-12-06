package app.easyddl.core;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

public final class IntakeProbeSectionsCases {
    public static void main(String[] args) {
        var zone = ZoneId.of("Asia/Shanghai");
        var day = LocalDate.of(2026, 11, 30);
        long now = day.atTime(14, 0).atZone(zone).toInstant().toEpochMilli();
        var sample = new IntakeProbe.Sample(IntakeProbe.Source.QQ, ChatNoticePartsCases.ROOM, ChatNoticePartsCases.BODY, day);
        var calls = new ArrayList<IntakeProbe.Sample>();
        var actual = IntakeProbe.inspect(sample, now, zone, original -> {
            calls.add(original);
            var candidate = Intake.parse(original.source().intake, original.origin(), original.body(), original.time(now, zone), zone, null);
            if (candidate.kind() == Intake.Kind.EVENT && !original.body().equals(sample.body())) {
                return new IntakeProbe.Report(null, List.of(42L), List.of());
            }
            var cause = candidate.kind() == Intake.Kind.REFERENCE ? IntakeProbe.Cause.KIND : IntakeProbe.Cause.INCLUDED;
            return new IntakeProbe.Report(new IntakeProbe.Match(candidate, cause), List.of(), List.of());
        });
        var parts = actual.sections();
        require(parts.size() == 3 && calls.size() == 4 && calls.get(0).equals(sample), "one whole lookup followed by three typed fragments");
        require(parts.stream().allMatch(part -> part.sample().source() == sample.source()
                && part.sample().origin().equals(sample.origin()) && part.sample().sent().equals(day)), "each fragment retains its source, group and date");
        require(parts.get(0).report().storedIds().equals(List.of(42L))
                && parts.get(1).report().match().included()
                && parts.get(2).report().match().cause() == IntakeProbe.Cause.KIND, "collected, matching and excluded are distinct outcomes");
        require(actual.text().contains("校园开放日  ·  已收录") && actual.text().contains("课题组周会  ·  原文符合当前汇入规则")
                && actual.text().contains("实验室参观手册  ·  识别出的事项类型未纳入当前范围"), "the overview includes the status beside each title");

        var stored = new IntakeProbe.Report(null, List.of(10L), List.of());
        require(IntakeProbe.inspect(sample, now, zone, original -> {
            require(original.equals(sample), "older exact evidence takes precedence");
            return stored;
        }) == stored, "legacy intact entry still opens as a single result");
        var ordinary = new IntakeProbe.Sample(sample.source(), sample.origin(), ChatNoticePartsCases.SCHEDULE, day);
        var missing = new IntakeProbe.Report(new IntakeProbe.Match(null, IntakeProbe.Cause.UNRECOGNIZED), List.of(), List.of());
        require(IntakeProbe.inspect(ordinary, now, zone, ignored -> missing) == missing, "ordinary notice preserves the single report");
        System.out.println("PASS per-section local diagnosis, precise sample binding, status labels and legacy originals");
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
