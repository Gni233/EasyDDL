package app.easyddl.core;

import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

public final class SignupMatch {
    public static final int MAX_PEERS = 200;
    private static final Pattern URL = Pattern.compile("(?i)[a-z][a-z0-9+.-]*://|\\bwww\\.");
    private static final Pattern PREFIX = Pattern.compile("^(?:【(?:报名|报名通知|活动报名)】|(?:报名通知|开始报名|活动报名)\\s*:)\\s*");
    private static final Pattern SUFFIX = Pattern.compile("[\\s:!。]*(?:的?报名(?:通知|公告|已?开始|已?开放)?|开始报名|开放报名)[\\s:!。]*$");
    private static final Pattern HEADLINE_BREAK = Pattern.compile("\\R+|[，,。；;！!]\\s*(?=(?:报名|登记|注册|申报|申请)(?:截止|截至|时间|期限))");
    private static final Pattern NON_NAME = Pattern.compile("[^\\p{L}\\p{N}]");
    private static final Pattern GENERIC = Pattern.compile("^(?:本次|本场|此次|今日|今天|明天)?(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课|项目|活动通知)$");

    public record Key(String title, long deadline) {}
    public record Published(Key key, String form) {}

    private SignupMatch() {}

    public static boolean acceptsPublication(GeneralItems.Item existing, GeneralItems.Feed feed, Published published) {
        return existing == null || !existing.attention() && existing.state().status() == GeneralItems.Status.OPEN
                && (existing.state().reference().isEmpty() || existing.state().matches(feed))
                && (existing.due() == null || existing.due() == published.key().deadline());
    }

    public static Key forwarded(String body, Long deadline, String link, long observedAt, ZoneId zone) {
        if (deadline == null || link != null || URL.matcher(body).find() || deadline < observedAt) return null;
        String text = Intake.normalize(body);
        if (text.indexOf('?') >= 0 || !GeneralItems.openingNotice(text) || !GeneralItems.announceEvent(text, null)) return null;
        String[] lines = HEADLINE_BREAK.split(body.strip(), 2);
        if (lines.length == 2 && PREFIX.matcher(Intake.normalize(lines[0])).matches()) lines = HEADLINE_BREAK.split(lines[1], 2);
        if (lines.length != 2) return null;
        return key(lines[0], lines[1], deadline, observedAt, zone);
    }

    public static Published incoming(GeneralItems.Feed feed, String body, long observedAt, ZoneId zone) {
        if (feed == null || feed.reference().isEmpty() || feed.article() == null || feed.article().noticeStatus() != GeneralItems.Status.OPEN) return null;
        var article = feed.article();
        var candidate = article.candidate();
        if (candidate.kind() != Intake.Kind.EVENT || candidate.isChange()) return null;
        String form = GeneralItems.signupKey(article.signup());
        if (form == null) return null;
        var proof = publication(body, candidate.link(), candidate.due(), observedAt, zone);
        return proof != null && form.equals(proof.form()) ? proof : null;
    }

    public static Published stored(String origin, String body, String link, Long due, long observedAt, ZoneId zone) {
        // Only article inspection emits this origin and the original article URL on its own line.
        return inspected(origin) ? publication(body, link, due, observedAt, zone) : null;
    }

    public static boolean inspected(String origin) { return origin.endsWith(AnnouncementDetails.ARTICLE_SUFFIX); }

    public static Published learningPublication(String origin, String body, String link, Long due, long observedAt, ZoneId zone,
                                                GeneralItems.State state, String action) {
        if (state.status() != GeneralItems.Status.OPEN || state.reference().isEmpty() || state.publisher().isEmpty()
                || !state.publisher().equals(GeneralItems.origin(link))) return null;
        var proof = stored(origin, body, link, due, observedAt, zone);
        return proof != null && proof.form() != null && proof.form().equals(GeneralItems.signupKey(action)) ? proof : null;
    }

    static boolean learningCopy(String original, Published proof) {
        var links = Intake.signupLinks(original);
        if (links.size() != 1 || !proof.form().equals(GeneralItems.signupKey(links.get(0)))) return false;
        var lines = HEADLINE_BREAK.split(original.strip(), 2);
        if (lines.length == 2 && PREFIX.matcher(Intake.normalize(lines[0])).matches()) lines = HEADLINE_BREAK.split(lines[1], 2);
        return lines.length == 2 && proof.key().title().equals(reviewTitle(lines[0]));
    }

    static Key linked(String body, String action, long observedAt, ZoneId zone) {
        String form = GeneralItems.signupKey(action);
        if (form == null) return null;
        var links = Intake.signupLinks(body);
        if (links.size() != 1 || !form.equals(GeneralItems.signupKey(links.get(0)))) return null;
        String[] lines = HEADLINE_BREAK.split(body.strip(), 2);
        if (lines.length == 2 && PREFIX.matcher(Intake.normalize(lines[0])).matches()) lines = HEADLINE_BREAK.split(lines[1], 2);
        return lines.length == 2 ? explicitKey(lines[0], lines[1], observedAt, zone) : null;
    }

    private static Published publication(String body, String articleLink, Long due, long observedAt, ZoneId zone) {
        String[] lines = body.split("\\R", 4);
        if (lines.length < 3 || GeneralItems.linkKey(articleLink) == null || !Objects.equals(lines[1], articleLink)) return null;
        boolean formLine = lines.length == 4 && lines[2].startsWith(AnnouncementDetails.FORM_LINE);
        String form = formLine ? GeneralItems.signupKey(lines[2].substring(AnnouncementDetails.FORM_LINE.length())) : null;
        String original = formLine ? lines[3] : lines[2] + (lines.length == 4 ? "\n" + lines[3] : "");
        var key = key(lines[0], original, due, observedAt, zone);
        return key == null ? null : new Published(key, form);
    }

    private static Key key(String headline, String original, Long expected, long observedAt, ZoneId zone) {
        if (expected == null || expected < observedAt) return null;
        var proof = explicitKey(headline, original, observedAt, zone);
        return proof != null && expected == proof.deadline() ? proof : null;
    }

    private static Key explicitKey(String headline, String original, long observedAt, ZoneId zone) {
        String title = PREFIX.matcher(Intake.normalize(headline)).replaceFirst("");
        if (!GeneralItems.openingNotice(title)) return null;
        title = distinctTitle(title);
        if (title == null) return null;
        List<String> lines = Arrays.asList(original.split("\\R+"));
        Long deadline = AnnouncementDetails.exactSignupCutoff(lines, observedAt, zone);
        return deadline == null || deadline < observedAt ? null : new Key(title, deadline);
    }

    static String reviewTitle(String headline) {
        return distinctTitle(PREFIX.matcher(Intake.normalize(headline)).replaceFirst(""));
    }

    private static String distinctTitle(String title) {
        if (title.indexOf('?') >= 0) return null;
        title = SUFFIX.matcher(title).replaceFirst("").strip();
        String name = NON_NAME.matcher(title).replaceAll("");
        if (title.length() > 120 || GENERIC.matcher(title).matches() || name.codePointCount(0, name.length()) < 5) return null;
        return title;
    }
}
