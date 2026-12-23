package com.github.manevolent.atlas.ui.dialog;

import com.fazecast.jSerialComm.SerialPort;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.protocol.obdx.*;
import com.github.manevolent.atlas.ui.Editor;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static javax.swing.SwingUtilities.invokeLater;

public final class VxDialog extends JDialog {
    private enum Action { USB, ID, LIVE, DUMP_ROM }

    private enum Transport {
        DVI("OBDX Pro DVI (Binary)"),
        ELM("ELM327 ASCII (Legacy)");

        final String label;
        Transport(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    private enum Mode {
        SSM2("SSM2 Tuning (22–27 ch)"),
        OBD2("OBD-II Standard (7 ch)");

        final String label;
        Mode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    private record Port(SerialPort device) {
        public String toString() {
            return device.getSystemPortName() + "  " + device.getPortDescription();
        }
    }

    private static final String[] OBD_LABELS = {
            "Engine speed (rpm)", "Coolant (°C)", "Intake air (°C)",
            "Manifold pressure (kPa absolute)", "Mass airflow (g/s)",
            "Throttle position (%)", "Vehicle speed (km/h)"
    };

    private final Editor owner;
    private final JComboBox<Port> ports = new JComboBox<>();
    private final JComboBox<Transport> transport = new JComboBox<>(Transport.values());
    private final JComboBox<Integer> baud = new JComboBox<>(new Integer[]{115200, 38400, 500000, 1000000});
    private final JComboBox<Mode> mode = new JComboBox<>(Mode.values());
    private final JButton refresh = new JButton("Refresh");
    private final JButton demo = new JButton("2015 STI demo");
    private final JButton usb = new JButton("Check USB");
    private final JButton identify = new JButton("Read calibration ID");
    private final JButton monitor = new JButton("Live data");
    private final JButton log = new JButton("Record CSV...");
    private final JButton dumpRom = new JButton("Dump ROM...");
    private final JButton stop = new JButton("Stop");
    private final JLabel adapter = new JLabel("—");
    private final JLabel calibration = new JLabel("—");
    private final JLabel status = new JLabel(" ");
    private final JPanel readings = new JPanel(new GridLayout(0, 4, 14, 5));
    private final Map<String, JLabel> valueLabels = new LinkedHashMap<>();
    private final String projectId;
    private Thread worker;
    private boolean closing;

    public VxDialog(Editor owner) {
        super(owner, "OBDX Pro VX | USB diagnostics, DVI & SSM2 logging", true);
        this.owner = owner;
        projectId = StiRom.isSupported(owner.getVariant()) ? owner.getVariant().getName() : null;
        JPanel body = new JPanel(new BorderLayout(10, 12));
        body.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        setContentPane(body);

        JPanel top = new JPanel(new BorderLayout(8, 8));
        JPanel heading = new JPanel(new BorderLayout());
        heading.add(new JLabel("Read-only CAN 11-bit, 500 kbit/s   /   Engine ECU (7E0 -> 7E8)"));
        heading.add(demo, BorderLayout.EAST);
        top.add(heading, BorderLayout.NORTH);

        JPanel portRow = new JPanel(new BorderLayout(8, 0));
        portRow.add(ports, BorderLayout.CENTER);
        JPanel portRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        portRight.add(new JLabel("Baud"));
        portRight.add(baud);
        portRight.add(refresh);
        portRow.add(portRight, BorderLayout.EAST);
        top.add(portRow, BorderLayout.CENTER);

        JPanel protoRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        protoRow.add(new JLabel("Transport"));
        protoRow.add(transport);
        protoRow.add(Box.createHorizontalStrut(8));
        protoRow.add(new JLabel("Protocol"));
        protoRow.add(mode);
        top.add(protoRow, BorderLayout.SOUTH);
        body.add(top, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(8, 10));
        JPanel identity = new JPanel(new GridLayout(0, 1, 0, 4));
        identity.add(adapter);
        identity.add(calibration);
        center.add(identity, BorderLayout.NORTH);

        readings.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        JScrollPane scroll = new JScrollPane(readings);
        scroll.setBorder(BorderFactory.createTitledBorder("Live engine telemetry"));
        scroll.setPreferredSize(new Dimension(800, 340));
        center.add(scroll, BorderLayout.CENTER);
        body.add(center, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(6, 8));
        JPanel buttons = new JPanel(new GridLayout(1, 0, 6, 0));
        for (JButton button : new JButton[]{usb, identify, monitor, log, dumpRom, stop}) buttons.add(button);
        bottom.add(buttons, BorderLayout.SOUTH);
        bottom.add(status, BorderLayout.NORTH);
        body.add(bottom, BorderLayout.SOUTH);

        ports.addActionListener(e -> {
            if (worker == null) {
                clear();
                state();
            }
        });
        transport.addActionListener(e -> {
            if (worker == null) state();
        });
        mode.addActionListener(e -> {
            if (worker == null) {
                rebuildReadings(null);
            }
        });
        refresh.addActionListener(e -> refreshPorts());
        demo.setToolTipText("Run a synthetic engine-off sample over the selected transport without opening any port");
        demo.addActionListener(e -> showDemo());
        usb.setToolTipText("Query the USB adapter only (and DLC voltage in DVI mode). No ECU required.");
        usb.addActionListener(e -> start(Action.USB, null));
        identify.addActionListener(e -> start(Action.ID, null));
        monitor.addActionListener(e -> start(Action.LIVE, null));
        log.addActionListener(e -> chooseLog());
        dumpRom.setToolTipText("Read-only 1 MiB SH7058 CAN ROM dump via native OBDX Pro DVI (requires bench/CAN read kernel on stock ECUs)");
        dumpRom.addActionListener(e -> chooseRomDump());
        stop.addActionListener(e -> stop());
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            public void windowClosing(WindowEvent e) {
                if (worker == null) dispose();
                else {
                    closing = true;
                    stop();
                }
            }
        });

        rebuildReadings(null);
        refreshPorts();
        pack();
        setMinimumSize(new Dimension(820, 540));
        setLocationRelativeTo(owner);
    }

