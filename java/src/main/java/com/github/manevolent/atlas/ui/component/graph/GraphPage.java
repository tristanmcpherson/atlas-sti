package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.model.MemoryParameter;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.model.node.*;
import com.github.manevolent.atlas.ui.Editor;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Edit;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.behavior.ModelChangeListener;
import com.github.manevolent.atlas.ui.component.popupmenu.graph.GraphPopupMenu;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;

import static com.github.manevolent.atlas.ui.util.Inputs.showOptionDialog;

public class GraphPage extends JPanel implements ModelChangeListener {
    private final GraphWindow window;
    private final GraphModule module;

    private GraphComponent view;
    private GraphRenderer renderer;
    private Point lastMouseLocation;

    public GraphPage(GraphWindow window, GraphModule module) {
        this.window = window;
        this.module = module;

        initComponent();
    }

    public Editor getEditor() {
        return window.getEditor();
    }

    public Project getProject() {
        return window.getProject();
    }

    public GraphModule getModule() {
        return module;
    }

    private void initComponent() {
        setLayout(new BorderLayout());

        // Make sure the renderer is instantiated and set up appropriately
        if (renderer == null) {
            renderer = new DefaultGraphRenderer(this, module);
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
        add(scrollPane, BorderLayout.CENTER);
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
    public java.util.List<NodeComponent> createGraph() {
        // Get all the graph nodes
        java.util.List<GraphNode> nodes = getProject().getGraphNodes(module);

        // Render all nodes to components
        java.util.List<NodeComponent> components = nodes.stream().map(renderer::createComponent).toList();

        // Setup every component's nodes (I/O) and edges (connections between I/O nodes)
        components.forEach(NodeComponent::setupEndpoints); // Nodes are the I/O on the sides of the components
        components.forEach(NodeComponent::setupConnections); // Edges happen last, as referencing might need to happen

        return components;
    }

    public void addConnection(NodeConnection connection) {
        if (!getProject().hasNodeConnection(connection)) {
            getProject().addNodeConnection(connection);
            getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
        }
    }

    public void removeConnection(NodeConnection connection) {
        getProject().removeNodeConnection(connection);
        getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
    }

    public void newDocumentationNode() {
        Point nodeLocation = this.lastMouseLocation;

        // Fallback; this shouldn't happen, though.
        if (nodeLocation == null) {
            nodeLocation = new Point(0, 0);
        }

        DocumentationNode newNode = new DocumentationNode();
        newNode.setModule(module);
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

        java.util.List<Table> options = getProject().getTables().stream()
                .filter(t -> getProject().getGraphNodes().stream().noneMatch(
                        node -> node instanceof TableNode tableNode && tableNode.getTable() == t)
                ).toList();

        Table table = showOptionDialog(getEditor(), "Add Table Node", "Select a Table:", options);
        if (table == null) {
            return;
        }

        TableNode newNode = new TableNode();
        newNode.setModule(module);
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
        MemoryParameter parameter = showOptionDialog(getEditor(), "Add Parameter Node", "Select a Parameter:", options);
        if (parameter == null) {
            return;
        }

        ParameterNode newNode = new ParameterNode();
        newNode.setModule(module);
        newNode.setParameter(parameter);
        newNode.setX(nodeLocation.x);
        newNode.setY(nodeLocation.y);

        getProject().addGraphNode(newNode);

        NodeComponent component = renderer.createComponent(newNode);
        component.setupEndpoints();
        component.setupConnections();

        getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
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
    public void onModelChanged(Model model, ChangeType changeType) {
        if (model == Model.TABLE || model == Model.PARAMETER || model == Model.GRAPH) {
            view.repaint();
        }
    }

    public void close() {
        renderer.close();
    }
}
