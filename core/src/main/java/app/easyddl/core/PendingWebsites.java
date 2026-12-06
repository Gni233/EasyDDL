package app.easyddl.core;

import app.easyddl.core.Intake.Rule;
import app.easyddl.core.PublicWebSuggestions.Candidate;
import app.easyddl.core.PublicWebSuggestions.Verified;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class PendingWebsites {
    public static final String CORRECT_ADDRESS = "更正地址";
    private static final long MANUAL = -1;
    private static final long FIRST_RETRY = TimeUnit.MINUTES.toMillis(15);
    private static final long MAX_RETRY = TimeUnit.HOURS.toMillis(6);
    private static final Pattern ADDRESS_CORRECTION = Pattern.compile("^(?:请\\s*)?(?:把\\s*)?(.+?)\\s*(?:的)?(?:地址|网址|链接)"
            + "\\s*(?:改|换|更正|更新)(?:成|为)\\s*[:：]?\\s*((?i:https?://)[^\\s，；。！？]+)[。！]?$");

    public record Pending(String id, Candidate candidate, int attempts, long nextCheck, String problem) {
        public String summary(boolean enabled, LongFunction<String> date) {
            String status = !enabled ? "已暂停" : problem.isEmpty() ? "等待核对" : problem
                    + (nextCheck == MANUAL ? " · 可手动重试" : " · 下次检查 " + date.apply(nextCheck));
            return candidate.publisher() + " · " + status;
        }
    }

    public record Attempt(Pending pending, Verified verified, String problem, boolean retryable) {}
    public record Completion(Rule rule, List<String> feeds, List<Pending> pending, boolean connected) {}

    public record Correction(String id, Pending replacement) {
        IntakeConnections.Setup prepare(InstructionPlan.Snapshot snapshot) {
            var candidate = replacement.candidate();
            var pending = snapshot.pending().stream().map(site -> site.id().equals(id) ? replacement : site).collect(Collectors.toList());
            boolean enabled = snapshot.intake().sources().contains(Intake.Source.IMPORT);
            String state = enabled ? "保存后重新核对" : "网页汇入已暂停";
            String preview = new PublicWebSuggestions.WebsiteName(candidate.publisher(), candidate.section()).label()
                    + " · " + candidate.scope().summary() + "\n" + candidate.address() + "\n" + state;
            return new IntakeConnections.Setup(snapshot.intake(), snapshot.feeds(), pending,
                    new IntakeConnections(false, IntakeConnections.Course.NONE, false, false, List.of(), preview));
        }
    }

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

    static Correction correctAddress(List<Pending> waiting, List<String> active, String id, String input) {
        var selected = waiting.stream().filter(item -> item.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("这条网页接入请求已改变，请从汇入状态重新打开。"));
        var saved = selected.candidate();
        var supplied = PublicWebSuggestions.publicHost(input).normalize();
        if (supplied.getRawQuery() != null) throw new IllegalArgumentException("请填写不带查询参数的公开栏目地址。");
        String address = canonical(supplied);
        if (address.equals(canonical(FeedReader.address(saved.address())))) {
            throw new IllegalArgumentException("地址未变化。可用「重试」重新核对原地址。");
        }
        if (active.stream().anyMatch(value -> address.equals(canonical(FeedReader.address(value))))
                || waiting.stream().anyMatch(item -> address.equals(canonical(FeedReader.address(item.candidate().address()))))) {
            throw new IllegalArgumentException("此地址已有汇入范围，请核对要更正的栏目地址。");
        }
        return new Correction(id, fresh(new Candidate(saved.publisher(), address, saved.scope(), saved.section())));
    }

    private static String canonical(URI address) {
        if (address.getRawQuery() != null || address.getPort() != -1 && address.getPort() != 443) return address.toString();
        var path = address.normalize().getRawPath();
        return "https://" + address.getHost().toLowerCase(Locale.ROOT) + (path.isEmpty() ? "/" : path);
    }

    static InstructionPlan correctionReply(String text, InstructionPlan.Snapshot snapshot) {
        var match = ADDRESS_CORRECTION.matcher(text);
        if (!match.matches()) return null;
        String target = compact(match.group(1).replaceFirst("^[「“]", "").replaceFirst("[」”]$", ""));
        List<Pending> matches;
        if (RememberedWebsite.referred(target)) {
            var turns = snapshot.memory().turns();
            List<String> ids = List.of();
            for (int i = turns.size() - 1; i >= 0 && ids.isEmpty(); i--) ids = turns.get(i).websiteIds();
            if (ids.size() > 1) throw new IllegalArgumentException("上次确认了多个网页，请写明要更正的发布方和栏目。");
            String last = ids.isEmpty() ? "" : ids.get(0);
            matches = snapshot.pending().stream().filter(site -> last.equals(RememberedWebsite.id(site.candidate().address()))).collect(Collectors.toList());
        } else {
            matches = snapshot.pending().stream().filter(site -> named(site.candidate(), target)).collect(Collectors.toList());
            if (matches.isEmpty() && !PublicWebSuggestions.webRequest(target) && !target.contains("栏目") && !target.contains("通知公告")) return null;
        }
        if (matches.size() != 1) throw new IllegalArgumentException(matches.isEmpty()
                ? "没有找到对应的待接入网页。可在「设置 → 网页汇入」核对来源。"
                : "有多个待接入网页对应这个名称，请写明栏目，或从「待接入网页」选择。");
        return InstructionPlan.correctWebsiteAddress(match.group(2), snapshot, matches.get(0).id());
    }

    private static boolean named(Candidate candidate, String target) {
        String publisher = compact(candidate.publisher());
        String label = compact(new PublicWebSuggestions.WebsiteName(candidate.publisher(), candidate.section()).label());
        return target.equals(publisher) || target.equals(publisher + "官网") || target.equals(label)
                || target.equals(publisher + "官网" + label.substring(publisher.length()));
    }

    private static String compact(String text) { return Intake.normalize(text).replace(" ", ""); }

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
                if (feeds.contains(address) && !result.pending.candidate.address().equals(address)) {
                    throw new IllegalArgumentException("找到了已接入的栏目，请核对这条来源的地址。");
                }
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
                    names.put(address, new PublicWebSuggestions.WebsiteName(candidate.publisher(), candidate.section(), result.verified.discoveryAddress()));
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
