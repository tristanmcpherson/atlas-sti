package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.model.node.*;
import com.github.manevolent.atlas.ui.util.Labels;

import javax.swing.*;
import java.awt.*;

import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * You can think of this as a view for a GraphNode. A NodeComponent is the Swing component that represents the
 * view + controller logic for the GraphNode Model object.
 */
public class DefaultNodeComponent extends JPanel implements NodeComponent {
    private static final Color borderColor = new Color(0x505050);
    private static final Color backgroundColor = new Color(0x202020);
    private static final Color headerColor = new Color(0x304C79);
    private static final Color textColor = Color.WHITE;

    /**
     * The GraphNode model this component renders/controls for.
     */
    private final GraphNode node;

    private final DefaultGraphRenderer renderer;

    private final Map<NodeInput<?>, DefaultEndpointComponent> inputNodes = new LinkedHashMap<>();
    private final Map<NodeOutput<?>, DefaultEndpointComponent> outputNodes = new LinkedHashMap<>();
    private final Map<NodeConnection, DefaultConnectionComponent> connections = new LinkedHashMap<>();

    private JPanel inputContent, outputContent;
    private Point lastDragLocation;

    public DefaultNodeComponent(GraphNode node, DefaultGraphRenderer renderer) {
        this.node = node;
        this.renderer = renderer;

        initComponent();
    }

    private void initComponent() {
        setBorder(BorderFactory.createMatteBorder(1, 1, 1, 1, borderColor));

        setLayout(new BorderLayout());

        JLabel title = Labels.text(node.getIcon(), textColor, node.getLabel(), textColor);
        title.setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
        title.setBackground(headerColor);
        title.setOpaque(true);
        title.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        title.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                titlePressed(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                titleReleased(e);
            }
        });
        title.addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseDragged(MouseEvent e) {
                titleDragged(e);
            }
        });
        add(title, BorderLayout.NORTH);

        JPanel content = new JPanel(new BorderLayout());
        content.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        content.setOpaque(true);
        content.setBackground(backgroundColor);

        inputContent = new JPanel();
        inputContent.setLayout(new BoxLayout(inputContent, BoxLayout.Y_AXIS));
        inputContent.setBackground(backgroundColor);
        content.add(inputContent, BorderLayout.WEST);

        outputContent = new JPanel();
        outputContent.setLayout(new BoxLayout(outputContent, BoxLayout.Y_AXIS));
        outputContent.setBackground(backgroundColor);
        content.add(outputContent, BorderLayout.EAST);

        add(content, BorderLayout.CENTER);
    }

    private void titlePressed(MouseEvent e) {
        lastDragLocation = e.getLocationOnScreen();
    }

    private void titleDragged(MouseEvent e) {
        if (lastDragLocation != null) {
            int d_x = e.getLocationOnScreen().x - lastDragLocation.x;
            int d_y = e.getLocationOnScreen().y - lastDragLocation.y;
            Point location = getLocation();
            setLocation(location.x + d_x, location.y + d_y);
        }
        lastDragLocation = e.getLocationOnScreen();
    }

    private void titleReleased(MouseEvent e) {
        node.setX(getX());
        node.setY(getY());
    }

    public String getTitle() {
        return node.getLabel();
    }

    @Override
    public GraphNode getNode() {
        return node;
    }

    @Override
    public void doLayout() {
        super.doLayout();

        setLocation((int)node.getX(), (int)node.getY());
        setSize(getPreferredSize());
    }

    private DefaultEndpointComponent createEndpoint(NodeEndpoint<?> endpoint, int orientation) {
        return new DefaultEndpointComponent(node, endpoint, orientation, renderer);
    }

    private DefaultConnectionComponent createConnection(NodeConnection connection) {
        return new DefaultConnectionComponent(connection);
    }

    @Override
    public List<EndpointComponent> setupEndpoints() {
        List<EndpointComponent> endpoints = new ArrayList<>();

        node.getInputs().forEach(node -> {
            DefaultEndpointComponent endpoint = createEndpoint(node, SwingConstants.LEFT);
            endpoint.setAlignmentX(0f);
            inputContent.add(endpoint);
            inputContent.add(Box.createVerticalGlue());
            endpoints.add(endpoint);
            inputNodes.put(node, endpoint);
        });

        node.getOutputs().forEach(node -> {
            DefaultEndpointComponent endpoint = createEndpoint(node, SwingConstants.RIGHT);
            endpoint.setAlignmentX(1f);
            outputContent.add(Box.createVerticalGlue());
            outputContent.add(endpoint);
            outputContent.add(Box.createVerticalGlue());
            endpoints.add(endpoint);
            outputNodes.put(node, endpoint);
        });

        doLayout();

        return endpoints;
    }

    @Override
    public List<ConnectionComponent> setupConnections() {
        List<ConnectionComponent> connections = new ArrayList<>();

        node.getConnections().forEach(conn -> {
            DefaultConnectionComponent connection = createConnection(conn);
            DefaultNodeComponent.this.connections.put(conn, connection);
        });

        return connections;
    }

    @Override
    public Point getAnchorPoint(NodeEndpoint<?> endpoint) {
        Point point = outputNodes.get(endpoint).getAnchorPoint();
        if (point != null) {
            return point;
        }

        point = inputNodes.get(endpoint).getAnchorPoint();
        return point;
    }

    @Override
    public Point getOutputAnchorPoint(NodeOutput<?> endpoint) {
        return outputNodes.get(endpoint).getAnchorPoint();
    }

    @Override
    public Point getInputAnchorPoint(NodeInput<?> endpoint) {
        return inputNodes.get(endpoint).getAnchorPoint();
    }

}
