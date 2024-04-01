package com.github.manevolent.atlas.ui.component.table;

import com.github.manevolent.atlas.ui.component.AtlasComponent;
import com.jogamp.opengl.awt.GLJPanel;

public abstract class TableVisualizer extends AtlasComponent<GLJPanel, TableEditor> {
    protected TableVisualizer(TableEditor editor) {
        super(editor);
    }
}
