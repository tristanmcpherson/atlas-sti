package com.github.manevolent.atlas.ui.component.table;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.ui.component.AtlasComponent;
import com.jogamp.opengl.awt.GLJPanel;

public abstract class TableVisualizer extends AtlasComponent<GLJPanel, TableEditor> {
    protected TableVisualizer(TableEditor editor) {
        super(editor);
    }

    protected Table getTable() {
        return getParent().getTable();
    }

    protected Calibration getCalibration() {
        return getParent().getCalibration();
    }
}
