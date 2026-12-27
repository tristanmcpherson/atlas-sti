package com.github.manevolent.atlas.ui.component.sti;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiCustomPresets;
import com.github.manevolent.atlas.logic.subaru.StiPatchCatalog;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.logic.subaru.StiRttSession;
import com.github.manevolent.atlas.logic.subaru.StiSdFlexPatch;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.behavior.CalibrationListener;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.behavior.ModelChangeListener;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.util.Errors;
import com.github.manevolent.atlas.ui.util.Icons;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.IOException;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;

/**
 * Non-modal MDI workspace for managing versioned SH-2E firmware patches (SDF3),
 * human-readable feature bitmask flags, quick patch/stock scalars, and multi-table conversion presets.
 */
public class StiPatchManagerWindow extends Window implements CalibrationListener, ModelChangeListener {
    private static final float MMHG_TO_PSI_MULT = 0.01933677f;
    private static final float MMHG_TO_PSI_OFFSET = -14.6959452f;

    private final JTabbedPane tabs = new JTabbedPane();

    // Header
    private final JLabel calTitleLabel = new JLabel();
    private final JLabel modeBadge = badge("—");
    private final JLabel checksumBadge = badge("—");
    private final JButton createCopyBtn = new JButton("Create Editable Copy...");

    // Tab 1: Binary Patches
    private final TitledBorder patchInfoBorder = new TitledBorder(
            "SH-2E Firmware Patch Status (2015 USDM WRX STI — AE5R100V / AE5R200V)");
    private final JLabel patchStatusBadge = badge("—");
    private final JLabel patchSummaryLabel = new JLabel();
    private final JLabel patchFlashLabel = new JLabel();
    private final JLabel patchRamLabel = new JLabel();
    private final JTextArea sideEffectsArea = new JTextArea(4, 60);
    private final DefaultTableModel hooksModel = nonEditableModel(
            "Hook / Region", "Pointer / Addr", "Stock Target", "Patched Target", "Current ROM", "Bytes", "State", "Purpose");
    private final JButton installPatchBtn = new JButton("Install SDF3 v3 Patch");
    private final JButton revertPatchBtn = new JButton("Revert SDF3 to Stock");
    private final JButton openRttFromPatchTabBtn = new JButton("Open Real-Time RAM Tuning...");

    // Tab 2: Features & Quick Settings (CardLayout switches between AtlasMod v2.1 and Legacy SDF3!)
    private final CardLayout featureCardLayout = new CardLayout();
    private final JPanel featureModeCards = new JPanel(featureCardLayout);
    private final Map<StiPatchCatalog.AtlasModCoreFlag, JCheckBox> amCoreChecks =
            new EnumMap<>(StiPatchCatalog.AtlasModCoreFlag.class);
    private final Map<StiPatchCatalog.AtlasModNextGenFlag, JCheckBox> amNgChecks =
            new EnumMap<>(StiPatchCatalog.AtlasModNextGenFlag.class);
    private final JLabel amMaskReadout = new JLabel("Core=0x00000 | NextGen=0x000");
    private final JButton applyAtlasModFlagsBtn = new JButton("Save AtlasMod v2.1 Feature Flags");
    private final JButton openAmVeBtn = new JButton("Open VE 16x16");
    private final JButton openAmSparkBtn = new JButton("Open Flex Spark 16x16");
    private final JButton openAmRttBtn = new JButton("Open RTT Console...");

    private final Map<StiPatchCatalog.FeatureFlag, JCheckBox> flagChecks =
            new EnumMap<>(StiPatchCatalog.FeatureFlag.class);
    private final JLabel bitmaskReadout = new JLabel("0x00 (0)");
    private final JLabel doubleFlexWarning = new JLabel(
            "WARNING: Both Bit 0 (MAF/SD) and Bit 1 (OEM IPW) are checked — this doubles flex fueling!");
    private final JButton applyFlagsBtn = new JButton("Apply Feature Flags");
    private final JButton openVeBtn = new JButton("Open VE 16x16");
    private final JButton openSparkBtn = new JButton("Open Flex Spark 16x16");

    private final JSpinner spnE10Cap = floatSpinner(20.0, 0.0, 45.0, 0.5);
    private final JSpinner spnE80Cap = floatSpinner(32.0, 0.0, 50.0, 0.5);
    private final JSpinner spnCutBoost = floatSpinner(4.6, -5.0, 30.0, 0.5);
    private final JSpinner spnFpGate = floatSpinner(135.0, 50.0, 350.0, 5.0);
    private final JSpinner spnFpMinDiff = floatSpinner(310.0, 100.0, 550.0, 5.0);
    private final JSpinner spnFpRpm = floatSpinner(2500.0, 500.0, 7000.0, 100.0);
    private final JSpinner spnOverboost = floatSpinner(335.0, 150.0, 450.0, 5.0);
    private final JSpinner spnFpDebounce = new JSpinner(new SpinnerNumberModel(3, 1, 50, 1));
    private final JTextField txtKsd = new JTextField("0.0007131426", 12);
    private final JButton applyParamsBtn = new JButton("Save Patch Settings");
    private final JLabel patchFeaturesNote = new JLabel();

    private final DefaultTableModel stockModel = nonEditableModel(
            "Table", "Current Value", "Key");
    private final JTable stockTable = new JTable(stockModel);
    private final JButton openStockTableBtn = new JButton("Open Selected Table");

    // Tab 3: Conversion Presets
    private final JComboBox<StiCustomPresets.Preset> presetCombo =
            new JComboBox<>(StiCustomPresets.Preset.values());
    private final JTextArea presetDescArea = new JTextArea(3, 60);
    private final DefaultTableModel previewModel = nonEditableModel(
            "Subsystem", "Target", "Current", "After Preset", "Status");
    private final JTable previewTable = new JTable(previewModel);
    private final JButton applyPresetBtn = new JButton("Apply Selected Preset");

    private boolean updatingUi;

    public StiPatchManagerWindow(Editor editor) {
        super(editor);
    }

