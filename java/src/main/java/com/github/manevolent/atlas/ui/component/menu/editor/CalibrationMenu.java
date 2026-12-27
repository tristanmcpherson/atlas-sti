package com.github.manevolent.atlas.ui.component.menu.editor;

import com.github.manevolent.atlas.ui.Editor;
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

        menu.add(Menus.item(CarbonIcons.SETTINGS_ADJUST, "Patch & Feature Manager...",
                e -> getEditor().openStiPatchManager(0)));
        menu.add(Menus.item(CarbonIcons.FLASH_FILLED, "Real-Time RAM Tuning (RTT)...",
                e -> getEditor().openStiRealTimeTuning()));
        menu.add(Menus.item(CarbonIcons.WARNING_OTHER, "DTC Checklist Editor...",
                e -> getEditor().openDTCs()));
        menu.add(Menus.item(CarbonIcons.MAGIC_WAND, "Conversion Presets...",
                e -> getEditor().openStiPatchManager(2)));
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
