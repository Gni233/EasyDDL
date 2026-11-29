package app.luohui.core;

import app.luohui.core.Intake.Kind;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;

import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AnnouncementDetails {
    static final String ARTICLE_SUFFIX = " · 公告正文";
    static final String FORM_LINE = "报名入口 ";
    private static final int MAX_TEXT = 8_500;
    private static final Pattern TITLE_PUNCTUATION = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final String ARTICLE_BODY = "[itemprop=articleBody], #vsb_content .v_news_content";
    private static final Pattern YEAR = Pattern.compile("(?<!\\d)(\\d{2})年(?=\\s*\\d{1,2}月)");
    private static final Pattern EVENT_ACTION = Pattern.compile("报名|报名表|登记|注册|申报|申请");
    private static final Pattern HOMEWORK_ACTION = Pattern.compile("作业|提交|交(?:齐|上|至)?|上传");
    private static final Pattern EVENT_LABEL = Pattern.compile("^(?:[一二三四五六七八九十0-9]+[.、)）]\\s*)?(?:新(?:的)?|调整后的)?"
            + "(?:报名|登记|注册|申报|申请)(?:时间|截止(?:时间|日期)?|截至|期限)");
    private static final String PREVIOUS = "^(?:原定的?|原来的?|原|旧的?|之前的?|此前的?)";
    private static final Pattern PREVIOUS_EVENT_TIME = Pattern.compile(PREVIOUS + "(?:报名|登记|注册|申报|申请)(?:时间|截止|截至|期限)");
    private static final String COLLECTION = "(?:(?:资料|材料|文件|讲义|指南|手册|文档)(?:的)?)?(?:领取|下载|取件)"
            + "|(?:申请)?材料(?:的)?(?:提交|上传)|(?:业务)?办理|(?:意见)?反馈";
    private static final String COLLECTION_BOUND = "截止(?:时间|日期|时刻)?|截至|期限";
    private static final Pattern COLLECTION_CUTOFF = Pattern.compile("^(?:(?:新(?:的)?|调整后的)?(?:" + COLLECTION
            + ")(?:的)?(?:" + COLLECTION_BOUND + ")|(?:新(?:的)?|调整后的)(?:" + COLLECTION_BOUND + "))");
    private static final Pattern PREVIOUS_COLLECTION = Pattern.compile(PREVIOUS + "(?:" + COLLECTION + ")");
    private static final Pattern DATE_EXPRESSION = Pattern.compile(HomeworkDates.DATE_EXPRESSION);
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

    private AnnouncementDetails() {}

    static FeedReader.Entry read(Document document, FeedReader.Entry preview, Intake.Candidate base, ZoneId zone) {
        return read(document, preview, base, zone, null, System.currentTimeMillis());
    }

    static FeedReader.Entry read(Document document, FeedReader.Entry preview, Intake.Candidate base, ZoneId zone, Intake.Rule topicRule, long now) {
        String headline = preview.body().split("\n", 2)[0];
        Element content = findContent(document, normalizedTitle(headline));
        if (content == null) return null;
        List<String> lines = paragraphs(content, headline);
        String original = String.join("\n", lines);
        if (original.length() < 30) return null;
        String address = preview.articleAddress();
        String evidenceBody = headline + "\n" + address + "\n" + original;
        var classified = topicRule == null ? base : Intake.applyTopic(topicRule, Intake.Source.IMPORT,
                preview.origin(), evidenceBody, preview.time(), zone, base);
        boolean topic = classified != base && classified.kind() == Kind.OTHER;
        boolean event = !topic && base.kind() == Kind.EVENT;
        boolean generic = topic || base.kind() == Kind.REFERENCE;
        long revised = (event || generic) && !preview.feed().reference().isEmpty()
                ? revisionTime(document, content, preview.time(), now) : 0;
        long edition = revised == 0 ? preview.time() : revised;
        var collection = generic ? collectionTime(lines, edition, zone) : null;
        var noticeStatus = event ? eventStatus(lines) : generic ? collectionStatus(lines, collection) : GeneralItems.Status.OPEN;
        if (noticeStatus == null || generic && !noticeStatus.awaitingDeadline() && (collection == null || collection.date() == null
                || collection.date().time() == null)) revised = 0;
        Long due = null;
        if (noticeStatus != null && !noticeStatus.awaitingDeadline()) {
            if (generic) {
                if (collection != null && collection.date() != null) due = collection.date().time();
                else if (topic && collection == null) {
                    due = classified.due();
                    if (due == null && base.kind() == Kind.EVENT) due = cutoff(lines, base.kind(), preview.time(), zone);
                }
            } else due = cutoff(lines, base.kind(), edition, zone);
        }
        String signup = event ? signup(content, original, address) : null;
        String addressKey = GeneralItems.linkKey(address);
        String key = topic ? (addressKey == null ? null : "OTHER:link:" + addressKey) : base.key();
        var candidate = new Intake.Candidate(classified.kind(), base.title(), key, address,
                generic || revised != 0 || due != null || noticeStatus == null || noticeStatus == GeneralItems.Status.DEADLINE_PENDING
                        ? due : base.due(), !topic && base.isChange());
        var fact = new GeneralItems.Article(candidate, headline, signup, revised == 0 ? GeneralItems.Status.OPEN : noticeStatus);
        var evidence = new GeneralItems.Feed(preview.feed().reference(), revised == 0 ? "" : GeneralItems.origin(address), revised != 0, fact);
        String body = topic ? evidenceBody : headline + "\n" + address + "\n"
                + (signup == null ? "" : FORM_LINE + signup + "\n") + original;
        return new FeedReader.Entry(preview.origin() + ARTICLE_SUFFIX, body, edition,
                "article:" + preview.key() + "\n" + FeedChecks.key(signup == null ? original : original + '\n' + signup)
                        + (revised == 0 ? "" : "\nrevision:" + revised), evidence);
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

    private static GeneralItems.Status collectionStatus(List<String> lines, CollectionTime collection) {
        for (int index = 0; index < lines.size(); index++) {
            String line = Intake.normalize(lines.get(index));
            if (pendingAt(COLLECTION_PENDING, line, lines, index)) {
                return collection == null ? GeneralItems.Status.DEADLINE_PENDING : null;
            }
        }
        return GeneralItems.Status.OPEN;
    }

    private record CollectionTime(HomeworkDates.Date date) {}

    private static CollectionTime collectionTime(List<String> lines, long published, ZoneId zone) {
        HomeworkDates.Date result = null;
        boolean labelledNextLine = false;
        for (String line : lines) for (String raw : Intake.normalize(line).split("[。；;，,]")) {
            String clause = raw.strip();
            if (clause.isEmpty()) continue;
            var label = COLLECTION_CUTOFF.matcher(clause);
            boolean marked = label.find();
            boolean carried = labelledNextLine;
            String value = marked ? clause.substring(label.end()).strip() : clause;
            labelledNextLine = marked && LABEL_ONLY.matcher(value).matches();
            if ((!marked && !carried) || PREVIOUS_COLLECTION.matcher(clause).find() || UNCERTAIN.matcher(clause).find()
                    || value.startsWith("后") || value.startsWith("之后") || value.startsWith("以后")
                    || value.indexOf('?') >= 0 || !DATE_EXPRESSION.matcher(value).find()) continue;
            var time = value.replaceFirst("^[:=\\s]*(?:调整为|延期至|延后至|推迟至|改为|改至|为|是|至|到)?\\s*", "")
                    .replaceFirst("\\s*(?:为止|以前|之前|前|止)$", "");
            var date = HomeworkDates.timingValue(time, published, zone);
            if (date == null || result != null && (!result.day().equals(date.day())
                    || result.time() != null && date.time() != null && !result.time().equals(date.time()))) return new CollectionTime(null);
            if (result == null || result.time() == null) result = date;
        }
        return result == null ? null : new CollectionTime(result);
    }

    private static boolean hasCurrentEventTime(List<String> lines) {
        boolean carriedLabel = false;
        for (String line : lines) for (String part : Intake.normalize(line).split("[。；;，,]")) {
            String clause = part.strip();
            if (clause.isEmpty()) continue;
            var label = EVENT_LABEL.matcher(clause);
            boolean labelled = label.find();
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
        document.select("form[name=_newscontent_fromname]:not([action]):not([method]):has(.news_title):has(#vsb_content .v_news_content)").unwrap();
        document.select("form, input, select, textarea, button").remove();
        for (Element heading : document.select("h1, h2, h3, h4, [itemprop=headline], .news_title")) {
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
        int century = Instant.ofEpochMilli(published).atZone(zone).getYear() / 100 * 100;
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
                var year = YEAR.matcher(clause);
                var expanded = new StringBuffer();
                while (year.find()) year.appendReplacement(expanded, (century + Integer.parseInt(year.group(1))) + "年");
                String dateText = year.appendTail(expanded).toString();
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
}
