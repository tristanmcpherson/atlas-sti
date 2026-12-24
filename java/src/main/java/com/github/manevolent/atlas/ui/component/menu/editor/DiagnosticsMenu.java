package com.github.manevolent.atlas.ui.component.menu.editor;

import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.util.Menus;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;

public class DiagnosticsMenu extends EditorMenu {
    public DiagnosticsMenu(Editor editor) {
        super(editor);
    }

    @Override
    protected void initComponent(JMenu menu) {
        menu.setText("Diagnostics");

        menu.add(Menus.item(CarbonIcons.PLUG, "OBDX Pro VX - USB Diagnostics...",
                e -> getEditor().openVxDiagnostics()));
        menu.add(Menus.item(CarbonIcons.CHART_AVERAGE, "Open Data Logging",
                e -> getEditor().openDataLogging()));
    }
}