    private Mode selectedMode() {
        Mode m = (Mode) mode.getSelectedItem();
        return m == null ? Mode.SSM2 : m;
    }

    private Transport selectedTransport() {
        Transport t = (Transport) transport.getSelectedItem();
        return t == null ? Transport.DVI : t;
    }

    private void rebuildReadings(List<Ssm2Channel> ssmChannels) {
        readings.removeAll();
        valueLabels.clear();
        if (selectedMode() == Mode.OBD2) {
            readings.setLayout(new GridLayout(0, 2, 16, 6));
            for (String label : OBD_LABELS) {
                readings.add(new JLabel(label));
                JLabel v = makeValueLabel();
                valueLabels.put(label, v);
                readings.add(v);
            }
        } else {
            List<Ssm2Channel> list = ssmChannels != null ? ssmChannels
                    : Ssm2Channel.forCalibration(projectId != null ? projectId : "AE5R200V");
            readings.setLayout(new GridLayout(0, 4, 14, 5));
            for (Ssm2Channel ch : list) {
                String title = ch.unit().isEmpty() ? ch.label() : ch.label() + " (" + ch.unit() + ")";
                readings.add(new JLabel(title));
                JLabel v = makeValueLabel();
                valueLabels.put(ch.csvHeader(), v);
                readings.add(v);
            }
        }
        readings.revalidate();
        readings.repaint();
    }

    private static JLabel makeValueLabel() {
        JLabel v = new JLabel("—", SwingConstants.RIGHT);
        v.setFont(v.getFont().deriveFont(Font.BOLD, 14f));
        return v;
    }

    private void clear() {
        adapter.setText("Adapter     —");
        calibration.setText("Calibration     —");
        for (JLabel value : valueLabels.values()) value.setText("—");
        status.setText("Select the VX port for Check USB, or run the demo with no hardware.");
        status.setToolTipText(null);
    }

    private void refreshPorts() {
        ports.removeAllItems();
        for (SerialPort port : SerialPort.getCommPorts()) ports.addItem(new Port(port));
        ports.setSelectedIndex(-1);
        clear();
        if (ports.getItemCount() == 0) status.setText("No COM ports. Connect the VX over USB and refresh.");
        state();
    }

    private void state() {
        boolean idle = worker == null;
        boolean portSelected = ports.getSelectedIndex() >= 0;
        ports.setEnabled(idle);
        transport.setEnabled(idle);
        baud.setEnabled(idle);
        mode.setEnabled(idle);
        refresh.setEnabled(idle);
        demo.setEnabled(idle);
        for (JButton button : new JButton[]{usb, identify, monitor, log}) {
            button.setEnabled(idle && portSelected);
        }
        dumpRom.setEnabled(idle && portSelected && selectedTransport() == Transport.DVI);
        stop.setEnabled(!idle);
    }

