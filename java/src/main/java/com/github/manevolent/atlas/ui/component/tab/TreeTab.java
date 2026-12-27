package com.github.manevolent.atlas.ui.component.tab;

import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Variant;
import com.github.manevolent.atlas.ui.Editor;

import com.github.manevolent.atlas.ui.util.Fonts;
import com.github.manevolent.atlas.ui.util.Icons;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.event.*;
import javax.swing.tree.*;
import java.awt.*;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;

import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;

import java.util.logging.Level;

public abstract class TreeTab extends Tab implements TreeSelectionListener, MouseListener {
    public static DataFlavor ITEM_DATA_FLAVOR = new DataFlavor(Item.class, "Tree Item");

    private static final Comparator<Item> nameComparator = Comparator.comparing(Item::getTreeName);

    private static final Comparator<Item> ordinalComparator = Comparator.comparing(Item::getTreeOrdinal);

    private JTree tree;
    private JTextField searchField;
    private Map<TreeTab.Item, LeafNode<TreeTab.Item>> nodeMap = new HashMap<>();
    private Set<String> lastExpandedFolders = new LinkedHashSet<>();
    private DefaultTreeModel defaultModel;

    protected TreeTab(Editor editor, JTabbedPane pane) {
        super(editor, pane);
    }

    public abstract Collection<TreeTab.Item> getItems();

    protected abstract void openItem(TreeTab.Item item);

    protected abstract JPopupMenu getPopupMenu(TreeNode node);

    protected String getTreePath(TreeTab.Item item) {
        return item.getTreeName();
    }

    protected Comparator<Item> getItemComparator() {
        return ordinalComparator
                .thenComparing(this::getTreePath, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(nameComparator);
    }

    protected String getSearchMetadata(TreeTab.Item item) {
        return "";
    }

    protected boolean matchesSearch(TreeTab.Item item, String fullPath, String[] queryTokens) {
        if (queryTokens == null || queryTokens.length == 0) {
            return true;
        }
        String haystack = (fullPath + " " + getSearchMetadata(item)).toLowerCase(Locale.ROOT);
        for (String token : queryTokens) {
            if (!token.isEmpty() && !haystack.contains(token)) {
                return false;
            }
        }
        return true;
    }

    protected String getLeafBadgeText(TreeTab.Item item) {
        return null;
    }

    protected boolean isItemModified(TreeTab.Item item) {
        return false;
    }

    @Override
    protected void initComponent(JPanel panel) {
        panel.setLayout(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));

        // Search
        searchField = new JTextField();
        searchField.setToolTipText("Filter tables, units, or DTCs (multi-word supported, e.g. 'boost target', 've 16x16', 'psi', 'P2432')");
        searchField.putClientProperty("JTextField.placeholderText", "Filter tables, units, DTCs...");
        searchField.putClientProperty("JTextField.showClearButton", Boolean.TRUE);
        searchField.putClientProperty("JTextField.leadingIcon", Icons.get(CarbonIcons.SEARCH, Fonts.getTextColor()));

        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                search(searchField.getText());
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                search(searchField.getText());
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
        tree.setCellRenderer(new Renderer(this, getEditor()));
        tree.setDragEnabled(true);
        tree.setTransferHandler(new TransferHandler());
        tree.setRowHeight(23);

        // You can only be focused on one table at a time
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);

        nodeMap.clear();

        tree.setModel(defaultModel = new DefaultTreeModel(buildModel(null)));
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setBorder(BorderFactory.createEmptyBorder(2, 4, 4, 4));
        tree.addTreeExpansionListener(new TreeExpansionListener() {
            @Override
            public void treeExpanded(TreeExpansionEvent event) {
                updateExpansions();
            }

            @Override
            public void treeCollapsed(TreeExpansionEvent event) {
                // Don't allow collapsing the root node
                if (event.getPath().getLastPathComponent() == tree.getModel().getRoot()) {
                    tree.expandPath(event.getPath());
                    return;
                }

                updateExpansions();
            }
        });

        JScrollPane scrollPane = new JScrollPane(
                tree,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);

