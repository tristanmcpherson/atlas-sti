package com.github.manevolent.atlas.ui.dialog;

import com.fazecast.jSerialComm.SerialPort;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.logic.subaru.flight.CylinderRecorder;
import com.github.manevolent.atlas.logic.subaru.flight.Flight;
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
import java.util.concurrent.atomic.AtomicReference;

import static javax.swing.SwingUtilities.invokeLater;

public final class VxDialog extends JDialog {
    private enum Action { USB, ID, LIVE, DUMP_ROM }

    private enum Transport {
        DVI("OBDX Pro DVI (Binary, Experimental)"),
        ELM("ELM327 ASCII (Legacy)");

        final String label;
        Transport(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    private enum Mode {
        SSM2("SSM2 Tuning (22–27 ch)"),
        CYLINDERS("2015 Cylinder watch"),
        OBD2("OBD-II Standard (7 ch)"),
        INPUTS("2015 STI / TGV input check"),
        PRESSURES("2015 STI / Engine-off pressures");

        final String label;
        Mode(String label) { this.label = label; }
        boolean isInputCheck() { return this == INPUTS || this == PRESSURES; }
        boolean isDedicatedMonitor() { return isInputCheck() || this == CYLINDERS; }
        @Override public String toString() { return label; }
    }

    private record Port(SerialPort device) {
        public String toString() {
            return device.getSystemPortName() + "  " + device.getPortDescription();
        }
    }

    private record PendingUiUpdate(
            VxDiagnostics.Sample obdSample,
            Ssm2Logger.Sample ssmSample,
            Mode activeMode,
            String statusText
    ) {}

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
    private final JCheckBox compareS3 = new JCheckBox("Compare with the saved S3 sensor scales");
    private Ssm2Logger.Sample lastInputs;
    private final JLabel status = new JLabel(" ");
    private final JPanel readings = new JPanel(new GridLayout(0, 4, 14, 5));
    private final JScrollPane scroll = new JScrollPane(readings);
    private final Map<String, JLabel> valueLabels = new LinkedHashMap<>();
    private final AtomicReference<PendingUiUpdate> latestTelemetry = new AtomicReference<>();
    private final Timer uiRefreshTimer;
    private Thread worker;
    private boolean closing;
    private String clipSummary = "";

    public VxDialog(Editor owner) {
        super(owner, "OBDX Pro VX | USB diagnostics, DVI & SSM2 logging", true);
        this.owner = owner;

        // Bounded 50 ms UI coalescing timer prevents unbounded EDT queue growth during high-rate logging.
        uiRefreshTimer = new Timer(50, e -> {
            PendingUiUpdate pending = latestTelemetry.getAndSet(null);
            if (pending == null || worker == null) return;
            if (pending.obdSample() != null) displayObd(pending.obdSample());
            if (pending.ssmSample() != null) displaySsm(pending.ssmSample(), pending.activeMode());
            if (pending.statusText() != null) status.setText(pending.statusText());
        });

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
        scroll.setPreferredSize(new Dimension(800, 340));
        center.add(scroll, BorderLayout.CENTER);
        body.add(center, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(6, 8));
        JPanel buttons = new JPanel(new GridLayout(1, 0, 6, 0));
        for (JButton button : new JButton[]{usb, identify, monitor, log, dumpRom, stop}) buttons.add(button);
        bottom.add(buttons, BorderLayout.SOUTH);
        bottom.add(status, BorderLayout.NORTH);
        body.add(bottom, BorderLayout.SOUTH);

        ports.addActionListener(e -> onConnectionSettingChanged());
        transport.addActionListener(e -> onConnectionSettingChanged());
        baud.addActionListener(e -> onConnectionSettingChanged());
        mode.addActionListener(e -> {
            if (worker == null) {
                compareS3.setSelected(false);
                clear();
                rebuildReadings(null);
                state();
            }
        });
        compareS3.addActionListener(e -> updateComparison());
        refresh.addActionListener(e -> refreshPorts());
        demo.setToolTipText("Run a synthetic 2015 STI (AE5R200V) engine-off sample without opening any port");
        demo.addActionListener(e -> showDemo());
        usb.setToolTipText("Query the USB adapter only (and DLC voltage in DVI mode). No ECU required.");
        usb.addActionListener(e -> start(Action.USB, null));
        identify.addActionListener(e -> start(Action.ID, null));
        monitor.addActionListener(e -> start(Action.LIVE, null));
        log.addActionListener(e -> chooseLog());
        dumpRom.setToolTipText("Experimental read-only 1 MiB SH7058 CAN ROM dump via native OBDX Pro DVI");
        dumpRom.addActionListener(e -> chooseRomDump());
        stop.addActionListener(e -> stop());
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            public void windowClosing(WindowEvent e) {
                if (worker == null) {
                    uiRefreshTimer.stop();
                    dispose();
                } else {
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

    private String currentProjectId() {
        return StiRom.isSupported(owner.getVariant()) ? owner.getVariant().getName() : null;
    }

    private void onConnectionSettingChanged() {
        if (worker == null) {
            clear();
            state();
        }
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
        lastInputs = null;
        String title = switch (selectedMode()) {
            case CYLINDERS -> "Roughness counts can reset or stop at 255. They do not measure power.";
            case INPUTS, PRESSURES -> selectedMode().label;
            default -> "Engine telemetry";
        };
        scroll.setBorder(BorderFactory.createTitledBorder(title));
        if (selectedMode() == Mode.INPUTS) {
            readings.setLayout(new GridLayout(0, 1, 0, 6));
            readings.add(new JLabel("Read-only Subaru Select Monitor data. ECU functions and fault codes are unchanged."));
            for (Ssm2Channel ch : StiInputCheck.CHANNELS) {
                addInputRow(ch.csvHeader(), ch.label() + "   •   " + ch.id() + "   /   Reported voltage (V)");
            }
            readings.add(compareS3);
            addInputRow("ethanol", "D10   /   Estimated ethanol (%)");
            addInputRow("rail", "D11   /   Estimated rail pressure (kPa absolute)");
            readings.add(new JLabel("S3 C109 comparison only. Stock TGV readings can also fall inside the sensor range."));
            readings.add(new JLabel("Confirm wiring and sensor voltages independently. CSV records the two reported voltages only."));
        } else if (selectedMode() == Mode.PRESSURES) {
            readings.setLayout(new GridLayout(0, 1, 0, 6));
            readings.add(new JLabel("Compare all three readings with an independent local barometer, with the engine stopped."));
            for (Ssm2Channel ch : StiInputCheck.PRESSURES) {
                addInputRow(ch.csvHeader(), ch.id() + "   /   " + ch.label() + " (" + ch.unit() + ")");
            }
            readings.add(new JLabel("D9 is the pressure input from the left secondary-air valve. It is separate from exhaust pressure."));
            readings.add(new JLabel("Readings can be substituted by the ECU. Agreement does not confirm the sensor is present."));
            readings.add(new JLabel("Sequential reads, 1 kPa resolution. Use actual ambient pressure without sea-level correction."));
        } else if (selectedMode() == Mode.OBD2) {
            readings.setLayout(new GridLayout(0, 2, 16, 6));
            for (String label : OBD_LABELS) {
                readings.add(new JLabel(label));
                JLabel v = makeValueLabel();
                valueLabels.put(label, v);
                readings.add(v);
            }
        } else {
            List<Ssm2Channel> list = ssmChannels;
            if (list == null && selectedMode() == Mode.CYLINDERS) list = StiCylinderWatch.CHANNELS;
            if (list == null) {
                String pid = currentProjectId();
                list = Ssm2Channel.forCalibration(pid != null ? pid : "AE5R200V");
            }
            readings.setLayout(new GridLayout(0, 4, 14, 5));
            for (Ssm2Channel ch : list) {
                String label = ch.unit().isEmpty() ? ch.label() : ch.label() + " (" + ch.unit() + ")";
                readings.add(new JLabel(label));
                JLabel v = makeValueLabel();
                valueLabels.put(ch.csvHeader(), v);
                readings.add(v);
            }
        }
        readings.revalidate();
        readings.repaint();
    }

    private void addInputRow(String key, String label) {
        JPanel row = new JPanel(new BorderLayout(14, 0));
        row.add(new JLabel(label), BorderLayout.CENTER);
        JLabel value = makeValueLabel();
        value.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));
        valueLabels.put(key, value);
        row.add(value, BorderLayout.EAST);
        readings.add(row);
    }

    private void updateComparison() {
        if (selectedMode() != Mode.INPUTS) return;
        var estimates = compareS3.isSelected() && lastInputs != null ? StiInputCheck.compare(lastInputs) : null;
        valueLabels.get("ethanol").setText(estimates == null ? "—" : estimate(estimates.ethanolPercent()));
        valueLabels.get("rail").setText(estimates == null ? "—" : estimate(estimates.railKpaAbsolute()));
    }

    private static String estimate(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.1f", value) : "Outside S3 span or unavailable";
    }

    private static JLabel makeValueLabel() {
        JLabel v = new JLabel("—", SwingConstants.RIGHT);
        v.setFont(v.getFont().deriveFont(Font.BOLD, 14f));
        return v;
    }

    private void clear() {
        lastInputs = null;
        adapter.setText("Adapter     —");
        calibration.setText("Calibration     —");
        for (JLabel value : valueLabels.values()) value.setText("—");
        status.setText(selectedMode() == Mode.CYLINDERS
                ? "Record CSV also saves .flight clips when a count rises (up to 5 s before, 3 s after)."
                : "Select the VX port for Check USB, or run the 2015 STI demo with no hardware.");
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
        log.setToolTipText(selectedMode() == Mode.CYLINDERS
                ? "Also save .flight clips next to this CSV when a roughness count rises." : null);
        for (JButton button : new JButton[]{usb, identify, monitor, log}) {
            button.setEnabled(idle && portSelected);
        }
        dumpRom.setEnabled(idle && portSelected && selectedTransport() == Transport.DVI && !selectedMode().isDedicatedMonitor());
        stop.setEnabled(!idle);
    }

    private void chooseLog() {
        JFileChooser chooser = new JFileChooser();
        String prefix = switch (selectedMode()) {
            case SSM2 -> "'STI-SSM2-'yyyyMMdd-HHmmss'.csv'";
            case CYLINDERS -> "'STI-cylinder-watch-'yyyyMMdd-HHmmss'.csv'";
            case INPUTS -> "'STI-TGV-inputs-'yyyyMMdd-HHmmss'.csv'";
            case PRESSURES -> "'STI-engine-off-pressures-'yyyyMMdd-HHmmss'.csv'";
            case OBD2 -> "'STI-'yyyyMMdd-HHmmss'.csv'";
        };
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
                "Experimental read-only SH7058 CAN ROM dump (1,048,576 bytes, 0x000000..0x0FFFFF).\n\n"
                        + "• Strictly read-only: sends only SSM2 A0 block reads on 7E0 -> 7E8.\n"
                        + "• Never writes, erases, or flashes the ECU.\n"
                        + "• Key ON, Engine OFF (maintain stable >= 12.2 V battery supply).\n"
                        + "• Note: Stock SH7058 firmware blocks unprivileged flash reads unless a\n"
                        + "  bench/CAN read kernel is active on 7E0 -> 7E8.\n\n"
                        + "Continue and choose destination .bin file?",
                "Read-Only SH7058 ROM Dump (Experimental)",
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
        // Always simulate 2015 STI AE5R200V to match the button label.
        String demoId = "AE5R200V";
        boolean useDvi = selectedTransport() == Transport.DVI;
        try {
            if (useDvi) {
                var dvi = new ObdxDviTransport(new MockObdxDviStream(demoId));
                try (var link = new ObdxDviLink(dvi)) {
                    runDemoWithLink(link, dvi.connectDviOnly(), dvi.readDlcVoltage());
                }
            } else {
                var link = new StiDemo(demoId);
                runDemoWithLink(link, "OBDX Pro VX simulation [ELM327]", Double.NaN);
            }
            status.setText("Simulated 2015 STI (AE5R200V) data only. No serial port opened.");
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
            calibration.setText(describe(cid, null));
            rebuildReadings(null);
            displayObd(diag.sample());
        } else {
            Mode demoMode = selectedMode();
            var ssm = prepareLogger(link, cid, demoMode);
            adapter.setText("SIMULATION     " + adapterLabel + voltSuffix
                    + "   •   SSM2-over-CAN (" + ssm.getChannels().size() + " ch, engine off)");
            calibration.setText(describe(cid, ssm.getExtendedRamNote()));
            rebuildReadings(ssm.getChannels());
            displaySsm(readSsm(ssm, demoMode), demoMode);
        }
    }

    private void start(Action action, Path path) {
        Port port = (Port) ports.getSelectedItem();
        if (worker != null || port == null) return;
        int rate = (Integer) baud.getSelectedItem();
        Mode activeMode = selectedMode();
        Transport activeTransport = selectedTransport();
        clear();
        clipSummary = "";
        latestTelemetry.set(null);
        status.setText("Connecting to " + port.device.getSystemPortName()
                + " (" + activeTransport + ")...");
        worker = new Thread(() -> {
            String message = "Disconnected.";
            Sh7058RomReader.DumpResult completedDump = null;
            try {
                if (activeTransport == Transport.DVI) {
                    if (action == Action.DUMP_ROM) {
                        completedDump = runDviRomDump(port.device, rate, path);
                        message = "ROM dump saved to " + completedDump.outputPath().getFileName()
                                + (completedDump.calibrationId().isEmpty() ? "" : " (" + completedDump.calibrationId() + ").");
                    } else {
                        message = runDviSession(port.device, rate, action, activeMode, path);
                    }
                } else {
                    message = runElmSession(port.device, rate, action, activeMode, path);
                }
            } catch (InterruptedException | java.io.InterruptedIOException e) {
                message = "Stopped.";
            } catch (Exception e) {
                message = "Stopped. " + e.getMessage();
            } finally {
                String result = message + clipSummary;
                Sh7058RomReader.DumpResult finalDump = completedDump;
                invokeLater(() -> {
                    uiRefreshTimer.stop();
                    latestTelemetry.set(null);
                    worker = null;
                    if (activeMode.isDedicatedMonitor()) {
                        lastInputs = null;
                        for (JLabel value : valueLabels.values()) value.setText("—");
                    }
                    state();
                    status.setText(result);
                    status.setToolTipText(result);
                    if (closing) {
                        dispose();
                        return;
                    }
                    if (finalDump != null) {
                        promptOpenDumpedRom(finalDump);
                    }
                });
            }
        }, "VX USB diagnostics");
        state();
        if (action == Action.LIVE) {
            uiRefreshTimer.start();
        }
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
            invokeLater(() -> calibration.setText(describe(id, null)));
            if (action == Action.LIVE) {
                if (activeMode != Mode.OBD2) {
                    streamSsm(link, id, path, 25, activeMode);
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
        // Single resource owner: ObdxDviLink owns and closes ObdxDviTransport exactly once.
        var dvi = new ObdxDviTransport(device, rate);
        try (var link = new ObdxDviLink(dvi)) {
            String identity = dvi.connectDviOnly();
            double volts = dvi.readDlcVoltage();
            String adapterLine = formatAdapterLine(identity, volts);
            invokeLater(() -> adapter.setText(adapterLine));
            if (action == Action.USB) {
                return "USB adapter replied in native binary DVI mode. No vehicle request sent.";
            }

            dvi.initializeHscanIsoTp();
            var reader = new VxDiagnostics(link);
            reader.initialize();
            String id = reader.calibrationId();
            dvi.bindCalibrationId(id);
            invokeLater(() -> calibration.setText(describe(id, null)));
            if (action == Action.LIVE) {
                if (activeMode != Mode.OBD2) {
                    streamSsm(link, id, path, 5, activeMode);
                } else {
                    streamObd(reader, path);
                }
                return "Stopped.";
            }
            return id.isEmpty() ? "No calibration ID returned. Try Live data." : "ID read over native DVI. Port closed.";
        }
    }

    private Sh7058RomReader.DumpResult runDviRomDump(SerialPort device, int rate, Path path) throws IOException {
        try (var dvi = new ObdxDviTransport(device, rate)) {
            String identity = dvi.connectDviOnly();
            double volts = dvi.readDlcVoltage();
            String adapterLine = formatAdapterLine(identity, volts);
            invokeLater(() -> adapter.setText(adapterLine));
            dvi.initializeHscanIsoTp();

            var romReader = new Sh7058RomReader(dvi);
            invokeLater(() -> status.setText("Probing SH7058 CAN ROM read at 0x000000..."));
            return romReader.dumpToFile(path, (bytesRead, totalBytes) -> {
                if (bytesRead == totalBytes || (bytesRead & 0x3FFF) == 0) {
                    int kib = bytesRead / 1024;
                    int totalKib = totalBytes / 1024;
                    int pct = (int) ((bytesRead * 100L) / totalBytes);
                    invokeLater(() -> status.setText(String.format(Locale.ROOT,
                            "Dumping SH7058 ROM... %d / %d KiB (%d%%)", kib, totalKib, pct)));
                }
            });
        }
    }

    private void promptOpenDumpedRom(Sh7058RomReader.DumpResult result) {
        if (!result.calibrationId().isEmpty()) {
            calibration.setText(describe(result.calibrationId(), null));
        }
        String checksumLine = result.checksumValid()
                ? String.format(Locale.ROOT, "VALID (%d/%d blocks)", result.activeChecksumBlocks(), result.activeChecksumBlocks())
                : (!result.checksumError().isEmpty()
                        ? "UNVERIFIED (" + result.checksumError() + ")"
                        : String.format(Locale.ROOT, "INVALID (%d/%d invalid)", result.invalidChecksumBlocks(), result.activeChecksumBlocks()));
        String summary = String.format(Locale.ROOT,
                "Saved %s (%d bytes in %.1f s)\nCalibration ID: %s\nSH7058 Checksums: %s\nSHA-256: %s",
                result.outputPath().getFileName(),
                result.bytesRead(),
                result.elapsedMs() / 1000.0,
                result.calibrationId().isEmpty() ? "(unrecognized)"
                        : result.calibrationId() + " — " + StiRom.describe(result.calibrationId()),
                checksumLine,
                result.sha256());
        if (!result.checksumValid()) {
            JOptionPane.showMessageDialog(
                    this,
                    summary + "\n\nThis capture did not pass SH7058 checksum verification and was saved as an unverified forensic dump only.",
                    "SH7058 ROM Dump Saved (Unverified)",
                    JOptionPane.WARNING_MESSAGE
            );
            return;
        }
        int open = JOptionPane.showConfirmDialog(
                this,
                summary + "\n\nClose diagnostics and open this dumped ROM offline in Atlas-STI?",
                "SH7058 ROM Dump Complete",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.INFORMATION_MESSAGE
        );
        if (open == JOptionPane.YES_OPTION) {
            Path dumpedPath = result.outputPath();
            dispose();
            invokeLater(() -> owner.openStiRom(dumpedPath));
        }
    }

    private static String formatAdapterLine(String identity, double volts) {
        if (Double.isFinite(volts)) {
            return String.format(Locale.ROOT, "Adapter     %s   •   DLC %.2f V", identity, volts);
        }
        return "Adapter     " + identity;
    }

    private String describe(String id, String extendedNote) {
        if (id.isEmpty()) return "Calibration     Unavailable";
        String pid = currentProjectId();
        String match = pid == null ? "" : id.equals(pid)
                ? " / Same ID as project" : " / Different from " + pid;
        String ram;
        if (selectedMode() == Mode.CYLINDERS) {
            ram = StiCylinderWatch.supports(id) ? " / Cylinder watch" : " / Cylinder watch unavailable";
        } else if (selectedMode().isInputCheck()) {
            String check = selectedMode() == Mode.INPUTS ? " / TGV monitor check" : " / Engine-off pressure check";
            ram = StiInputCheck.supports(id) ? check : " / Input check unavailable";
        } else if (extendedNote != null && !extendedNote.isEmpty()) {
            ram = " / " + extendedNote;
        } else {
            ram = Ssm2Channel.hasExtendedRam(id)
                    ? " / SSM2 Extended RAM layout known (probed at live start)"
                    : " / SSM2 Standard (22 ch)";
        }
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

    private void displaySsm(Ssm2Logger.Sample s, Mode activeMode) {
        Mode resolved = activeMode != null ? activeMode : selectedMode();
        for (Ssm2Channel ch : s.channels()) {
            JLabel lbl = valueLabels.get(ch.csvHeader());
            if (lbl != null) {
                double v = s.get(ch.csvHeader());
                String format = resolved == Mode.PRESSURES || ch.unit().equals("count") ? "%.0f" : "%.2f";
                lbl.setText(Double.isFinite(v) ? String.format(Locale.ROOT, format, v) : "—");
            }
        }
        if (resolved == Mode.INPUTS) {
            lastInputs = s;
            updateComparison();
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
                String text = (path == null ? "Live OBD-II" : "Recording " + path.getFileName())
                        + "   /   " + row + (row == 1 ? " sample" : " samples");
                latestTelemetry.set(new PendingUiUpdate(s, null, Mode.OBD2, text));
                Thread.sleep(100);
            }
            throw new InterruptedException();
        }
    }

    private static Ssm2Logger prepareLogger(VxDiagnostics.Link link, String calibrationId, Mode activeMode)
            throws IOException {
        if (activeMode == Mode.INPUTS) return StiInputCheck.open(link, calibrationId);
        if (activeMode == Mode.PRESSURES) return StiInputCheck.openPressures(link, calibrationId);
        if (activeMode == Mode.CYLINDERS) return StiCylinderWatch.open(link, calibrationId);
        if (calibrationId == null || calibrationId.isBlank()) {
            throw new IOException("No calibration ID returned (09 04); refusing to start SSM2 on an unidentified ECU. Use OBD-II Standard or check ignition.");
        }
        var ssm = new Ssm2Logger(link, calibrationId);
        ssm.configureLongMessages();
        ssm.probeExtendedRam();
        return ssm;
    }

    private static Ssm2Logger.Sample readSsm(Ssm2Logger logger, Mode mode) throws IOException {
        return mode == Mode.PRESSURES ? StiInputCheck.pressureSample(logger) : logger.sample();
    }

    private void streamSsm(VxDiagnostics.Link link, String calibrationId, Path path, long pollDelayMs, Mode activeMode)
            throws IOException, InterruptedException {
        var ssm = prepareLogger(link, calibrationId, activeMode);
        if (activeMode.isInputCheck()) pollDelayMs = activeMode == Mode.PRESSURES ? 500 : 100;
        List<Ssm2Channel> activeChannels = ssm.getChannels();
        String ramNote = ssm.getExtendedRamNote();
        invokeLater(() -> {
            calibration.setText(describe(calibrationId, ramNote));
            rebuildReadings(activeChannels);
        });
        int count = 0;
        long startNs = System.nanoTime();
        long firstSampleNs = 0;
        // Only a user-started CSV session on a physical port reaches this path.
        // The no-port demo and Live data without recording never create clips.
        var recorder = activeMode == Mode.CYLINDERS && path != null
                ? new CylinderRecorder(path, calibrationId, Flight.Source.SSM2) : null;
        try (recorder; Ssm2Log csv = path == null ? null : new Ssm2Log(path)) {
            while (!Thread.currentThread().isInterrupted()) {
                Instant time = Instant.now();
                long monoNs = System.nanoTime();
                Ssm2Logger.Sample s = readSsm(ssm, activeMode);
                if (csv != null) csv.append(time, monoNs, s);
                if (recorder != null) {
                    if (count == 0) firstSampleNs = monoNs;
                    recorder.accept(Math.round((monoNs - firstSampleNs) / 1_000_000.0), s);
                }
                int row = ++count;
                double elapsedSec = Math.max(0.001, (monoNs - startNs) / 1_000_000_000.0);
                String rate = row < 2 ? "" : String.format(Locale.ROOT, "%.1f Hz, ", (row - 1) / elapsedSec);
                String text = String.format(Locale.ROOT, "%s   /   %d %s (%s%d ch)",
                        path == null ? "Live SSM2" : "Recording " + path.getFileName(),
                        row, row == 1 ? "sample" : "samples", rate, activeChannels.size());
                if (recorder != null) text += "   /   " + recorder.status();
                latestTelemetry.set(new PendingUiUpdate(null, s, activeMode, text));
                Thread.sleep(pollDelayMs);
            }
            throw new InterruptedException();
        } finally {
            if (recorder != null && count > 0) clipSummary = "  " + recorder.status();
        }
    }
}