    private void chooseLog() {
        JFileChooser chooser = new JFileChooser();
        String prefix = selectedMode() == Mode.SSM2 ? "'STI-SSM2-'yyyyMMdd-HHmmss'.csv'" : "'STI-'yyyyMMdd-HHmmss'.csv'";
        String name = LocalDateTime.now().format(DateTimeFormatter.ofPattern(prefix));
        chooser.setSelectedFile(new java.io.File(name));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path path = chooser.getSelectedFile().toPath();
        if (Files.exists(path)) {
            status.setText("That file already exists. Choose a new CSV filename.");
            return;
        }
        start(Action.LIVE, path);
    }

    private void chooseRomDump() {
        int confirm = JOptionPane.showConfirmDialog(
                this,
                "Read-only SH7058 CAN ROM dump (1,048,576 bytes, 0x000000..0x0FFFFF).\n\n"
                        + "• Strictly read-only: sends only SSM2 A0 block reads on 7E0 -> 7E8.\n"
                        + "• Never writes, erases, or flashes the ECU.\n"
                        + "• Key ON, Engine OFF (maintain stable >= 12.2 V battery supply).\n"
                        + "• Note: Stock SH7058 firmware blocks unprivileged flash reads unless a\n"
                        + "  bench/CAN read kernel is active on 7E0 -> 7E8.\n\n"
                        + "Continue and choose destination .bin file?",
                "Read-Only SH7058 ROM Dump",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.INFORMATION_MESSAGE
        );
        if (confirm != JOptionPane.OK_OPTION) return;

        JFileChooser chooser = new JFileChooser();
        String name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("'STI-ROM-'yyyyMMdd-HHmmss'.bin'"));
        chooser.setSelectedFile(new java.io.File(name));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path path = chooser.getSelectedFile().toPath();
        if (Files.exists(path)) {
            status.setText("That ROM file already exists. Choose a new .bin filename.");
            return;
        }
        start(Action.DUMP_ROM, path);
    }

    private void stop() {
        if (worker == null) return;
        status.setText("Stopping...");
        stop.setEnabled(false);
        worker.interrupt();
    }

    private void showDemo() {
        if (worker != null) return;
        ports.setSelectedIndex(-1);
        clear();
        String demoId = projectId != null && Ssm2Channel.hasExtendedRam(projectId) ? projectId : "AE5R200V";
        boolean useDvi = selectedTransport() == Transport.DVI;
        try {
            if (useDvi) {
                try (var dvi = new ObdxDviTransport(new MockObdxDviStream(demoId));
                     var link = new ObdxDviLink(dvi)) {
                    runDemoWithLink(link, dvi.connectDviOnly(), dvi.readDlcVoltage());
                }
            } else {
                var link = new StiDemo(demoId);
                runDemoWithLink(link, "OBDX Pro VX simulation [ELM327]", Double.NaN);
            }
            status.setText("Simulated data only. No serial port opened.");
        } catch (IOException error) {
            status.setText("Demo failed. " + error.getMessage());
        }
    }

    private void runDemoWithLink(VxDiagnostics.Link link, String adapterLabel, double dlcVolts) throws IOException {
        var diag = new VxDiagnostics(link);
        diag.initialize();
        String cid = diag.calibrationId();
        String voltSuffix = Double.isFinite(dlcVolts)
                ? String.format(Locale.ROOT, "   •   DLC %.2f V", dlcVolts) : "";
        if (selectedMode() == Mode.OBD2) {
            adapter.setText("SIMULATION     " + adapterLabel + voltSuffix + "   •   OBD-II engine off");
            calibration.setText(describe(cid));
            rebuildReadings(null);
            displayObd(diag.sample());
        } else {
            var ssm = new Ssm2Logger(link, cid);
            ssm.configureLongMessages();
            adapter.setText("SIMULATION     " + adapterLabel + voltSuffix
                    + "   •   SSM2-over-CAN (" + ssm.getChannels().size() + " ch, engine off)");
            calibration.setText(describe(cid));
            rebuildReadings(ssm.getChannels());
            displaySsm(ssm.sample());
        }
    }

