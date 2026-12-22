package com.github.manevolent.atlas.ui.settings;

import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.ui.settings.field.LabelSettingField;
import com.github.manevolent.atlas.ui.settings.field.SettingField;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import java.awt.Frame;
import java.util.List;

public class ConnectionSettingPage extends BasicSettingPage {
    public ConnectionSettingPage(Frame parent, Project project) {
        super(parent, CarbonIcons.PLUG, "Connection");
    }

    @Override
    protected List<SettingField> createFields() {
        return List.of(new LabelSettingField("Atlas-STI", new JLabel("All projects run offline."),
                new JLabel("For read-only diagnostics, use Calibration > OBDX Pro VX.")));
    }
}
