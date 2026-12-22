package app.easyddl.windows;

import java.awt.Font;
import java.awt.FontMetrics;

public final class TitleElisionCases {
    public static void main(String[] args) {
        // OS font fallbacks may give unsupported emoji a width of zero.
        // This layout test needs known glyph widths, not installed fonts.
        final int glyphWidth = 8;
        var metrics = new FontMetrics(new Font("Dialog", Font.PLAIN, 14)) {
            @Override
            public int stringWidth(String text) {
                return text.codePointCount(0, text.length()) * glyphWidth;
            }
        };

        String title = "【作业】第三章多元函数微分学综合练习与课后习题详细解答及提交要求说明";
        String narrow = Theme.elided(title, metrics, 120);
        check(narrow.endsWith("…"), "narrow titles end with an ellipsis");
        check(metrics.stringWidth(narrow) <= 120, "elided titles fit the available width");
        check(narrow.length() < title.length(), "elided titles are shorter than the source");
        check(Theme.elided(title, metrics, metrics.stringWidth(title)).equals(title),
                "a title that fits is left untouched");
        check(Theme.elided("短标题", metrics, 120).equals("短标题"), "short titles are untouched");

        String emoji = "😀😀😀😀";
        check(Theme.elided(emoji, metrics, glyphWidth - 1).isEmpty(),
                "a width narrower than the mark yields no text");
        check(Theme.elided(emoji, metrics, 2 * glyphWidth).equals("😀…"),
                "elision must keep the surviving emoji's surrogate pair intact");
        System.out.println("PASS long list titles elide with an ellipsis instead of clipping mid-character");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
