package app.easyddl.core;

import app.easyddl.core.Intake.Kind;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
    static final String SIGNUP_LABEL = "(?:请\\s*)?(?:(?:点此|点击(?:此处|这里)?)\\s*)?(?:在线|线上|本次|活动)?(?:报名|登记|注册)(?:入口|链接|表单|地址|网址|页面|表)?";
    private static final Pattern SIGNUP_ANCHOR = Pattern.compile(SIGNUP_LABEL);

    public enum Status {
        OPEN(""), RESCHEDULED("已改期"), REOPENED("已恢复报名"), CANCELLED("已取消"), SOURCE_MISSING("日历未显示"),
        DEADLINE_PENDING("新截止待公布");
        public final String label;
        Status(String label) { this.label = label; }
        public boolean sourceClosed() { return this == CANCELLED || this == SOURCE_MISSING; }
        public boolean awaitingDeadline() { return this == DEADLINE_PENDING; }
    }

    private enum Signal { NONE, CHANGED, CANCEL, REOPEN, WITHDRAW_DEADLINE }

    public record CalendarSlot(LocalDate day, int sequence, String sourceKey, String seriesKey, long missingSince) {
        public CalendarSlot(LocalDate day, int sequence) { this(day, sequence, "", "", 0); }
    }

    public record RetainedDateClock(String clock, ZoneId zone) {
        Long resolve(LocalDate day) {
            if (day == null) return null;
            long reference = day.atStartOfDay(zone).toInstant().toEpochMilli();
            return Intake.deadline(day + " " + clock, reference, zone);
        }
    }

    public record Article(Intake.Candidate candidate, String headline, String signup, Status noticeStatus, CalendarSlot calendar,
                          LocalDate deadlineDay, RetainedDateClock retainedClock) {
        public Article(Intake.Candidate candidate, String headline, String signup, Status noticeStatus, CalendarSlot calendar) {
            this(candidate, headline, signup, noticeStatus, calendar, null, null);
        }
        public Article(Intake.Candidate candidate, String headline, String signup, Status noticeStatus) {
            this(candidate, headline, signup, noticeStatus, null);
        }
        public Article(Intake.Candidate candidate, String headline) { this(candidate, headline, null); }
        public Article(Intake.Candidate candidate, String headline, String signup) { this(candidate, headline, signup, Status.OPEN); }
    }

    public record Feed(String reference, String publisher, boolean dated, Article article) {
        public Feed(String reference, String publisher, boolean dated) { this(reference, publisher, dated, null); }
    }

    public record State(String reference, String publisher, long decidedAt, Status status, boolean articleDecision, CalendarSlot calendar,
                        LocalDate deadlineDay) {
        public static final State EMPTY = new State("", "", 0, Status.OPEN);

        public State(String reference, String publisher, long decidedAt, Status status) { this(reference, publisher, decidedAt, status, false); }
        public State(String reference, String publisher, long decidedAt, Status status, boolean articleDecision) {
            this(reference, publisher, decidedAt, status, articleDecision, null);
        }
        public State(String reference, String publisher, long decidedAt, Status status, boolean articleDecision, CalendarSlot calendar) {
            this(reference, publisher, decidedAt, status, articleDecision, calendar, null);
        }

        public String encode() {
            if (equals(EMPTY)) return "";
            String detail = articleDecision ? "\tarticle" : "";
            if (deadlineDay != null) detail = "\tarticle-day:" + deadlineDay;
            if (calendar != null) {
                detail = "\tcalendar:" + calendar.sequence + ":" + (calendar.day == null ? "" : calendar.day);
                if (!calendar.sourceKey.isEmpty()) detail += ":" + calendar.sourceKey + ":" + calendar.seriesKey + ":" + calendar.missingSince;
            }
            return reference + '\t' + publisher + '\t' + decidedAt + detail + '\t' + status.name();
        }

        public static State decode(String encoded) {
            if (encoded == null || encoded.isEmpty()) return EMPTY;
            String[] fields = encoded.split("\t", -1);
            boolean dayOnly = fields.length == 5 && fields[3].startsWith("article-day:");
            boolean article = dayOnly || fields.length == 5 && fields[3].equals("article");
            boolean schedule = fields.length == 5 && fields[3].startsWith("calendar:");
            if (fields.length != 4 && !article && !schedule) return EMPTY;
            try {
                CalendarSlot calendar = null;
                if (schedule) {
                    var parts = fields[3].split(":", -1);
                    if (parts.length != 3 && parts.length != 6) return EMPTY;
                    var day = parts[2].isEmpty() ? null : LocalDate.parse(parts[2]);
                    int sequence = Integer.parseInt(parts[1]);
                    calendar = parts.length == 3 ? new CalendarSlot(day, sequence)
                            : new CalendarSlot(day, sequence, parts[3], parts[4], Long.parseLong(parts[5]));
                }
                LocalDate deadlineDay = dayOnly ? LocalDate.parse(fields[3].substring("article-day:".length())) : null;
                return new State(fields[0], fields[1], Long.parseLong(fields[2]), Status.valueOf(fields[fields.length - 1]), article, calendar, deadlineDay);
            } catch (RuntimeException invalid) { return EMPTY; }
        }

        public LocalDate allDay() { return calendar == null ? null : calendar.day; }

        public HomeworkDates.Date dateOnlyDeadline() { return deadlineDay == null ? null : new HomeworkDates.Date(deadlineDay, null, false); }

        public boolean matches(Feed feed) {
            return feed != null && !reference.isEmpty() && reference.equals(feed.reference);
        }
    }

    public record Item(Long due, String link, boolean done, boolean attention, Long completedAt, State state) {
        public boolean replacedClock(Item previous) {
            return previous != null && due == null && (state.status.awaitingDeadline() && !previous.state.status.awaitingDeadline()
                    || state.deadlineDay != null && !state.deadlineDay.equals(previous.state.deadlineDay));
        }
    }
    public record Outcome(Item item, boolean alert) {}

    private GeneralItems() {}

    public static boolean supported(Kind kind) { return kind == Kind.EVENT || kind == Kind.REFERENCE || kind == Kind.SCHEDULE; }

    public static boolean calendar(Feed feed) { return feed != null && feed.article != null && feed.article.calendar != null; }

    public static boolean schedulePublication(Feed feed) {
        return feed != null && feed.article != null && !calendar(feed) && feed.article.candidate.kind() == Kind.SCHEDULE
                && feed.dated && !feed.reference.isEmpty() && !feed.publisher.isEmpty();
    }

    public static boolean refreshCalendarEvidence(State state, Feed feed) {
        if (!calendar(feed) || state.calendar == null || !state.matches(feed) || !state.publisher.equals(feed.publisher)) return false;
        var slot = state.calendar;
        return slot.sourceKey.isEmpty() || slot.missingSince != 0;
    }

    public static boolean refreshEventDateEvidence(State state, Feed feed) {
        return feed != null && feed.dated && feed.article != null && feed.article.candidate.kind() == Kind.EVENT
                && feed.article.deadlineDay != null && feed.article.noticeStatus == Status.OPEN && !state.articleDecision
                && state.matches(feed) && (state.publisher.isEmpty() || state.publisher.equals(feed.publisher));
    }

    static boolean announceEvent(String text, String link) {
        if (QUESTION.matcher(text).find()) return false;
        return NOTICE.matcher(text).find() || CANCEL.matcher(text).find() || REOPEN.matcher(text).find()
                || SIGNUP.matcher(text).find() && (link != null || text.contains("截止") || text.contains("截至"))
                || ACTIVITY.matcher(text).find() && (text.contains("改期") || text.contains("延期"));
    }

    public static boolean question(String text) { return QUESTION.matcher(text).find(); }

    static boolean openingNotice(String text) {
        return !question(text) && !CANCEL.matcher(text).find() && !REOPEN.matcher(text).find();
    }

    static boolean signupAnchor(String label) { return SIGNUP_ANCHOR.matcher(Intake.normalize(label)).matches(); }

    static String signupKey(String address) {
        URI uri = https(address);
        if (uri == null || uri.getRawPath().matches("(?i).+\\.(?:pdf|docx?|xlsx?|pptx?|zip|rar|png|jpe?g)$")) return null;
        String key = linkKey(address);
        if (key == null) return null;
        // Bare reusable form and sign-in pages do not identify an event.
        String path = uri.getRawPath();
        return key.contains("?") || key.contains("#") || path.matches(".*/[^/]+/[^/]+/?$")
                || path.matches("(?i).*[0-9].*") ? key : null;
    }

    public static String articleSignup(Feed feed) {
        return feed == null || feed.article == null ? null : feed.article.signup;
    }

    public static boolean topicArticle(Feed feed) {
        return feed != null && feed.article != null && feed.article.candidate.kind() == Kind.OTHER;
    }

    public static boolean sameAnnouncement(State state, String savedLink, Feed feed, String incomingLink) {
        String address = linkKey(incomingLink);
        return address != null && state.matches(feed) && address.equals(linkKey(savedLink));
    }

    public static boolean canJoinSignup(Item item, Long due) {
        return item.state.reference.isEmpty() && item.state.publisher.isEmpty()
                && !unconfirmedDeadlineConflict(item, due);
    }

    public static boolean unconfirmedDeadlineConflict(Item item, Long due) {
        return item.state.publisher.isEmpty() && item.due != null && due != null && !item.due.equals(due);
    }

    public static Item combineEvidence(Item published, Item forwarded) {
        if (published == null) return forwarded;
        boolean publisherWithholdsClock = published.state.status.awaitingDeadline() || published.state.deadlineDay != null;
        Long due = publisherWithholdsClock ? null : published.due == null ? forwarded.due : published.due;
        boolean done = published.done || forwarded.done;
        Long completed = published.completedAt == null ? forwarded.completedAt : published.completedAt;
        boolean attention = published.attention || !publisherWithholdsClock && !done && published.due == null && forwarded.attention;
        return new Item(due, published.link, done, attention, completed, published.state);
    }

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
        if (notice.kind() == Kind.SCHEDULE) {
            if (calendar(feed)) return calendar(before, notice, feed, received, now);
            if (before.state.calendar != null) return new Outcome(before, false);
            if (schedulePublication(feed)) return publishedSchedule(before, notice, feed, received, now);
            return result(before.due == null ? notice.due() : before.due, before.link == null ? notice.link() : before.link,
                    before.done, before.attention, before.completedAt, before.state, false);
        }
        if (notice.kind() == Kind.REFERENCE || notice.kind() == Kind.OTHER) return collection(before, notice, feed, received, now);
        State state = before.state;
        String reference = state.reference;
        boolean direct = feed != null && feed.dated && !feed.publisher.isEmpty();
        Article article = feed == null ? null : feed.article();
        boolean revision = direct && article != null;
        LocalDate announcedDay = revision ? article.deadlineDay : null;
        Long announcedTime = notice.due();
        if (revision && article.retainedClock != null) {
            announcedTime = article.retainedClock.resolve(state.deadlineDay);
            if (announcedTime == null) return new Outcome(before, false);
        }
        if (reference.isEmpty() && feed != null || direct && !revision && state.publisher.isEmpty()) reference = feed.reference;
        String link = before.link == null ? notice.link() : before.link;
        String signup = articleSignup(feed);
        Signal signal = article != null && article.noticeStatus() == Status.CANCELLED ? Signal.CANCEL
                : article != null && article.noticeStatus() == Status.REOPENED ? Signal.REOPEN
                : revision && article.noticeStatus() == Status.DEADLINE_PENDING ? Signal.WITHDRAW_DEADLINE
                : signal(notice, article == null ? body : article.headline());
        // A newer feed timestamp doesn't turn a repeated summary into a publisher's deadline revision.
        if (state.articleDecision && !revision && signal != Signal.CANCEL && !(state.status == Status.CANCELLED && signal == Signal.REOPEN)) {
            return new Outcome(before, false);
        }
        boolean incomplete = state.status.awaitingDeadline() || state.deadlineDay != null;
        if (incomplete && signal != Signal.CANCEL && signal != Signal.REOPEN && signal != Signal.WITHDRAW_DEADLINE
                && announcedTime == null && announcedDay == null) return new Outcome(before, false);
        boolean sameReference = state.matches(feed);
        boolean ownFeed = sameReference && !state.publisher.isEmpty();
        boolean authoritative = feed != null && feed.dated && (direct || ownFeed)
                && (state.publisher.isEmpty() || ownFeed || state.publisher.equals(feed.publisher))
                && (!revision || (state.reference.isEmpty() || sameReference)
                    && (state.publisher.isEmpty() || state.publisher.equals(feed.publisher)));
        boolean firstPublisher = authoritative && state.publisher.isEmpty();
        boolean fresh = firstPublisher || state.decidedAt == 0 || received > state.decidedAt;
        // The actual article can clarify a preview of the same revision, once.
        boolean sameTimePreview = received == state.decidedAt && !state.articleDecision;
        boolean corroborates = signal == Signal.CANCEL || signal == Signal.NONE && notice.due() != null && Objects.equals(before.due, notice.due());
        boolean settle = authoritative && (fresh || sameTimePreview && (revision ? ownFeed : corroborates));
        if (!settle) {
            if (signup != null && !revision && !state.articleDecision && (state.publisher.isEmpty() || ownFeed && received >= state.decidedAt)) link = signup;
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
                    new State(reference, state.publisher, decidedAt, state.status, state.articleDecision, null, state.deadlineDay), false);
        }

        String publisher = direct ? feed.publisher : state.publisher;
        Status status = state.status;
        Long due = before.due;
        LocalDate deadlineDay = state.deadlineDay;
        boolean done = before.done;
        Long completed = before.completedAt;
        boolean attention = before.attention;
        boolean alert = false;
        if (signup != null) link = signup;
        else if (notice.link() != null && (before.link == null || !revision && !state.articleDecision
                || signal == Signal.REOPEN && status == Status.CANCELLED)) link = notice.link();
        if (signal == Signal.CANCEL) {
            if (status != Status.CANCELLED) completed = done && completed != null ? completed : Math.min(now, received);
            status = Status.CANCELLED;
            done = true;
            attention = false;
        } else if (status == Status.CANCELLED && signal != Signal.REOPEN) {
            // The publisher must explicitly reopen a cancelled event.
            link = before.link;
        } else if (signal == Signal.WITHDRAW_DEADLINE) {
            status = Status.DEADLINE_PENDING;
            due = null;
            deadlineDay = null;
            attention = false;
        } else if (signal == Signal.REOPEN) {
            if (status == Status.CANCELLED || status != Status.REOPENED && before.done
                    || announcedDay != null && !announcedDay.equals(deadlineDay)
                    || (status != Status.REOPENED || revision && announcedTime != null) && !Objects.equals(due, announcedTime)) {
                status = Status.REOPENED;
                due = announcedTime;
                deadlineDay = announcedDay;
                alert = previous != null && (due == null || due > now);
                if (alert) { done = false; completed = null; }
            }
            attention = false;
        } else if (announcedDay != null || incomplete && announcedTime != null) {
            boolean changed = status.awaitingDeadline() || !Objects.equals(deadlineDay, announcedDay) || !Objects.equals(due, announcedTime);
            if (changed && (incomplete || due != null)) status = Status.RESCHEDULED;
            due = announcedTime;
            deadlineDay = announcedDay;
            alert = changed && !done && due != null && due > now;
            attention = false;
        } else if (announcedTime != null) {
            boolean changed = due != null && !due.equals(announcedTime);
            due = announcedTime;
            attention = false;
            if (changed && (!firstPublisher || signal == Signal.CHANGED || revision && sameReference)) {
                status = Status.RESCHEDULED;
                alert = due > now;
                if (alert) { done = false; completed = null; }
            }
        } else if (signal == Signal.CHANGED && !done) attention = true;
        return result(due, link, done, attention, completed,
                new State(reference, publisher, firstPublisher ? received : Math.max(received, state.decidedAt), status,
                        revision || state.articleDecision, null, deadlineDay), alert);
    }

    private static Outcome publishedSchedule(Item before, Intake.Candidate notice, Feed feed, long received, long now) {
        var prior = before.state;
        if (!prior.reference.isEmpty() && (!prior.matches(feed) || !prior.publisher.equals(feed.publisher) || received <= prior.decidedAt)) {
            return new Outcome(before, false);
        }
        boolean cancelled = feed.article.noticeStatus == Status.CANCELLED;
        if (cancelled) {
            Long completed = before.completedAt == null ? Math.min(now, received) : before.completedAt;
            return result(before.due, before.link, true, false, completed,
                    new State(feed.reference, feed.publisher, received, Status.CANCELLED, true), false);
        }
        if (notice.due() == null) return new Outcome(before, false);
        boolean moved = before.due != null && !before.due.equals(notice.due());
        boolean reopened = prior.status == Status.CANCELLED;
        boolean alert = (moved || reopened) && notice.due() > now;
        var status = reopened ? Status.REOPENED : moved ? Status.RESCHEDULED : prior.status;
        return result(notice.due(), notice.link(), before.done && !alert, false, alert ? null : before.completedAt,
                new State(feed.reference, feed.publisher, received, status, true), alert);
    }

    private static Outcome collection(Item before, Intake.Candidate notice, Feed feed, long received, long now) {
        var prior = before.state;
        String link = before.link == null ? notice.link() : before.link;
        String canonical = linkKey(notice.link());
        boolean samePage = feed != null && !feed.reference.isEmpty() && canonical != null && canonical.equals(linkKey(link))
                && (prior.reference.isEmpty() || prior.matches(feed));
        boolean official = samePage && feed.dated && !feed.publisher.isEmpty() && feed.publisher.equals(origin(link))
                && (prior.publisher.isEmpty() || prior.publisher.equals(feed.publisher));
        String reference = samePage ? feed.reference : prior.reference;
        if (official && feed.article != null && (!prior.articleDecision || received > prior.decidedAt)) {
            boolean withdrawn = feed.article.noticeStatus.awaitingDeadline();
            LocalDate announcedDay = feed.article.deadlineDay;
            Long due = feed.article.retainedClock == null ? notice.due() : feed.article.retainedClock.resolve(prior.deadlineDay);
            if (withdrawn || due != null || announcedDay != null) {
                boolean hadTime = before.due != null || prior.status.awaitingDeadline() || prior.deadlineDay != null;
                boolean changed = !withdrawn && hadTime && (prior.status.awaitingDeadline()
                        || !Objects.equals(before.due, due) || !Objects.equals(prior.deadlineDay, announcedDay));
                Status status = withdrawn ? Status.DEADLINE_PENDING : changed ? Status.RESCHEDULED : prior.status;
                return result(due, notice.link(), before.done, false, before.completedAt,
                        new State(reference, feed.publisher, received, status, true, null, announcedDay), changed && !before.done && due != null && due > now);
            }
        }
        if (prior.articleDecision) return new Outcome(before, false);
        Long due = before.due;
        if (samePage && notice.due() != null && (due == null || notice.kind() == Kind.OTHER && feed.article != null)) due = notice.due();
        String publisher = official ? feed.publisher : prior.publisher;
        return result(due, link, before.done, before.attention, before.completedAt,
                new State(reference, publisher, prior.decidedAt, prior.status), false);
    }

    private static Outcome calendar(Item before, Intake.Candidate notice, Feed feed, long received, long now) {
        var prior = before.state;
        var slot = feed.article.calendar;
        boolean cancelled = feed.article.noticeStatus == Status.CANCELLED;
        boolean previouslyCancelled = prior.status == Status.CANCELLED;
        boolean wasMissing = prior.status == Status.SOURCE_MISSING;
        if (prior.calendar != null) {
            if (!prior.matches(feed) || !prior.publisher.equals(feed.publisher)
                    || slot.sequence < prior.calendar.sequence || slot.sequence == prior.calendar.sequence
                    && (received < prior.decidedAt || received == prior.decidedAt && previouslyCancelled && !cancelled)) return new Outcome(before, false);
        }
        if (cancelled) {
            Long completed = before.completedAt == null ? Math.min(now, received) : before.completedAt;
            return result(before.due, before.link, true, false, completed,
                    new State(feed.reference, feed.publisher, received, Status.CANCELLED, false, prior.calendar == null ? slot
                            : new CalendarSlot(prior.calendar.day, slot.sequence, slot.sourceKey, slot.seriesKey, 0)), false);
        }
        boolean moved = prior.calendar != null && (!Objects.equals(slot.day, prior.calendar.day)
                || slot.day == null && !Objects.equals(before.due, notice.due()));
        boolean future = slot.day != null ? slot.day.isAfter(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate())
                : notice.due() != null && notice.due() > now;
        boolean alert = future && (moved || previouslyCancelled);
        boolean resume = alert || future && wasMissing;
        Status state = previouslyCancelled || wasMissing ? Status.REOPENED : alert ? Status.RESCHEDULED : prior.status;
        return result(notice.due(), notice.link(), before.done && !resume, false, resume ? null : before.completedAt,
                new State(feed.reference, feed.publisher, received, state, false, slot), alert);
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
