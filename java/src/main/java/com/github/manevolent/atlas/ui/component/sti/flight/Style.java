package com.github.manevolent.atlas.ui.component.sti.flight;

import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.util.Locale;
import java.util.function.Consumer;

final class Style {
    static final Color BG = new Color(0x0e131b), CARD = new Color(0x161d28), INSET = new Color(0x101720),
            BORDER = new Color(0x2c3746), HAIR = new Color(0x212c39), FG = new Color(0xe9eff7), DIM = new Color(0xa5b3c6),
            SUB = new Color(0x8597b0), CYAN = new Color(0x55decc), BLUE = new Color(0x77b5ff),
            ORANGE = new Color(0xffb36a), RED = new Color(0xff7876), PURPLE = new Color(0xc3a4ff),
            LIME = new Color(0xc6df78), ACTIVE = new Color(0x1a393c);
    static final Color[] CYL = {CYAN, BLUE, PURPLE, ORANGE};
    static Font font(int size, boolean bold) { return new Font("Segoe UI", bold ? Font.BOLD : Font.PLAIN, size); }
    static Font mono(int size) { return new Font("Consolas", Font.PLAIN, size); }
    static String fmt(String s, Object... args) { return String.format(Locale.ROOT, s, args); }
    static String time(long ms) {
        long n = Math.abs(ms);
        return fmt("%s%02d:%02d.%03d", ms < 0 ? "−" : "", n / 60000, (n / 1000) % 60, n % 1000);
    }
    static String delta(long ms) { return fmt("%+.3f s", ms / 1000.0); }
    static JPanel panel(LayoutManager layout, Color color) {
        var p = new JPanel(layout);
        p.setOpaque(color != null);
        if (color != null) p.setBackground(color);
        return p;
    }
    static JPanel row(Component... cells) {
        var p = panel(new FlowLayout(FlowLayout.LEADING, 6, 0), null);
        for (Component c : cells) p.add(c);
        return p;
    }
    static JPanel stack() {
        var p = panel(null, null);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        return p;
    }
    static void push(JPanel p, JComponent c, int gap) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.setMaximumSize(new Dimension(10000, c.getPreferredSize().height));
        p.add(c);
        if (gap > 0) p.add(Box.createVerticalStrut(gap));
    }
    static JLabel label(String s, int size, Color color, boolean bold) {
        var l = new JLabel(s);
        l.putClientProperty("html.disable", true);
        l.setForeground(color);
        l.setFont(font(size, bold));
        return l;
    }
    static JLabel cap(String s) { return label(s, 11, DIM, true); }
    static JLabel value(String s, int size, Color color) {
        var l = label(s, size, color, false);
        l.setFont(mono(size));
        return l;
    }
    static JTextArea paragraph(String s, Color color) {
        var t = new JTextArea(s);
        t.setEditable(false);
        t.setOpaque(false);
        t.setWrapStyleWord(true);
        t.setLineWrap(true);
        t.setForeground(color);
        t.setFont(font(13, false));
        t.setBorder(null);
        t.setSize(256, 1000);
        return t;
    }
    static JPanel side() {
        var p = stack();
        p.setOpaque(true);
        p.setBackground(CARD);
        p.setBorder(new EmptyBorder(14, 16, 14, 16));
        return p;
    }
    static JScrollPane scroll(JComponent content) {
        var s = new JScrollPane(content, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        s.setPreferredSize(new Dimension(312, 350));
        s.getViewport().setBackground(CARD);
        s.getVerticalScrollBar().setUnitIncrement(18);
        s.setBorder(new LineBorder(BORDER));
        return s;
    }
    static JButton button(String label, Runnable action) {
        var b = new JButton(label);
        b.setFont(font(13, true));
        b.setForeground(FG);
        b.setBackground(new Color(0x253140));
        b.putClientProperty("JButton.buttonType", "borderless");
        b.putClientProperty("JComponent.minimumWidth", 0);
        b.setMargin(new Insets(6, 12, 6, 12));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> action.run());
        return b;
    }
    static JButton primary(String s, Runnable action) {
        var b = button(s, action);
        b.setBackground(CYAN);
        b.setForeground(BG);
        return b;
    }
    static <T> JComboBox<T> combo(T[] items, Consumer<T> change) {
        var c = new JComboBox<>(items);
        c.setFont(font(13, false));
        c.setBackground(CARD);
        c.setForeground(FG);
        c.setMaximumRowCount(12);
        c.addActionListener(e -> { if (c.getSelectedIndex() >= 0) change.accept(c.getItemAt(c.getSelectedIndex())); });
        return c;
    }
    static JComponent divider() {
        var p = panel(null, BORDER);
        p.setPreferredSize(new Dimension(1, 1));
        return p;
    }
    static void line(JPanel p, String key, String value, Color color) {
        var row = panel(new BorderLayout(), null);
        row.add(label(key, 13, DIM, false), BorderLayout.WEST);
        row.add(value(value, 14, color), BorderLayout.EAST);
        push(p, row, 7);
    }
    static void quality(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }
    static String clip(Graphics2D g, String s, int width) {
        var fm = g.getFontMetrics();
        if (fm.stringWidth(s) <= width) return s;
        int n = s.length();
        while (n > 0 && fm.stringWidth(s.substring(0, n)) + 14 > width) n--;
        return s.substring(0,n) + "…";
    }
    private Style() {}
}
