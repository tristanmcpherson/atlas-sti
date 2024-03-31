package com.github.manevolent.atlas.ui.component.tab;

import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.util.Icons;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;

public class GaugesTab extends Tab {
    public GaugesTab(Editor editor, JTabbedPane pane) {
        super(editor, pane);
    }

    @Override
    protected void initComponent(JPanel component) {

    }

    @Override
    public String getTitle() {
        return "Gauges";
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.METER);
    }
}
