package app.easyddl.windows;

import app.easyddl.core.GuideLight;
import javax.swing.*;
import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;

import static app.easyddl.windows.Theme.*;

/** The same centred controls work on the empty agenda and inside the first spotlight. */
final class Welcome extends JPanel {
    final JButton connect;
    private final JButton demo;
    private final JLabel caption;
    private final JLabel heading;
    Welcome(Runnable onConnect, Runnable onDemo) {
        super(new GridBagLayout());
        setOpaque(false);
        var c = new GridBagConstraints();
        c.gridx = 0;
        c.anchor = GridBagConstraints.CENTER;
        var timeline = new JComponent() {
            @Override public Dimension getPreferredSize() { return new Dimension(154, 50); }
            @Override protected void paintComponent(Graphics canvas) {
                Graphics2D g = (Graphics2D) canvas.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.setColor(Theme.MUTED);
                    g.draw(new Line2D.Float(34, 25, 120, 25));
                    for (int i = 0; i < 3; i++) {
                        float x = 34 + 43 * i;
                        float y = i == 0 ? 10 : i == 1 ? 41 : 6;
                        g.setColor(Theme.INK);
                        g.draw(new Line2D.Float(x, y, x, 25));
                        g.draw(new Line2D.Float(x, y, x+12, y));
                        if (i == 2) g.setColor(new Color(0xffda24));
                        int r = i == 2 ? 5 : 3;
                        g.fill(new Ellipse2D.Float(x-r,25-r,r*2,r*2));
                    }
                } finally { g.dispose(); }
            }
        };
        add(timeline,c);
        heading = label(GuideLight.HEADING,25,INK,true);
        c.insets = new Insets(18,0,0,0);
        add(heading,c);
        caption = label(GuideLight.EXPLANATION,14,BODY,false);
        c.insets.top = 9;
        add(caption,c);
        connect = button(GuideLight.CONNECT,true,e -> onConnect.run());
        connect.setFont(font(15,true));
        connect.setBorder(BorderFactory.createEmptyBorder(13,31,13,31));
        c.insets.top = 26;
        add(connect,c);
        demo = quietButton(GuideLight.DEMO,falseEvent -> onDemo.run());
        demo.setForeground(BODY);
        demo.setBackground(PAPER);
        demo.setFont(font(14,false));
        demo.setBorder(BorderFactory.createEmptyBorder(9,19,9,19));
        c.insets.top = 7;
        add(demo,c);
    }

    void configure(String action,String description,boolean allowDemo) {
        heading.setText(GuideLight.HEADING);
        caption.setText(description == null || description.isBlank() ? GuideLight.EXPLANATION : description);
        connect.setText(action);
        demo.setVisible(allowDemo);
        revalidate();
    }
}
