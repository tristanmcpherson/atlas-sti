package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.node.*;
import com.github.manevolent.atlas.ui.behavior.ChangeType;
import com.github.manevolent.atlas.ui.behavior.Model;
import com.github.manevolent.atlas.ui.util.Colors;

import javax.swing.*;
import javax.swing.event.AncestorEvent;
import javax.swing.event.AncestorListener;
import java.awt.*;

import java.awt.event.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.stream.Collectors;

public class DefaultGraphRenderer extends GraphComponent implements GraphRenderer, ComponentListener {
    private static final int emptyBufferSpace = 512;
    private static final Color backgroundColor = new Color(0x303030);
    private static final int hoverZoneSize = 10;

    private final Map<GraphNode, DefaultNodeComponent> nodes = new HashMap<>();
    private final GraphPage page;

    private final GraphModule module;

    private DefaultEndpointComponent pressedEndpoint;
    private DefaultEndpointComponent hoveredEndpoint;
    private NodeConnection hoveredConnection;

    public DefaultGraphRenderer(GraphPage page, GraphModule module) {
        this.page = page;
        this.module = module;

        setOpaque(true);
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

        addAncestorListener(new AncestorListener() {
            @Override
            public void ancestorAdded(AncestorEvent event) {
                updateBounds();
            }

            @Override
            public void ancestorRemoved(AncestorEvent event) {

            }

            @Override
            public void ancestorMoved(AncestorEvent event) {

            }
        });
    }

    public GraphPage getPage() {
        return page;
    }

    public DefaultEndpointComponent getHoveredEndpoint() {
        return hoveredEndpoint;
    }

    private Cursor getCursorToUse() {
        boolean hand = hoveredEndpoint != null || pressedEndpoint != null || hoveredConnection != null;
        return Cursor.getPredefinedCursor(hand ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR);
    }

    private void updateCursor() {
        setCursor(getCursorToUse());
    }

    /**
     * Sets the currently hovered endpoint.
     * @param endpoint endpoint being hovered.
     */
    public boolean setHoveredEndpoint(DefaultEndpointComponent endpoint) {
        if (this.hoveredEndpoint != endpoint) {
            this.hoveredEndpoint = endpoint;

            // Set the cursor if anything is hovered
            updateCursor();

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
            this.hoveredConnection = connection;

            // Set the cursor if anything is hovered
            updateCursor();

            repaint();
            return true;
        } else {
            return false;
        }
    }

    /**
     * Gets the currently pressed endpoint.
     * @return pressed endpoint, or null if no endpoint is pressed.
     */
    public DefaultEndpointComponent getPressedEndpoint() {
        return pressedEndpoint;
    }

    /**
     * Finds an endpoint component from a given graph node and its corresponding endpoint
     * @param graphNode graph node to search on
     * @param endpoint endpoint to find on the graph node provided
     * @return endpoint component found, null otherwise.
     */
    public DefaultEndpointComponent getEndpointComponent(GraphNode graphNode, NodeEndpoint<?> endpoint) {
        return nodes.get(graphNode).getEndpointComponent(endpoint);
    }

