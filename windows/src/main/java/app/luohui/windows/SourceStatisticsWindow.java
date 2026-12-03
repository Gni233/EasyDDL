package app.luohui.windows;

import app.luohui.core.SourceStatistics;
import app.luohui.core.CourseDeadlineReview;
import app.luohui.core.AgendaUpdate;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.ListSelectionModel;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import static app.luohui.windows.Theme.*;
import static app.luohui.windows.Workbench.wrapped;

final class SourceStatisticsWindow {
    enum Health {
        HEALTHY("正常"), CHECKING("检查中"), WAITING("等待检查"), FIRST("等首次检查"), ACTION("需要操作"),
        ATTENTION("需关注"), PAUSED("已暂停"), MANUAL("按需检查");

        final String label;

        Health(String label) { this.label = label; }

        Color color() {
            return switch (this) {
                case HEALTHY -> GREEN;
                case ACTION, ATTENTION -> OCHRE;
                case CHECKING -> ACCENT_TEXT;
                default -> MUTED;
            };
        }

        SourceStatistics.Health shared() {
            return switch (this) {
                case HEALTHY -> SourceStatistics.Health.HEALTHY;
                case CHECKING -> SourceStatistics.Health.CHECKING;
                case ACTION, ATTENTION -> SourceStatistics.Health.ATTENTION;
                case PAUSED -> SourceStatistics.Health.PAUSED;
                default -> SourceStatistics.Health.UNKNOWN;
            };
        }

        int priority() {
            return switch (this) {
                case ACTION -> 6;
                case ATTENTION -> 5;
                case CHECKING -> 4;
                case WAITING, FIRST -> 3;
                case PAUSED -> 2;
                case MANUAL -> 1;
                default -> 0;
            };
        }
    }

    record DeadlineReview(int count, Runnable open) {}

    record Source(SourceStatistics.Connection connection, String name, String marker, String kind, Health health, String status,
                  long next, String coverage, String scope, List<SourceStatistics.Day> recent, String action, Runnable inspect,
                  DeadlineReview deadlines) {
        Source { recent = List.copyOf(recent); }

        Source withRecent(List<SourceStatistics.Day> days) {
            return new Source(connection, name, marker, kind, health, status, next, coverage, scope, days, action, inspect, deadlines);
        }

        Source withDeadlineReview(int count, Runnable open) {
            return count == 0 ? this : new Source(connection, name, marker, kind, health, status, next, coverage,
                    scope, recent, action, inspect, new DeadlineReview(count, open));
        }

        boolean samePresentation(Source other) {
            return other != null && connection.equals(other.connection) && name.equals(other.name) && marker.equals(other.marker)
                    && kind.equals(other.kind) && health == other.health && status.equals(other.status) && next == other.next
                    && coverage.equals(other.coverage) && scope.equals(other.scope) && recent.equals(other.recent)
                    && Objects.equals(action, other.action) && (inspect == null) == (other.inspect == null)
                    && (deadlines == null ? other.deadlines == null : other.deadlines != null && deadlines.count == other.deadlines.count);
        }

        @Override public String toString() { return name + " · " + health.label; }
    }

    record View(int connected, int healthy, int originals, int items, boolean weekCoverageComplete, List<Source> sources) {
        View { sources = List.copyOf(sources); }
    }

    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("M 月 d 日 HH:mm");
    private static final DateTimeFormatter HISTORIC_DATE = DateTimeFormatter.ofPattern("uuuu 年 M 月 d 日 HH:mm");
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("M/d");
    private record Anchor(String key, int offset) {}

