package com.github.manevolent.atlas.ui.component.popupmenu.parameter;

import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.popupmenu.table.TablesTabPopupMenu;
import com.github.manevolent.atlas.ui.component.tab.ParametersTreeTab;
import com.github.manevolent.atlas.ui.component.tab.TablesTab;
import com.github.manevolent.atlas.ui.util.Menus;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.tree.TreeNode;

public class FolderPopupMenu extends ParametersTabPopupMenu {
    public FolderPopupMenu(ParametersTreeTab tab) {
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

        menu.add(Menus.item(CarbonIcons.DATA_TABLE_REFERENCE, "New Table...", e -> {
            tab.getParent().newTable();
        }));

        menu.addSeparator();

        menu.add(Menus.item(CarbonIcons.EXPAND_ALL, "Expand All", e -> {
            TreeNode selected = (TreeNode) tree.getLastSelectedPathComponent();
            tab.expandAll(selected);
        }));

        menu.addSeparator();

        menu.add(Menus.item(CarbonIcons.EDIT, "Rename Folder...", e -> {
            TreeNode selected = (TreeNode) tree.getLastSelectedPathComponent();
            tab.renameParameters(selected);
        }));

        menu.add(Menus.item(CarbonIcons.DELETE, "Delete Folder", e -> {
            TreeNode selected = (TreeNode) tree.getLastSelectedPathComponent();
            tab.deleteParameters(selected);
        }));
    }
}
