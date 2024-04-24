package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.model.node.GraphNode;
import com.github.manevolent.atlas.model.node.NodeConnection;

import javax.swing.*;
import java.awt.*;

import java.awt.event.*;
import java.awt.geom.Path2D;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class DefaultNodeRenderer extends JPanel implements NodeRenderer, ComponentListener {
    private static final Color backgroundColor = new Color(0x303030);

    private final Map<GraphNode, NodeComponent> nodes = new HashMap<>();

    public DefaultNodeRenderer() {
        setBackground(backgroundColor);
        setLayout(null);

        addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                DefaultNodeRenderer.this.mouseMoved(e);
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                DefaultNodeRenderer.this.mouseDragged(e);
            }
        });

        addContainerListener(new ContainerAdapter() {
            @Override
            public void componentAdded(ContainerEvent e) {
                e.getChild().addComponentListener(DefaultNodeRenderer.this);
            }

            @Override
            public void componentRemoved(ContainerEvent e) {
                e.getChild().removeComponentListener(DefaultNodeRenderer.this);
            }
        });
    }

    private void mouseDragged(MouseEvent e) {
        repaint();
    }

    private void mouseMoved(MouseEvent e) {
        repaint();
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
        DefaultNodeComponent component = new DefaultNodeComponent(node);
        this.add(component);
        nodes.put(node, component);
        return component;
    }

    @Override
    public void reset() {

    }

    @Override
    public JComponent createTarget() {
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

    @Override
    public void paint(Graphics g) {
        super.paint(g);

        Graphics2D g2d = (Graphics2D) g;
        g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2d.setStroke(new BasicStroke(3f));

        AtomicBoolean anyHovered = new AtomicBoolean();
        nodes.forEach((graphNode, component) -> {
            for (NodeConnection connection : component.getNode().getConnections()) {
                NodeComponent other = nodes.get(connection.getTarget());
                if (other == null) {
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

                int cursorHotzone = 7;

                Path2D cursorPath = new Path2D.Float();
                cursorPath.moveTo(source.x, source.y - cursorHotzone);
                cursorPath.curveTo(
                        source.x + (distance_x / 2), source.y - cursorHotzone,
                        target.x - (distance_x / 2), target.y - cursorHotzone,
                        target.x, target.y - cursorHotzone
                );
                cursorPath.lineTo(target.x, target.y + cursorHotzone);
                cursorPath.curveTo(
                        target.x - (distance_x / 2), target.y + cursorHotzone,
                        source.x + (distance_x / 2), source.y + cursorHotzone,
                        source.x, source.y + cursorHotzone
                );
                cursorPath.lineTo(source.x, source.y - cursorHotzone);

                Point mousePosition = getMousePosition();
                Color color = new Color(0x707070);
                if (mousePosition != null && !anyHovered.get() && cursorPath.contains(mousePosition)) {
                    color = color.brighter();
                    anyHovered.set(true);
                }
                g2d.setColor(color);

                g2d.drawOval(source.x - 2, source.y - 2, 4, 4);
                g2d.drawOval(target.x - 2, target.y - 2, 4, 4);
                g2d.draw(path);
            }
        });

        setCursor(Cursor.getPredefinedCursor(anyHovered.get() ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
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
