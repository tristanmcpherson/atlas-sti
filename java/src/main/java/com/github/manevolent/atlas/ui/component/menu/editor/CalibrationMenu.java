package com.github.manevolent.atlas.ui.component.menu.editor;

import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.dialog.RotationalIdleDialog;
import com.github.manevolent.atlas.ui.dialog.StiCarSimDialog;
import com.github.manevolent.atlas.ui.dialog.StiCustomFeaturesDialog;
import com.github.manevolent.atlas.ui.util.Menus;
import com.github.manevolent.atlas.ui.util.Tools;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;

public class CalibrationMenu extends EditorMenu {
    public CalibrationMenu(Editor editor) {
        super(editor);
    }

    @Override
    protected void initComponent(JMenu menu) {
        menu.setText("Calibration");

        menu.add(Menus.item(CarbonIcons.PLUG, "OBDX Pro VX - USB Diagnostics...",
                e -> getEditor().openVxDiagnostics()));
        menu.add(Menus.item(CarbonIcons.METER_ALT, "Rotational Idle (offline)...",
                e -> RotationalIdleDialog.open(getEditor())));
        menu.add(Menus.item(CarbonIcons.DASHBOARD, "2015 STI SH-2E Car Simulator & SD/Flex Patch...",
                e -> StiCarSimDialog.open(getEditor())));
        menu.add(Menus.item(CarbonIcons.SETTINGS_ADJUST, "STI Custom Features, Patches (SDF3) & Presets...",
                e -> StiCustomFeaturesDialog.open(getEditor())));
        menu.addSeparator();
        menu.add(Menus.item(CarbonIcons.COPY_FILE, "New Editable Tuning Copy...",
                e -> getEditor().createEditableStiCopy()));
        menu.add(Menus.item(CarbonIcons.CHECKMARK_OUTLINE, "Verify / Fix STI Checksums...",
                e -> getEditor().verifyOrFixStiChecksums()));
        menu.add(Menus.item(CarbonIcons.FETCH_UPLOAD, "Apply Other Calibration (offline)...", e -> {
            if (getEditor().getCalibration() == null || getEditor().getProject().getCalibrations().size() < 2) {
                JOptionPane.showMessageDialog(getEditor(), "Open a project with at least two calibrations to compare.");
                return;
            }
            Tools.applyCalibration(getEditor(), item -> true);
        }));
    }
}
