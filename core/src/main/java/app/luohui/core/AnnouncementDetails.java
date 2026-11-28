package app.luohui.core;

import app.luohui.core.Intake.Kind;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AnnouncementDetails {
    private static final int MAX_TEXT = 8_500;
    private static final Pattern TITLE_PUNCTUATION = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern YEAR = Pattern.compile("(?<!\\d)(\\d{2})年(?=\\s*\\d{1,2}月)");
    private static final Pattern EVENT_ACTION = Pattern.compile("报名|报名表|登记|注册|申报|申请");
    private static final Pattern HOMEWORK_ACTION = Pattern.compile("作业|提交|交(?:齐|上|至)?|上传");
    private static final Pattern EVENT_LABEL = Pattern.compile("^(?:[一二三四五六七八九十0-9]+[.、)）]\\s*)?(?:报名|登记|注册|申报|申请)(?:时间|截止(?:时间|日期)?|截至|期限)");
    private static final Pattern HOMEWORK_LABEL = Pattern.compile("^(?:[一二三四五六七八九十0-9]+[.、)）]\\s*)?(?:作业|提交|上传|交作业)(?:时间|截止(?:时间|日期)?|截至|期限)");
    private static final Pattern BOUND = Pattern.compile("截止(?:时间|日期)?(?!后|以后|之后)|截至|最晚|之前|以前|前(?!往|期)|之内");
    private static final Pattern UNCERTAIN = Pattern.compile("暂定|待定|预计|拟于|以.{0,10}(?:另行通知|为准)|示例");
    private static final Pattern LABEL_ONLY = Pattern.compile("[:：\\s]*$");

    private AnnouncementDetails() {}

    static FeedReader.Entry read(Document document, FeedReader.Entry preview, Intake.Candidate base, ZoneId zone) {
        String headline = preview.body().split("\n", 2)[0];
        Element content = findContent(document, normalizedTitle(headline));
        if (content == null) return null;
        List<String> lines = paragraphs(content, headline);
        String original = String.join("\n", lines);
        if (original.length() < 30) return null;
        Long due = cutoff(lines, base.kind(), preview.time(), zone);
        var candidate = new Intake.Candidate(base.kind(), base.title(), base.key(), preview.articleAddress(),
                due == null ? base.due() : due, base.isChange());
        var fact = new GeneralItems.Article(candidate, headline);
        var evidence = new GeneralItems.Feed(preview.feed().reference(), "", false, fact);
        String body = headline + "\n" + preview.articleAddress() + "\n" + original;
        return new FeedReader.Entry(preview.origin() + " · 公告正文", body, preview.time(),
                "article:" + preview.key() + "\n" + FeedChecks.key(original), evidence);
    }

    private static Element findContent(Document document, String expected) {
        if (expected.length() < 4 || document.body() == null) return null;
        document.select("nav, footer, aside, script, style, form, template, noscript, [hidden], [aria-hidden=true], "
                + "[role=navigation], [role=banner], [role=contentinfo]").remove();
        for (Element heading : document.select("h1, h2, h3, h4, [itemprop=headline]")) {
            if (!matchesTitle(expected, normalizedTitle(heading.text()))) continue;
            Element block = heading.parent();
            for (int level = 0; block != null && block != document.body() && level < 3; level++, block = block.parent()) {
                Element semantic = block.selectFirst("[itemprop=articleBody]");
                if (semantic != null && semantic.text().length() >= 30) return semantic;
                if (block.select("p, li, tr").size() >= 2 || block.is("article, main, [role=main]") && block.text().length() >= 36) return block;
            }
        }
        if (matchesTitle(expected, normalizedTitle(document.title()))) {
            var blocks = document.select("[itemprop=articleBody], article");
            if (blocks.size() == 1) return blocks.first();
        }
        return null;
    }

    private static boolean matchesTitle(String expected, String actual) {
        return expected.equals(actual) || expected.length() >= 12 && actual.startsWith(expected);
    }

    private static String normalizedTitle(String text) {
        return TITLE_PUNCTUATION.matcher(Intake.normalize(text)).replaceAll("");
    }

    private static List<String> paragraphs(Element content, String headline) {
        var copy = content.clone();
        copy.select("h1, h2, [itemprop=headline]").remove();
        for (Element block : copy.select("p, div, li, tr, section, h3, h4, h5, br")) block.after(new TextNode("\n"));
        var lines = new ArrayList<String>();
        int length = 0;
        for (String raw : copy.wholeText().split("[\\r\\n]+")) {
            String line = raw.replace('\u00a0', ' ').replaceAll("[\\t ]+", " ").trim();
            if (line.isEmpty() || line.equals(headline)) continue;
            int room = MAX_TEXT - length;
            if (room <= 1) break;
            if (line.length() > room) {
                lines.add(line.substring(0, room - 1) + "…");
                break;
            }
            lines.add(line);
            length += line.length() + 1;
        }
        return lines;
    }

    private static Long cutoff(List<String> paragraphs, Kind kind, long published, ZoneId zone) {
        Pattern label = kind == Kind.HOMEWORK ? HOMEWORK_LABEL : EVENT_LABEL;
        Pattern action = kind == Kind.HOMEWORK ? HOMEWORK_ACTION : EVENT_ACTION;
        int century = Instant.ofEpochMilli(published).atZone(zone).getYear() / 100 * 100;
        Long result = null;
        boolean nextLineLabelled = false;
        for (String paragraph : paragraphs) {
            String[] clauses = Intake.normalize(paragraph).split("[。；;，,]");
            for (String raw : clauses) {
                String clause = raw.trim();
                Matcher marker = label.matcher(clause);
                boolean labelled = marker.find();
                String heading = labelled ? marker.group() : "";
                String afterLabel = labelled ? clause.substring(marker.end()).trim() : "";
                boolean carried = nextLineLabelled;
                nextLineLabelled = labelled && LABEL_ONLY.matcher(afterLabel).matches();
                if (nextLineLabelled || UNCERTAIN.matcher(clause).find()) continue;
                if (labelled && (afterLabel.startsWith("后") || afterLabel.startsWith("之后") || afterLabel.startsWith("以后"))) continue;
                boolean dueLabel = heading.contains("截止") || heading.contains("截至");
                boolean explicitBound = BOUND.matcher(clause).find();
                if (!(dueLabel || explicitBound && (labelled || carried || action.matcher(clause).find()))) continue;
                var year = YEAR.matcher(clause);
                var expanded = new StringBuffer();
                while (year.find()) year.appendReplacement(expanded, (century + Integer.parseInt(year.group(1))) + "年");
                Long date = Intake.deadline(year.appendTail(expanded).toString(), published, zone);
                if (date == null) continue;
                if (result != null && !result.equals(date)) return null;
                result = date;
            }
        }
        return result;
    }
}
