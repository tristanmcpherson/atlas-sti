package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.model.MemoryParameter;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.model.node.*;
import com.github.manevolent.atlas.ui.Editor;

import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.behavior.ModelChangeListener;
import com.github.manevolent.atlas.ui.component.Window;

import com.github.manevolent.atlas.ui.component.popupmenu.graph.GraphPopupMenu;
import com.github.manevolent.atlas.ui.util.Icons;

import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.event.*;

import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;

import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;
import static com.github.manevolent.atlas.ui.util.Inputs.showOptionDialog;
import static java.awt.event.KeyEvent.*;

public class GraphWindow extends Window implements ModelChangeListener, InternalFrameListener {
    private JMenuBar menubar;
    private GraphComponent view;
    private GraphRenderer renderer;
    private Point lastMouseLocation;

    public GraphWindow(Editor editor) {
        super(editor);
    }

    private JMenuBar initMenu() {
        JMenuBar menuBar = new JMenuBar();

        return menuBar;
    }

    @Override
    public String getTitle() {
        return getEditor().getProjectFile().getName() + " - Node Graph";
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.DATA_VIS_3, getTextColor());
    }

    /**
     * Initializes the node graph as a render-able (paint-able) JComponent. The JComponent should already be plugged
     * with the event listeners needed to manipulate existing nodes, but there will still be a need for this GraphWindow
     * to attach its own popup listeners, etc. for the sake of the UI.
     * @return JComponent instance used to render the graph to a surface.
     */
    private GraphComponent initGraphView() {
        return renderer.createRenderTarget();
    }

    @Override
    protected void preInitComponent(JInternalFrame window) {
        window.addInternalFrameListener(this);
        window.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == VK_T) {
                    newTableNode();
                } else if (e.getKeyCode() == VK_P) {
                    newParameterNode();
                } else if (e.getKeyCode() == VK_D) {
                    newDocumentationNode();
                }
            }
        });
    }

    @Override
    protected void initComponent(JInternalFrame window) {
        window.setLayout(new BorderLayout());
        //window.add((toolbar = new DatalogToolbar(this)).getComponent(), BorderLayout.NORTH);
        window.setJMenuBar(menubar = initMenu());

        // Make sure the renderer is instantiated and set up appropriately
        if (renderer == null) {
            renderer = new DefaultGraphRenderer(this);
        }

        createGraph();

        view = initGraphView();
        view.setComponentPopupMenu(new GraphPopupMenu(this).getComponent());
        view.addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                lastMouseLocation = e.getPoint();
            }
        });

        JScrollPane scrollPane = new JScrollPane(view);
        scrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        scrollPane.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        window.add(scrollPane, BorderLayout.CENTER);
    }

    /**
     * Reloads the current graph
     */
    public void reloadGraph() {
        renderer.reset();
        createGraph();
    }

    /**
     * Loads a graph from the project model.
     */
    public List<NodeComponent> createGraph() {
        // Get all the graph nodes
        List<GraphNode> nodes = getProject().getGraphNodes();

        // Render all nodes to components
        List<NodeComponent> components = nodes.stream().map(renderer::createComponent).toList();

        // Setup every component's nodes (I/O) and edges (connections between I/O nodes)
        components.forEach(NodeComponent::setupEndpoints); // Nodes are the I/O on the sides of the components
        components.forEach(NodeComponent::setupConnections); // Edges happen last, as referencing might need to happen

        return components;
    }

    public void addConnection(NodeConnection connection) {
        if (!getProject().hasNodeConnection(connection)) {
            getProject().addNodeConnection(connection);
            getParent().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
        }
    }

    public void removeConnection(NodeConnection connection) {
        getProject().removeNodeConnection(connection);
        getParent().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
    }

    public void newDocumentationNode() {
        Point nodeLocation = this.lastMouseLocation;

        // Fallback; this shouldn't happen, though.
        if (nodeLocation == null) {
            nodeLocation = new Point(0, 0);
        }

        DocumentationNode newNode = new DocumentationNode();
        newNode.setX(nodeLocation.x);
        newNode.setY(nodeLocation.y);

        getProject().addGraphNode(newNode);

        NodeComponent component = renderer.createComponent(newNode);
        component.setupEndpoints();
        component.setupConnections();

        getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
    }

    public void newTableNode() {
        Point nodeLocation = this.lastMouseLocation;

        // Fallback; this shouldn't happen, though.
        if (nodeLocation == null) {
            nodeLocation = new Point(0, 0);
        }

        List<Table> options = getProject().getTables().stream()
                .filter(t -> getProject().getGraphNodes().stream().noneMatch(
                        node -> node instanceof TableNode tableNode && tableNode.getTable() == t)
                ).toList();

        Table table = showOptionDialog(getParent(), "Add Table Node", "Select a Table:", options);
        if (table == null) {
            return;
        }

        TableNode newNode = new TableNode();
        newNode.setTable(table);
        newNode.setX(nodeLocation.x);
        newNode.setY(nodeLocation.y);

        getProject().addGraphNode(newNode);

        NodeComponent component = renderer.createComponent(newNode);
        component.setupEndpoints();
        component.setupConnections();

        getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
    }

    public void newParameterNode() {
        Point nodeLocation = this.lastMouseLocation;

        // Fallback; this shouldn't happen, though.
        if (nodeLocation == null) {
            nodeLocation = new Point(0, 0);
        }

        List<MemoryParameter> options = getProject().getParameters().stream().toList();
        MemoryParameter parameter = showOptionDialog(getParent(), "Add Parameter Node", "Select a Parameter:", options);
        if (parameter == null) {
            return;
        }

        ParameterNode newNode = new ParameterNode();
        newNode.setParameter(parameter);
        newNode.setX(nodeLocation.x);
        newNode.setY(nodeLocation.y);

        getProject().addGraphNode(newNode);

        NodeComponent component = renderer.createComponent(newNode);
        component.setupEndpoints();
        component.setupConnections();

        getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
    }

    @Override
    public void reload() {
        updateTitle();
    }

    @Override
    public void onModelChanged(Model model, ChangeType changeType) {
        if (model == Model.TABLE || model == Model.PARAMETER || model == Model.GRAPH) {
            view.repaint();
        }
    }

    @Override
    public void internalFrameOpened(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameClosing(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameClosed(InternalFrameEvent e) {
        renderer.close();
    }

    @Override
    public void internalFrameIconified(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameDeiconified(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameActivated(InternalFrameEvent e) {

    }

    @Override
    public void internalFrameDeactivated(InternalFrameEvent e) {

    }
}
