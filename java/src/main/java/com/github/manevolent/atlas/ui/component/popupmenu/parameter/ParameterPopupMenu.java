package com.github.manevolent.atlas.ui.component.popupmenu.parameter;

import com.github.manevolent.atlas.model.MemoryParameter;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.tab.ParametersTab;
import com.github.manevolent.atlas.ui.util.Menus;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.tree.TreeNode;

public class ParameterPopupMenu extends ParametersTabPopupMenu {
    public ParameterPopupMenu(ParametersTab tab) {
        super(tab);
    }

    @Override
    public Editor getEditor() {
        return getParent().getEditor();
    }

    @Override
    protected void initComponent(JPopupMenu menu) {
        ParametersTab tab = getParent();
        JTree tree = tab.getTree();


        menu.add(Menus.item(CarbonIcons.ADD, "Add to Gauge Set", e -> {
            MemoryParameter toAdd = tab.getItem((TreeNode) tab.getTree().getLastSelectedPathComponent());
            if (toAdd == null) {
                return;
            }

            getEditor().getGaugesTab().addGauge(toAdd);
        }));

        menu.add(Menus.item(CarbonIcons.TAG_EDIT, "Edit", e -> {
            TreeNode lastSelected = (TreeNode) tree.getLastSelectedPathComponent();
            tab.open(tab.getPath(lastSelected));
        }));

        menu.addSeparator();

        menu.add(Menus.item(CarbonIcons.EDIT, "Rename...", e -> {
            MemoryParameter selected = getParent().getSelectedItem();
            tab.renameParameter(selected);
        }));

        menu.addSeparator();

        menu.add(Menus.item(CarbonIcons.DATA_TABLE_REFERENCE, "New Parameter...", e -> {
            getEditor().newParameter();
        }));

        menu.add(Menus.item(CarbonIcons.COPY, "Copy...", e -> {
            TreeNode lastSelected = (TreeNode) tree.getLastSelectedPathComponent();
            tab.defineCopy(tab.getPath(lastSelected));
        }));

        menu.addSeparator();

        menu.add(Menus.item(CarbonIcons.DELETE, "Delete", e -> {
            MemoryParameter toDelete = tab.getItem((TreeNode) tab.getTree().getLastSelectedPathComponent());
            if (toDelete == null) {
                return;
            }

            tab.delete(toDelete);
        }));
    }
}
