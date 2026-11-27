package app.luohui.core;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class FeedDiscovery {
    private static final String WEB_TYPES = FeedReader.FEED_TYPES + ",text/html,application/xhtml+xml";
    private static final Pattern ALTERNATE = Pattern.compile("(?:^|\\s)alternate(?:\\s|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHARSET = Pattern.compile("(?:^|;)\\s*charset\\s*=\\s*['\"]?([^\\s'\";]+)", Pattern.CASE_INSENSITIVE);

    @FunctionalInterface
    public interface Connections { HttpURLConnection open(URI address) throws IOException; }

    public record Loaded(String address, List<FeedReader.Entry> entries, boolean announcementList) {}

    private record Page(URI address, FeedReader.Reply reply) {
        Loaded feed(long now) throws Exception {
            var parsed = FeedReader.parseFeed(reply.body(), address, now, true);
            return new Loaded(parsed.address().toString(), parsed.entries(), false);
        }

        Document document() throws IOException {
            String encoding = null;
            var header = CHARSET.matcher(reply.type());
            if (header.find()) try {
                if (Charset.isSupported(header.group(1))) encoding = header.group(1);
            } catch (IllegalArgumentException unsupported) { }
            return Jsoup.parse(new ByteArrayInputStream(reply.body()), encoding, address.toString());
        }
    }

    private FeedDiscovery() {}

    public static Loaded load(String input, String resolved, long now, Connections connections) throws Exception {
        URI source = FeedReader.address(input);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        URI saved = resolved == null ? null : sameSite(source, source, resolved);
        if (saved != null && !source.equals(saved)) {
            Page previous = fetch(source, saved, connections, deadline);
            int status = previous.reply().status();
            if (status != 404 && status != 410 && !previous.reply().html()) {
                try { return previous.feed(now); }
                catch (FeedReader.FeedException invalid) { if (status != 200) throw invalid; }
            }
        }
        Page page = fetch(source, source, connections, deadline);
        byte[] bytes = page.reply().body();
        if (!page.reply().html()) {
            try { return page.feed(now); }
            catch (FeedReader.FeedException invalid) {
                if (!new String(bytes, 0, Math.min(512, bytes.length), StandardCharsets.UTF_8)
                        .toLowerCase(Locale.ROOT).contains("html")) throw invalid;
            }
        }
        Document document = page.document();
        URI target = declaredFeed(source, document, page.address());
        FeedReader.FeedException brokenFeed = null;
        if (target != null) {
            Page feed = fetch(source, target, connections, deadline);
            try { return feed.feed(now); }
            catch (FeedReader.FeedException invalid) {
                int status = feed.reply().status();
                if (status != 200 && status != 404 && status != 410) throw invalid;
                brokenFeed = invalid;
            }
        }
        var entries = AnnouncementPage.read(document, page.address(), now);
        if (!entries.isEmpty()) return new Loaded(source.toString(), entries, true);
        if (brokenFeed != null) throw brokenFeed;
        throw new FeedReader.FeedException("该网页未提供可读取的更新源或公告列表。");
    }

    private static Page fetch(URI source, URI address, Connections connections, long deadline) throws Exception {
        for (int redirects = 0; ; redirects++) {
            var reply = FeedReader.download(connections.open(address), WEB_TYPES, deadline);
            int status = reply.status();
            if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) return new Page(address, reply);
            URI next = sameSite(source, address, reply.location());
            if (next == null) throw new FeedReader.FeedException("地址跳转到其他站点或非 HTTPS 页面，请填写最终的 HTTPS 地址。");
            if (redirects >= 3 || next.equals(address)) throw new FeedReader.FeedException("网页源跳转次数过多。");
            address = next;
        }
    }

    private static URI declaredFeed(URI source, Document page, URI address) {
        for (var link : page.head().select("link[rel][type][href]")) {
            if (link.closest("template, noscript") != null || !ALTERNATE.matcher(link.attr("rel")).find()) continue;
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
