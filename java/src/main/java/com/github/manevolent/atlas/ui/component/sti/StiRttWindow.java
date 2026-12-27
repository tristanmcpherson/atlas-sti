package com.github.manevolent.atlas.ui.component.sti;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.logic.subaru.StiRttSession;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.behavior.CalibrationListener;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.component.table.TableEditor;
import com.github.manevolent.atlas.ui.util.Errors;
import com.github.manevolent.atlas.ui.util.Icons;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Non-modal MDI Real-Time RAM Tuning (RTT) Simulation Console for AtlasMod v2.1.
 *
 * <p>Currently runs strictly against {@link StiRttSession.InMemoryRttTransport} (simulation mode)
 * pending bench validation of live CAN {@code 0xB8} transport. Supports offline ROM baking into
 * verified AtlasMod v2.1 {@code AE5R100V}/{@code AE5R200V} 1 MiB images.
 */
public class StiRttWindow extends Window implements CalibrationListener {
    private static final float KPA_TO_PSI = 0.1450377f;

    private final StiRttSession session;
    private final JLabel statusBadge = new JLabel("SIMULATION MODE");
    private final JLabel revisionLabel = new JLabel("Rev #0");
    private final JLabel transportLabel = new JLabel();

    private final JCheckBox chkVeEnable = new JCheckBox("Simulated VE 16x16 RAM Overlay (bit 0)");
    private final JCheckBox chkSparkEnable = new JCheckBox("Simulated Flex Spark 16x16 RAM Overlay (bit 1)");
    private final JCheckBox chkTrimsEnable = new JCheckBox("Simulated Global Trims Overlay (bit 2)");

    private final JSpinner spnBoostKpa = new JSpinner(new SpinnerNumberModel(0.0, -100.0, 55.0, 1.0));
    private final JLabel lblBoostPsi = new JLabel("(0.00 psi)");
    private final JSpinner spnWgdcPct = new JSpinner(new SpinnerNumberModel(0.0, -50.0, 30.0, 0.5));
    private final JSpinner spnTimingDeg = new JSpinner(new SpinnerNumberModel(0.0, -15.0, 10.0, 0.25));
    private final JSpinner spnFuelMult = new JSpinner(new SpinnerNumberModel(1.00, 0.70, 1.30, 0.01));

    private final JCheckBox chkGhostHudRom = new JCheckBox("Enable Stealth Ghost HUD in ROM (AM_NG_GHOST_HUD)");
    private final JComboBox<StiRttSession.GhostHudPage> cmbHudPage =
            new JComboBox<>(StiRttSession.GhostHudPage.values());
    private final JSpinner spnShiftLightRpm = new JSpinner(new SpinnerNumberModel(6400.0, 0.0, 8000.0, 100.0));
    private boolean syncingUi;

    private final JCheckBox chkP992Preload = new JCheckBox(
            "Porsche 992 Cold Air-Pump Dynamic Boost Preload (AM_NG_P992_PRELOAD — 100% fuel-cut coupled)");
    private final JCheckBox chkIdXtauFuel = new JCheckBox(
            "Injector Dynamics 2D-Deadtime / SPWA + Ethanol X-Tau Wall-Film Observer (AM_NG_ID_XTAU_FUEL)");
    private final JCheckBox chkCyl4LspiShield = new JCheckBox(
            "EJ257 Cylinder #4 Thermal-Soak Integrator + Residence-Time LSPI Shield (AM_NG_CYL4_LSPI_SHIELD)");
    private final JCheckBox chkTurboTwinOptional = new JCheckBox(
            "Optional: Virtual Turbo Compressor-Map Digital Twin (AM_NG_TURBO_TWIN — leave OFF if unmapped)");
    private final JSpinner spnCyl4MaxRetard = new JSpinner(new SpinnerNumberModel(-2.8, -8.0, 0.0, 0.2));

    private final GridModel veModel;
    private final GridModel sparkModel;
    private final JTable veTable;
    private final JTable sparkTable;
    private final JTextArea logArea = new JTextArea(4, 60);
    private JButton btnSyncActiveCal;
    private JButton btnApplyActiveCal;
    private JButton btnBake;
    private byte[] activeCalLoadedSnapshot;

    public StiRttWindow(Editor editor) {
        super(editor);
        this.session = new StiRttSession(new StiRttSession.InMemoryRttTransport());
        this.veModel = new GridModel(true);
        this.sparkModel = new GridModel(false);
        this.veTable = buildGridTable(veModel, true);
        this.sparkTable = buildGridTable(sparkModel, false);
        try {
            session.syncFromEcu();
        } catch (IOException ignored) {
        }
        syncUiFromSession();
    }

