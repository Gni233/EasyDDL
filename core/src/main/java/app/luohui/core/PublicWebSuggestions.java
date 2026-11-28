package app.luohui.core;

import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class PublicWebSuggestions {
    private static final Pattern WEB_REQUEST = Pattern.compile(
            "官网|官方网站|官方网页|官方博客|公开网页|公开公告|网页|网站|博客|版本发布|版本更新|新版本|rss|atom|blog|releases|changelog");
    private static final Pattern LABEL = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} .+&_-]{1,47}");
    private static final Pattern DOMAIN = Pattern.compile(
            "(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+(?:[a-z]{2,63}|xn--[a-z0-9-]{2,59})");
    private static final Pattern LOCAL_SUFFIX = Pattern.compile("(?i)\\.(?:localhost|local|internal|lan|home|corp|invalid|test|example|onion)$");

    public record Candidate(String publisher, String address, Intake.Scope scope, String request) {
        public String preview() { return publisher + " · " + scope.summary() + "\n" + address; }
    }
    public record Verified(String address, Intake.Scope scope) {}

    private PublicWebSuggestions() {}

    static Candidate candidate(String publisher, String address, Intake.Scope scope, String instruction) {
        String name = publisher.trim();
        if (!LABEL.matcher(name).matches() || WEB_REQUEST.matcher(name).matches()) {
            throw new IllegalArgumentException("模型建议需要引用要求中明确写出的发布方。");
        }
        var pasted = FeedReader.mentionedAddresses(instruction);
        String text = Intake.normalize(FeedReader.withoutLinks(PublicSources.maskAddresses(instruction, pasted)));
        for (String clause : PublicSources.clauses(text)) {
            if (WEB_REQUEST.matcher(clause).find() && namesPublisher(clause, name) && !clause.contains("「网页源 ")
                    && !PublicSources.mentionsChatOrCourse(clause) && PublicSources.canSuggest(clause)) {
                URI uri = publicHost(address);
                if (uri.getRawQuery() != null || uri.getRawPath().length() > 500) {
                    throw new IllegalArgumentException("模型建议需要使用公开栏目的 HTTPS 地址。");
                }
                return new Candidate(name, uri.normalize().toString(), scope, clause);
            }
        }
        throw new IllegalArgumentException("模型建议超出了这次要求的公开网页范围。");
    }

    static boolean namesPublisher(String text, String publisher) {
        String name = Intake.normalize(publisher);
        String normalized = Intake.normalize(text);
        if (!name.matches("[a-z0-9].*[a-z0-9]|[a-z0-9]")) return normalized.contains(name);
        return Pattern.compile("(?<![a-z0-9])" + Pattern.quote(name) + "(?![a-z0-9])").matcher(normalized).find();
    }

    public static List<Verified> verify(List<Candidate> candidates, FeedDiscovery.Connections connections) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        var verified = new ArrayList<Verified>();
        FeedDiscovery.Connections publicConnections = guarded(connections);
        for (Candidate candidate : candidates) {
            try {
                String address = FeedDiscovery.verifyPublic(candidate, publicConnections, until);
                verified.add(new Verified(address, candidate.scope()));
            } catch (InterruptedException cancelled) {
                throw cancelled;
            } catch (Exception failure) {
                throw new FeedReader.FeedException(candidate.publisher() + " · " + FeedReader.describeFailure(failure));
            }
        }
        return Collections.unmodifiableList(verified);
    }

    public static FeedDiscovery.Connections guarded(FeedDiscovery.Connections connections) {
        return address -> {
            URI checked = publicHost(address.toString());
            for (InetAddress ip : InetAddress.getAllByName(checked.getHost())) {
                if (!publicNetwork(ip)) throw new FeedReader.FeedException("网页域名未解析到公网。");
            }
            return connections.open(checked);
        };
    }

    private static URI publicHost(String input) {
        URI address = FeedReader.address(input);
        String host = address.getHost().toLowerCase(Locale.ROOT);
        if ((address.getPort() != -1 && address.getPort() != 443) || !DOMAIN.matcher(host).matches()
                || LOCAL_SUFFIX.matcher(host).find()) {
            throw new IllegalArgumentException("网页建议需要使用公开 HTTPS 域名。");
        }
        return address;
    }

    static boolean publicNetwork(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int first = bytes[0] & 255;
        int second = bytes[1] & 255;
        int third = bytes[2] & 255;
        if (bytes.length == 16) {
            // Only global-unicast space, excluding transition and IETF special-use blocks.
            return first >= 0x20 && first <= 0x3f && !(first == 0x20 && second == 0x02)
                    && !(first == 0x20 && second == 0x01 && (third < 2 || third == 0x0d && (bytes[3] & 255) == 0xb8))
                    && !(first == 0x3f && second == 0xff);
        }
        return first > 0 && first < 224 && !(first == 100 && second >= 64 && second < 128)
                && !(first == 192 && (second == 0 && (third == 0 || third == 2) || second == 88 && third == 99))
                && !(first == 198 && (second == 18 || second == 19 || second == 51 && third == 100))
                && !(first == 203 && second == 0 && third == 113);
    }
}