    private void start(Action action, Path path) {
        Port port = (Port) ports.getSelectedItem();
        if (worker != null || port == null) return;
        int rate = (Integer) baud.getSelectedItem();
        Mode activeMode = selectedMode();
        Transport activeTransport = selectedTransport();
        clear();
        status.setText("Connecting to " + port.device.getSystemPortName()
                + " (" + activeTransport + ")...");
        worker = new Thread(() -> {
            String message = "Disconnected.";
            try {
                if (activeTransport == Transport.DVI) {
                    message = runDviSession(port.device, rate, action, activeMode, path);
                } else {
                    message = runElmSession(port.device, rate, action, activeMode, path);
                }
            } catch (InterruptedException | java.io.InterruptedIOException e) {
                message = "Stopped.";
            } catch (Exception e) {
                message = "Stopped. " + e.getMessage();
            } finally {
                String result = message;
                invokeLater(() -> {
                    worker = null;
                    state();
                    status.setText(result);
                    status.setToolTipText(result);
                    if (closing) dispose();
                });
            }
        }, "VX USB diagnostics");
        state();
        worker.start();
    }

    private String runElmSession(SerialPort device, int rate, Action action, Mode activeMode, Path path)
            throws IOException, InterruptedException {
        try (var link = new VxSerialLink(device, rate)) {
            var reader = new VxDiagnostics(link);
            if (action == Action.USB) {
                String identity = reader.adapterIdentity();
                invokeLater(() -> adapter.setText("Adapter     " + identity));
                return "USB adapter replied (ELM327 ASCII). No vehicle request sent.";
            }
            String identity = reader.initialize();
            invokeLater(() -> adapter.setText("Adapter     " + identity));
            String id = reader.calibrationId();
            invokeLater(() -> calibration.setText(describe(id)));
            if (action == Action.LIVE) {
                if (activeMode == Mode.SSM2) {
                    streamSsm(link, id, path, 25);
                } else {
                    streamObd(reader, path);
                }
                return "Stopped.";
            }
            return id.isEmpty() ? "No calibration ID returned. Try Live data." : "ID read. Port closed.";
        }
    }

    private String runDviSession(SerialPort device, int rate, Action action, Mode activeMode, Path path)
            throws IOException, InterruptedException {
        try (var dvi = new ObdxDviTransport(device, rate);
             var link = new ObdxDviLink(dvi)) {
            String identity = dvi.connectDviOnly();
            double volts = dvi.readDlcVoltage();
            String adapterLine = formatAdapterLine(identity, volts);
            invokeLater(() -> adapter.setText(adapterLine));
            if (action == Action.USB) {
                return "USB adapter replied in native binary DVI mode. No vehicle request sent.";
            }

            dvi.initializeHscanIsoTp();
            if (action == Action.DUMP_ROM) {
                return dumpSh7058Rom(dvi, path);
            }

            var reader = new VxDiagnostics(link);
            reader.initialize();
            String id = reader.calibrationId();
            invokeLater(() -> calibration.setText(describe(id)));
            if (action == Action.LIVE) {
                if (activeMode == Mode.SSM2) {
                    streamSsm(link, id, path, 5);
                } else {
                    streamObd(reader, path);
                }
                return "Stopped.";
            }
            return id.isEmpty() ? "No calibration ID returned. Try Live data." : "ID read over native DVI. Port closed.";
        }
    }

    private String dumpSh7058Rom(ObdxDviTransport dvi, Path path) throws IOException {
        var romReader = new Sh7058RomReader(dvi);
        invokeLater(() -> status.setText("Probing SH7058 CAN ROM read at 0x000000..."));
        Sh7058RomReader.DumpResult result = romReader.dumpToFile(path, (bytesRead, totalBytes) -> {
            if (bytesRead == totalBytes || (bytesRead & 0x3FFF) == 0) {
                int kib = bytesRead / 1024;
                int totalKib = totalBytes / 1024;
                int pct = (int) ((bytesRead * 100L) / totalBytes);
                invokeLater(() -> status.setText(String.format(Locale.ROOT,
                        "Dumping SH7058 ROM... %d / %d KiB (%d%%)", kib, totalKib, pct)));
            }
        });
        String summary = String.format(Locale.ROOT,
                "Saved %s (%d bytes in %.1f s)\nCalibration ID: %s\nSH7058 Checksums: %s (%d active, %d invalid)\nSHA-256: %s",
                result.outputPath().getFileName(),
                result.bytesRead(),
                result.elapsedMs() / 1000.0,
                result.calibrationId().isEmpty() ? "(unrecognized)" : result.calibrationId() + " — " + StiRom.describe(result.calibrationId()),
                result.checksumValid() ? "VALID" : "UNVERIFIED / INVALID",
                result.activeChecksumBlocks(),
                result.invalidChecksumBlocks(),
                result.sha256());
        invokeLater(() -> {
            if (!result.calibrationId().isEmpty()) {
                calibration.setText(describe(result.calibrationId()));
            }
            int open = JOptionPane.showConfirmDialog(
                    this,
                    summary + "\n\nOpen this dumped ROM offline in Atlas-STI?",
                    "SH7058 ROM Dump Complete",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.INFORMATION_MESSAGE
            );
            if (open == JOptionPane.YES_OPTION) {
                owner.openStiRom(result.outputPath());
            }
        });
        return "ROM dump saved to " + result.outputPath().getFileName() + " (" + result.calibrationId() + ").";
    }

