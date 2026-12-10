package app.easyddl.windows;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.util.EnumSet;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;

final class WorkbenchPages extends JLayeredPane {
    static final int SCROLL_CLEARANCE = AgendaLayout.NAV_DOCK_CLEARANCE;
    private static final int DOCK_OFFSET = AgendaLayout.NAV_DOCK_OFFSET;

    enum Page { AGENDA, INTAKE, SOURCES }

    private static final String ONBOARDING = "ONBOARDING";

    private final EnumSet<Page> installed = EnumSet.noneOf(Page.class);
    private final CardLayout layout = new CardLayout();
    private final JPanel workspace = new JPanel(layout);
    private final FloatingNavigation navigation;
    private Page current;
    private boolean onboarding;
    private Spotlight spotlight;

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
        if (spotlight != null) spotlight.setBounds(0, 0, getWidth(), getHeight());
    }

    /** Overlays the first-use spotlight above every page and the floating navigation. */
    void showSpotlight(Spotlight view) {
        if (spotlight != view) {
            if (spotlight != null) {
                spotlight.dispose();
                remove(spotlight);
            }
            spotlight = view;
            add(spotlight, JLayeredPane.DRAG_LAYER);
        }
        view.setBounds(0, 0, getWidth(), getHeight());
        view.start();
        revalidate();
        repaint();
    }

    void hideSpotlight() {
        if (spotlight != null) spotlight.pause();
    }

    Spotlight spotlight() {
        return spotlight;
    }

    boolean is(Page page) { return !onboarding && current == page; }

    /** Shows the first-run card without adding it to the main navigation. */
    void showOnboarding(JComponent content) {
        if (!hasOnboarding()) {
            var view = new JPanel(new BorderLayout());
            view.setName(ONBOARDING);
            view.setBackground(Theme.PAPER);
            view.add(content);
            workspace.add(view, ONBOARDING);
        }
        onboarding = true;
        layout.show(workspace, ONBOARDING);
        navigation.setVisible(false);
    }

    private boolean hasOnboarding() {
        for (var component : workspace.getComponents()) {
            if (component instanceof JPanel view && ONBOARDING.equals(view.getName())) return true;
        }
        return false;
    }

    void show(Page page, JComponent content) {
        if (page == current && !onboarding) return;
        if (!installed.contains(page)) install(page, content);
        current = page;
        onboarding = false;
        navigation.setVisible(true);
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
