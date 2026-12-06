package app.easyddl.core;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Properties;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Stores only reported token counts and the number of responses without counts. */
public final class ModelUsage {
    public static final String LABEL = "模型用量";
    private static final String PERIOD = "(?:今天|今日|近[7七]天|最近[7七]天|最近一次(?:请求)?|刚才(?:那次)?|这次)";
    private static final Pattern REPORT = Pattern.compile(
            "(?:请问|我想知道|(?:帮我)?(?:查看一下|查一下|看一下|查看|查询|看看|看下|查))?"
            + "(?:我的|(?:easyddl|轻松汇)的)?(?:" + PERIOD + "的?)?"
            + "(?:模型(?:调用)?(?:用量|消耗)|(?:模型)?token(?:用量|消耗))(?:是多少|多少)?");
    private static final Pattern AMOUNT = Pattern.compile(
            "(?:请问|我想知道|帮我查一下)?(?:我|(?:easyddl|轻松汇))?(?:" + PERIOD + ")?"
            + "(?:(?:当前|这个)?模型)?(?:已经)?(?:用掉|花掉|消耗|花|用)了?多少个?token");

    public static boolean requestsReport(String question) {
        if (question == null || question.length() > 160) return false;
        String text = Intake.normalize(question).replaceAll("\\s+", "").replaceFirst("[?。！!]+$", "");
        return REPORT.matcher(text).matches() || AMOUNT.matcher(text).matches();
    }

    public record Tokens(long input, long output, long total) {
        private Tokens plus(Tokens other) {
            return new Tokens(input + other.input, output + other.output, total + other.total);
        }
    }

    public record Summary(Tokens tokens, long measured, long unreported) {
        private Summary plus(Summary other) {
            return new Summary(tokens.plus(other.tokens), measured + other.measured, unreported + other.unreported);
        }
    }

    public record Snapshot(Summary today, Summary week, Tokens latest) {
        public String describe() {
            var text = new StringBuilder("仅统计本机收到的模型响应。\n\n今天 · ").append(describe(today))
                    .append("\n近 7 天 · ").append(describe(week));
            if (latest != null || week.measured > 0 || week.unreported > 0) {
                text.append("\n最近一次 · ").append(latest == null ? "服务未提供用量" : describe(latest));
            }
            return text.toString();
        }

        private static String describe(Summary summary) {
            if (summary.measured == 0 && summary.unreported == 0) return "暂无模型响应";
            String unreported = NumberFormat.getIntegerInstance().format(summary.unreported) + " 次响应";
            if (summary.measured == 0) return "服务未提供用量（" + unreported + "）";
            if (summary.unreported == 0) return describe(summary.tokens);
            return "已计量 " + describe(summary.tokens) + "，另有 " + unreported + "未提供用量";
        }

        private static String describe(Tokens tokens) {
            var format = NumberFormat.getIntegerInstance();
            return format.format(tokens.total) + " Token（输入 " + format.format(tokens.input) + "，输出 " + format.format(tokens.output) + "）";
        }
    }

    private static final Tokens ZERO = new Tokens(0, 0, 0);
    private static final Summary EMPTY = new Summary(ZERO, 0, 0);
    private static final String LATEST = "latest";
    private final Path directory;
    private final Path file;

    public ModelUsage(Path directory) {
        this.directory = directory;
        file = directory.resolve("model-usage.properties");
    }

    public static Tokens tokens(String raw) {
        try { return tokens(new JSONObject(raw)); }
        catch (Exception invalid) { return null; }
    }

    public static Tokens tokens(JSONObject response) {
        var usage = response.optJSONObject("usage");
        if (usage == null) return null;
        long input = count(usage.opt("prompt_tokens")), output = count(usage.opt("completion_tokens"));
        if (input < 0 || output < 0) return null;
        long total = usage.has("total_tokens") ? count(usage.opt("total_tokens")) : input + output;
        return total < 0 ? null : new Tokens(input, output, total);
    }

    private static long count(Object value) {
        if (!(value instanceof Integer || value instanceof Long)) return -1;
        long amount = ((Number) value).longValue();
        return amount >= 0 && amount <= Integer.MAX_VALUE ? amount : -1;
    }

    public void record(Tokens tokens) {
        try { record(tokens, Instant.now(), ZoneId.systemDefault()); }
        catch (IOException | RuntimeException unavailable) { /* A local counter must not interrupt model work. */ }
    }

    void record(Tokens tokens, Instant now, ZoneId zone) throws IOException {
        synchronized (ModelUsage.class) {
            Files.createDirectories(directory);
            try (var channel = FileChannel.open(directory.resolve("model-usage.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                var values = read();
                long day = now.atZone(zone).toLocalDate().toEpochDay();
                values.keySet().removeIf(key -> !LATEST.equals(key) && oldDay((String) key, day));
                String today = Long.toString(day);
                var previous = summary(values.getProperty(today));
                var added = tokens == null ? new Summary(ZERO, 0, 1) : new Summary(tokens, 1, 0);
                var total = previous.plus(added);
                values.setProperty(today, encode(total.tokens) + "," + total.measured + "," + total.unreported);
                values.setProperty(LATEST, tokens == null ? "unknown" : encode(tokens));
                write(values);
            }
        }
    }

    public Snapshot snapshot() { return snapshot(LocalDate.now()); }

    Snapshot snapshot(LocalDate today) {
        var values = read();
        long day = today.toEpochDay();
        var current = summary(values.getProperty(Long.toString(day)));
        var week = current;
        for (int daysAgo = 1; daysAgo < 7; daysAgo++) week = week.plus(summary(values.getProperty(Long.toString(day - daysAgo))));
        return new Snapshot(current, week, latest(values.getProperty(LATEST)));
    }

    private Properties read() {
        var values = new Properties();
        try (var input = Files.newInputStream(file)) { values.load(input); }
        catch (IOException | IllegalArgumentException unavailable) { }
        return values;
    }

    private void write(Properties values) throws IOException {
        var temp = Files.createTempFile(directory, "model-usage-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temp)) { values.store(output, null); }
            try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unavailable) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    private static boolean oldDay(String raw, long today) {
        try { return Long.parseLong(raw) < today - 13; }
        catch (NumberFormatException invalid) { return true; }
    }

    private static String encode(Tokens tokens) { return tokens.input + "," + tokens.output + "," + tokens.total; }

    private static Summary summary(String value) {
        var counts = numbers(value, 5);
        return counts == null ? EMPTY : new Summary(new Tokens(counts[0], counts[1], counts[2]), counts[3], counts[4]);
    }

    private static Tokens latest(String value) {
        var counts = numbers(value, 3);
        return counts == null ? null : new Tokens(counts[0], counts[1], counts[2]);
    }

    private static long[] numbers(String value, int length) {
        if (value == null) return null;
        String[] fields = value.split(",", -1);
        if (fields.length != length) return null;
        var counts = new long[length];
        try {
            for (int i = 0; i < length; i++) {
                counts[i] = Long.parseLong(fields[i]);
                if (counts[i] < 0) return null;
            }
            return counts;
        } catch (NumberFormatException invalid) { return null; }
    }
}
