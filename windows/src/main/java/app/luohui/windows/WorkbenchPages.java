package app.luohui.windows;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.util.EnumMap;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;

final class WorkbenchPages extends JLayeredPane {
    static final int SCROLL_CLEARANCE = 77;
    private static final int DOCK_OFFSET = 12;

    enum Page { AGENDA, INTAKE, SOURCES }

    private final EnumMap<Page, Theme.RevealPanel> pages = new EnumMap<>(Page.class);
    private final CardLayout layout = new CardLayout();
    private final JPanel workspace = new JPanel(layout);
    private final FloatingNavigation navigation;
    private Page current;

    WorkbenchPages(FloatingNavigation navigation, JComponent agenda) {
        this.navigation = navigation;
        setOpaque(true);
        setBackground(Theme.PAPER);
        add(workspace, JLayeredPane.DEFAULT_LAYER);
        add(navigation, JLayeredPane.PALETTE_LAYER);
        install(Page.AGENDA, agenda);
        current = Page.AGENDA;
    }

    @Override public void doLayout() {
        workspace.setBounds(0, 0, getWidth(), getHeight());
        Dimension preferred = navigation.getPreferredSize();
        int width = Math.min(preferred.width, getWidth());
        int height = Math.min(preferred.height, getHeight());
        int bottom = Math.min(DOCK_OFFSET, getHeight() - height);
        navigation.setBounds((getWidth() - width) / 2, getHeight() - height - bottom, width, height);
    }

    boolean is(Page page) { return current == page; }

    void show(Page page, JComponent content) {
        if (page == current) return;
        if (!pages.containsKey(page)) install(page, content);
        pages.get(current).settle();
        current = page;
        layout.show(workspace, page.name());
        if (navigation.animationsEnabled()) pages.get(page).reveal(.78f, app.luohui.core.VisualMetrics.MOTION_MILLIS);
        navigation.select(switch (page) {
            case AGENDA -> FloatingNavigation.Destination.ITEMS;
            case INTAKE -> FloatingNavigation.Destination.INTAKE;
            case SOURCES -> FloatingNavigation.Destination.SOURCES;
        });
    }

    private void install(Page page, JComponent content) {
        var view = new Theme.RevealPanel();
        view.setLayout(new BorderLayout());
        view.setBackground(Theme.PAPER);
        view.add(content);
        pages.put(page, view);
        workspace.add(view, page.name());
    }
}
