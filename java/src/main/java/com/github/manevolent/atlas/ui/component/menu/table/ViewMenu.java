package com.github.manevolent.atlas.ui.component.menu.table;

import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.model.node.GraphNode;
import com.github.manevolent.atlas.model.node.TableNode;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.table.TableEditor;
import com.github.manevolent.atlas.ui.util.Errors;
import com.github.manevolent.atlas.ui.util.Menus;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;

public class ViewMenu extends TableEditorMenu {
    public ViewMenu(TableEditor editor) {
        super(editor);
    }

    @Override
    public Editor getEditor() {
        return getParent().getEditor();
    }

    public Table getTable() {
        return getParent().getTable();
    }

    @Override
    protected void initComponent(JMenu menu) {
        menu.setText("View");

        menu.add(Menus.item(CarbonIcons.SEARCH, "Find in Graph", e -> {
            GraphNode node = getProject().getGraphNodes().stream()
                    .filter(m -> m instanceof TableNode tableNode && tableNode.getTable() == getTable())
                    .findFirst().orElse(null);

            if (node != null) {
                getEditor().openNode(node);
            } else {
                Errors.show(getEditor(), "Table Not Found", getTable().getName() + " is not defined in any node graph.");
            }
        }));
    }
}
