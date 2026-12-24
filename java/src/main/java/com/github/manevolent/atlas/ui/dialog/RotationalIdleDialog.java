package com.github.manevolent.atlas.ui.dialog;

import com.github.manevolent.atlas.logic.subaru.IdleSimulation;
import com.github.manevolent.atlas.logic.subaru.IdleSimulation.Frame;
import com.github.manevolent.atlas.logic.subaru.IdleSimulation.Profile;
import com.github.manevolent.atlas.logic.subaru.RotationalIdle.*;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.util.Errors;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Locale;
import java.util.OptionalInt;

/** Offline firing-event viewer with an optional read-only reference point from the loaded image. */
public final class RotationalIdleDialog extends JDialog {
    private static final Color CYAN = new Color(0x76DECD);
    private static final Color ORANGE = new Color(0xFFB366);
    private final String calibration;
    private final Profile defaults;
    private final JLabel phase = new JLabel("CHECKING");
    private final JLabel reason = new JLabel(" ");
    private final JLabel clock = new JLabel(" ");
    private final JLabel stats = new JLabel(" ");
    private final JToggleButton request = new JToggleButton("Idle switch OFF");
    private final JButton pause = new JButton("Pause");
    private final JButton step = new JButton("Step one event");
    private final JComboBox<String> cadence = new JComboBox<>(new String[]{
            "1 in 13   /   7.7%", "1 in 9   /   11.1%", "1 in 5   /   20.0%"});
    private static final int[] INTERVALS = {13, 9, 5};
    private final JSpinner rpm = spinner(900, 400, 2000, 25);
    private final JSpinner target = spinner(800, 650, 1200, 25);
    private final JSpinner coolant = spinner(85, 0, 125, 1);
    private final EnumMap<Permit, JCheckBox> checks = new EnumMap<>(Permit.class);
    private final Plot plot = new Plot();
    private final Timer timer = new Timer(33, e -> advance());
    private IdleSimulation model;
    private boolean settingProfile;
    private String latchedReason;

    public static void open(Editor editor) {
        var current = editor.getCalibration();
        String id = current != null && StiRom.isSupported(current.getVariant())
                ? current.getVariant().getName() : IdleSimulation.DEMO;
        OptionalInt reference;
        try {
            reference = StiRom.warmIdleReference(current);
        } catch (IOException unavailable) {
            reference = OptionalInt.empty();
        }
        new RotationalIdleDialog(editor, id, reference).setVisible(true);
    }

