package app.easyddl.core;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class PastedMessages {
    private static final int MAX_LENGTH = 12_000;
    private static final Pattern BANNER = Pattern.compile("^(?:(QQ|微信)\\h*)?聊天记录(?:\\h*:\\h*(.{1,240}))?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOCK = Pattern.compile(
            "(?<year>[0-9]{4})[-/.年](?<month>[0-9]{1,2})[-/.月](?<day>[0-9]{1,2})[日号]?[ T]+"
                    + "(?<hour>[0-9]{1,2}):(?<minute>[0-9]{2})(?::(?<second>[0-9]{2}))?");
    private static final Pattern SENDER = Pattern.compile("[^\\[\\]：:\\d][^\\[\\]：:，。；！？\\r\\n]{0,48}");
    private static final Pattern BODY_TIME = Pattern.compile("截止|截至|作业|报名|提交|开始|结束|(?:会议|活动|上课)时间|延期|改到|发布");

    private PastedMessages() {}

    public static String intakeBody(String input) {
        String text = input.strip();
        String instruction = "\n自动处理";
        if (text.endsWith(instruction)) return text.substring(0, text.length() - instruction.length()).strip();
        String first = text.split("\\R", 2)[0];
        return text.contains("\n") && (BANNER.matcher(normalize(first)).matches() || header(first, true) != null) ? text : null;
    }

    @FunctionalInterface
    public interface OriginalLookup {
        boolean imported(Intake.Source source, String origin, String body, long time);
    }

    public record Message(String body, long time, Intake.Candidate candidate) {}

    public record Prepared(Intake.Source source, String origin, Intake.Kind chosen, boolean dated, List<Message> messages,
                           int ignored, int tooOld) {
        public String receipt(int captured, int repeats, int skipped) {
            var parts = new ArrayList<String>();
            if (captured > 0) parts.add("已收录 " + captured + " 条原文");
            if (repeats > 0) parts.add("已去重 " + repeats + " 条");
            if (ignored + skipped > 0) parts.add("略过 " + (ignored + skipped) + " 条");
            if (tooOld > 0) parts.add("略过 " + tooOld + " 条四个月前的作业");
            return parts.isEmpty() ? "没有可收录的事项" : String.join(" · ", parts);
        }
    }

    public static Prepared prepare(String input, Intake.Source source, String origin, Intake.Kind chosen, long now,
                                   ZoneId zone, Intake.Rule rule, HomeworkPatterns.Rules learned) {
        return prepare(input, source, origin, chosen, now, zone, rule, learned, (platform, sender, body, time) -> false);
    }

    public static Prepared prepare(String input, Intake.Source source, String origin, Intake.Kind chosen, long now,
                                   ZoneId zone, Intake.Rule rule, HomeworkPatterns.Rules learned, OriginalLookup originals) {
        String text = input.strip();
        if (text.isEmpty()) throw new IllegalArgumentException("先填写一段文字或链接。");
        if (text.length() > MAX_LENGTH) throw new IllegalArgumentException("内容超过 12,000 字，请分段导入。");
        String[] lines = text.split("\\R", -1);
        var banner = BANNER.matcher(normalize(lines[0]));
        boolean hasBanner = banner.matches();
        int first = 0;
        if (hasBanner) {
            do { first++; } while (first < lines.length && lines[first].isBlank());
        }
        var header = first < lines.length ? header(lines[first], true) : null;
        if (header == null) {
            if (hasBanner) throw new IllegalArgumentException("聊天记录需要保留发送时间。可用 2026-11-01 18:30 这样的单独一行。");
            return new Prepared(source, origin, chosen, false, List.of(new Message(text, now, null)), 0, 0);
        }
        if (hasBanner) {
            if (source == Intake.Source.IMPORT && banner.group(1) != null) {
                source = banner.group(1).equals("微信") ? Intake.Source.WECHAT : Intake.Source.QQ;
            }
            if (origin.isBlank() && banner.group(2) != null) origin = banner.group(2).strip();
        }

        var blocks = new ArrayList<Message>();
        var body = new StringBuilder();
        long time = sendTime(header, now, zone);
        for (int index = first + 1; index < lines.length; index++) {
            String line = lines[index];
            var next = header(line, lines[index - 1].isBlank());
            if (next == null) {
                body.append(line).append('\n');
                continue;
            }
            addBlock(blocks, body, time);
            time = sendTime(next, now, zone);
        }
        addBlock(blocks, body, time);

        int ignored = 0, tooOld = 0;
        var since = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4);
        var selected = new ArrayList<Message>();
        var routes = ChatGroups.supports(source) ? rule.chatRoutes(source, origin) : List.of(rule.forSource(source));
        Intake.Kind forced = blocks.size() == 1 ? chosen : null;
        var messages = new ArrayList<Message>();
        for (var block : blocks) {
            var parts = ChatNoticeParts.split(source, origin, block.body, block.time, zone);
            if (parts.isEmpty() || originals.imported(source, origin, block.body, block.time)) {
                messages.add(block);
            } else {
                for (var part : parts) {
                    var candidate = Intake.parse(source, origin, part.body(), block.time, zone, part.kind());
                    messages.add(new Message(part.body(), block.time, candidate));
                }
            }
        }
        for (var message : messages) {
            boolean independent = message.candidate() != null;
            var notice = independent ? new IntakeProbe.Notice(message.candidate(), false)
                    : IntakeProbe.recognize(source, origin, message.body, message.time, zone, learned, forced);
            var candidate = notice.candidate();
            var topic = !independent && forced == null ? acceptedTopic(routes, source, origin, message, zone, candidate) : null;
            if (topic != null) candidate = topic;
            if (candidate == null || chosen != null && chosen != candidate.kind()
                    || candidate.kind() == Intake.Kind.OTHER && forced == null && topic == null) {
                ignored++;
                continue;
            }
            if (candidate.kind() == Intake.Kind.HOMEWORK) {
                var sent = Instant.ofEpochMilli(message.time).atZone(zone).toLocalDate();
                if (sent.isBefore(since)) { tooOld++; continue; }
                if ((independent || forced == null) && IntakeProbe.homework(message.body, notice.learned(), sent, since) != IntakeProbe.Cause.INCLUDED) {
                    ignored++;
                    continue;
                }
            }
            selected.add(new Message(message.body, message.time, candidate));
        }
        selected.sort(Comparator.comparingLong(Message::time));
        return new Prepared(source, origin, chosen, true, List.copyOf(selected), ignored, tooOld);
    }

    private static Intake.Candidate acceptedTopic(List<Intake.Rule> routes, Intake.Source source, String origin,
                                                   Message block, ZoneId zone, Intake.Candidate candidate) {
        if (candidate != null && (candidate.kind() == Intake.Kind.HOMEWORK || candidate.kind() == Intake.Kind.EVENT)) return null;
        for (var route : routes) {
            if (route.acceptsTopic(source, origin, block.body)) {
                return Intake.applyTopic(route, source, origin, block.body, block.time, zone, candidate);
            }
        }
        return null;
    }

    private static Matcher header(String line, boolean allowSenderBefore) {
        String text = normalize(line);
        var stamp = CLOCK.matcher(text);
        if (!stamp.find()) return null;
        String before = text.substring(0, stamp.start());
        String after = text.substring(stamp.end());
        if (after.isEmpty() && (before.isEmpty() || before.matches("发送时间:\\h*"))) return stamp;
        if (before.endsWith("[") && after.startsWith("]")) {
            String leading = before.substring(0, before.length() - 1).strip();
            String trailing = after.substring(1).strip();
            if (leading.isEmpty() && (trailing.isEmpty() || sender(trailing))
                    || trailing.isEmpty() && sender(leading)) return stamp;
        }
        if (allowSenderBefore && after.isEmpty() && !before.isEmpty()
                && Character.isWhitespace(before.charAt(before.length() - 1)) && sender(before.strip())) return stamp;
        return null;
    }

    private static boolean sender(String value) {
        return SENDER.matcher(value).matches() && !BODY_TIME.matcher(value).find();
    }

    private static String normalize(String line) {
        return Normalizer.normalize(line, Normalizer.Form.NFKC).strip();
    }

    private static long sendTime(Matcher header, long now, ZoneId zone) {
        try {
            int second = header.group("second") == null ? 0 : number(header, "second");
            var local = LocalDateTime.of(number(header, "year"), number(header, "month"), number(header, "day"),
                    number(header, "hour"), number(header, "minute"), second);
            var offsets = zone.getRules().getValidOffsets(local);
            if (offsets.size() == 1) {
                long time = local.toInstant(offsets.get(0)).toEpochMilli();
                if (time <= now && local.getYear() >= 1900) return time;
            }
        } catch (DateTimeException invalid) {
        }
        throw new IllegalArgumentException("聊天记录里的发送时间无效或晚于现在，请核对后再收录。");
    }

    private static int number(Matcher header, String group) { return Integer.parseInt(header.group(group)); }

    private static void addBlock(List<Message> blocks, StringBuilder body, long time) {
        String text = body.toString().strip();
        if (text.isEmpty()) throw new IllegalArgumentException("发送时间后需要附上消息原文。");
        blocks.add(new Message(text, time, null));
        body.setLength(0);
    }
}