        scrollPane.setViewportBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        scrollPane.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));

        panel.add(scrollPane, BorderLayout.CENTER);
    }

    public void onItemOpened(TreeTab.Item item) {
        LeafNode<TreeTab.Item> node = nodeMap.get(item);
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

        // Don't allow the root note to be selected
        if (last == tree.getModel().getRoot()) {
            tree.setSelectionRows(new int[0]);
            return;
        }

        tree.setComponentPopupMenu(getPopupMenu((TreeNode) last));
    }

    public void update() {
        Set<String> expansions = searchField != null && !searchField.getText().trim().isEmpty()
                ? new LinkedHashSet<>(lastExpandedFolders)
                : getExpandedFolderKeys();
        defaultModel = new DefaultTreeModel(buildModel(null));
        String activeSearch = searchField != null ? searchField.getText() : "";
        if (activeSearch != null && !activeSearch.trim().isEmpty()) {
            tree.setModel(new DefaultTreeModel(buildModel(activeSearch)));
            expandAll();
        } else {
            tree.setModel(defaultModel);
            lastExpandedFolders = expansions;
            expandFolderKeys(expansions);
        }

        getComponent().revalidate();
        getComponent().repaint();
    }

    public void open(TreePath selPath) {
        if (selPath == null) {
            return;
        }

        Object last = selPath.getLastPathComponent();
        if (last instanceof TreeTab.LeafNode<?> leafNode) {
            openItem(leafNode.getItem());
        }
    }

    private void reexpand() {
        expandFolderKeys(lastExpandedFolders);
    }

    private void expandFolderKeys(Set<String> folderKeys) {
        if (folderKeys == null || folderKeys.isEmpty()) {
            return;
        }
        Log.ui().log(Level.FINER, "Re-expanding folders (" + folderKeys.size() + " expansions)");
        TreeNode root = (TreeNode) tree.getModel().getRoot();
        expandMatchingFolders(root, "", folderKeys);
        getComponent().revalidate();
        getComponent().repaint();
    }

    private void expandMatchingFolders(TreeNode node, String prefix, Set<String> folderKeys) {
        Enumeration<? extends TreeNode> children = node.children();
        if (children == null) {
            return;
        }
        while (children.hasMoreElements()) {
            TreeNode child = children.nextElement();
            if (child instanceof DefaultMutableTreeNode folder && !folder.isLeaf()) {
                String key = prefix.isEmpty() ? folder.toString() : prefix + " - " + folder;
                if (folderKeys.contains(key)) {
                    TreePath path = getPath(folder);
                    if (path != null) {
                        tree.expandPath(path);
                    }
                }
                expandMatchingFolders(folder, key, folderKeys);
            }
        }
    }

    private void updateExpansions() {
        if (searchField != null && !searchField.getText().trim().isEmpty()) {
            return;
        }

        lastExpandedFolders = getExpandedFolderKeys();
    }

    private Set<String> getExpandedFolderKeys() {
        TreeNode root = (TreeNode) tree.getModel().getRoot();
        if (root == null) {
            return new LinkedHashSet<>();
        }
        Enumeration<TreePath> expanded = tree.getExpandedDescendants(new TreePath(root));
        if (expanded == null) {
            return new LinkedHashSet<>();
        }
        Set<String> keys = new LinkedHashSet<>();
        while (expanded.hasMoreElements()) {
            TreePath tp = expanded.nextElement();
            Object[] parts = tp.getPath();
            if (parts.length <= 1) continue;
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < parts.length; i++) {
                if (parts[i] instanceof LeafNode<?>) break;
                if (!sb.isEmpty()) sb.append(" - ");
                sb.append(parts[i].toString());
            }
            if (!sb.isEmpty()) {
                keys.add(sb.toString());
            }
        }
        return keys;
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
    public TreeTab.Item getItem(TreeNode node) {
        if (node instanceof TreeTab.LeafNode) {
            //noinspection unchecked
            return ((TreeTab.LeafNode<TreeTab.Item>) node).getItem();
        }

        return null;
    }

    public TreePath getPath(TreeNode node) {
        if (node == null) {
            throw new NullPointerException("node");
        } else if (node instanceof TreeTab.LeafNode<?> leafNode) {
            return getPath(leafNode.getItem());
        } else {
            DefaultTreeModel model = (DefaultTreeModel) tree.getModel();
            TreeNode[] nodes = model.getPathToRoot(node);
            return new TreePath(nodes);
        }
    }

    public TreePath getPath(TreeTab.Item leaf) {
        TreeTab.LeafNode<TreeTab.Item> node = nodeMap.get(leaf);
        if (node == null) {
            return null;
        }

        DefaultTreeModel model = (DefaultTreeModel) tree.getModel();
        TreeNode[] nodes = model.getPathToRoot(node);
        return new TreePath(nodes);
    }

    private DefaultMutableTreeNode buildModel(String search) {
        nodeMap.clear();
        DefaultMutableTreeNode treeRoot = new DefaultMutableTreeNode();
        String trimmedSearch = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        String[] queryTokens = trimmedSearch.isEmpty() ? null : trimmedSearch.split("\\s+");
        Comparator<Item> itemComparator = getItemComparator();
        List<TreeTab.Item> sortedItems = getItems().stream().sorted(itemComparator).toList();

        for (TreeTab.Item item : sortedItems) {
            String fullPath = getTreePath(item);
            if (queryTokens != null && !matchesSearch(item, fullPath, queryTokens)) {
                continue;
            }

            List<String> nodes = Arrays.stream(fullPath.split(" - ")).map(String::trim).toList();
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
                        LeafNode<TreeTab.Item> tableNode = new TreeTab.LeafNode<>(item, text);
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
        if (searchText != null && !searchText.trim().isEmpty()) {
            tree.setModel(new DefaultTreeModel(buildModel(searchText)));
            expandAll();
        } else {
            defaultModel = new DefaultTreeModel(buildModel(null));
            tree.setModel(defaultModel);
            reexpand();
        }

        tree.revalidate();
        getComponent().repaint();
    }

    public JTextField getSearchField() {
        return searchField;
    }

    public void collapseAll() {
        TreeNode root = (TreeNode) tree.getModel().getRoot();
        Enumeration<? extends TreeNode> children = root.children();
        if (children != null) {
            children.asIterator().forEachRemaining(child -> {
                TreePath path = getPath(child);
                if (path != null) {
                    for (TreePath sub : getPathsUnder(path)) {
                        tree.collapsePath(sub);
                    }
                    tree.collapsePath(path);
                }
            });
        }
        lastExpandedFolders = new LinkedHashSet<>();
        tree.revalidate();
        getComponent().repaint();
    }

    public void expandAll() {
        for (TreeTab.Item item : nodeMap.keySet()) {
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

    public List<TreePath> getPathsUnder(TreePath path) {
        List<TreePath> paths = new ArrayList<>();
        TreeNode node = (TreeNode) path.getLastPathComponent();

        if (!node.getAllowsChildren()) {
            return paths;
        }

        for (TreeNode child : Collections.list(node.children())) {
            TreePath childPath = getPath(child);
            paths.add(childPath);
            paths.addAll(getPathsUnder(childPath));
        }

        return paths;
    }

    public List<TreeTab.Item> getItemsUnder(TreeNode node) {
        if (node == null ){
            return Collections.emptyList();
        } else if (node instanceof TreeTab.LeafNode<?> leafNode) {
            return Collections.singletonList(leafNode.getItem());
        }

        List<TreeTab.Item> tables = new ArrayList<>();
        Enumeration<? extends TreeNode> children = node.children();
        if (children != null) {
            children.asIterator().forEachRemaining(child -> tables.addAll(getItemsUnder(child)));
        }

        return tables;
    }

    @SuppressWarnings("unchecked")
    public <T extends TreeTab.Item> List<T> getItemsUnder(Class<T> type, TreeNode node) {
        return getItemsUnder(node).stream()
                .filter(n -> type.isAssignableFrom(n.getClass()))
                .map(n -> (T) n)
                .toList();
    }

    public TreeTab.Item getSelectedItem() {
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

        int selRow = tree.getClosestRowForLocation(e.getX(), e.getY());
        TreePath selPath = tree.getSelectionPath();
        if (tree.getRowForPath(selPath) != selRow) {
            return;
        }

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

    private class TransferHandler extends javax.swing.TransferHandler {
        @Override
        public int getSourceActions(JComponent c) {
            return COPY_OR_MOVE;
        }

        @Override
        public Image getDragImage() {
            TreePath path = tree.getSelectionPath();
            if (path == null) {
                return super.getDragImage();
            }
            Component component = tree.getCellRenderer().getTreeCellRendererComponent
                    (tree, path.getLastPathComponent(),
                            false, false, true, tree.getMinSelectionRow(),
                            false);

            BufferedImage bufferedImage = new BufferedImage(
                    component.getPreferredSize().width,
                    component.getPreferredSize().height,
                    BufferedImage.TYPE_INT_ARGB);

            component.setBounds(0, 0, bufferedImage.getWidth(), bufferedImage.getHeight());

            Graphics g = bufferedImage.getGraphics();
            if (g instanceof Graphics2D g2d) {
                g2d.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2d.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2d.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION,
                        RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
            }
            component.paint(g);

            return bufferedImage;
        }

        @Nullable
        @Override
        protected Transferable createTransferable(JComponent c) {
            Item item = getSelectedItem();

            return new Transferable() {
                @Override
                public DataFlavor[] getTransferDataFlavors() {
                    return new DataFlavor[] { ITEM_DATA_FLAVOR };
                }

                @Override
                public boolean isDataFlavorSupported(DataFlavor flavor) {
                    return flavor == ITEM_DATA_FLAVOR;
                }

                @NotNull
                @Override
                public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
                    if (flavor != ITEM_DATA_FLAVOR) {
                        throw new UnsupportedFlavorException(flavor);
                    }

                    return item;
                }
            };
        }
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

        default String getTreeLeafName() {
            String[] parts = getTreeName().split(" - ");
            return parts[parts.length - 1].trim();
        }

        /**
         * Gets the icon shown in the tree for this item.
         * @return icon, or null if no icon should be shown.
         */
        Ikon getTreeIcon();

        /**
         * Gets the color shown for this item's icon in a tree.
         * @return icon color.
         */
        default Color getTreeIconColor() {
            return getTreeColor();
        }

        /**
         * Gets the color shown for this item in a tree.
         * @return text color.
         */
        default Color getTreeColor() {
            return Fonts.getTextColor();
        }

        /**
         * Gets the ordinal sorting number for this item.
         * @return ordinal.
         */
        default int getTreeOrdinal() {
            return 4;
        }

        default boolean isVariantSupported(Variant variant) {
            return true;
        }

        default boolean isVariantSupported(Calibration calibration) {
            return isVariantSupported(calibration.getVariant());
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
        private static final Color FOLDER_ICON_COLOR = new Color(138, 168, 206);
        private static final Color CUSTOM_FOLDER_ICON_COLOR = new Color(92, 214, 155);
        private final TreeTab treeTab;
        private final Editor editor;

        private Renderer(TreeTab treeTab, Editor editor) {
            this.treeTab = treeTab;
            this.editor = editor;
        }

        @Override
        public Component getTreeCellRendererComponent(JTree tree, Object value, boolean sel, boolean expanded,
                                                      boolean leaf, int row, boolean hasFocus) {
            JLabel label = (JLabel) super.getTreeCellRendererComponent(tree, value, sel, expanded, leaf, row, hasFocus);

            if (value instanceof LeafNode<?> node) {
                Item item = node.getItem();
                boolean supported = item == null || item.isVariantSupported(editor.getVariant());
                label.setForeground(
                        sel ? label.getForeground() : (supported ? new JLabel().getForeground() : Color.GRAY));

                if (item != null) {
                    Ikon icon = item.getTreeIcon();
                    if (icon != null) {
                        label.setIcon(Icons.get(icon, item.getTreeIconColor()));
                    } else {
                        label.setIcon(null);
                    }
                    boolean modified = supported && treeTab.isItemModified(item);
                    String badge = supported ? treeTab.getLeafBadgeText(item) : "unsupported";
                    if (modified || (badge != null && !badge.isEmpty())) {
                        String dotColor = sel ? "#FFD479" : "#F59E0B";
                        String badgeColor = sel ? "#D5E3F7" : "#8A94A6";
                        StringBuilder html = new StringBuilder("<html>");
                        if (modified) {
                            html.append("<span style='color:").append(dotColor).append(";'>&#9679; </span>");
                        }
                        html.append(escapeHtml(node.toString()));
                        if (badge != null && !badge.isEmpty()) {
                            html.append(" <span style='color:").append(badgeColor).append(";'>")
                                    .append(escapeHtml(badge)).append("</span>");
                        }
                        html.append("</html>");
                        label.setText(html.toString());
                    }
                }
            } else if (value != tree.getModel().getRoot()) {
                String folderTitle = String.valueOf(value);
                boolean customPatchFolder = folderTitle.startsWith("AtlasMod")
                        || folderTitle.equals("Custom Features");
                label.setIcon(Icons.get(CarbonIcons.FOLDER,
                        customPatchFolder ? CUSTOM_FOLDER_ICON_COLOR : FOLDER_ICON_COLOR));
                if (value instanceof TreeNode folderNode && !folderNode.isLeaf()) {
                    int[] counts = countLeavesAndModified(treeTab, folderNode);
                    int count = counts[0];
                    int modCount = counts[1];
                    if (count > 0) {
                        String countColor = sel ? "#D5E3F7" : "#8A94A6";
                        String modColor = sel ? "#FFD479" : "#F59E0B";
                        StringBuilder html = new StringBuilder("<html>");
                        html.append(escapeHtml(folderTitle));
                        html.append(" <span style='color:").append(countColor).append(";'>(").append(count);
                        if (modCount > 0) {
                            html.append("</span><span style='color:").append(modColor).append(";'> &middot; ")
                                    .append(modCount).append(" mod");
                        }
                        html.append(")</span></html>");
                        label.setText(html.toString());
                    }
                }
            }

            return label;
        }

        private static String escapeHtml(String s) {
            if (s == null || s.isEmpty()) return "";
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }

        private static int[] countLeavesAndModified(TreeTab treeTab, TreeNode node) {
            if (node instanceof LeafNode<?> leafNode) {
                int mod = treeTab.isItemModified(leafNode.getItem()) ? 1 : 0;
                return new int[]{1, mod};
            }
            int total = 0;
            int modTotal = 0;
            Enumeration<? extends TreeNode> children = node.children();
            if (children != null) {
                while (children.hasMoreElements()) {
                    int[] sub = countLeavesAndModified(treeTab, children.nextElement());
                    total += sub[0];
                    modTotal += sub[1];
                }
            }
            return new int[]{total, modTotal};
        }
    }
}
