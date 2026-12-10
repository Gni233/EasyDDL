package app.easyddl.windows;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

public final class TitleElisionCases {
    public static void main(String[] args) {
        var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            var metrics = graphics.getFontMetrics(new Font("Dialog", Font.PLAIN, 14));
            String title = "【作业】第三章多元函数微分学综合练习与课后习题详细解答及提交要求说明";
            String narrow = Theme.elided(title, metrics, 120);
            check(narrow.endsWith("…"), "narrow titles end with an ellipsis");
            check(metrics.stringWidth(narrow) <= 120, "elided titles fit the available width");
            check(narrow.length() < title.length(), "elided titles are shorter than the source");
            check(Theme.elided(title, metrics, metrics.stringWidth(title)).equals(title),
                    "a title that fits is left untouched");
            check(Theme.elided("短标题", metrics, 120).equals("短标题"), "short titles are untouched");
            check(Theme.elided("😀😀😀😀", metrics, 1).isEmpty(), "a width narrower than the mark yields no text");
        } finally {
            graphics.dispose();
        }
        System.out.println("PASS long list titles elide with an ellipsis instead of clipping mid-character");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
