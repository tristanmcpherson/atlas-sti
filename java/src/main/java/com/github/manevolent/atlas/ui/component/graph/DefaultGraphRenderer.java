package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.model.node.GraphNode;
import com.github.manevolent.atlas.model.node.NodeConnection;
import com.github.manevolent.atlas.model.node.NodeEndpoint;

import javax.swing.*;
import java.awt.*;

import java.awt.event.*;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class DefaultGraphRenderer extends JPanel implements GraphRenderer, ComponentListener {
    private static final Color backgroundColor = new Color(0x303030);
    private static final int hoverZoneSize = 10;

    private final Map<GraphNode, NodeComponent> nodes = new HashMap<>();

    private NodeEndpoint<?> hoveredEndpoint;
    private NodeConnection hoveredConnection;

    public DefaultGraphRenderer() {
        setBackground(backgroundColor);
        setLayout(null);

        addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                DefaultGraphRenderer.this.mouseMoved(e);
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                DefaultGraphRenderer.this.mouseDragged(e);
            }
        });

        addContainerListener(new ContainerAdapter() {
            @Override
            public void componentAdded(ContainerEvent e) {
                e.getChild().addComponentListener(DefaultGraphRenderer.this);
            }

            @Override
            public void componentRemoved(ContainerEvent e) {
                e.getChild().removeComponentListener(DefaultGraphRenderer.this);
            }
        });
    }

    public NodeEndpoint<?> getHoveredEndpoint() {
        return hoveredEndpoint;
    }

    /**
     * Sets the currently hovered endpoint.
     * @param endpoint endpoint being hovered.
     */
    public boolean setHoveredEndpoint(NodeEndpoint<?> endpoint) {
        if (this.hoveredEndpoint != endpoint) {
            this.hoveredEndpoint = endpoint;
            repaint();
            return true;
        } else {
            return false;
        }
    }

    /**
     * Sets the currently hovered connection.
     * @param connection hovered connection, or null if no connection is being hovered over.
     */
    public boolean setHoveredConnection(NodeConnection connection) {
        if (this.hoveredConnection != connection) {
            // Set the cursor if anything is hovered
            setCursor(Cursor.getPredefinedCursor(connection == null ? Cursor.DEFAULT_CURSOR : Cursor.HAND_CURSOR));
            this.hoveredConnection = connection;
            repaint();
            return true;
        } else {
            return false;
        }
    }

    private void mouseDragged(MouseEvent e) {
        repaint();
    }

    private void mouseMoved(MouseEvent e) {
        NodeConnection hoveredConnection;

        if (e.getButton() == MouseEvent.NOBUTTON) {
            hoveredConnection = getConnections().stream()
                    .filter(this::isHovered)
                    .min(Comparator.comparingDouble(this::distanceToClosestAnchor))
                    .orElse(null);
        } else {
            hoveredConnection = null;
        }

        setHoveredConnection(hoveredConnection);
    }

    @Override
    public void doLayout() {
        for (Component component : getComponents()) {
            component.doLayout();
        }
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
        super.setBounds(x, y, width, height);
        doLayout();
    }

    @Override
    public DefaultNodeComponent createComponent(GraphNode node) {
        DefaultNodeComponent component = new DefaultNodeComponent(node, this);
        this.add(component);
        nodes.put(node, component);
        return component;
    }

    @Override
    public void reset() {

    }

    @Override
    public JComponent createRenderTarget() {
        return this;
    }

    private Point screenToRelative(Point screenLocation) {
        Point locationOnScreen = getLocationOnScreen();
        return new Point(
                screenLocation.x - locationOnScreen.x,
                screenLocation.y - locationOnScreen.y
        );
    }

    private Point getPartialPoint(Point source, Point target, float delta) {
        return new Point(
                (int) (source.x + ((target.x - source.x) * delta)),
                (int) (source.y + ((target.y - source.y) * delta))
        );
    }

    private double distanceToClosestAnchor(NodeConnection connection) {
        NodeComponent component = nodes.get(connection.getSource());
        NodeComponent other = nodes.get(connection.getTarget());

        Point mousePosition = getMousePosition();
        if (component == null || other == null || mousePosition == null) {
            return Double.MAX_VALUE; // infinitely far lol
        }

        Point source = screenToRelative(component.getOutputAnchorPoint(connection.getOutput()));
        Point target = screenToRelative(other.getInputAnchorPoint(connection.getInput()));

        double distanceToSource = mousePosition.distance(source);
        double distanceToTarget = mousePosition.distance(target);

        return Math.min(distanceToSource, distanceToTarget);
    }

    private boolean isHovered(NodeConnection connection) {
        NodeComponent component = nodes.get(connection.getSource());
        NodeComponent other = nodes.get(connection.getTarget());

        if (component == null || other == null) {
            return false;
        }

        Point source = screenToRelative(component.getOutputAnchorPoint(connection.getOutput()));
        Point target = screenToRelative(other.getInputAnchorPoint(connection.getInput()));

        double distance_x = Math.abs(source.x - target.x);

        Path2D cursorPath = new Path2D.Float();
        cursorPath.moveTo(source.x, source.y - hoverZoneSize);
        cursorPath.curveTo(
                source.x + (distance_x / 2), source.y - hoverZoneSize,
                target.x - (distance_x / 2), target.y - hoverZoneSize,
                target.x, target.y - hoverZoneSize
        );
        cursorPath.lineTo(target.x, target.y + hoverZoneSize);
        cursorPath.curveTo(
                target.x - (distance_x / 2), target.y + hoverZoneSize,
                source.x + (distance_x / 2), source.y + hoverZoneSize,
                source.x, source.y + hoverZoneSize
        );
        cursorPath.lineTo(source.x, source.y - hoverZoneSize);

        Point mousePosition = getMousePosition();
        return mousePosition != null && cursorPath.contains(mousePosition);
    }

    private void paintConnection(Graphics2D g2d, NodeConnection connection, boolean hovered) {
        NodeComponent component = nodes.get(connection.getSource());
        NodeComponent other = nodes.get(connection.getTarget());

        if (component == null || other == null) {
            return;
        }

        Point source = screenToRelative(component.getOutputAnchorPoint(connection.getOutput()));
        Point target = screenToRelative(other.getInputAnchorPoint(connection.getInput()));
        double distance_x = Math.abs(source.x - target.x);

        Path2D path = new Path2D.Float();
        path.moveTo(source.x, source.y);
        path.curveTo(
                source.x + (distance_x / 2), source.y,
                target.x - (distance_x / 2), target.y,
                target.x, target.y
        );

        Color color = new Color(0x707070);
        if (hovered) {
            color = color.brighter();
        }

        g2d.setColor(color);
        g2d.drawOval(source.x - 2, source.y - 2, 4, 4);
        g2d.drawOval(target.x - 2, target.y - 2, 4, 4);
        g2d.draw(path);
    }

    public java.util.List<NodeConnection> getConnections() {
        return nodes.entrySet().stream().flatMap(entry -> entry.getKey().getConnections().stream()).toList();
    }

    @Override
    public void paint(Graphics g) {
        super.paint(g);

        Graphics2D g2d = (Graphics2D) g;
        g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2d.setStroke(new BasicStroke(3f));

        java.util.List<NodeConnection> connections = getConnections();
        java.util.List<NodeConnection> hoveredConnections = new ArrayList<>();
        for (NodeConnection connection : connections) {
            if (hoveredConnection != connection &&
                    !(connection.getInput() == hoveredEndpoint || connection.getOutput() == hoveredEndpoint)) {
                paintConnection(g2d, connection, false);
            } else {
                hoveredConnections.add(connection);
            }
        }

        // The currently hovered connections will always show on 'top'
        for (NodeConnection hoveredConnection : hoveredConnections) {
            paintConnection(g2d, hoveredConnection, true);
        }
    }

    @Override
    public void close() {

    }

    @Override
    public void componentResized(ComponentEvent e) {
        repaint();
    }

    @Override
    public void componentMoved(ComponentEvent e) {
        repaint();
    }

    @Override
    public void componentShown(ComponentEvent e) {
        repaint();
    }

    @Override
    public void componentHidden(ComponentEvent e) {
        repaint();
    }
}
