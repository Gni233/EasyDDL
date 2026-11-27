package app.luohui.windows;

import app.luohui.core.Intake;
import app.luohui.core.Intake.Kind;
import app.luohui.core.Intake.Rule;
import app.luohui.core.Intake.Source;
import app.luohui.windows.DesktopInbox.Channel;
import app.luohui.windows.DesktopInbox.Item;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Rectangle;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.Scrollable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.WindowConstants;

import static app.luohui.windows.Theme.*;

public final class Workbench {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("M 月 d 日 HH:mm", Locale.SIMPLIFIED_CHINESE);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M 月 d 日", Locale.SIMPLIFIED_CHINESE);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.SIMPLIFIED_CHINESE);
    private static final List<Channel> CHAT_SOURCES = List.of(Channel.WECHAT, Channel.QQ);

    private final DesktopInbox inbox;
    private final DesktopModel model;
    private final WindowsNotifications notifications = new WindowsNotifications();
    private final ChaoxingConnect chaoxing = new ChaoxingConnect();
    private final ZoneId zone;
    private final JFrame frame = new JFrame("罗汇");
    private final JLabel status = label("本机收件箱", 12, MUTED, false);
    private final JLabel count = label("", 12, MUTED, false);
    private final JLabel summary = label("", 13, INK, false);
    private final JTextArea notificationState = wrapped("采集暂停", RAIL);
    private final JButton notificationButton = button("开启系统通知", false, event -> toggleNotifications());
    private final DefaultListModel<Item> rows = new DefaultListModel<>();
    private final JList<Item> list = new JList<>(rows);
    private final JPanel details = new DetailViewport();
    private final LinkedHashMap<Channel, JButton> sourceButtons = new LinkedHashMap<>();
    private final LinkedHashMap<Kind, JButton> categoryButtons = new LinkedHashMap<>();
    private final Timer syncTimer = new Timer(15 * 60_000, event -> refreshFeeds(false));
    private final Timer reminderTimer = new Timer(30_000, event -> reminders());
    private final Timer chatTimer = new Timer(30_000, event -> refreshChat());
    private final LinkedHashMap<Channel, ChatSettings> chatSettings = new LinkedHashMap<>();
    private Channel channel;
    private Kind kind;
    private long selected = -1;
    private boolean rendering;
    private boolean syncing;
    private boolean modelBusy;
    private boolean chatBusy;
    private int nextChat;
    private TrayIcon tray;

    Workbench(DesktopInbox inbox, ZoneId zone) {
        this.inbox = inbox;
        this.model = new DesktopModel(inbox.directory());
        this.zone = zone;
        for (Channel channel : CHAT_SOURCES) chatSettings.put(channel, new ChatSettings(inbox.directory(), channel));
        build();
        render(-1);
    }

