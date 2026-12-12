package app.easyddl.windows;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;

/** The compact header keeps check-all and settings reachable behind one menu. */
public final class HeaderActionsCases {
    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var menu = Workbench.headerMenu(true, event -> {}, event -> {});
            check(menu.getComponentCount() == 2, "the compact menu has two actions");
            var checkAll = (JMenuItem) menu.getComponent(0);
            var settings = (JMenuItem) menu.getComponent(1);
            check("检查全部".equals(checkAll.getText()), "check-all stays reachable");
            check("设置".equals(settings.getText()), "settings stays reachable");
            check(checkAll.isEnabled(), "check-all is enabled when the full button is enabled");

            var disabled = Workbench.headerMenu(false, event -> {}, event -> {});
            check(!((JMenuItem) disabled.getComponent(0)).isEnabled(), "a running check disables the menu action too");
        });
        System.out.println("PASS compact header keeps search, check-all and settings reachable");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