    @Override
    public String getTitle() {
        Calibration cal = getEditor().getCalibration();
        return "Patch & Feature Manager" + (cal != null ? " - " + cal.getName() : "");
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.SETTINGS_ADJUST, getTextColor());
    }

    public void selectTab(int index) {
        if (index >= 0 && index < tabs.getTabCount()) {
            tabs.setSelectedIndex(index);
        }
    }

    @Override
    protected void initComponent(JInternalFrame frame) {
        frame.setPreferredSize(new Dimension(920, 650));
        frame.setMinimumSize(new Dimension(760, 500));

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(new EmptyBorder(10, 10, 10, 10));

        root.add(buildHeader(), BorderLayout.NORTH);

        tabs.addTab("SH-2E Patches", Icons.get(CarbonIcons.CHIP, getTextColor()), buildPatchesTab());
        tabs.addTab("Features & Settings", Icons.get(CarbonIcons.SETTINGS_ADJUST, getTextColor()), buildFeaturesTab());
        tabs.addTab("Conversion Presets", Icons.get(CarbonIcons.TEMPLATE, getTextColor()), buildPresetsTab());
        root.add(tabs, BorderLayout.CENTER);

        frame.setContentPane(root);
        wireEvents();
        refreshAll();
    }

    @Override
    public void reload() {
        refreshAll();
    }

    @Override
    public void onCalibrationChanged(Calibration oldCalibration, Calibration newCalibration) {
        updateTitle();
        refreshAll();
    }

    @Override
    public void onModelChanged(Model model, ChangeType changeType) {
        if (model == Model.PROJECT || model == Model.TABLE) {
            updateTitle();
            refreshAll();
        }
    }

    private JPanel buildHeader() {
        JPanel bar = new JPanel(new BorderLayout(8, 0));
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(65, 70, 80)),
                new EmptyBorder(6, 10, 6, 10)));

        calTitleLabel.setFont(calTitleLabel.getFont().deriveFont(Font.BOLD, 13f));
        bar.add(calTitleLabel, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.setOpaque(false);
        right.add(modeBadge);
        right.add(checksumBadge);
        right.add(createCopyBtn);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private JPanel buildPatchesTab() {
        JPanel p = new JPanel(new BorderLayout(8, 8));
        p.setBorder(new EmptyBorder(8, 8, 8, 8));

        JPanel infoCard = new JPanel(new BorderLayout(6, 6));
        infoCard.setBorder(patchInfoBorder);

        JPanel topRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        topRow.add(patchStatusBadge);
        patchSummaryLabel.setFont(patchSummaryLabel.getFont().deriveFont(Font.BOLD));
        topRow.add(patchSummaryLabel);
        infoCard.add(topRow, BorderLayout.NORTH);

        JPanel meta = new JPanel(new GridLayout(2, 1, 2, 2));
        meta.setBorder(new EmptyBorder(0, 8, 4, 8));
        patchFlashLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        patchRamLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        meta.add(patchFlashLabel);
        meta.add(patchRamLabel);
        infoCard.add(meta, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        actions.add(installPatchBtn);
        actions.add(revertPatchBtn);
        actions.add(openRttFromPatchTabBtn);
        JButton refreshBtn = new JButton("Refresh");
        refreshBtn.addActionListener(e -> refreshAll());
        actions.add(refreshBtn);
        infoCard.add(actions, BorderLayout.SOUTH);

        p.add(infoCard, BorderLayout.NORTH);

        JTable hooksTable = new JTable(hooksModel);
        hooksTable.setRowHeight(23);
        hooksTable.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        hooksTable.getColumnModel().getColumn(0).setPreferredWidth(155);
        hooksTable.getColumnModel().getColumn(1).setPreferredWidth(85);
        hooksTable.getColumnModel().getColumn(2).setPreferredWidth(90);
        hooksTable.getColumnModel().getColumn(3).setPreferredWidth(90);
        hooksTable.getColumnModel().getColumn(4).setPreferredWidth(90);
        hooksTable.getColumnModel().getColumn(5).setPreferredWidth(52);
        hooksTable.getColumnModel().getColumn(6).setPreferredWidth(76);
        hooksTable.getColumnModel().getColumn(7).setPreferredWidth(260);
        hooksTable.getColumnModel().getColumn(6).setCellRenderer(new HookStateRenderer());

        JScrollPane hookScroll = new JScrollPane(hooksTable);
        hookScroll.setBorder(new TitledBorder("Hook & Flash Region Ownership"));
        p.add(hookScroll, BorderLayout.CENTER);

        sideEffectsArea.setEditable(false);
        sideEffectsArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        sideEffectsArea.setBackground(new Color(28, 31, 38));
        JScrollPane seScroll = new JScrollPane(sideEffectsArea);
        seScroll.setBorder(new TitledBorder("Side Effects & Memory Map"));
        p.add(seScroll, BorderLayout.SOUTH);

        return p;
    }

    private JPanel buildFeaturesTab() {
        JPanel outer = new JPanel();
        outer.setLayout(new BoxLayout(outer, BoxLayout.Y_AXIS));
        outer.setBorder(new EmptyBorder(8, 8, 8, 8));

        // Card A: AtlasMod v2.1 Core & Next-Gen/Physics Feature Toggles
        JPanel amCard = buildAtlasModFeaturesCard();

        // Card B: Legacy SDF3 Feature Enable Bitmask + Runtime Parameters
        JPanel sdf3Card = new JPanel();
        sdf3Card.setLayout(new BoxLayout(sdf3Card, BoxLayout.Y_AXIS));

        JPanel flagsCard = new JPanel(new BorderLayout(6, 6));
        flagsCard.setBorder(new TitledBorder("Binary Patch Feature Flags (Legacy SDF3 cfg+0x2C Bitmask)"));

        JPanel checksPanel = new JPanel(new GridLayout(0, 1, 2, 4));
        for (StiPatchCatalog.FeatureFlag flag : StiPatchCatalog.FeatureFlag.values()) {
            JPanel row = new JPanel(new BorderLayout(6, 0));
            JCheckBox cb = new JCheckBox(String.format("Bit %d (0x%02X): %s", flag.bit, flag.mask, flag.title));
            cb.setFont(cb.getFont().deriveFont(Font.BOLD));
            cb.addActionListener(e -> updateBitmaskPreview());
            JLabel desc = new JLabel("    " + flag.description);
            desc.setForeground(UIManager.getColor("Label.disabledForeground"));
            desc.setFont(desc.getFont().deriveFont(Font.PLAIN, 11f));
            row.add(cb, BorderLayout.NORTH);
            row.add(desc, BorderLayout.CENTER);
            checksPanel.add(row);
            flagChecks.put(flag, cb);
        }
        flagsCard.add(checksPanel, BorderLayout.CENTER);

        doubleFlexWarning.setForeground(new Color(255, 165, 60));
        doubleFlexWarning.setFont(doubleFlexWarning.getFont().deriveFont(Font.BOLD, 11.5f));
        doubleFlexWarning.setVisible(false);

        JPanel flagsFooter = new JPanel(new BorderLayout(8, 4));
        flagsFooter.add(doubleFlexWarning, BorderLayout.NORTH);
        JPanel flagsBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        bitmaskReadout.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));
        flagsBtns.add(new JLabel("Effective Bitmask:"));
        flagsBtns.add(bitmaskReadout);
        flagsBtns.add(applyFlagsBtn);
        flagsBtns.add(openVeBtn);
        flagsBtns.add(openSparkBtn);
        flagsFooter.add(flagsBtns, BorderLayout.CENTER);
        patchFeaturesNote.setFont(patchFeaturesNote.getFont().deriveFont(Font.ITALIC, 11f));
        flagsFooter.add(patchFeaturesNote, BorderLayout.SOUTH);
        flagsCard.add(flagsFooter, BorderLayout.SOUTH);
        sdf3Card.add(flagsCard);
        sdf3Card.add(Box.createVerticalStrut(8));

        // 4-column unclipped SDF3 Runtime Parameters grid (2 label/field pairs per row)
        JPanel paramsCard = new JPanel(new BorderLayout(6, 6));
        paramsCard.setBorder(new TitledBorder("SDF3 Runtime Parameters (Preserves 16x16 VE & Flex Spark Tables)"));
        JPanel grid = new JPanel(new GridLayout(5, 4, 8, 5));
        grid.setBorder(new EmptyBorder(4, 6, 4, 6));
        grid.add(new JLabel("E10 Boost Cap (psi):")); grid.add(spnE10Cap);
        grid.add(new JLabel("E80 Boost Cap (psi):")); grid.add(spnE80Cap);
        grid.add(new JLabel("FP Cut Target (psi):")); grid.add(spnCutBoost);
        grid.add(new JLabel("Overboost Cut (kPa):")); grid.add(spnOverboost);
        grid.add(new JLabel("D11 Boost Gate (kPa):")); grid.add(spnFpGate);
        grid.add(new JLabel("D11 Min Diff FP (kPa):")); grid.add(spnFpMinDiff);
        grid.add(new JLabel("D11 Min RPM:")); grid.add(spnFpRpm);
        grid.add(new JLabel("D11 Debounce (ticks):")); grid.add(spnFpDebounce);
        grid.add(new JLabel("SD Airflow k_sd:")); grid.add(txtKsd);
        grid.add(new JLabel("")); grid.add(new JLabel(""));
        paramsCard.add(grid, BorderLayout.CENTER);
        JPanel paramBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        paramBtns.add(applyParamsBtn);
        paramsCard.add(paramBtns, BorderLayout.SOUTH);
        sdf3Card.add(paramsCard);

        featureModeCards.add(amCard, "ATLASMOD");
        featureModeCards.add(sdf3Card, "SDF3");
        outer.add(featureModeCards);

        outer.add(Box.createVerticalStrut(8));

        // Section 3: Stock Calibration Features Quick Jump
        JPanel stockCard = new JPanel(new BorderLayout(6, 4));
        stockCard.setBorder(new TitledBorder("Stock Calibration Features (Double-click to open in Table Editor)"));
        stockTable.setRowHeight(21);
        stockTable.getColumnModel().getColumn(0).setPreferredWidth(360);
        stockTable.getColumnModel().getColumn(1).setPreferredWidth(140);
        stockTable.getColumnModel().getColumn(2).setMinWidth(0);
        stockTable.getColumnModel().getColumn(2).setMaxWidth(0);
        stockTable.getColumnModel().getColumn(2).setWidth(0);
        stockTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane stockScroll = new JScrollPane(stockTable);
        stockScroll.setPreferredSize(new Dimension(800, 155));
        stockCard.add(stockScroll, BorderLayout.CENTER);
        JPanel stockBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        stockBtns.add(openStockTableBtn);
        stockCard.add(stockBtns, BorderLayout.SOUTH);
        outer.add(stockCard);

        JPanel wrapper = new JPanel(new BorderLayout());
        JScrollPane sc = new JScrollPane(outer);
        sc.setBorder(BorderFactory.createEmptyBorder());
        sc.getVerticalScrollBar().setUnitIncrement(16);
        wrapper.add(sc, BorderLayout.CENTER);
        return wrapper;
    }

    private JPanel buildAtlasModFeaturesCard() {
        JPanel card = new JPanel(new BorderLayout(6, 6));
        card.setBorder(new TitledBorder(
                "AtlasMod v2.1 Feature & Tier-1 Physics Toggles (Direct ROM Bitmask Editor — Preserves All 95 Tables)"));

        JPanel columns = new JPanel(new GridLayout(1, 2, 10, 0));

        JPanel corePanel = new JPanel(new GridLayout(0, 1, 2, 1));
        corePanel.setBorder(new TitledBorder("Core Subsystems (feature_mask @ cfg+0x08)"));
        for (StiPatchCatalog.AtlasModCoreFlag flag : StiPatchCatalog.AtlasModCoreFlag.values()) {
            JCheckBox cb = new JCheckBox(String.format("Bit %2d: %s", flag.bit, flag.title));
            cb.setFont(cb.getFont().deriveFont(11.5f));
            cb.addActionListener(e -> updateAtlasModMaskPreview());
            corePanel.add(cb);
            amCoreChecks.put(flag, cb);
        }

        JPanel ngPanel = new JPanel(new GridLayout(0, 1, 2, 2));
        ngPanel.setBorder(new TitledBorder("Next-Gen, Ghost HUD & Optional Physics (ng_feature_mask @ ngCfg+0x08)"));
        for (StiPatchCatalog.AtlasModNextGenFlag flag : StiPatchCatalog.AtlasModNextGenFlag.values()) {
            JCheckBox cb = new JCheckBox(String.format("Bit %2d: %s", flag.bit, flag.title));
            cb.setFont(cb.getFont().deriveFont(flag.bit >= 6 ? Font.BOLD : Font.PLAIN, 11.5f));
            cb.addActionListener(e -> updateAtlasModMaskPreview());
            ngPanel.add(cb);
            amNgChecks.put(flag, cb);
        }

        columns.add(corePanel);
        columns.add(ngPanel);
        card.add(columns, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        amMaskReadout.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));
        footer.add(amMaskReadout);
        footer.add(applyAtlasModFlagsBtn);
        footer.add(openAmVeBtn);
        footer.add(openAmSparkBtn);
        footer.add(openAmRttBtn);
        card.add(footer, BorderLayout.SOUTH);
        return card;
    }

    private JPanel buildPresetsTab() {
        JPanel p = new JPanel(new BorderLayout(8, 8));
        p.setBorder(new EmptyBorder(8, 8, 8, 8));

        JPanel top = new JPanel(new BorderLayout(6, 6));
        top.setBorder(new TitledBorder("Select Conversion Preset"));
        presetCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof StiCustomPresets.Preset pr) {
                    setText(pr.title);
                }
                return this;
            }
        });
        top.add(presetCombo, BorderLayout.NORTH);
        presetDescArea.setLineWrap(true);
        presetDescArea.setWrapStyleWord(true);
        presetDescArea.setEditable(false);
        presetDescArea.setOpaque(false);
        top.add(presetDescArea, BorderLayout.CENTER);
        p.add(top, BorderLayout.NORTH);

        previewTable.setRowHeight(23);
        previewTable.getColumnModel().getColumn(0).setPreferredWidth(105);
        previewTable.getColumnModel().getColumn(1).setPreferredWidth(250);
        previewTable.getColumnModel().getColumn(2).setPreferredWidth(175);
        previewTable.getColumnModel().getColumn(3).setPreferredWidth(210);
        previewTable.getColumnModel().getColumn(4).setPreferredWidth(105);
        previewTable.getColumnModel().getColumn(4).setCellRenderer(new PresetStatusRenderer());
        JScrollPane sp = new JScrollPane(previewTable);
        sp.setBorder(new TitledBorder("Before / After Diff Preview"));
        p.add(sp, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        actions.add(applyPresetBtn);
        p.add(actions, BorderLayout.SOUTH);
        return p;
    }

    private void wireEvents() {
        createCopyBtn.addActionListener(e -> {
            getEditor().createEditableStiCopy();
            refreshAll();
        });

        installPatchBtn.addActionListener(e -> installOrReinstallPatch());
        revertPatchBtn.addActionListener(e -> revertPatch());
        openRttFromPatchTabBtn.addActionListener(e -> getEditor().openStiRealTimeTuning());
        applyFlagsBtn.addActionListener(e -> savePatchConfig(true));
        applyParamsBtn.addActionListener(e -> savePatchConfig(false));
        applyAtlasModFlagsBtn.addActionListener(e -> saveAtlasModFeatureFlags());

        openVeBtn.addActionListener(e -> openPreferredCustomTable(
                StiRom.CUSTOM_ATLASMOD_VE_TABLE,
                StiRom.CUSTOM_SDF3_PREFIX + "Speed Density VE (16x16)"));
        openSparkBtn.addActionListener(e -> openPreferredCustomTable(
                StiRom.CUSTOM_ATLASMOD_FLEX_SPARK_TABLE,
                StiRom.CUSTOM_SDF3_PREFIX + "Flex Fuel Spark Adder (16x16)"));
        openAmVeBtn.addActionListener(e -> openTableByExactName(StiRom.CUSTOM_ATLASMOD_VE_TABLE));
        openAmSparkBtn.addActionListener(e -> openTableByExactName(StiRom.CUSTOM_ATLASMOD_FLEX_SPARK_TABLE));
        openAmRttBtn.addActionListener(e -> getEditor().openStiRealTimeTuning());

        openStockTableBtn.addActionListener(e -> openSelectedStockTable());
        stockTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) openSelectedStockTable();
            }
        });

        presetCombo.addActionListener(e -> refreshPresetPreview());
        applyPresetBtn.addActionListener(e -> applySelectedPreset());
    }

    private void installOrReinstallPatch() {
        Calibration cal = getEditor().getCalibration();
        Project project = getEditor().getProject();
        if (cal == null || project == null) return;
        try {
            String romId = cal.getVariant().getName();
            byte[] rom = cal.getSource().readFully();
            if (StiSdFlexPatch.isPatched(rom, romId)) {
                int ok = JOptionPane.showConfirmDialog(getComponent(),
                        "Reinstall SDF3 v3 defaults? This resets the 16x16 VE, Flex Spark, and config scalars to bundled defaults.",
                        "Confirm Reinstall SDF3 Defaults", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
                if (ok != JOptionPane.OK_OPTION) return;
            }
            StiSdFlexPatch.PatchedRom patched = StiSdFlexPatch.apply(rom, romId, StiSdFlexPatch.Config.defaults());
            cal.updateSource(patched.image());
            int customCount = StiRom.syncCustomPatchTables(project, cal);
            notifyProjectModified("Installed SDF3 v3 patch on " + romId + " (" + customCount + " custom tables, 12/12 checksums valid).");
        } catch (IOException ex) {
            Errors.show(getComponent(), "SDF3 Patch Install Failed", ex.getMessage());
        }
    }

    private void revertPatch() {
        Calibration cal = getEditor().getCalibration();
        Project project = getEditor().getProject();
        if (cal == null || project == null) return;
        int ok = JOptionPane.showConfirmDialog(getComponent(),
                "Revert SDF3 v3 hooks and blank the 4 KiB custom patch region back to 0xFF?\n"
                        + "Restores stock literal-pool pointers, stock MAF limit (300 g/s), and stock MAF voltage bounds.",
                "Confirm Revert SDF3 Patch", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;
        try {
            String romId = cal.getVariant().getName();
            StiChecksum.UpdateResult reverted = StiSdFlexPatch.revert(cal.getSource().readFully(), romId);
            cal.updateSource(reverted.image());
            int customCount = StiRom.syncCustomPatchTables(project, cal);
            notifyProjectModified("Reverted SDF3 v3 patch back to stock (" + customCount + " custom tables remaining).");
        } catch (IOException ex) {
            Errors.show(getComponent(), "SDF3 Revert Failed", ex.getMessage());
        }
    }

    private void savePatchConfig(boolean flagsOnly) {
        Calibration cal = getEditor().getCalibration();
        if (cal == null || !cal.hasData()) return;
        try {
            String romId = cal.getVariant().getName();
            byte[] rom = cal.getSource().readFully();
            StiSdFlexPatch.Config current = StiSdFlexPatch.readConfig(rom, romId);

            boolean onMaf = flagChecks.get(StiPatchCatalog.FeatureFlag.FLEX_ON_MAF).isSelected();
            boolean onIpw = flagChecks.get(StiPatchCatalog.FeatureFlag.FLEX_ON_IPW).isSelected();
            boolean timing = flagChecks.get(StiPatchCatalog.FeatureFlag.FLEX_TIMING).isSelected();
            boolean boost = flagChecks.get(StiPatchCatalog.FeatureFlag.FLEX_BOOST).isSelected();

            if (onMaf && onIpw) {
                int proceed = JOptionPane.showConfirmDialog(getComponent(),
                        "Both 'Flex on MAF/SD' (Bit 0) and 'Flex on OEM Base IPW' (Bit 1) are enabled.\n"
                                + "This applies the ethanol multiplier TWICE. Continue anyway?",
                        "Double Flex Warning", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
                if (proceed != JOptionPane.OK_OPTION) return;
            }

            StiSdFlexPatch.Config updated;
            if (flagsOnly) {
                updated = current.withFeatureFlags(onMaf, onIpw, timing, boost);
            } else {
                float kSd = Float.parseFloat(txtKsd.getText().trim());
                if (!Float.isFinite(kSd) || kSd <= 0f) {
                    throw new IOException("k_sd must be a positive finite number.");
                }
                float e10Mmhg = psiToMmhg(((Number) spnE10Cap.getValue()).floatValue());
                float e80Mmhg = psiToMmhg(((Number) spnE80Cap.getValue()).floatValue());
                float cutMmhg = psiToMmhg(((Number) spnCutBoost.getValue()).floatValue());
                updated = new StiSdFlexPatch.Config(
                        kSd,
                        ((Number) spnFpGate.getValue()).floatValue(),
                        ((Number) spnFpMinDiff.getValue()).floatValue(),
                        ((Number) spnFpRpm.getValue()).floatValue(),
                        ((Number) spnOverboost.getValue()).floatValue(),
                        onMaf, onIpw, timing, boost,
                        ((Number) spnFpDebounce.getValue()).intValue(),
                        current.mafLimitMaxGps(),
                        current.injectorFlowScaling(),
                        e10Mmhg, e80Mmhg, cutMmhg
                );
            }

            StiChecksum.UpdateResult res = StiSdFlexPatch.updateConfig(rom, romId, updated);
            cal.updateSource(res.image());
            notifyProjectModified("Saved SDF3 " + (flagsOnly ? "feature flags " + StiPatchCatalog.formatBitmask(updated.featureBitmask())
                    : "runtime parameters") + " (VE/Spark 16x16 preserved, 12/12 checksums valid).");
        } catch (NumberFormatException ex) {
            Errors.show(getComponent(), "Invalid Number", "Enter a valid decimal number for k_sd.");
        } catch (IOException ex) {
            Errors.show(getComponent(), "Save Patch Settings Failed", ex.getMessage());
        }
    }

    private void saveAtlasModFeatureFlags() {
        Calibration cal = getEditor().getCalibration();
        if (cal == null || !cal.hasData()) return;
        if (cal.isReadonly() || StiRom.isStockReferenceCalibration(cal)) {
            Errors.show(getComponent(), "Read-Only Calibration", "Create an editable tuning copy first.");
            return;
        }
        try {
            String romId = cal.getVariant().getName();
            byte[] rom = cal.getSource().readFully().clone();
            if (!StiRom.isAtlasModV21Patched(rom, romId)) {
                throw new IOException("Active calibration does not have AtlasMod v2.1 installed.");
            }
            StiRttSession.RomProfile prof = "AE5R200V".equals(romId)
                    ? StiRttSession.RomProfile.AE5R200V
                    : StiRttSession.RomProfile.AE5R100V;
            int coreMask = 0;
            for (var e : amCoreChecks.entrySet()) {
                if (e.getValue().isSelected()) coreMask |= e.getKey().mask;
            }
            int ngMask = 0;
            for (var e : amNgChecks.entrySet()) {
                if (e.getValue().isSelected()) ngMask |= e.getKey().mask;
            }
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(rom);
            bb.putInt(prof.cfgBase + 8, coreMask);
            bb.putInt(prof.ngCfgBase + 8, ngMask);
            StiChecksum.UpdateResult updated = StiChecksum.update(rom);
            cal.updateSource(updated.image());
            notifyProjectModified(String.format(Locale.ROOT,
                    "Saved AtlasMod v2.1 feature masks (Core=0x%05X, NextGen/Physics=0x%03X, 12/12 checksums valid).",
                    coreMask, ngMask));
        } catch (IOException ex) {
            Errors.show(getComponent(), "Save AtlasMod v2.1 Flags Failed", ex.getMessage());
        }
    }

    private void updateAtlasModMaskPreview() {
        int coreMask = 0;
        for (var e : amCoreChecks.entrySet()) {
            if (e.getValue().isSelected()) coreMask |= e.getKey().mask;
        }
        int ngMask = 0;
        for (var e : amNgChecks.entrySet()) {
            if (e.getValue().isSelected()) ngMask |= e.getKey().mask;
        }
        amMaskReadout.setText(String.format(Locale.ROOT, "Core=0x%05X | NextGen=0x%03X", coreMask, ngMask));
    }

    private void applySelectedPreset() {
        StiCustomPresets.Preset preset = (StiCustomPresets.Preset) presetCombo.getSelectedItem();
        Calibration cal = getEditor().getCalibration();
        Project project = getEditor().getProject();
        if (preset == null || cal == null || project == null) return;
        int ok = JOptionPane.showConfirmDialog(getComponent(),
                "Apply preset \"" + preset.title + "\" to \"" + cal.getName() + "\"?\n"
                        + "All 12 SH7058 checksums will be recalculated automatically.",
                "Confirm Preset", JOptionPane.OK_CANCEL_OPTION);
        if (ok != JOptionPane.OK_OPTION) return;
        try {
            StiCustomPresets.ApplyResult res = StiCustomPresets.apply(project, cal, preset);
            notifyProjectModified(String.format("Applied preset \"%s\" (%d custom tables, checksums valid=%s).",
                    preset.title, res.customTablesAfter(), res.checksumsValid()));
        } catch (IOException ex) {
            Errors.show(getComponent(), "Preset Apply Failed", ex.getMessage());
        }
    }

    private void notifyProjectModified(String status) {
        getEditor().setDirty(true);
        getEditor().fireModelChange(Model.PROJECT, ChangeType.MODIFIED);
        getEditor().postStatus(status);
        refreshAll();
    }

    private void openPreferredCustomTable(String atlasModName, String sdf3Name) {
        Project project = getEditor().getProject();
        Calibration cal = getEditor().getCalibration();
        if (project == null) return;
        boolean preferAtlasMod = false;
        if (cal != null && cal.hasData() && cal.getVariant() != null) {
            try {
                preferAtlasMod = StiRom.isAtlasModV21Patched(cal.getSource().readFully(), cal.getVariant().getName());
            } catch (IOException ignored) {
            }
        }
        String first = preferAtlasMod ? atlasModName : sdf3Name;
        String second = preferAtlasMod ? sdf3Name : atlasModName;
        for (Table t : project.getTables()) {
            if (first.equals(t.getName())) {
                getEditor().openTable(t);
                return;
            }
        }
        for (Table t : project.getTables()) {
            if (second.equals(t.getName())) {
                getEditor().openTable(t);
                return;
            }
        }
        Errors.show(getComponent(), "Table Not Found", "Table \"" + first + "\" is not available in the current project.");
    }

    private void openTableByExactName(String name) {
        Project project = getEditor().getProject();
        if (project == null) return;
        for (Table t : project.getTables()) {
            if (name.equals(t.getName())) {
                getEditor().openTable(t);
                return;
            }
        }
        Errors.show(getComponent(), "Table Not Found", "Table \"" + name + "\" is not available in the current project.");
    }

    private void openSelectedStockTable() {
        int row = stockTable.getSelectedRow();
        if (row < 0) return;
        String key = String.valueOf(stockModel.getValueAt(row, 2));
        String fullName = StiRom.catalogTableName(key);
        if (fullName != null) {
            openTableByExactName(fullName);
        }
    }

    private void refreshAll() {
        updatingUi = true;
        try {
            Calibration cal = getEditor().getCalibration();
            if (cal == null || !cal.hasData() || !StiRom.isSupported(cal.getVariant())) {
                calTitleLabel.setText("No supported USDM STI calibration active");
                setBadge(modeBadge, "N/A", new Color(75, 78, 86));
                setBadge(checksumBadge, "—", new Color(75, 78, 86));
                createCopyBtn.setVisible(false);
                installPatchBtn.setEnabled(false);
                revertPatchBtn.setEnabled(false);
                applyFlagsBtn.setEnabled(false);
                applyParamsBtn.setEnabled(false);
                applyPresetBtn.setEnabled(false);
                return;
            }

            String romId = cal.getVariant().getName();
            boolean stockRef = StiRom.isStockReferenceCalibration(cal);
            boolean readOnly = cal.isReadonly() || stockRef;
            calTitleLabel.setText(cal.getName() + "  [" + romId + "]");
            setBadge(modeBadge,
                    stockRef ? "STOCK READ-ONLY" : readOnly ? "LOCKED" : "EDITABLE",
                    readOnly ? new Color(165, 95, 30) : new Color(36, 130, 72));
            createCopyBtn.setVisible(readOnly);

            byte[] rom = cal.getSource().readFully();
            StiChecksum.Report chk = StiChecksum.verify(rom);
            if (chk.valid()) {
                setBadge(checksumBadge, "CHK " + chk.activeBlocks() + "/" + chk.activeBlocks() + " OK",
                        new Color(36, 130, 72));
                checksumBadge.setToolTipText("All 12 SH7058 ROM checksum blocks at 0x0FFB80 are valid.");
            } else if (!readOnly) {
                setBadge(checksumBadge, "CHK PENDING (" + chk.invalidBlocks() + ")",
                        new Color(180, 115, 28));
                checksumBadge.setToolTipText("In-memory table edits pending checksum refresh (recalculated automatically on Export STI ROM, Save Flags, or Calibration > Verify / Fix STI Checksums).");
            } else {
                setBadge(checksumBadge, "CHK " + chk.invalidBlocks() + " BAD",
                        new Color(185, 50, 50));
                checksumBadge.setToolTipText("Read-only calibration has invalid SH7058 checksum blocks.");
            }

            // Tab 1: Patch inspection (check AtlasMod v2.1 first so it never masquerades as an SDF3 conflict!)
            boolean atlasModPatched = StiRom.isAtlasModV21Patched(rom, romId);
            StiPatchCatalog.PatchInspection ins = StiPatchCatalog.inspectSdf3(rom, romId);
            StiSdFlexPatch.StatusReport st = ins.status();

            if (atlasModPatched) {
                StiRttSession.RomProfile prof = "AE5R200V".equals(romId)
                        ? StiRttSession.RomProfile.AE5R200V
                        : StiRttSession.RomProfile.AE5R100V;
                java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(rom);
                int coreMask = bb.getInt(prof.cfgBase + 8);
                int ngMask = bb.getInt(prof.ngCfgBase + 8);

                patchInfoBorder.setTitle("AtlasMod v2.1 Full SH-2E Firmware Suite (2015 USDM WRX STI — " + romId + ")");
                setBadge(patchStatusBadge, "ATLASMOD v2.1", new Color(36, 130, 72));
                patchSummaryLabel.setText("26 surgical SH-2E hooks + 95 native Project Tree tables + CAN 0xB8 RTT + Ghost HUD + Tier-1 Physics");
                patchFlashLabel.setText(String.format(Locale.ROOT,
                        "Code Cave: 0x%06X (19,080 B)  |  Core Cal: 0x%06X (3,916 B)  |  NextGen/Physics Cal: 0x%06X (808 B)",
                        prof.codeBase, prof.cfgBase, prof.ngCfgBase));
                patchRamLabel.setText(String.format(Locale.ROOT,
                        "SRAM: 0xFFFF1300..0xFFFF1FBF (3,264 B)  |  Core Mask: 0x%05X  |  NextGen/Physics Mask: 0x%03X",
                        coreMask, ngMask));

                hooksModel.setRowCount(0);
                hooksModel.addRow(new Object[]{"Code Cave ('AMOD' v2.1)", String.format("0x%06X", prof.codeBase), "Blank 0xFF", String.format("0x%06X", prof.codeBase), "0x414D4F44", "19080 B", "INSTALLED", "26 literal-pool hooks: SD/Hybrid, Flex, Motorsport, RTT, CAN, Ghost HUD, Tier-1 Physics"});
                hooksModel.addRow(new Object[]{"Core Cal Block ('AMOD')", String.format("0x%06X", prof.cfgBase), "Blank 0xFF", String.format("0x%06X", prof.cfgBase), String.format("mask 0x%05X", coreMask), "3916 B", "INSTALLED", "16x16 VE, 8x8 Hybrid, 16x16 Flex Spark, 8x8 AVCS, Boost-by-Gear, LC/FFS/ALS, Failsafes"});
                hooksModel.addRow(new Object[]{"NextGen & Physics ('CANM')", String.format("0x%06X", prof.ngCfgBase), "Blank 0xFF", String.format("0x%06X", prof.ngCfgBase), String.format("mask 0x%03X", ngMask), "808 B", "INSTALLED", "8x8 Target Lambda, Auto-VE, 4W TC, Ghost HUD, P992 Preload, ID SPWA/X-Tau, Cyl #4/LSPI"});
                hooksModel.addRow(new Object[]{"RTT Shadow RAM ('RTT2')", "0xFFFF1300", "Unreferenced", "0xFFFF1300", "CRC32-Gated", "2084 B", "EMBEDDED", "Transactional CAN 0xB8 live VE 16x16, Flex Spark 16x16 & global trims"});
                hooksModel.addRow(new Object[]{"Zero-Wire CAN Mailbox", "0xFFFF1B24", "Unreferenced", "0xFFFF1B24", "200ms Watchdog", "80 B", "EMBEDDED", "Virtual wideband, ethanol, fuel/oil P, 4x EGT, 4-wheel speeds, steering, HUD cmd"});
                hooksModel.addRow(new Object[]{"Auto-Freeze Black-Box", "0xFFFF1D10", "Unreferenced", "0xFFFF1D10", "16 Frames", "536 B", "EMBEDDED", "Pre/post-fault high-rate ring recorder (knock, lean, FP drop, EGT, oil, overboost)"});
                hooksModel.addRow(new Object[]{"Ghost HUD & Physics RAM", "0xFFFF1F28", "Unreferenced", "0xFFFF1F28", "CAN 0x140/0x360", "152 B", "EMBEDDED", "Center-dash MFD digital gauge multiplexer, stationary tach readout & X-Tau film state"});

                sideEffectsArea.setText(String.join("\n", List.of(
                        String.format(Locale.ROOT, "AtlasMod v2.1 active on %s — all 95 native tables are live under 'AtlasMod v2.1' in the Project Tree.", romId),
                        String.format(Locale.ROOT, "MAF limit max: %.0f g/s  |  Injector flow scaling: %.1f cc/min",
                                bb.getFloat(StiSdFlexPatch.MAF_LIMIT_MAX_ADDR),
                                2707090.0f / bb.getFloat(StiRom.catalogTableAddress(romId, "injectorFlowScaling"))),
                        String.format(Locale.ROOT, "Ghost HUD default page: %d  |  Shift-light RPM: %.0f  |  Cyl #4 max thermal retard: %.2f deg",
                                rom[prof.ngCfgBase + StiRttSession.NG_OFF_HUD_DEFAULT_PAGE] & 0xFF,
                                bb.getFloat(prof.ngCfgBase + StiRttSession.NG_OFF_HUD_SHIFT_RPM),
                                bb.getFloat(prof.ngCfgBase + StiRttSession.NG_OFF_CYL4_MAX_RETARD_DEG)),
                        "Legacy SDF3 install/revert is disabled to protect AtlasMod v2.1 hooks and calibration blocks."
                )));

                installPatchBtn.setEnabled(false);
                installPatchBtn.setText("AtlasMod v2.1 Installed");
                installPatchBtn.setToolTipText("AtlasMod v2.1 supersedes legacy SDF3 v3; SDF3 install is blocked to protect AtlasMod v2.1");
                revertPatchBtn.setEnabled(false);
                openRttFromPatchTabBtn.setVisible(true);

                featureCardLayout.show(featureModeCards, "ATLASMOD");
                for (var e : amCoreChecks.entrySet()) {
                    e.getValue().setSelected(e.getKey().isSet(coreMask));
                    e.getValue().setEnabled(!readOnly);
                }
                for (var e : amNgChecks.entrySet()) {
                    e.getValue().setSelected(e.getKey().isSet(ngMask));
                    e.getValue().setEnabled(!readOnly);
                }
                applyAtlasModFlagsBtn.setEnabled(!readOnly);
                updateAtlasModMaskPreview();
            } else {
                patchInfoBorder.setTitle("SDF3 v3 Quad-Hook (2015 USDM WRX STI — AE5R100V / AE5R200V)");
                Color statusColor = switch (st.status()) {
                    case INSTALLED -> new Color(36, 130, 72);
                    case NOT_INSTALLED -> new Color(65, 110, 175);
                    case CONFLICT -> new Color(185, 50, 50);
                    case UNSUPPORTED -> new Color(90, 94, 102);
                };
                setBadge(patchStatusBadge, st.status().name(), statusColor);
                patchSummaryLabel.setText(st.detail());
                if (ins.flashBase() > 0) {
                    patchFlashLabel.setText(String.format(Locale.ROOT,
                            "Owned Flash: 0x%06X..0x%06X (%d B)   |   RI Slot: +0x%04X (%d B)",
                            ins.flashBase(), ins.flashBase() + ins.flashTotalBytes() - 1, ins.flashTotalBytes(),
                            ins.riOffset(), ins.riBytes()));
                    patchRamLabel.setText(String.format(Locale.ROOT,
                            "Telemetry RAM: 0x%08X   |   RI RAM: 0x%08X   |   Feature Bitmask: %s",
                            ins.ramBase(), StiSdFlexPatch.RI_RAM_BASE,
                            st.status() == StiSdFlexPatch.PatchStatus.INSTALLED
                                    ? StiPatchCatalog.formatBitmask(ins.featureBitmask()) : "n/a"));
                } else {
                    patchFlashLabel.setText("Owned Flash: unsupported on " + romId);
                    patchRamLabel.setText("Supported revisions: " + String.join(", ", ins.descriptor().supportedRevisions()));
                }

                hooksModel.setRowCount(0);
                for (StiPatchCatalog.HookState h : ins.hooks()) {
                    hooksModel.addRow(new Object[]{
                            h.name(),
                            h.ptrAddr() > 0 ? String.format("0x%06X", h.ptrAddr()) : "—",
                            h.stockTarget() > 0 ? String.format("0x%06X", h.stockTarget()) : "—",
                            h.patchedTarget() > 0 ? String.format("0x%06X", h.patchedTarget()) : "—",
                            h.currentTarget() > 0 ? String.format("0x%06X", h.currentTarget()) : "—",
                            h.codeBytes() + " B",
                            h.state(),
                            h.purpose()
                    });
                }
                sideEffectsArea.setText(String.join("\n", ins.sideEffects()));

                installPatchBtn.setEnabled(!readOnly && (st.status() == StiSdFlexPatch.PatchStatus.NOT_INSTALLED
                        || st.status() == StiSdFlexPatch.PatchStatus.INSTALLED));
                installPatchBtn.setText(st.status() == StiSdFlexPatch.PatchStatus.INSTALLED
                        ? "Reinstall / Reset SDF3 Defaults" : "Install SDF3 v3 Patch");
                installPatchBtn.setToolTipText(null);
                revertPatchBtn.setEnabled(!readOnly && st.status() == StiSdFlexPatch.PatchStatus.INSTALLED);
                openRttFromPatchTabBtn.setVisible(false);

                featureCardLayout.show(featureModeCards, "SDF3");
            }

            // Tab 2: SDF3 controls state
            boolean patched = !atlasModPatched && st.status() == StiSdFlexPatch.PatchStatus.INSTALLED;
            for (JCheckBox cb : flagChecks.values()) {
                cb.setEnabled(!readOnly && patched);
            }
            spnE10Cap.setEnabled(!readOnly && patched);
            spnE80Cap.setEnabled(!readOnly && patched);
            spnCutBoost.setEnabled(!readOnly && patched);
            spnFpGate.setEnabled(!readOnly && patched);
            spnFpMinDiff.setEnabled(!readOnly && patched);
            spnFpRpm.setEnabled(!readOnly && patched);
            spnOverboost.setEnabled(!readOnly && patched);
            spnFpDebounce.setEnabled(!readOnly && patched);
            txtKsd.setEnabled(!readOnly && patched);
            applyFlagsBtn.setEnabled(!readOnly && patched);
            applyParamsBtn.setEnabled(!readOnly && patched);
            openVeBtn.setEnabled(patched || atlasModPatched);
            openSparkBtn.setEnabled(patched || atlasModPatched);

            if (patched) {
                StiSdFlexPatch.Config cfg = StiSdFlexPatch.readConfig(rom, romId);
                flagChecks.get(StiPatchCatalog.FeatureFlag.FLEX_ON_MAF).setSelected(cfg.flexOnMafEnable());
                flagChecks.get(StiPatchCatalog.FeatureFlag.FLEX_ON_IPW).setSelected(cfg.flexOnIpwEnable());
                flagChecks.get(StiPatchCatalog.FeatureFlag.FLEX_TIMING).setSelected(cfg.flexTimingEnable());
                flagChecks.get(StiPatchCatalog.FeatureFlag.FLEX_BOOST).setSelected(cfg.flexBoostEnable());
                spnE10Cap.setValue((double) round1(mmhgToPsi(cfg.e10BoostCapMmhg())));
                spnE80Cap.setValue((double) round1(mmhgToPsi(cfg.e80BoostCapMmhg())));
                spnCutBoost.setValue((double) round1(mmhgToPsi(cfg.fpCutBoostMmhg())));
                spnFpGate.setValue((double) cfg.fpBoostGateKpa());
                spnFpMinDiff.setValue((double) cfg.fpMinDiffKpa());
                spnFpRpm.setValue((double) cfg.fpRpmGate());
                spnOverboost.setValue((double) cfg.mapOverboostKpa());
                spnFpDebounce.setValue(cfg.fpDebounceTicks());
                txtKsd.setText(String.format(Locale.ROOT, "%.10f", cfg.kSdConst()));
                patchFeaturesNote.setText(readOnly
                        ? "Read-only calibration — create an editable copy to modify flags or parameters."
                        : "Saving flags/parameters updates only cfg+0x00..0x4B and preserves 16x16 VE / Flex Spark tables.");
            } else {
                for (JCheckBox cb : flagChecks.values()) cb.setSelected(false);
                patchFeaturesNote.setText("Install SDF3 v3 in the SH-2E Patches tab to enable binary patch feature toggles.");
            }
            updateBitmaskPreview();

            // Stock feature summary
            stockModel.setRowCount(0);
            Project project = getEditor().getProject();
            for (String key : StiPatchCatalog.stockFeatureKeys()) {
                String fullName = StiRom.catalogTableName(key);
                if (fullName == null) continue;
                String valText = "—";
                for (Table t : project.getTables()) {
                    if (fullName.equals(t.getName())) {
                        valText = t.getData().formatPreferred(cal, 0) + " " + t.getData().getUnit().toString();
                        break;
                    }
                }
                stockModel.addRow(new Object[]{StiRom.catalogTableLegacyName(key), valText, key});
            }

            // Tab 3: Presets
            applyPresetBtn.setEnabled(!readOnly);
            refreshPresetPreview();
        } catch (IOException ex) {
            patchSummaryLabel.setText("Error: " + ex.getMessage());
        } finally {
            updatingUi = false;
        }
    }

    private void updateBitmaskPreview() {
        int mask = 0;
        for (var e : flagChecks.entrySet()) {
            if (e.getValue().isSelected()) mask |= e.getKey().mask;
        }
        bitmaskReadout.setText(StiPatchCatalog.formatBitmask(mask));
        boolean doubleFlex = StiPatchCatalog.FeatureFlag.FLEX_ON_MAF.isSet(mask)
                && StiPatchCatalog.FeatureFlag.FLEX_ON_IPW.isSet(mask);
        doubleFlexWarning.setVisible(doubleFlex);
    }

    private void refreshPresetPreview() {
        previewModel.setRowCount(0);
        StiCustomPresets.Preset preset = (StiCustomPresets.Preset) presetCombo.getSelectedItem();
        Calibration cal = getEditor().getCalibration();
        if (preset == null || cal == null || !cal.hasData() || !StiRom.isSupported(cal.getVariant())) return;
        presetDescArea.setText(preset.description);
        try {
            List<StiCustomPresets.PreviewEntry> entries =
                    StiCustomPresets.preview(cal.getSource().readFully(), cal.getVariant().getName(), preset);
            for (StiCustomPresets.PreviewEntry e : entries) {
                previewModel.addRow(new Object[]{e.subsystem(), e.target(), e.beforeValue(), e.afterValue(), e.status()});
            }
        } catch (IOException ex) {
            previewModel.addRow(new Object[]{"Error", ex.getMessage(), "", "", StiCustomPresets.PreviewStatus.SKIPPED});
        }
    }

    private static DefaultTableModel nonEditableModel(String... cols) {
        return new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    }

    private static JSpinner floatSpinner(double val, double min, double max, double step) {
        return new JSpinner(new SpinnerNumberModel(val, min, max, step));
    }

    private static JLabel badge(String text) {
        JLabel l = new JLabel(text, SwingConstants.CENTER);
        l.setOpaque(true);
        l.setFont(l.getFont().deriveFont(Font.BOLD, 10.5f));
        l.setForeground(Color.WHITE);
        l.setBorder(new EmptyBorder(3, 8, 3, 8));
        return l;
    }

    private static void setBadge(JLabel l, String text, Color bg) {
        l.setText(text);
        l.setBackground(bg);
    }

    private static float mmhgToPsi(float mmhg) {
        return mmhg * MMHG_TO_PSI_MULT + MMHG_TO_PSI_OFFSET;
    }

    private static float psiToMmhg(float psi) {
        return (psi - MMHG_TO_PSI_OFFSET) / MMHG_TO_PSI_MULT;
    }

    private static float round1(float v) {
        return Math.round(v * 10f) / 10f;
    }

    private static final class HookStateRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            JLabel c = (JLabel) super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            c.setHorizontalAlignment(SwingConstants.CENTER);
            if (!isSelected) {
                String state = String.valueOf(value);
                c.setForeground(switch (state) {
                    case "PATCHED", "EMBEDDED", "INSTALLED" -> new Color(95, 220, 140);
                    case "MODIFIED" -> new Color(255, 110, 100);
                    default -> UIManager.getColor("Label.foreground");
                });
            }
            return c;
        }
    }

    private static final class PresetStatusRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            JLabel c = (JLabel) super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            c.setHorizontalAlignment(SwingConstants.CENTER);
            if (value instanceof StiCustomPresets.PreviewStatus st) {
                c.setText(st.label);
                if (!isSelected) {
                    c.setForeground(switch (st) {
                        case CHANGE -> new Color(110, 195, 255);
                        case REQUIRES_PATCH -> new Color(95, 225, 155);
                        case PROTECTED -> new Color(255, 190, 75);
                        case SKIPPED -> new Color(255, 115, 105);
                        case NO_CHANGE -> UIManager.getColor("Label.disabledForeground");
                    });
                }
            }
            return c;
        }
    }
}
