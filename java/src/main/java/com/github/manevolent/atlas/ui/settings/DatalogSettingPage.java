package com.github.manevolent.atlas.ui.settings;

import com.github.manevolent.atlas.settings.Setting;
import com.github.manevolent.atlas.settings.Settings;
import com.github.manevolent.atlas.ui.settings.field.IntegerSettingField;
import com.github.manevolent.atlas.ui.settings.field.SettingField;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import java.awt.*;
import java.util.List;

public class DatalogSettingPage extends BasicSettingPage {
    public DatalogSettingPage(Frame parent) {
        super(parent, CarbonIcons.CHART_AVERAGE, "Data Logging");
    }

    @Override
    protected List<SettingField> createFields() {
        return List.of(
                new IntegerSettingField(
                        "Polling Frequency (Hz)", "The datalog/gauge datapoint polling frequency, in hertz",
                        Settings.get(Settings.DATALOG_FREQUENCY),
                        1, 1000,
                        appliedValue -> {
                            Settings.set(Settings.DATALOG_FREQUENCY, appliedValue);
                            return true;
                        },
                        changed -> { }
                )
        );
    }
}
