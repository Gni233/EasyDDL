package app.luohui.windows;

import app.luohui.core.FeedReader;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.List;
import java.util.Locale;

final class WebFeeds {
    private WebFeeds() {}

    static List<DesktopInbox.Input> load(String input, long now) throws Exception {
        URI target = FeedReader.address(input);
        return FeedReader.load(input, now, configuredProxy(target)).stream()
                .map(entry -> new DesktopInbox.Input(DesktopInbox.Channel.WEB, entry.origin(), entry.body(), entry.time(),
                        null, false, entry.key(), null, entry.feed()))
                .toList();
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

}
