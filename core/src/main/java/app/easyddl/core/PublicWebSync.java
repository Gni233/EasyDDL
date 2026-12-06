package app.easyddl.core;

import app.easyddl.core.PublicWebSuggestions.Candidate;
import app.easyddl.core.PublicWebSuggestions.Section;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Carries confirmed public discovery recipes. Each receiving device checks the publisher before using a new source. */
public final class PublicWebSync {
    static final int MAX_RECORDS = 256;
    private static final String UCAS_UNDERGRAD = "https://bkjy.ucas.edu.cn/";
    private static final String UCAS_NAME = "中国科学院大学本科教育网";
    private static final Pattern SECTION_PATH = Pattern.compile(
            "/(?:(?:blog|news|notice|notices|announcements|updates|release|releases|changelog|rss|atom|feed|feeds)/){0,3}"
                    + "(?:blog|news|notice|notices|announcements|updates|release|releases|changelog|rss|atom|feed|feeds|index)?"
                    + "(?:\\.(?:atom|rss|xml|html?))?/?");
    private static final Pattern RELEASE_PATH = Pattern.compile("/[A-Za-z0-9_.-]{1,80}/[A-Za-z0-9_.-]{1,100}/releases(?:\\.atom)?/?");

    public record Catalog(Map<String, Candidate> websites, Set<String> removed) {
        public Catalog {
            websites = Map.copyOf(websites);
            removed = Set.copyOf(removed);
        }
    }

    public record Observation(Map<String, Candidate> confirmed, Set<String> present, Set<String> remembered) {
        public Observation {
            confirmed = Map.copyOf(confirmed);
            present = Set.copyOf(present);
            remembered = Set.copyOf(remembered);
        }
    }

    public record Restored(Intake.Rule rule, List<String> feeds, List<PendingWebsites.Pending> pending, Set<String> remembered) {
        public Restored {
            feeds = List.copyOf(feeds);
            pending = List.copyOf(pending);
            remembered = Set.copyOf(remembered);
        }
    }

    private PublicWebSync() {}

