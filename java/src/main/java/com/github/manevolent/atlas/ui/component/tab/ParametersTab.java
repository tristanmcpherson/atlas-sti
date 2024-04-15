package com.github.manevolent.atlas.ui.component.tab;

import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.component.popupmenu.parameter.FolderPopupMenu;
import com.github.manevolent.atlas.ui.component.popupmenu.parameter.ParameterPopupMenu;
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

            String name = (String) JOptionPane.showInputDialog(getEditor(),
                    "Specify a name",
                    "New Parameter",
                    QUESTION_MESSAGE, null, null, parameter.getName() + " (Copy)");
            if (name == null || name.isBlank()) {
                return;
            }
            parameter.setName(name);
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
        getEditor().fireModelChange(Model.PARAMETER, ChangeType.REMOVED);
    }

    public void renameParameter(MemoryParameter parameter) {
        if (parameter == null) {
            return;
        }

        String newName = (String) JOptionPane.showInputDialog(getEditor(),
                "Specify a name",
                "Rename Parameter",
                QUESTION_MESSAGE, null, null,
                parameter.getName());

        parameter.setName(newName);

        getEditor().fireModelChange(Model.PARAMETER, ChangeType.MODIFIED);
    }

    public void renameParameters(TreeNode node) {
        if (node == null || node instanceof TreeTab.LeafNode<?>) {
            return;
        }

        List<MemoryParameter> parameters = getItemsUnder(node);
        if (parameters.isEmpty()) {
            return;
        }

        String oldName = node.toString();

        String newFolderName = (String) JOptionPane.showInputDialog(getEditor(),
                "Specify a name",
                "Rename Parameters",
                QUESTION_MESSAGE, null, null, oldName);

        if (newFolderName == null || newFolderName.isBlank()) {
            return;
        }

        List<String> nodes = new ArrayList<>();
        while ((node = node.getParent()) != null) {
            if (node.getParent() == null) break; // This is the root node, which has no name
            nodes.addFirst(node.toString());
        }

        List<String> oldNodes = new ArrayList<>(nodes);
        oldNodes.add(oldName);
        String oldPrefix = String.join(" - ", oldNodes);

        List<String> newNodes = new ArrayList<>(nodes);
        newNodes.add(newFolderName);
        String newPrefix = String.join(" - ", newNodes);

        parameters.forEach(parameter -> {
            String newName = parameter.getName().replaceFirst("^" + Pattern.quote(oldPrefix), newPrefix);
            parameter.setName(newName);
            getEditor().fireModelChange(Model.PARAMETER, ChangeType.MODIFIED);
        });
    }

    public void deleteParameters(TreeNode selected) {

    }

    public void newParameter() {
        String suggestedTableName;
        TreeNode selectedNode = (TreeNode) getTree().getLastSelectedPathComponent();

        MemoryParameter parameter = getItem(selectedNode);
        if (parameter != null && parameter.getName().contains(" - ")) {
            String prefix = parameter.getName().substring(0, parameter.getName().lastIndexOf(" - "));
            suggestedTableName = prefix + " - New Parameter";
        } else if (selectedNode != null) {
            List<String> nodeNames = new ArrayList<>();
            nodeNames.addFirst(selectedNode.toString());
            while ((selectedNode = selectedNode.getParent()) != null) {
                if (selectedNode == getTree().getModel().getRoot()) {
                    break;
                }
                nodeNames.addFirst(selectedNode.toString());
            }
            suggestedTableName = String.join(" - ", nodeNames) + " - New Parameter";
        } else {
            suggestedTableName = "New Parameter";
        }

        String name = (String) JOptionPane.showInputDialog(getParent(), "Specify a name", "New Parameter",
                QUESTION_MESSAGE, null, null, suggestedTableName);

        if (name == null || name.isBlank()) {
            return;
        }

        MemorySection code = getProject().getCodeSection();
        MemoryAddress address = MemoryAddress.builder()
                .withSection(code)
                .withOffset(code.getBaseAddress())
                .build();

        parameter = MemoryParameter.builder()
                .withName(name)
                .withAddress(address)
                .withScale(Scale.NONE)
                .build();

        getEditor().openParameter(parameter);
    }

    @Override
    public void onModelChanged(Model model, ChangeType changeType) {
        super.onModelChanged(model, changeType);

        if (model == Model.PARAMETER) {
            update();
        }
    }
}
