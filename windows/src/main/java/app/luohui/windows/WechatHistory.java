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
import java.util.regex.Pattern;

final class WechatHistory {
    private static final Pattern CLOCK = Pattern.compile("(\\d{1,2})[:：](\\d{2})$");
    private static final Pattern DATE = Pattern.compile("(?:(\\d{4})[-/.年])?(\\d{1,2})[-/.月](\\d{1,2})[日号]?");
    private static final Pattern DAY = Pattern.compile("(?:星期|周)([一二三四五六日天])");
    private static final Pattern ANNOUNCEMENT = Pattern.compile("群公告|截止|截至|作业(?:要求|布置|提交|题目|如下|内容|[：:])|交作业|提交(?:到|至|前)|请.{0,20}(?:提交|完成|上交)|第.{1,8}次作业|必做|作业安排|作业范围|共.{1,5}题");

    record Scan(List<Input> messages, int groups, int candidates, boolean partial, String state, boolean usedModel) {}

    private WechatHistory() {}

    static Scan sync(DesktopModel model, Rule rule, ZoneId zone) throws Exception {
        var terms = new LinkedHashSet<String>();
        boolean usedModel = false;
        try {
            var configuration = model.configuration();
            if (configuration.configured()) {
                Rule inferred = model.draft(configuration,
                        "根据当前订阅的内容类型和关键词，为微信自带的聊天记录全文搜索生成一到三个中文短词。"
                        + "写入 keywords。每个词最多十字，优先群里实际会写在通知里面的词，例如作业、截止、报名。保留其他规则字段。",
                        rule);
                inferred.keywords().stream().filter(word -> word.length() <= 10).limit(3).forEach(terms::add);
                usedModel = !terms.isEmpty();
            }
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception unavailable) {
            // A model outage need not prevent a local search using the saved subscription.
        }
        rule.keywords().stream().filter(word -> word.length() <= 40).limit(4).forEach(terms::add);
        if (rule.kinds().contains(Kind.HOMEWORK)) terms.add("作业");
        if (rule.kinds().contains(Kind.EVENT)) terms.add("报名");
        if (rule.kinds().contains(Kind.REFERENCE)) terms.add("资料");
        if (terms.isEmpty()) terms.add("群公告");
        var command = new ArrayList<String>();
        command.add("wechat-history");
        terms.stream().limit(4).forEach(command::add);
        Process capture = WindowsBridge.start(command.toArray(String[]::new));
        var messages = new ArrayList<Input>();
        int groups = 0, candidates = 0;
        boolean partial = true;
        String state = "ERROR";
        try (var reader = new BufferedReader(new InputStreamReader(capture.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                String[] fields = line.split("\t", 4);
                if (fields[0].equals("WECHAT_MSG") && fields.length == 4 && line.length() < 60_000) {
                    Input input = message(fields, rule, zone, System.currentTimeMillis());
                    if (input != null) messages.add(input);
                } else if (fields[0].equals("WECHAT_DONE") && fields.length == 4) {
                    groups = Integer.parseInt(fields[1]);
                    candidates = Integer.parseInt(fields[2]);
                    partial = !fields[3].equals("0");
                    state = "DONE";
                } else if (fields[0].equals("WECHAT_STATE") && fields.length == 2) {
                    state = fields[1];
                }
            }
        } finally {
            capture.getOutputStream().close();
        }
        return new Scan(List.copyOf(messages), groups, candidates, partial, state, usedModel);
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