    static boolean validKey(String key) {
        try {
            var uri = PublicWebSuggestions.publicHost(key);
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            String path = uri.getRawPath();
            if (!key.equals("https://" + host + path) || uri.getRawQuery() != null || !uri.normalize().equals(uri)) return false;
            if (key.equals(PublicSources.UCAS_NOTICES)) return true;
            return SECTION_PATH.matcher(path).matches() || host.equals("github.com") && RELEASE_PATH.matcher(path).matches();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static String publicAddress(String raw) {
        var uri = FeedReader.address(raw);
        String path = uri.getRawPath();
        if (uri.getRawQuery() != null || (uri.getPort() != -1 && uri.getPort() != 443)) return null;
        String address = "https://" + uri.getHost().toLowerCase(Locale.ROOT) + (path.isEmpty() ? "/" : path);
        return validKey(address) ? address : null;
    }

    static boolean portable(Candidate candidate) {
        return validKey(candidate.address()) && !candidate.scope().calendar() && !candidate.scope().kinds().isEmpty();
    }

    private static Candidate recorded(Intake.Rule rule, String address) {
        var scope = rule.webScopes().get(address);
        if (scope == null || scope.calendar() || scope.kinds().isEmpty()) return null;
        try {
            String safe = publicAddress(address);
            if (UCAS_UNDERGRAD.equals(safe) && rule.websiteNames().get(address) == null) {
                return new Candidate(UCAS_NAME, safe, scope, Section.ANY);
            }
            var named = rule.websiteNames().get(address);
            if (!rule.verifiedWebsites().contains(address) || named == null || named.discoveryAddress().isEmpty()) return null;
            var seed = URI.create(named.discoveryAddress());
            if (!uriOnHost(address, seed)) return null;
            String discovery = publicAddress(named.discoveryAddress());
            if (discovery == null) return null;
            var candidate = new Candidate(named.publisher(), discovery, scope, named.section());
            return portable(candidate) ? candidate : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean uriOnHost(String address, URI seed) {
        var uri = FeedReader.address(address);
        // A verified feed may move within its public site. Only the discovery seed is shared.
        return uri.getRawQuery() == null && uri.getHost().equalsIgnoreCase(seed.getHost())
                && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    public static String publicationOrigin(Intake.Rule rule, String address) {
        return address == null || recorded(rule, address) == null ? "" : GeneralItems.origin(address);
    }

    public static Map<String, String> publicationOrigins(Intake.Rule rule, List<String> feeds) {
        var origins = new LinkedHashMap<String, String>();
        for (String address : feeds) {
            String origin = publicationOrigin(rule, address);
            if (!origin.isEmpty()) origins.put(AgendaSource.websiteKey(address), origin);
        }
        return Map.copyOf(origins);
    }

    public static String originalOrigin(Map<String, String> origins, String provenance, long time) {
        String match = "";
        for (String key : AgendaSource.receipts(provenance, time).keySet()) {
            String site = origins.get(key);
            if (site == null) continue;
            if (!match.isEmpty() && !site.equals(match)) return "";
            match = site;
        }
        return match;
    }

    static Observation capture(Intake.Rule rule, List<String> feeds, List<PendingWebsites.Pending> waiting, Set<String> remembered) {
        var confirmed = confirmed(rule, feeds);
        var records = new LinkedHashMap<String, Candidate>();
        confirmed.forEach((id, matches) -> {
            if (matches.size() == 1) records.put(id, recorded(rule, matches.get(0)));
        });
        var present = new LinkedHashSet<>(confirmed.keySet());
        for (String address : feeds) {
            var direct = publicAddress(address);
            if (direct != null) present.add(direct);
            var name = rule.websiteNames().get(address);
            if (name != null && !name.discoveryAddress().isEmpty()) {
                var discovery = publicAddress(name.discoveryAddress());
                if (discovery != null) present.add(discovery);
            }
        }
        for (var pending : waiting) {
            var candidate = pending.candidate();
            present.add(candidate.address());
            if (remembered.contains(candidate.address()) && !confirmed.containsKey(candidate.address()) && portable(candidate)) {
                records.putIfAbsent(candidate.address(), candidate);
            }
        }
        return new Observation(records, present, remembered);
    }

    private static Map<String, List<String>> confirmed(Intake.Rule rule, List<String> feeds) {
        var matches = new LinkedHashMap<String, List<String>>();
        for (String address : feeds) {
            var recipe = recorded(rule, address);
            if (recipe != null) matches.computeIfAbsent(recipe.address(), ignored -> new ArrayList<>()).add(address);
        }
        return matches;
    }

    public static Restored restore(Catalog catalog, Intake.Rule rule, List<String> feeds, List<PendingWebsites.Pending> waiting,
                                   Set<String> remembered) {
        if (catalog.websites().isEmpty() && catalog.removed().isEmpty()) return new Restored(rule, feeds, waiting, remembered);
        var sources = new ArrayList<>(feeds);
        var pending = new ArrayList<>(waiting);
        var scopes = new LinkedHashMap<>(rule.webScopes());
        var offered = new LinkedHashSet<>(remembered);
        var confirmed = confirmed(rule, feeds);
        for (String key : catalog.removed()) {
            if (!offered.contains(key)) continue;
            var matches = confirmed.getOrDefault(key, List.of());
            if (matches.size() == 1) {
                sources.remove(matches.get(0));
                scopes.remove(matches.get(0));
            }
            pending.removeIf(site -> site.candidate().address().equals(key));
        }
        for (var entry : new TreeMap<>(catalog.websites()).entrySet()) {
            String key = entry.getKey();
            var recipe = entry.getValue();
            var matches = confirmed.getOrDefault(key, List.of());
            if (matches.size() == 1) {
                String active = matches.get(0);
                if (samePublisher(recorded(rule, active), recipe)) {
                    scopes.put(active, recipe.scope());
                    offered.add(key);
                }
            }
            if (!matches.isEmpty() || sources.stream().anyMatch(address -> key.equals(publicAddress(address)))) continue;
            var already = pending.stream().filter(site -> site.candidate().address().equals(key)).findFirst().orElse(null);
            if (already != null && (!offered.contains(key) || !samePublisher(already.candidate(), recipe))) continue;
            if (already == null && (offered.contains(key) || !rule.sources().contains(Intake.Source.IMPORT))) continue;
            if (already != null && already.candidate().equals(recipe)) continue;
            if (!offered.contains(key) && offered.size() >= MAX_RECORDS) continue;
            try {
                pending = new ArrayList<>(PendingWebsites.approve(pending, List.of(recipe), List.of(), sources));
                offered.add(key);
            } catch (IllegalArgumentException full) {
                // A device with no room for the source keeps its current connections.
            }
        }
        return new Restored(rule.withWebScopes(scopes).keepWebScopes(sources), sources, pending, offered);
    }

    private static boolean samePublisher(Candidate local, Candidate remote) {
        return local != null && local.section() == remote.section()
                && Intake.normalize(local.publisher()).equals(Intake.normalize(remote.publisher()));
    }

    public static String encodeRemembered(Set<String> keys) {
        return keys.stream().sorted().collect(Collectors.joining("\n"));
    }

    public static Set<String> decodeRemembered(String encoded) {
        if (encoded.isEmpty()) return Set.of();
        var keys = new LinkedHashSet<String>();
        for (String key : encoded.split("\n")) if (validKey(key) && keys.size() < MAX_RECORDS) keys.add(key);
        return Set.copyOf(keys);
    }

    static JSONObject encode(Candidate candidate) throws Exception {
        return new JSONObject().put("publisher", candidate.publisher()).put("section", candidate.section().name())
                .put("scope", ModelRules.scopeObject(candidate.scope()));
    }

    static Candidate decode(String key, JSONObject encoded) throws Exception {
        var candidate = new Candidate(encoded.getString("publisher"), key, ModelRules.readScope(encoded.getJSONObject("scope")),
                Section.valueOf(encoded.getString("section")));
        if (!key.equals(candidate.address()) || !portable(candidate)) throw new IllegalArgumentException("同步的公开网页来源无效。");
        return candidate;
    }

    static Map<String, Candidate> readBaseline(JSONObject data) throws Exception {
        if (data == null) return Map.of();
        if (data.length() > MAX_RECORDS) throw new IllegalArgumentException("公开网页来源超出范围。");
        var values = new LinkedHashMap<String, Candidate>();
        for (var keys = data.keys(); keys.hasNext(); ) {
            String key = keys.next();
            values.put(key, decode(key, data.getJSONObject(key)));
        }
        return Collections.unmodifiableMap(values);
    }

    static Map<String, Candidate> changes(Catalog known, Map<String, Candidate> previous, Observation current) {
        var changed = new LinkedHashMap<String, Candidate>();
        current.confirmed().forEach((key, next) -> {
            if (!Objects.equals(previous.get(key), next) && !Objects.equals(known.websites().get(key), next)) changed.put(key, next);
        });
        known.websites().keySet().forEach(key -> {
            if (!current.present().contains(key) && (previous.containsKey(key) || current.remembered().contains(key))) changed.put(key, null);
        });
        return changed;
    }
}
