package app.easyddl.core;

import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.jsoup.Jsoup;
import org.jsoup.nodes.TextNode;

import java.net.URI;
import java.util.List;

public final class AgentMarkdown {
    private static final List<org.commonmark.Extension> EXTENSIONS = List.of(TablesExtension.create());
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();
    private static final HtmlRenderer RENDERER = HtmlRenderer.builder().escapeHtml(true).sanitizeUrls(true)
            .extensions(EXTENSIONS).softbreak("<br>").build();

    private AgentMarkdown() {}

    public static String html(String text) {
        return render(text, false);
    }

    public static String narrowHtml(String text) {
        return render(text, true);
    }

    private static String render(String text, boolean narrow) {
        var document = Jsoup.parseBodyFragment(RENDERER.render(PARSER.parse(text)));
        document.outputSettings().prettyPrint(false);
        for (var image : document.select("img")) image.replaceWith(new TextNode(image.attr("alt")));
        for (var link : document.select("a")) {
            if (webLink(link.attr("href")) == null) link.unwrap();
        }
        for (var pre : document.select("pre")) {
            // Both native text renderers can wrap inline code without widening the page.
            var code = pre.selectFirst("code");
            if (code != null) {
                var lines = code.wholeText().stripTrailing().split("\\R", -1);
                pre.tagName("p").addClass("code-block");
                code.tagName("tt").empty();
                for (int line = 0; line < lines.length; line++) {
                    if (line > 0) code.appendElement("br");
                    String body = lines[line].stripLeading();
                    code.appendText(lines[line].substring(0, lines[line].length() - body.length()).replace(" ", "\u00a0") + body);
                }
            }
        }
        for (var code : document.select("code")) code.tagName("tt");
        if (narrow) {
            for (var table : document.select("table")) {
                var headers = table.select("thead th");
                var stack = new org.jsoup.nodes.Element("div");
                for (var row : table.select("tbody tr")) {
                    var cells = row.select("td");
                    var section = stack.appendElement("p");
                    for (int index = 0; index < cells.size(); index++) {
                        if (index > 0) section.appendElement("br");
                        if (index < headers.size() && !headers.get(index).text().isEmpty()) {
                            section.appendElement("strong").text(headers.get(index).text());
                            section.appendText("  ");
                        }
                        for (var child : cells.get(index).childNodes()) section.appendChild(child.clone());
                    }
                }
                table.replaceWith(stack);
            }
        }
        return document.body().html();
    }

    public static URI webLink(String text) {
        try {
            var url = URI.create(text);
            return url.getHost() != null && url.getRawUserInfo() == null &&
                    ("https".equalsIgnoreCase(url.getScheme()) || "http".equalsIgnoreCase(url.getScheme())) ? url : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }
}
