package app.luohui.windows;

import app.luohui.core.Intake;
import app.luohui.core.Intake.Kind;
import app.luohui.core.Intake.Rule;
import app.luohui.core.Intake.Source;
import app.luohui.windows.DesktopInbox.Channel;
import app.luohui.windows.DesktopInbox.Input;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class WechatHistory {
    static final long INTERVAL = TimeUnit.MINUTES.toMillis(30);
    private static final long MODEL_RETRY = TimeUnit.HOURS.toMillis(1);
    private static final Pattern CLOCK = Pattern.compile("(\\d{1,2})[:：](\\d{2})$");
    private static final Pattern DATE = Pattern.compile("(?:(\\d{4})[-/.年])?(\\d{1,2})[-/.月](\\d{1,2})[日号]?");
    private static final Pattern DAY = Pattern.compile("(?:星期|周)([一二三四五六日天])");
    private static final Pattern ANNOUNCEMENT = Pattern.compile("群公告|截止|截至|作业(?:要求|布置|提交|题目|如下|内容|[：:])|交作业|提交(?:到|至|前)|请.{0,20}(?:提交|完成|上交)|第.{1,8}次作业|必做|作业安排|作业范围|共.{1,5}题");

    record Plan(String scope, List<String> terms, boolean usedModel, long retryModelAfter) {
        boolean matches(Rule rule) { return scope.equals(scopeOf(rule)); }
    }

    record Saved(Plan plan, long checkedAt) {
        long lastCheck(Rule rule) { return plan != null && plan.matches(rule) ? checkedAt : 0; }
    }

    record Scan(List<Input> messages, int groups, boolean partial, String state, Plan plan) {}

    private WechatHistory() {}

    static String scopeOf(Rule rule) {
        return "1\n" + rule.kinds() + "\n" + String.join("\n", rule.keywords());
    }

    static Saved read(Path file) {
        try (var input = Files.newInputStream(file)) {
            var values = new Properties();
            values.load(input);
            int count = Integer.parseInt(values.getProperty("count"));
            String scope = values.getProperty("scope");
            if (scope == null || count < 1 || count > 4) return new Saved(null, 0);
            var terms = new ArrayList<String>(count);
            for (int i = 0; i < count; i++) {
                String term = values.getProperty("term." + i, "");
                if (!validTerm(term)) return new Saved(null, 0);
                terms.add(term);
            }
            var plan = new Plan(scope, List.copyOf(terms), Boolean.parseBoolean(values.getProperty("model")),
                    Long.parseLong(values.getProperty("retryModelAfter", "0")));
            return new Saved(plan, Long.parseLong(values.getProperty("checkedAt", "0")));
        } catch (IOException | IllegalArgumentException invalid) {
            return new Saved(null, 0);
        }
    }

    static void save(Path file, Saved saved) throws IOException {
        var values = new Properties();
        var plan = saved.plan();
        values.setProperty("scope", plan.scope());
        values.setProperty("count", Integer.toString(plan.terms().size()));
        for (int i = 0; i < plan.terms().size(); i++) values.setProperty("term." + i, plan.terms().get(i));
        values.setProperty("model", Boolean.toString(plan.usedModel()));
        values.setProperty("retryModelAfter", Long.toString(plan.retryModelAfter()));
        values.setProperty("checkedAt", Long.toString(saved.checkedAt()));
        Path temporary = Files.createTempFile(file.getParent(), "wechat-plan-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) { values.store(output, null); }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static boolean validTerm(String word) {
        return !word.isBlank() && word.length() <= 40 && word.codePoints().noneMatch(Character::isISOControl);
    }

    static Plan plan(DesktopModel model, Rule rule, Plan cached, long now) throws InterruptedException {
        if (cached != null && cached.matches(rule) && cached.usedModel()) return cached;
        var terms = new LinkedHashSet<String>();
        boolean usedModel = false;
        boolean configured = false;
        try {
            var configuration = model.configuration();
            configured = configuration.configured();
            if (cached != null && cached.matches(rule) && (now < cached.retryModelAfter() || !configured)) return cached;
            if (configured) {
                model.wechatTerms(configuration, rule).stream().filter(word -> word.length() <= 10 && validTerm(word))
                        .limit(3).forEach(terms::add);
                usedModel = !terms.isEmpty();
            }
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception unavailable) {
            // A model outage need not prevent a local search using the saved subscription.
        }
        rule.keywords().stream().filter(WechatHistory::validTerm).limit(4).forEach(terms::add);
        if (rule.kinds().contains(Kind.HOMEWORK)) terms.add("作业");
        if (rule.kinds().contains(Kind.EVENT)) terms.add("报名");
        if (rule.kinds().contains(Kind.REFERENCE)) terms.add("资料");
        if (terms.isEmpty()) terms.add("群公告");
        return new Plan(scopeOf(rule), terms.stream().limit(4).toList(), usedModel, configured && !usedModel ? now + MODEL_RETRY : 0);
    }

    static Scan sync(DesktopModel model, Rule rule, ZoneId zone, Saved saved, boolean automatic) throws Exception {
        Plan plan = plan(model, rule, saved.plan(), System.currentTimeMillis());
        var command = new ArrayList<>(List.of("wechat-history", automatic ? "auto" : "manual"));
        command.addAll(plan.terms());
        Process capture = WindowsBridge.start(command.toArray(String[]::new));
        var messages = new ArrayList<Input>();
        int groups = 0;
        boolean partial = true;
        String state = "ERROR";
        capture.getOutputStream().close();
        try (var reader = new BufferedReader(new InputStreamReader(capture.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                String[] fields = line.split("\t", 4);
                if (fields[0].equals("WECHAT_MSG") && fields.length == 4 && line.length() < 60_000) {
                    Input input = message(fields, rule, zone, System.currentTimeMillis());
                    if (input != null) messages.add(input);
                } else if (fields[0].equals("WECHAT_DONE") && fields.length == 4) {
                    groups = Integer.parseInt(fields[1]);
                    partial = !fields[3].equals("0");
                    state = "DONE";
                } else if (fields[0].equals("WECHAT_STATE") && fields.length == 2) {
                    state = fields[1];
                }
            }
        } finally {
            if (capture.isAlive()) capture.destroy();
        }
        return new Scan(List.copyOf(messages), groups, partial, state, plan);
    }

    static Input message(String[] fields, Rule rule, ZoneId zone, long observed) {
        try {
            String origin = text(fields[1]).strip();
            String time = text(fields[2]).replaceAll("\\s+", "");
            String body = text(fields[3]).replaceAll("(?<=\\p{IsHan})[ \\t]+(?=\\p{IsHan})", "").strip();
            if (origin.isBlank() || origin.length() > 200 || body.isBlank() || body.length() > 12_000) return null;
            long received = date(time, zone, observed);
            if (received < 0) return null;
            var candidate = Intake.parse(Source.WECHAT, origin, body, received, zone, null);
            if (candidate == null || !rule.accepts(Source.WECHAT, candidate.kind(), origin, body)) return null;
            if (candidate.kind() == Kind.HOMEWORK && !ANNOUNCEMENT.matcher(body).find()) return null;
            return new Input(Channel.WECHAT, origin, body, received, candidate.kind(), false,
                    "wechat-history:" + origin.replaceAll("\\s+", "") + '\n' + received + '\n' + body.replaceAll("\\s+", ""));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static String text(String base64) { return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8); }

    private static long date(String value, ZoneId zone, long observed) {
        var clock = CLOCK.matcher(value);
        if (!clock.find()) return -1;
        LocalDate today = Instant.ofEpochMilli(observed).atZone(zone).toLocalDate();
        try {
            String prefix = value.substring(0, clock.start());
            var day = DAY.matcher(prefix);
            var date = DATE.matcher(prefix);
            LocalDate selected;
            if (prefix.equals("昨天")) selected = today.minusDays(1);
            else if (prefix.equals("前天")) selected = today.minusDays(2);
            else if (day.matches()) selected = today.with(TemporalAdjusters.previousOrSame(
                    DayOfWeek.of(Math.min(7, "一二三四五六日天".indexOf(day.group(1)) + 1))));
            else if (date.matches()) {
                selected = LocalDate.of(date.group(1) == null ? today.getYear() : Integer.parseInt(date.group(1)),
                        Integer.parseInt(date.group(2)), Integer.parseInt(date.group(3)));
                if (date.group(1) == null && selected.isAfter(today)) selected = selected.minusYears(1);
            } else if (prefix.isEmpty() || prefix.equals("今天") || prefix.equals("刚刚")) selected = today;
            else return -1;
            return selected.atTime(Integer.parseInt(clock.group(1)), Integer.parseInt(clock.group(2))).atZone(zone).toInstant().toEpochMilli();
        } catch (DateTimeException invalid) {
            return -1;
        }
    }
}
