package app.luohui.windows;

import app.luohui.core.Intake;
import app.luohui.core.HomeworkPatterns;
import app.luohui.core.Intake.Kind;
import app.luohui.core.Intake.Rule;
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
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class ChatHistory {
    static final long INTERVAL = TimeUnit.MINUTES.toMillis(30);
    private static final long MODEL_RETRY = TimeUnit.HOURS.toMillis(1);
    private static final Pattern ANNOUNCEMENT = Pattern.compile("群公告|截止|截至|作业(?:要求|布置|提交|题目|如下|内容|[：:])|交作业|提交(?:到|至|前)|请.{0,20}(?:提交|完成|上交)|第.{1,8}次作业|必做|作业安排|作业范围|共.{1,5}题");
    private static final Pattern QUESTION = Pattern.compile("请问|我想问|问一下|怎么(?:办|交|提交)|什么情况|有人知道|还有什么办法");
    private static final Pattern EXPLICIT_ASSIGNMENT = Pattern.compile("群公告|作业(?:已经|现已|已|马上|现在)?(?:发布|布置)|(?:发布|布置).{0,12}作业|作业(?:要求|题目|如下|范围)|第.{1,8}(?:次|章)作业|请查收.{0,20}作业");

    record Plan(String scope, List<String> terms, boolean usedModel, long retryModelAfter) {
        boolean matches(Rule rule, String course) { return scope.equals(scopeOf(rule, course)); }
    }

    record Saved(Plan plan, long checkedAt) {
        long lastCheck(Rule rule, String course) { return plan != null && plan.matches(rule, course) ? checkedAt : 0; }
    }

    record Scan(List<Input> messages, int groups, boolean partial, String state, Plan plan) {}

    private ChatHistory() {}

    static String scopeOf(Rule rule, String course) {
        return "1\n" + rule.kinds() + "\n" + String.join("\n", rule.keywords()) + (course.isBlank() ? "" : "\nQQ课程=" + course);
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
        Path temporary = Files.createTempFile(file.getParent(), "chat-plan-", ".tmp");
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

    static Plan plan(DesktopModel model, Channel channel, Rule rule, String course, Plan cached, long now) throws InterruptedException {
        if (cached != null && cached.matches(rule, course) && cached.usedModel()) return cached;
        var terms = new LinkedHashSet<String>();
        boolean usedModel = false;
        boolean configured = false;
        try {
            var configuration = model.configuration();
            configured = configuration.configured();
            if (cached != null && cached.matches(rule, course) && (now < cached.retryModelAfter() || !configured)) return cached;
            if (configured) {
                model.chatSearchTerms(configuration, channel.label, rule, course).stream().filter(word -> word.length() <= 10 && validTerm(word))
                        .limit(3).forEach(terms::add);
                usedModel = !terms.isEmpty();
            }
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception unavailable) {
            // A model outage need not prevent a local search using the saved subscription.
        }
        rule.keywords().stream().filter(ChatHistory::validTerm).limit(4).forEach(terms::add);
        if (rule.kinds().contains(Kind.HOMEWORK)) terms.add("作业");
        if (rule.kinds().contains(Kind.EVENT)) terms.add("报名");
        if (rule.kinds().contains(Kind.REFERENCE)) terms.add("资料");
        if (terms.isEmpty()) terms.add("群公告");
        return new Plan(scopeOf(rule, course), terms.stream().limit(4).toList(), usedModel, configured && !usedModel ? now + MODEL_RETRY : 0);
    }

    static Scan sync(DesktopModel model, Channel channel, Rule rule, String course, ZoneId zone, Saved saved,
                     HomeworkPatterns.Rules learned, boolean automatic) throws Exception {
        Plan plan = plan(model, channel, rule, course, saved.plan(), System.currentTimeMillis());
        LocalDate today = LocalDate.now(zone);
        LocalDate homeworkSince = today.minusMonths(4);
        boolean homeworkOnly = rule.kinds().size() == 1 && rule.kinds().contains(Kind.HOMEWORK);
        String searchSince = homeworkOnly ? homeworkSince.toString() : "all";
        String commandName = channel == Channel.QQ ? "qq-history" : "wechat-history";
        String protocol = channel.name();
        var command = new ArrayList<>(List.of(commandName, automatic ? "auto" : "manual", today.toString(), searchSince));
        if (channel == Channel.QQ) command.add(homeworkOnly ? course : "");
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
                if (fields[0].equals(protocol + "_MSG") && fields.length == 4 && line.length() < 60_000) {
                    Input input = message(fields, channel, rule, course, zone, homeworkSince, learned);
                    if (input != null) messages.add(input);
                } else if (fields[0].equals(protocol + "_DONE") && fields.length == 4) {
                    groups = Integer.parseInt(fields[1]);
                    partial = !fields[3].equals("0");
                    state = "DONE";
                } else if (fields[0].equals(protocol + "_STATE") && fields.length == 2) {
                    state = fields[1];
                }
            }
        } finally {
            if (capture.isAlive()) capture.destroy();
        }
        return new Scan(List.copyOf(messages), groups, partial, state, plan);
    }

    static Input message(String[] fields, Channel channel, Rule rule, String course, ZoneId zone, LocalDate homeworkSince,
                         HomeworkPatterns.Rules learned) {
        try {
            String origin = text(fields[1]).strip();
            String body = text(fields[3]).strip();
            if (origin.isBlank() || origin.length() > 200 || body.isBlank() || body.length() > 12_000) return null;
            LocalDateTime sentAt = LocalDateTime.parse(text(fields[2]));
            long received = sentAt.atZone(zone).toInstant().toEpochMilli();
            var candidate = Intake.parse(channel.source, origin, body, received, zone, null);
            boolean learnedNotice = learned.recognizes(body) && !question(body);
            if (candidate == null && learnedNotice) candidate = Intake.parse(channel.source, origin, body, received, zone, Kind.HOMEWORK);
            if (candidate == null || !rule.accepts(channel.source, candidate.kind(), origin, body)) return null;
            if (candidate.kind() == Kind.HOMEWORK && (sentAt.toLocalDate().isBefore(homeworkSince)
                    || (!homeworkNotice(body) && !learnedNotice) || !groupMatchesCourse(channel, origin, course))) return null;
            return new Input(channel, origin, body, received, candidate.kind(), false,
                    evidenceKey(channel == Channel.QQ ? "qq-history" : "wechat-copy", origin, body, received));
        } catch (DateTimeException | IllegalArgumentException malformed) {
            return null;
        }
    }

    static boolean homeworkNotice(String body) {
        return ANNOUNCEMENT.matcher(body).find() && (!QUESTION.matcher(body).find() || EXPLICIT_ASSIGNMENT.matcher(body).find());
    }

    static boolean question(String body) { return QUESTION.matcher(body).find(); }

    static String evidenceKey(String protocol, String origin, String body, long time) {
        return protocol + ':' + origin.replaceAll("\\s+", "") + '\n' + time + '\n' + body.replaceAll("\\s+", "");
    }

    static boolean groupMatchesCourse(Channel channel, String origin, String course) {
        return channel != Channel.QQ || course.isBlank() || groupKey(origin).contains(groupKey(course));
    }

    private static String groupKey(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("(?U)\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String text(String base64) { return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8); }
}
