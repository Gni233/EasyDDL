package app.easyddl.windows;

import app.easyddl.core.GuideLight;
import app.easyddl.core.PaperColors;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;

public final class WelcomeCases {
    public static void main(String[] args) throws Exception {
        System.setProperty("easyddl.reduceMotion", "true");
        for (int width : new int[]{320, 860, 1920}) {
            float last = GuideLight.opening(width, 680, 0);
            require(last > Math.hypot(width, 680), "outer edge covered on first frame");
            for (int i=1; i<=100; i++) {
                float next = GuideLight.opening(width, 680, i / 100f);
                require(next <= last && next >= 294, "unstable aperture");
                last = next;
            }
        }
        SwingUtilities.invokeAndWait(() -> {
            verify(PaperColors.LIGHT, 840, 540);
            verify(PaperColors.DARK, 1460, 800);
        });
    }

    private static void verify(PaperColors.Palette palette, int width, int height) {
        Theme.install(palette);
        var actions = new StringBuilder();
        var guide = new Spotlight(new Spotlight.Callbacks() {
            public void back() { actions.append('b'); }
            public void skip() { actions.append('s'); }
            public void primary() { actions.append('p'); }
            public void demo() { actions.append('d'); }
            public void beforeTarget() { actions.append('t'); }
        });
        var pages = new WorkbenchPages(new FloatingNavigation(()->{}, ()->{}, ()->{}), new JPanel());
        pages.setSize(width,height);
        guide.welcome(GuideLight.CONNECT, false, () -> actions.append('c'));
        pages.showSpotlight(guide);
        try {
            layout(pages);
            var connect = find(guide, GuideLight.CONNECT);
            var demo = find(guide, GuideLight.DEMO);
            var skip = find(guide, GuideLight.SKIP);
            Rectangle area = SwingUtilities.convertRectangle(connect.getParent(), connect.getBounds(), guide);
            require(Math.abs(area.getCenterX() - width/2d) <= 2 && area.height >= 38, "primary position");
            require(!area.intersects(skip.getBounds()), "skip covered primary");
            var image = new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
            var g = image.createGraphics();
            try { pages.printAll(g); } finally { g.dispose(); }
            require(image.getRGB(10,10) != image.getRGB(width/2-120,height/2-80), "missing vignette");
            demo.doClick(0);
            skip.doClick(0);
            require(actions.toString().equals("ds"), "unexpected side effect");
            guide.welcome(GuideLight.CONNECT, true, () -> actions.append('c'));
            layout(pages);
            require(!demo.isVisible() && find(guide,"下一步") == connect, "replay offered import");
        } finally { pages.hideSpotlight(); }
        require(pages.spotlight() == null && !guide.isVisible(), "stale input overlay");
    }

    private static void layout(Container parent) {
        parent.doLayout();
        for (var c : parent.getComponents()) if (c instanceof Container child && c.isVisible()) layout(child);
    }

    private static JButton find(Container parent, String text) {
        for (var c : parent.getComponents()) {
            if (c instanceof JButton button && text.equals(button.getText())) return button;
            if (c instanceof Container child) {
                var button = find(child,text);
                if (button != null) return button;
            }
        }
        return null;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
