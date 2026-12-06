package app.easyddl.core;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class FeedDiscovery {
    private static final String WEB_TYPES = FeedReader.FEED_TYPES + ",text/html,application/xhtml+xml";
    private static final Pattern ALTERNATE = Pattern.compile("(?:^|\\s)alternate(?:\\s|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CALENDAR_METHOD = Pattern.compile("(?:^|;)\\s*method\\s*=");
    private static final Pattern CHARSET = Pattern.compile("(?:^|;)\\s*charset\\s*=\\s*['\"]?([^\\s'\";]+)", Pattern.CASE_INSENSITIVE);
    private static final int ARTICLES_PER_REFRESH = 3;
    private static final Pattern BLOG = Pattern.compile("博客|(?i:\\b(?:blogs?|weblog)\\b)");
    private static final Pattern NEWS = Pattern.compile("新闻|公告|资讯|动态|(?i:\\b(?:news|announcements|press)\\b)");
    private static final Pattern NOTICES = Pattern.compile("公告|通知公示|官网通知|网站通知|(?i:\\b(?:notices?|announcements?)\\b)");
    private static final Pattern RELEASES = Pattern.compile("发布|版本|(?i:\\b(?:releases?|changelog|versions?)\\b)");
    static final int MAX_ARTICLE_CHECKS = 128;

    @FunctionalInterface
    public interface Connections { HttpURLConnection open(URI address) throws IOException; }

    public record Loaded(String address, List<FeedReader.Entry> entries, boolean announcementList, AnnouncementHistory.Progress history,
                         Map<String, Long> articleChecks, CalendarCoverage calendar) {
        Loaded(String address, List<FeedReader.Entry> entries, boolean announcementList, AnnouncementHistory.Progress history) {
            this(address, entries, announcementList, history, Collections.emptyMap());
        }
        Loaded(String address, List<FeedReader.Entry> entries, boolean announcementList, AnnouncementHistory.Progress history,
               Map<String, Long> articleChecks) {
            this(address, entries, announcementList, history, articleChecks, null);
        }

        public int announcements() {
            return announcementList ? (int) entries.stream().filter(entry -> entry.articleAddress() != null).count() : -1;
        }
    }

    private record Page(URI address, FeedReader.Reply reply) {
        Loaded feed(long now, URI identity, boolean named, URI source) throws Exception {
            byte[] content = reply.body();
            if (!named && CalendarFeed.looksLike(content)) return calendar(content, source, now);
            var parsed = FeedReader.parseFeed(content, address, now, !named, identity);
            return new Loaded(parsed.address().toString(), parsed.entries(), false, null);
        }

        Loaded calendar(byte[] content, URI source, long now) throws FeedReader.FeedException {
            var parsed = CalendarFeed.parse(content, address, source, now, ZoneId.systemDefault(), !CALENDAR_METHOD.matcher(reply.type()).find());
            return new Loaded(parsed.address().toString(), parsed.entries(), false, null, Collections.emptyMap(), parsed.coverage());
        }

        Document document() throws IOException {
            String encoding = null;
            var header = CHARSET.matcher(reply.type());
            if (header.find()) try {
                if (Charset.isSupported(header.group(1))) encoding = header.group(1);
            } catch (IllegalArgumentException unsupported) { }
            return Jsoup.parse(new ByteArrayInputStream(reply.body()), encoding, address.toString());
        }

        boolean looksHtml() throws IOException {
            byte[] body = reply.body();
            return reply.html() || new String(body, 0, Math.min(512, body.length), StandardCharsets.UTF_8)
                    .toLowerCase(Locale.ROOT).contains("html");
        }
    }

    private FeedDiscovery() {}

    static String verifyPublic(PublicWebSuggestions.Candidate candidate, Connections connections, long until) throws Exception {
        return verifyPublic(FeedReader.address(candidate.address()), candidate.publisher(), candidate.section(),
                connections, until, System.currentTimeMillis()).address().toString();
    }

    private static Page verifyPublic(URI source, String publisher, PublicWebSuggestions.Section section,
                                    Connections connections, long until, long now) throws Exception {
        Pattern requested = switch (section) {
            case BLOG -> BLOG;
            case NEWS -> NEWS;
            case NOTICES -> NOTICES;
            case RELEASES -> RELEASES;
            case ANY -> null;
        };
        Page first = fetch(source, source, connections, until);
        var direct = asFeed(first, now);
        if (direct != null) {
            if (!PublicWebSuggestions.namesPublisher(direct.title(), publisher) || !datedFromSite(direct, source)) {
                throw new FeedReader.FeedException("更新源标题或带日期的原文与发布方无法核对。");
            }
            if (requested == null || requested.matcher(first.address().getPath()).find() || requested.matcher(direct.title()).find()) {
                return first;
            }
            URI root = source.resolve("/");
            if (root.equals(first.address())) throw new FeedReader.FeedException("未找到要求中的公开栏目。");
            first = fetch(source, root, connections, until);
            if (!first.looksHtml()) throw new FeedReader.FeedException("未找到要求中的公开栏目。");
        }
        Document document = first.document();
        if (!publisherMatches(document, publisher) || !hasSameSiteCanonical(document, first.address())) {
            throw new FeedReader.FeedException("网页信息与发布方名称不匹配。");
        }
        var sections = updateSections(source, first.address(), document, requested);
        FeedReader.FeedException temporary = null;
        try {
            if (matchesSection(first.address(), document, requested)
                    && hasUpdates(source, first, document, now, connections, until)) return first;
        } catch (FeedReader.FeedException failure) {
            if (FeedReader.retryable(failure)) temporary = failure;
        }
        for (URI target : sections) {
            try {
                Page next = fetch(source, target, connections, until);
                var feed = asFeed(next, now);
                if (feed != null && datedFromSite(feed, source)) return next;
                if (feed == null) {
                    Document updates = next.document();
                    if (hasSameSiteCanonical(updates, next.address()) && hasUpdates(source, next, updates, now, connections, until)) {
                        return next;
                    }
                }
            } catch (FeedReader.FeedException failure) {
                // The next explicitly linked section may still be readable.
                if (FeedReader.retryable(failure)) temporary = failure;
            }
        }
        if (temporary != null) throw temporary;
        throw new FeedReader.FeedException("未找到可读的同站更新源或带日期的公告列表。");
    }

    private static FeedReader.Parsed asFeed(Page page, long now) throws Exception {
        if (page.reply().html()) return null;
        try { return FeedReader.parseFeed(page.reply().body(), page.address(), now, true); }
        catch (FeedReader.FeedException failure) {
            if (!page.looksHtml()) throw failure;
            return null;
        }
    }

    private static boolean publisherMatches(Document page, String publisher) {
        if (PublicWebSuggestions.namesPublisher(page.title(), publisher)) return true;
        for (var meta : page.head().select("meta[property=og:site_name], meta[name=application-name]")) {
            if (PublicWebSuggestions.namesPublisher(meta.attr("content"), publisher)) return true;
        }
        for (var heading : page.select("h1")) {
            if (heading.closest("nav, footer, aside, [hidden], [aria-hidden=true], template, noscript") == null
                    && PublicWebSuggestions.namesPublisher(heading.text(), publisher)) return true;
        }
        return false;
    }

    static PublicWebSuggestions.Section requestedSection(String request) {
        if (BLOG.matcher(request).find()) return PublicWebSuggestions.Section.BLOG;
        if (NOTICES.matcher(request).find()) return PublicWebSuggestions.Section.NOTICES;
        if (NEWS.matcher(request).find()) return PublicWebSuggestions.Section.NEWS;
        return RELEASES.matcher(request).find() ? PublicWebSuggestions.Section.RELEASES : PublicWebSuggestions.Section.ANY;
    }

    private static boolean matchesSection(URI address, Document page, Pattern requested) {
        if (requested == null || requested.matcher(address.getPath()).find() || requested.matcher(page.title()).find()) return true;
        for (var heading : page.select("main h1, [role=main] h1")) {
            if (requested.matcher(heading.text()).find()) return true;
        }
        return false;
    }

    private static boolean hasSameSiteCanonical(Document page, URI address) {
        for (var link : page.head().select("link[rel=canonical][href]")) {
            if (sameSite(address, address, link.absUrl("href")) == null) return false;
        }
        return true;
    }

    private static boolean hasUpdates(URI source, Page page, Document document, long now, Connections connections, long until) throws Exception {
        URI declared = declaredFeed(source, document, page.address());
        FeedReader.FeedException temporary = null;
        if (declared != null) {
            try {
                var feed = asFeed(fetch(source, declared, connections, until), now);
                if (feed != null && datedFromSite(feed, source)) return true;
            } catch (FeedReader.FeedException failure) {
                // A broken declared feed does not rule out an otherwise readable list.
                if (FeedReader.retryable(failure)) temporary = failure;
            }
        }
        if (!AnnouncementPage.read(document, page.address(), page.address(), null, now).entries().isEmpty()) return true;
        if (temporary != null) throw temporary;
        return false;
    }

    private static boolean datedFromSite(FeedReader.Parsed feed, URI source) {
        String site = GeneralItems.origin(source.toString());
        return feed.entries().stream().anyMatch(entry -> entry.feed().dated() && site.equals(entry.feed().publisher()));
    }

    private static List<URI> updateSections(URI source, URI page, Document document, Pattern requested) {
        var sections = new LinkedHashMap<URI, Integer>();
        for (var link : document.select("a[href]")) {
            String label = link.text();
            if (label.isEmpty() || label.length() > 48 || link.closest("[hidden], [aria-hidden=true], template, noscript") != null) continue;
            boolean named = requested == null ? BLOG.matcher(label).find() || NEWS.matcher(label).find() || RELEASES.matcher(label).find()
                    : requested.matcher(label).find();
            if (!named) continue;
            URI target = sameSite(source, page, link.absUrl("href"));
            if (target == null || target.equals(page) || target.getRawQuery() != null || target.getPath().length() > 160) continue;
            int depth = target.getPath().split("/", -1).length;
            if (depth > 5) continue;
            sections.putIfAbsent(target, depth);
        }
        return sections.keySet().stream().sorted(Comparator.comparingInt(sections::get)).limit(2).collect(java.util.stream.Collectors.toList());
    }

    public static Loaded load(String input, String resolved, long now, Connections connections) throws Exception {
        return load(input, resolved, null, null, now, connections);
    }

    public static Loaded load(String input, String resolved, AnnouncementHistory.Progress savedHistory,
                              AnnouncementHistory.Scope scope, long now, Connections connections) throws Exception {
        return load(input, resolved, savedHistory, scope, null, now, connections);
    }

    public static Loaded load(String input, String resolved, AnnouncementHistory.Progress savedHistory, AnnouncementHistory.Scope scope,
                              Map<String, Long> articleChecks, long now, Connections connections) throws Exception {
        return load(input, resolved == null ? null : new FeedChecks.Route(resolved, ""), savedHistory, scope, articleChecks, now, null, connections);
    }

    public static Loaded load(String input, FeedChecks.Route route, AnnouncementHistory.Progress savedHistory, AnnouncementHistory.Scope scope,
                              Map<String, Long> articleChecks, long now, PublicWebSuggestions.WebsiteName website, Connections connections) throws Exception {
        URI source = FeedReader.address(input);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        if (scope != null && scope.calendarOnly()) {
            var page = fetch(source, source, connections, deadline);
            return page.calendar(page.reply().body(), source, now);
        }
        URI saved = route == null ? null : sameSite(source, source, route.address());
        URI identity = website == null || route == null ? null : sameSite(source, source, route.identity());
        try {
            return loadCurrent(source, saved, identity, savedHistory, scope, articleChecks, now, website != null, connections, deadline);
        } catch (FeedReader.FeedException failure) {
            if (website == null || !gone(failure.status)) throw failure;
            URI root = source.resolve("/");
            URI seed = sameSite(source, source, website.discoveryAddress());
            if (seed == null || seed.equals(source) || seed.equals(saved)) seed = root;
            if (seed.equals(source)) throw failure;
            Page replacement;
            try { replacement = verifyPublic(seed, website.publisher(), website.section(), connections, deadline, now); }
            catch (FeedReader.FeedException unavailable) {
                if (seed.equals(root) || !gone(unavailable.status)) throw unavailable;
                replacement = verifyPublic(root, website.publisher(), website.section(), connections, deadline, now);
            }
            return loadPage(source, replacement, identity, savedHistory, scope, articleChecks, now, true, connections, deadline);
        }
    }

    private static boolean gone(int status) { return status == 404 || status == 410; }

    private static Loaded loadCurrent(URI source, URI saved, URI identity, AnnouncementHistory.Progress savedHistory,
                                      AnnouncementHistory.Scope scope, Map<String, Long> articleChecks, long now,
                                      boolean named, Connections connections, long deadline) throws Exception {
        if (saved != null && !source.equals(saved)) {
            Page previous = fetch(source, saved, connections, deadline);
            int status = previous.reply().status();
            if (named && previous.reply().html()) {
                try { return loadPage(source, previous, identity, savedHistory, scope, articleChecks, now, true, connections, deadline); }
                catch (FeedReader.FeedException invalid) { if (invalid.status != 0 && !gone(invalid.status)) throw invalid; }
            }
            if (!gone(status) && !previous.reply().html()) {
                try { return feedDetails(source, previous.feed(now, identity, named, source), scope, articleChecks, now, deadline, connections); }
                catch (FeedReader.FeedException invalid) { if (status != 200) throw invalid; }
            }
        }
        return loadPage(source, fetch(source, source, connections, deadline), identity, savedHistory, scope, articleChecks, now, named, connections, deadline);
    }

    private static Loaded loadPage(URI source, Page page, URI identity, AnnouncementHistory.Progress savedHistory,
                                   AnnouncementHistory.Scope scope, Map<String, Long> articleChecks, long now,
                                   boolean named, Connections connections, long deadline) throws Exception {
        page.reply().body();
        if (!page.reply().html()) {
            try { return feedDetails(source, page.feed(now, identity, named, source), scope, articleChecks, now, deadline, connections); }
            catch (FeedReader.FeedException invalid) {
                if (!page.looksHtml()) throw invalid;
            }
        }
        Document document = page.document();
        URI target = declaredFeed(source, document, page.address());
        FeedReader.FeedException brokenFeed = null;
        if (target != null) {
            Page feed = fetch(source, target, connections, deadline);
            try { return feedDetails(source, feed.feed(now, identity, named, source), scope, articleChecks, now, deadline, connections); }
            catch (FeedReader.FeedException invalid) {
                int status = feed.reply().status();
                if (status != 200 && !gone(status)) throw invalid;
                brokenFeed = invalid;
            }
        }
        var next = scope == null ? null : AnnouncementHistory.next(document, page.address(), page.address());
        var listing = AnnouncementPage.read(document, page.address(), page.address(), null, now, identity, scope != null && scope.schedules());
        if (!listing.entries().isEmpty()) {
            if (scope == null) return new Loaded(page.address().toString(), listing.entries(), true, null);
            var firstDetails = articleChecks == null ? null : enrich(source, listing.entries(), scope, articleChecks, now, deadline,
                    connections, ARTICLES_PER_REFRESH);
            var loaded = backfill(source, page.address(), listing, next, savedHistory, scope, now, connections, deadline, identity);
            if (firstDetails == null) return withListSchedules(loaded, listing.schedules());
            var additional = enrich(source, loaded.entries(), scope, firstDetails.checks(), now, deadline, connections,
                    ARTICLES_PER_REFRESH - firstDetails.attempts());
            var entries = loaded.entries().stream().filter(entry -> !scope.follows(entry)
                            && !additional.checks().containsKey(replacedPreview(scope, entry)))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            entries.addAll(firstDetails.entries());
            entries.addAll(additional.entries());
            return withListSchedules(new Loaded(loaded.address(), Collections.unmodifiableList(entries), true, loaded.history(),
                    additional.checks()), listing.schedules());
        }
        if (!listing.schedules().isEmpty()) return new Loaded(page.address().toString(), listing.schedules(), false, null, articleChecks);
        if (brokenFeed != null) throw brokenFeed;
        throw new FeedReader.FeedException("该网页未提供可读取的更新源或公告列表。");
    }

    private static Loaded withListSchedules(Loaded loaded, List<FeedReader.Entry> schedules) {
        if (schedules.isEmpty()) return loaded;
        var strong = new HashSet<String>();
        for (var entry : loaded.entries()) {
            if (GeneralItems.schedulePublication(entry.feed())) strong.add(GeneralItems.linkKey(entry.articleAddress()));
        }
        var added = schedules.stream().filter(entry -> !strong.contains(GeneralItems.linkKey(entry.articleAddress())))
                .collect(java.util.stream.Collectors.toList());
        if (added.isEmpty()) return loaded;
        var typed = new HashSet<String>();
        added.forEach(entry -> typed.add(GeneralItems.linkKey(entry.articleAddress())));
        var entries = new ArrayList<>(added);
        for (var entry : loaded.entries()) {
            if (entry.feed() == null || entry.feed().article() == null) {
                if (typed.contains(GeneralItems.linkKey(entry.articleAddress()))) continue;
            }
            entries.add(entry);
        }
        return new Loaded(loaded.address(), List.copyOf(entries), loaded.announcementList(), loaded.history(), loaded.articleChecks(), loaded.calendar());
    }

    private record Details(List<FeedReader.Entry> entries, Map<String, Long> checks, int attempts) {}

    private static Loaded feedDetails(URI source, Loaded feed, AnnouncementHistory.Scope scope, Map<String, Long> checks,
                                      long now, long deadline, Connections connections) throws InterruptedException {
        if (feed.calendar() != null || scope == null
                || !scope.homework() && !scope.events() && !scope.references() && !scope.schedules() && scope.topicRule() == null
                || checks == null) return feed;
        var details = enrich(source, feed.entries(), scope, checks, now, deadline, connections, ARTICLES_PER_REFRESH);
        var entries = feed.entries().stream().filter(entry -> !scope.follows(entry) && !details.checks().containsKey(replacedPreview(scope, entry)))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        entries.addAll(details.entries());
        return new Loaded(feed.address(), Collections.unmodifiableList(entries), false, null, details.checks());
    }

    private static String replacedPreview(AnnouncementHistory.Scope scope, FeedReader.Entry preview) {
        return FeedChecks.key(scope.key() + "\nresolved-schedule-preview\n" + preview.key());
    }

    private static Details enrich(URI source, List<FeedReader.Entry> previews, AnnouncementHistory.Scope scope, Map<String, Long> oldChecks,
                                  long now, long deadline, Connections connections, int allowance) throws InterruptedException {
        var checks = new LinkedHashMap<String, Long>();
        oldChecks.forEach((key, until) -> {
            if (until > now && until <= now + TimeUnit.DAYS.toMillis(2)) checks.put(key, until);
        });
        var entries = new ArrayList<FeedReader.Entry>();
        ZoneId zone = ZoneId.systemDefault();
        long homeworkStart = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli();
        int attempts = 0;
        for (FeedReader.Entry preview : previews) {
            if (attempts >= allowance || System.nanoTime() >= deadline) break;
            if (GeneralItems.calendar(preview.feed())) continue;
            var base = Intake.parse(Intake.Source.IMPORT, preview.origin(), preview.body(), preview.time(), zone, null);
            boolean followed = scope.follows(preview);
            boolean checkSchedule = preview.time() >= homeworkStart && (scope.schedules() || scope.events())
                    && ScheduleMatch.requested(preview.body().split("\n", 2)[0]);
            if (base == null || !followed && (!checkSchedule && !scope.checksDetails(base.kind()) && !scope.checksTopicDetails(base.kind())
                    || base.kind() == Intake.Kind.HOMEWORK && preview.time() < homeworkStart)) continue;
            URI address = sameSite(source, source, preview.articleAddress());
            if (address == null || address.getPath().matches("(?i).+\\.(?:pdf|docx?|xlsx?|pptx?|zip|rar)$")) continue;
            boolean event = base.kind() == Intake.Kind.EVENT && scope.events();
            boolean reference = base.kind() == Intake.Kind.REFERENCE && scope.references();
            String suffix = followed ? "\nfollowed-topic-article\n" : checkSchedule ? "\nmeeting-article\n" : event ? "\nevent-article\n" : reference ? "\nreference-article\n"
                    : base.kind() == Intake.Kind.HOMEWORK ? "\nhomework-article\n" : scope.topicRule() == null ? "\n" : "\ntopic-article\n";
            String key = FeedChecks.key(scope.key() + suffix + preview.key());
            if (checks.containsKey(key)) continue;
            attempts++;
            var read = new AnnouncementDetails.Read(List.of(), false);
            try {
                // The listing's own detail URL is the only request. Authenticated redirects and attachments stay user actions.
                var page = new Page(address, FeedReader.download(connections.open(address), WEB_TYPES, deadline));
                if (page.looksHtml()) read = AnnouncementDetails.readAll(page.document(), preview, base, zone, scope, followed, checkSchedule, now);
            } catch (InterruptedException interrupted) {
                throw interrupted;
            } catch (Exception unavailable) {
                // Preserve the listing and retry this original after a short interval.
            }
            boolean hasDeadline = read.entries().stream().anyMatch(article -> article.feed().article().candidate().due() != null
                    || article.feed().article().deadlineDay() != null || article.feed().article().retainedClock() != null
                    || article.feed().article().noticeStatus().awaitingDeadline());
            long retry = read.entries().isEmpty() ? TimeUnit.HOURS.toMillis(3)
                    : followed || event || checkSchedule || hasDeadline ? TimeUnit.HOURS.toMillis(1) : TimeUnit.DAYS.toMillis(1);
            checks.put(key, now + retry);
            if (read.replacesPreview()) checks.put(replacedPreview(scope, preview), now + retry);
            entries.addAll(read.entries());
        }
        while (checks.size() > MAX_ARTICLE_CHECKS) checks.remove(checks.keySet().iterator().next());
        return new Details(entries, Collections.unmodifiableMap(checks), attempts);
    }

    private static Loaded backfill(URI source, URI first, AnnouncementPage.Listing listing, AnnouncementHistory.Next next,
                                   AnnouncementHistory.Progress previous, AnnouncementHistory.Scope scope, long now,
                                   Connections connections, long deadline, URI identity) throws Exception {
        var entries = new LinkedHashMap<String, FeedReader.Entry>();
        for (var entry : listing.entries()) entries.putIfAbsent(entry.key(), entry);
        String firstKey = AnnouncementHistory.pageKey(first);
        String firstContent = AnnouncementHistory.contentKey(listing.entries());
        String head = FeedChecks.key(listing.shape() + "\n" + firstKey + "\n" + firstContent + "\n" + next);
        var seen = new LinkedHashSet<String>();
        seen.add(firstKey);
        seen.add(firstContent);
        int pages = 1;
        URI cursor = next.url();
        AnnouncementHistory.Stop stop = completed(next);
        String issue = "";
        if (previous != null && previous.scope().equals(scope.key()) && previous.head().equals(head)) {
            if (previous.stop() != AnnouncementHistory.Stop.MORE) return new Loaded(first.toString(), listing.entries(), true, previous);
            URI saved = sameSite(first, first, previous.next());
            if (saved != null && AnnouncementHistory.sameList(first, saved)) {
                seen.addAll(previous.seen());
                pages = previous.pages();
                cursor = saved;
            }
        }

        var zone = ZoneId.systemDefault();
        long recent = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli();
        if (scope.homeworkOnly() && listing.entries().stream().allMatch(entry -> entry.time() < recent)) {
            cursor = null;
            stop = AnnouncementHistory.Stop.AGE;
        }
        for (int requests = 1; cursor != null && requests < AnnouncementHistory.PAGES_PER_REFRESH; requests++) {
            if (seen.contains(AnnouncementHistory.pageKey(cursor))) {
                cursor = null;
                stop = AnnouncementHistory.Stop.UNVERIFIED;
                issue = "下一页入口重复";
                break;
            }
            if (pages >= AnnouncementHistory.MAX_PAGES) {
                cursor = null;
                stop = AnnouncementHistory.Stop.LIMIT;
                break;
            }
            try {
                Page loaded = fetch(source, cursor, connections, deadline, first);
                if (!loaded.looksHtml()) throw new FeedReader.FeedException("后续页未返回公告网页。");
                Document html = loaded.document();
                next = AnnouncementHistory.next(html, first, loaded.address());
                var rows = AnnouncementPage.read(html, loaded.address(), first, listing.shape(), now, identity).entries();
                if (rows.isEmpty()) throw new FeedReader.FeedException("后续页的公告结构待核对。");
                String key = AnnouncementHistory.pageKey(loaded.address());
                String content = AnnouncementHistory.contentKey(rows);
                if (seen.contains(key) || seen.contains(content)) {
                    cursor = null;
                    stop = AnnouncementHistory.Stop.UNVERIFIED;
                    issue = "后续页重复显示已核对的内容";
                    break;
                }
                seen.add(key);
                seen.add(content);
                pages++;
                for (var entry : rows) entries.putIfAbsent(entry.key(), entry);
                cursor = next.url();
                stop = completed(next);
                if (cursor != null && pages >= AnnouncementHistory.MAX_PAGES) {
                    cursor = null;
                    stop = AnnouncementHistory.Stop.LIMIT;
                } else if (scope.homeworkOnly() && rows.stream().allMatch(entry -> entry.time() < recent)) {
                    cursor = null;
                    stop = AnnouncementHistory.Stop.AGE;
                }
            } catch (InterruptedException interrupted) {
                throw interrupted;
            } catch (Exception unavailable) {
                issue = FeedReader.describeFailure(unavailable);
                break;
            }
        }
        if (cursor != null) stop = AnnouncementHistory.Stop.MORE;
        var progress = new AnnouncementHistory.Progress(scope.key(), head, new ArrayList<>(seen),
                cursor == null ? "" : cursor.toString(), pages, stop, issue);
        return new Loaded(first.toString(), Collections.unmodifiableList(new ArrayList<>(entries.values())), true, progress);
    }

    private static AnnouncementHistory.Stop completed(AnnouncementHistory.Next next) {
        return next.uncertain() ? AnnouncementHistory.Stop.UNVERIFIED : AnnouncementHistory.Stop.END;
    }

    private static Page fetch(URI source, URI address, Connections connections, long deadline) throws Exception {
        return fetch(source, address, connections, deadline, null);
    }

    private static Page fetch(URI source, URI address, Connections connections, long deadline, URI list) throws Exception {
        for (int redirects = 0; ; redirects++) {
            var reply = FeedReader.download(connections.open(address), WEB_TYPES, deadline);
            int status = reply.status();
            if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) return new Page(address, reply);
            URI next = sameSite(source, address, reply.location());
            if (next == null) throw new FeedReader.FeedException("地址跳转到其他站点或非 HTTPS 页面，请填写最终的 HTTPS 地址。");
            if (list != null && !AnnouncementHistory.sameList(list, next)) throw new FeedReader.FeedException("后续页跳出了原公告列表。");
            if (redirects >= 3 || next.equals(address)) throw new FeedReader.FeedException("网页源跳转次数过多。");
            address = next;
        }
    }

    private static URI declaredFeed(URI source, Document page, URI address) {
        for (var link : page.select("link[rel][type][href]")) {
            if (link.closest("template, noscript, [hidden], [aria-hidden=true]") != null
                    || !ALTERNATE.matcher(link.attr("rel")).find()) continue;
            String type = link.attr("type").trim().toLowerCase(Locale.ROOT);
            if (!type.equals("application/rss+xml") && !type.equals("application/atom+xml")) continue;
            URI feed = sameSite(source, address, link.absUrl("href"));
            if (feed != null && !feed.equals(address)) return feed;
        }
        return null;
    }

    static URI sameSite(URI source, URI base, String href) {
        if (href == null || href.trim().isEmpty()) return null;
        try {
            String value = href.trim();
            URI raw = URI.create(value);
            URI target = value.startsWith("?")
                    ? URI.create(base.getScheme() + "://" + base.getRawAuthority() + base.getRawPath() + raw) : base.resolve(raw);
            if (!GeneralItems.origin(source.toString()).equals(GeneralItems.origin(target.toString()))) return null;
            return FeedReader.address(target.toString());
        } catch (IllegalArgumentException invalid) { return null; }
    }
}
