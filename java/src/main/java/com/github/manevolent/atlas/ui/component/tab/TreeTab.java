package com.github.manevolent.atlas.ui.component.tab;

import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.util.Fonts;
import com.github.manevolent.atlas.ui.util.Icons;
import org.kordamp.ikonli.Ikon;

import javax.swing.*;
import javax.swing.event.*;
import javax.swing.tree.*;
import java.awt.*;

import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.util.*;
import java.util.List;
import java.util.logging.Level;
import java.util.stream.Stream;

public abstract class TreeTab<T extends TreeTab.Item> extends Tab implements TreeSelectionListener, MouseListener {
    private JTree tree;
    private JTextField searchField;
    private Map<T, LeafNode<T>> nodeMap = new HashMap<>();
    private List<T> lastExpansions = new ArrayList<>();
    private DefaultTreeModel defaultModel;

    protected TreeTab(Editor editor, JTabbedPane pane) {
        super(editor, pane);
    }

    public abstract Collection<T> getItems();

    protected abstract void openItem(T item);

    protected abstract JPopupMenu getPopupMenu(TreeNode node);

    @Override
    protected void initComponent(JPanel panel) {
        panel.setLayout(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));

        // Search
        searchField = new JTextField();
        searchField.setToolTipText("Search items");

        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {

            }