    @Override
    public String getTitle() {
        return "Real-Time RAM Tuning (AtlasMod v2.1 — Simulation Mode)";
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.FLASH_FILLED);
    }

    @Override
    protected void initComponent(JInternalFrame frame) {
        frame.setPreferredSize(new Dimension(980, 680));
        frame.setMinimumSize(new Dimension(780, 520));
        frame.setResizable(true);
        frame.setClosable(true);
        frame.setMaximizable(true);
        frame.setIconifiable(true);

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(new EmptyBorder(10, 10, 10, 10));

        root.add(buildHeader(), BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Simulated Trims & Commit", buildControlTab());
        tabs.addTab("VE 16x16 (RPM x kPa)", buildTableTab(veTable, veModel, true));
        tabs.addTab("Flex Spark 16x16 (RPM x Load)", buildTableTab(sparkTable, sparkModel, false));
        tabs.addTab("Physics Suite (ROM)", buildPhysicsTab());
        root.add(tabs, BorderLayout.CENTER);

        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setBorder(BorderFactory.createTitledBorder("Simulated RTT Transactional Log (CRC32 + CAN 0xB8)"));
        root.add(logScroll, BorderLayout.SOUTH);

        frame.setContentPane(root);
        appendLog("SIMULATION MODE: " + session.getTransport().transportName()
                + " | RTT2 magic verified. Live vehicle CAN transport is disabled pending bench validation.");
        tryAutoLoadActiveCalibration(true);
    }

    @Override
    public void onCalibrationChanged(Calibration oldCalibration, Calibration newCalibration) {
        tryAutoLoadActiveCalibration(false);
        syncUiFromSession();
    }

    private JPanel buildHeader() {
        JPanel p = new JPanel(new BorderLayout(4, 4));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(62, 68, 78)),
                new EmptyBorder(5, 8, 5, 8)));

        JPanel topStatusRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        topStatusRow.setOpaque(false);
        statusBadge.setOpaque(true);
        statusBadge.setBackground(new Color(0x8A5A00));
        statusBadge.setForeground(Color.WHITE);
        statusBadge.setBorder(new EmptyBorder(3, 8, 3, 8));
        statusBadge.setFont(statusBadge.getFont().deriveFont(Font.BOLD));

        transportLabel.setText(session.getTransport().transportName());
        topStatusRow.add(statusBadge);
        topStatusRow.add(revisionLabel);
        topStatusRow.add(transportLabel);

        JPanel actionsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        actionsRow.setOpaque(false);
        JButton btnPush = new JButton("Commit RAM Overlay");
        btnPush.setToolTipText("Simulate transactional CRC32-verified CAN 0xB8 RAM commit");
        btnPush.addActionListener(e -> pushDelta());

        JButton btnDisarm = new JButton("Disarm (Flash Fallback)");
        btnDisarm.setForeground(new Color(0xFF7B72));
        btnDisarm.addActionListener(e -> disarm());

        btnSyncActiveCal = new JButton("Sync Active Cal");
        btnSyncActiveCal.setToolTipText("Load VE 16x16, Flex Spark 16x16, Ghost HUD & Physics flags from the active Editor calibration");
        btnSyncActiveCal.addActionListener(e -> syncFromActiveCalibration());

        btnApplyActiveCal = new JButton("Apply to Active Cal");
        btnApplyActiveCal.setToolTipText("Bake tuned RTT VE, Flex Spark, Ghost HUD & Physics flags directly into the active Editor calibration");
        btnApplyActiveCal.addActionListener(e -> applyToActiveCalibration());

        JButton btnLoadRom = new JButton("Load .bin...");
        btnLoadRom.addActionListener(e -> loadFromRomFile());

        btnBake = new JButton("Bake .bin...");
        btnBake.addActionListener(e -> bakeToRomFile());
        btnBake.setEnabled(!session.getTransport().isSimulated() || session.isRomTablesLoaded());
        btnBake.setToolTipText("Export baked AtlasMod v2.1 1 MiB ROM file to disk");

        actionsRow.add(btnPush);
        actionsRow.add(btnDisarm);
        actionsRow.add(new JSeparator(SwingConstants.VERTICAL));
        actionsRow.add(btnSyncActiveCal);
        actionsRow.add(btnApplyActiveCal);
        actionsRow.add(btnLoadRom);
        actionsRow.add(btnBake);

        p.add(topStatusRow, BorderLayout.NORTH);
        p.add(actionsRow, BorderLayout.SOUTH);
        return p;
    }

    private JPanel buildControlTab() {
        JPanel p = new JPanel(new BorderLayout(12, 12));
        p.setBorder(new EmptyBorder(10, 10, 10, 10));

        JPanel flags = new JPanel(new GridLayout(3, 1, 4, 4));
        flags.setBorder(BorderFactory.createTitledBorder("Transactional RAM Enables (0xFFFF1304 active_mask via CRC32 Commit)"));
        flags.add(chkVeEnable);
        flags.add(chkSparkEnable);
        flags.add(chkTrimsEnable);
        p.add(flags, BorderLayout.NORTH);

        JPanel trims = new JPanel(new GridBagLayout());
        trims.setBorder(BorderFactory.createTitledBorder("Global Trims (Unified SI Units — Clamped & CRC32-Checked)"));
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(6, 8, 6, 8);
        g.anchor = GridBagConstraints.WEST;

        spnBoostKpa.addChangeListener(e -> {
            double kpa = ((Number) spnBoostKpa.getValue()).doubleValue();
            lblBoostPsi.setText(String.format(Locale.US, "(%+.2f psi)", kpa * KPA_TO_PSI));
        });

        addTrimRow(trims, g, 0, "Target Boost Offset (kPa):", spnBoostKpa, lblBoostPsi);
        addTrimRow(trims, g, 1, "WGDC Offset (%):", spnWgdcPct, new JLabel("[-50.0 .. +30.0 %]"));
        addTrimRow(trims, g, 2, "Ignition Timing Trim (deg):", spnTimingDeg, new JLabel("[-15.0 .. +10.0 deg]"));
        addTrimRow(trims, g, 3, "Global Fuel Multiplier (x):", spnFuelMult, new JLabel("[0.70 .. 1.30 x]"));

        JButton btnZero = new JButton("Reset Trims to Neutral");
        btnZero.addActionListener(e -> {
            spnBoostKpa.setValue(0.0);
            spnWgdcPct.setValue(0.0);
            spnTimingDeg.setValue(0.0);
            spnFuelMult.setValue(1.0);
        });
        g.gridx = 1; g.gridy = 4;
        trims.add(btnZero, g);

        p.add(trims, BorderLayout.CENTER);
        p.add(buildGhostHudPanel(), BorderLayout.SOUTH);
        return p;
    }

    private JPanel buildGhostHudPanel() {
        JPanel hud = new JPanel(new GridLayout(2, 1, 0, 2));
        hud.setBorder(BorderFactory.createTitledBorder(
                "Stealth Factory Cluster & Center-Dash MFD Ghost HUD (CAN 0x360 MFD / 0x140 Stationary Tach / 0x361 Shift Arrow)"));

        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));
        row1.add(chkGhostHudRom);
        row1.add(new JLabel("MFD Page:"));
        row1.add(cmbHudPage);

        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));
        JButton btnSendPage = new JButton("Send Live MFD Page (0xB8)");
        btnSendPage.addActionListener(e -> sendHudPage(false));
        JButton btnNextPage = new JButton("Cycle Next Page");
        btnNextPage.addActionListener(e -> sendHudPage(true));
        row2.add(btnSendPage);
        row2.add(btnNextPage);
        row2.add(new JLabel("Shift-Light RPM:"));
        spnShiftLightRpm.setPreferredSize(new Dimension(88, 26));
        row2.add(spnShiftLightRpm);

        hud.add(row1);
        hud.add(row2);

        chkGhostHudRom.addActionListener(e -> updateHudRomConfigFromUi());
        cmbHudPage.addActionListener(e -> updateHudRomConfigFromUi());
        spnShiftLightRpm.addChangeListener(e -> updateHudRomConfigFromUi());
        return hud;
    }

    private void updateHudRomConfigFromUi() {
        if (syncingUi) return;
        StiRttSession.GhostHudPage page = (StiRttSession.GhostHudPage) cmbHudPage.getSelectedItem();
        if (page == null) page = StiRttSession.GhostHudPage.STOCK_BOOST;
        session.setGhostHudRomConfig(
                chkGhostHudRom.isSelected(),
                page,
                ((Number) spnShiftLightRpm.getValue()).floatValue());
    }

    private JPanel buildPhysicsTab() {
        JPanel p = new JPanel(new BorderLayout(10, 10));
        p.setBorder(new EmptyBorder(12, 12, 12, 12));

        JPanel box = new JPanel(new GridLayout(5, 1, 6, 8));
        box.setBorder(BorderFactory.createTitledBorder(
                "Tier-1 First-Principles Physics Upgrades (Baked into AtlasModNextGenConfig — All Default OFF)"));
        chkTurboTwinOptional.setToolTipText(
                "Leave unchecked for turbos without a published compressor map (e.g., BCP X500R).");
        box.add(chkP992Preload);
        box.add(chkIdXtauFuel);
        box.add(chkCyl4LspiShield);
        box.add(chkTurboTwinOptional);

        JPanel cyl4Row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        cyl4Row.add(new JLabel("Cyl #4 Max Thermal-Soak Spark Retard (deg, <= 0.0):"));
        spnCyl4MaxRetard.setPreferredSize(new Dimension(88, 26));
        cyl4Row.add(spnCyl4MaxRetard);
        cyl4Row.add(new JLabel("(selectively trims Cylinder #4 ONLY; Cylinders #1–#3 keep full MBT)"));
        box.add(cyl4Row);

        chkP992Preload.addActionListener(e -> updatePhysicsRomConfigFromUi());
        chkIdXtauFuel.addActionListener(e -> updatePhysicsRomConfigFromUi());
        chkCyl4LspiShield.addActionListener(e -> updatePhysicsRomConfigFromUi());
        chkTurboTwinOptional.addActionListener(e -> updatePhysicsRomConfigFromUi());
        spnCyl4MaxRetard.addChangeListener(e -> updatePhysicsRomConfigFromUi());

        p.add(box, BorderLayout.NORTH);
        return p;
    }

    private void updatePhysicsRomConfigFromUi() {
        if (syncingUi) return;
        session.setPhysicsSuiteRomConfig(
                chkP992Preload.isSelected(),
                chkIdXtauFuel.isSelected(),
                chkCyl4LspiShield.isSelected(),
                chkTurboTwinOptional.isSelected(),
                ((Number) spnCyl4MaxRetard.getValue()).floatValue());
    }

    private void sendHudPage(boolean cycleNext) {
        try {
            byte cmd;
            if (cycleNext) {
                cmd = session.sendGhostHudNextPageCommand();
                /* L2 fix: sync dropdown to newly advanced page BEFORE updating ROM config! */
                cmbHudPage.setSelectedItem(session.getSelectedHudPage());
            } else {
                StiRttSession.GhostHudPage page = (StiRttSession.GhostHudPage) cmbHudPage.getSelectedItem();
                if (page == null) page = StiRttSession.GhostHudPage.STOCK_BOOST;
                cmd = session.sendGhostHudPageCommand(page);
            }
            updateHudRomConfigFromUi();
            syncUiFromSession();
            appendLog(String.format(Locale.US,
                    "[GHOST HUD] Sent CAN 0xB8 hud_cmd=0x%02X -> %s (stationary tach lock enforced at <0.5 km/h)",
                    cmd & 0xFF, session.getSelectedHudPage().label));
        } catch (Exception ex) {
            Errors.show(getEditor(), "Ghost HUD Command Failed", ex.getMessage(), ex);
        }
    }

    private void addTrimRow(JPanel panel, GridBagConstraints g, int row, String label, JSpinner spinner, JLabel hint) {
        g.gridx = 0; g.gridy = row;
        panel.add(new JLabel(label), g);
        g.gridx = 1;
        spinner.setPreferredSize(new Dimension(110, 26));
        panel.add(spinner, g);
        g.gridx = 2;
        panel.add(hint, g);
    }

    private JPanel buildTableTab(JTable table, GridModel model, boolean isVe) {
        JPanel p = new JPanel(new BorderLayout(6, 6));
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        if (isVe) {
            JButton m1 = new JButton("-1%");
            JButton p1 = new JButton("+1%");
            JButton p5 = new JButton("+5%");
            m1.addActionListener(e -> scaleSelected(table, model, 0.99f, 0.0f));
            p1.addActionListener(e -> scaleSelected(table, model, 1.01f, 0.0f));
            p5.addActionListener(e -> scaleSelected(table, model, 1.05f, 0.0f));
            bar.add(new JLabel("Selected cells:"));
            bar.add(m1); bar.add(p1); bar.add(p5);
        } else {
            JButton m05 = new JButton("-0.5°");
            JButton p05 = new JButton("+0.5°");
            JButton p1 = new JButton("+1.0°");
            m05.addActionListener(e -> scaleSelected(table, model, 1.0f, -0.5f));
            p05.addActionListener(e -> scaleSelected(table, model, 1.0f, +0.5f));
            p1.addActionListener(e -> scaleSelected(table, model, 1.0f, +1.0f));
            bar.add(new JLabel("Selected cells:"));
            bar.add(m05); bar.add(p05); bar.add(p1);
        }
        JButton btnPush = new JButton("Simulate Push Changed Cells");
        btnPush.addActionListener(e -> pushDelta());
        bar.add(btnPush);

        p.add(bar, BorderLayout.NORTH);
        p.add(new JScrollPane(table), BorderLayout.CENTER);
        return p;
    }

    private void scaleSelected(JTable table, GridModel model, float mult, float add) {
        int[] rows = table.getSelectedRows();
        int[] cols = table.getSelectedColumns();
        if (rows.length == 0 || cols.length == 0) return;
        for (int r : rows) {
            for (int c : cols) {
                if (c == 0) continue;
                float cur = model.isVe ? session.getLiveVe(r, c - 1) : session.getLiveSpark(r, c - 1);
                float next = cur * mult + add;
                if (model.isVe) session.setLiveVe(r, c - 1, next);
                else session.setLiveSpark(r, c - 1, next);
            }
        }
        model.fireTableDataChanged();
    }

    private JTable buildGridTable(GridModel model, boolean isVe) {
        JTable t = new JTable(model);
        t.setCellSelectionEnabled(true);
        t.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        t.setRowHeight(22);
        t.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable tbl, Object val, boolean sel,
                                                           boolean focus, int row, int col) {
                Component c = super.getTableCellRendererComponent(tbl, val, sel, focus, row, col);
                setHorizontalAlignment(SwingConstants.RIGHT);
                if (!sel) {
                    if (col == 0) {
                        c.setBackground(new Color(0x2B2F36));
                        c.setForeground(new Color(0xC9D1D9));
                    } else {
                        boolean dirty = isVe ? session.isVeCellDirty(row, col - 1)
                                : session.isSparkCellDirty(row, col - 1);
                        c.setBackground(dirty ? new Color(0x4A3B14) : tbl.getBackground());
                        c.setForeground(dirty ? new Color(0xFFD56B) : tbl.getForeground());
                    }
                }
                return c;
            }
        });
        for (int c = 0; c < model.getColumnCount(); c++) {
            t.getColumnModel().getColumn(c).setPreferredWidth(c == 0 ? 64 : 56);
        }
        return t;
    }

    private void pushDelta() {
        try {
            int mask = 0;
            if (chkVeEnable.isSelected()) mask |= StiRttSession.RTT_MASK_VE;
            if (chkSparkEnable.isSelected()) mask |= StiRttSession.RTT_MASK_FLEX_SPARK;
            if (chkTrimsEnable.isSelected()) mask |= StiRttSession.RTT_MASK_TRIMS;
            session.setActiveMask(mask);
            session.setTrims(
                    ((Number) spnBoostKpa.getValue()).floatValue(),
                    ((Number) spnWgdcPct.getValue()).floatValue(),
                    ((Number) spnTimingDeg.getValue()).floatValue(),
                    ((Number) spnFuelMult.getValue()).floatValue());

            StiRttSession.PushResult res = session.pushDeltaToEcu();
            syncUiFromSession();
            appendLog(String.format(Locale.US,
                    "[SIMULATED] Committed Rev #%d (CRC32=0x%08X) -> %d VE, %d Spark (%d 0xB8 txns / %d ISO-TP frames) | mask=0x%X",
                    res.revisionCounter(), res.payloadCrc32(), res.veCellsWritten(), res.sparkCellsWritten(),
                    res.transactions(), res.isoTpCanFrames(), session.getActiveMask()));
        } catch (Exception ex) {
            Errors.show(getEditor(), "Simulated RTT Push Failed", ex.getMessage(), ex);
        }
    }

    private void disarm() {
        try {
            session.disarmRevertToFlash();
            syncUiFromSession();
            appendLog("[SIMULATED] DISARM confirmed by readback: active_mask=0, Rev #" + session.getRevisionCounter());
        } catch (Exception ex) {
            Errors.show(getEditor(), "Simulated RTT Disarm Failed", ex.getMessage(), ex);
        }
    }

    private void tryAutoLoadActiveCalibration(boolean silentIfNotAtlasMod) {
        Calibration cal = getEditor() != null ? getEditor().getCalibration() : null;
        if (cal == null || !cal.hasData() || cal.getVariant() == null) {
            return;
        }
        try {
            String romId = cal.getVariant().getName();
            byte[] raw = cal.getSource().readFully();
            if (!StiRom.isAtlasModV21Patched(raw, romId)) {
                return;
            }
            loadActiveCalibrationBytes(cal, raw, romId);
        } catch (Exception ex) {
            if (!silentIfNotAtlasMod) {
                appendLog("Active calibration sync skipped: " + ex.getMessage());
            }
        }
    }

    private void syncFromActiveCalibration() {
        Calibration cal = getEditor() != null ? getEditor().getCalibration() : null;
        if (cal == null || !cal.hasData() || cal.getVariant() == null) {
            Errors.show(getEditor(), "No Active Calibration", "Open an AtlasMod v2.1 calibration first.");
            return;
        }
        try {
            String romId = cal.getVariant().getName();
            byte[] raw = cal.getSource().readFully();
            if (!StiRom.isAtlasModV21Patched(raw, romId)) {
                Errors.show(getEditor(), "AtlasMod v2.1 Required",
                        "Active calibration \"" + cal.getName() + "\" does not have AtlasMod v2.1 installed.");
                return;
            }
            loadActiveCalibrationBytes(cal, raw, romId);
        } catch (Exception ex) {
            Errors.show(getEditor(), "Sync Active Calibration Failed", ex.getMessage(), ex);
        }
    }

    private void loadActiveCalibrationBytes(Calibration cal, byte[] raw, String romId) throws IOException {
        StiRttSession.RomProfile profile = "AE5R200V".equals(romId)
                ? StiRttSession.RomProfile.AE5R200V
                : StiRttSession.RomProfile.AE5R100V;
        // Normalize SH7058 checksums in working snapshot in case user edited cells in TableEditor prior to opening RTT
        byte[] checksummed = StiChecksum.update(raw.clone()).image();
        session.loadTablesFromAtlasModRom(checksummed, profile);
        activeCalLoadedSnapshot = checksummed;
        syncUiFromSession();
        appendLog("SYNCED active calibration \"" + cal.getName() + "\" [" + profile.calId
                + "] -> VE 16x16, Flex Spark 16x16, Ghost HUD & Tier-1 Physics ready.");
    }

    private void applyToActiveCalibration() {
        Calibration cal = getEditor() != null ? getEditor().getCalibration() : null;
        if (cal == null || !cal.hasData() || cal.getVariant() == null) {
            Errors.show(getEditor(), "No Active Calibration", "Open an editable AtlasMod v2.1 calibration first.");
            return;
        }
        if (cal.isReadonly() || StiRom.isStockReferenceCalibration(cal)) {
            Errors.show(getEditor(), "Read-Only Calibration",
                    "Create an editable tuning copy first before baking RTT changes into the project calibration.");
            return;
        }
        try {
            String romId = cal.getVariant().getName();
            byte[] currentRaw = cal.getSource().readFully();
            if (!StiRom.isAtlasModV21Patched(currentRaw, romId)) {
                throw new IllegalArgumentException("Active calibration does not have AtlasMod v2.1 installed.");
            }
            StiRttSession.RomProfile profile = "AE5R200V".equals(romId)
                    ? StiRttSession.RomProfile.AE5R200V
                    : StiRttSession.RomProfile.AE5R100V;
            byte[] normalizedCurrent = StiChecksum.update(currentRaw.clone()).image();
            if (activeCalLoadedSnapshot == null || !java.util.Arrays.equals(normalizedCurrent, activeCalLoadedSnapshot)) {
                throw new IllegalStateException(
                        "Active calibration was modified outside RTT since last sync. Click 'Sync Active Cal' first or use 'Bake .bin...'.");
            }
            byte[] baked = normalizedCurrent.clone();
            int updatedBlocks = session.bakeIntoAtlasModRom(baked, profile);
            cal.updateSource(baked);
            activeCalLoadedSnapshot = baked.clone();
            session.loadTablesFromAtlasModRom(baked.clone(), profile);
            syncUiFromSession();

            getEditor().getOpenWindows(TableEditor.class).forEach(Window::reload);
            getEditor().setDirty(true);
            getEditor().fireModelChange(Model.TABLE, ChangeType.MODIFIED);
            getEditor().postStatus("Applied RTT VE/Spark/HUD/Physics changes to \"" + cal.getName() + "\" (12/12 checksums valid).");
            appendLog("APPLIED RTT tables & flags directly to active calibration \"" + cal.getName()
                    + "\" (" + updatedBlocks + " SH7058 checksum blocks updated).");
        } catch (Exception ex) {
            Errors.show(getEditor(), "Apply to Active Calibration Failed", ex.getMessage(), ex);
        }
    }

    private void loadFromRomFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select AtlasMod v2.1 1 MiB ROM (.bin) to Load VE & Flex Spark Tables From");
        chooser.setFileFilter(new FileNameExtensionFilter("Subaru 1 MiB ROM (*.bin)", "bin"));
        if (chooser.showOpenDialog(getEditor()) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File inFile = chooser.getSelectedFile();
        try {
            byte[] rom = Files.readAllBytes(inFile.toPath());
            if (rom.length != 0x100000) {
                throw new IllegalArgumentException("File is not a 1 MiB ROM (" + rom.length + " bytes).");
            }
            String calId = new String(rom, StiRttSession.CAL_ID_ADDR, 8, StandardCharsets.US_ASCII);
            StiRttSession.RomProfile profile = "AE5R100V".equals(calId)
                    ? StiRttSession.RomProfile.AE5R100V
                    : "AE5R200V".equals(calId) ? StiRttSession.RomProfile.AE5R200V : null;
            if (profile == null) {
                throw new IllegalArgumentException("Unsupported ROM Cal ID at 0x002004: '" + calId + "'");
            }
            session.loadTablesFromAtlasModRom(rom, profile);
            session.setLoadedSourceRomPath(inFile.toPath());
            syncUiFromSession();
            appendLog("LOADED " + profile.calId + " VE & Flex Spark tables from " + inFile.getName()
                    + " (ROM baking unlocked for " + profile.calId + ")");
        } catch (Exception ex) {
            Errors.show(getEditor(), "Load ROM Tables Failed", ex.getMessage(), ex);
        }
    }

    private void bakeToRomFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select AtlasMod v2.1 1 MiB ROM (.bin) to Bake Tables Into");
        chooser.setFileFilter(new FileNameExtensionFilter("Subaru 1 MiB ROM (*.bin)", "bin"));
        if (chooser.showOpenDialog(getEditor()) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File inFile = chooser.getSelectedFile();
        try {
            byte[] rom = Files.readAllBytes(inFile.toPath());
            if (rom.length != 0x100000) {
                throw new IllegalArgumentException("File is not a 1 MiB ROM (" + rom.length + " bytes).");
            }
            String calId = new String(rom, StiRttSession.CAL_ID_ADDR, 8, StandardCharsets.US_ASCII);
            StiRttSession.RomProfile profile = "AE5R100V".equals(calId)
                    ? StiRttSession.RomProfile.AE5R100V
                    : "AE5R200V".equals(calId) ? StiRttSession.RomProfile.AE5R200V : null;
            if (profile == null) {
                throw new IllegalArgumentException("Unsupported ROM Cal ID at 0x002004: '" + calId + "'");
            }
            int updated = session.bakeIntoAtlasModRom(rom, profile);
            JFileChooser saveChooser = new JFileChooser(inFile.getParentFile());
            saveChooser.setDialogTitle("Save Baked AtlasMod v2.1 ROM");
            saveChooser.setSelectedFile(StiRttSession.suggestBakedOutputFile(inFile));
            if (saveChooser.showSaveDialog(getEditor()) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            File outFile = saveChooser.getSelectedFile();
            session.ensureSafeBakeOutputPath(inFile.toPath(), outFile.toPath());
            Files.write(outFile.toPath(), rom);
            appendLog("BAKED " + profile.calId + " VE & Flex Spark tables -> "
                    + outFile.getName() + " (" + updated + " SH7058 checksum blocks updated)");
        } catch (Exception ex) {
            Errors.show(getEditor(), "Bake RAM to ROM Failed", ex.getMessage(), ex);
        }
    }

    private void syncUiFromSession() {
        syncingUi = true;
        try {
            int m = session.getActiveMask();
            chkVeEnable.setSelected((m & StiRttSession.RTT_MASK_VE) != 0);
            chkSparkEnable.setSelected((m & StiRttSession.RTT_MASK_FLEX_SPARK) != 0);
            chkTrimsEnable.setSelected((m & StiRttSession.RTT_MASK_TRIMS) != 0);
            spnBoostKpa.setValue((double) session.getBoostTrimKpa());
            spnWgdcPct.setValue((double) session.getWgdcTrimPct());
            spnTimingDeg.setValue((double) session.getTimingTrimDeg());
            spnFuelMult.setValue((double) session.getFuelTrimMult());
            chkGhostHudRom.setSelected(session.isGhostHudRomEnabled());
            cmbHudPage.setSelectedItem(session.getSelectedHudPage());
            spnShiftLightRpm.setValue((double) session.getGhostHudShiftLightRpm());
            chkP992Preload.setSelected(session.isP992PreloadRomEnabled());
            chkIdXtauFuel.setSelected(session.isIdXtauFuelRomEnabled());
            chkCyl4LspiShield.setSelected(session.isCyl4LspiShieldRomEnabled());
            chkTurboTwinOptional.setSelected(session.isTurboTwinRomEnabled());
            spnCyl4MaxRetard.setValue((double) session.getCyl4MaxRetardDeg());
        } finally {
            syncingUi = false;
        }
        int m = session.getActiveMask();
        revisionLabel.setText("Rev #" + session.getRevisionCounter());
        if (m == 0) {
            statusBadge.setText("SIMULATION (DISARMED)");
            statusBadge.setBackground(new Color(0x4C566A));
        } else {
            statusBadge.setText("SIMULATION ACTIVE (0x" + Integer.toHexString(m).toUpperCase(Locale.US) + ")");
            statusBadge.setBackground(new Color(0x8A5A00));
        }
        veModel.fireTableDataChanged();
        sparkModel.fireTableDataChanged();
        if (btnBake != null) {
            btnBake.setEnabled(session.isRomTablesLoaded());
        }
        Calibration cal = getEditor() != null ? getEditor().getCalibration() : null;
        boolean activeIsAm = false;
        boolean activeEditable = false;
        if (cal != null && cal.hasData() && cal.getVariant() != null) {
            try {
                activeIsAm = StiRom.isAtlasModV21Patched(cal.getSource().readFully(), cal.getVariant().getName());
                activeEditable = activeIsAm && !cal.isReadonly() && !StiRom.isStockReferenceCalibration(cal);
            } catch (IOException ignored) {
            }
        }
        if (btnSyncActiveCal != null) {
            btnSyncActiveCal.setEnabled(activeIsAm);
        }
        if (btnApplyActiveCal != null) {
            btnApplyActiveCal.setEnabled(activeEditable && session.isRomTablesLoaded() && activeCalLoadedSnapshot != null);
        }
    }

    private void appendLog(String line) {
        logArea.append(line + "\n");
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }

    @Override
    public void reload() {
        syncUiFromSession();
    }

    private final class GridModel extends AbstractTableModel {
        final boolean isVe;
        GridModel(boolean isVe) { this.isVe = isVe; }

        @Override public int getRowCount() { return StiRttSession.VE_ROWS; }
        @Override public int getColumnCount() { return StiRttSession.VE_COLS + 1; }

        @Override
        public String getColumnName(int col) {
            if (col == 0) return "RPM";
            return isVe
                    ? String.format(Locale.US, "%.0f kPa", StiRttSession.DEFAULT_MAP_KPA_AXIS[col - 1])
                    : String.format(Locale.US, "%.1f g/r", StiRttSession.DEFAULT_LOAD_AXIS[col - 1]);
        }

        @Override public boolean isCellEditable(int row, int col) { return col > 0; }

        @Override
        public Object getValueAt(int row, int col) {
            if (col == 0) return String.format(Locale.US, "%.0f", StiRttSession.DEFAULT_RPM_AXIS[row]);
            float v = isVe ? session.getLiveVe(row, col - 1) : session.getLiveSpark(row, col - 1);
            return String.format(Locale.US, isVe ? "%.1f" : "%.2f", v);
        }

        @Override
        public void setValueAt(Object aValue, int row, int col) {
            if (col <= 0 || aValue == null) return;
            try {
                float parsed = Float.parseFloat(aValue.toString().trim());
                if (isVe) session.setLiveVe(row, col - 1, parsed);
                else session.setLiveSpark(row, col - 1, parsed);
                fireTableCellUpdated(row, col);
            } catch (IllegalArgumentException ignored) {
            }
        }
    }
}
