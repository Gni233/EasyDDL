package app.easyddl.windows;

import app.easyddl.core.GuideLight;
import app.easyddl.core.SpotlightGeometry;
import app.easyddl.core.SpotlightGeometry.Rect;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.*;
import java.util.function.Supplier;

/** A single neutral veil. The animation changes its radius, never the text or hit regions. */
final class Spotlight extends JPanel {
    interface Callbacks {
        void back();
        void skip();
        void primary();
        void demo();
        void beforeTarget();
    }

    private final Callbacks callbacks;
    private final Welcome welcome;
    private final JButton skip, back, primary;
    private final JPanel hint = new JPanel() {
        @Override protected void paintComponent(Graphics g) {
            Theme.paintRounded(g, 0, 0, getWidth(), getHeight(), 14, Theme.SURFACE, null);
        }
    };
    private final JLabel title = Theme.label("", 16, Theme.INK, true);
    private final JTextArea body = new JTextArea();
    private Supplier<Rect> rect;
    private Rect target;
    private Runnable activate;
    private boolean first, armed;
    private BufferedImage blur;
    private int cachedWidth, cachedHeight;
    private float progress = 1;
    private long started;
    private final Timer animation = new Timer(15, e -> tick());
    private final Timer position = new Timer(180, e -> measure());

