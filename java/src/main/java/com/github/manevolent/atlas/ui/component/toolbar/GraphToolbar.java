package com.github.manevolent.atlas.ui.component.toolbar;

import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.datalog.DatalogPage;
import com.github.manevolent.atlas.ui.component.datalog.DatalogWindow;
import com.github.manevolent.atlas.ui.component.graph.GraphWindow;
import com.github.manevolent.atlas.ui.util.Fonts;
import com.github.manevolent.atlas.ui.util.Icons;
import com.github.manevolent.atlas.ui.util.Labels;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import java.awt.*;

public class GraphToolbar extends Toolbar<GraphWindow> {
    private JButton deleteButton, renameButton;

    public GraphToolbar(GraphWindow editor) {
        super(editor);
    }

    @Override
    public Editor getEditor() {
        return getParent().getEditor();
    }

    @Override
    protected void preInitComponent(JToolBar toolbar) {
        super.preInitComponent(toolbar);

        toolbar.setOrientation(JToolBar.HORIZONTAL);
        toolbar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Color.GRAY.darker()));
    }

    @Override
    protected void initComponent(JToolBar toolbar) {
        toolbar.add(makeButton(CarbonIcons.ADD, "addPage", "Create new module", (e) -> {
            getParent().newModule();
        }));

        toolbar.add(deleteButton = makeButton(CarbonIcons.DELETE, "deletePage", "Delete module", (e) -> {
            getParent().deleteModule();
        }));

        toolbar.add(renameButton = makeButton(CarbonIcons.EDIT, "renamePage", "Rename module", (e) -> {
            getParent().renameModule();
        }));

    }

    public void update() {
        deleteButton.setEnabled(getParent().getActivePage() != null);
        renameButton.setEnabled(getParent().getActivePage() != null);
    }
}
