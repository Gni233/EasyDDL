package app.easyddl.windows;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;

import static app.easyddl.windows.Theme.*;

final class WindowsOnboarding {
    private WindowsOnboarding() {}

    static JComponent page(Runnable connect, Runnable paste, Runnable notifications, Runnable later) {
        var page = new JPanel(new GridBagLayout());
        page.setBackground(PAPER);

        var card = surface(SURFACE, EDGE, 18);
        card.setLayout(new GridBagLayout());
        card.setBorder(BorderFactory.createEmptyBorder(32, 34, 28, 34));

        var intro = column(SURFACE);
        add(intro, label("作业截止，一处看清", 30, INK, true), 11);
        add(intro, label("汇入作业后，EasyDDL 会按截止时间整理。", 14, BODY, false), 4);
        add(intro, label("桌面卡片让你随时看到最近一项。", 14, BODY, false), 24);

        var primary = button("连接课程平台", true, event -> connect.run());
        primary.setFont(font(14, true));
        primary.setBorder(BorderFactory.createEmptyBorder(11, 19, 11, 19));
        add(intro, primary, 14);

        var alternatives = new JPanel();
        alternatives.setOpaque(false);
        alternatives.setLayout(new BoxLayout(alternatives, BoxLayout.X_AXIS));
        alternatives.add(quietButton("粘贴文字或链接", event -> paste.run()));
        alternatives.add(Box.createHorizontalStrut(5));
        alternatives.add(quietButton("读取 QQ / 微信通知", event -> notifications.run()));
        add(intro, alternatives, 20);

        var skip = quietButton("稍后再设置", event -> later.run());
        skip.setForeground(MUTED);
        skip.setFont(font(13, false));
        add(intro, skip, 0);

        var position = new GridBagConstraints();
        position.anchor = GridBagConstraints.LINE_START;
        card.add(intro, position);
        position.gridx = 1;
        position.insets = new Insets(0, 32, 0, 0);
        card.add(preview(), position);
        var center = new GridBagConstraints();
        center.insets = new Insets(18, 18, 18, 18);
        page.add(card, center);
        return page;
    }

    private static JPanel preview() {
        var backdrop = surface(PAPER, null, 13);
        backdrop.setLayout(new GridBagLayout());
        backdrop.setPreferredSize(new Dimension(272, 230));
        var examples = new JPanel(new BorderLayout(0, 12));
        examples.setOpaque(false);

        var card = surface(SURFACE, EDGE, 10);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(BorderFactory.createEmptyBorder(13, 14, 12, 14));
        var header = pair(label("最近DDL", 15, INK, true), label("剩余 3 小时", 11, MUTED, false));
        add(card, header, 12);

        add(card, pair(label("数据结构 · 第 6 章习题", 12, INK, true),
                label("今晚 23:59", 11, urgentText, false)), 8);
        var divider = new JPanel();
        divider.setBackground(CARD_DIVIDER);
        divider.setPreferredSize(new Dimension(1, 1));
        divider.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        add(card, divider, 8);
        add(card, pair(label("大学英语 · 课堂小结", 12, BODY, false),
                label("明天 18:00", 11, MUTED, false)), 0);

        examples.add(card);
        var caption = label("桌面卡片示例", 12, MUTED, false);
        caption.setHorizontalAlignment(JLabel.CENTER);
        examples.add(caption, BorderLayout.SOUTH);
        backdrop.add(examples);
        return backdrop;
    }

    private static JPanel pair(JLabel left, JLabel right) {
        var row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);
        row.add(left);
        row.add(right, BorderLayout.EAST);
        return row;
    }

    private static JPanel surface(Color fill, Color edge, int radius) {
        var panel = new JPanel() {
            @Override protected void paintComponent(Graphics canvas) {
                paintRounded(canvas, 0, 0, getWidth(), getHeight(), radius, fill, edge);
            }
        };
        panel.setOpaque(false);
        return panel;
    }
}