    private RotationalIdleDialog(Window parent, String id, OptionalInt reference) {
        super(parent, "Atlas-STI   /   Rotational idle simulator", ModalityType.APPLICATION_MODAL);
        calibration = id;
        defaults = reference.isPresent()
                ? new Profile(id, 9, reference.getAsInt() + 50, reference.getAsInt(), 90)
                : Profile.demo(id);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        JPanel body = new JPanel(new BorderLayout(0, 14));
        body.setBorder(BorderFactory.createEmptyBorder(18, 22, 18, 22));
        body.add(header(reference), BorderLayout.NORTH);
        body.add(content(), BorderLayout.CENTER);
        body.add(controls(), BorderLayout.SOUTH);
        setContentPane(body);
        apply(defaults);
        addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent e) { play(true); }
        });
        getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke("ESCAPE"),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        pack();
        // Leave all controls reachable on small laptop screens and with high display scaling.
        Rectangle screen = getGraphicsConfiguration().getBounds();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(getGraphicsConfiguration());
        int maxWidth = screen.width - insets.left - insets.right - 24;
        int maxHeight = screen.height - insets.top - insets.bottom - 24;
        if (getWidth() > maxWidth || getHeight() > maxHeight) {
            var scroll = new JScrollPane(body);
            scroll.getVerticalScrollBar().setUnitIncrement(24);
            setContentPane(scroll);
            setSize(Math.min(getWidth() + 24, maxWidth), Math.min(getHeight() + 24, maxHeight));
        }
        setMinimumSize(getSize());
        setLocationRelativeTo(parent);
    }

    @Override public void dispose() {
        timer.stop();
        super.dispose();
    }

    private static JLabel title(String text, float size) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD, size));
        return label;
    }

    private static JSpinner spinner(int value, int min, int max, int step) {
        var box = new JSpinner(new SpinnerNumberModel(value, min, max, step));
        // Prevent free-text values from differing from the number actually in use.
        ((JSpinner.DefaultEditor) box.getEditor()).getTextField().setEditable(false);
        return box;
    }

    private JPanel header(OptionalInt reference) {
        JPanel head = new JPanel(new BorderLayout(0, 6));
        head.add(title("Rotational idle", 22), BorderLayout.WEST);
        head.add(title("OFFLINE    /    EJ257    /    " + calibration, 13), BorderLayout.EAST);
        JPanel notes = new JPanel(new GridLayout(0, 1, 0, 3));
        notes.add(new JLabel("Simulated fuel skips only. No anti-lag, spark or throttle changes. No ECU connection or ROM edits."));
        notes.add(new JLabel(reference.isPresent()
                ? "Idle targets A & B agree at " + reference.getAsInt() + " rpm (warm >= 80 °C). Engine speed is a test input."
                : "Manual test inputs. No matching idle reference was used."));
        head.add(notes, BorderLayout.SOUTH);
        return head;
    }

    private JPanel content() {
        JPanel center = new JPanel(new BorderLayout(0, 12));
        JPanel banner = new JPanel(new BorderLayout(16, 0));
        banner.setBackground(new Color(0x212730));
        banner.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        phase.setFont(phase.getFont().deriveFont(Font.BOLD, 15f));
        phase.setPreferredSize(new Dimension(112, 23));
        reason.setForeground(Color.WHITE);
        clock.setForeground(new Color(0xCDD5E1));
        clock.setPreferredSize(new Dimension(105, 23));
        banner.add(phase, BorderLayout.WEST);
        banner.add(reason, BorderLayout.CENTER);
        banner.add(clock, BorderLayout.EAST);
        center.add(banner, BorderLayout.NORTH);
        JPanel view = new JPanel(new BorderLayout(0, 7));
        view.add(title("Firing order   1 → 3 → 2 → 4", 14), BorderLayout.NORTH);
        view.add(plot);
        view.add(stats, BorderLayout.SOUTH);
        center.add(view, BorderLayout.CENTER);

        JPanel settings = new JPanel(new BorderLayout(24, 0));
        JPanel fields = new JPanel(new GridLayout(5, 2, 10, 5));
        fields.add(title("Test inputs", 14));
        fields.add(new JLabel(" "));
        fields.add(new JLabel("Skip cadence"));
        fields.add(cadence);
        fields.add(new JLabel("Engine rpm"));
        fields.add(rpm);
        fields.add(new JLabel("Idle target rpm"));
        fields.add(target);
        fields.add(new JLabel("Coolant °C"));
        fields.add(coolant);
        cadence.setToolTipText("Changing cadence resets the trace and switches the simulation off.");
        cadence.addActionListener(e -> { if (!settingProfile) reset(); });
        settings.add(fields, BorderLayout.WEST);
        JPanel gates = new JPanel(new BorderLayout(0, 5));
        gates.add(title("Simulated conditions", 14), BorderLayout.NORTH);
        JPanel flags = new JPanel(new GridLayout(5, 2, 12, 2));
        for (Permit permit : Permit.values()) {
            var signal = new JCheckBox(permit.label, true);
            checks.put(permit, signal);
            flags.add(signal);
        }
        gates.add(flags);
        settings.add(gates, BorderLayout.CENTER);
        center.add(settings, BorderLayout.SOUTH);
        return center;
    }

    private JPanel controls() {
        JPanel all = new JPanel(new GridLayout(0, 1, 0, 6));
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        request.addActionListener(e -> showRequest());
        request.setToolTipText("Wait for READY, then switch on. After a lockout, switch off before rearming.");
        pause.addActionListener(e -> play(!timer.isRunning()));
        step.addActionListener(e -> advance());
        JButton reset = new JButton("Reset");
        reset.addActionListener(e -> apply(defaults));
        row.add(request);
        row.add(pause);
        row.add(step);
        row.add(reset);
        JLabel hint = new JLabel("   10 s limit   •   Clear a check to test shutoff");
        hint.setPreferredSize(new Dimension(300, 24));
        row.add(hint);
        all.add(row);
        JPanel files = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        JButton load = new JButton("Open profile…");
        JButton save = new JButton("Save profile…");
        JButton trace = new JButton("Save trace…");
        JButton done = new JButton("Close");
        load.addActionListener(e -> choose(true, false));
        save.addActionListener(e -> choose(false, false));
        trace.addActionListener(e -> choose(false, true));
        done.addActionListener(e -> dispose());
        files.add(load);
        files.add(save);
        files.add(trace);
        files.add(done);
        files.add(new JLabel("   Profiles always open with the switch off."));
        all.add(files);
        return all;
    }

    private Profile profile() {
        return new Profile(calibration, INTERVALS[cadence.getSelectedIndex()], (int) rpm.getValue(),
                (int) target.getValue(), (int) coolant.getValue());
    }

    private void apply(Profile settings) {
        settingProfile = true;
        try {
            for (int i = 0; i < INTERVALS.length; i++)
                if (INTERVALS[i] == settings.interval()) cadence.setSelectedIndex(i);
            rpm.setValue(settings.rpm());
            target.setValue(settings.targetRpm());
            coolant.setValue(settings.coolantC());
            checks.values().forEach(b -> b.setSelected(true));
        } finally {
            settingProfile = false;
        }
        reset();
    }

    private void reset() {
        request.setSelected(false);
        showRequest();
        model = new IdleSimulation(profile());
        latchedReason = null;
        advance();
    }

    private void showRequest() {
        request.setText(request.isSelected() ? "Idle switch ON" : "Idle switch OFF");
    }

    private void play(boolean enabled) {
        if (enabled) timer.start(); else timer.stop();
        pause.setText(enabled ? "Pause" : "Resume");
        step.setEnabled(!enabled);
    }

    private void advance() {
        int permits = 0;
        for (var item : checks.entrySet()) if (item.getValue().isSelected()) permits |= item.getKey().bit();
        Profile inputs = profile();
        Frame frame = model.advance(inputs, request.isSelected(), permits);
        var d = frame.decision();
        var event = frame.event();
        timer.setDelay((int) Math.round(30000.0 / inputs.rpm()));
        phase.setText(d.phase().name());
        phase.setForeground(d.phase() == Phase.ACTIVE || d.phase() == Phase.READY ? CYAN : ORANGE);
        if (!request.isSelected()) latchedReason = null;
        if (request.isSelected() && d.phase() == Phase.LOCKED && latchedReason == null) {
            latchedReason = d.reason().replace("Required indicator off • ", "Lost • ");
            if (!latchedReason.toLowerCase(Locale.ROOT).contains("switch off"))
                latchedReason += "  /  Switch off to reset";
        }
        reason.setText(latchedReason == null ? d.reason() : latchedReason);
        clock.setText(d.remainingMs() == 0 ? "Switch " + (request.isSelected() ? "on" : "off")
                : String.format(Locale.ROOT, "%.1f s left", d.remainingMs() / 1000.0));
        stats.setText(String.format(Locale.ROOT,
                "Event %,d    /    %.2f s simulated    /    Next candidate #%d    /    CSV saves the latest %,d events",
                Integer.toUnsignedLong(event.serial()) + 1, Integer.toUnsignedLong(event.ms()) / 1000.0,
                d.nextCylinder(), IdleSimulation.TRACE_LIMIT));
        plot.repaint();
    }

    private void choose(boolean load, boolean trace) {
        boolean playing = timer.isRunning();
        play(false);
        try {
            JFileChooser dialog = new JFileChooser();
            String suffix = trace ? ".csv" : ".ri.json";
            dialog.setFileFilter(new FileNameExtensionFilter(trace ? "Simulated events (*.csv)"
                    : "Offline profile (*.ri.json)", trace ? "csv" : "json"));
            if (!load) dialog.setSelectedFile(new java.io.File(calibration + "-idle" + suffix));
            if ((load ? dialog.showOpenDialog(this) : dialog.showSaveDialog(this)) != JFileChooser.APPROVE_OPTION)
                return;
            Path chosen = dialog.getSelectedFile().toPath();
            if (!load && !chosen.toString().toLowerCase(Locale.ROOT).endsWith(suffix))
                chosen = chosen.resolveSibling(chosen.getFileName() + suffix);
            if (load) apply(Profile.load(chosen, calibration));
            else if (trace) model.saveTrace(chosen);
            else profile().save(chosen);
        } catch (FileAlreadyExistsException conflict) {
            Errors.show(this, "File already exists", "Choose a new filename. The existing file was preserved.");
        } catch (IOException ex) {
            Errors.show(this, "Rotational idle simulation", ex.getMessage());
        } finally {
            play(playing);
        }
    }

    private final class Plot extends JPanel {
        private static final int SLOTS = 48;
        private static final int[] ROWS = {1, 3, 2, 4};

        Plot() {
            setPreferredSize(new Dimension(786, 180));
            setBackground(new Color(0x1D222A));
            setToolTipText("Each column is one firing opportunity. The X marks a proposed fuel skip.");
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (model == null) return;
            Graphics2D pen = (Graphics2D) g.create();
            try {
                pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                pen.setFont(getFont().deriveFont(12f));
                var frames = model.frames();
                int left = 65, right = getWidth() - 92;
                int height = (getHeight() - 46) / 4;
                float width = (right - left) / (float) SLOTS;
                for (int row = 0; row < ROWS.length; row++) {
                    int y = 12 + height * row + height / 2;
                    pen.setColor(new Color(0xBAC4D1));
                    pen.drawString("Cyl " + ROWS[row], 14, y + 4);
                    int count = model.skipCount(ROWS[row]);
                    pen.drawString(count + (count == 1 ? " skip" : " skips"), right + 11, y + 4);
                    pen.setColor(new Color(0x384451));
                    pen.drawLine(left, y, right, y);
                    for (int slot = 0; slot < SLOTS; slot++) {
                        int index = frames.size() - SLOTS + slot;
                        if (index < 0 || frames.get(index).event().cylinder() != ROWS[row]) continue;
                        int x = left + Math.round((slot + .5f) * width);
                        if (frames.get(index).decision().skip()) {
                            pen.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                            pen.setColor(ORANGE);
                            pen.drawLine(x - 4, y - 5, x + 4, y + 5);
                            pen.drawLine(x - 4, y + 5, x + 4, y - 5);
                            pen.setStroke(new BasicStroke(1));
                        } else {
                            pen.setColor(CYAN);
                            pen.fillOval(x - 4, y - 4, 8, 8);
                        }
                    }
                }
                pen.setColor(CYAN);
                pen.drawString("●  No override", 14, getHeight() - 13);
                pen.setColor(ORANGE);
                pen.drawString("×  Skip fuel", 135, getHeight() - 13);
                pen.setColor(new Color(0xBAC4D1));
                String legend = "Last 48 events   /   newest at right";
                pen.drawString(legend, getWidth() - 16 - pen.getFontMetrics().stringWidth(legend), getHeight() - 13);
            } finally {
                pen.dispose();
            }
        }
    }
}