    /**
     * Sets the currently pressed endpoint. This is primarily used to draw the temporarily-dragged connection lines.
     * @param endpoint pressed endpoint, or null if no endpoint is pressed.
     */
    public boolean setPressedEndpoint(DefaultEndpointComponent endpoint) {
        if (this.pressedEndpoint != endpoint) {
            if (endpoint == null && hoveredEndpoint != null && hoveredEndpoint != pressedEndpoint) {
                NodeConnection connection;
                try {
                    // We should create a new connection!
                    connection = pressedEndpoint.getGraphNode().createConnection(
                            pressedEndpoint.getEndpoint(),
                            hoveredEndpoint.getGraphNode(),
                            hoveredEndpoint.getEndpoint());

                    // Ensure these can be called
                    connection.getInput();
                    connection.getOutput();

                    page.addConnection(connection);
                } catch (Exception ex) {
                    Log.ui().log(Level.WARNING, "Problem creating node connection", ex);
                }

                this.pressedEndpoint = null;
            } else if (endpoint != null && endpoint.getEndpoint() instanceof NodeInput<?> input) {
                // Try to detach this endpoint if it was already connected
                NodeConnection connection = getConnections().stream()
                        .filter(c -> c.getTarget() == endpoint.getGraphNode() && c.getInput() == input)
                        .findFirst().orElse(null);

                if (connection != null) {
                    this.pressedEndpoint = getEndpointComponent(connection.getSource(), connection.getOutput());
                    page.removeConnection(connection);
                } else {
                    this.pressedEndpoint = endpoint;
                }
            } else {
                this.pressedEndpoint = endpoint;
            }

            updateHoveredConnection();

            // Set the cursor if anything is hovered
            updateCursor();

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
        if (e.getButton() == MouseEvent.NOBUTTON) {
            updateHoveredConnection();
        } else {
            setHoveredConnection(null);
        }
    }

    @Override
    public Point getGraphMousePosition() {
        return getMousePosition();
    }

    private void updateHoveredConnection() {
        if (pressedEndpoint != null) {
            setHoveredConnection(null);
            return;
        }

        NodeConnection hoveredConnection = getConnections().stream()
                .filter(this::isHovered)
                .min(Comparator.comparingDouble(this::distanceToClosestAnchor))
                .orElse(null);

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
        component.revalidate();
        return component;
    }

    @Override
    public void deleteComponent(NodeComponent component) {
        if (component instanceof DefaultNodeComponent defaultNodeComponent) {
            this.remove(defaultNodeComponent);
            nodes.remove(component.getGraphNode());
            repaint();
        }
    }

    @Override
    public void reset() {
        hoveredConnection = null;
        pressedEndpoint = null;
        hoveredEndpoint = null;

        repaint();
    }

    @Override
    public GraphComponent createRenderTarget() {
        return this;
    }

    private Point screenToRelative(Point screenLocation) {
        Point locationOnScreen = getLocationOnScreen();
        return new Point(
                screenLocation.x - locationOnScreen.x,
                screenLocation.y - locationOnScreen.y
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
        DefaultNodeComponent component = nodes.get(connection.getSource());
        DefaultNodeComponent other = nodes.get(connection.getTarget());

        if (component == null || other == null) {
            return false;
        } else if (!component.isShowing() || !other.isShowing()) {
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

        paintConnection(g2d, source, target, connection.getOutput().getColor(), hovered);
    }

    private void paintConnection(Graphics2D g2d, Point source, Point target, Color color, boolean hovered) {
        if (source == null || target == null) {
            return;
        }

        double distance_x = Math.abs(source.x - target.x);

        if (hovered) {
            g2d.setStroke(new BasicStroke(4f));
        } else {
            g2d.setStroke(new BasicStroke(3f));
            color = Colors.withAlpha(color, 128);
        }

        g2d.setColor(color);

        Path2D path = new Path2D.Float();
        path.append(new Ellipse2D.Float(source.x - 2, source.y - 2, 4, 4), false);
        path.moveTo(source.x, source.y);
        path.curveTo(
                source.x + (distance_x / 2), source.y,
                target.x - (distance_x / 2), target.y,
                target.x, target.y
        );
        path.append(new Ellipse2D.Float(target.x - 2, target.y - 2, 4, 4), false);
        path.moveTo(target.x, target.y);

        g2d.draw(path);
    }

    public java.util.List<NodeConnection> getConnections() {
        return page.getProject().getNodeConnections().stream()
                .filter(connection -> connection.getSource().getModule() == module
                        || connection.getTarget().getModule() == module)
                .toList();
    }

    public java.util.List<NodeConnection> getConnections(GraphNode node) {
        return getConnections().stream().filter(
                connection -> connection.getSource() == node
        ).collect(Collectors.toList());
    }

    @Override
    public void paint(Graphics g) {
        g.setColor(getBackground());
        g.fillRect(0, 0, getWidth(), getHeight());

        super.paint(g);

        Graphics2D g2d = (Graphics2D) g;
        g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        java.util.List<NodeConnection> connections = getConnections();
        java.util.List<NodeConnection> hoveredConnections = new ArrayList<>();
        for (NodeConnection connection : connections) {
            boolean isHoveredEndpoint = hoveredEndpoint != null &&
                    ((connection.getSource() == hoveredEndpoint.getGraphNode()
                            && connection.getOutput() == hoveredEndpoint.getEndpoint()) ||
                    (connection.getTarget() == hoveredEndpoint.getGraphNode()
                            && connection.getInput() == hoveredEndpoint.getEndpoint()));

            if (pressedEndpoint != null || hoveredConnection != connection && !isHoveredEndpoint) {
                paintConnection(g2d, connection, false);
            } else {
                // Queue to render later (on top)
                hoveredConnections.add(connection);
            }
        }

        // The currently hovered connections will always show on 'top'
        for (NodeConnection hoveredConnection : hoveredConnections) {
            paintConnection(g2d, hoveredConnection, true);
        }

        // Paint the connection being created
        if (pressedEndpoint != null) {
            NodeComponent component = nodes.get(pressedEndpoint.getGraphNode());
            if (component != null) {
                Point source = screenToRelative(pressedEndpoint.getAnchorPoint());

                Point target;
                if (hoveredEndpoint != null) {
                    target = screenToRelative(hoveredEndpoint.getAnchorPoint());
                } else {
                    target = getMousePosition();
                }

                Color color = new Color(0x707070);

                if (pressedEndpoint.getEndpoint() instanceof NodeInput<?>) {
                    // Flip the endpoints for the Bézier curve order
                    Point temp = source;
                    source = target;
                    target = temp;
                } else if (pressedEndpoint.getEndpoint() instanceof NodeOutput<?> output) {
                   color = output.getColor();
                }

                paintConnection(g2d, source, target, color, true);
            }
        }
    }

    @Override
    public void close() {

    }

    private void updateBounds() {
        Dimension currentSize = getVisibleRect().getSize();
        Rectangle rectangle = new Rectangle(0, 0, currentSize.width, currentSize.height);

        for (Component component : getComponents()) {
            rectangle.x = Math.min(rectangle.x, component.getX());
            rectangle.y = Math.min(rectangle.y, component.getY());
        }

        if (rectangle.x < 0 || rectangle.y < 0) {
            for (Component component : getComponents()) {
                Point location = component.getLocation();
                location = new Point(location.x - rectangle.x, location.y - rectangle.y);
                component.setLocation(location);
            }
        }

        for (Component component : getComponents()) {
            rectangle.width = Math.max(rectangle.width, component.getX() + component.getWidth());
            rectangle.height = Math.max(rectangle.height, component.getY() + component.getHeight());
        }

        rectangle.width += emptyBufferSpace;
        rectangle.height += emptyBufferSpace;

        Dimension newSize = rectangle.getSize();
        setSize(newSize);
        setPreferredSize(newSize);
    }

    @Override
    public void componentResized(ComponentEvent e) {
        updateBounds();
        repaint();
    }

    @Override
    public void componentMoved(ComponentEvent e) {
        updateBounds();
        repaint();
    }

    @Override
    public void componentShown(ComponentEvent e) {
        updateBounds();
        repaint();
    }

    @Override
    public void componentHidden(ComponentEvent e) {
        updateBounds();
        repaint();
    }

    public void onNodeChanged() {
        page.getEditor().fireModelChange(Model.GRAPH, ChangeType.MODIFIED);
    }
}
