package app.easyddl.windows;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;

import static app.easyddl.core.VisualMetrics.*;
import static app.easyddl.windows.Theme.*;

final class AgendaChoiceView {
    record Option(String title, String detail) {
        @Override public String toString() { return detail.isBlank() ? title : title + "，" + detail; }
    }

    private static final int ROW_HEIGHT = 56;

    private AgendaChoiceView() {}

    static int choose(Window owner, String heading, List<Option> options) {
        var choices = new JList<>(options.toArray(Option[]::new)) {
            @Override public String getToolTipText(MouseEvent event) {
                int index = locationToIndex(event.getPoint());
                var bounds = index < 0 ? null : getCellBounds(index, index);
                return bounds != null && bounds.contains(event.getPoint())
                        ? getModel().getElementAt(index).toString().replace('<', '‹') : null;
            }
        };
        choices.getAccessibleContext().setAccessibleName(heading);
        choices.setToolTipText("");
        choices.setBackground(SURFACE);
        choices.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        choices.setFixedCellHeight(ROW_HEIGHT);
        choices.setCellRenderer((list, value, index, selected, focused) -> row(value, selected, focused));
        var scroll = new JScrollPane(choices);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getViewport().setBackground(SURFACE);
        scroll.setPreferredSize(new Dimension(530, ROW_HEIGHT * Math.min(options.size(), 6)));
        styleScrollPane(scroll);
        int result = SettingsView.dialog(owner, heading, scroll, 1, proceed -> {
            proceed.setEnabled(false);
            choices.addListSelectionListener(event -> proceed.setEnabled(choices.getSelectedIndex() >= 0));
            choices.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent event) {
                    int index = choices.locationToIndex(event.getPoint());
                    if (SwingUtilities.isLeftMouseButton(event) && event.getClickCount() == 2 && index >= 0
                            && choices.getCellBounds(index, index).contains(event.getPoint())) proceed.doClick();
                }
            });
            SwingUtilities.invokeLater(choices::requestFocusInWindow);
        }, "取消", "继续");
        return result == 1 ? choices.getSelectedIndex() : -1;
    }

    private static JPanel row(Option option, boolean selected, boolean focused) {
        var surface = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics graphics) {
                super.paintComponent(graphics);
                if (selected || focused) paintRounded(graphics, 1, 2, getWidth() - 2, getHeight() - 4,
                        BUTTON_RADIUS, selected ? SELECTED : RAIL, focused ? ACCENT_TEXT : null);
            }
        };
        surface.setOpaque(false);
        surface.setBorder(BorderFactory.createEmptyBorder(0, SPACING_MEDIUM, 0, SPACING_MEDIUM));
        var content = column(SURFACE);
        content.setOpaque(false);
        add(content, label(option.title(), BODY_SIZE, INK, true), option.detail().isBlank() ? 0 : 3);
        if (!option.detail().isBlank()) add(content, label(option.detail(), CAPTION_SIZE, MUTED, false), 0);
        var centered = new JPanel(new java.awt.GridBagLayout());
        centered.setOpaque(false);
        var placement = new java.awt.GridBagConstraints();
        placement.fill = java.awt.GridBagConstraints.HORIZONTAL;
        placement.weightx = 1;
        centered.add(content, placement);
        surface.add(centered, BorderLayout.CENTER);
        return surface;
    }
}
