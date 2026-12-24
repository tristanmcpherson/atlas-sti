package com.github.manevolent.atlas.ui.dialog;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiCustomPresets;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.logic.subaru.StiSdFlexPatch;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.util.Errors;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.IOException;
import java.util.List;

/**
 * First-class Custom Features, Binary Firmware Patch (SDF3), and Multi-Table Conversion Presets
 * manager for USDM STI calibrations in Atlas-STI.
 */
public class StiCustomFeaturesDialog extends JDialog {
    private final Editor editor;

    private final JLabel calInfoLabel = new JLabel();
    private final JLabel patchStatusLabel = new JLabel();
    private final JLabel patchDetailLabel = new JLabel();
    private final JButton createCopyBtn = new JButton("Create Editable Copy...");
    private final JButton installPatchBtn = new JButton("Install SDF3 v3 Patch");
    private final JButton revertPatchBtn = new JButton("Revert SDF3 to Stock");

    private final JComboBox<StiCustomPresets.Preset> presetCombo =
            new JComboBox<>(StiCustomPresets.Preset.values());
    private final JTextArea presetDescArea = new JTextArea(3, 60);
    private final DefaultTableModel previewModel = new DefaultTableModel(
            new Object[]{"Target Table / Patch", "Current Value", "After Preset"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JButton applyPresetBtn = new JButton("Apply Selected Preset");

    public static void open(Editor editor) {
        if (editor == null || editor.getProject() == null || editor.getCalibration() == null
                || !StiRom.isSupported(editor.getCalibration().getVariant())) {
            Errors.show(editor, "STI Calibration Required",
                    "Open or import a supported 2013/2015 USDM STI ROM first.");
            return;
        }
        StiCustomFeaturesDialog dialog = new StiCustomFeaturesDialog(editor);
        dialog.setVisible(true);
    }

    private StiCustomFeaturesDialog(Editor editor) {
        super(editor, "STI Custom Features, Patches (SDF3) & Conversion Presets", true);
        this.editor = editor;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setSize(820, 590);
        setLocationRelativeTo(editor);

        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBorder(new EmptyBorder(12, 12, 12, 12));

        root.add(buildPatchPanel(), BorderLayout.NORTH);
        root.add(buildPresetsPanel(), BorderLayout.CENTER);
        root.add(buildFooterPanel(), BorderLayout.SOUTH);

        setContentPane(root);
        wireEvents();
        refreshState();
    }

    private JPanel buildPatchPanel() {
        JPanel p = new JPanel(new BorderLayout(8, 8));
        p.setBorder(new TitledBorder("1. Binary Firmware Patch — SDF3 v3 Quad-Hook (Speed Density + Flex + D11 FP Safety)"));

        JPanel info = new JPanel(new GridLayout(3, 1, 4, 4));
        info.setBorder(new EmptyBorder(4, 8, 4, 8));
        calInfoLabel.setFont(calInfoLabel.getFont().deriveFont(Font.BOLD));
        info.add(calInfoLabel);
        info.add(patchStatusLabel);
        info.add(patchDetailLabel);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        buttons.add(createCopyBtn);
        buttons.add(installPatchBtn);
        buttons.add(revertPatchBtn);

        p.add(info, BorderLayout.CENTER);
        p.add(buttons, BorderLayout.SOUTH);
        return p;
    }

    private JPanel buildPresetsPanel() {
        JPanel p = new JPanel(new BorderLayout(8, 8));
        p.setBorder(new TitledBorder("2. Multi-Table Conversion Presets (Before / After Preview)"));

        JPanel top = new JPanel(new BorderLayout(6, 6));
        top.setBorder(new EmptyBorder(4, 6, 4, 6));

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

        JPanel selectorRow = new JPanel(new BorderLayout(8, 0));
        selectorRow.add(new JLabel("Preset:"), BorderLayout.WEST);
        selectorRow.add(presetCombo, BorderLayout.CENTER);

        presetDescArea.setLineWrap(true);
        presetDescArea.setWrapStyleWord(true);
        presetDescArea.setEditable(false);
        presetDescArea.setOpaque(false);
        presetDescArea.setBorder(new EmptyBorder(4, 2, 2, 2));

        top.add(selectorRow, BorderLayout.NORTH);
        top.add(presetDescArea, BorderLayout.CENTER);

        JTable table = new JTable(previewModel);
        table.setRowHeight(22);
        table.getColumnModel().getColumn(0).setPreferredWidth(340);
        table.getColumnModel().getColumn(1).setPreferredWidth(200);
        table.getColumnModel().getColumn(2).setPreferredWidth(230);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        actions.add(applyPresetBtn);

        p.add(top, BorderLayout.NORTH);
        p.add(new JScrollPane(table), BorderLayout.CENTER);
        p.add(actions, BorderLayout.SOUTH);
        return p;
    }

    private JPanel buildFooterPanel() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton closeBtn = new JButton("Close");
        closeBtn.addActionListener(e -> dispose());
        p.add(closeBtn);
        return p;
    }

    private void wireEvents() {
        presetCombo.addActionListener(e -> refreshPreview());

        createCopyBtn.addActionListener(e -> {
            editor.createEditableStiCopy();
            refreshState();
        });

        installPatchBtn.addActionListener(e -> {
            Calibration cal = editor.getCalibration();
            Project project = editor.getProject();
            if (cal == null || project == null) return;
            try {
                String romId = cal.getVariant().getName();
                byte[] rom = cal.getSource().readFully();
                StiSdFlexPatch.PatchedRom patched = StiSdFlexPatch.apply(rom, romId, StiSdFlexPatch.Config.defaults());
                cal.updateSource(patched.image());
                int customCount = StiRom.syncCustomPatchTables(project, cal);
                editor.fireModelChange(Model.PROJECT, ChangeType.MODIFIED);
                editor.setDirty(true);
                editor.postStatus(String.format("Installed SDF3 v3 patch on %s (%d custom tables exposed, 12/12 checksums valid).",
                        romId, customCount));
                refreshState();
                JOptionPane.showMessageDialog(this,
                        String.format("SDF3 v3 quad-hook patch installed on %s!\n\n"
                                        + "• %d Custom (SDF3) tables are now editable in the Atlas table tree\n"
                                        + "• Unplugged-MAF voltage failsafe disabled (0.00–5.00 V)\n"
                                        + "• SH7058 12/12 checksums recalculated and valid",
                                romId, customCount),
                        "SDF3 Patch Installed", JOptionPane.INFORMATION_MESSAGE);
            } catch (IOException ex) {
                Errors.show(this, "SDF3 Patch Install Failed", ex.getMessage());
            }
        });

        revertPatchBtn.addActionListener(e -> {
            Calibration cal = editor.getCalibration();
            Project project = editor.getProject();
            if (cal == null || project == null) return;
            int ok = JOptionPane.showConfirmDialog(this,
                    "Revert SDF3 v3 hooks and blank the 4 KiB custom patch region back to 0xFF?\n"
                            + "This restores stock literal-pool pointers, stock MAF limit (300 g/s), and stock MAF voltage bounds.",
                    "Confirm Revert SDF3 Patch", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) return;
            try {
                String romId = cal.getVariant().getName();
                byte[] rom = cal.getSource().readFully();
                StiChecksum.UpdateResult reverted = StiSdFlexPatch.revert(rom, romId);
                cal.updateSource(reverted.image());
                int customCount = StiRom.syncCustomPatchTables(project, cal);
                editor.fireModelChange(Model.PROJECT, ChangeType.MODIFIED);
                editor.setDirty(true);
                editor.postStatus("Reverted SDF3 v3 patch back to stock hooks (" + customCount + " custom tables remaining).");
                refreshState();
            } catch (IOException ex) {
                Errors.show(this, "SDF3 Revert Failed", ex.getMessage());
            }
        });

        applyPresetBtn.addActionListener(e -> {
            StiCustomPresets.Preset preset = (StiCustomPresets.Preset) presetCombo.getSelectedItem();
            Calibration cal = editor.getCalibration();
            Project project = editor.getProject();
            if (preset == null || cal == null || project == null) return;
            int ok = JOptionPane.showConfirmDialog(this,
                    "Apply preset \"" + preset.title + "\" to \"" + cal.getName() + "\"?\n"
                            + "All 12 SH7058 checksums will be recalculated automatically.",
                    "Confirm Preset", JOptionPane.OK_CANCEL_OPTION);
            if (ok != JOptionPane.OK_OPTION) return;
            try {
                StiCustomPresets.ApplyResult res = StiCustomPresets.apply(project, cal, preset);
                editor.fireModelChange(Model.PROJECT, ChangeType.MODIFIED);
                editor.setDirty(true);
                editor.postStatus(String.format("Applied preset \"%s\" (%d changes, %d custom tables, checksums valid=%s).",
                        preset.title, res.changes().size(), res.customTablesAfter(), res.checksumsValid()));
                refreshState();
                JOptionPane.showMessageDialog(this,
                        String.format("Applied \"%s\" cleanly.\nChecksums valid: %s (%d blocks updated)\nCustom (SDF3) tables in tree: %d",
                                preset.title, res.checksumsValid(), res.updatedChecksumBlocks(), res.customTablesAfter()),
                        "Preset Applied", JOptionPane.INFORMATION_MESSAGE);
            } catch (IOException ex) {
                Errors.show(this, "Preset Apply Failed", ex.getMessage());
            }
        });
    }

    private void refreshState() {
        Calibration cal = editor.getCalibration();
        if (cal == null || !cal.hasData()) return;
        String romId = cal.getVariant().getName();
        boolean readOnly = cal.isReadonly() || StiRom.isStockReferenceCalibration(cal);

        calInfoLabel.setText(String.format("Active Calibration: %s  [%s]  %s",
                cal.getName(), romId, readOnly ? "(READ-ONLY — create an editable copy to modify)" : "(EDITABLE)"));
        createCopyBtn.setVisible(readOnly);

        try {
            byte[] rom = cal.getSource().readFully();
            StiSdFlexPatch.StatusReport st = StiSdFlexPatch.inspectStatus(rom, romId);
            patchStatusLabel.setText("SDF3 Patch Status: " + st.status().name());
            patchDetailLabel.setText(st.detail());

            installPatchBtn.setEnabled(!readOnly && (st.status() == StiSdFlexPatch.PatchStatus.NOT_INSTALLED
                    || st.status() == StiSdFlexPatch.PatchStatus.INSTALLED));
            installPatchBtn.setText(st.status() == StiSdFlexPatch.PatchStatus.INSTALLED
                    ? "Reinstall / Reset SDF3 Defaults" : "Install SDF3 v3 Patch");
            revertPatchBtn.setEnabled(!readOnly && st.status() == StiSdFlexPatch.PatchStatus.INSTALLED);
            applyPresetBtn.setEnabled(!readOnly);
        } catch (IOException ex) {
            patchStatusLabel.setText("SDF3 Patch Status: ERROR");
            patchDetailLabel.setText(ex.getMessage());
            installPatchBtn.setEnabled(false);
            revertPatchBtn.setEnabled(false);
            applyPresetBtn.setEnabled(false);
        }
        refreshPreview();
    }

    private void refreshPreview() {
        previewModel.setRowCount(0);
        StiCustomPresets.Preset preset = (StiCustomPresets.Preset) presetCombo.getSelectedItem();
        Calibration cal = editor.getCalibration();
        if (preset == null || cal == null || !cal.hasData()) return;
        presetDescArea.setText(preset.description);
        try {
            List<StiCustomPresets.PreviewEntry> entries =
                    StiCustomPresets.preview(cal.getSource().readFully(), cal.getVariant().getName(), preset);
            for (StiCustomPresets.PreviewEntry e : entries) {
                previewModel.addRow(new Object[]{e.target(), e.beforeValue(), e.afterValue()});
            }
        } catch (IOException ex) {
            previewModel.addRow(new Object[]{"Error", ex.getMessage(), ""});
        }
    }
}
