package com.github.manevolent.atlas.ui.dialog;

import com.github.manevolent.atlas.logic.subaru.StiCarSimulator;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.logic.subaru.StiSdFlexPatch;
import com.github.manevolent.atlas.ui.Editor;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Interactive 2015 USDM WRX STI Full-Pipeline SH-2E ECU Emulator & Closed-Loop Virtual Car Simulator.
 *
 * <p>Executes real 1 MiB {@code AE5R100V}/{@code AE5R200V} SH-2E machine code end-to-end:
 * {@code ADCs -> P244/Baro -> v2 SD/Flex/FP Hook -> 650 g/s MAF Limit -> OEM Load -> Real 3D Timing
 * & POL Fueling (0x000BEA18) -> Real OEM Base IPW Flex + Hard 0.00 ms Fuel Cut -> SSM2 Getters}.
 */
public final class StiCarSimDialog extends JDialog {
    private final Editor owner;
    private byte[] stockRom;
    private String romId;
    private StiSdFlexPatch.Config patchConfig = StiSdFlexPatch.Config.defaults();
    private StiCarSimulator sim;
    private final Timer timer;

    private final JLabel auditBanner = new JLabel();
    private final JComboBox<StiCarSimulator.Scenario> scenarioBox = new JComboBox<>(StiCarSimulator.Scenario.values());
    private final JButton playBtn = new JButton("Pause");
    private final JButton stepBtn = new JButton("Step 1 Tick");
    private final JButton resetBtn = new JButton("Reset");
    private final JButton veMapBtn = new JButton("View 16×16 VE Map");
    private final JButton exportBtn = new JButton("Export Patched ROM...");

    private final JCheckBox chkP2257 = new JCheckBox("P2257 Active (760 mmHg baro lock)");
    private final JCheckBox chkD9Unplug = new JCheckBox("Unplug D9 Baro (P2432)");
    private final JCheckBox chkD10Unplug = new JCheckBox("Unplug D10 Flex (E10 fallback)");
    private final JCheckBox chkD11Sag = new JCheckBox("Fuel Pump Sag (-28 psi diff)");
    private final JCheckBox chkD11Unplug = new JCheckBox("Unplug D11 Rail Sensor");
    private final JCheckBox chkFlexOnIpw = new JCheckBox("Flex on OEM IPW (Pure Load)", true);
    private record RiCadenceOption(int cadence, String label) {
        @Override public String toString() { return label; }
    }

    private final JCheckBox chkRiSwitch = new JCheckBox("RI Switch ON (50% Bypass)", true);
    private final JCheckBox chkRiPedalTap = new JCheckBox("RI Tap Pedal (Disarm)");
    private final JCheckBox chkRiOverheat = new JCheckBox("RI Overheat 112°C (Disarm)");
    private final JComboBox<RiCadenceOption> riCadenceBox = new JComboBox<>(new RiCadenceOption[]{
            new RiCadenceOption(1, "Closed-Loop 50% Bypass (Rally Chop)"),
            new RiCadenceOption(3, "1-in-3 (33% Chop)"),
            new RiCadenceOption(5, "1-in-5 (20% Light)"),
            new RiCadenceOption(9, "1-in-9 (11% Subtle)"),
            new RiCadenceOption(13, "1-in-13 (7.7% Subtle)")
    });
    private final JButton clearLatchBtn = new JButton("Clear FP Latch");

    private final JSlider sldRpm = new JSlider(600, 7500, 3500);
    private final JSlider sldMap = new JSlider(25, 345, 180);
    private final JSlider sldIat = new JSlider(0, 75, 30);
    private final JSlider sldBaro = new JSlider(74, 105, 100);
    private final JSlider sldEth = new JSlider(0, 100, 78);
    private final JSlider sldFpDiff = new JSlider(20, 70, 58);

    private final JLabel kpiRpm = kpiValue();
    private final JLabel kpiMap = kpiValue();
    private final JLabel kpiSdMaf = kpiValue();
    private final JLabel kpiLoad = kpiValue();
    private final JLabel kpiOemIpw = kpiValue();
    private final JLabel kpiOemTiming = kpiValue();
    private final JLabel kpiEth = kpiValue();
    private final JLabel kpiFpDiff = kpiValue();
    private final JLabel kpiBaro = kpiValue();
    private final JLabel kpiSsm = new JLabel("—");
    private final JLabel kpiRam = new JLabel("—");

    private final JLabel pillSd = statusPill("SD ACTIVE");
    private final JLabel pillFlex = statusPill("FLEX VALID");
    private final JLabel pillD10 = statusPill("D10 FAULT");
    private final JLabel pillFp = statusPill("OEM CUT");
    private final JLabel pillBaro = statusPill("BARO LIVE");
    private final JLabel pillOb = statusPill("OVERBOOST");

