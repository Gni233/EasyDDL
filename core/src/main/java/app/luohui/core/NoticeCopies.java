package app.luohui.core;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Objects;
import java.util.regex.Pattern;

public final class NoticeCopies {
    public static final long WINDOW = Duration.ofDays(3).toMillis();
    public static final int MAX_PEERS = 120;
    private static final Pattern ADDRESS = Pattern.compile("(?i)[a-z][a-z0-9+.-]*://|\\bwww\\.");
    private static final Pattern RELATIVE = Pattern.compile("今天|今晚|今早|今日|当日|明天|明晚|明日|翌日|后天|昨天|昨日"
            + "|[本上下这]周|(?:周|星期)[一二三四五六日天]|(?:[0-9一二三四五六七八九十]+|几)[天日周](?:前|后|内)");

    private NoticeCopies() {}

    public record Original(ItemRules.Source source, String body, String link, long observedAt, boolean verifiedPage) {}
    public record Proof(ItemRules.Source source, String key, String page, long observedAt, boolean relative, Long due) {}

    public static Proof incoming(Intake.Candidate candidate, ItemRules.Source source, String body, long observedAt, GeneralItems.Feed feed) {
        if ((candidate.kind() != Intake.Kind.REFERENCE && candidate.kind() != Intake.Kind.OTHER) || candidate.isChange()) return null;
        boolean page = source == ItemRules.Source.WEB && feed != null && !feed.reference().isEmpty()
                && (candidate.kind() == Intake.Kind.REFERENCE && feed.dated() && !feed.publisher().isEmpty()
                    && GeneralItems.origin(candidate.link()).equals(feed.publisher()) || GeneralItems.topicArticle(feed));
        return proof(new Original(source, body, candidate.link(), observedAt, page), candidate.due());
    }

    public static boolean verifiedPage(GeneralItems.State state, String origin, String link) {
        return !state.reference().isEmpty() && (SignupMatch.inspected(origin)
                || !state.publisher().isEmpty() && state.publisher().equals(GeneralItems.origin(link)));
    }

    public static boolean matches(Proof incoming, GeneralItems.Item item, Collection<Original> originals, ZoneId zone) {
        if (!accepts(incoming, item)) return false;
        if (item.link() != null) return near(incoming, latestPage(item, originals), zone);
        for (var original : originals) {
            if (original.source() != incoming.source() && near(incoming, proof(original, item.due()), zone)) return true;
        }
        return false;
    }

    public static boolean confirmedRefresh(Proof incoming, GeneralItems.Item item, Collection<Original> originals, GeneralItems.Feed feed) {
        if (incoming == null || incoming.page() == null || item.attention() || item.state().status() != GeneralItems.Status.OPEN
                || !item.state().matches(feed) || !Objects.equals(incoming.due(), item.due())) return false;
        return incoming.equals(latestPage(item, originals));
    }

    public static boolean competingPublication(Proof incoming, GeneralItems.Item item, Collection<Original> originals, ZoneId zone) {
        if (incoming == null || incoming.page() == null || incoming.page().equals(GeneralItems.linkKey(item.link()))) return false;
        return near(incoming, latestPage(item, originals), zone);
    }

    public static boolean whollyForwarded(Proof incoming, GeneralItems.Item item, Collection<Original> originals, ZoneId zone) {
        return incoming != null && incoming.page() != null && accepts(incoming, item) && !originals.isEmpty()
                && originals.stream().allMatch(original -> original.source() != ItemRules.Source.WEB
                        && near(incoming, proof(original, item.due()), zone));
    }

    private static boolean accepts(Proof incoming, GeneralItems.Item item) {
        return incoming != null && !item.attention() && item.state().status() == GeneralItems.Status.OPEN
                && (incoming.due() == null || item.due() == null || incoming.due().equals(item.due()))
                && (incoming.page() == null || item.link() == null && item.state().reference().isEmpty()
                    && (item.due() == null || incoming.due() != null));
    }

    private static Proof latestPage(GeneralItems.Item item, Collection<Original> originals) {
        String canonical = GeneralItems.linkKey(item.link());
        if (canonical == null) return null;
        long latest = 0;
        Proof result = null;
        boolean conflict = false;
        for (var original : originals) {
            if (!original.verifiedPage() || original.observedAt() < latest || !canonical.equals(GeneralItems.linkKey(original.link()))) continue;
            var read = proof(original, item.due());
            if (original.observedAt() > latest) {
                latest = original.observedAt();
                result = read;
                conflict = false;
            } else if (!Objects.equals(result, read)) conflict = true;
        }
        return conflict ? null : result;
    }

    private static boolean near(Proof first, Proof second, ZoneId zone) {
        return second != null && first.key().equals(second.key())
                && second.observedAt() >= first.observedAt() - WINDOW && second.observedAt() <= first.observedAt() + WINDOW
                && (!first.relative() || Instant.ofEpochMilli(first.observedAt()).atZone(zone).toLocalDate()
                        .equals(Instant.ofEpochMilli(second.observedAt()).atZone(zone).toLocalDate()));
    }

    private static Proof proof(Original original, Long due) {
        if (original.observedAt() <= 0 || original.body().length() > 11_000) return null;
        String page = null;
        if (original.source() == ItemRules.Source.WEB) {
            if (!original.verifiedPage()) return null;
            page = GeneralItems.linkKey(original.link());
            if (page == null) return null;
        } else if (original.link() != null || original.source() == ItemRules.Source.CHAOXING) return null;

        var points = new StringBuilder();
        boolean heading = false;
        boolean removed = false;
        for (String line : original.body().strip().split("\\R")) {
            String text = line.strip();
            if (text.isEmpty()) continue;
            if (ADDRESS.matcher(text).find()) {
                if (page == null || removed || !page.equals(GeneralItems.linkKey(text))) return null;
                removed = true;
                continue;
            }
            text = Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("[\\p{Z}\\s]+", " ").strip();
            if (!heading) {
                if (text.codePoints().filter(Character::isLetterOrDigit).count() < 8) return null;
                heading = true;
                points.append(text).append('\n');
            } else {
                if (points.charAt(points.length() - 1) != '\n') points.append(' ');
                points.append(text);
            }
        }
        if (page != null && !removed || points.length() == 0) return null;
        String text = points.toString();
        if (text.substring(text.indexOf('\n') + 1).codePoints().filter(Character::isLetterOrDigit).count() < 45
                || text.endsWith("…") || text.endsWith("...") || text.contains("?")
                || GeneralItems.question(text) || HomeworkPatterns.question(text)) return null;
        return new Proof(original.source(), CourseProgress.hash(text), page, original.observedAt(), RELATIVE.matcher(text).find(), due);
    }
}
