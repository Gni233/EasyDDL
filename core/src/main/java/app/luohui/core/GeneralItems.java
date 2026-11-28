package app.luohui.core;

import app.luohui.core.Intake.Kind;

import java.net.URI;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

public final class GeneralItems {
    private static final Pattern TRACKING =
            Pattern.compile("utm_(?:source|medium|campaign|term|content|id|source_platform|creative_format|marketing_tactic)|gclid|fbclid|msclkid");
    private static final Pattern SIGNUP = Pattern.compile("报名|报满|招募|名额|注册截止");
    private static final Pattern ACTIVITY = Pattern.compile("活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课");
    private static final Pattern CANCEL = Pattern.compile("(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课)(?:已|已经|现已|确认|决定|将)?取消(?!方式|规则|条件|报名|按钮|说明|申请|权限|吗)|取消(?:本次|此次|本场)(?:活动|讲座|比赛|会议|论坛)");
    private static final Pattern REOPEN = Pattern.compile("恢复报名|重新开放报名|重新开始报名|报名重新开放");
    private static final Pattern QUESTION = Pattern.compile("请问|我想问|问一下|有人知道|是否(?:已经|还可以|能)?报名|还能报名吗|怎么报名|如何取消报名");
    private static final Pattern CONDITIONAL = Pattern.compile("(?:如果|若|如遇|是否|可能|一旦|暂未).{0,12}(?:取消|恢复报名|重新开放报名)");
    private static final Pattern NOTICE = Pattern.compile("报名(?:已|现已)?(?:开放|开始|启动|入口|链接|截止|时间)|请.{0,12}报名|招募|名额|注册截止");

    public enum Status {
        OPEN(""), RESCHEDULED("已改期"), REOPENED("已恢复报名"), CANCELLED("已取消");
        public final String label;
        Status(String label) { this.label = label; }
    }

    private enum Signal { NONE, CHANGED, CANCEL, REOPEN }

    public record Article(Intake.Candidate candidate, String headline) {}

    public record Feed(String reference, String publisher, boolean dated, Article article) {
        public Feed(String reference, String publisher, boolean dated) { this(reference, publisher, dated, null); }
    }

    public record State(String reference, String publisher, long decidedAt, Status status) {
        public static final State EMPTY = new State("", "", 0, Status.OPEN);

        public String encode() {
            return equals(EMPTY) ? "" : reference + '\t' + publisher + '\t' + decidedAt + '\t' + status.name();
        }

        public static State decode(String encoded) {
            if (encoded == null || encoded.isEmpty()) return EMPTY;
            String[] fields = encoded.split("\t", -1);
            if (fields.length != 4) return EMPTY;
            try { return new State(fields[0], fields[1], Long.parseLong(fields[2]), Status.valueOf(fields[3])); }
            catch (IllegalArgumentException invalid) { return EMPTY; }
        }

        public boolean matches(Feed feed) {
            return feed != null && !reference.isEmpty() && reference.equals(feed.reference);
        }
    }

    public record Item(Long due, String link, boolean done, boolean attention, Long completedAt, State state) {}
    public record Outcome(Item item, boolean alert) {}

    private GeneralItems() {}

    public static boolean supported(Kind kind) { return kind == Kind.EVENT || kind == Kind.REFERENCE; }

    static boolean announceEvent(String text, String link) {
        if (QUESTION.matcher(text).find()) return false;
        return NOTICE.matcher(text).find() || CANCEL.matcher(text).find() || REOPEN.matcher(text).find()
                || SIGNUP.matcher(text).find() && (link != null || text.contains("截止") || text.contains("截至"))
                || ACTIVITY.matcher(text).find() && (text.contains("改期") || text.contains("延期"));
    }

    public static boolean question(String text) { return QUESTION.matcher(text).find(); }

    public static String origin(String address) {
        URI uri = https(address);
        if (uri == null) return "";
        int port = uri.getPort();
        return "https://" + uri.getHost().toLowerCase(Locale.ROOT) + (port == 443 || port < 0 ? "" : ":" + port);
    }

    public static String linkKey(String address) {
        URI uri = https(address);
        if (uri == null) return null;
        var parameters = new ArrayList<String>();
        if (uri.getRawQuery() != null) for (String argument : uri.getRawQuery().split("&", -1)) {
            int separator = argument.indexOf('=');
            String name = separator < 0 ? argument : argument.substring(0, separator);
            if (!TRACKING.matcher(name.toLowerCase(Locale.ROOT)).matches()) parameters.add(argument);
        }
        String path = uri.getRawPath();
        String query = String.join("&", parameters);
        String fragment = uri.getRawFragment();
        if ((path.isEmpty() || path.equals("/")) && query.isEmpty() && (fragment == null || fragment.isEmpty())) return null;
        return origin(address) + (path.isEmpty() ? "/" : path) + (query.isEmpty() ? "" : "?" + query)
                + (fragment == null || fragment.isEmpty() ? "" : "#" + fragment);
    }