    private final ScopePanel scope = new ScopePanel();
    private boolean updatingSliders;

    public static void open(Editor owner) {
        try {
            StiCarSimDialog dlg = new StiCarSimDialog(owner);
            dlg.setVisible(true);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(owner,
                    "Could not open 2015 STI SH-2E Car Simulator:\n" + ex.getMessage(),
                    "SH-2E Simulator Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    public StiCarSimDialog(Editor owner) throws IOException {
        super(owner, "2015 STI SH-2E ECU Emulator & Virtual Car Simulator", false);
        this.owner = owner;
        loadRom();
        rebuildSimulator();

        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBorder(new EmptyBorder(10, 12, 10, 12));
        setContentPane(root);

        auditBanner.setFont(new Font(Font.MONOSPACED, Font.BOLD, 11));
        auditBanner.setOpaque(true);
        auditBanner.setBackground(new Color(22, 46, 34));
        auditBanner.setForeground(new Color(140, 245, 175));
        auditBanner.setBorder(new EmptyBorder(7, 10, 7, 10));
        root.add(auditBanner, BorderLayout.NORTH);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT);
        split.setResizeWeight(0.60);
        split.setLeftComponent(scope);
        split.setRightComponent(buildRightPanel());
        root.add(split, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(8, 0));
        JPanel leftCtrl = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        leftCtrl.add(new JLabel("Scenario:"));
        leftCtrl.add(scenarioBox);
        leftCtrl.add(playBtn);
        leftCtrl.add(stepBtn);
        leftCtrl.add(resetBtn);
        JPanel rightCtrl = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 2));
        rightCtrl.add(veMapBtn);
        rightCtrl.add(exportBtn);
        bottom.add(leftCtrl, BorderLayout.WEST);
        bottom.add(rightCtrl, BorderLayout.EAST);
        root.add(bottom, BorderLayout.SOUTH);

        wireEvents();