    private final JPanel page = new JPanel(new BorderLayout(0, 16));
    private final JPanel totals = new JPanel(new GridLayout(1, 4, 10, 0));
    private final JPanel details = column(SURFACE);
    private final DefaultListModel<Source> list = new DefaultListModel<>();
    private final JList<Source> sources = new JList<>(list) {
        @Override public void scrollRectToVisible(Rectangle target) {
            var readingArea = new Rectangle(target);
            readingArea.height += WorkbenchPages.SCROLL_CLEARANCE;
            super.scrollRectToVisible(readingArea);
        }
    };
    private final ZoneId zone;
    private final Runnable connect;
    private final java.util.function.Supplier<View> snapshot;
    private final JButton updates;
    private final JButton checkAllButton;
    private final JLabel checkResult = label("", 12, MUTED, false);
    private final JScrollPane listPane;
    private final JScrollPane detailPane;
    private final Timer refresh = new Timer(75, event -> refreshVisible());
    private Map<String, Source> current = Map.of();
    private View shown;
    private Source shownSource;
    private boolean applying;

    SourceStatisticsWindow(ZoneId zone, java.util.function.Supplier<View> snapshot, Runnable connect,
                           Runnable showUpdates, Runnable checkAll) {
        this.zone = zone;
        this.connect = connect;
        this.snapshot = snapshot;
        page.setBackground(PAPER);
        page.setBorder(BorderFactory.createEmptyBorder(22, 24, 22, 24));
        var header = new JPanel(new BorderLayout(0, 15));
        header.setBackground(PAPER);
        var title = new JPanel(new BorderLayout());
        title.setBackground(PAPER);
        title.add(label("来源统计", 22, INK, true), BorderLayout.WEST);
        var actions = row(PAPER, FlowLayout.RIGHT);
        updates = button("更新", false, event -> showUpdates.run());
        checkAllButton = button("检查全部", false, event -> checkAll.run());
        actions.add(updates);
        actions.add(checkAllButton);
        actions.add(button("接入来源", false, event -> open(connect)));
        title.add(actions, BorderLayout.EAST);
        header.add(title, BorderLayout.NORTH);
        totals.setBackground(PAPER);
        header.add(totals, BorderLayout.CENTER);
        checkResult.setVisible(false);
        header.add(checkResult, BorderLayout.SOUTH);
        page.add(header, BorderLayout.NORTH);

        sources.setBackground(SURFACE);
        sources.setBorder(BorderFactory.createEmptyBorder(0, 0, WorkbenchPages.SCROLL_CLEARANCE, 0));
        sources.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        sources.setFixedCellHeight(79);
        sources.setCellRenderer((component, source, index, selected, focused) -> sourceRow(source, selected));
        sources.getAccessibleContext().setAccessibleName("来源");
        keepLastSourceVisible("selectLastRow");
        keepLastSourceVisible("selectLastRowExtendSelection");
        keepLastSourceVisible("selectLastRowChangeLead");
        sources.addListSelectionListener(event -> {
            if (!applying && !event.getValueIsAdjusting()) {
                showDetails(selectedSource());
                detailPane().setViewPosition(new Point());
            }
        });
        listPane = scroll(sources);
        listPane.setBorder(BorderFactory.createLineBorder(EDGE));
        listPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

        details.setBorder(BorderFactory.createEmptyBorder(17, 18, 17 + WorkbenchPages.SCROLL_CLEARANCE, 18));
        detailPane = scroll(new DetailViewport(details));
        detailPane.setBorder(BorderFactory.createLineBorder(EDGE));
        detailPane.setPreferredSize(new Dimension(320, 420));
        detailPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        var center = new JPanel(new BorderLayout(14, 0));
        center.setBackground(PAPER);
        center.add(listPane, BorderLayout.CENTER);
        center.add(detailPane, BorderLayout.EAST);
        page.add(center, BorderLayout.CENTER);
        refresh.setRepeats(false);
        page.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) == 0) return;
            if (page.isShowing()) refreshSoon();
            else refresh.stop();
        });
        display(snapshot.get());
    }

    JComponent component() { return page; }

    private void keepLastSourceVisible(String name) {
        var actions = sources.getActionMap();
        var behaviour = actions.get(name);
        if (behaviour == null) return;
        actions.put(name, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                behaviour.actionPerformed(event);
                if (!list.isEmpty()) sources.ensureIndexIsVisible(list.size() - 1);
            }
        });
    }

    void unread(int count) {
        updates.setText(count > 0 ? AgendaUpdate.countLabel(count) : "更新");
        refreshSoon();
    }

    void checking(boolean active, String message) {
        checkAllButton.setEnabled(!active);
        checkResult.setText(message);
        checkResult.setVisible(!message.isEmpty());
        refreshSoon();
    }

    void refreshSoon() {
        if (page.isShowing() && !refresh.isRunning()) refresh.start();
    }

    private void refreshVisible() {
        if (page.isShowing()) display(snapshot.get());
    }

    private void display(View view) {
        var order = view.sources.stream().sorted(Comparator.comparingInt((Source source) -> source.health.priority()).reversed()).toList();
        var latest = new LinkedHashMap<String, Source>();
        order.forEach(source -> latest.put(source.connection.key(), source));
        current = Map.copyOf(latest);
        if (shown == null || shown.healthy != view.healthy || shown.connected != view.connected || shown.originals != view.originals
                || shown.items != view.items || shown.weekCoverageComplete != view.weekCoverageComplete) {
            totals.removeAll();
            totals.add(metric(view.healthy, "正常自动汇入", GREEN, true));
            totals.add(metric(view.connected, "已接入来源", INK, true));
            totals.add(metric(view.originals, "本周收录原文", INK, view.weekCoverageComplete));
            totals.add(metric(view.items, "本周新增事项", INK, view.weekCoverageComplete));
            totals.revalidate();
            totals.repaint();
        }
        boolean rowsChanged = !sameRows(order);
        if (!rowsChanged && shown != null) {
            shown = view;
            return;
        }
        String selected = key(sources.getSelectedValue());
        Point detailPosition = detailPane().getViewPosition();
        var anchor = listAnchor();
        applying = true;
        try {
            list.clear();
            list.addAll(order);
            int next = index(selected);
            sources.setSelectedIndex(next >= 0 || list.isEmpty() ? next : 0);
        } finally { applying = false; }

        Source focused = selectedSource();
        boolean sameSource = selected != null && selected.equals(key(focused));
        if (shown == null || (focused == null ? shownSource != null : !focused.samePresentation(shownSource))) showDetails(focused);
        shown = view;
        if (page.isShowing()) {
            SwingUtilities.invokeLater(() -> {
                if (shown != view || !page.isShowing()) return;
                int row = anchor == null ? -1 : index(anchor.key());
                var bounds = row < 0 ? null : sources.getCellBounds(row, row);
                if (bounds != null) position(listPane.getViewport(), bounds.y + anchor.offset());
                if (Objects.equals(key(focused), key(sources.getSelectedValue()))) position(detailPane(), sameSource ? detailPosition.y : 0);
            });
        }
    }

    private boolean sameRows(List<Source> next) {
        if (list.size() != next.size()) return false;
        for (int index = 0; index < list.size(); index++) {
            if (!next.get(index).samePresentation(list.get(index))) return false;
        }
        return true;
    }

    private Source selectedSource() {
        var selected = sources.getSelectedValue();
        return selected == null ? null : current.get(key(selected));
    }

    private static String key(Source source) { return source == null ? null : source.connection.key(); }

    private int index(String key) {
        if (key == null) return -1;
        for (int index = 0; index < list.size(); index++) {
            if (key.equals(key(list.get(index)))) return index;
        }
        return -1;
    }

    private Anchor listAnchor() {
        Point position = listPane.getViewport().getViewPosition();
        int index = sources.locationToIndex(position);
        Rectangle bounds = index < 0 ? null : sources.getCellBounds(index, index);
        return bounds == null ? null : new Anchor(key(list.get(index)), position.y - bounds.y);
    }

    private JViewport detailPane() { return detailPane.getViewport(); }

    private static void position(JViewport viewport, int y) {
        int limit = Math.max(0, viewport.getViewSize().height - viewport.getExtentSize().height);
        viewport.setViewPosition(new Point(0, Math.max(0, Math.min(y, limit))));
    }

    private JPanel sourceRow(Source source, boolean selected) {
        Color background = selected ? SELECTED : SURFACE;
        var row = new JPanel(new BorderLayout(11, 0));
        row.setBackground(background);
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, EDGE),
                BorderFactory.createEmptyBorder(11, 14, 10, 14)));
        row.add(marker(source.marker), BorderLayout.WEST);
        var captions = column(background);
        var name = label(source.name, 14, INK, true);
        name.setToolTipText(source.name);
        add(captions, name, 4);
        long success = source.connection.lastSuccessAt();
        var status = success > 0 ? "上次成功 · " + when(success)
                : "尚无成功检查";
        add(captions, label(status, 12, MUTED, false), 2);
        String coverage = source.coverage.lines().findFirst().orElse("");
        if (!coverage.isBlank()) add(captions, label(coverage, 11, MUTED, false), 0);
        if (source.deadlines != null) add(captions, label(CourseDeadlineReview.caption(source.deadlines.count), 11, MUTED, false), 2);
        row.add(captions, BorderLayout.CENTER);
        var side = column(background);
        add(side, label(source.health.label, 12, source.health.color(), true), 4);
        add(side, label(source.kind, 11, MUTED, false), 0);
        row.add(side, BorderLayout.EAST);
        return row;
    }

    private void showDetails(Source source) {
        shownSource = source;
        details.removeAll();
        if (source == null) {
            var title = label(list.isEmpty() ? "尚未接入来源" : "选择一个来源", 16, INK, true);
            add(details, title, 9);
            if (list.isEmpty()) add(details, wrapped("接入课程、群聊或网页后，可以在这里查看各来源的检查与实际覆盖。", SURFACE), 0);
        } else {
            add(details, label(source.name, 17, INK, true), 5);
            add(details, label(source.health.label, 13, source.health.color(), true), 5);
            add(details, wrapped(source.status, SURFACE), 10);
            long success = source.connection.lastSuccessAt();
            add(details, label(success > 0 ? "上次成功 · " + when(success) : "尚无成功检查", 12, MUTED, false), 5);
            long attempt = source.connection.lastAttemptAt();
            if (attempt > success) add(details, label("最近尝试 · " + when(attempt), 12, MUTED, false), 5);
            if (source.next > 0) add(details, label("下次尝试 · " + when(source.next), 12, MUTED, false), 0);
            if (source.inspect != null) {
                var action = row(SURFACE, FlowLayout.LEFT);
                action.add(button(source.action, false, event -> {
                    var active = current.get(source.connection.key());
                    if (active != null && active.inspect != null) open(active.inspect);
                }));
                add(details, action, 10);
            }
            section("实际覆盖", source.coverage);
            if (source.deadlines != null) {
                var action = row(SURFACE, FlowLayout.LEFT);
                action.add(button(CourseDeadlineReview.caption(source.deadlines.count), false, event -> {
                    var active = current.get(source.connection.key());
                    if (active != null && active.deadlines != null) open(active.deadlines.open);
                }));
                add(details, action, 10);
            }
            section("汇入范围", source.scope);
            var count = source.recent.stream().mapToInt(SourceStatistics.Day::originals).sum();
            boolean complete = !source.recent.isEmpty() && source.recent.stream().allMatch(SourceStatistics.Day::coverageComplete);
            section("最近 7 天", complete ? count + " 条原文" : count == 0
                    ? "暂无完整的收录计数" : "已记录 " + count + " 条原文 · 覆盖部分日期");
            if (count > 0) add(details, new CoverageBars(source.recent), 0);
        }
        details.revalidate();
        details.repaint();
    }

    private void section(String title, String text) {
        if (text.isBlank()) return;
        var content = column(SURFACE);
        content.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, EDGE),
                BorderFactory.createEmptyBorder(12, 0, 0, 0)));
        add(content, label(title, 13, INK, true), 7);
        add(content, wrapped(text, SURFACE), 0);
        add(details, content, 10);
    }

    private void open(Runnable action) {
        SwingUtilities.invokeLater(action);
    }

    private String when(long millis) {
        var value = Instant.ofEpochMilli(millis).atZone(zone);
        var today = LocalDate.now(zone);
        if (value.toLocalDate().equals(today)) return "今天 " + HOUR.format(value);
        return (value.getYear() == today.getYear() ? DATE : HISTORIC_DATE).format(value);
    }

    private static Component marker(String text) {
        var icon = label(text, 15, ACCENT_TEXT, true);
        icon.setHorizontalAlignment(javax.swing.SwingConstants.CENTER);
        icon.setPreferredSize(new Dimension(38, 38));
        icon.setBackground(PANEL);
        icon.setOpaque(true);
        var holder = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 8));
        holder.setOpaque(false);
        holder.add(icon);
        return holder;
    }

    private static JPanel metric(int count, String caption, Color color, boolean complete) {
        var metric = column(SURFACE);
        metric.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(12, 14, 11, 14)));
        String number = java.text.NumberFormat.getIntegerInstance().format(count);
        add(metric, label(complete ? number : count == 0 ? "—" : "≥ " + number, 24, color, true), 5);
        var title = label(caption, 12, MUTED, false);
        if (!complete) title.setToolTipText("本机收录记录尚未覆盖整周");
        add(metric, title, 0);
        return metric;
    }

    private static JScrollPane scroll(Component component) {
        var pane = new JScrollPane(component);
        pane.getViewport().setBackground(SURFACE);
        pane.getVerticalScrollBar().setUnitIncrement(16);
        styleScrollPane(pane);
        return pane;
    }

    private static final class DetailViewport extends JPanel implements Scrollable {
        DetailViewport(Component child) {
            super(new BorderLayout());
            setBackground(SURFACE);
            add(child, BorderLayout.NORTH);
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int axis, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int axis, int direction) { return Math.max(16, visible.height - 16); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private static final class CoverageBars extends JPanel {
        private final List<SourceStatistics.Day> values;

        CoverageBars(List<SourceStatistics.Day> values) {
            this.values = values;
            setBackground(SURFACE);
            setPreferredSize(new Dimension(250, 82));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 82));
            getAccessibleContext().setAccessibleName(values.stream()
                    .map(value -> SHORT_DAY.format(value.date()) + (value.coverageComplete() ? " " : " 已记录 ") + value.originals() + " 条")
                    .collect(java.util.stream.Collectors.joining("，")));
        }

        @Override protected void paintComponent(Graphics canvas) {
            super.paintComponent(canvas);
            var graphics = (Graphics2D) canvas.create();
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setFont(font(11, false));
            int max = Math.max(1, values.stream().mapToInt(SourceStatistics.Day::originals).max().orElse(0));
            int bottom = getHeight() - 22;
            int column = getWidth() / values.size();
            int bar = Math.min(21, Math.max(5, column - 10));
            for (int index = 0; index < values.size(); index++) {
                var value = values.get(index);
                int center = index * column + column / 2;
                int height = value.originals() == 0 ? 0 : Math.max(3, (int) ((long) (bottom - 4) * value.originals() / max));
                if (height == 0 && !value.coverageComplete()) continue;
                graphics.setColor(value.originals() == 0 ? EDGE : index == values.size() - 1 ? ACCENT : AXIS_LINE);
                graphics.fillRoundRect(center - bar / 2, bottom - height, bar, Math.max(2, height), 4, 4);
                String day = SHORT_DAY.format(value.date());
                graphics.setColor(MUTED);
                graphics.drawString(day, center - graphics.getFontMetrics().stringWidth(day) / 2, bottom + 16);
            }
            graphics.dispose();
        }
    }
}