    private static String formatAdapterLine(String identity, double volts) {
        if (Double.isFinite(volts)) {
            return String.format(Locale.ROOT, "Adapter     %s   •   DLC %.2f V", identity, volts);
        }
        return "Adapter     " + identity;
    }

    private String describe(String id) {
        if (id.isEmpty()) return "Calibration     Unavailable";
        String match = projectId == null ? "" : id.equals(projectId)
                ? " / Same ID as project" : " / Different from " + projectId;
        String ram = Ssm2Channel.hasExtendedRam(id) ? " / SSM2 + Extended RAM" : " / SSM2 Standard";
        return "Calibration     " + id + " / " + StiRom.describe(id) + ram + match;
    }

    private void displayObd(VxDiagnostics.Sample s) {
        double[] sample = {s.rpm(), s.coolantC(), s.intakeC(), s.mapKpa(), s.mafGps(), s.throttlePct(), s.speedKph()};
        for (int i = 0; i < OBD_LABELS.length; i++) {
            JLabel lbl = valueLabels.get(OBD_LABELS[i]);
            if (lbl != null) {
                lbl.setText(Double.isFinite(sample[i]) ? String.format(Locale.ROOT, "%.2f", sample[i]) : "—");
            }
        }
    }

    private void displaySsm(Ssm2Logger.Sample s) {
        for (Ssm2Channel ch : s.channels()) {
            JLabel lbl = valueLabels.get(ch.csvHeader());
            if (lbl != null) {
                double v = s.get(ch.csvHeader());
                lbl.setText(Double.isFinite(v) ? String.format(Locale.ROOT, "%.2f", v) : "—");
            }
        }
    }

    private void streamObd(VxDiagnostics reader, Path path) throws IOException, InterruptedException {
        invokeLater(() -> rebuildReadings(null));
        int count = 0;
        try (VxLog csv = path == null ? null : new VxLog(path)) {
            while (!Thread.currentThread().isInterrupted()) {
                Instant time = Instant.now();
                VxDiagnostics.Sample s = reader.sample();
                if (csv != null) csv.append(time, s);
                int row = ++count;
                invokeLater(() -> {
                    displayObd(s);
                    status.setText((path == null ? "Live OBD-II" : "Recording " + path.getFileName())
                            + "   /   " + row + (row == 1 ? " sample" : " samples"));
                });
                Thread.sleep(100);
            }
            throw new InterruptedException();
        }
    }

    private void streamSsm(VxDiagnostics.Link link, String calibrationId, Path path, long pollDelayMs)
            throws IOException, InterruptedException {
        var ssm = new Ssm2Logger(link, calibrationId);
        ssm.configureLongMessages();
        invokeLater(() -> rebuildReadings(ssm.getChannels()));
        int count = 0;
        long startNs = System.nanoTime();
        try (Ssm2Log csv = path == null ? null : new Ssm2Log(path)) {
            while (!Thread.currentThread().isInterrupted()) {
                Instant time = Instant.now();
                Ssm2Logger.Sample s = ssm.sample();
                if (csv != null) csv.append(time, s);
                int row = ++count;
                double elapsedSec = Math.max(0.001, (System.nanoTime() - startNs) / 1_000_000_000.0);
                double hz = row / elapsedSec;
                invokeLater(() -> {
                    displaySsm(s);
                    status.setText(String.format(Locale.ROOT, "%s   /   %d %s (%.1f Hz, %d ch)",
                            path == null ? "Live SSM2" : "Recording " + path.getFileName(),
                            row, row == 1 ? "sample" : "samples", hz, ssm.getChannels().size()));
                });
                Thread.sleep(pollDelayMs);
            }
            throw new InterruptedException();
        }
    }
}
