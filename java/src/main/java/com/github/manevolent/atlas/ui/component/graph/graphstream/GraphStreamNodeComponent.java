package com.github.manevolent.atlas.ui.component.graph.graphstream;

import com.github.manevolent.atlas.arduino.Input;
import com.github.manevolent.atlas.model.node.GraphNode;
import com.github.manevolent.atlas.model.node.NodeEndpoint;
import com.github.manevolent.atlas.ui.component.graph.NodeComponent;
import com.github.manevolent.atlas.ui.util.Fonts;
import org.graphstream.graph.Edge;
import org.graphstream.graph.Graph;
import org.graphstream.graph.Node;
import org.graphstream.ui.geom.Point3;
import org.graphstream.ui.view.camera.Camera;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;

public class GraphStreamNodeComponent extends JComponent implements NodeComponent {
    private static final float titleHeight = 0.05f;
    private static final float titlePadding = 0.0025f;
    private static final float arc = 0.025f;

    private final Graph graph;
    private final GraphNode node;

    private final List<Node> nodes = new ArrayList<>();
    private final List<Edge> edges = new ArrayList<>();

    public GraphStreamNodeComponent(Graph graph, GraphNode node) {
        this.graph = graph;
        this.node = node;
    }

    public Graph getGraph() {
        return graph;
    }

    @Override
    public GraphNode getNode() {
        return node;
    }

    public Rectangle getBounds(Graphics graphics) {

        return new Rectangle(

        );
    }

    private void setupEndpoints(List<? extends NodeEndpoint<?>> endpoints, float x) {
        float attachment_height = height;
        int num = endpoints.size();
        float spacing = attachment_height;
        for (int i = 0; i < num; i ++) {
            float offset = spacing * ((i + 1) / (float) (num + 1));
            NodeEndpoint<?> endpoint = endpoints.get(i);
            Node n = graph.addNode(node.get_anchor() + "_" + endpoint.toString());
            n.setAttribute("xyz", x, offset, 0);
        }
    }

    @Override
    public void setupNodes() {
        setupEndpoints(node.getInputs(), 0f);
        setupEndpoints(node.getOutputs(), width);
    }

    @Override
    public void setupEdges() {

    }

    public void render(Graphics2D g, Camera camera) {
        Rectangle bounds = getBounds(g);
        float x = node.getX();
        float y = node.getY();

        RoundRectangle2D border = new RoundRectangle2D.Float(x, y, bounds.width, bounds.height, arc, arc);

        // Background
        g.setColor(new Color(0xff202020, true));
        g.fill(border);

        // Header
        g.setColor(new Color(0xff304C79, true));
        g.fill(new Rectangle2D.Float(x, y + bounds.height - titleHeight, bounds.width, titleHeight));

        g.setColor(Color.WHITE);
        g.setFont(Fonts.getTextFont().deriveFont(titleHeight / 2));

        Graphics2D textGraphics = (Graphics2D) g.create();
        textGraphics.scale(1f, -1f);
        textGraphics.translate(-x, -(y + bounds.height));
        textGraphics.drawString(node.getLabel(), titleHeight / 4, titleHeight - (titleHeight / 4));
    }
}