            @Override
            public void removeUpdate(DocumentEvent e) {

            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                search(searchField.getText());
            }
        });

        panel.add(searchField, BorderLayout.SOUTH);

        // Tree
        tree = new JTree();
        tree.addTreeSelectionListener(this);
        tree.addMouseListener(this);
        tree.setCellRenderer(new Renderer());

        // You can only be focused on one table at a time
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);

        nodeMap.clear();

        tree.setModel(defaultModel = new DefaultTreeModel(buildModel(null)));
        tree.setBackground(new Color(0, 0, 0, 0));
        tree.setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 0));
        tree.addTreeExpansionListener(new TreeExpansionListener() {
            @Override
            public void treeExpanded(TreeExpansionEvent event) {
                updateExpansions();
            }

            @Override
            public void treeCollapsed(TreeExpansionEvent event) {
                updateExpansions();
            }
        });

        JPanel treePanel = new JPanel();

        treePanel.setLayout(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.anchor = GridBagConstraints.NORTHWEST;
        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 1;
        c.weighty = 1;
        c.gridwidth = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        treePanel.add(tree, c);

        JScrollPane scrollPane = new JScrollPane(
                treePanel,
                JScrollPane.VERTICAL_SCROLLBAR_ALWAYS,
                JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);

        scrollPane.getVerticalScrollBar().addAdjustmentListener(e -> {
            scrollPane.revalidate();
            scrollPane.repaint();
        });

        scrollPane.getHorizontalScrollBar().addAdjustmentListener(e -> {
            scrollPane.revalidate();
            scrollPane.repaint();
        });

        scrollPane.setViewportBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        scrollPane.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));

        panel.add(scrollPane, BorderLayout.CENTER);
    }

    public void onItemOpened(T item) {
        LeafNode<T> node = nodeMap.get(item);
        if (node == null) {
            return;
        }

        TreePath path = getPath(item);
        tree.getSelectionModel().setSelectionPath(path);
        tree.makeVisible(path);
        tree.scrollPathToVisible(path);

        // Bugfix for UI elements that seemingly repaint in a strange way
        this.getComponent().repaint();
    }

    @Override
    public void valueChanged(TreeSelectionEvent e) {
        TreePath selPath = e.getPath();
        Object last = selPath != null ? selPath.getLastPathComponent() : null;

        if (last instanceof TreeNode) {
            tree.setComponentPopupMenu(getPopupMenu((TreeNode) last));
        } else {
            tree.setComponentPopupMenu(null);
        }
    }

    public void update() {
        List<T> expansions = getExpansions();
        tree.setModel(defaultModel = new DefaultTreeModel(buildModel(null)));
        expand(expansions);
    }

    public void open(TreePath selPath) {
        if (selPath == null) {
            return;
        }

        Object last = selPath.getLastPathComponent();

        if (last instanceof TreeTab.LeafNode<?>) {
            //noinspection unchecked
            openItem(((LeafNode<T>)last).getItem());
        }
    }

    private void reexpand() {
        expand(lastExpansions);
    }

    private void expand(List<T> expansions) {
        Log.ui().log(Level.FINER, "Re-expanding items (" + lastExpansions.size() + " expansions)");

        for (T item : expansions) {
            TreePath path = getPath(item);
            if (path == null) {
                continue;
            }

            Log.ui().log(Level.FINER, "Re-expanding " + Arrays.toString(path.getPath()));
            path = path.getParentPath();
            tree.expandPath(path);
            tree.makeVisible(path);
        }

        getComponent().revalidate();
        getComponent().repaint();
    }

    private void updateExpansions() {
        if (!searchField.getText().isEmpty()) {
            return;
        }

        lastExpansions = getExpansions();
    }

    private List<T> getExpansions() {
        //noinspection unchecked
        return Collections.list((tree.getExpandedDescendants(new TreePath(tree.getModel().getRoot()))))
                .stream()
                .map(TreePath::getLastPathComponent)
                .filter(c -> c instanceof DefaultMutableTreeNode)
                .map(c -> (DefaultMutableTreeNode) c)
                .flatMap(n -> Collections.list(n.children()).stream())
                .filter(c -> c instanceof TreeTab.LeafNode<?>)
                .map(c -> (LeafNode<T>) c)
                .map(LeafNode::getItem)
                .toList();
    }

    /**
     * Gets the JTree instance backing this TreeTab.
     * @return JTree instance.
     */
    public JTree getTree() {
        return tree;
    }

    /**
     * Gets an item for a specific tree node
     * @param node node to convert to a tree item
     * @return instance of T if the node represents a leaf for a specific item, or null otherwise.
     */
    public T getItem(TreeNode node) {
        if (node instanceof TreeTab.LeafNode) {
            //noinspection unchecked
            return ((TreeTab.LeafNode<T>) node).getItem();
        }

        return null;
    }

    public TreePath getPath(TreeNode node) {
        if (node == null) {
            throw new NullPointerException("node");
        }

        if (node instanceof TreeTab.LeafNode) {
            //noinspection unchecked
            return getPath(((TreeTab.LeafNode<T>) node).getItem());
        }

        DefaultTreeModel model = (DefaultTreeModel) tree.getModel();
        TreeNode[] nodes = model.getPathToRoot(node);
        return new TreePath(nodes);
    }

    public TreePath getPath(T leaf) {
        TreeTab.LeafNode<T> node = nodeMap.get(leaf);
        if (node == null) {
            return null;
        }

        DefaultTreeModel model = (DefaultTreeModel) tree.getModel();
        TreeNode[] nodes = model.getPathToRoot(node);
        return new TreePath(nodes);
    }

    private DefaultMutableTreeNode buildModel(String search) {
        DefaultMutableTreeNode treeRoot = new DefaultMutableTreeNode();
        List<T> sortedItems = getItems().stream().sorted(Comparator.comparing(Item::getTreeName)).toList();
        for (T item : sortedItems) {
            if (search != null && !item.getTreeName().toLowerCase().contains(search.toLowerCase())) {
                continue;
            }

            List<String> nodes = Arrays.stream(item.getTreeName().split("-")).map(String::trim).toList();

            MutableTreeNode parent = treeRoot;
            for (int i = 0 ; i < nodes.size(); i ++) {
                String text = nodes.get(i);

                // Find an existing child, if possible
                MutableTreeNode child = Collections.list(Objects.requireNonNull(parent.children()))
                        .stream()
                        .filter(x -> x instanceof DefaultMutableTreeNode)
                        .map(x -> (DefaultMutableTreeNode)x)
                        .filter(x -> x.getUserObject().toString().equals(text))
                        .findFirst()
                        .orElse(null);

                if (child == null) {
                    boolean isLeaf = i == nodes.size() - 1;
                    if (isLeaf) {
                        LeafNode<T> tableNode = new TreeTab.LeafNode<>(item, text);
                        nodeMap.put(item, tableNode);
                        child = tableNode;
                    } else {
                        child = new DefaultMutableTreeNode(text);
                    }

                    if (parent instanceof DefaultMutableTreeNode) {
                        ((DefaultMutableTreeNode) parent).add(child);
                    } else {
                        throw new UnsupportedOperationException();
                    }
                }

                parent = child;
            }
        }

        if (treeRoot.getChildCount() <= 0 && search != null) {
            DefaultMutableTreeNode noResults = new DefaultMutableTreeNode("No results");
            treeRoot.add(noResults);
        }

        return treeRoot;
    }

    private void search(String searchText) {
        if (!searchText.isEmpty()) {
            tree.setModel(new DefaultTreeModel(buildModel(searchText)));
            expandAll();
        } else {
            tree.setModel(defaultModel);
            reexpand();
        }

        tree.revalidate();
        getComponent().repaint();
    }

    public void expandAll() {
        for (T item : nodeMap.keySet()) {
            tree.makeVisible(getPath(item));
        }
    }

    public void expandAll(TreeNode node) {
        TreePath path = getPath(node);
        if (path != null) {
            tree.expandPath(path);
        }

        Enumeration<? extends TreeNode> children = node.children();
        if (children != null) {
            children.asIterator().forEachRemaining(this::expandAll);
        }

        tree.revalidate();
        getComponent().repaint();
    }

    public List<T> getItemsUnder(TreeNode node) {
        if (node == null ){
            return Collections.emptyList();
        } else if (node instanceof TreeTab.LeafNode) {
            //noinspection unchecked
            return Collections.singletonList(((TreeTab.LeafNode<T>) node).getItem());
        }

        List<T> tables = new ArrayList<>();

        Enumeration<? extends TreeNode> children = node.children();
        if (children != null) {
            children.asIterator().forEachRemaining(child -> {
                tables.addAll(getItemsUnder(child));
            });
        }

        return tables;
    }

    public T getSelectedItem() {
        return getItem((TreeNode) tree.getLastSelectedPathComponent());
    }

    public void focusSearch() {
        searchField.grabFocus();
    }

    @Override
    public void mouseClicked(MouseEvent e) {
        if (e.getClickCount() != 2) {
            return;
        }

        TreePath selPath = tree.getSelectionPath();
        if (selPath != null && e.getButton() == MouseEvent.BUTTON1) {
            open(selPath);
        }
    }

    @Override
    public void mousePressed(MouseEvent e) {
        // Popups: OSX will be isPopupTrigger=true, on Windows e.getButton() will == BUTTON3
        if (e.isPopupTrigger() || e.getButton() == MouseEvent.BUTTON3) {
            int selRow = tree.getClosestRowForLocation(e.getX(), e.getY());
            TreePath selPath = tree.getPathForLocation(e.getX(), e.getY());
            if (selPath != null) {
                tree.setSelectionPath(selPath);
            } else if (selRow > -1) {
                tree.setSelectionRow(selRow);
            }

            tree.grabFocus();

            JPopupMenu menu =  tree.getComponentPopupMenu();
            if (menu != null) {
                menu.show(tree, e.getX(), e.getY());
            }
        }

        // Bugfix for UI elements that seemingly repaint in a strange way
        this.getComponent().repaint();
    }

    @Override
    public void mouseReleased(MouseEvent e) {
        // Bugfix for UI elements that seemingly repaint in a strange way
        this.getComponent().repaint();
    }

    @Override
    public void mouseEntered(MouseEvent e) {

    }

    @Override
    public void mouseExited(MouseEvent e) {

    }

    /**
     * An interface to type items used by this tree tab.
     */
    public interface Item {

        /**
         * Gets the name shown in the tree for this item.
         * @return item name.
         */
        String getTreeName();

        /**
         * Gets the icon shown in the tree for this item.
         * @return icon, or null if no icon should be shown.
         */
        Ikon getTreeIcon();

        /**
         * Gets the color shown for this item in a tree.
         * @return text color.
         */
        default Color getTreeColor() {
            return Fonts.getTextColor();
        }

    }

    public static class LeafNode<T extends Item> implements MutableTreeNode {
        private final T item;
        private final String text;
        private TreeNode parent;

        private LeafNode(T item, String text) {
            this.item = item;
            this.text = text;
        }

        @Override
        public TreeNode getChildAt(int childIndex) {
            return null;
        }

        @Override
        public int getChildCount() {
            return 0;
        }

        @Override
        public TreeNode getParent() {
            return parent;
        }

        @Override
        public int getIndex(TreeNode node) {
            return 0;
        }

        @Override
        public boolean getAllowsChildren() {
            return false;
        }

        @Override
        public boolean isLeaf() {
            return true;
        }

        @Override
        public Enumeration<? extends TreeNode> children() {
            return null;
        }

        @Override
        public void insert(MutableTreeNode child, int index) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void remove(int index) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void remove(MutableTreeNode node) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setUserObject(Object object) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void removeFromParent() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setParent(MutableTreeNode newParent) {
            this.parent = newParent;
        }

        @Override
        public String toString() {
            return text;
        }

        @Override
        public int hashCode() {
            return item.hashCode();
        }

        @Override
        public boolean equals(Object obj) {
            if (obj instanceof LeafNode) {
                return equals((LeafNode<?>) obj);
            } else {
                return super.equals(obj);
            }
        }

        public boolean equals(LeafNode<?> obj) {
            return obj.item.equals(item);
        }

        public T getItem() {
            return item;
        }
    }

    private static class Renderer extends DefaultTreeCellRenderer {
        @Override
        public Component getTreeCellRendererComponent(JTree tree, Object value, boolean sel, boolean expanded,
                                                      boolean leaf, int row, boolean hasFocus) {
            JLabel label = (JLabel) super.getTreeCellRendererComponent(tree, value, sel, expanded, leaf, row, hasFocus);

            if (value instanceof LeafNode<?> node) {
                Item item = node.getItem();
                if (item != null) {
                    label.setForeground(item.getTreeColor());

                    Ikon icon = item.getTreeIcon();
                    if (icon != null) {
                        label.setIcon(Icons.get(icon));
                    } else {
                        label.setIcon(null);
                    }
                }
            }

            return label;
        }
    }
}
