package app.luohui.core;

import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

public final class ModelUsageCases {
    public static void main(String[] args) throws Exception {
        var tokens = ModelUsage.tokens("{\"usage\":{\"prompt_tokens\":104,\"completion_tokens\":9,\"total_tokens\":113}}");
        require(tokens.equals(new ModelUsage.Tokens(104, 9, 113)), "read the provider's counts");
        require(ModelUsage.tokens("{\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":15}}").total() == 1015,
                "use input plus output when only subtotal fields are returned");
        require(ModelUsage.tokens("{\"usage\":null}") == null && ModelUsage.tokens("{}") == null
                && ModelUsage.tokens("{\"usage\":{\"prompt_tokens\":52,\"completion_tokens\":-1}}") == null,
                "never turn missing or invalid usage into a measured zero");
        var directory = Files.createTempDirectory("model-usage-test-");
        var meter = new ModelUsage(directory);
        var zone = ZoneOffset.ofHours(8);
        var now = Instant.parse("2026-12-01T00:01:00Z");
        meter.record(tokens, now.minus(7, ChronoUnit.DAYS), zone);
        meter.record(tokens, now.minus(6, ChronoUnit.DAYS), zone);
        meter.record(tokens, now.minus(12, ChronoUnit.HOURS), zone);
        meter.record(tokens, now, zone);
        meter.record(null, now, zone);
        var reopened = new ModelUsage(directory).snapshot(LocalDate.of(2026, 12, 1));
        require(reopened.today().tokens().equals(tokens) && reopened.today().measured() == 1 && reopened.today().unreported() == 1,
                "day boundary and unknown usage persist across reads");
        require(reopened.week().measured() == 3 && reopened.week().tokens().total() == 339 && reopened.latest() == null
                && reopened.describe().contains("未提供用量"), "only count the current seven days and record unknown responses separately");
        System.out.println("PASS model usage parsing, persistence, calendar windows and unknown responses");
    }

    private static void require(boolean valid, String detail) { if (!valid) throw new AssertionError(detail); }
}
