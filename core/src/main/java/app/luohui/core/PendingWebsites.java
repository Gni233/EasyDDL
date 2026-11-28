package app.luohui.core;

import app.luohui.core.Intake.Rule;
import app.luohui.core.PublicWebSuggestions.Candidate;
import app.luohui.core.PublicWebSuggestions.Verified;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;

public final class PendingWebsites {
    private static final long MANUAL = -1;
    private static final long FIRST_RETRY = TimeUnit.MINUTES.toMillis(15);
    private static final long MAX_RETRY = TimeUnit.HOURS.toMillis(6);

    public record Pending(String id, Candidate candidate, int attempts, long nextCheck, String problem) {
        public String summary(boolean enabled, LongFunction<String> date) {
            String status = !enabled ? "已暂停" : problem.isEmpty() ? "等待核对" : problem
                    + (nextCheck == MANUAL ? " · 可手动重试" : " · 下次检查 " + date.apply(nextCheck));
            return candidate.publisher() + " · " + status;
        }
    }

    public record Attempt(Pending pending, Verified verified, String problem, boolean retryable) {}
    public record Completion(Rule rule, List<String> feeds, List<Pending> pending, boolean connected) {}

    private PendingWebsites() {}

    public static List<Pending> approve(List<Pending> existing, List<Candidate> suggestions, List<String> direct, List<String> active) {
        var values = new LinkedHashMap<String, Pending>();
        for (var item : existing) {
            if (!direct.contains(item.candidate.address())) values.put(item.candidate.address(), item);
        }
        for (var candidate : suggestions) values.put(candidate.address(), fresh(candidate));
        FeedReader.addAddresses(active, new ArrayList<>(values.keySet()));
        return Collections.unmodifiableList(new ArrayList<>(values.values()));
    }

    private static Pending fresh(Candidate candidate) {
        return new Pending(UUID.randomUUID().toString(), candidate, 0, 0, "");
    }

    public static List<Pending> edit(List<Pending> waiting, String id, boolean retry) {
        var next = new ArrayList<Pending>();
        for (var item : waiting) {
            if (!item.id.equals(id)) next.add(item);
            else if (retry) next.add(fresh(item.candidate));
        }
        return Collections.unmodifiableList(next);
    }

    public static Pending next(List<Pending> waiting) {
        return waiting.stream().filter(item -> item.nextCheck != MANUAL)
                .min(Comparator.comparingLong(Pending::nextCheck)).orElse(null);
    }

    public static Attempt check(Pending pending, FeedDiscovery.Connections connections) throws InterruptedException {
        try {
            return new Attempt(pending, PublicWebSuggestions.verify(pending.candidate, connections), "", false);
        } catch (InterruptedException stopped) {
            throw stopped;
        } catch (Exception unavailable) {
            return new Attempt(pending, null, FeedReader.describeFailure(unavailable), FeedReader.retryable(unavailable));
        }
    }

    public static Completion complete(Rule rule, List<String> feeds, List<Pending> waiting, Attempt result, long now) {
        int index = waiting.indexOf(result.pending);
        if (index < 0 || !rule.sources().contains(Intake.Source.IMPORT)) return null;
        var next = new ArrayList<>(waiting);
        if (result.verified != null) {
            try {
                String address = result.verified.address();
                var sources = FeedReader.addAddresses(feeds, Collections.singletonList(address));
                var scopes = new LinkedHashMap<>(rule.webScopes());
                if (result.pending.candidate.address().equals(address)) scopes.put(address, result.verified.scope());
                else scopes.putIfAbsent(address, result.verified.scope());
                var checked = new LinkedHashSet<>(rule.verifiedWebsites());
                checked.add(address);
                var names = new LinkedHashMap<>(rule.websiteNames());
                var candidate = result.pending.candidate;
                var previous = names.get(address);
                if (previous == null || previous.discoveryAddress().isEmpty() && previous.publisher().equals(candidate.publisher())
                        && previous.section() == candidate.section()) {
                    names.put(address, new PublicWebSuggestions.WebsiteName(candidate.publisher(), candidate.section(), candidate.address()));
                }
                next.remove(index);
                return new Completion(rule.withWebScopes(scopes).withWebsiteVerification(checked, names), sources,
                        Collections.unmodifiableList(next), true);
            } catch (IllegalArgumentException limit) {
                result = new Attempt(result.pending, null, limit.getMessage(), false);
            }
        }
        int attempts = Math.min(result.pending.attempts + 1, 6);
        long retry = result.retryable ? now + Math.min(MAX_RETRY, FIRST_RETRY << (attempts - 1)) : MANUAL;
        next.set(index, new Pending(result.pending.id, result.pending.candidate, attempts, retry, result.problem));
        return new Completion(rule, feeds, Collections.unmodifiableList(next), false);
    }

    public static String encode(List<Pending> waiting) {
        if (waiting.isEmpty()) return "";
        try {
            var entries = new JSONArray();
            for (var item : waiting) {
                var candidate = item.candidate;
                entries.put(new JSONObject().put("id", item.id).put("publisher", candidate.publisher())
                        .put("address", candidate.address()).put("scope", ModelRules.scopeObject(candidate.scope()))
                        .put("section", candidate.section().name()).put("attempts", item.attempts)
                        .put("next", item.nextCheck).put("problem", item.problem));
            }
            return entries.toString();
        } catch (Exception invalid) { throw new IllegalArgumentException("无法保存待接入网页。", invalid); }
    }

    public static List<Pending> decode(String stored) {
        if (stored.isEmpty()) return Collections.emptyList();
        try {
            var data = new JSONArray(stored);
            var waiting = new ArrayList<Pending>();
            var ids = new LinkedHashSet<String>();
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.getJSONObject(i);
                String id = item.getString("id");
                if (!UUID.fromString(id).toString().equals(id) || !ids.add(id)) throw new IllegalArgumentException();
                var candidate = new Candidate(item.getString("publisher"), item.getString("address"),
                        ModelRules.readScope(item.getJSONObject("scope")), PublicWebSuggestions.Section.valueOf(item.getString("section")));
                int attempts = item.getInt("attempts");
                long next = item.getLong("next");
                String problem = item.getString("problem");
                if (attempts < 0 || attempts > 6 || next < MANUAL || problem.length() > 240) throw new IllegalArgumentException();
                waiting.add(new Pending(id, candidate, attempts, next, problem));
            }
            return Collections.unmodifiableList(waiting);
        } catch (Exception invalid) { throw new IllegalArgumentException("无法读取待接入网页。", invalid); }
    }
}