    public static void main(String[] args) {
        if (args.length == 2 && (args[0].equals("--write-icon") || args[0].equals("--write-msix-icons"))) {
            try {
                Path output = Path.of(args[1]);
                if (args[0].equals("--write-icon")) {
                    javax.imageio.ImageIO.write(icon(), "png", output.toFile());
                } else {
                    Files.createDirectories(output);
                    writeLogo(output.resolve("StoreLogo.png"), 50);
                    writeLogo(output.resolve("Square44x44Logo.png"), 44);
                    writeLogo(output.resolve("Square150x150Logo.png"), 150);
                }
                return;
            } catch (IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }
        SwingUtilities.invokeLater(() -> {
            install();
            String appData = System.getenv("LOCALAPPDATA");
            Path defaultDirectory = appData == null ? Path.of(System.getProperty("user.home"), ".luohui") : Path.of(appData, "Luohui");
            Path directory = Path.of(System.getProperty("luohui.data", defaultDirectory.toString()));
            FileChannel channel = null;
            try {
                Files.createDirectories(directory);
                channel = FileChannel.open(directory.resolve("instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock lock = channel.tryLock();
                if (lock == null) {
                    channel.close();
                    JOptionPane.showMessageDialog(null, "罗汇已在运行，请切换到原窗口。", "罗汇", JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
                ZoneId zone = ZoneId.systemDefault();
                Workbench app = new Workbench(new DesktopInbox(directory.resolve("inbox.properties"), zone), zone);
                FileChannel owned = channel;
                app.frame.addWindowListener(new WindowAdapter() {
                    @Override public void windowClosed(WindowEvent event) {
                        app.shutdown();
                        try {
                            owned.close();
                        } catch (IOException ignored) {}
                    }
                });
                app.show();
            } catch (IOException failure) {
                if (channel != null) {
                    try {
                        channel.close();
                    } catch (IOException ignored) {}
                }
                JOptionPane.showMessageDialog(null, "无法打开本机数据目录。\n" + failure.getMessage(), "罗汇", JOptionPane.ERROR_MESSAGE);
            }
        });
    }

    private static void writeLogo(Path destination, int size) throws IOException {
        var image = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.drawImage(icon(), 0, 0, size, size, null);
        graphics.dispose();
        javax.imageio.ImageIO.write(image, "png", destination.toFile());
    }

    JFrame window() {
        return frame;
    }

    void show() {
        frame.setVisible(true);
        installTray();
        reminderTimer.setInitialDelay(2500);
        reminderTimer.start();
        syncTimer.setInitialDelay(3500);
        syncTimer.start();
        chatTimer.setInitialDelay(10_000);
        chatTimer.start();
        if (Files.isRegularFile(inbox.directory().resolve("notifications.enabled"))) startNotifications(false);
    }

    private void build() {
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.setIconImage(icon());
        frame.setSize(1080, 720);
        frame.setMinimumSize(new Dimension(790, 570));
        frame.setLocationRelativeTo(null);
        JPanel root = panel(PAPER);
        root.add(sidebar(), BorderLayout.WEST);
        root.add(content(), BorderLayout.CENTER);
        frame.setContentPane(root);
        frame.getRootPane().registerKeyboardAction(event -> importText(), KeyStroke.getKeyStroke(KeyEvent.VK_V,
                Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW);
    }

    private JPanel sidebar() {
        JPanel side = panel(RAIL);
        side.setPreferredSize(new Dimension(170, 0));
        side.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, EDGE),
                BorderFactory.createEmptyBorder(18, 13, 15, 13)));
        JPanel masthead = panel(RAIL);
        JLabel mark = new JLabel(new ImageIcon(icon().getScaledInstance(32, 32, java.awt.Image.SCALE_SMOOTH)));
        masthead.add(mark, BorderLayout.WEST);
        JLabel name = label("罗汇", 21, INK, true);
        name.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));
        masthead.add(name);
        JPanel menu = column(RAIL);
        add(menu, masthead, 25);
        add(menu, label("信息源", 12, MUTED, true), 10);
        source(menu, null, "全部来源");
        for (Channel source : Channel.values()) source(menu, source, source.label);
        side.add(menu, BorderLayout.NORTH);
        JPanel management = column(RAIL);
        add(management, notificationState, 7);
        add(management, notificationButton, 8);
        notificationButton.setToolTipText("可读取新到达和仍保留在 Windows 通知中心的通知。");
        add(management, button("连接课程平台", false, event -> openChaoxing()), 8);
        add(management, button("管理网页订阅", false, event -> manageFeeds()), 8);
        add(management, button("配置订阅模型", false, event -> configureModel()), 8);
        add(management, button("清除示例", false, event -> clearSample()), 9);
        add(management, label("Windows 0.1.20", 11, MUTED, false), 0);
        side.add(management, BorderLayout.SOUTH);
        return side;
    }

    private void source(JPanel menu, Channel value, String text) {
        JButton control = button(text, false, event -> {
            channel = value;
            render(selected);
            if (value != null && CHAT_SOURCES.contains(value)) status.setText(chatSettings.get(value).automatic() && inbox.rule().sources().contains(value.source)
                    ? value.label + "同步已开启 · 新通知实时收录，电脑空闲时补查群消息。" : "可在「群聊同步」中开启自动补收。");
        });
        control.setHorizontalAlignment(JButton.LEFT);
        control.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        sourceButtons.put(value, control);
        add(menu, control, 5);
    }

    private JPanel content() {
        JPanel page = panel(PAPER);
        page.setBorder(BorderFactory.createEmptyBorder(18, 19, 14, 19));
        JPanel header = column(PAPER);
        JPanel top = panel(PAPER);
        top.add(label("聚合收件箱", 32, PEACH, true), BorderLayout.WEST);
        JPanel actions = row(PAPER, FlowLayout.RIGHT);
        actions.add(button("群聊同步", false, event -> selectChatSettings()));
        actions.add(button("体验示例", false, event -> sample()));
        actions.add(button("粘贴导入", true, event -> importText()));
        top.add(actions, BorderLayout.EAST);
        add(header, top, 14);

        JPanel rule = panel(PANEL);
        rule.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE),
                BorderFactory.createEmptyBorder(9, 11, 9, 8)));
        JPanel text = column(PANEL);
        add(text, label("当前订阅", 12, MAROON, true), 3);
        add(text, summary, 0);
        rule.add(text, BorderLayout.CENTER);
        JPanel edit = row(PANEL, FlowLayout.RIGHT);
        edit.add(button("生成订阅", false, event -> draft()));
        edit.add(button("编辑规则", false, event -> editRule()));
        rule.add(edit, BorderLayout.EAST);
        add(header, rule, 11);

        JPanel sort = panel(PAPER);
        JPanel kinds = row(PAPER, FlowLayout.LEFT);
        category(kinds, null, "全部");
        for (Kind value : Kind.values()) category(kinds, value, value.label);
        sort.add(kinds, BorderLayout.CENTER);
        sort.add(count, BorderLayout.EAST);
        add(header, sort, 10);
        page.add(header, BorderLayout.NORTH);

        list.setName("inbox-list");
        list.setBackground(PAPER);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(78);
        list.setCellRenderer((widget, item, index, on, focus) -> entryRow(item, on));
        list.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !rendering) {
                Item item = list.getSelectedValue();
                selected = item == null ? -1 : item.id();
                detail();
            }
        });
        JScrollPane detailScroll = scroll(details);
        detailScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, scroll(list), detailScroll);
        split.setBorder(null);
        split.setDividerSize(9);
        split.setResizeWeight(0.49);
        split.setDividerLocation(422);
        page.add(split);
        status.setBorder(BorderFactory.createEmptyBorder(9, 0, 0, 0));
        page.add(status, BorderLayout.SOUTH);
        return page;
    }

    private void category(JPanel panel, Kind value, String title) {
        JButton button = button(title, false, event -> {
            kind = value;
            render(selected);
        });
        categoryButtons.put(value, button);
        panel.add(button);
    }

    private void render(long preferred) {
        rendering = true;
        List<Item> visible = inbox.items().stream().filter(item -> (kind == null || item.kind() == kind)
                && (channel == null || item.evidence().stream().anyMatch(source -> source.channel() == channel))).toList();
        rows.clear();
        for (Item item : visible) rows.addElement(item);
        int index = 0;
        for (int i = 0; i < visible.size(); i++) if (visible.get(i).id() == preferred) index = i;
        if (visible.isEmpty()) {
            selected = -1;
        } else {
            list.setSelectedIndex(index);
            list.ensureIndexIsVisible(index);
            selected = visible.get(index).id();
        }
        rendering = false;
        sourceButtons.forEach((value, control) -> selected(control, channel == value));
        categoryButtons.forEach((value, control) -> selected(control, kind == value));
        count.setText(visible.size() + " 项");
        summary.setText(describe(inbox.rule(), false));
        detail();
    }

    private static void selected(JButton control, boolean active) {
        control.setBackground(active ? SELECTED : RAIL);
        control.setForeground(active ? MAROON : INK);
        control.setSelected(active);
    }

    private JPanel entryRow(Item item, boolean on) {
        var color = on ? SELECTED : PAPER;
        JPanel row = panel(color);
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, EDGE),
                BorderFactory.createEmptyBorder(8, 11, 8, 11)));
        JPanel meta = column(color);
        String state = item.done() ? " · 已处理" : item.attention() ? " · 待确认" : item.amended() ? " · 已改期" : "";
        add(meta, label(item.kind().label + (item.sample() ? " · 示例" : "") + state, 12, type(item.kind()), true), 4);
        add(meta, label(item.title(), 15, INK, true), 5);
        LinkedHashSet<String> origins = new LinkedHashSet<>();
        item.evidence().forEach(source -> origins.add(source.channel().label));
        add(meta, label(String.join(" + ", origins), 12, MUTED, false), 0);
        row.add(meta);
        if (item.due() != null) {
            var dateTime = Instant.ofEpochMilli(item.due()).atZone(zone);
            JPanel date = panel(color);
            JPanel lines = column(color);
            JLabel day = label(DAY.format(dateTime), 12, MAROON, true);
            JLabel clock = label(CLOCK.format(dateTime), 12, MAROON, true);
            day.setAlignmentX(Component.RIGHT_ALIGNMENT);
            clock.setAlignmentX(Component.RIGHT_ALIGNMENT);
            lines.add(day);
            lines.add(clock);
            date.add(lines, BorderLayout.EAST);
            date.setBorder(BorderFactory.createEmptyBorder(4, 8, 0, 0));
            row.add(date, BorderLayout.EAST);
        }
        return row;
    }

    private void detail() {
        details.removeAll();
        JPanel pane = column(PAPER);
        pane.setBorder(BorderFactory.createEmptyBorder(10, 10, 16, 11));
        Item item = inbox.item(selected);
        if (item == null) {
            add(pane, label("这里还没有要处理的事项", 18, MAROON, true), 9);
            add(pane, wrapped("可以用示例查看归并和改期，也可以粘贴消息或订阅 RSS / Atom。", PAPER), 10);
        } else {
            add(pane, label(item.kind().label + (item.sample() ? " · 示例" : ""), 12, type(item.kind()), true), 5);
            JTextArea title = wrapped(item.title(), PAPER);
            title.setFont(font(22, true));
            title.setForeground(MAROON);
            add(pane, title, 13);
            var course = item.evidence().reversed().stream().filter(source -> source.channel() == Channel.CHAOXING
                    && !source.origin().isBlank()).findFirst().orElse(null);
            if (item.kind() == Kind.HOMEWORK && course != null) add(pane, label(course.origin(), 13, MUTED, false), 8);
            if (item.due() != null) {
                add(pane, label((item.kind() == Kind.EVENT ? "报名截止  " : "截止  ") + date(item.due()), 15, INK, true), 5);
                int hours = inbox.rule().reminderHours();
                if (hours > 0 && !item.done() && !item.attention()) {
                    add(pane, label((item.sample() ? "示例提醒  " : "提醒时间  ")
                            + date(item.due() - hours * DesktopInbox.HOUR), 12, MUTED, false), 7);
                }
            } else if (item.kind() == Kind.HOMEWORK || item.kind() == Kind.EVENT) {
                add(pane, label("截止时间待确认", 13, MUTED, false), 7);
            }
            if (item.attention()) add(pane, wrapped("来源时间冲突或信息不足，请核对下方原文。", PAPER), 8);

            if (item.kind() == Kind.HOMEWORK && ChaoxingConnect.assignmentLink(item.link())) {
                add(pane, button("作业详情与提交", true, event -> openWork(item.id(), item.link())), 8);
                addWorkDetail(pane, item.workDetail());
            } else if (item.link() != null) {
                String action = action(item);
                add(pane, button(action + "  ↗", true, event -> openLink(item.link())), 4);
                add(pane, label(URI.create(item.link()).getHost(), 11, MUTED, false), 10);
            } else if (item.kind() == Kind.HOMEWORK) {
                add(pane, label(course == null ? "原文里没有提交链接。" : "同步课程作业后，可在这里打开作答窗口。", 12, MUTED, false), 8);
            }
            if (item.sample() && !item.amended() && item.title().contains("多元函数")) {
                add(pane, button("模拟收到延期", false, event -> changeSample()), 11);
            }
            int readable = 0;
            for (var source : item.evidence()) if (!source.approximate()) readable++;
            add(pane, label("来源原文 · " + readable + " 条", 15, MAROON, true), 8);
            for (var source : item.evidence().reversed()) {
                if (source.approximate()) continue;
                JPanel card = column(RAIL);
                card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE),
                        BorderFactory.createEmptyBorder(9, 9, 9, 9)));
                String name = source.copiedFromWechat() ? (course == null ? "群聊原文" : course.origin()) : source.origin();
                String origin = source.channel().label + (name.isEmpty() ? "" : " · " + name);
                add(card, label(origin, 12, MAROON, true), 4);
                add(card, label(date(source.time()), 11, MUTED, false), 5);
                add(card, wrapped(source.body(), RAIL), 0);
                if (source.link() != null && !source.link().equals(item.link())) {
                    add(card, button("打开这条来源的链接", false, event -> {
                        if (ChaoxingConnect.assignmentLink(source.link())) openWork(item.id(), source.link());
                        else openLink(source.link());
                    }), 0);
                }
                add(pane, card, 7);
            }
            if (readable < item.evidence().size()) add(pane, button("查看旧版微信识别记录", false,
                    event -> previousWechatRecognition(item.evidence().reversed().stream().filter(DesktopInbox.Evidence::approximate).toList())), 8);
            JPanel actions = row(PAPER, FlowLayout.LEFT);
            actions.add(button(item.done() ? "恢复待处理" : "标记已处理", false, event -> changeDone(item)));
            actions.add(button("删除", false, event -> delete(item)));
            add(pane, actions, 0);
        }
        details.add(pane, BorderLayout.NORTH);
        details.revalidate();
        details.repaint();
    }

    private void previousWechatRecognition(List<DesktopInbox.Evidence> records) {
        String message = records.isEmpty() ? "没有旧版微信截图识别记录。" : records.stream()
                .map(source -> date(source.time()) + " · " + source.origin() + "\n" + source.body())
                .collect(java.util.stream.Collectors.joining("\n\n"));
        JTextArea text = area(message, 14);
        text.setColumns(48);
        text.setEditable(false);
        text.setCaretPosition(0);
        JOptionPane.showMessageDialog(frame, scroll(text), "旧版微信识别记录", JOptionPane.PLAIN_MESSAGE);
    }

    private void addWorkDetail(JPanel pane, DesktopInbox.WorkDetail work) {
        if (work == null) return;
        if (!work.overview().isBlank()) add(pane, wrapped(work.overview(), PAPER), 10);
        if (!work.prompts().isBlank()) {
            add(pane, label("作业题目", 15, MAROON, true), 5);
            add(pane, wrapped(work.prompts(), PAPER), 10);
        }
        if (!work.attachments().isBlank()) {
            add(pane, label("作业附件", 15, MAROON, true), 5);
            add(pane, wrapped(work.attachments(), PAPER), 10);
        }
    }

    private void openWork(long id, String link) {
        try {
            boolean opened = chaoxing.openAssignment(inbox.directory(), link, work -> SwingUtilities.invokeLater(() -> apply(() -> {
                if (!frame.isDisplayable()) return;
                inbox.setWorkDetail(id, work);
                if (selected == id) detail();
            })), message -> SwingUtilities.invokeLater(() -> status.setText(message)));
            status.setText(opened ? "正在打开作业详情…" : "该作业的作答窗口已打开。");
        } catch (IOException unavailable) {
            error(unavailable.getMessage());
        }
    }

    private static String action(Item item) {
        if (item.kind() != Kind.HOMEWORK) return item.kind().action;
        URI uri = URI.create(item.link());
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("chaoxing.com") || host.endsWith(".chaoxing.com")) {
            String path = uri.getPath().toLowerCase(Locale.ROOT);
            if (path.contains("work") || path.contains("assignment")) return item.kind().action;
            if (path.isEmpty() || path.equals("/")) return "打开学习通首页";
        }
        return "打开作业原链接";
    }

    private void sample() {
        apply(() -> {
            long first = inbox.loadSample(System.currentTimeMillis());
            channel = null;
            kind = null;
            render(first);
            status.setText("示例已载入，可在高数作业详情里模拟延期。");
        });
    }

    private void clearSample() {
        apply(() -> {
            inbox.clearSamples();
            render(-1);
            status.setText("示例已清除。");
        });
    }

    private void changeSample() {
        apply(() -> {
            var result = inbox.sampleChange(System.currentTimeMillis());
            render(result.id());
            status.setText("示例截止时间和提醒时间已更新。");
        });
    }

    private void changeDone(Item item) {
        apply(() -> {
            inbox.setDone(item.id(), !item.done());
            render(item.id());
        });
    }

    private void delete(Item item) {
        if (ask("删除这项信息？", "将从本机收件箱移除这项信息及其来源原文。", "删除")) {
            apply(() -> {
                inbox.delete(item.id());
                render(-1);
            });
        }
    }

    private void importText() {
        String paste = clipboard();
        JTextArea text = area(paste.length() > 12_000 ? paste.substring(0, 12_000) : paste, 9);
        JTextField origin = new JTextField(32);
        JComboBox<Channel> sites = new JComboBox<>(new Channel[]{Channel.IMPORT, Channel.QQ, Channel.WECHAT, Channel.CHAOXING});
        if (channel == Channel.WECHAT || channel == Channel.QQ || channel == Channel.CHAOXING) sites.setSelectedItem(channel);
        JComboBox<String> categories = new JComboBox<>(new String[]{"自动识别", "作业", "报名", "资料", "待归类"});
        JPanel fields = column(PAPER);
        add(fields, label("消息或 HTTPS 链接", 13, MAROON, true), 5);
        add(fields, scroll(text), 9);
        JPanel selections = row(PAPER, FlowLayout.LEFT);
        selections.add(label("来源", 12, MUTED, false));
        selections.add(sites);
        selections.add(label("类型", 12, MUTED, false));
        selections.add(categories);
        add(fields, selections, 6);
        add(fields, label("来源标题或群名（选填）", 12, MUTED, false), 3);
        add(fields, origin, 0);
        while (ask("导入信息", fields, "收录")) {
            if (text.getText().isBlank()) {
                error("先填写一段文字或链接。");
                continue;
            }
            Kind chosen = categories.getSelectedIndex() == 0 ? null : Kind.values()[categories.getSelectedIndex() - 1];
            apply(() -> {
                var result = inbox.capture(new DesktopInbox.Input((Channel) sites.getSelectedItem(), origin.getText(),
                        text.getText(), System.currentTimeMillis(), chosen, false, null));
                channel = null;
                kind = null;
                render(result.id());
                status.setText(result.changed() ? "截止时间已更新。" : result.added() ? "已收录这条来源。" : "这条来源已在收件箱。");
                if (result.changed() && inbox.rule().notifyChanges()) notice("截止时间已更新", inbox.item(result.id()).title());
                reminders();
            });
            break;
        }
    }

    private String clipboard() {
        try {
            var clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            return clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor) ? (String) clipboard.getData(DataFlavor.stringFlavor) : "";
        } catch (Exception unavailable) {
            return "";
        }
    }

    private void draft() {
        if (modelBusy) {
            status.setText("正在等待模型返回订阅草案…");
            return;
        }
        DesktopModel.Configuration config;
        try {
            config = model.configuration();
        } catch (IOException problem) {
            error("无法读取订阅模型设置。");
            return;
        }
        JTextArea instruction = area("只收网页里的报名通知，截止前两天提醒我。", 4);
        JPanel form = column(PAPER);
        add(form, label("说一句你想跟进的信息", 13, MAROON, true), 6);
        add(form, scroll(instruction), 5);
        add(form, label(config.configured() ? "已配置模型 · " + config.model() : "尚未配置模型，可使用本地规则。", 12, MUTED, false), 4);
        add(form, label("模型只接收这段要求和当前订阅规则。", 12, MUTED, false), 0);
        String[] buttons = config.configured() ? new String[]{"用模型生成", "本地生成", "取消"} : new String[]{"本地生成", "取消"};
        while (true) {
            int choice = JOptionPane.showOptionDialog(frame, form, "生成订阅", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE,
                    null, buttons, buttons[0]);
            if (choice < 0 || choice == buttons.length - 1) return;
            String text = instruction.getText();
            if (text.isBlank() || text.length() > 1000) {
                error("请输入 1 至 1000 字的订阅要求。");
                continue;
            }
            if (config.configured() && choice == 0) {
                startModelDraft(config, text);
                return;
            }
            try {
                confirmRule(Intake.interpret(text, inbox.rule()));
                return;
            } catch (IllegalArgumentException invalid) {
                error(invalid.getMessage());
            }
        }
    }

    private void startModelDraft(DesktopModel.Configuration configuration, String text) {
        Rule current = inbox.rule();
        modelBusy = true;
        status.setText("正在等待 " + configuration.model() + " 生成订阅草案…");
        new SwingWorker<Rule, Void>() {
            @Override protected Rule doInBackground() throws Exception {
                return model.draft(configuration, text, current);
            }

            @Override protected void done() {
                modelBusy = false;
                if (!frame.isDisplayable()) return;
                try {
                    Rule proposal = get();
                    status.setText("模型已生成草案，请确认后启用。");
                    confirmRule(proposal);
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException invalid) {
                    status.setText("模型草案生成失败，可以尝试本地生成。");
                    Throwable cause = invalid.getCause();
                    if (cause instanceof java.net.SocketTimeoutException) error("本机模型请求超时。");
                    else if (cause instanceof IOException && cause.getMessage() != null && cause.getMessage().startsWith("模型接口返回")) {
                        error(cause.getMessage());
                    } else error("无法连接或验证模型结果。请检查设置，或使用本地生成。");
                }
            }
        }.execute();
    }

    private void confirmRule(Rule proposal) {
        if (ask("确认订阅草案", describe(proposal, true), "启用订阅")) {
            saveRule(proposal);
        }
    }

    private void configureModel() {
        DesktopModel.Configuration current;
        try {
            current = model.configuration();
        } catch (IOException problem) {
            error("无法读取订阅模型设置。");
            return;
        }
        JPanel form = column(PAPER);
        JTextField address = new JTextField(current.endpoint(), 38);
        JTextField modelName = new JTextField(current.model(), 38);
        JPasswordField secret = new JPasswordField(38);
        JCheckBox clear = new JCheckBox("清除该地址的已保存密钥");
        add(form, label("兼容 Chat Completions 的地址", 13, MAROON, true), 4);
        add(form, address, 8);
        add(form, label("模型标识", 13, MAROON, true), 4);
        add(form, modelName, 8);
        add(form, label(model.hasKey(current) ? "API Key 已保存，留空保留" : "API Key（如服务需要）", 13, MAROON, true), 4);
        add(form, secret, 4);
        add(form, clear, 7);
        add(form, label("本机可用 HTTP。密钥由 Windows 当前用户加密保存。", 12, MUTED, false), 0);
        while (ask("配置订阅模型", form, "保存")) {
            char[] typed = secret.getPassword();
            try {
                model.configure(address.getText(), modelName.getText(), typed, clear.isSelected());
                status.setText("订阅模型设置已保存。");
                return;
            } catch (IllegalArgumentException invalid) {
                error(invalid.getMessage());
            } catch (Exception failure) {
                error("无法保存模型设置或密钥。");
            } finally {
                Arrays.fill(typed, '\0');
                secret.setText("");
            }
        }
    }

    private void toggleNotifications() {
        if (notifications.running()) {
            notifications.stop();
            apply(() -> Files.deleteIfExists(inbox.directory().resolve("notifications.enabled")));
            setNotificationStatus("采集暂停", false);
            return;
        }
        startNotifications(true);
    }

    private void startNotifications(boolean ask) {
        setNotificationStatus("正在检查 Windows 通知权限…", true);
        try {
            notifications.start(ask, state -> SwingUtilities.invokeLater(() -> {
                if (!frame.isDisplayable()) return;
                switch (state.code()) {
                    case "ALLOWED" -> {
                        if (!notifications.running()) return;
                        setNotificationStatus("采集中 · 等待 Windows 通知", true);
                        apply(() -> Files.writeString(inbox.directory().resolve("notifications.enabled"), "true"));
                    }
                    case "NEEDS_PACKAGE" -> setNotificationStatus("需从开始菜单打开通知版", false);
                    case "DENIED", "NEEDS_PERMISSION" -> {
                        setNotificationStatus("Windows 通知权限未授权", false);
                        apply(() -> Files.deleteIfExists(inbox.directory().resolve("notifications.enabled")));
                    }
                    default -> setNotificationStatus("通知接入失败，可重试", false);
                }
                if (ask && state.code().equals("NEEDS_PACKAGE")) {
                    JOptionPane.showMessageDialog(frame, "请安装罗汇的 Windows 通知版 MSIX，再从开始菜单打开罗汇开启采集。",
                            "Windows 通知采集", JOptionPane.INFORMATION_MESSAGE);
                } else if (ask && state.code().equals("DENIED") && ask("Windows 通知权限", "系统未授予通知访问权限。", "打开系统设置")) {
                    try {
                        Desktop.getDesktop().browse(URI.create("ms-settings:privacy-notifications"));
                    } catch (IOException | RuntimeException unavailable) {
                        error("请在 Windows 设置中搜索「通知访问权限」。");
                    }
                }
            }), message -> SwingUtilities.invokeLater(() -> receiveNotification(message)));
        } catch (IOException failure) {
            setNotificationStatus("无法加载通知接入组件", false);
        }
    }

    private void receiveNotification(DesktopInbox.Input message) {
        if (!frame.isDisplayable() || !notifications.running()) return;
        if (message.channel() == Channel.QQ) {
            String course = chatSettings.get(Channel.QQ).course(inbox.rule());
            if (!ChatHistory.groupMatchesCourse(Channel.QQ, message.origin(), course)) {
                var candidate = Intake.parse(Source.QQ, message.origin(), message.body(), message.time(), zone, null);
                if (candidate != null && candidate.kind() == Kind.HOMEWORK) return;
            }
        }
        apply(() -> {
            var result = inbox.capture(message);
            if (!result.added()) return;
            render(selected);
            setNotificationStatus("最近收录 · " + message.channel().label, true);
            if (result.changed() && inbox.rule().notifyChanges()) notice("截止时间已更新", inbox.item(result.id()).title());
            reminders();
        });
    }

    private void selectChatSettings() {
        var subscribed = CHAT_SOURCES.stream().filter(chat -> inbox.rule().sources().contains(chat.source)).toList();
        if (subscribed.isEmpty()) {
            status.setText("请先在订阅中加入 QQ 或微信来源。");
        } else if (channel != null && subscribed.contains(channel)) {
            manageChat(channel);
        } else if (subscribed.size() == 1) {
            manageChat(subscribed.getFirst());
        } else {
            var labels = subscribed.stream().map(chat -> chat.label).toArray(String[]::new);
            int selection = JOptionPane.showOptionDialog(frame, "选择要查看的同步设置", "群聊同步",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, labels, labels[0]);
            if (selection >= 0) manageChat(subscribed.get(selection));
        }
    }

    private void manageChat(Channel chat) {
        Rule rule = inbox.rule();
        ChatSettings settings = chatSettings.get(chat);
        boolean enabled = settings.automatic();
        String course = settings.course(rule);
        long last = settings.saved.lastCheck(rule, course);
        String info = (enabled ? "自动补收已开启。" : "自动补收已暂停。")
                + "\n罗汇运行时，每隔 30 分钟在电脑空闲期间补查。"
                + (rule.kinds().contains(Kind.HOMEWORK) ? "\n作业按消息发送日期补查最近 4 个月。" : "")
                + (!course.isBlank() ? "\nQQ 作业课程 · " + course : "")
                + (last > 0 ? "\n上次补查 · " + date(last) : "\n首次补查将在" + chat.label + "登录且电脑空闲时开始。");
        String change = enabled ? "暂停自动补收" : "开启自动补收";
        String[] buttons = new String[]{"立即补收", change, chat == Channel.QQ ? "修改作业课程" : "查看旧识别", "关闭"};
        int choice = JOptionPane.showOptionDialog(frame, info, chat.label + "群聊同步", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, buttons, "关闭");
        if (choice == 0) syncChat(chat, true);
        if (choice == 1) apply(() -> {
            settings.setAutomatic(!enabled);
            status.setText(chat.label + (enabled ? "自动补收已暂停。" : "自动补收已开启 · 等待电脑空闲。"));
        });
        if (choice == 2 && chat == Channel.QQ) editQqCourse(settings);
        if (choice == 2 && chat == Channel.WECHAT) previousWechatRecognition(inbox.previousWechatRecognition());
    }

    private void editQqCourse(ChatSettings settings) {
        JTextField field = new JTextField(settings.course, 24);
        Object[] content = {"填写本学期课程或群名的一部分，罗汇会在 QQ 群名册中匹配。留空可从所有 QQ 群补收作业。", field};
        if (!ask("QQ 作业课程", content, "保存")) return;
        String value = field.getText().strip();
        if (value.length() > 60 || value.codePoints().anyMatch(Character::isISOControl)) {
            error("请使用 60 字以内的课程或群名。");
            return;
        }
        apply(() -> {
            Files.writeString(settings.courseFile, value);
            settings.course = value;
            status.setText("QQ 作业课程范围已保存。");
        });
    }

    private void refreshChat() {
        if (chatBusy) return;
        for (int i = 0; i < CHAT_SOURCES.size(); i++) {
            var chat = CHAT_SOURCES.get(nextChat);
            nextChat = (nextChat + 1) % CHAT_SOURCES.size();
            syncChat(chat, false);
            if (chatBusy) break;
        }
    }

    private void syncChat(Channel chat, boolean manual) {
        if (chatBusy) {
            if (manual) status.setText("群聊补查正在运行…");
            return;
        }
        Rule current = inbox.rule();
        if (!current.sources().contains(chat.source)) return;
        ChatSettings settings = chatSettings.get(chat);
        var saved = settings.saved;
        String course = settings.course(current);
        long timeSinceCheck = System.currentTimeMillis() - saved.lastCheck(current, course);
        if (!manual && (!settings.automatic() || (timeSinceCheck >= 0 && timeSinceCheck < ChatHistory.INTERVAL))) return;
        chatBusy = true;
        if (manual) status.setText("正在查找" + chat.label + "群消息…");
        new SwingWorker<ChatHistory.Scan, Void>() {
            @Override protected ChatHistory.Scan doInBackground() throws Exception {
                return ChatHistory.sync(model, chat, current, course, zone, saved, !manual);
            }

            @Override protected void done() {
                chatBusy = false;
                if (!frame.isDisplayable()) return;
                try {
                    ChatHistory.Scan scan = get();
                    Rule latest = inbox.rule();
                    if (!latest.sources().contains(chat.source) || !scan.plan().matches(latest, settings.course(latest)) || (!manual && !settings.automatic())) return;
                    var results = inbox.capture(scan.messages());
                    long imported = results.stream().filter(DesktopInbox.Result::added).count();
                    long lastCheck = scan.state().equals("DONE") ? System.currentTimeMillis() : saved.lastCheck(current, course);
                    var updated = new ChatHistory.Saved(scan.plan(), lastCheck);
                    if (!updated.equals(saved)) {
                        ChatHistory.save(settings.planFile, updated);
                        settings.saved = updated;
                    }
                    if (imported > 0) render(selected);
                    if (manual || imported > 0 || scan.state().equals("DONE")) status.setText(chat.label + " · " + switch (scan.state()) {
                        case "DONE" -> (manual ? "补收" : "自动补查")
                                + " · 检查 " + scan.groups() + " 个群 · 收录 " + imported + " 条"
                                + (scan.partial() ? " · 部分历史未覆盖" : "");
                        case "NOT_OPEN" -> "打开并登录后即可补收群聊。";
                        case "OCR_UNAVAILABLE" -> "本机没有中文文字识别组件。";
                        case "CLIPBOARD_UNAVAILABLE" -> "暂时无法保护剪贴板内容，可稍后补收。";
                        case "FOCUS" -> "未能将窗口切到前台，可重试补收。";
                        case "INTERRUPTED" -> "搜索已中断" + (imported > 0 ? " · 已收录 " + imported + " 条" : "") + " · 可重新补收。";
                        case "GROUPS_UNAVAILABLE" -> "无法读取群聊名册，请保持 QQ 主窗口打开后补收。";
                        case "COURSE_NOT_FOUND" -> "群名册暂未找到所设的作业课程。";
                        case "SEARCH_UNAVAILABLE" -> "QQ 没有打开本地聊天记录搜索，可重试补收。";
                        default -> "无法读取聊天记录，可重试补收。";
                    });
                    if (imported > 0) reminders();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException | IOException failure) {
                    if (manual) status.setText(chat.label + "群聊补收失败，可重试。");
                }
            }
        }.execute();
    }

    private static final class ChatSettings {
        private final Path planFile;
        private final Path preferenceFile;
        private final Path notificationFlag;
        private final Path courseFile;
        private ChatHistory.Saved saved;
        private Boolean preference;
        private String course = "";

        ChatSettings(Path directory, Channel chat) {
            String prefix = chat == Channel.QQ ? "qq-history" : "wechat-history";
            planFile = directory.resolve(prefix + ".properties");
            preferenceFile = directory.resolve(prefix + ".preference");
            notificationFlag = directory.resolve("notifications.enabled");
            courseFile = chat == Channel.QQ ? directory.resolve("qq-homework-course.txt") : null;
            saved = ChatHistory.read(planFile);
            try {
                preference = switch (Files.readString(preferenceFile).strip()) {
                    case "true" -> true;
                    case "false" -> false;
                    default -> null;
                };
            } catch (IOException ignored) {}
            if (courseFile != null) {
                try { course = Files.readString(courseFile).strip(); } catch (IOException ignored) {}
            }
        }

        boolean automatic() { return preference != null ? preference : Files.isRegularFile(notificationFlag); }
        String course(Rule rule) { return rule.kinds().contains(Kind.HOMEWORK) ? course : ""; }

        void setAutomatic(boolean enabled) throws IOException {
            Files.writeString(preferenceFile, Boolean.toString(enabled));
            preference = enabled;
        }
    }

    private void setNotificationStatus(String text, boolean active) {
        notificationState.setText(text);
        notificationState.setForeground(active ? GREEN.darker() : MUTED);
        notificationButton.setText(active ? "暂停系统通知" : "开启系统通知");
    }

    private void openChaoxing() {
        String[] platforms = {"国科大在线", "学习通", "取消"};
        int choice = JOptionPane.showOptionDialog(frame, "请选择课程平台。登录后会直接收录可提交的作业。", "连接课程平台",
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, platforms, platforms[0]);
        if (choice < 0 || choice == 2) return;
        try {
            boolean opened = chaoxing.open(inbox.directory(), choice == 0 ? ChaoxingConnect.UCAS_COURSES : ChaoxingConnect.HOME,
                    scan -> SwingUtilities.invokeLater(() -> apply(() -> receiveCourseScan(scan))),
                    message -> SwingUtilities.invokeLater(() -> status.setText(message)));
            status.setText(opened ? "正在打开学习通官方网页…" : "学习通网页已打开，请切换到该窗口。");
        } catch (IOException unavailable) {
            error("无法启动学习通网页组件。请检查罗汇程序文件是否完整。");
        }
    }

    private void receiveCourseScan(ChaoxingConnect.Scan scan) throws IOException {
        if (!frame.isDisplayable()) return;
        var results = inbox.capture(scan.inputs());
        long added = results.stream().filter(DesktopInbox.Result::added).count();
        long unchanged = results.stream().filter(result -> result.id() >= 0 && !result.added()).count();
        long excluded = results.size() - added - unchanged;
        if (added > 0) render(selected);
        String source = scan.courses().size() == 1 ? scan.courses().getFirst() : "当前作业页";
        status.setText("学习通 · " + source + " · 检查 " + scan.inspected() + " 条 · 收录 " + added
                + " · 已有 " + unchanged + (excluded > 0 ? " · 未纳入 " + excluded : "")
                + (scan.partial() ? " · 部分内容未能确认" : ""));
        if (inbox.rule().notifyChanges()) {
            for (var result : results) if (result.changed()) notice("截止时间已更新", inbox.item(result.id()).title());
        }
        if (added > 0) reminders();
    }

    private void editRule() {
        Rule current = inbox.rule();
        JPanel panel = column(PAPER);
        JPanel sources = row(PAPER, FlowLayout.LEFT);
        LinkedHashMap<Source, JCheckBox> sourceOptions = new LinkedHashMap<>();
        for (Source source : Source.values()) {
            JCheckBox option = new JCheckBox(source == Source.IMPORT ? "网页 / 导入" : source.label, current.sources().contains(source));
            sourceOptions.put(source, option);
            sources.add(option);
        }
        JPanel types = row(PAPER, FlowLayout.LEFT);
        LinkedHashMap<Kind, JCheckBox> kindOptions = new LinkedHashMap<>();
        for (Kind type : Kind.values()) {
            JCheckBox option = new JCheckBox(type.label, current.kinds().contains(type));
            kindOptions.put(type, option);
            types.add(option);
        }
        JTextField keywords = new JTextField(String.join("、", current.keywords()), 32);
        JTextField hours = new JTextField(Integer.toString(current.reminderHours()), 6);
        JCheckBox change = new JCheckBox("确认改期后提醒", current.notifyChanges());
        add(panel, label("来源", 13, MAROON, true), 4);
        add(panel, sources, 8);
        add(panel, label("类型", 13, MAROON, true), 4);
        add(panel, types, 10);
        add(panel, label("关键词（用顿号分隔，留空不限）", 13, MAROON, true), 4);
        add(panel, keywords, 10);
        add(panel, label("提前多少小时提醒（0 表示关闭）", 13, MAROON, true), 4);
        add(panel, hours, 7);
        add(panel, change, 0);
        while (ask("编辑订阅", panel, "保存规则")) {
            try {
                EnumSet<Source> sourceValues = EnumSet.noneOf(Source.class);
                sourceOptions.forEach((source, option) -> { if (option.isSelected()) sourceValues.add(source); });
                EnumSet<Kind> kindValues = EnumSet.noneOf(Kind.class);
                kindOptions.forEach((type, option) -> { if (option.isSelected()) kindValues.add(type); });
                if (sourceValues.isEmpty() || kindValues.isEmpty()) throw new IllegalArgumentException("请至少保留一个来源和类型。");
                int value = Integer.parseInt(hours.getText().trim());
                if (value < 0 || value > 168) throw new NumberFormatException();
                saveRule(new Rule(sourceValues, kindValues, value, change.isSelected(), Intake.keywords(keywords.getText())));
                return;
            } catch (NumberFormatException invalid) {
                error("请输入 0 到 168 小时。");
            } catch (IllegalArgumentException invalid) {
                error(invalid.getMessage());
            }
        }
    }

    private void saveRule(Rule proposal) {
        apply(() -> {
            inbox.saveRule(proposal);
            for (var chat : chatSettings.entrySet()) {
                if (chat.getValue().preference == null && proposal.sources().contains(chat.getKey().source)) chat.getValue().setAutomatic(true);
            }
            render(selected);
            status.setText("订阅规则已更新。");
            reminders();
        });
    }

    private void manageFeeds() {
        JTextArea addresses = area(String.join("\n", inbox.feeds()), 7);
        JPanel panel = column(PAPER);
        add(panel, label("每行填写一个 HTTPS RSS / Atom 地址", 13, MAROON, true), 5);
        add(panel, scroll(addresses), 6);
        add(panel, label("运行时每 15 分钟更新，按当前网页订阅规则收录。", 12, MUTED, false), 0);
        int choice;
        while ((choice = JOptionPane.showOptionDialog(frame, panel, "网页订阅", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE,
                null, new String[]{"保存并更新", "立即更新已保存订阅", "取消"}, "保存并更新")) >= 0 && choice != 2) {
            if (choice == 1) {
                refreshFeeds(true);
                return;
            }
            try {
                List<String> normalized = addresses.getText().lines().map(String::trim).filter(line -> !line.isEmpty())
                        .map(WebFeeds::address).map(URI::toString).distinct().toList();
                if (normalized.size() > 12) throw new IllegalArgumentException("首版最多设置 12 个网页订阅。");
                apply(() -> {
                    inbox.saveFeeds(normalized);
                    refreshFeeds(true);
                });
                return;
            } catch (IllegalArgumentException invalid) {
                error(invalid.getMessage());
            }
        }
    }

    private void refreshFeeds(boolean requested) {
        if (syncing) return;
        List<String> feeds = inbox.feeds();
        if (feeds.isEmpty() || !inbox.rule().sources().contains(Source.IMPORT)) {
            if (requested) status.setText(feeds.isEmpty() ? "还没有网页订阅。" : "当前规则未订阅网页来源。");
            return;
        }
        syncing = true;
        if (requested) status.setText("正在更新网页订阅…");
        record Sync(List<DesktopInbox.Input> entries, List<String> failed) {}
        new SwingWorker<Sync, Void>() {
            @Override protected Sync doInBackground() {
                ArrayList<DesktopInbox.Input> entries = new ArrayList<>();
                ArrayList<String> failed = new ArrayList<>();
                for (String feed : feeds) {
                    try {
                        entries.addAll(WebFeeds.load(feed, System.currentTimeMillis()));
                    } catch (Exception unavailable) {
                        failed.add(URI.create(feed).getHost());
                    }
                }
                return new Sync(entries, failed);
            }

            @Override protected void done() {
                syncing = false;
                if (!frame.isDisplayable()) return;
                try {
                    Sync result = get();
                    apply(() -> {
                        if (!feeds.equals(inbox.feeds())) {
                            refreshFeeds(true);
                            return;
                        }
                        var saved = inbox.capture(result.entries());
                        long added = saved.stream().filter(DesktopInbox.Result::added).count();
                        if (added > 0) render(selected);
                        status.setText("网页订阅 · 收录 " + added + " 条来源"
                                + (result.failed().isEmpty() ? "" : " · 更新失败：" + String.join("、", result.failed())));
                        for (var item : saved) {
                            if (item.changed() && inbox.rule().notifyChanges()) notice("截止时间已更新", inbox.item(item.id()).title());
                        }
                        reminders();
                    });
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException failed) {
                    status.setText("网页订阅更新失败。");
                }
            }
        }.execute();
    }

    private void openLink(String text) {
        try {
            URI uri = URI.create(text);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null) {
                error("这个链接无法安全打开。");
                return;
            }
            Desktop.getDesktop().browse(uri);
            status.setText("已交给 Windows 打开 " + uri.getHost());
        } catch (IOException | RuntimeException failure) {
            error("Windows 无法打开这个链接。");
        }
    }

    private void reminders() {
        apply(() -> {
            var due = inbox.dueReminders(System.currentTimeMillis());
            for (Item item : due) notice("即将截止", item.title() + " · " + date(item.due()));
        });
    }

    private void installTray() {
        if (!SystemTray.isSupported()) return;
        try {
            tray = new TrayIcon(icon(), "罗汇");
            tray.setImageAutoSize(true);
            tray.addActionListener(event -> SwingUtilities.invokeLater(() -> {
                frame.setState(JFrame.NORMAL);
                frame.toFront();
            }));
            SystemTray.getSystemTray().add(tray);
        } catch (java.awt.AWTException unavailable) {
            tray = null;
        }
    }

    private void notice(String title, String message) {
        status.setText(title + " · " + message);
        status.setForeground(GREEN.darker());
        if (tray != null) tray.displayMessage("罗汇 · " + title, message, TrayIcon.MessageType.INFO);
    }

    private void shutdown() {
        syncTimer.stop();
        reminderTimer.stop();
        chatTimer.stop();
        notifications.stop();
        chaoxing.stop();
        if (tray != null) SystemTray.getSystemTray().remove(tray);
    }

    private String date(long value) {
        return TIME.format(Instant.ofEpochMilli(value).atZone(zone));
    }

    private static String describe(Rule rule, boolean detailed) {
        String from = String.join("、", rule.sources().stream().map(source -> source == Source.IMPORT ? "网页 / 导入" : source.label).toList());
        String types = String.join("、", rule.kinds().stream().map(item -> item.label).toList());
        String offset = rule.reminderHours() == 0 ? "关闭截止提醒" : "提前 " + rule.reminderHours() + " 小时提醒";
        String basics = from + " · " + types + " · " + offset;
        if (detailed) basics += "\n" + (rule.notifyChanges() ? "通知改期" : "关闭改期提醒");
        if (!rule.keywords().isEmpty()) basics += (detailed ? "\n" : " · ") + "关键词 " + String.join("、", rule.keywords());
        return basics;
    }

    private static JTextArea wrapped(String text, java.awt.Color back) {
        JTextArea plain = area(text, 0);
        plain.setEditable(false);
        plain.setColumns(0);
        plain.setOpaque(true);
        plain.setBackground(back);
        plain.setMargin(new java.awt.Insets(1, 0, 1, 0));
        plain.setBorder(null);
        return plain;
    }

    private static JScrollPane scroll(Component component) {
        JScrollPane pane = new JScrollPane(component);
        pane.setBorder(BorderFactory.createLineBorder(EDGE));
        pane.getViewport().setBackground(PAPER);
        pane.getVerticalScrollBar().setUnitIncrement(16);
        return pane;
    }

    private static final class DetailViewport extends JPanel implements Scrollable {
        DetailViewport() {
            super(new BorderLayout());
            setBackground(PAPER);
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int axis, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int axis, int direction) { return Math.max(16, visible.height - 16); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private boolean ask(String title, Object body, String confirm) {
        return JOptionPane.showOptionDialog(frame, body, title, JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{confirm, "取消"}, confirm) == 0;
    }

    private void error(String message) {
        JOptionPane.showMessageDialog(frame, message, "罗汇", JOptionPane.ERROR_MESSAGE);
    }

    private void apply(IoAction action) {
        try {
            action.run();
        } catch (IOException problem) {
            error("保存本机数据失败。\n" + problem.getMessage());
        }
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }
}
