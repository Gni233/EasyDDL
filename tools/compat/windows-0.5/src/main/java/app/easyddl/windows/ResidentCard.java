package app.easyddl.windows;

import app.easyddl.core.WidgetAgenda;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import java.util.List;
import javax.swing.*;

/** The dormant card uses the very same Swing painting and hit areas as the live
 * card. Only the card's own components are rendered. Pixels travel over stdin
 * and are never stored in the data folder or taken from the user's desktop. */
final class ResidentCard {
    private static final long HOUR = 3_600_000;

    static long nextChange(List<WidgetAgenda.Row> rows, long now) {
        long next = Long.MAX_VALUE;
        for (int i = 0; i < rows.size(); i++) {
            Long at = rows.get(i).deadline().exactTime();
            if (at == null) continue;
            if (i == 0 && at - now >= HOUR) next = Math.min(next, now + (at - now) % HOUR + 1);
            if (at - now > 24 * HOUR) next = Math.min(next, at - 24 * HOUR);
            next = Math.min(next, at);
        }
        return next;
    }

    static String paint(long handle, JFrame window, JPanel rows, JButton close, int count) {
        if (handle == 0 || count > 3 || count < 0) return null;
        var content = window.getContentPane();
        var transform = window.getGraphicsConfiguration().getDefaultTransform();
        double scale = transform.getScaleX();
        if (scale != transform.getScaleY() || scale < 0.75 || scale > 4) return null;
        int width = pixels(content.getWidth(), scale);
        int height = pixels(content.getHeight(), scale);
        if (width <= 0 || height <= 0 || width > 1280 || height > 720) return null;
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = image.createGraphics();
        try {
            g.scale(scale, scale);
            content.printAll(g);
        } finally { g.dispose(); }

        var slot = relative(close.getParent(), content);
        var bounds = relative(rows, content);
        int arrow = count == 0 ? bounds.x + bounds.width : relative(
                ((Container) rows.getComponent(0)).getComponent(1), content).x;
        var rect = new Rectangle(pixels(slot.x, scale), pixels(slot.y, scale),
                pixels(slot.width, scale), pixels(slot.height, scale)).intersection(new Rectangle(width, height));
        if (rect.isEmpty()) return null;

        // Append only the small hover glyph patch, not another copy of the whole card.
        var pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        var bytes = ByteBuffer.allocate((pixels.length + rect.width * rect.height) * Integer.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        var raw = bytes.asIntBuffer();
        raw.put(pixels);
        g = image.createGraphics();
        try {
            g.scale(scale, scale);
            g.translate(slot.x, slot.y);
            close.setSize(slot.getSize());
            close.printAll(g);
        } finally { g.dispose(); }
        for (int y = rect.y; y < rect.y + rect.height; y++) raw.put(pixels, y * width + rect.x, rect.width);
        return handle + "," + width + "," + height + "," + rect.x + "," + rect.y + "," + rect.width + ","
                + rect.height + "," + pixels(bounds.y, scale) + "," + pixels(bounds.y + bounds.height, scale)
                + "," + pixels(arrow, scale) + "," + count + ":" + Base64.getEncoder().encodeToString(bytes.array());
    }

    private static int pixels(int value, double scale) { return (int) Math.round(value * scale); }
    private static Rectangle relative(Component child, Container content) {
        return SwingUtilities.convertRectangle(child.getParent(), child.getBounds(), content);
    }

    static Point logical(int x, int y, Rectangle screen, double scale) {
        return new Point(screen.x + (int) Math.round((x - screen.x) / scale),
                screen.y + (int) Math.round((y - screen.y) / scale));
    }
}
