package com.github.manevolent.atlas.ui.settings;

import com.github.manevolent.atlas.math.InterpolationType;
import com.github.manevolent.atlas.settings.Settings;
import com.github.manevolent.atlas.ui.settings.field.*;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import java.awt.*;
import java.util.List;

public class TableEditorSettingPage extends BasicSettingPage {
    public TableEditorSettingPage(Frame parent) {
        super(parent, CarbonIcons.DATA_TABLE, "Table Editor");
    }

    @Override
    protected List<SettingField> createFields() {
        return List.of(
                new CheckboxSettingField(
                        "Show 3D View", "Show the 3D visualization in the table editor",
                        Settings.TABLE_EDITOR_3D_VIEW
                ),
                new CheckboxSettingField(
                        "Show Stacked View", "Show the stacked visualization in the table editor",
                        Settings.TABLE_EDITOR_STACKED_VIEW
                ),
                new CheckboxSettingField(
                        "Live Axis Data", "Poll the vehicle for axis values",
                        Settings.TABLE_EDITOR_LIVE
                ),
                new CheckboxSettingField(
                        "Axis-aware Interpolation", "Weigh axis values when interpolate cells",
                        Settings.TABLE_EDITOR_AXIS_AWARE_INTERP
                ),
                new EnumSettingField<>(
                        "Interpolation Type", "Select the function to use when interpolating table values",
                        InterpolationType.class,
                        Settings.TABLE_EDITOR_INTERP_TYPE
                )
        );
    }
}