        timer = new Timer(50, e -> stepAndRefresh());
        stepAndRefresh();
        timer.start();

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { timer.stop(); }
            @Override public void windowClosed(WindowEvent e) { timer.stop(); }
        });
        setSize(1340, 820);
        setMinimumSize(new Dimension(1080, 680));
        setLocationRelativeTo(owner);
    }

    private void loadRom() throws IOException {
        if (owner != null && owner.getCalibration() != null && owner.getVariant() != null
                && StiSdFlexPatch.supports(owner.getVariant().getName())) {
            this.romId = owner.getVariant().getName();
            this.stockRom = owner.getCalibration().readFully();
            return;
        }
        String envDir = System.getenv("STI_ROM_DIR");
        if (envDir != null && !envDir.isBlank()) {
            for (String id : List.of("AE5R200V", "AE5R100V")) {
                Path p = Path.of(envDir).resolve(id + ".hex");
                if (Files.isRegularFile(p)) {
                    this.romId = id;
                    this.stockRom = Files.readAllBytes(p);
                    return;
                }
            }
        }
        throw new IOException("Open a 2015 STI ROM (AE5R100V or AE5R200V) first, or set STI_ROM_DIR to the folder containing AE5R100V.hex / AE5R200V.hex.");
    }

    private void rebuildSimulator() throws IOException {
        StiCarSimulator.Scenario prevScenario = sim != null ? sim.scenario() : StiCarSimulator.Scenario.LOG630_WOT_PULL;
        StiCarSimulator.FaultControls prevFaults = sim != null ? sim.faults() : StiCarSimulator.FaultControls.none();
        StiCarSimulator.ManualInputs prevManual = sim != null ? sim.manual() : StiCarSimulator.ManualInputs.defaults();
        StiCarSimulator.RiControls prevRi = sim != null ? sim.riControls() : StiCarSimulator.RiControls.defaults();
        this.sim = new StiCarSimulator(stockRom, romId, patchConfig);
        this.sim.setScenario(prevScenario);
        this.sim.setFaults(prevFaults);
        this.sim.setManual(prevManual);
        this.sim.setRiControls(prevRi);
    }

    private JPanel buildRightPanel() {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(new EmptyBorder(0, 6, 0, 0));

        JPanel kpiGrid = new JPanel(new GridLayout(3, 3, 6, 6));
        kpiGrid.setBorder(new TitledBorder("Real OEM SH-2E Pipeline Outputs (ID1700x @ 58 psig)"));
        kpiGrid.add(kpiCard("RPM", kpiRpm));
        kpiGrid.add(kpiCard("MAP / Boost", kpiMap));
        kpiGrid.add(kpiCard("SD Airflow / VE", kpiSdMaf));
        kpiGrid.add(kpiCard("OEM Engine Load", kpiLoad));
        kpiGrid.add(kpiCard("OEM Final IPW / IDC", kpiOemIpw));
        kpiGrid.add(kpiCard("OEM Timing / AFR", kpiOemTiming));
        kpiGrid.add(kpiCard("D10 Ethanol / Mult", kpiEth));
        kpiGrid.add(kpiCard("D11 Diff FP", kpiFpDiff));
        kpiGrid.add(kpiCard("Engine Baro / P244", kpiBaro));
        panel.add(kpiGrid);

        JPanel pills = new JPanel(new GridLayout(2, 3, 5, 5));
        pills.setBorder(new TitledBorder("Live Protection & Real OEM Fuel-Cut Flags"));
        pills.add(pillSd);
        pills.add(pillFlex);
        pills.add(pillD10);
        pills.add(pillFp);
        pills.add(pillBaro);
        pills.add(pillOb);
        panel.add(pills);

        JPanel ramBox = new JPanel(new GridLayout(2, 1, 2, 2));
        ramBox.setBorder(new TitledBorder("Real Stock SSM2 Getters & 0xFFFFB000 Telemetry"));
        kpiSsm.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        kpiRam.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        ramBox.add(kpiSsm);
        ramBox.add(kpiRam);
        panel.add(ramBox);

        JPanel faultsPanel = new JPanel(new GridLayout(6, 2, 4, 2));
        faultsPanel.setBorder(new TitledBorder("Live Fault Injection & Rotational Idle Controls"));
        faultsPanel.add(chkP2257);
        faultsPanel.add(chkD9Unplug);
        faultsPanel.add(chkD10Unplug);
        faultsPanel.add(chkD11Sag);
        faultsPanel.add(chkD11Unplug);
        faultsPanel.add(chkFlexOnIpw);
        faultsPanel.add(chkRiSwitch);
        faultsPanel.add(chkRiPedalTap);
        faultsPanel.add(chkRiOverheat);
        faultsPanel.add(clearLatchBtn);
        faultsPanel.add(new JLabel("RI Mode / Cadence:"));
        faultsPanel.add(riCadenceBox);
        panel.add(faultsPanel);

        JPanel sliders = new JPanel(new GridLayout(6, 2, 6, 2));
        sliders.setBorder(new TitledBorder("Manual Bench / Dyno Sliders (drag to drive live)"));
        sliders.add(new JLabel("RPM (600–7500)")); sliders.add(sldRpm);
        sliders.add(new JLabel("MAP kPa (25–345)")); sliders.add(sldMap);
        sliders.add(new JLabel("IAT °C (0–75)")); sliders.add(sldIat);
        sliders.add(new JLabel("Ambient Baro kPa (74–105)")); sliders.add(sldBaro);
        sliders.add(new JLabel("D10 Ethanol % (0–100)")); sliders.add(sldEth);
        sliders.add(new JLabel("D11 Base Diff FP psi (20–70)")); sliders.add(sldFpDiff);
        panel.add(sliders);

        return panel;
    }

    private void wireEvents() {
        scenarioBox.addActionListener(e -> {
            StiCarSimulator.Scenario sc = (StiCarSimulator.Scenario) scenarioBox.getSelectedItem();
            if (sc != null) {
                sim.setScenario(sc);
                stepAndRefresh();
            }
        });
        playBtn.addActionListener(e -> {
            if (timer.isRunning()) { timer.stop(); playBtn.setText("Play"); }
            else { timer.start(); playBtn.setText("Pause"); }
        });
        stepBtn.addActionListener(e -> {
            if (timer.isRunning()) { timer.stop(); playBtn.setText("Play"); }
            stepAndRefresh();
        });
        resetBtn.addActionListener(e -> { sim.reset(); stepAndRefresh(); });
        clearLatchBtn.addActionListener(e -> { sim.clearFpLatch(); stepAndRefresh(); });

        Runnable syncFaults = () -> sim.setFaults(new StiCarSimulator.FaultControls(
                chkP2257.isSelected(), chkD9Unplug.isSelected(), chkD10Unplug.isSelected(),
                chkD11Sag.isSelected(), chkD11Unplug.isSelected()));
        for (JCheckBox cb : List.of(chkP2257, chkD9Unplug, chkD10Unplug, chkD11Sag, chkD11Unplug)) {
            cb.addActionListener(e -> syncFaults.run());
        }

        Runnable syncRi = () -> {
            RiCadenceOption opt = (RiCadenceOption) riCadenceBox.getSelectedItem();
            sim.setRiControls(new StiCarSimulator.RiControls(
                    chkRiSwitch.isSelected(), opt != null ? opt.cadence() : 1, 1050.0,
                    chkRiPedalTap.isSelected(), chkRiOverheat.isSelected()));
        };
        chkRiSwitch.addActionListener(e -> syncRi.run());
        chkRiPedalTap.addActionListener(e -> syncRi.run());
        chkRiOverheat.addActionListener(e -> syncRi.run());
        riCadenceBox.addActionListener(e -> syncRi.run());

        chkFlexOnIpw.addActionListener(e -> {
            patchConfig = patchConfig.withFlexOnIpw(chkFlexOnIpw.isSelected());
            try { rebuildSimulator(); stepAndRefresh(); }
            catch (IOException ex) { JOptionPane.showMessageDialog(this, ex.getMessage(), "Patch Error", JOptionPane.ERROR_MESSAGE); }
        });

        javax.swing.event.ChangeListener sliderMoved = e -> {
            if (updatingSliders) return;
            sim.setManual(new StiCarSimulator.ManualInputs(
                    sldRpm.getValue(), sldMap.getValue(), sldIat.getValue(),
                    sldBaro.getValue(), sldEth.getValue(), sldFpDiff.getValue()));
            if (sim.scenario() != StiCarSimulator.Scenario.MANUAL_BENCH) {
                scenarioBox.setSelectedItem(StiCarSimulator.Scenario.MANUAL_BENCH);
            }
            if (!timer.isRunning()) stepAndRefresh();
        };
        for (JSlider s : List.of(sldRpm, sldMap, sldIat, sldBaro, sldEth, sldFpDiff)) s.addChangeListener(sliderMoved);

        veMapBtn.addActionListener(e -> showVeTableDialog());
        exportBtn.addActionListener(e -> exportPatchedRom());
    }

    private void stepAndRefresh() {
        try {
            StiCarSimulator.Frame f = sim.step();
            StiSdFlexPatch.PatchedRom pr = sim.patchedRom();
            StiSdFlexPatch.Telemetry t = f.ecu();

            double boostPsi = (t.mapKpa() - f.ecuEngineBaroKpa()) * StiCarSimulator.PSI_PER_KPA;
            double fpDiffPsi = t.fpDiffKpa() * StiCarSimulator.PSI_PER_KPA;

            auditBanner.setText(String.format(Locale.ROOT,
                    "SH-2E v3 Quad-Hook: %s @ 0x%06X (%dB: %d+%d+%d+%d) | 12/12 Chk %s | ABI:%d | Stack:%d/%dB | ISRs:%,d | Insns:%,d",
                    pr.romId(), pr.profile().patchBase(), pr.codeBytes(),
                    pr.sdCodeBytes(), pr.ipwCodeBytes(), pr.timingCodeBytes(), pr.boostCodeBytes(),
                    pr.checksumsValid() ? "OK" : "ERR",
                    f.abiClobberCount(), f.maxStackSdBytes(), f.maxStackIpwBytes(),
                    f.totalIsrPreemptions(), f.sh2eTotalSteps()));

            kpiRpm.setText(String.format(Locale.ROOT, "%.0f rpm", f.plantRpm()));
            kpiMap.setText(String.format(Locale.ROOT, "%.1f psi (tgt %.1f)", boostPsi, f.oemTargetBoostPsi()));
            kpiSdMaf.setText(String.format(Locale.ROOT, "%.1f g/s (%.0f%% VE)", t.sdMafGps(), t.sdVePct()));
            kpiLoad.setText(String.format(Locale.ROOT, "%.2f g/rev", f.oemLoadGRev()));
            kpiOemIpw.setText(String.format(Locale.ROOT, "%.2f ms (%.0f%%)", f.oemFinalIpwMs(), f.oemIdcPct()));
            kpiOemTiming.setText(String.format(Locale.ROOT, "%.1f° (+%.1f° flx)", f.oemBaseTimingDeg(), t.flexTimingAdderDeg()));
            kpiEth.setText(String.format(Locale.ROOT, "%.1f%% (×%.3f)", t.ethanolPct(), t.flexFuelMult()));
            kpiFpDiff.setText(String.format(Locale.ROOT, "%.1f psi (%.0f kPa)", fpDiffPsi, t.fpDiffKpa()));
            kpiBaro.setText(String.format(Locale.ROOT, "%.1f / %.1f kPa", f.ecuEngineBaroKpa(), f.ecuP244Kpa()));

            kpiSsm.setText(String.format(Locale.ROOT,
                    "SSM2: P7=%d P24=%d P244=%d kPa  P40(D10)=%.2fV  P39(D11)=%.2fV  CutByte=%d",
                    f.ssmP7MapKpa(), f.ssmP24BaroKpa(), f.ssmP244SecAirKpa(),
                    f.ssmP40D10Raw() / 50.0, f.ssmP39D11Raw() / 50.0, f.oemFuelCutByte()));
            StiSdFlexPatch.RiTelemetry ri = f.ri();
            kpiRam.setText(String.format(Locale.ROOT,
                    "RI: %s %s | 1/3/2/4=[%d/%d/%d/%d] | 0xFFFFB000: 0x%08X flags=0x%02X",
                    ri.phaseName(), ri.omitFuel() ? "CUT C" + f.riCylinder() + "!" : "FIRE",
                    ri.cutsC1(), ri.cutsC3(), ri.cutsC2(), ri.cutsC4(), t.magic(), t.statusFlags()));

            if (sim.scenario() == StiCarSimulator.Scenario.ROTATIONAL_IDLE) {
                boolean active = ri.phase() == 4;
                boolean waiting = ri.phase() == 3 || ri.phase() == 2;
                Color c = active ? new Color(210, 125, 20)
                        : waiting ? new Color(30, 145, 70)
                        : ri.phase() == 1 ? new Color(65, 115, 190) : new Color(185, 45, 45);
                setPill(pillSd, true, c, c);
                pillSd.setText(ri.omitFuel() ? "RI CUT C" + f.riCylinder() + "!" : "RI " + ri.phaseName());
            } else {
                setPill(pillSd, t.sdActive(), new Color(30, 145, 70), new Color(65, 65, 70));
                pillSd.setText("SD ACTIVE");
            }
            setPill(pillFlex, t.flexValid(), new Color(30, 145, 70), new Color(180, 115, 20));
            setPill(pillD10, t.faultD10(), new Color(205, 115, 20), new Color(55, 58, 64));
            setPill(pillFp, f.oemFuelCutByte() != 0 || t.safetyFpLatched(),
                    f.oemFuelCutByte() != 0 ? new Color(210, 42, 42) : new Color(185, 110, 20), new Color(55, 58, 64));
            pillFp.setText(f.oemFuelCutByte() != 0 ? "OEM CUT 0.00ms!" : t.safetyFpLatched() ? "FP LATCHED" : "OEM FUEL OK");
            setPill(pillBaro, f.baroLocked760(), new Color(195, 110, 20), new Color(55, 58, 64));
            pillBaro.setText(f.baroLocked760() ? "BARO 760 LOCK" : "BARO LIVE");
            setPill(pillOb, t.overboost(), new Color(210, 42, 42), new Color(55, 58, 64));

            if (sim.scenario() != StiCarSimulator.Scenario.MANUAL_BENCH) {
                updatingSliders = true;
                sldRpm.setValue(clampInt((int) Math.round(f.plantRpm()), sldRpm));
                sldMap.setValue(clampInt((int) Math.round(f.plantMapKpa()), sldMap));
                sldIat.setValue(clampInt((int) Math.round(f.plantIatC()), sldIat));
                sldBaro.setValue(clampInt((int) Math.round(f.plantAmbientBaroKpa()), sldBaro));
                sldEth.setValue(clampInt((int) Math.round(f.plantEthanolPct()), sldEth));
                sldFpDiff.setValue(clampInt((int) Math.round(fpDiffPsi), sldFpDiff));
                updatingSliders = false;
            }
            scope.setHistory(sim.history(), sim.scenario(), sim.riControls().targetRpm());
        } catch (RuntimeException fault) {
            timer.stop();
            playBtn.setText("Play");
            auditBanner.setBackground(new Color(120, 25, 25));
            auditBanner.setText("SH-2E EMULATOR FAULT TRAPPED: " + fault.getMessage());
        }
    }

    private void showVeTableDialog() {
        float[] rpms = StiSdFlexPatch.defaultRpmAxis();
        float[] maps = StiSdFlexPatch.defaultMapAxisKpa();
        float[][] ve = StiSdFlexPatch.defaultVePct();
        String[] cols = new String[maps.length + 1];
        cols[0] = "RPM \\ kPa";
        for (int c = 0; c < maps.length; c++) cols[c + 1] = String.format(Locale.ROOT, "%.0f", maps[c]);
        Object[][] rows = new Object[rpms.length][cols.length];
        for (int r = 0; r < rpms.length; r++) {
            rows[r][0] = String.format(Locale.ROOT, "%.0f", rpms[r]);
            for (int c = 0; c < maps.length; c++) rows[r][c + 1] = String.format(Locale.ROOT, "%.1f", ve[r][c]);
        }
        JTable table = new JTable(new DefaultTableModel(rows, cols) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        });
        table.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JScrollPane sp = new JScrollPane(table);
        sp.setPreferredSize(new Dimension(960, 400));
        JOptionPane.showMessageDialog(this, sp,
                "Embedded 16×16 SH-2E Speed Density VE Table (%) — Seeded from " + StiSdFlexPatch.seedSource(),
                JOptionPane.PLAIN_MESSAGE);
    }

    private void exportPatchedRom() {
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new java.io.File(romId + "_v2_sd_flex_ipw_cut.bin"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path target = fc.getSelectedFile().toPath();
        try {
            Files.write(target, sim.patchedRom().image());
            JOptionPane.showMessageDialog(this,
                    "Exported checksum-verified 1 MiB v3 quad-hook patched ROM:\n" + target
                            + "\n\nIncludes: SD/Flex/FP hook + OEM Base IPW Flex/Cut + Flex Spark + Target Boost blend + 650 g/s MAF cap."
                            + "\n\nSAFETY REMINDER: Always read, SHA-256 verify, and archive your ECU's\n"
                            + "first clean 1 MiB stock ROM backup before ever flashing hardware.",
                    "Patched ROM Exported", JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Export failed: " + ex.getMessage(),
                    "Export Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static JPanel kpiCard(String title, JLabel val) {
        JPanel p = new JPanel(new BorderLayout(2, 2));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(60, 64, 72)), new EmptyBorder(4, 6, 4, 6)));
        JLabel t = new JLabel(title);
        t.setFont(t.getFont().deriveFont(Font.PLAIN, 10.5f));
        t.setForeground(new Color(165, 172, 185));
        p.add(t, BorderLayout.NORTH);
        p.add(val, BorderLayout.CENTER);
        return p;
    }

    private static JLabel kpiValue() {
        JLabel l = new JLabel("—");
        l.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));
        return l;
    }

    private static JLabel statusPill(String text) {
        JLabel l = new JLabel(text, SwingConstants.CENTER);
        l.setOpaque(true);
        l.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
        l.setForeground(Color.WHITE);
        l.setBorder(new EmptyBorder(4, 6, 4, 6));
        return l;
    }

    private static void setPill(JLabel pill, boolean active, Color on, Color off) {
        pill.setBackground(active ? on : off);
    }

    private static int clampInt(int v, JSlider s) {
        return Math.max(s.getMinimum(), Math.min(s.getMaximum(), v));
    }

    /** 4-pane dark-mode rolling telemetry oscilloscope including real OEM IPW, Base Timing & auto-zoomed RI chop. */
    private static final class ScopePanel extends JPanel {
        private List<StiCarSimulator.Frame> frames = List.of();
        private StiCarSimulator.Scenario scenario = StiCarSimulator.Scenario.LOG630_WOT_PULL;
        private double riTargetRpm = 1050.0;

        ScopePanel() {
            setBackground(new Color(18, 21, 27));
            setBorder(new TitledBorder("Full-Pipeline SH-2E Oscilloscope (Real OEM Load, IPW, Timing & Cut @ 20 Hz)"));
        }

        void setHistory(List<StiCarSimulator.Frame> history, StiCarSimulator.Scenario scenario, double riTargetRpm) {
            this.frames = history;
            this.scenario = scenario;
            this.riTargetRpm = riTargetRpm;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            int padL = 44, padR = 14, padT = 24, padB = 12, gap = 9;
            int paneH = Math.max(50, (h - padT - padB - gap * 3) / 4);
            int plotW = Math.max(80, w - padL - padR);
            boolean riMode = (scenario == StiCarSimulator.Scenario.ROTATIONAL_IDLE);

            // Pane 1: RPM & MAP (auto-zoomed in Rotational Idle so the 1015-1095 RPM chop & 70 kPa bypass fill the screen!)
            int y1 = padT;
            if (riMode) {
                drawPaneFrame(g, padL, y1, plotW, paneH,
                        "1. RI RPM Chop (cyan, 600–1900, green=target±25)  •  Bypass MAP (orange, 20–100 kPa)");
                drawRiCutBands(g, padL, y1, plotW, paneH, false);
                drawHLine(g, padL, y1, plotW, paneH, (riTargetRpm + 25.0 - 600.0) / 1300.0, new Color(75, 225, 130, 175));
                drawHLine(g, padL, y1, plotW, paneH, (riTargetRpm - 25.0 - 600.0) / 1300.0, new Color(75, 225, 130, 175));
                drawTrace(g, padL, y1, plotW, paneH, f -> (f.plantRpm() - 600.0) / 1300.0, new Color(75, 220, 245), 2.3f);
                drawTrace(g, padL, y1, plotW, paneH, f -> (f.ecu().mapKpa() - 20.0) / 80.0, new Color(255, 165, 55), 2.0f);
            } else {
                drawPaneFrame(g, padL, y1, plotW, paneH,
                        "1. RPM (cyan, 0–7500)  •  MAP kPa (orange, 0–350, dashed=335 overboost)");
                drawHLine(g, padL, y1, plotW, paneH, 335.0 / 350.0, new Color(210, 60, 60, 160));
                drawTrace(g, padL, y1, plotW, paneH, f -> f.plantRpm() / 7500.0, new Color(75, 220, 245), 2.0f);
                drawTrace(g, padL, y1, plotW, paneH, f -> f.ecu().mapKpa() / 350.0, new Color(255, 165, 55), 2.0f);
            }

            // Pane 2: SD Airflow & OEM Engine Load
            int y2 = y1 + paneH + gap;
            if (riMode) {
                drawPaneFrame(g, padL, y2, plotW, paneH,
                        "2. Bypass Airflow g/s (lime, 0–40 g/s)  •  OEM Load g/rev (yellow, 0–1.5)");
                drawTrace(g, padL, y2, plotW, paneH, f -> f.ecu().sdMafGps() / 40.0, new Color(115, 240, 120), 2.1f);
                drawTrace(g, padL, y2, plotW, paneH, f -> f.oemLoadGRev() / 1.5, new Color(245, 225, 85), 1.8f);
            } else {
                drawPaneFrame(g, padL, y2, plotW, paneH,
                        "2. SD Airflow g/s (lime, dashed=old 300g/s cap)  •  OEM Load g/rev (yellow, 0–6)");
                drawHLine(g, padL, y2, plotW, paneH, 300.0 / 550.0, new Color(240, 90, 90, 150));
                drawTrace(g, padL, y2, plotW, paneH, f -> f.ecu().sdMafGps() / 550.0, new Color(115, 240, 120), 2.1f);
                drawTrace(g, padL, y2, plotW, paneH, f -> f.oemLoadGRev() / 6.0, new Color(245, 225, 85), 1.8f);
            }

            // Pane 3: REAL OEM Final IPW (ms) & Real OEM Base Timing (°BTDC) + RI Cylinder Cut Bars (1-3-2-4)!
            int y3 = y2 + paneH + gap;
            if (riMode) {
                drawPaneFrame(g, padL, y3, plotW, paneH,
                        "3. RI Injection Pulse ms (pink, 0–4ms -> 0.00ms on cut!)  •  Amber Bars = 1-3-2-4 Cylinder Cuts");
                drawRiCutBands(g, padL, y3, plotW, paneH, true);
                drawTrace(g, padL, y3, plotW, paneH, f -> f.oemFinalIpwMs() / 4.0, new Color(255, 110, 210), 2.2f);
                drawTrace(g, padL, y3, plotW, paneH, f -> f.oemBaseTimingDeg() / 45.0, new Color(95, 215, 255), 1.7f);
            } else {
                drawPaneFrame(g, padL, y3, plotW, paneH,
                        "3. REAL OEM Final IPW ms (pink, 0–20ms, drops to 0 on cut!)  •  OEM Timing ° (aqua, 0–45°)");
                drawCutBands(g, padL, y3, plotW, paneH);
                drawTrace(g, padL, y3, plotW, paneH, f -> f.oemFinalIpwMs() / 20.0, new Color(255, 110, 210), 2.2f);
                drawTrace(g, padL, y3, plotW, paneH, f -> f.oemBaseTimingDeg() / 45.0, new Color(95, 215, 255), 1.8f);
            }

            // Pane 4: ECT + Diff FP + Ethanol in RI mode, or Diff FP + Baro + Ethanol in WOT/Road modes
            int y4 = y3 + paneH + gap;
            if (riMode) {
                drawPaneFrame(g, padL, y4, plotW, paneH,
                        "4. Coolant ECT °C (coral, 60–120°C, red=110°C cutoff)  •  Diff FP psi (magenta)  •  Ethanol % (green)");
                drawHLine(g, padL, y4, plotW, paneH, (110.0 - 60.0) / 60.0, new Color(235, 65, 65, 200));
                drawTrace(g, padL, y4, plotW, paneH, f -> (f.plantEctC() - 60.0) / 60.0, new Color(255, 115, 95), 2.2f);
                drawTrace(g, padL, y4, plotW, paneH, f -> (f.ecu().fpDiffKpa() * StiCarSimulator.PSI_PER_KPA) / 70.0, new Color(240, 105, 235), 1.7f);
                drawTrace(g, padL, y4, plotW, paneH, f -> f.ecu().ethanolPct() / 100.0, new Color(70, 210, 145), 1.6f);
            } else {
                drawPaneFrame(g, padL, y4, plotW, paneH,
                        "4. Diff FP psi (magenta, red=45 cut)  •  Eng Baro kPa (sky, 70–108)  •  Ethanol % (green)");
                drawCutBands(g, padL, y4, plotW, paneH);
                drawHLine(g, padL, y4, plotW, paneH, 45.0 / 70.0, new Color(235, 65, 65, 190));
                drawHLine(g, padL, y4, plotW, paneH, (101.325 - 70.0) / 38.0, new Color(235, 180, 60, 140));
                drawTrace(g, padL, y4, plotW, paneH, f -> (f.ecu().fpDiffKpa() * StiCarSimulator.PSI_PER_KPA) / 70.0, new Color(240, 105, 235), 2.0f);
                drawTrace(g, padL, y4, plotW, paneH, f -> (f.ecuEngineBaroKpa() - 70.0) / 38.0, new Color(100, 175, 255), 1.9f);
                drawTrace(g, padL, y4, plotW, paneH, f -> f.ecu().ethanolPct() / 100.0, new Color(70, 210, 145), 1.6f);
            }

            g.dispose();
        }

        private void drawRiCutBands(Graphics2D g, int x, int y, int w, int h, boolean labelCyls) {
            int n = frames.size();
            if (n < 2) return;
            int barW = Math.max(3, w / StiCarSimulator.HISTORY_LIMIT + 1);
            int lastLabelX = -100;
            g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 9));
            for (int i = 0; i < n; i++) {
                StiCarSimulator.Frame f = frames.get(i);
                if (f.ri() != null && f.ri().omitFuel()) {
                    int px = x + (i * w) / Math.max(1, StiCarSimulator.HISTORY_LIMIT - 1);
                    g.setColor(new Color(245, 155, 35, labelCyls ? 95 : 42));
                    g.fillRect(px, y + 15, barW, h - 16);
                    if (labelCyls && px - lastLabelX >= 14) {
                        g.setColor(new Color(255, 220, 120));
                        g.drawString("C" + f.riCylinder(), px - 2, y + 26);
                        lastLabelX = px;
                    }
                }
            }
        }

        private void drawCutBands(Graphics2D g, int x, int y, int w, int h) {
            int n = frames.size();
            if (n < 2) return;
            g.setColor(new Color(235, 45, 45, 60));
            for (int i = 0; i < n; i++) {
                if (frames.get(i).oemFuelCutByte() != 0) {
                    int px = x + (i * w) / Math.max(1, StiCarSimulator.HISTORY_LIMIT - 1);
                    g.fillRect(px, y, Math.max(2, w / StiCarSimulator.HISTORY_LIMIT + 1), h);
                }
            }
        }

        private void drawPaneFrame(Graphics2D g, int x, int y, int w, int h, String title) {
            g.setColor(new Color(24, 28, 36));
            g.fillRect(x, y, w, h);
            g.setColor(new Color(44, 50, 62));
            for (int i = 1; i < 4; i++) {
                int gy = y + (h * i) / 4;
                g.drawLine(x, gy, x + w, gy);
            }
            g.setColor(new Color(70, 78, 94));
            g.drawRect(x, y, w, h);
            g.setColor(new Color(210, 218, 232));
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
            g.drawString(title, x + 7, y + 13);
        }

        private void drawHLine(Graphics2D g, int x, int y, int w, int h, double norm, Color c) {
            int py = y + h - (int) Math.round(Math.max(0.0, Math.min(1.0, norm)) * (h - 16)) - 2;
            Stroke old = g.getStroke();
            g.setColor(c);
            g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{6f, 4f}, 0f));
            g.drawLine(x, py, x + w, py);
            g.setStroke(old);
        }

        private void drawTrace(Graphics2D g, int x, int y, int w, int h,
                               java.util.function.ToDoubleFunction<StiCarSimulator.Frame> fn, Color c, float width) {
            int n = frames.size();
            if (n < 2) return;
            g.setColor(c);
            g.setStroke(new BasicStroke(width));
            int prevX = -1, prevY = -1;
            int denom = Math.max(1, StiCarSimulator.HISTORY_LIMIT - 1);
            for (int i = 0; i < n; i++) {
                double v = Math.max(0.0, Math.min(1.0, fn.applyAsDouble(frames.get(i))));
                int px = x + (i * w) / denom;
                int py = y + h - (int) Math.round(v * (h - 18)) - 2;
                if (prevX >= 0) g.drawLine(prevX, prevY, px, py);
                prevX = px;
                prevY = py;
            }
        }
    }
}
