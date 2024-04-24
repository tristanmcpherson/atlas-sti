package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.model.node.GraphNode;
import com.github.manevolent.atlas.model.node.NodeConnection;
import com.github.manevolent.atlas.model.node.TableNode;
import com.github.manevolent.atlas.ui.Editor;

import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.behavior.ModelChangeListener;
import com.github.manevolent.atlas.ui.component.Window;
import com.github.manevolent.atlas.ui.component.datalog.DatalogPage;

import com.github.manevolent.atlas.ui.util.Icons;

import org.kordamp.ikonli.carbonicons.CarbonIcons;

import javax.swing.*;
import javax.swing.event.*;

import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;

import static com.github.manevolent.atlas.ui.util.Fonts.getTextColor;

public class GraphWindow extends Window implements ModelChangeListener, InternalFrameListener {
    private JMenuBar menubar;
    private JComponent view;
    private GraphRenderer renderer;

    public GraphWindow(Editor editor) {
        super(editor);
    }

    private JMenuBar initMenu() {
        JMenuBar menuBar = new JMenuBar();

        return menuBar;
    }

    public void updateTitle(DatalogPage datalogPage) {

    }

    /**
     * Initializes the node graph as a render-able (paint-able) JComponent. The JComponent should already be plugged
     * with the event listeners needed to manipulate existing nodes, but there will still be a need for this GraphWindow
     * to attach its own popup listeners, etc. for the sake of the UI.
     * @return JComponent instance used to render the graph to a surface.
     */
    private JComponent initGraphView() {
        return renderer.createRenderTarget();
    }

    @Override
    protected void preInitComponent(JInternalFrame window) {
        window.addInternalFrameListener(this);
    }

    @Override
    protected void initComponent(JInternalFrame window) {
        window.setLayout(new BorderLayout());
        //window.add((toolbar = new DatalogToolbar(this)).getComponent(), BorderLayout.NORTH);
        window.setJMenuBar(menubar = initMenu());

        // Make sure the renderer is instantiated and set up appropriately
        if (renderer == null) {
            renderer = new DefaultGraphRenderer();
        }

        //TODO TESTING!
        TableNode test = new TableNode();
        test.setX(20f);
        test.setY(20f);
        test.setTable(getProject().getTables().get(15));
        getProject().getGraphNodes().add(test);

        TableNode test2 = new TableNode();
        test2.setX(20f);
        test2.setY(20f);
        test2.setTable(getProject().getTables().get(17));
        getProject().getGraphNodes().add(test2);

        test.getConnections().add(new NodeConnection(
                test, test.getOutputs().getFirst(),
                test2, test2.getInputs().getFirst()
        ));

        createGraph();

        view = initGraphView();
        view.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.isPopupTrigger() || e.getButton() == MouseEvent.BUTTON3) {
                    openPopupMenu(e);
                }
            }
        });
        window.add(view, BorderLayout.CENTER);
    }

    private void openPopupMenu(MouseEvent event) {
        //TODO contextual popup menu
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

    @Override
    public String getTitle() {
        return getEditor().getProjectFile().getName() + " - Node Graph";
    }

    @Override
    public Icon getIcon() {
        return Icons.get(CarbonIcons.DATA_VIS_3, getTextColor());
    }

    @Override
    public void reload() {
        updateTitle();
    }

    @Override
    public void onModelChanged(Model model, ChangeType changeType) {
        // TODO reload if tables are changed, etc.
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
