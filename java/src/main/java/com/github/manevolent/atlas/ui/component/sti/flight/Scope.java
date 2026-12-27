package com.github.manevolent.atlas.ui.component.sti.flight;

import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.*;
import java.util.List;
import java.util.function.*;
import static com.github.manevolent.atlas.ui.component.sti.flight.Style.*;

/** All lanes share time and the same cursor. Gaps never become connecting slopes. */
final class Scope extends JPanel {
    record Curve(String name, Color color, double[] y) {
        static Curve of(String label, Color color, int count, IntToDoubleFunction y) {
            var a = new double[count];
            Arrays.setAll(a, y);
            return new Curve(label, color, a);
        }
    }
    record Lane(String title, String unit, int decimals, boolean zero, List<Curve> curves) {
        Lane(String name, String unit, int digits, boolean zero, Curve... curves) {
            this(name, unit, digits, zero, List.of(curves));
        }
    }
    record Pin(long ms, String label, Color color) {}
    private static final int LEFT = 176, RIGHT = 22, TOP = 36, BOTTOM = 32;
    private final Canvas plot = new Canvas();
    private final JLabel clock = value("00:00.000", 16, FG);
    private final JLabel span = value("", 13, DIM);
    private final JButton play = button("Play", this::toggle);
    private final javax.swing.Timer timer = new javax.swing.Timer(20, e -> pulse());
    private List<Lane> lanes = List.of();
    private List<Pin> pins = List.of();
    private long[] times = {0};
    private long lo, hi = 1, gap, lastPulse;
    private Long origin;
    private int current;
    private double speed = 1, playTime;
    private LongConsumer listener = t -> {};
    private double[][] ranges;