    Spotlight(Callbacks callbacks) {
        this.callbacks = callbacks;
        setOpaque(false);
        setLayout(null);
        setFocusCycleRoot(true);
        setFocusable(true);
        welcome = new Welcome(this::trigger, callbacks::demo);
        skip = new JButton(GuideLight.SKIP);
        skip.setFont(Theme.font(13,false));
        skip.setForeground(Theme.INK);
        skip.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        skip.setBorder(BorderFactory.createEmptyBorder(9,12,9,12));
        skip.setOpaque(false);
        skip.setContentAreaFilled(false);
        skip.setRolloverEnabled(true);
        skip.getModel().addChangeListener(e -> skip.setFont(Theme.font(13,skip.getModel().isRollover())));
        skip.addActionListener(e -> callbacks.skip());
        back = Theme.quietButton("上一步", e -> callbacks.back());
        primary = Theme.button("继续", true, e -> callbacks.primary());
        hint.setOpaque(false);
        hint.setLayout(new BorderLayout(0,8));
        hint.setBorder(BorderFactory.createEmptyBorder(17,19,13,19));
        hint.add(title, BorderLayout.NORTH);
        body.setFont(Theme.font(13,false));
        body.setEditable(false);
        body.setFocusable(false);
        body.setLineWrap(true);
        body.setOpaque(false);
        body.setBorder(null);
        body.setForeground(Theme.BODY);
        hint.add(body,BorderLayout.CENTER);
        var actions = new JPanel(new FlowLayout(FlowLayout.RIGHT,4,0));
        actions.setOpaque(false);
        actions.add(back);
        actions.add(primary);
        hint.add(actions,BorderLayout.SOUTH);
        add(welcome);
        add(hint);
        add(skip);
        var pointer = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { armed = SwingUtilities.isLeftMouseButton(e) && over(e); }
            @Override public void mouseReleased(MouseEvent e) {
                boolean inside = armed && over(e);
                armed = false;
                if (inside) trigger();
            }
            @Override public void mouseMoved(MouseEvent e) {
                setCursor(Cursor.getPredefinedCursor(over(e) ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            }
            private boolean over(MouseEvent e) {
                return !first && target != null && target.contains(e.getX(),e.getY());
            }
        };
        addMouseListener(pointer);
        addMouseMotionListener(pointer);
        addMouseWheelListener(MouseWheelEvent::consume);
        registerKeyboardAction(e -> callbacks.skip(), KeyStroke.getKeyStroke("ESCAPE"),WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        registerKeyboardAction(e -> callbacks.skip(), KeyStroke.getKeyStroke("ESCAPE"),WHEN_FOCUSED);
        for (String key : new String[]{"ENTER","SPACE"})
            registerKeyboardAction(e -> trigger(), KeyStroke.getKeyStroke(key),WHEN_FOCUSED);
    }

    void welcome(String label, boolean replay, Runnable connect) {
        first = true;
        welcome.configure(replay ? "下一步" : label, null, !replay);
        configure(GuideLight.HEADING, GuideLight.EXPLANATION, null, replay ? callbacks::primary : connect);
    }

    void stage(String heading, String copy, boolean showBack, String primaryLabel,
               Supplier<Rect> rect, Runnable action) {
        first = false;
        title.setText(heading);
        body.setText(copy);
        back.setVisible(showBack);
        primary.setVisible(primaryLabel != null);
        primary.setText(primaryLabel);
        configure(heading,copy,rect,action);
    }

    private void configure(String heading, String copy, Supplier<Rect> rect, Runnable action) {
        this.rect = rect;
        activate = action;
        welcome.setVisible(first);
        hint.setVisible(!first);
        skip.setVisible(!"完成".equals(primary.getText()) || first);
        target = null;
        blur = null;
        armed = false;
        setCursor(Cursor.getDefaultCursor());
        getAccessibleContext().setAccessibleName(heading + "。" + copy);
        revalidate();
        repaint();
    }

    private void trigger() {
        if (!isShowing() || activate == null || (!first && target == null)) return;
        callbacks.beforeTarget();
        activate.run();
    }

    void start() {
        setVisible(true);
        if (!first) position.start();
        else position.stop();
        requestFocusInWindow();
        progress = Theme.motionEnabled() ? 0f : 1f;
        started = System.nanoTime();
        if (progress < 1) animation.restart();
        else animation.stop();
        revalidate();
        repaint();
    }

    void pause() {
        animation.stop();
        position.stop();
        blur = null;
        setVisible(false);
    }
    void dispose() { pause(); }

    private void tick() {
        progress = Math.min(1f,(System.nanoTime()-started)/1_000_000f/(first ? GuideLight.ENTRY_MS : 220));
        if (progress == 1) animation.stop();
        repaint();
    }

    private void measure() {
        if (!first && !java.util.Objects.equals(target, rect.get())) {
            blur = null;
            revalidate();
            repaint();
        }
    }

    @Override public void doLayout() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        var size = skip.getPreferredSize();
        skip.setBounds(w - size.width - 26,first ? h-size.height-22 : 18,size.width,size.height);
        if (first) {
            Dimension pref = welcome.getPreferredSize();
            welcome.setBounds((w-pref.width)/2,(h-pref.height)/2,pref.width,pref.height);
            return;
        }
        target = rect.get();
        Rect anchor = target == null ? new Rect(w/2-1,h/2,2,1) : target;
        int width = Math.min(w - 32, 342);
        body.setSize(width - 38,Short.MAX_VALUE);
        int height = hint.getPreferredSize().height;
        Rect box = SpotlightGeometry.place(anchor,w,h,new Rect(16,16,w-32,h-32),width,height).card();
        hint.setBounds(box.x(),box.y(),box.width(),box.height());
        if (skip.getBounds().intersects(hint.getBounds()) ||
                skip.getBounds().intersects(anchor.x(),anchor.y(),anchor.width(),anchor.height()))
            skip.setLocation(22,h-size.height-20);
    }

    /** Capture only our own two layers, once per stage/size. Downsampling keeps
     * the separable blur small even on a 4K monitor. No desktop screenshots. */
    private BufferedImage backdrop(int w, int h) {
        if (blur != null && cachedWidth == w && cachedHeight == h) return blur;
        if (!(getParent() instanceof WorkbenchPages pages)) return null;
        int smallW = Math.max(8,w/5), smallH = Math.max(8,h/5);
        var sample = new BufferedImage(smallW,smallH,BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sample.createGraphics();
        try {
            g.setColor(Theme.PAPER);
            g.fillRect(0,0,smallW,smallH);
            g.scale((double)smallW/w,(double)smallH/h);
            pages.drawUnderlay(g);
        } finally { g.dispose(); }
        float[] weights = {.0625f,.25f,.375f,.25f,.0625f};
        var x = new ConvolveOp(new Kernel(5,1,weights),ConvolveOp.EDGE_NO_OP,null);
        var y = new ConvolveOp(new Kernel(1,5,weights),ConvolveOp.EDGE_NO_OP,null);
        blur = y.filter(x.filter(sample,null),null);
        cachedWidth = w;
        cachedHeight = h;
        return blur;
    }

    @Override protected void paintComponent(Graphics canvas) {
        int w = getWidth(), h = getHeight();
        if (w < 1 || h < 1) return;
        var g = (Graphics2D) canvas.create();
        try {
            Color paper = Theme.PAPER;
            var image = backdrop(w,h);
            float cx = first || target == null ? w/2f : target.centerX();
            float cy = first || target == null ? h/2f : target.centerY();
            float radius = first || target == null ? GuideLight.opening(w,h,progress)
                    : GuideLight.target(target.width(),target.height()) * (1.22f-.22f*progress);
            if (image != null) {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(image,0,0,w,h,null);
            }
            if (first) {
                g.setPaint(new RadialGradientPaint(cx,cy,Math.max(300,radius),
                        new float[]{0f,.52f,1f},new Color[]{paper,paper,new Color(paper.getRGB() & 0xffffff,true)}));
                g.fillRect(0,0,w,h);
            } else if (target != null && getParent() instanceof WorkbenchPages pages) {
                var live = (Graphics2D)g.create();
                try {
                    // Keep the real action sharp. All input stays with the overlay.
                    live.clipRect(target.x()-2,target.y()-2,target.width()+4,target.height()+4);
                    pages.drawUnderlay(live);
                } finally { live.dispose(); }
            }
            int[] stops = GuideLight.colors(paper.getRed()<128);
            var colors = new Color[stops.length];
            for (int i=0;i<stops.length;i++) colors[i]=new Color(stops[i],true);
            g.setPaint(new RadialGradientPaint(cx,cy,radius,GuideLight.stops(),colors));
            if (!first) g.setComposite(AlphaComposite.SrcOver.derive(.75f+.25f*progress));
            g.fillRect(0,0,w,h);
        } finally { g.dispose(); }
    }
}
