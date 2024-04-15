package com.github.manevolent.atlas.ui.component.tab;

import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.component.popupmenu.table.FolderPopupMenu;
import com.github.manevolent.atlas.ui.component.popupmenu.table.TablePopupMenu;
import com.github.manevolent.atlas.ui.component.table.TableDefinitionEditor;
import com.github.manevolent.atlas.ui.component.table.TableEditor;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.util.Icons;
import com.github.manevolent.atlas.ui.Editor;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.tree.*;
import java.util.*;
import java.util.List;
import java.util.logging.Level;
import java.util.regex.Pattern;

import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;
import static javax.swing.JOptionPane.QUESTION_MESSAGE;

public class TablesTab extends TreeTab<Table> {
    private JPopupMenu tablePopupMenu;
    private JPopupMenu folderPopupMenu;

    public TablesTab(Editor form, JTabbedPane tabbedPane) {
        super(form, tabbedPane);
    }

    @Override
    public String getTitle() {
        return "Tables";
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.DATA_TABLE, getTextColor());
    }

    @Override
    public List<Table> getItems() {
        return getProject().getTables();
    }

    @Override
    protected void openItem(Table item) {
        getEditor().openTable(item);
    }

    @Override
    protected void initComponent(JPanel panel) {
        super.initComponent(panel);

        tablePopupMenu = new TablePopupMenu(this).getComponent();
        folderPopupMenu = new FolderPopupMenu(this).getComponent();
    }

    @Override
    protected JPopupMenu getPopupMenu(TreeNode node) {
        if (node instanceof TreeTab.LeafNode<?>) {
            return tablePopupMenu;
        } else if (node != null) {
            return folderPopupMenu;
        } else {
            return null;
        }
    }

    public void renameTables(TreeNode node) {
        if (node == null) {
            return;
        }

        List<Table> tables = getItemsUnder(node);
        if (tables.isEmpty()) {
            return;
        }

        String oldFolderName = node.toString();
        String newFolderName = (String) JOptionPane.showInputDialog(getEditor(),
                "Specify a name",
                "Rename Table(s)",
                QUESTION_MESSAGE, null, null, node.toString());

        if (newFolderName == null || newFolderName.isBlank()) {
            return;
        }

        List<String> nodes = new ArrayList<>();
        while ((node = node.getParent()) != null) {
            if (node.getParent() == null) break; // This is the root node, which has no name

            nodes.addFirst(node.toString());
        }

        List<String> oldNodes = new ArrayList<>(nodes);
        oldNodes.add(oldFolderName);
        String oldPrefix = String.join(" - ", oldNodes);

        List<String> newNodes = new ArrayList<>(nodes);
        newNodes.add(newFolderName);
        String newPrefix = String.join(" - ", newNodes);

        tables.forEach(table -> {
            String newName = table.getName().replaceFirst("^" + Pattern.quote(oldPrefix), newPrefix);
            table.setName(newName);
            getEditor().fireModelChange(Model.TABLE, ChangeType.MODIFIED);
        });
    }

    public void deleteTables(TreeNode node) {
        if (node == null || node instanceof TreeTab.LeafNode<?>) {
            return;
        }

        List<Table> tables = getItemsUnder(node);
        if (tables.isEmpty()) {
            return;
        }

        boolean allClosed = tables.stream()
                .allMatch(table -> getParent().getOpenWindows(table).stream().allMatch(Window::close));

        if (!allClosed) {
            return;
        }

        if (JOptionPane.showConfirmDialog(getParent(),
                "Are you sure you want to delete " + tables.size() + " table(s)?",
                "Delete Folder",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return;
        }

        tables.forEach(table -> {
            getParent().getProject().removeTable(table);
            Log.ui().log(Level.INFO, "Removed " + table.getName());
        });

        getEditor().fireModelChange(Model.TABLE, ChangeType.REMOVED);
    }

    public void define(TreePath selPath) {
        if (selPath == null) {
            return;
        }

        Object last = selPath.getLastPathComponent();
        if (last instanceof TreeTab.LeafNode<?>) {
            //noinspection unchecked
            getParent().openTableDefinition(((LeafNode<Table>)last).getItem());
        }
    }

    public void defineCopy(TreePath selPath) {
        if (selPath == null) {
            return;
        }

        Object last = selPath.getLastPathComponent();

        if (last instanceof TreeTab.LeafNode<?>) {
            //noinspection unchecked
            Table table = ((LeafNode<Table>)last).getItem();
            table = table.copy();

            String newTableName = (String) JOptionPane.showInputDialog(getEditor(),
                    "Specify a name",
                    "New Table",
                    QUESTION_MESSAGE, null, null, table.getName() + " (Copy)");

            if (newTableName == null || newTableName.isBlank()) {
                return;
            }

            table.setName(newTableName);
            getParent().openTableDefinition(table);
        }
    }

    @Override
    public void onModelChanged(Model model, ChangeType changeType) {
        super.onModelChanged(model, changeType);

        if (model == Model.TABLE) {
            update();
        }
    }
}