    Scope() {
        super(new BorderLayout());
        setBackground(CARD);
        setBorder(new LineBorder(BORDER));
        play.setPreferredSize(new Dimension(68, 34));
        play.setBackground(ACTIVE);
        play.setForeground(CYAN);
        var speedBox = combo(new String[]{"0.25×", "0.5×", "1×", "2×", "5×"}, s -> speed = Double.parseDouble(s.substring(0,s.length()-1)));
        speedBox.setSelectedIndex(2);
        var controls = panel(new BorderLayout(), CARD);
        controls.setBorder(new EmptyBorder(8, 4, 8, 4));
        var back = button("‹", () -> step(-1));
        var forward = button("›", () -> step(1));
        back.setToolTipText("Previous sample  [Left]");
        forward.setToolTipText("Next sample  [Right]");
        controls.add(row(back, play, forward, speedBox, Box.createHorizontalStrut(4), clock), BorderLayout.WEST);
        controls.add(row(span, button("−", () -> zoom(1.7, cursor())), button("+", () -> zoom(0.55, cursor())),
                button("Fit", this::fit)), BorderLayout.EAST);
        add(plot);
        add(controls, BorderLayout.SOUTH);
        plot.setFocusable(true);
        plot.setToolTipText("Click or drag to scrub. Scroll to zoom. Left / right step one sample. Space plays or pauses.");
        bind("LEFT", () -> step(-1)); bind("RIGHT", () -> step(1)); bind("SPACE", this::toggle);
        bind("HOME", () -> seek(times[0])); bind("END", () -> seek(times[times.length-1]));
    }
    private void bind(String key, Runnable r) {
        plot.getInputMap().put(KeyStroke.getKeyStroke(key), key);
        plot.getActionMap().put(key, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { r.run(); }
        });
    }
    void onSeek(LongConsumer l) { listener = l; }
    long cursor() { return times[current]; }
    int index() { return current; }
    long from() { return lo; }
    long to() { return hi; }
    void show(long[] t, List<Lane> tracks, List<Pin> markers, long at, long maxGap, Long relativeTo) {
        pause();
        times = t; lanes = tracks; pins = markers; gap = maxGap; origin = relativeTo;
        current = nearest(at);
        fit(); update();
    }
    void tracks(List<Lane> data) { lanes = data; rescale(); }
    private int nearest(long ms) {
        int i = Arrays.binarySearch(times, ms);
        if (i >= 0) return i;
        i = -i-1;
        if (i == 0 || i == times.length) return Math.min(i, times.length-1);
        return ms - times[i - 1] <= times[i] - ms ? i-1 : i;
    }
    void seek(long ms) { pause(); move(nearest(ms)); }
    private void step(int dir) { pause(); move(Math.clamp((long)current + dir, 0, times.length-1)); }
    private void move(int i) {
        current = i;
        if (cursor() < lo || cursor() > hi) window(cursor(), hi-lo);
        update();
    }
    private void update() {
        clock.setText(formatTime(cursor()));
        listener.accept(cursor());
        plot.repaint();
    }
    private String formatTime(long t) { return origin == null ? time(t) : delta(t-origin); }
    private void toggle() {
        if (timer.isRunning()) { pause(); return; }
        if (current == times.length - 1) move(0);
        playTime = cursor();
        lastPulse = System.nanoTime();
        play.setText("Pause");
        timer.start();
    }
    private void pulse() {
        long now = System.nanoTime();
        playTime += (now - lastPulse) * 1e-6 * speed;
        lastPulse = now;
        int i = nearest((long)playTime);
        if (i != current) move(i);
        if (current == times.length - 1) pause();
    }
    void pause() { timer.stop(); play.setText("Play"); }
    @Override public void removeNotify() { pause(); super.removeNotify(); }
    void fit() { lo = times[0]; hi = Math.max(lo+1, times[times.length-1]); rescale(); }
    void window(long center, long size) {
        long full = Math.max(1, times[times.length - 1] - times[0]);
        size = Math.min(full, Math.max(size, 100));
        lo = Math.max(times[0], Math.min(center - size/2, times[0] + full - size));
        hi = lo + size;
        rescale();
    }
    private void zoom(double factor, long center) {
        window(center, Math.round((hi-lo) * factor));
        if (cursor() < lo || cursor() > hi) seek(center);
    }
    private void rescale() {
        span.setText(fmt("%.2f s", (hi-lo)/1000.0));
        ranges = new double[lanes.size()][2];
        for (int k = 0; k < lanes.size(); k++) {
            var lane = lanes.get(k);
            double low = lane.zero ? 0 : Double.POSITIVE_INFINITY;
            double high = lane.zero ? 0 : Double.NEGATIVE_INFINITY;
            int start = nearest(lo), stop = nearest(hi);
            for (Curve s : lane.curves) for (int i = start; i <= stop; i++) {
                if (Double.isFinite(s.y[i])) { low = Math.min(low, s.y[i]); high = Math.max(high, s.y[i]); }
            }
            if (!Double.isFinite(low)) { low = 0; high = 1; }
            if (high-low < 1e-8) {
                double pad = Math.max(Math.pow(10, -lane.decimals), Math.abs(low) * .05);
                low -= pad; high += pad;
            }
            ranges[k][0] = low; ranges[k][1] = high;
        }
        // Keep cylinder noise and an attenuated response visually comparable.
        if (lanes.size() == 4 && lanes.stream().allMatch(l -> l.unit.equals("bp"))) {
            double low = Arrays.stream(ranges).mapToDouble(r -> r[0]).min().orElse(-1);
            double high = Arrays.stream(ranges).mapToDouble(r -> r[1]).max().orElse(1);
            for (var r : ranges) { r[0] = low; r[1] = high; }
        }
        plot.repaint();
    }

    private final class Canvas extends JComponent {
        Canvas() {
            setPreferredSize(new Dimension(760, 490));
            var mouse = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { requestFocusInWindow(); scrub(e); }
                @Override public void mouseDragged(MouseEvent e) { scrub(e); }
                private void scrub(MouseEvent e) { if (e.getX() >= LEFT - 4) seek(atX(e.getX())); }
                @Override public void mouseWheelMoved(MouseWheelEvent e) {
                    zoom(e.getWheelRotation() > 0 ? 1.5 : .66, atX(e.getX()));
                }
            };
            addMouseListener(mouse); addMouseMotionListener(mouse); addMouseWheelListener(mouse);
            setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        }
        int width() { return Math.max(1, getWidth() - RIGHT - LEFT); }
        int x(long t) { return LEFT + (int)Math.round((t-lo) * (double)width() / (hi-lo)); }
        long atX(int x) { return lo + Math.round(Math.clamp((x-LEFT)/(double)width(), 0, 1)*(hi-lo)); }
        int y(int lane, double val, int top, int bottom) {
            var r = ranges[lane];
            return bottom - (int)Math.round((bottom-top)*(val-r[0])/(r[1]-r[0]));
        }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D)graphics.create();
            quality(g);
            int w = getWidth(), h = getHeight(), end = h - BOTTOM;
            g.setColor(INSET); g.fillRect(0,0,w,h);
            if (lanes.isEmpty()) { g.dispose(); return; }
            g.setColor(CARD); g.fillRect(0,0,LEFT-10,end);
            int grid = Math.clamp(width()/116, 2, 10);
            for (int i = 0; i <= grid; i++) {
                long at = lo + (hi-lo)*i/grid;
                int x = x(at);
                g.setColor(BORDER); g.drawLine(x, TOP-4, x, end);
                g.setFont(mono(12)); g.setColor(DIM);
                String label = formatTime(at);
                int n = g.getFontMetrics().stringWidth(label);
                g.drawString(label, Math.min(w-n-6, x-n/2), end+20);
            }
            double laneH = (end-TOP)/(double)lanes.size();
            int start = Math.max(0, nearest(lo)-1), stop = Math.min(times.length-1, nearest(hi)+1);
            for (int k = 0; k < lanes.size(); k++) {
                int a = TOP + (int)Math.round(k*laneH), b = TOP + (int)Math.round((k+1)*laneH);
                int top = a+10, bot = b-10;
                Lane lane = lanes.get(k);
                g.setColor(BORDER); g.drawLine(0,b,w,b);
                g.setColor(HAIR); g.drawLine(LEFT,(top+bot)/2,w-RIGHT,(top+bot)/2);
                if (ranges[k][0] < 0 && ranges[k][1] > 0) {
                    g.setColor(new Color(0x455565));
                    int y = y(k,0,top,bot); g.drawLine(LEFT,y,w-RIGHT,y);
                }
                int rows = lane.curves.size();
                boolean simple = rows == 1;
                int rowH = Math.max(12, Math.min(19,(b-a-21)/Math.max(1,rows)));
                int cy = (a+b)/2;
                g.setColor(DIM); g.setFont(font(12,true));
                String title = lane.title + (lane.unit.isEmpty() ? "" : "   " + lane.unit);
                g.drawString(clip(g,title,144), 14, simple ? cy-5 : cy-(rowH*rows)/2-1);
                for (int s = 0; s < rows; s++) {
                    Curve curve = lane.curves.get(s);
                    double reading = curve.y[current];
                    String val = Double.isFinite(reading) ? fmt("%,."+lane.decimals+"f",reading) : "—";
                    g.setColor(curve.color);
                    if (simple) {
                        g.setFont(mono(laneH > 80 ? 24 : 19));
                        g.drawString(val,14,cy+18);
                    } else {
                        int baseline = cy-rowH*rows/2+rowH*(s+1);
                        g.setFont(font(rowH < 15 ? 11 : 12,false)); g.drawString(curve.name,14,baseline);
                        g.setFont(mono(rowH < 15 ? 12 : 14));
                        g.drawString(val,LEFT-24-g.getFontMetrics().stringWidth(val),baseline);
                    }
                    var chart = (Graphics2D)g.create();
                    chart.clipRect(LEFT-4,a,width()+8,b-a);
                    var path = new Path2D.Float();
                    boolean open = false;
                    for (int i = start; i <= stop; i++) {
                        if (!Double.isFinite(curve.y[i])) { open = false; continue; }
                        int xx = x(times[i]), yy = y(k,curve.y[i],top,bot);
                        if (open && times[i] - times[i-1] <= gap) {
                            if (lane.unit.equals("count") || lane.unit.isEmpty())
                                path.lineTo(xx,y(k,curve.y[i-1],top,bot));
                            path.lineTo(xx,yy);
                        }
                        else { path.moveTo(xx,yy); path.lineTo(xx+.2,yy); }
                        open = true;
                    }
                    chart.setStroke(new BasicStroke(simple ? 1.85f : 1.65f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
                    chart.draw(path);
                    if (Double.isFinite(reading)) {
                        int x = x(cursor()), y = y(k,reading,top,bot);
                        chart.setColor(INSET); chart.fillOval(x-5,y-5,10,10);
                        chart.setColor(curve.color); chart.fillOval(x-3,y-3,6,6);
                    }
                    chart.dispose();
                }
                g.setFont(mono(10)); g.setColor(SUB);
                String max = fmt("%."+lane.decimals+"f",ranges[k][1]), min = fmt("%."+lane.decimals+"f",ranges[k][0]);
                g.drawString(max,LEFT+5,a+12); g.drawString(min,LEFT+5,b-4);
            }
            int cursorX = x(cursor());
            g.setFont(mono(12));
            String cursorText = formatTime(cursor());
            int cw = g.getFontMetrics().stringWidth(cursorText)+16;
            int cx = Math.clamp(cursorX - cw/2, LEFT-8, Math.max(LEFT-8,w-cw-4));
            int last = 0;
            for (Pin p : pins) if (p.ms >= lo && p.ms <= hi) {
                int px = x(p.ms);
                g.setStroke(new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{4,5},0));
                g.setColor(new Color(p.color.getRed(),p.color.getGreen(),p.color.getBlue(),125)); g.drawLine(px,TOP-4,px,end);
                g.setColor(p.color); g.fillPolygon(new int[]{px-4,px+4,px},new int[]{TOP-7,TOP-7,TOP-1},3);
                int len = g.getFontMetrics().stringWidth(p.label);
                if (px-len/2 > last && px+len/2 < w-4 && (px+len/2 < cx-5 || px-len/2 > cx+cw+5)) {
                    g.drawString(p.label,px-len/2,21); last = px+len/2+16;
                }
            }
            g.setStroke(new BasicStroke(1.1f));
            g.setColor(new Color(235,246,255,160)); g.drawLine(cursorX,27,cursorX,end);
            g.setColor(FG); g.fillRoundRect(cx,5,cw,22,6,6);
            g.setColor(BG); g.drawString(cursorText,cx+8,20);
            g.setColor(SUB); g.setFont(font(10,true)); g.drawString("AT CURSOR",14,21);
            g.dispose();
        }
    }
}
