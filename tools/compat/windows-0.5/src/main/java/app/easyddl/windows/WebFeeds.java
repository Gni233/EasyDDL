package app.easyddl.windows;

import app.easyddl.core.FeedDiscovery;
import app.easyddl.core.FeedChecks;
import app.easyddl.core.CalendarCoverage;
import app.easyddl.core.AnnouncementHistory;
import app.easyddl.core.PublicWebSuggestions;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class WebFeeds {
    private WebFeeds() {}

    record Loaded(String address, List<DesktopInbox.Input> entries, int announcements, AnnouncementHistory.Progress history,
                  Map<String, Long> articles, CalendarCoverage calendar) {}

    static Loaded load(String input, String resolved, long now) throws Exception {
        return load(input, resolved, null, null, now);
    }

    static Loaded load(String input, String resolved, AnnouncementHistory.Progress history, AnnouncementHistory.Scope scope, long now) throws Exception {
        return load(input, resolved, history, scope, null, now);
    }

    static Loaded load(String input, String resolved, AnnouncementHistory.Progress history, AnnouncementHistory.Scope scope,
                       Map<String, Long> articles, long now) throws Exception {
        return load(input, resolved, history, scope, articles, now, false);
    }

    static Loaded load(String input, String resolved, AnnouncementHistory.Progress history, AnnouncementHistory.Scope scope,
                       Map<String, Long> articles, long now, boolean verifiedWebsite) throws Exception {
        return load(input, resolved == null ? null : new FeedChecks.Route(resolved, ""), history, scope, articles, now, verifiedWebsite, null);
    }

    static Loaded load(String input, FeedChecks.Route route, AnnouncementHistory.Progress history, AnnouncementHistory.Scope scope,
                       Map<String, Long> articles, long now, boolean verifiedWebsite, PublicWebSuggestions.WebsiteName name) throws Exception {
        FeedDiscovery.Connections connections = verifiedWebsite ? PublicWebSuggestions.guarded(WebFeeds::open) : WebFeeds::open;
        var loaded = FeedDiscovery.load(input, route, history, scope, articles, now, name, connections);
        var entries = loaded.entries().stream()
                .map(entry -> new DesktopInbox.Input(DesktopInbox.Channel.WEB, entry.origin(), entry.body(), entry.time(),
                        null, false, entry.key(), null, entry.feed(), input))
                .toList();
        return new Loaded(loaded.address(), entries, loaded.announcements(), loaded.history(), loaded.articleChecks(), loaded.calendar());
    }

    static HttpURLConnection open(URI target) throws IOException {
        var proxy = configuredProxy(target);
        var url = target.toURL();
        return (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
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
