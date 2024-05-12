package com.github.manevolent.atlas.ui.component.popupmenu.tree;

import com.github.manevolent.atlas.model.MemoryParameter;
import com.github.manevolent.atlas.model.Scale;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.model.node.GraphModule;
import com.github.manevolent.atlas.model.node.GraphNode;
import com.github.manevolent.atlas.model.node.TableNode;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.popupmenu.PopupMenu;
import com.github.manevolent.atlas.ui.component.tab.ProjectTreeTab;
import com.github.manevolent.atlas.ui.component.tab.TreeTab;
import com.github.manevolent.atlas.ui.component.table.TableEditor;
import com.github.manevolent.atlas.ui.util.Inputs;
import com.github.manevolent.atlas.ui.util.Menus;
import org.kordamp.ikonli.carbonicons.CarbonIcons;
import org.kordamp.ikonli.fontawesome5.FontAwesomeSolid;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreeNode;

public class ProjectTreePopupMenu extends PopupMenu<ProjectTreeTab> {
    public ProjectTreePopupMenu(ProjectTreeTab editor) {
        super(editor);
    }

    @Override
    public Editor getEditor() {
        return getParent().getEditor();
    }

    @Override
    protected void initComponent(JPopupMenu menu) {
        ProjectTreeTab tab = getParent();
        JTree tree = tab.getTree();
        TreeNode selectedNode = (TreeNode) tree.getLastSelectedPathComponent();
        TreeTab.Item selectedItem = tab.getItem(selectedNode);

        if (selectedItem != null) {
            if (selectedItem instanceof Table) {
                menu.add(Menus.item(CarbonIcons.LAUNCH, "Open " + selectedNode.toString(),
                        e -> tab.openItem(selectedItem)));
            }

            menu.add(Menus.item(selectedItem.getTreeIcon(), "Edit " + selectedNode.toString(),
                    e -> tab.define(selectedItem)));
        }

        if (selectedItem instanceof MemoryParameter parameter) {
            menu.add(Menus.item(CarbonIcons.ADD, "Add to Gauge Set",
                    e -> getEditor().getGaugesTab().addGauge(parameter)));
        }

        if (selectedItem instanceof Scale scale) {
            menu.add(Menus.item(FontAwesomeSolid.VIAL, "Test Value...",
                    e -> Inputs.testOperation(getEditor(), scale)));
        } else if (selectedItem instanceof MemoryParameter parameter) {
            menu.add(Menus.item(FontAwesomeSolid.VIAL, "Test Value...",
                    e -> Inputs.testOperation(getEditor(), parameter.getScale())));
        }

        if (selectedItem != null) {
            menu.addSeparator();
        }

        JMenu newMenu = new JMenu("New");
        newMenu.add(Menus.item(CarbonIcons.DATA_TABLE_REFERENCE, "Table", e -> getEditor().newTable()));
        newMenu.add(Menus.item(CarbonIcons.CHART_CUSTOM, "Parameter", e -> getEditor().newParameter()));
        newMenu.add(Menus.item(CarbonIcons.DATA_SET, "Format", e -> getEditor().newFormat()));
        newMenu.add(Menus.item(CarbonIcons.DATA_VIS_3, "Graph", e -> getEditor().newGraph()));
        menu.add(newMenu);

        menu.addSeparator();

        if (selectedItem instanceof Table table) {
            GraphNode node = getProject().getGraphNodes().stream()
                    .filter(m -> m instanceof TableNode tableNode && tableNode.getTable() == table)
                    .findFirst().orElse(null);

            if (node != null) {
                menu.add(Menus.item(CarbonIcons.SEARCH, "Find in Graph", e -> getEditor().openNode(node)));
                menu.addSeparator();
            }
        }

        if (selectedItem != null) {
            menu.add(Menus.item(CarbonIcons.EDIT, "Rename...", e -> tab.renameItem(selectedItem)));
        } else if (selectedNode != null) {
            menu.add(Menus.item(CarbonIcons.EDIT, "Rename...", e -> tab.renameFolder(selectedNode)));
        }

        if (selectedNode instanceof TreeTab.LeafNode<?> leafNode) {
            menu.add(Menus.item(CarbonIcons.COPY, "Copy...", e -> tab.defineCopy(leafNode)));
        }

        if (selectedItem != null) {
            menu.add(Menus.item(CarbonIcons.DELETE, "Delete", e -> tab.deleteItem(selectedItem)));
        } else if (selectedNode != null) {
            menu.add(Menus.item(CarbonIcons.DELETE, "Delete", e -> tab.deleteFolder(selectedNode)));
        }

        if (selectedNode instanceof DefaultMutableTreeNode) {
            menu.addSeparator();

            menu.add(Menus.item(CarbonIcons.EXPAND_ALL, "Expand All", e -> {
                TreeNode selected = (TreeNode) tree.getLastSelectedPathComponent();
                tab.expandAll(selected);
            }));
        }

        if (selectedItem instanceof Table table) {
            menu.addSeparator();

            menu.add(Menus.item(CarbonIcons.EXPORT, "Export Table...", e -> {
                TableEditor.exportTable(getEditor(), table, getEditor().getCalibration());
            }));
        }
    }

    public void update() {
        reinitialize();
    }
}
