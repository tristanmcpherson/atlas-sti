package com.github.manevolent.atlas.ui.dialog;

import com.fazecast.jSerialComm.SerialPort;
import com.github.manevolent.atlas.logic.subaru.Sti2013Rom;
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
import java.util.Locale;

import static javax.swing.SwingUtilities.invokeLater;

public final class VxDialog extends JDialog {
    private record Port(SerialPort device) {
        public String toString() {
            return device.getSystemPortName() + "  " + device.getPortDescription();
        }
    }

    private final JComboBox<Port> ports = new JComboBox<>();
    private final JComboBox<Integer> baud = new JComboBox<>(new Integer[]{115200, 38400, 500000, 1000000});
    private final JButton refresh = new JButton("Refresh");
    private final JButton identify = new JButton("Read calibration ID");
    private final JButton monitor = new JButton("Live data");
    private final JButton log = new JButton("Record CSV...");
    private final JButton stop = new JButton("Stop");
    private final JLabel adapter = new JLabel("—");
    private final JLabel calibration = new JLabel("—");
    private final JLabel status = new JLabel(" ");
    private final JLabel[] values = new JLabel[7];
    private final String projectId;
    private Thread worker;
    private boolean closing;

    public VxDialog(Editor owner) {
        super(owner, "OBDX Pro VX | USB diagnostics", true);
        projectId = Sti2013Rom.isSupported(owner.getVariant()) ? owner.getVariant().getName() : null;
        JPanel body = new JPanel(new BorderLayout(10, 12));
        body.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        setContentPane(body);

        JPanel top = new JPanel(new BorderLayout(8, 8));
        top.add(new JLabel("Read-only OBD-II   /   CAN 11-bit, 500 kbit/s   /   Engine ECU"), BorderLayout.NORTH);
        top.add(ports, BorderLayout.CENTER);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        controls.add(new JLabel("Baud"));
        controls.add(baud);
        controls.add(refresh);
        top.add(controls, BorderLayout.EAST);
        body.add(top, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(8, 10));
        JPanel identity = new JPanel(new GridLayout(0, 1, 0, 4));
        identity.add(adapter);
        identity.add(calibration);
        center.add(identity, BorderLayout.NORTH);
        JPanel readings = new JPanel(new GridLayout(0, 2, 16, 6));
        readings.setBorder(BorderFactory.createTitledBorder("Standard engine data"));
        String[] labels = {"Engine speed (rpm)", "Coolant (°C)", "Intake air (°C)", "Manifold pressure (kPa absolute)",
                "Mass airflow (g/s)", "Throttle position (%)", "Vehicle speed (km/h)"};
        for (int i = 0; i < labels.length; i++) {
            readings.add(new JLabel(labels[i]));
            values[i] = new JLabel("—", SwingConstants.RIGHT);
            values[i].setFont(values[i].getFont().deriveFont(Font.BOLD, 16f));
            readings.add(values[i]);
        }
        center.add(readings);
        body.add(center);
        JPanel bottom = new JPanel(new BorderLayout(6, 8));
        JPanel buttons = new JPanel(new GridLayout(1, 0, 6, 0));
        for (JButton button : new JButton[]{identify, monitor, log, stop}) buttons.add(button);
        bottom.add(buttons, BorderLayout.SOUTH);
        bottom.add(status, BorderLayout.NORTH);
        body.add(bottom, BorderLayout.SOUTH);

        ports.addActionListener(e -> {
            if (worker == null) {
                clear();
                state();
            }
        });
        refresh.addActionListener(e -> refreshPorts());
        identify.addActionListener(e -> start(false, null));
        monitor.addActionListener(e -> start(true, null));
        log.addActionListener(e -> chooseLog());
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
        refreshPorts();
        pack();
        setMinimumSize(new Dimension(640, getHeight()));
        setLocationRelativeTo(owner);
    }

    private void clear() {
        adapter.setText("Adapter     —");
        calibration.setText("Calibration     —");
        for (JLabel value : values) value.setText("—");
        status.setText("Select the VX USB port with the ignition on.");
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
        ports.setEnabled(idle);
        baud.setEnabled(idle);
        refresh.setEnabled(idle);
        for (JButton button : new JButton[]{identify, monitor, log}) button.setEnabled(idle && ports.getSelectedIndex() >= 0);
        stop.setEnabled(!idle);
    }

    private void chooseLog() {
        JFileChooser chooser = new JFileChooser();
        String name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("'STI-'yyyyMMdd-HHmmss'.csv'"));
        chooser.setSelectedFile(new java.io.File(name));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path path = chooser.getSelectedFile().toPath();
        if (Files.exists(path)) {
            status.setText("That file already exists. Choose a new CSV filename.");
            return;
        }
        start(true, path);
    }

    private void stop() {
        if (worker == null) return;
        status.setText("Stopping...");
        stop.setEnabled(false);
        worker.interrupt();
    }

    private void start(boolean live, Path path) {
        Port port = (Port) ports.getSelectedItem();
        if (worker != null || port == null) return;
        int rate = (Integer) baud.getSelectedItem();
        clear();
        status.setText("Connecting to " + port.device.getSystemPortName() + "...");
        worker = new Thread(() -> {
            String message = "Disconnected.";
            try (var link = new VxSerialLink(port.device, rate)) {
                var reader = new VxDiagnostics(link);
                String identity = reader.initialize();
                invokeLater(() -> adapter.setText("Adapter     " + identity));
                String id = reader.calibrationId();
                invokeLater(() -> calibration.setText(describe(id)));
                if (live) stream(reader, path);
                else message = id.isEmpty() ? "No calibration ID returned. Try Live data." : "ID read. Port closed.";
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

    private String describe(String id) {
        if (id.isEmpty()) return "Calibration     Unavailable";
        String match = projectId != null ? (id.equals(projectId) ? "Matches open project" : "Different from " + projectId)
                : Sti2013Rom.supportsCalibration(id) ? "Known 2013 STI ID" : "No matching STI definition";
        return "Calibration     " + id + "     /     " + match;
    }

    private void stream(VxDiagnostics reader, Path path) throws IOException, InterruptedException {
        int count = 0;
        try (VxLog csv = path == null ? null : new VxLog(path)) {
            while (!Thread.currentThread().isInterrupted()) {
                Instant time = Instant.now();
                VxDiagnostics.Sample s = reader.sample();
                if (csv != null) csv.append(time, s);
                int row = ++count;
                invokeLater(() -> {
                    double[] sample = {s.rpm(), s.coolantC(), s.intakeC(), s.mapKpa(), s.mafGps(), s.throttlePct(), s.speedKph()};
                    for (int i = 0; i < sample.length; i++) {
                        values[i].setText(Double.isFinite(sample[i]) ? String.format(Locale.ROOT, "%.2f", sample[i]) : "—");
                    }
                    status.setText((path == null ? "Live" : "Recording " + path.getFileName())
                            + "   /   " + row + (row == 1 ? " sample" : " samples"));
                });
                Thread.sleep(100);
            }
            throw new InterruptedException();
        }
    }
}
