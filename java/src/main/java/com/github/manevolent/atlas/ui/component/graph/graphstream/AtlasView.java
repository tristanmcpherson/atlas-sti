/*
 * This file is part of GraphStream <http://graphstream-project.org>.
 *
 * GraphStream is a library whose purpose is to handle static or dynamic
 * graph, create them from scratch, file or any source and display them.
 *
 * This program is free software distributed under the terms of two licenses, the
 * CeCILL-C license that fits European law, and the GNU Lesser General Public
 * License. You can  use, modify and/ or redistribute the software under the terms
 * of the CeCILL-C license as circulated by CEA, CNRS and INRIA at the following
 * URL <http://www.cecill.info> or under the terms of the GNU LGPL as published by
 * the Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY
 * WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
 * PARTICULAR PURPOSE.  See the GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 * The fact that you are presently reading this means that you have had
 * knowledge of the CeCILL-C and LGPL licenses and that you accept their terms.
 */

/**
 * @author Antoine Dutot <antoine.dutot@graphstream-project.org>
 * @author Guilhelm Savin <guilhelm.savin@graphstream-project.org>
 * @author Hicham Brahimi <hicham.brahimi@graphstream-project.org>
 */

package com.github.manevolent.atlas.ui.component.graph.graphstream;

import org.graphstream.graph.Element;
import org.graphstream.ui.graphicGraph.GraphicElement;
import org.graphstream.ui.graphicGraph.GraphicGraph;
import org.graphstream.ui.swing_viewer.DefaultView;
import org.graphstream.ui.swing_viewer.ViewPanel;
import org.graphstream.ui.swing_viewer.util.DefaultMouseManager;
import org.graphstream.ui.swing_viewer.util.DefaultShortcutManager;
import org.graphstream.ui.swing_viewer.util.MouseOverMouseManager;
import org.graphstream.ui.view.GraphRenderer;
import org.graphstream.ui.view.LayerRenderer;
import org.graphstream.ui.view.Viewer;
import org.graphstream.ui.view.camera.Camera;
import org.graphstream.ui.view.camera.DefaultCamera2D;
import org.graphstream.ui.view.util.InteractiveElement;
import org.graphstream.ui.view.util.MouseManager;
import org.graphstream.ui.view.util.ShortcutManager;

import java.awt.*;
import java.awt.event.*;
import java.awt.geom.Point2D;
import java.util.Collection;
import java.util.EnumSet;
import java.util.stream.Stream;

/**
 * Copied and adapted from org.graphstream.ui.swing_viewer.DefaultView
 * See: https://github.com/graphstream/gs-ui-swing/blob/master/src/org/graphstream/ui/swing_viewer/DefaultView.java
 */
public class AtlasView extends ViewPanel {
    private static final long serialVersionUID = -4489484861592064398L;

    protected Viewer viewer;
    protected GraphicGraph graph;
    protected ShortcutManager shortcuts;
    protected MouseManager mouseClicks;
    protected GraphRenderer renderer;

    private final GraphStreamNodeRenderer nodeRenderer;

    public AtlasView(Viewer viewer, String identifier, GraphRenderer renderer,
                     GraphStreamNodeRenderer nodeRenderer) {
        super(identifier);
        this.viewer = viewer;
        this.graph = viewer.getGraphicGraph();
        this.renderer = renderer;
        this.nodeRenderer = nodeRenderer;

        this.setOpaque(false);
        this.setDoubleBuffered(true);
        this.setMouseManager((MouseManager)null);
        this.setShortcutManager((ShortcutManager)null);
        renderer.open(this.graph, this);
    }

    public GraphicGraph getGraph() {
        return graph;
    }

    @Override
    public Camera getCamera() {
        return this.renderer.getCamera();
    }

    @Override
    public void display(GraphicGraph graph, boolean graphChanged) {
        this.repaint();
    }

    @Override
    public void openInAFrame(boolean b) {

    }

