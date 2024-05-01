package com.github.manevolent.atlas.ui.settings;

import com.github.manevolent.atlas.settings.Settings;
import com.github.manevolent.atlas.ui.settings.field.CheckboxSettingField;
import com.github.manevolent.atlas.ui.settings.field.SettingField;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import java.awt.*;
import java.util.List;

public class GraphEditorSettingPage extends BasicSettingPage {
    public GraphEditorSettingPage(Frame parent) {
        super(parent, CarbonIcons.DATA_VIS_3, "Graph Editor");
    }

    @Override
    protected List<SettingField> createFields() {
        return List.of(
                new CheckboxSettingField(
                        "Live Parameter Data", "Poll the vehicle for visible parameter values",
                        Settings.GRAPH_EDITOR_LIVE
                ),
                new CheckboxSettingField(
                        "Draw Gridlines", "Draw grid lines in the background of the graph editor",
                        Settings.GRAPH_EDITOR_DRAW_GRID_LINES
                )
        );
    }
}
