package com.github.manevolent.atlas.ui.settings.field;

import javax.swing.*;

public interface SettingField {

    String getName();

    String getTooltip();

    JComponent getInputComponent();

    boolean apply();

    boolean isDirty();

    default int getLabelAlignment() {
        return SwingConstants.CENTER;
    }

}