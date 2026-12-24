package com.github.manevolent.atlas.ui.component.menu.editor;

import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.dialog.RotationalIdleDialog;
import com.github.manevolent.atlas.ui.dialog.StiCarSimDialog;
import com.github.manevolent.atlas.ui.util.Menus;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;

public class SimulationMenu extends EditorMenu {
    public SimulationMenu(Editor editor) {
        super(editor);
    }

    @Override
    protected void initComponent(JMenu menu) {
        menu.setText("Simulation");

        menu.add(Menus.item(CarbonIcons.DASHBOARD, "2015 STI SH-2E Car Simulator...",
                e -> StiCarSimDialog.open(getEditor())));
        menu.add(Menus.item(CarbonIcons.METER_ALT, "Rotational Idle Simulator (offline)...",
                e -> RotationalIdleDialog.open(getEditor())));
    }
}
