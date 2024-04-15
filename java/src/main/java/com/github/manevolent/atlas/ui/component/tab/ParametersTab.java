package com.github.manevolent.atlas.ui.component.tab;

import com.github.manevolent.atlas.model.MemoryParameter;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.component.popupmenu.parameter.FolderPopupMenu;
import com.github.manevolent.atlas.ui.component.popupmenu.parameter.ParameterPopupMenu;
import com.github.manevolent.atlas.ui.component.table.TableDefinitionEditor;
import com.github.manevolent.atlas.ui.component.table.TableEditor;
import com.github.manevolent.atlas.ui.util.Icons;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;
import static javax.swing.JOptionPane.QUESTION_MESSAGE;

public class ParametersTab extends TreeTab<MemoryParameter> {
    private JPopupMenu parameterPopupMenu;
    private JPopupMenu folderPopupMenu;

    public ParametersTab(Editor editor, JTabbedPane pane) {
        super(editor, pane);
    }

    @Override
    public String getTitle() {
        return "Parameters";
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.ACTIVITY, getTextColor());
    }

    @Override
    public Collection<MemoryParameter> getItems() {
        Project project = getProject();
        if (project != null) {
            return getProject().getParameters();
        } else {
            return Collections.emptyList();
        }
    }

    @Override
    protected void initComponent(JPanel panel) {
        super.initComponent(panel);

        parameterPopupMenu = new ParameterPopupMenu(this).getComponent();
        folderPopupMenu = new FolderPopupMenu(this).getComponent();
    }

    @Override
    protected void openItem(MemoryParameter item) {
        getParent().openParameter(item);
    }

    @Override
    protected JPopupMenu getPopupMenu(TreeNode node) {
        if (node instanceof TreeTab.LeafNode<?>) {
            return parameterPopupMenu;
        } else if (node != null) {
            return folderPopupMenu;
        } else {
            return null;
        }
    }

    public void define(TreePath selPath) {
        if (selPath == null) {
            return;
        }

        Object last = selPath.getLastPathComponent();
        if (last instanceof TreeTab.LeafNode<?>) {
            //noinspection unchecked
            getParent().openParameter(((LeafNode<MemoryParameter>)last).getItem());
        }
    }

    public void defineCopy(TreePath selPath) {
        if (selPath == null) {
            return;
        }

        Object last = selPath.getLastPathComponent();

        if (last instanceof TreeTab.LeafNode<?>) {
            //noinspection unchecked
            MemoryParameter parameter = ((LeafNode<MemoryParameter>)last).getItem();
            parameter = parameter.copy();

            String newTableName = (String) JOptionPane.showInputDialog(getEditor(),
                    "Specify a name",
                    "New Parameter",
                    QUESTION_MESSAGE, null, null, parameter.getName() + " (Copy)");
            if (newTableName == null || newTableName.isBlank()) {
                return;
            }
            parameter.setName(newTableName);
            getParent().openParameter(parameter);
        }
    }

    public void delete(MemoryParameter toDelete) {
        if (JOptionPane.showConfirmDialog(getParent(),
                "Are you sure you want to delete " + toDelete.getName() + "?",
                "Delete Parameter",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return;
        }

        //tab.getParent().getProject().removeParameter(toDelete);
        update();
    }

    public void renameParameters(TreeNode node) {
        if (node == null) {
            return;
        }

        List<MemoryParameter> parameters = getItemsUnder(node);
        if (parameters.isEmpty()) {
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

        parameters.forEach(table -> {
            String newName = table.getName().replaceFirst("^" + Pattern.quote(oldPrefix), newPrefix);
            table.setName(newName);
            getParent().setDirty(true);
        });

        update();

        getParent().getOpenWindows()
                .stream().filter(w -> w instanceof TableDefinitionEditor || w instanceof TableEditor)
                .forEach(Window::reload);
    }

    public void deleteParameters(TreeNode selected) {

    }
}