    private static URI https(String address) {
        if (address == null || address.length() > 4096) return null;
        try {
            URI uri = URI.create(address);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null ? uri : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }

    public static Outcome apply(Item previous, Intake.Candidate notice, String body, Feed feed, long received, long now) {
        Item before = previous == null ? new Item(null, null, false, false, null, State.EMPTY) : previous;
        State state = before.state;
        String reference = state.reference;
        boolean direct = feed != null && feed.dated && !feed.publisher.isEmpty();
        if (reference.isEmpty() && feed != null || direct && state.publisher.isEmpty()) reference = feed.reference;
        String link = before.link == null ? notice.link() : before.link;
        if (notice.kind() == Kind.REFERENCE) {
            if (direct && notice.link() != null && (state.publisher.isEmpty() || state.publisher.equals(feed.publisher) && received > state.decidedAt)) {
                return result(before.due, notice.link(), before.done, before.attention, before.completedAt,
                        new State(reference, feed.publisher, received, Status.OPEN), false);
            }
            return result(before.due, link, before.done, before.attention, before.completedAt,
                    new State(reference, state.publisher, state.decidedAt, state.status), false);
        }

        Signal signal = signal(notice, feed != null && feed.article() != null ? feed.article().headline() : body);
        boolean ownFeed = feed != null && state.matches(feed) && !state.publisher.isEmpty();
        boolean authoritative = feed != null && feed.dated && (direct || ownFeed)
                && (state.publisher.isEmpty() || ownFeed || state.publisher.equals(feed.publisher));
        boolean firstPublisher = authoritative && state.publisher.isEmpty();
        boolean fresh = firstPublisher || state.decidedAt == 0 || received > state.decidedAt;
        // On equal timestamps, only a corroborating deadline or an explicit cancellation can settle the earlier state.
        boolean sameTime = received == state.decidedAt;
        boolean settle = authoritative && (fresh || sameTime && (signal == Signal.CANCEL
                || signal == Signal.NONE && notice.due() != null && Objects.equals(before.due, notice.due())));
        if (!settle) {
            boolean newProvisional = state.publisher.isEmpty() && fresh;
            Long due = before.due;
            boolean attention = before.attention;
            long decidedAt = state.decidedAt;
            if (newProvisional && !before.done) {
                if (signal == Signal.NONE && notice.due() != null && due == null) {
                    due = notice.due();
                    decidedAt = received;
                } else if (signal != Signal.NONE || due != null && notice.due() != null && !due.equals(notice.due())) {
                    attention = true;
                    decidedAt = received;
                }
            }
            return result(due, link, before.done, attention, before.completedAt,
                    new State(reference, state.publisher, decidedAt, state.status), false);
        }

        String publisher = direct ? feed.publisher : state.publisher;
        Status status = state.status;
        Long due = before.due;
        boolean done = before.done;
        Long completed = before.completedAt;
        boolean attention = before.attention;
        boolean alert = false;
        if (notice.link() != null) link = notice.link();
        if (signal == Signal.CANCEL) {
            if (status != Status.CANCELLED) completed = done && completed != null ? completed : Math.min(now, received);
            status = Status.CANCELLED;
            done = true;
            attention = false;
        } else if (status == Status.CANCELLED && signal != Signal.REOPEN) {
            // The publisher must explicitly reopen a cancelled event.
            link = before.link;
        } else if (signal == Signal.REOPEN) {
            if (status == Status.CANCELLED || status != Status.REOPENED && (before.done || !Objects.equals(due, notice.due()))) {
                status = Status.REOPENED;
                due = notice.due();
                alert = previous != null && (due == null || due > now);
                if (alert) { done = false; completed = null; }
            }
            attention = false;
        } else if (notice.due() != null) {
            boolean changed = due != null && !due.equals(notice.due());
            due = notice.due();
            attention = false;
            if (changed && (!firstPublisher || signal == Signal.CHANGED)) {
                status = Status.RESCHEDULED;
                alert = due > now;
                if (alert) { done = false; completed = null; }
            }
        } else if (signal == Signal.CHANGED && !done) attention = true;
        return result(due, link, done, attention, completed,
                new State(reference, publisher, firstPublisher ? received : Math.max(received, state.decidedAt), status), alert);
    }

    private static Outcome result(Long due, String link, boolean done, boolean attention, Long completed, State state, boolean alert) {
        return new Outcome(new Item(due, link, done, attention, completed, state), alert);
    }

    private static Signal signal(Intake.Candidate notice, String body) {
        String text = Intake.normalize(FeedReader.withoutLinks(body));
        if (question(text) || CONDITIONAL.matcher(text).find()) return Signal.NONE;
        if (CANCEL.matcher(text).find()) return Signal.CANCEL;
        if (REOPEN.matcher(text).find()) return Signal.REOPEN;
        return notice.isChange() ? Signal.CHANGED : Signal.NONE;
    }
}
