package com.github.manevolent.atlas.ui.component.popupmenu.parameter;

import com.github.manevolent.atlas.model.MemoryParameter;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.tab.ParametersTreeTab;
import com.github.manevolent.atlas.ui.util.Menus;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.tree.TreeNode;

public class ParameterPopupMenu extends ParametersTabPopupMenu {
    public ParameterPopupMenu(ParametersTreeTab tab) {
        super(tab);
    }

    @Override
    public Editor getEditor() {
        return getParent().getEditor();
    }

    @Override
    protected void initComponent(JPopupMenu menu) {
        ParametersTreeTab tab = getParent();
        JTree tree = tab.getTree();

        menu.add(Menus.item(CarbonIcons.DATA_TABLE_REFERENCE, "New Parameter...", e -> {
            getEditor().newParameter();
        }));

        menu.addSeparator();

        menu.add(Menus.item(CarbonIcons.CHART_CUSTOM, "Edit Parameter...", e -> {
            TreeNode lastSelected = (TreeNode) tree.getLastSelectedPathComponent();
            tab.define(tab.getPath(lastSelected));
        }));
        menu.add(Menus.item(CarbonIcons.COPY, "Copy Parameter...", e -> {
            TreeNode lastSelected = (TreeNode) tree.getLastSelectedPathComponent();
            tab.defineCopy(tab.getPath(lastSelected));
        }));

        menu.addSeparator();

        menu.add(Menus.item(CarbonIcons.DELETE, "Delete Parameter", e -> {
            MemoryParameter toDelete = tab.getItem((TreeNode) tab.getTree().getLastSelectedPathComponent());
            if (toDelete == null) {
                return;
            }

            tab.delete(toDelete);
        }));
    }
}
