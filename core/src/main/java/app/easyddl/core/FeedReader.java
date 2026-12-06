package app.easyddl.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import javax.net.ssl.SSLException;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.SAXParserFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.ext.DefaultHandler2;

public final class FeedReader {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_SOURCES = 12;
    private static final Pattern HTTPS_LITERAL = Pattern.compile("https://[^\\s\\p{Z}<>“”\"，。；、！？]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern FEED_PATH = Pattern.compile("/(?:rss|atom|feed|feeds)(?:[/.?_-]|$)|\\.(?:rss|atom|xml|ics)(?:\\?|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FOLLOW = Pattern.compile("跟进|关注|追踪|监测|汇入|接入");
    static final String FEED_TYPES = "application/rss+xml,application/atom+xml,application/xml,text/xml,text/calendar";

    public record Entry(String origin, String body, long time, String key, GeneralItems.Feed feed, String articleAddress) {
        public Entry(String origin, String body, long time, String key) { this(origin, body, time, key, null); }
        public Entry(String origin, String body, long time, String key, GeneralItems.Feed feed) { this(origin, body, time, key, feed, null); }
    }

    private FeedReader() {}

    public static URI address(String input) {
        URI uri;
        try { uri = URI.create(input.trim()); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("请输入有效的 HTTPS 地址。"); }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null || input.length() > 2048) {
            throw new IllegalArgumentException("请输入不含账号和锚点的 HTTPS 网页源地址。");
        }
        return uri;
    }

    public static List<String> addresses(String input) {
        var addresses = new LinkedHashSet<String>();
        for (String line : input.split("[\\r\\n]+")) {
            if (!line.trim().isEmpty()) addresses.add(address(line).toString());
            if (addresses.size() > MAX_SOURCES) throw new IllegalArgumentException("最多添加 12 个网页源。");
        }
        return new ArrayList<>(addresses);
    }

    public static List<String> addAddresses(List<String> existing, List<String> additions) {
        var combined = new LinkedHashSet<>(existing);
        combined.addAll(additions);
        if (combined.size() > MAX_SOURCES) throw new IllegalArgumentException("最多添加 12 个网页源。");
        return new ArrayList<>(combined);
    }

    public static List<String> mentionedAddresses(String instruction) {
        return mentionedAddresses(instruction, false);
    }

    static List<String> literalAddresses(String instruction) {
        return mentionedAddresses(instruction, true);
    }

    private static List<String> mentionedAddresses(String instruction, boolean literal) {
        var addresses = new LinkedHashSet<String>();
        for (String clause : instruction.split("[\\r\\n，。；、！？]")) {
            String plain = Intake.normalize(withoutLinks(clause));
            boolean nativeSource = plain.contains("qq") || plain.contains("微信") || plain.contains("学习通")
                    || plain.contains("国科大") || plain.contains("超星");
            boolean explicit = plain.contains("rss") || plain.contains("atom") || plain.contains("网站") || plain.contains("网页") || CalendarFeed.requested(clause);
            var links = HTTPS_LITERAL.matcher(clause);
            while (links.find()) {
                String candidate = links.group().replaceFirst("[）)\\]】}>.,;!?]+$", "");
                try {
                    URI source = address(candidate);
                    if (literal || explicit || FEED_PATH.matcher(source.getPath()).find() || !nativeSource
                            && (plain.isEmpty() || FOLLOW.matcher(plain).find())) addresses.add(source.toString());
                } catch (IllegalArgumentException invalid) { }
            }
        }
        return new ArrayList<>(addresses);
    }

    static String withoutLinks(String instruction) { return HTTPS_LITERAL.matcher(instruction).replaceAll(" "); }

    public static List<Entry> load(String input, long now, Proxy proxy) throws Exception {
        URI uri = address(input);
        var url = uri.toURL();
        var connection = (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
        return read(uri, now, connection);
    }

    public static List<Entry> read(URI uri, long now, HttpURLConnection connection) throws Exception {
        var reply = download(connection, FEED_TYPES, System.nanoTime() + TimeUnit.SECONDS.toNanos(25));
        if (reply.status() >= 300 && reply.status() < 400) throw new FeedException("地址发生跳转，请填写最终的网页源地址。");
        return parse(reply.body(), uri, now);
    }

    record Reply(int status, String location, String type, byte[] bytes) {
        byte[] body() throws FeedException {
            if (status != 200) throw new FeedException("网页源返回 HTTP " + status + "。", status);
            return bytes;
        }
        boolean html() {
            return type.startsWith("text/html") || type.startsWith("application/xhtml+xml");
        }
    }

    static Reply download(HttpURLConnection connection, String accept, long limit) throws Exception {
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            long remaining = TimeUnit.NANOSECONDS.toMillis(limit - System.nanoTime());
            if (remaining <= 0) throw new SocketTimeoutException();
            int timeout = (int) Math.min(8_000L, remaining);
            connection.setConnectTimeout(timeout);
            connection.setReadTimeout(timeout);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "Qingsonghui/1.0");
            connection.setRequestProperty("Accept", accept);
            int status = connection.getResponseCode();
            if (status != 200) return new Reply(status, connection.getHeaderField("Location"), "", new byte[0]);
            String type = connection.getContentType();
            try (var stream = connection.getInputStream(); var output = new ByteArrayOutputStream()) {
                byte[] block = new byte[8192];
                for (int size; (size = stream.read(block)) != -1; ) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    if (System.nanoTime() >= limit) throw new SocketTimeoutException();
                    if (size > MAX_BYTES - output.size()) throw new FeedException("网页源文件超过 2 MB。");
                    output.write(block, 0, size);
                }
                return new Reply(status, null, type == null ? "" : type.toLowerCase(Locale.ROOT), output.toByteArray());
            }
        } finally { connection.disconnect(); }
    }

    public static List<Entry> parse(byte[] data, URI uri, long now) throws Exception {
        if (CalendarFeed.looksLike(data)) return CalendarFeed.parse(data, uri, uri, now, java.time.ZoneId.systemDefault(), false).entries();
        return parseFeed(data, uri, now, false).entries();
    }

    record Parsed(URI address, List<Entry> entries, String title) {}

    static Parsed parseFeed(byte[] data, URI uri, long now, boolean honorSelfLink) throws Exception {
        return parseFeed(data, uri, now, honorSelfLink, null);
    }

    static Parsed parseFeed(byte[] data, URI uri, long now, boolean honorSelfLink, URI previousAddress) throws Exception {
        if (data.length > MAX_BYTES) throw new FeedException("网页源文件超过 2 MB。");
        Element root;
        try {
            // The Android and desktop XML factories support different feature switches. Reject DTDs in the SAX reader before reading the tree.
            var guard = new FeedXmlGuard();
            var sax = SAXParserFactory.newInstance().newSAXParser().getXMLReader();
            sax.setProperty("http://xml.org/sax/properties/lexical-handler", guard);
            sax.setContentHandler(guard);
            sax.setEntityResolver(guard);
            sax.setErrorHandler(guard);
            sax.parse(new InputSource(new ByteArrayInputStream(data)));

            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            var builder = factory.newDocumentBuilder();
            builder.setEntityResolver(guard);
            builder.setErrorHandler(guard);
            root = builder.parse(new ByteArrayInputStream(data)).getDocumentElement();
        } catch (SAXException invalid) {
            throw new FeedException("该地址没有返回可读取的 RSS 或 Atom。");
        }
        String name = root.getLocalName();
        if (!"rss".equals(name) && !"feed".equals(name) && !"RDF".equals(name)) {
            throw new FeedException("该地址没有返回 RSS 或 Atom。");
        }
        Element channel = child(root, "channel");
        URI sourceAddress = honorSelfLink ? selfAddress(channel == null ? root : channel, uri) : uri;
        URI identity = previousAddress == null ? sourceAddress : previousAddress;
        String feedTitle = plain(text(channel == null ? root : channel, "title"));
        String origin = feedTitle.isEmpty() ? uri.getHost() : feedTitle;
        NodeList entries = root.getElementsByTagNameNS("*", "feed".equals(name) ? "entry" : "item");
        var output = new ArrayList<Entry>();
        for (int i = 0; i < Math.min(entries.getLength(), 40); i++) {
            Element entry = (Element) entries.item(i);
            String title = plain(text(entry, "title"));
            String summary = plain(first(text(entry, "description"), text(entry, "summary"), text(entry, "content")));
            String link = "";
            for (Node node = entry.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element e && "link".equals(e.getLocalName()) &&
                        (e.getAttribute("rel").isEmpty() || "alternate".equals(e.getAttribute("rel")))) {
                    link = httpsLink(uri, first(e.getAttribute("href"), e.getTextContent()));
                    if (!link.isEmpty()) break;
                }
            }
            if (title.isEmpty() && summary.isEmpty() && link.isEmpty()) continue;
            if (summary.length() > 11000) summary = summary.substring(0, 11000);
            String explicitId = first(text(entry, "guid"), text(entry, "id"));
            String stable = first(explicitId, link, title);
            long published = timestamp(first(text(entry, "pubDate"), text(entry, "published"), text(entry, "date")), Long.MIN_VALUE);
            long revised = timestamp(first(text(entry, "updated"), text(entry, "modified")), Long.MIN_VALUE);
            long stamp = revised <= now + TimeUnit.DAYS.toMillis(2) && revised >= published ? revised : published;
            boolean dated = stamp > 0 && stamp <= now + TimeUnit.DAYS.toMillis(2);
            String publisher = GeneralItems.origin(sourceAddress.toString());
            if (!publisher.equals(GeneralItems.origin(link)) || GeneralItems.linkKey(link) == null) publisher = "";
            String reference = first(explicitId, GeneralItems.linkKey(link) == null ? "" : GeneralItems.linkKey(link));
            if (!reference.isEmpty()) reference = FeedChecks.key(identity + "\n" + reference);
            String body = title + "\n" + summary + (link.isEmpty() ? "" : "\n" + link);
            String revision = dated && stamp == revised && revised != published ? "\nrevision:" + stamp : "";
            output.add(new Entry(origin, body, dated ? stamp : now, "feed:" + identity + "\n" + stable + "\n" + body + revision,
                    new GeneralItems.Feed(reference, publisher, dated), dated && !publisher.isEmpty() && !title.isEmpty() ? link : null));
        }
        return new Parsed(sourceAddress, Collections.unmodifiableList(output), feedTitle);
    }

    private static URI selfAddress(Element feed, URI origin) {
        for (Node node = feed.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element link) || !"link".equals(link.getLocalName()) || !"self".equals(link.getAttribute("rel"))) continue;
            String address = httpsLink(origin, link.getAttribute("href"));
            if (!GeneralItems.origin(origin.toString()).equals(GeneralItems.origin(address))) continue;
            try { return FeedReader.address(address); }
            catch (IllegalArgumentException invalid) { }
        }
        return origin;
    }

    public static String describeFailure(Exception failure) {
        if (failure instanceof FeedException) return failure.getMessage();
        if (failure instanceof SSLException) return "HTTPS 校验失败。";
        if (failure instanceof SocketTimeoutException) return "读取超时。";
        if (failure instanceof UnknownHostException) return "无法解析网页源域名。";
        return "暂时无法读取网页源。";
    }

    static boolean retryable(Exception failure) {
        if (failure instanceof FeedException problem) {
            return problem.status == 408 || problem.status == 429 || problem.status >= 500 && problem.status < 600;
        }
        return failure instanceof IOException && !(failure instanceof SSLException);
    }

    static final class FeedException extends IOException {
        final int status;
        FeedException(String message) { this(message, 0); }
        FeedException(String message, int status) {
            super(message);
            this.status = status;
        }
    }

    private static final class FeedXmlGuard extends DefaultHandler2 {
        @Override public void startDTD(String name, String publicId, String systemId) throws SAXException {
            throw new SAXException("Feed DTDs are disabled");
        }
        @Override public InputSource resolveEntity(String name, String publicId, String base, String systemId) throws SAXException {
            throw new SAXException("External feed entities are disabled");
        }
        @Override public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            throw new SAXException("External feed entities are disabled");
        }
        @Override public void error(SAXParseException invalid) throws SAXException { throw invalid; }
        @Override public void fatalError(SAXParseException invalid) throws SAXException { throw invalid; }
    }

    private static String httpsLink(URI from, String raw) {
        if (raw.trim().isEmpty()) return "";
        try {
            URI resolved = from.resolve(raw.trim());
            if ("https".equalsIgnoreCase(resolved.getScheme()) && resolved.getHost() != null && resolved.getRawUserInfo() == null) {
                return resolved.toASCIIString();
            }
        } catch (IllegalArgumentException ignored) { }
        return "";
    }

    private static long timestamp(String input, long fallback) {
        try { return Instant.parse(input).toEpochMilli(); }
        catch (DateTimeParseException ignored) {
            try { return ZonedDateTime.parse(input, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli(); }
            catch (DateTimeParseException invalid) { return fallback; }
        }
    }

    private static String plain(String text) {
        String stripped = text.replaceAll("(?i)<(?:br|/p|/div)\\s*/?>", "\n").replaceAll("<[^>]*>", "");
        return stripped.replace("&nbsp;", " ").replace("&#160;", " ").replace("\r", "").trim();
    }

    private static Element child(Element parent, String name) {
        for (Node target = parent.getFirstChild(); target != null; target = target.getNextSibling()) {
            if (target instanceof Element element && name.equals(element.getLocalName())) return element;
        }
        return null;
    }

    private static String text(Element parent, String name) {
        Element item = child(parent, name);
        return item == null ? "" : item.getTextContent().trim();
    }

    private static String first(String... values) {
        for (String text : values) if (!text.trim().isEmpty()) return text.trim();
        return "";
    }
}
