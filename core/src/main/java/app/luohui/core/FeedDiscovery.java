package app.luohui.core;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class FeedDiscovery {
    private static final String WEB_TYPES = FeedReader.FEED_TYPES + ",text/html,application/xhtml+xml";
    private static final Pattern ALTERNATE = Pattern.compile("(?:^|\\s)alternate(?:\\s|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "([^\\s=/>\"']+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>\"']+)))?");
    private static final Pattern ENTITY = Pattern.compile("&(amp|quot|apos|lt|gt|#(?:[0-9]{1,7}|[xX][0-9a-fA-F]{1,6}));");

    @FunctionalInterface
    public interface Connections { HttpURLConnection open(URI address) throws IOException; }

    public record Loaded(String address, List<FeedReader.Entry> entries) {}

    private record Page(URI address, FeedReader.Reply reply) {
        Loaded feed(long now) throws Exception {
            var parsed = FeedReader.parseFeed(reply.body(), address, now, true);
            return new Loaded(parsed.address().toString(), parsed.entries());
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
        URI target = declaredFeed(source, page.address(), new String(bytes, StandardCharsets.UTF_8));
        if (target == null || target.equals(page.address())) {
            throw new FeedReader.FeedException("该网页未提供同站 RSS 或 Atom 源。");
        }
        return fetch(source, target, connections, deadline).feed(now);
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

    private static URI declaredFeed(URI source, URI page, String html) {
        URI base = page;
        boolean hasBase = false;
        int templates = 0;
        int cursor = 0;
        while ((cursor = html.indexOf('<', cursor)) >= 0) {
            if (html.startsWith("<!--", cursor)) {
                int end = html.indexOf("-->", cursor + 4);
                if (end < 0) return null;
                cursor = end + 3;
                continue;
            }
            int start = cursor + 1;
            boolean closing = start < html.length() && html.charAt(start) == '/';
            if (closing) start++;
            int nameEnd = start;
            while (nameEnd < html.length() && Character.isLetterOrDigit(html.charAt(nameEnd))) nameEnd++;
            int end = tagEnd(html, nameEnd);
            if (end < 0) return null;
            cursor = end + 1;
            if (nameEnd == start || nameEnd < end && !Character.isWhitespace(html.charAt(nameEnd)) && html.charAt(nameEnd) != '/') continue;
            String name = html.substring(start, nameEnd).toLowerCase(Locale.ROOT);
            if (!closing && rawText(name)) {
                cursor = closingTag(html, name, cursor);
                if (cursor < 0) return null;
                continue;
            }
            if (name.equals("template")) {
                templates = Math.max(0, templates + (closing ? -1 : 1));
                continue;
            }
            if (templates != 0) continue;
            if (name.equals("body") || closing && name.equals("head")) return null;
            if (closing || !name.equals("link") && !name.equals("base")) continue;

            Map<String, String> attributes = attributes(html.substring(nameEnd, end));
            String href = attributes.get("href");
            if (name.equals("base")) {
                if (!hasBase && href != null) {
                    base = resolve(page, href);
                    hasBase = true;
                }
                continue;
            }
            String type = attributes.getOrDefault("type", "").trim().toLowerCase(Locale.ROOT);
            if (!type.equals("application/rss+xml") && !type.equals("application/atom+xml")) continue;
            if (!ALTERNATE.matcher(attributes.getOrDefault("rel", "")).find()) continue;
            URI feed = sameSite(source, base, href);
            if (feed != null) return feed;
        }
        return null;
    }

    private static boolean rawText(String name) {
        return switch (name) {
            case "script", "style", "title", "textarea", "noscript" -> true;
            default -> false;
        };
    }

    private static int tagEnd(String html, int start) {
        char quote = 0;
        for (int i = start; i < html.length(); i++) {
            char value = html.charAt(i);
            if (quote != 0) {
                if (value == quote) quote = 0;
            } else if (value == '\'' || value == '"') quote = value;
            else if (value == '>') return i;
        }
        return -1;
    }

    private static int closingTag(String html, String name, int cursor) {
        for (int start = html.indexOf("</", cursor); start >= 0; start = html.indexOf("</", start + 2)) {
            int end = start + 2 + name.length();
            if (end < html.length() && html.regionMatches(true, start + 2, name, 0, name.length())
                    && (html.charAt(end) == '>' || Character.isWhitespace(html.charAt(end)))) return start;
        }
        return -1;
    }

    private static Map<String, String> attributes(String tag) {
        var values = new LinkedHashMap<String, String>();
        var matcher = ATTRIBUTE.matcher(tag);
        while (matcher.find()) {
            String value = matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
            if (value == null) value = matcher.group(4);
            values.putIfAbsent(matcher.group(1).toLowerCase(Locale.ROOT), value == null ? "" : entities(value));
        }
        return values;
    }

    private static String entities(String value) {
        var matcher = ENTITY.matcher(value);
        var decoded = new StringBuffer();
        while (matcher.find()) {
            String key = matcher.group(1);
            String replacement = switch (key) {
                case "amp" -> "&";
                case "quot" -> "\"";
                case "apos" -> "'";
                case "lt" -> "<";
                case "gt" -> ">";
                default -> {
                    boolean hex = key.length() > 1 && (key.charAt(1) == 'x' || key.charAt(1) == 'X');
                    int point = Integer.parseInt(key.substring(hex ? 2 : 1), hex ? 16 : 10);
                    yield Character.isValidCodePoint(point) ? new String(Character.toChars(point)) : matcher.group();
                }
            };
            matcher.appendReplacement(decoded, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        return matcher.appendTail(decoded).toString();
    }

    private static URI sameSite(URI source, URI base, String href) {
        URI target = resolve(base, href);
        if (target == null || !GeneralItems.origin(source.toString()).equals(GeneralItems.origin(target.toString()))) return null;
        try { return FeedReader.address(target.toString()); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private static URI resolve(URI base, String href) {
        if (href == null || href.trim().isEmpty()) return null;
        try {
            URI raw = URI.create(href.trim());
            if (raw.isAbsolute()) return raw;
            if (base == null) return null;
            if (href.trim().startsWith("?")) return URI.create(base.getScheme() + "://" + base.getRawAuthority() + base.getRawPath() + raw);
            return base.resolve(raw);
        } catch (IllegalArgumentException invalid) { return null; }
    }
}
