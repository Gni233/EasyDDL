package app.easyddl.core;

import app.easyddl.core.Intake.Kind;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;

import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AnnouncementDetails {
    static final String ARTICLE_SUFFIX = " · 公告正文";
    static final String SCHEDULE_SUFFIX = " · 日程正文";
    static final String FORM_LINE = "报名入口 ";
    private static final int MAX_TEXT = 8_500;
    private static final Pattern TITLE_PUNCTUATION = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final String VSB_BODY = "#vsb_content .v_news_content, [id^=vsb_content_] .v_news_content";
    private static final String ARTICLE_BODY = "[itemprop=articleBody], " + VSB_BODY;
    private static final String HEADINGS = "h1, h2, h3, h4, [itemprop=headline], .news_title";
    private static final Pattern YEAR = Pattern.compile("(?<!\\d)(\\d{2})年(?=\\s*\\d{1,2}月)");
    private static final Pattern EVENT_ACTION = Pattern.compile("报名|报名表|登记|注册|申报|申请");
    private static final Pattern HOMEWORK_ACTION = Pattern.compile("作业|提交|交(?:齐|上|至)?|上传");
    private static final Pattern MEETING_ENTRY = Pattern.compile("(?:请\\s*)?(?:点击(?:此处|这里)?\\s*)?(?:加入会议|进入会议|前往参会|(?:会议|参会)(?:入口|链接|地址))");
    private static final Pattern MEETING_CANCELLED = Pattern.compile("^(?:本次|本场|此次)(?:会议|活动|沟通会|例会|周会|组会|讲座|研讨会|答辩)(?:已|现已|将|决定)?取消(?:举办|召开|举行)?[。！.]?$");
    private static final Pattern REGISTRATION = Pattern.compile("报名|登记|注册");
    private static final Pattern REFERENCE_TOPIC = Pattern.compile("资料|文档|讲义|纪要|下载|附件|指南|手册");
    private static final String SECTION_NUMBER = "(?:(?:[一二三四五六七八九十0-9]+[.、)]|\\([一二三四五六七八九十0-9]+\\))\\s*)?";
    private static final Pattern EVENT_LABEL = Pattern.compile("^" + SECTION_NUMBER + "(?:新(?:的)?|调整后的)?"
            + "(?:报名|登记|注册|申报|申请)(?:时间|截止(?:时间|日期|日)?|截至|期限)");
    private static final String PREVIOUS = "^(?:原定的?|原来的?|原|旧的?|之前的?|此前的?)";
    private static final String EVENT_DEADLINE = "报名|登记|注册|申报|申请";
    private static final Pattern PREVIOUS_EVENT_TIME = Pattern.compile(PREVIOUS + "(?:" + EVENT_DEADLINE + ")(?:时间|截止|截至|期限)");
    private static final String COLLECTION = "(?:(?:资料|材料|文件|讲义|指南|手册|文档)(?:的)?)?(?:领取|下载|取件)"
            + "|(?:申请)?材料(?:的)?(?:提交|上传)|(?:业务)?办理|(?:意见)?反馈";
    private static final String DEADLINE_BOUND = "截止(?:时间|日期|时刻|日)?|截至|期限";
    private static final Pattern EVENT_CUTOFF = deadlineField(EVENT_DEADLINE);
    private static final Pattern CHAT_EVENT_CUTOFF = Pattern.compile(EVENT_CUTOFF.pattern() + "|^" + SECTION_NUMBER + "(?:" + DEADLINE_BOUND + ")");
    private static final Pattern COLLECTION_CUTOFF = deadlineField(COLLECTION);
    private static final Pattern PREVIOUS_COLLECTION = Pattern.compile(PREVIOUS + "(?:" + COLLECTION + ")");
    private static final Pattern DATE_EXPRESSION = Pattern.compile(HomeworkDates.DATE_EXPRESSION);
    private static final Pattern DATE_NOTE = Pattern.compile("\\s*\\((?:(?:周|星期)[一二三四五六日天]"
            + "|具体(?:的)?(?:时刻|时间)(?:将)?(?:另行(?:通知|公布)|待确认))\\)");
    private static final Pattern HOMEWORK_LABEL = Pattern.compile("^(?:[一二三四五六七八九十0-9]+[.、)）]\\s*)?(?:作业|提交|上传|交作业)(?:时间|截止(?:时间|日期)?|截至|期限)");
    private static final Pattern BOUND = Pattern.compile("截止(?:时间|日期)?(?!后|以后|之后)|截至|最晚|之前|以前|前(?!往|期)|之内");
    private static final Pattern UNCERTAIN = Pattern.compile("暂定|待定|预计|拟于|以.{0,10}(?:另行通知|为准)|示例");
    private static final Pattern LABEL_ONLY = Pattern.compile("[:：\\s]*$");
    private static final String UPDATE = "(?:(?:更新|最新通知|重要通知|活动变更)[:：]\\s*)?";
    private static final String THIS_EVENT = "(?:本次|本场|此次)(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课)";
    private static final String STATEMENT_END = "(?=$|[，。；！,!;\\s])";
    private static final Pattern CANCELLED = Pattern.compile("^" + UPDATE + THIS_EVENT + "(?:已|已经|现已|将|决定)?取消(?:举办|举行)?" + STATEMENT_END);
    private static final Pattern REOPENED = Pattern.compile("^" + UPDATE + "(?:" + THIS_EVENT + "\\s*)?(?:恢复报名|重新开放报名|报名(?:已|现已)?(?:重新开放|恢复))" + STATEMENT_END);
    private static final Pattern EVENT_PENDING = pendingPattern("报名|登记", true);
    private static final Pattern COLLECTION_PENDING = pendingPattern(COLLECTION, false);
    private static final Pattern EVENT_SAME_DATE = unchangedDate(EVENT_DEADLINE);
    private static final Pattern COLLECTION_SAME_DATE = unchangedDate(COLLECTION);
    private static final Pattern EVENT_CLOCK = cutoffClock(EVENT_DEADLINE);
    private static final Pattern COLLECTION_CLOCK = cutoffClock(COLLECTION);

    private AnnouncementDetails() {}

    static FeedReader.Entry read(Document document, FeedReader.Entry preview, Intake.Candidate base, ZoneId zone) {
        return read(document, preview, base, zone, null, System.currentTimeMillis());
    }

    static FeedReader.Entry read(Document document, FeedReader.Entry preview, Intake.Candidate base, ZoneId zone, Intake.Rule topicRule, long now) {
        return read(document, preview, base, zone, topicRule, false, now);
    }

    static FeedReader.Entry read(Document document, FeedReader.Entry preview, Intake.Candidate base, ZoneId zone, Intake.Rule topicRule,
                                 boolean followed, long now) {
        var content = content(document, preview);
        return content == null ? null : read(document, content, preview, base, zone, topicRule, followed, now);
    }

    record Read(List<FeedReader.Entry> entries, boolean replacesPreview) {}

    static Read readAll(Document document, FeedReader.Entry preview, Intake.Candidate base, ZoneId zone,
                        AnnouncementHistory.Scope scope, boolean followed, boolean checkSchedule, long now) {
        var content = content(document, preview);
        if (content == null) return new Read(List.of(), false);
        var results = new ArrayList<FeedReader.Entry>();
        var schedule = checkSchedule && scope.schedules() ? schedule(document, content, preview, zone, now) : null;
        if (schedule != null) results.add(schedule);
        boolean replaces = schedule != null && (base.kind() == Kind.SCHEDULE
                || base.kind() == Kind.REFERENCE && !REFERENCE_TOPIC.matcher(preview.body()).find());
        if (checkSchedule && scope.events() && base.kind() != Kind.EVENT && REGISTRATION.matcher(content.original).find()) {
            var signup = Intake.parse(Intake.Source.IMPORT, preview.origin(), content.headline + "\n" + content.original, preview.time(), zone, null);
            if (signup != null && signup.kind() == Kind.EVENT) base = signup;
        }
        if (followed || (base.kind() != Kind.REFERENCE || !replaces)
                && (scope.checksDetails(base.kind()) || scope.checksTopicDetails(base.kind()))) {
            var ordinary = read(document, content, preview, base, zone, scope.topicRule(), followed, now);
            if (ordinary != null && (scope.checksDetails(base.kind()) || GeneralItems.topicArticle(ordinary.feed()))) results.add(ordinary);
        }
        return new Read(List.copyOf(results), replaces);
    }

    private record Content(String headline, Element element, List<String> lines, String original) {}

    private static Content content(Document document, FeedReader.Entry preview) {
        String headline = preview.body().split("\n", 2)[0];
        Element content = findContent(document, normalizedTitle(headline));
        if (content == null) return null;
        List<String> lines = paragraphs(content, headline);
        String original = String.join("\n", lines);
        return original.length() < 30 ? null : new Content(headline, content, lines, original);
    }

    private static FeedReader.Entry read(Document document, Content parsed, FeedReader.Entry preview, Intake.Candidate base, ZoneId zone,
                                         Intake.Rule topicRule, boolean followed, long now) {
        String headline = parsed.headline;
        Element content = parsed.element;
        List<String> lines = parsed.lines;
        String original = parsed.original;
        String address = preview.articleAddress();
        String evidenceBody = headline + "\n" + address + "\n" + original;
        var classified = topicRule == null ? base : Intake.applyTopic(topicRule, Intake.Source.IMPORT,
                preview.origin(), evidenceBody, preview.time(), zone, base);
        boolean continues = followed && topicRule != null && (topicRule.acceptsTopic(Intake.Source.IMPORT, preview.origin(), evidenceBody)
                || FollowedTopic.mayContinue(topicRule, preview.origin(), evidenceBody));
        boolean topic = continues || classified != base && classified.kind() == Kind.OTHER;
        boolean event = !topic && base.kind() == Kind.EVENT;
        boolean generic = topic || base.kind() == Kind.REFERENCE;
        long revised = (event || generic) && !preview.feed().reference().isEmpty()
                ? revisionTime(document, content, preview.time(), now) : 0;
        long edition = revised == 0 ? preview.time() : revised;
        var field = generic ? labelledDeadline(lines, edition, zone, COLLECTION_CUTOFF, PREVIOUS_COLLECTION)
                : event ? labelledDeadline(lines, edition, zone, EVENT_CUTOFF, PREVIOUS_EVENT_TIME) : null;
        var noticeStatus = event ? eventStatus(lines) : generic ? collectionStatus(lines, field) : GeneralItems.Status.OPEN;
        if (field != null && field.date() == null && noticeStatus != GeneralItems.Status.CANCELLED) noticeStatus = null;
        var statedDate = field == null ? null : field.date();
        boolean dateWithoutTime = statedDate != null && statedDate.time() == null;
        GeneralItems.RetainedDateClock retainedClock = null;
        if ((event || generic) && (field == null || dateWithoutTime) && noticeStatus == GeneralItems.Status.OPEN) {
            retainedClock = retainedClock(lines, event ? EVENT_SAME_DATE : COLLECTION_SAME_DATE,
                    event ? EVENT_CLOCK : COLLECTION_CLOCK, dateWithoutTime, edition, zone);
        }
        if (noticeStatus == null || generic && !noticeStatus.awaitingDeadline() && statedDate == null && retainedClock == null) revised = 0;
        // A dated listing can anchor an initial date-only fact without granting authority to an undated edit.
        boolean initialEventDay = revised == 0 && event && dateWithoutTime && retainedClock == null
                && noticeStatus == GeneralItems.Status.OPEN && !base.isChange() && !preview.feed().reference().isEmpty();
        LocalDate deadlineDay = null;
        Long due = null;
        if (noticeStatus != null && !noticeStatus.awaitingDeadline()) {
            if (statedDate != null) {
                due = retainedClock == null ? statedDate.time() : retainedClock.resolve(statedDate.day());
                if ((revised != 0 || initialEventDay) && due == null && noticeStatus != GeneralItems.Status.CANCELLED) deadlineDay = statedDate.day();
            } else if (generic) {
                if (topic && retainedClock == null) {
                    due = classified.due();
                    if (due == null && base.kind() == Kind.EVENT) due = cutoff(lines, base.kind(), preview.time(), zone);
                }
            } else if (retainedClock == null) due = cutoff(lines, base.kind(), edition, zone);
        }
        if (continues && revised == 0) due = null;
        String signup = event ? signup(content, original, address) : null;
        String assignment = !topic && classified.kind() == Kind.HOMEWORK ? assignment(content, preview.body(), original, address) : null;
        String addressKey = GeneralItems.linkKey(address);
        String key = topic ? (addressKey == null ? null : "OTHER:link:" + addressKey) : base.key();
        var candidate = new Intake.Candidate(topic ? Kind.OTHER : classified.kind(), base.title(), key, assignment == null ? address : assignment,
                generic || revised != 0 || due != null || noticeStatus == null || noticeStatus == GeneralItems.Status.DEADLINE_PENDING
                        ? due : base.due(), !topic && base.isChange());
        var fact = new GeneralItems.Article(candidate, headline, signup, revised == 0 ? GeneralItems.Status.OPEN : noticeStatus,
                null, deadlineDay, revised == 0 || statedDate != null ? null : retainedClock);
        boolean anchored = revised != 0 || initialEventDay;
        var evidence = new GeneralItems.Feed(preview.feed().reference(), anchored ? GeneralItems.origin(address) : "", anchored, fact);
        String body = topic ? evidenceBody : headline + "\n" + address + "\n"
                + (signup == null ? "" : FORM_LINE + signup + "\n") + (assignment == null ? "" : "作业入口 " + assignment + "\n") + original;
        String editionText = original + (signup == null ? "" : "\n" + signup) + (assignment == null ? "" : "\n" + assignment);
        return new FeedReader.Entry(preview.origin() + ARTICLE_SUFFIX, body, edition,
                "article:" + preview.key() + "\n" + FeedChecks.key(editionText)
                        + (revised == 0 ? "" : "\nrevision:" + revised), evidence);
    }

    private static FeedReader.Entry schedule(Document document, Content content, FeedReader.Entry preview, ZoneId zone, long now) {
        String page = preview.articleAddress();
        String publisher = GeneralItems.origin(page);
        boolean datedListing = preview.key().startsWith("announcement:");
        boolean datedFeed = preview.feed().dated() && publisher.equals(preview.feed().publisher());
        if (publisher.isEmpty() || (!datedListing && !datedFeed) || preview.feed().reference().isEmpty()) return null;
        long revised = revisionTime(document, content.element, preview.time(), now);
        long edition = revised == 0 ? preview.time() : revised;
        boolean cancelled = content.lines.stream().anyMatch(line -> MEETING_CANCELLED.matcher(Intake.normalize(line)).matches());
        Long due = ScheduleMatch.start(content.original, edition, zone);
        if (due == null && !cancelled) return null;
        var links = new LinkedHashMap<String, String>();
        URI base = URI.create(page);
        for (var anchor : content.element.select("a[href]:not([download])")) {
            if (!MEETING_ENTRY.matcher(Intake.normalize(anchor.text())).matches()) continue;
            try {
                String address = base.resolve(anchor.attr("href").trim()).toString();
                String key = GeneralItems.linkKey(address);
                if (key != null) links.putIfAbsent(key, address);
            } catch (IllegalArgumentException ignored) { }
        }
        String entry = links.size() == 1 ? links.values().iterator().next() : page;
        var candidate = new Intake.Candidate(Kind.SCHEDULE, content.headline, null, entry, due, false);
        var article = new GeneralItems.Article(candidate, content.headline, null, cancelled ? GeneralItems.Status.CANCELLED : GeneralItems.Status.OPEN);
        String body = content.headline + '\n' + page + '\n' + (entry.equals(page) ? "" : "会议入口 " + entry + '\n') + content.original;
        return new FeedReader.Entry(preview.origin() + SCHEDULE_SUFFIX, body, edition,
                "schedule-article:" + preview.feed().reference() + '\n' + FeedChecks.key(body) + '\n' + edition,
                new GeneralItems.Feed(preview.feed().reference(), publisher, true, article), page);
    }

    private static String assignment(Element content, String preview, String original, String address) {
        var base = URI.create(address);
        var evidence = new StringBuilder(preview).append('\n').append(original);
        for (Element anchor : content.select("a[href]:not([download])")) {
            try {
                String link = base.resolve(anchor.attr("href").trim()).toString();
                if (CourseLinks.assignmentKey(link) != null) evidence.append('\n').append(link);
            } catch (IllegalArgumentException invalid) {
                // Ignore malformed anchors in the public article.
            }
        }
        var links = Intake.assignmentLinks(evidence.toString());
        return links.size() == 1 ? links.get(0) : null;
    }

    private static GeneralItems.Status eventStatus(List<String> lines) {
        boolean cancelled = false;
        boolean reopened = false;
        boolean pending = false;
        for (int index = 0; index < lines.size(); index++) {
            String text = Intake.normalize(lines.get(index));
            if (UNCERTAIN.matcher(text).find() || GeneralItems.question(text) || text.indexOf('?') >= 0 || text.indexOf('？') >= 0) continue;
            cancelled |= CANCELLED.matcher(text).find();
            reopened |= REOPENED.matcher(text).find();
            pending |= pendingAt(EVENT_PENDING, text, lines, index);
        }
        if (cancelled && reopened || pending && (cancelled || reopened || hasCurrentEventTime(lines))) return null;
        if (pending) return GeneralItems.Status.DEADLINE_PENDING;
        return cancelled ? GeneralItems.Status.CANCELLED : reopened ? GeneralItems.Status.REOPENED : GeneralItems.Status.OPEN;
    }

    private static Pattern pendingPattern(String action, boolean optionalCutoff) {
        String cutoff = "(?:的)?截止(?:时间|日期|时刻)?";
        return Pattern.compile("^" + UPDATE + "(?:原(?:定)?(?:的)?)?(?:" + action + ")(?:" + cutoff + ")"
                + (optionalCutoff ? "?" : "") + "(?:已|现已|因故)?(?:延期|推迟|延后|取消|作废|失效)"
                + "\\s*[，,。；;\\n]+\\s*(?:新的?|具体(?:的)?)?(?:(?:" + action + ")?(?:截止)(?:时间|日期|时刻)?|时间|日期)"
                + "(?:将|会)?(?:另行(?:通知|公布)|待(?:公布|通知))(?=$|[。！!])");
    }

    private static boolean pendingAt(Pattern pattern, String text, List<String> lines, int index) {
        return pattern.matcher(text).find() || index + 1 < lines.size()
                && pattern.matcher(text + "\n" + Intake.normalize(lines.get(index + 1))).find();
    }

    private static GeneralItems.Status collectionStatus(List<String> lines, DeadlineField collection) {
        for (int index = 0; index < lines.size(); index++) {
            String line = Intake.normalize(lines.get(index));
            if (pendingAt(COLLECTION_PENDING, line, lines, index)) {
                return collection == null ? GeneralItems.Status.DEADLINE_PENDING : null;
            }
        }
        return GeneralItems.Status.OPEN;
    }

    private static Pattern deadlineField(String action) {
        return Pattern.compile("^" + SECTION_NUMBER + "(?:(?:新(?:的)?|调整后的)?(?:" + action
                + ")(?:的)?(?:" + DEADLINE_BOUND + ")|(?:新(?:的)?|调整后的)(?:" + DEADLINE_BOUND + "))");
    }

    record DeadlineField(HomeworkDates.Date date, boolean conflict) {}

    static Long labelledSignupCutoff(String body, long sentAt, ZoneId zone) {
        var field = labelledDeadline(List.of(Intake.withoutLinks(body).split("\\R")), sentAt, zone, EVENT_CUTOFF, PREVIOUS_EVENT_TIME);
        return field == null || field.date() == null ? null : field.date().exactTime();
    }

    static DeadlineField chatSignupCutoff(String body, long sentAt, ZoneId zone) {
        return labelledDeadline(List.of(body.split("\\R")), sentAt, zone, CHAT_EVENT_CUTOFF, PREVIOUS_EVENT_TIME);
    }

    static boolean emptySignupCutoff(String clause) {
        var label = CHAT_EVENT_CUTOFF.matcher(clause);
        return label.find() && LABEL_ONLY.matcher(clause.substring(label.end())).matches();
    }

    private static DeadlineField labelledDeadline(List<String> lines, long published, ZoneId zone, Pattern marker, Pattern historical) {
        HomeworkDates.Date result = null;
        boolean labelledNextLine = false;
        boolean hasField = false;
        for (String line : lines) for (String raw : Intake.normalize(line).split("[。；;，,]")) {
            String clause = raw.strip();
            if (clause.isEmpty()) continue;
            var label = marker.matcher(clause);
            boolean marked = label.find();
            hasField |= marked;
            boolean carried = labelledNextLine;
            String value = marked ? clause.substring(label.end()).strip() : clause;
            labelledNextLine = marked && LABEL_ONLY.matcher(value).matches();
            if ((!marked && !carried) || historical.matcher(clause).find() || UNCERTAIN.matcher(clause).find()
                    || value.startsWith("后") && !value.startsWith("后天") || value.startsWith("之后") || value.startsWith("以后")
                    || value.indexOf('?') >= 0 || !DATE_EXPRESSION.matcher(value).find()) continue;
            var time = value.replaceFirst("^[:=\\s]*(?:调整为|延期至|延后至|推迟至|改为|改至|不晚于|不迟于|为|是|至|到)?\\s*", "")
                    .replaceFirst("\\s*(?:为止|以前|之前|前|止)$", "");
            String expanded = expandYear(DATE_NOTE.matcher(time).replaceAll(""), published, zone);
            var date = HomeworkDates.timingValue(expanded, published, zone);
            if (date == null && marker == CHAT_EVENT_CUTOFF && !DATE_EXPRESSION.matcher(expanded).lookingAt()) continue;
            if (date == null && (marker == EVENT_CUTOFF || marker == CHAT_EVENT_CUTOFF) && !time.startsWith("原")) {
                Long exact = Intake.deadline(expanded, published, zone);
                if (exact != null) date = HomeworkDates.fromTime(exact, false, zone);
            }
            if (date == null || result != null && (!result.day().equals(date.day())
                    || result.time() != null && date.time() != null && !result.time().equals(date.time()))) return new DeadlineField(null, true);
            if (result == null || result.time() == null) result = date;
        }
        return result == null && (marker != CHAT_EVENT_CUTOFF || !hasField) ? null : new DeadlineField(result, false);
    }

    private static Pattern unchangedDate(String action) {
        return Pattern.compile("^(?:原定的?|此前公布的|已公布的)?(?:(?:" + action + ")(?:的)?)?截止日期(?:保持)?不变$");
    }

    private static Pattern cutoffClock(String action) {
        return Pattern.compile("^(?:新(?:的)?|具体(?:的)?)?(?:(?:" + action + ")(?:的)?)?(?:截止(?:时刻|时间)|时刻)\\s*(?:[:=]|为|是)?\\s*(.+)$");
    }

    private static GeneralItems.RetainedDateClock retainedClock(List<String> lines, Pattern unchanged, Pattern clock, boolean statedDate,
                                                                long edition, ZoneId zone) {
        boolean keepsDate = statedDate;
        Long observed = null;
        String value = null;
        for (String line : lines) for (String raw : Intake.normalize(line).split("[。；;，,]")) {
            String clause = raw.strip();
            keepsDate |= unchanged.matcher(clause).matches();
            var match = clock.matcher(clause);
            if (!match.matches() || DATE_EXPRESSION.matcher(match.group(1)).find()
                    || !match.group(1).matches("^(?:[0-9]|[零〇一二两三四五六七八九十]|上午|中午|下午|晚上|凌晨|晚).*$")) continue;
            var time = HomeworkDates.timingValue("2000-01-01 " + match.group(1), edition, zone);
            if (time == null || time.time() == null || observed != null && !observed.equals(time.time())) return null;
            value = match.group(1);
            observed = time.time();
        }
        return keepsDate && value != null ? new GeneralItems.RetainedDateClock(value, zone) : null;
    }

    private static boolean hasCurrentEventTime(List<String> lines) {
        boolean carriedLabel = false;
        for (String line : lines) for (String part : Intake.normalize(line).split("[。；;，,]")) {
            String clause = part.strip();
            if (clause.isEmpty()) continue;
            var label = EVENT_CUTOFF.matcher(clause);
            boolean labelled = label.find();
            if (!labelled) {
                label = EVENT_LABEL.matcher(clause);
                labelled = label.find();
            }
            boolean continuation = carriedLabel;
            carriedLabel = labelled && LABEL_ONLY.matcher(clause.substring(label.end())).matches();
            if (PREVIOUS_EVENT_TIME.matcher(clause).find() || UNCERTAIN.matcher(clause).find()) continue;
            if ((labelled || continuation || (EVENT_ACTION.matcher(clause).find() && BOUND.matcher(clause).find()))
                    && DATE_EXPRESSION.matcher(clause).find()) return true;
        }
        return false;
    }

    private static long revisionTime(Document document, Element content, long published, long now) {
        var values = new ArrayList<String>();
        for (Element meta : document.head().select("meta[property=article:modified_time][content]")) values.add(meta.attr("content"));
        var article = content.closest("article");
        for (Element field : (article == null ? content : article).select("[itemprop=dateModified][datetime], [itemprop=dateModified][content]")) {
            values.add(field.hasAttr("datetime") ? field.attr("datetime") : field.attr("content"));
        }
        long timestamp = 0;
        for (String value : values) {
            try {
                long millis = OffsetDateTime.parse(value.trim()).toInstant().toEpochMilli();
                if (millis < published || millis > now || timestamp != 0 && timestamp != millis) return 0;
                timestamp = millis;
            } catch (DateTimeException | ArithmeticException ambiguous) { return 0; }
        }
        return timestamp;
    }

    private static String signup(Element content, String original, String articleAddress) {
        var links = new LinkedHashMap<String, String>();
        for (String address : Intake.signupLinks(original)) links.put(GeneralItems.signupKey(address), address);
        var base = URI.create(articleAddress);
        for (Element anchor : content.select("a[href]")) {
            if (!GeneralItems.signupAnchor(anchor.text()) || anchor.hasAttr("download")) continue;
            try {
                String address = base.resolve(anchor.attr("href").trim()).toString();
                String key = GeneralItems.signupKey(address);
                if (key != null && !key.equals(GeneralItems.linkKey(articleAddress))) links.putIfAbsent(key, address);
            } catch (IllegalArgumentException invalid) {
                // Ignore malformed addresses in the public page.
            }
        }
        return links.size() == 1 ? links.values().iterator().next() : null;
    }

    private static Element findContent(Document document, String expected) {
        if (expected.length() < 4 || document.body() == null) return null;
        document.select("nav, footer, aside, script, style, template, noscript, [hidden], [aria-hidden=true], "
                + "[role=navigation], [role=banner], [role=contentinfo]").remove();
        // This CMS wraps its read-only article in a form without a submission endpoint.
        for (Element form : document.select("form[name=_newscontent_fromname]:not([action]):not([method])")) {
            if (form.selectFirst(HEADINGS) != null && form.select(VSB_BODY).size() == 1) form.unwrap();
        }
        document.select("form, input, select, textarea, button").remove();
        for (Element heading : document.select(HEADINGS)) {
            if (!matchesTitle(expected, normalizedTitle(heading.text()))) continue;
            Element block = heading.parent();
            for (int level = 0; block != null && block != document.body() && level < 3; level++, block = block.parent()) {
                Element semantic = block.selectFirst(ARTICLE_BODY);
                if (semantic != null && semantic.text().length() >= 30) return semantic;
                if (block.select("p, li, tr").size() >= 2 || block.is("article, main, [role=main]") && block.text().length() >= 36) return block;
            }
        }
        if (matchesTitle(expected, normalizedTitle(document.title()))) {
            var blocks = document.select(ARTICLE_BODY + ", article");
            if (blocks.size() == 1) return blocks.first();
        }
        return null;
    }

    private static boolean matchesTitle(String expected, String actual) {
        return expected.equals(actual) || expected.length() >= 12 && actual.startsWith(expected);
    }

    private static String normalizedTitle(String text) {
        return TITLE_PUNCTUATION.matcher(Intake.normalize(text)).replaceAll("");
    }

    private static List<String> paragraphs(Element content, String headline) {
        var copy = content.clone();
        copy.select("h1, h2, [itemprop=headline]").remove();
        for (Element block : copy.select("p, div, li, tr, section, h3, h4, h5, br")) block.after(new TextNode("\n"));
        var lines = new ArrayList<String>();
        int length = 0;
        for (String raw : copy.wholeText().split("[\\r\\n]+")) {
            String line = raw.replace('\u00a0', ' ').replaceAll("[\\t ]+", " ").trim();
            if (line.isEmpty() || line.equals(headline)) continue;
            int room = MAX_TEXT - length;
            if (room <= 1) break;
            if (line.length() > room) {
                lines.add(line.substring(0, room - 1) + "…");
                break;
            }
            lines.add(line);
            length += line.length() + 1;
        }
        return lines;
    }

    private static Long cutoff(List<String> paragraphs, Kind kind, long published, ZoneId zone) {
        return cutoff(paragraphs, kind, published, zone, false);
    }

    static Long exactSignupCutoff(List<String> paragraphs, long published, ZoneId zone) {
        return eventStatus(paragraphs) == GeneralItems.Status.OPEN ? cutoff(paragraphs, Kind.EVENT, published, zone, true) : null;
    }

    private static Long cutoff(List<String> paragraphs, Kind kind, long published, ZoneId zone, boolean exactCalendarDate) {
        Pattern label = kind == Kind.HOMEWORK ? HOMEWORK_LABEL : EVENT_LABEL;
        Pattern action = kind == Kind.HOMEWORK ? HOMEWORK_ACTION : EVENT_ACTION;
        Long result = null;
        boolean nextLineLabelled = false;
        for (String paragraph : paragraphs) {
            String[] clauses = Intake.normalize(paragraph).split("[。；;，,]");
            for (String raw : clauses) {
                String clause = raw.trim();
                if (kind == Kind.EVENT && PREVIOUS_EVENT_TIME.matcher(clause).find()) {
                    nextLineLabelled = false;
                    continue;
                }
                Matcher marker = label.matcher(clause);
                boolean labelled = marker.find();
                String heading = labelled ? marker.group() : "";
                String afterLabel = labelled ? clause.substring(marker.end()).trim() : "";
                boolean carried = nextLineLabelled;
                nextLineLabelled = labelled && LABEL_ONLY.matcher(afterLabel).matches();
                if (nextLineLabelled) continue;
                if (labelled && (afterLabel.startsWith("后") || afterLabel.startsWith("之后") || afterLabel.startsWith("以后"))) continue;
                boolean dueLabel = heading.contains("截止") || heading.contains("截至");
                boolean explicitBound = BOUND.matcher(clause).find();
                if (!(dueLabel || explicitBound && (labelled || carried || action.matcher(clause).find()))) continue;
                if (UNCERTAIN.matcher(clause).find()) {
                    if (exactCalendarDate) return null;
                    continue;
                }
                String dateText = expandYear(clause, published, zone);
                if (exactCalendarDate && !Intake.hasCalendarDate(dateText)) return null;
                Long date = Intake.deadline(dateText, published, zone);
                if (date == null) {
                    if (exactCalendarDate) return null;
                    continue;
                }
                if (result != null && !result.equals(date)) return null;
                result = date;
            }
        }
        return result;
    }

    private static String expandYear(String text, long published, ZoneId zone) {
        var year = YEAR.matcher(text);
        if (!year.find()) return text;
        int century = Instant.ofEpochMilli(published).atZone(zone).getYear() / 100 * 100;
        var expanded = new StringBuffer();
        do { year.appendReplacement(expanded, (century + Integer.parseInt(year.group(1))) + "年"); } while (year.find());
        return year.appendTail(expanded).toString();
    }
}
