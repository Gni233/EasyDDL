package app.easyddl.windows;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.util.EnumSet;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;

final class WorkbenchPages extends JLayeredPane {
    static final int SCROLL_CLEARANCE = 77;
    private static final int DOCK_OFFSET = 12;

    enum Page { AGENDA, INTAKE, SOURCES }

    private final EnumSet<Page> installed = EnumSet.noneOf(Page.class);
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
        int offset = Math.min(24, (getWidth() - width) / 2);
        int left = switch (Theme.style().dock()) {
            case "left" -> offset;
            case "right" -> getWidth() - width - offset;
            default -> (getWidth() - width) / 2;
        };
        navigation.setBounds(left, getHeight() - height - bottom, width, height);
    }

    boolean is(Page page) { return current == page; }

    void show(Page page, JComponent content) {
        if (page == current) return;
        if (!installed.contains(page)) install(page, content);
        current = page;
        layout.show(workspace, page.name());
        navigation.select(switch (page) {
            case AGENDA -> FloatingNavigation.Destination.ITEMS;
            case INTAKE -> FloatingNavigation.Destination.INTAKE;
            case SOURCES -> FloatingNavigation.Destination.SOURCES;
        });
    }

    private void install(Page page, JComponent content) {
        var view = new JPanel(new BorderLayout());
        view.setBackground(Theme.PAPER);
        view.add(content);
        installed.add(page);
        workspace.add(view, page.name());
    }
}