    @Override
    public void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D)g;
        this.render(g2);
        super.paintComponents(g);
    }

    @Override
    public void close(GraphicGraph graph) {
        this.renderer.close();
        if (graph != null) {
            graph.setAttribute("ui.viewClosed", new Object[]{this.getIdView()});
        }
        this.shortcuts.release();
        this.mouseClicks.release();
    }

    public void close() {
        close(graph);
    }

    public void render(Graphics2D g) {
        Point2D.Double origin = new Point2D.Double(0.0, 0.0);
        Point2D.Double topLeft = new Point2D.Double();
        g.getTransform().transform(origin, topLeft);
        this.renderer.render(g, (int)topLeft.getX(), (int)topLeft.getY(), this.getWidth(), this.getHeight());
        this.nodeRenderer.render(g, (DefaultCamera2D) this.renderer.getCamera(),
                (int)topLeft.getX(), (int)topLeft.getY(), this.getWidth(), this.getHeight());
        String screenshot = (String)this.graph.getLabel("ui.screenshot");
        if (screenshot != null) {
            this.graph.removeAttribute("ui.screenshot");
            this.renderer.screenshot(screenshot, this.getWidth(), this.getHeight());
        }
    }

    @Override
    public void beginSelectionAt(double x1, double y1) {
        this.renderer.beginSelectionAt(x1, y1);
        this.repaint();
    }

    @Override
    public void selectionGrowsAt(double x, double y) {
        this.renderer.selectionGrowsAt(x, y);
        this.repaint();
    }

    @Override
    public void endSelectionAt(double x2, double y2) {
        this.renderer.endSelectionAt(x2, y2);
        this.repaint();
    }

    @Override
    public Collection<GraphicElement> allGraphicElementsIn(EnumSet<InteractiveElement> types, double x1, double y1, double x2, double y2) {
        return this.renderer.allGraphicElementsIn(types, x1, y1, x2, y2);
    }

    @Override
    public GraphicElement findGraphicElementAt(EnumSet<InteractiveElement> types, double x, double y) {
        return this.renderer.findGraphicElementAt(types, x, y);
    }

    @Override
    public void moveElementAtPx(GraphicElement element, double x, double y) {
        boolean on = this.graph.feedbackXYZ();
        this.graph.feedbackXYZ(true);
        this.renderer.moveElementAtPx(element, x, y);
        this.graph.feedbackXYZ(on);
    }

    @Override
    public void freezeElement(GraphicElement element, boolean frozen) {
        if (frozen) {
            element.setAttribute("layout.frozen", new Object[0]);
        } else {
            element.removeAttribute("layout.frozen");
        }
    }

    public void setBackLayerRenderer(LayerRenderer<Graphics2D> renderer) {
        this.renderer.setBackLayerRenderer(renderer);
        this.repaint();
    }

    public void setForeLayoutRenderer(LayerRenderer<Graphics2D> renderer) {
        this.renderer.setForeLayoutRenderer(renderer);
        this.repaint();
    }

    @Override
    public void setMouseManager(MouseManager manager) {
        if (this.mouseClicks != null) {
            this.mouseClicks.release();
        }

        if (manager == null) {
            manager = new DefaultMouseManager();
        }

        ((MouseManager)manager).init(this.graph, this);
        this.mouseClicks = (MouseManager)manager;
    }

    @Override
    public void resizeFrame(int i, int i1) {
        // Do nothing
    }

    @Override
    public void enableMouseOptions() {
        this.setMouseManager(new MouseOverMouseManager(EnumSet.of(
                InteractiveElement.EDGE, InteractiveElement.NODE, InteractiveElement.SPRITE)));
    }

    @Override
    public void setShortcutManager(ShortcutManager manager) {
        if (this.shortcuts != null) {
            this.shortcuts.release();
        }

        if (manager == null) {
            manager = new DefaultShortcutManager();
        }

        ((ShortcutManager)manager).init(this.graph, this);
        this.shortcuts = (ShortcutManager)manager;
    }

    @Override
    public Object requireFocus() {
        this.requestFocus();
        return null;
    }

    @Override
    public <T, U> void addListener(T descriptor, U listener) {
        String description = (String)descriptor;
        if (description.equals("Mouse")) {
            MouseListener mouse = (MouseListener)listener;
            this.addMouseListener(mouse);
        } else if (description.equals("MouseMotion")) {
            MouseMotionListener mouse = (MouseMotionListener)listener;
            this.addMouseMotionListener(mouse);
        } else {
            if (!description.equals("Key")) {
                throw new RuntimeException("Listener unknown !");
            }

            KeyListener mouse = (KeyListener)listener;
            this.addKeyListener(mouse);
        }

    }

    @Override
    public <T, U> void removeListener(T descriptor, U listener) {
        String description = (String)descriptor;
        if (description.equals("Mouse")) {
            MouseListener mouse = (MouseListener)listener;
            this.removeMouseListener(mouse);
        } else if (description.equals("MouseMotion")) {
            MouseMotionListener mouse = (MouseMotionListener)listener;
            this.removeMouseMotionListener(mouse);
        } else {
            if (!description.equals("Key")) {
                throw new RuntimeException("Listener unknown !");
            }

            KeyListener mouse = (KeyListener)listener;
            this.removeKeyListener(mouse);
        }

    }
}
