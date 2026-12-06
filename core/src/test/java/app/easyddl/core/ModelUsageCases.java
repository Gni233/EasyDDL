package app.easyddl.core;

import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

public final class ModelUsageCases {
    public static void main(String[] args) throws Exception {
        for (String question : new String[]{"模型用量", "看看轻松汇的模型用量", "查一下今天的 Token 用量",
                "今天用了多少 Token？", "我今天消耗了多少个 ＴＯＫＥＮ？", "近七天用了多少token",
                "刚才那次模型用掉了多少 Token", "最近一次请求花了多少 token"}) {
            require(ModelUsage.requestsReport(question), "local usage question: " + question);
        }
        for (String unrelated : new String[]{"汇入群里的模型用量公告", "问班长今天用了多少 Token",
                "把作业标题统一为模型用量", "今天用了多少 Token，再汇入微信作业", "这个模型如何减少消耗"}) {
            require(!ModelUsage.requestsReport(unrelated), "keep the original route: " + unrelated);
        }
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
        var date = now.atZone(zone).toLocalDate();
        var noUsage = meter.snapshot(date).describe();
        require(noUsage.contains("今天 · 暂无模型响应") && noUsage.contains("近 7 天 · 暂无模型响应")
                && !noUsage.contains("Token") && !noUsage.contains("最近一次"), "an empty window shows no activity rather than measured zero");
        var unreported = new ModelUsage(directory.resolve("unreported"));
        for (int i = 0; i < 3; i++) unreported.record(null, now, zone);
        var missing = unreported.snapshot(date).describe();
        require(missing.contains("今天 · 服务未提供用量（3 次响应）")
                && missing.contains("近 7 天 · 服务未提供用量（3 次响应）") && !missing.contains("Token"),
                "responses without usage cannot produce a zero token total");
        var nextDay = unreported.snapshot(date.plusDays(1)).describe();
        require(nextDay.contains("今天 · 暂无模型响应")
                && nextDay.contains("近 7 天 · 服务未提供用量（3 次响应）"), "the current day and week describe their own records");
        var zero = new ModelUsage(directory.resolve("reported-zero"));
        zero.record(new ModelUsage.Tokens(0, 0, 0), now, zone);
        require(zero.snapshot(date).describe().contains("今天 · 0 Token（输入 0，输出 0）"),
                "display a real provider-reported zero as a measured amount");
        meter.record(tokens, now.minus(7, ChronoUnit.DAYS), zone);
        meter.record(tokens, now.minus(6, ChronoUnit.DAYS), zone);
        meter.record(tokens, now.minus(12, ChronoUnit.HOURS), zone);
        meter.record(tokens, now, zone);
        meter.record(null, now, zone);
        var reopened = new ModelUsage(directory).snapshot(date);
        require(reopened.today().tokens().equals(tokens) && reopened.today().measured() == 1 && reopened.today().unreported() == 1,
                "day boundary and unknown usage persist across reads");
        require(reopened.week().measured() == 3 && reopened.week().tokens().total() == 339 && reopened.latest() == null
                && reopened.describe().contains("未提供用量"), "only count the current seven days and record unknown responses separately");
        require(reopened.describe().contains("今天 · 已计量 113 Token（输入 104，输出 9），另有 1 次响应未提供用量")
                && reopened.describe().contains("近 7 天 · 已计量 339 Token（输入 312，输出 27），另有 1 次响应未提供用量"),
                "mixed windows distinguish the known subtotal and the number of unknown responses");
        System.out.println("PASS model usage parsing, persistence, calendar windows and unknown responses");
    }

    private static void require(boolean valid, String detail) { if (!valid) throw new AssertionError(detail); }
}
