package app.luohui.windows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXParseException;

final class WebFeeds {
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    private WebFeeds() {}

    static URI address(String input) {
        URI uri;
        try {
            uri = URI.create(input.trim());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("请输入有效的 HTTPS 地址。");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null || input.length() > 2048) {
            throw new IllegalArgumentException("请输入不含账号和锚点的 HTTPS 网页源地址。");
        }
        return uri;
    }

    static List<DesktopInbox.Input> load(String input, long now) throws Exception {
        URI uri = address(input);
        Proxy proxy = configuredProxy(uri);
        var url = uri.toURL();
        var connection = (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "Luohui/0.1.0");
        connection.setRequestProperty("Accept", "application/rss+xml,application/atom+xml,application/xml,text/xml");
        try {
            int status = connection.getResponseCode();
            if (status >= 300 && status < 400) throw new IOException("地址发生跳转，请改用最终的网页源地址。");
            if (status != 200) throw new IOException("网页源地址返回 HTTP " + status + "。");
            try (var stream = connection.getInputStream()) {
                byte[] data = stream.readNBytes(MAX_BYTES + 1);
                if (data.length > MAX_BYTES) throw new IOException("这个网页源文件超过 2 MB。");
                return parse(data, uri, now);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static Proxy configuredProxy(URI target) {
        String skip = System.getenv("NO_PROXY");
        String host = target.getHost().toLowerCase(Locale.ROOT);
        int port = target.getPort() < 0 ? 443 : target.getPort();
        if (skip != null) {
            for (String value : skip.split(",")) {
                String pattern = value.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\*?\\.", "");
                if (pattern.equals("*") || pattern.equals(host + ":" + port) || !pattern.isEmpty() &&
                        (pattern.equals(host) || host.endsWith("." + pattern))) return Proxy.NO_PROXY;
            }
        }
        String address = System.getenv("HTTPS_PROXY");
        if (address == null || address.isBlank()) return null;
        try {
            URI proxy = URI.create(address.contains("://") ? address : "http://" + address);
            if ("http".equalsIgnoreCase(proxy.getScheme()) && proxy.getHost() != null && proxy.getRawUserInfo() == null) {
                return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(proxy.getHost(),
                        proxy.getPort() < 0 ? 80 : proxy.getPort()));
            }
        } catch (IllegalArgumentException ignored) {}
        return null;
    }

    static List<DesktopInbox.Input> parse(byte[] data, URI uri, long now) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new ErrorHandler() {
            @Override public void warning(SAXParseException error) throws SAXParseException { throw error; }
            @Override public void error(SAXParseException error) throws SAXParseException { throw error; }
            @Override public void fatalError(SAXParseException error) throws SAXParseException { throw error; }
        });
        Element root;
        try {
            root = builder.parse(new ByteArrayInputStream(data)).getDocumentElement();
        } catch (SAXParseException invalid) {
            throw new IOException("该地址没有返回可读取的 RSS 或 Atom。");
        }
        String name = root.getLocalName();
        if (!List.of("rss", "feed", "RDF").contains(name)) throw new IOException("该地址没有返回 RSS 或 Atom。");
        Element channel = child(root, "channel");
        String origin = plain(text(channel == null ? root : channel, "title"));
        if (origin.isEmpty()) origin = uri.getHost();
        NodeList entries = root.getElementsByTagNameNS("*", "feed".equals(name) ? "entry" : "item");
        ArrayList<DesktopInbox.Input> output = new ArrayList<>();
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
            String stable = first(text(entry, "guid"), text(entry, "id"), link, title);
            String stamp = first(text(entry, "pubDate"), text(entry, "published"), text(entry, "updated"), text(entry, "date"));
            long captured = timestamp(stamp, now);
            String message = title + "\n" + summary + (link.isEmpty() ? "" : "\n" + link);
            String key = "feed:" + uri + "\n" + stable + "\n" + message;
            output.add(new DesktopInbox.Input(DesktopInbox.Channel.WEB, origin, message, captured, null, false, key));
        }
        return output;
    }

    private static String httpsLink(URI from, String raw) {
        if (raw.isBlank()) return "";
        try {
            URI resolved = from.resolve(raw.trim());
            if ("https".equalsIgnoreCase(resolved.getScheme()) && resolved.getHost() != null && resolved.getRawUserInfo() == null) {
                return resolved.toASCIIString();
            }
        } catch (IllegalArgumentException ignored) {}
        return "";
    }

    private static long timestamp(String input, long fallback) {
        try {
            return Instant.parse(input).toEpochMilli();
        } catch (DateTimeParseException ignored) {
            try {
                return ZonedDateTime.parse(input, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
            } catch (DateTimeParseException invalid) {
                return fallback;
            }
        }
    }

    private static String plain(String text) {
        String stripped = text.replaceAll("(?i)<(?:br|/p|/div)\\s*/?>", "\n").replaceAll("<[^>]*>", "");
        return stripped.replace("&nbsp;", " ").replace("&#160;", " ").replace("\\r", "").trim();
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
        for (String text : values) if (!text.isBlank()) return text.trim();
        return "";
    }
}
