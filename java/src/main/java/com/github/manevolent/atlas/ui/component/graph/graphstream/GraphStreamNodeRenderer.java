package com.github.manevolent.atlas.ui.component.graph.graphstream;

import com.github.manevolent.atlas.model.node.GraphNode;
import com.github.manevolent.atlas.ui.component.graph.NodeComponent;
import com.github.manevolent.atlas.ui.component.graph.NodeRenderer;
import org.graphstream.graph.Graph;
import org.graphstream.graph.implementations.SingleGraph;
import org.graphstream.ui.graphicGraph.GraphicGraph;
import org.graphstream.ui.graphicGraph.stylesheet.Selector;
import org.graphstream.ui.swing.SwingGraphRenderer;
import org.graphstream.ui.swing_viewer.SwingViewer;
import org.graphstream.ui.view.GraphRenderer;
import org.graphstream.ui.view.View;
import org.graphstream.ui.view.Viewer;
import org.graphstream.ui.view.camera.Camera;
import org.graphstream.ui.view.camera.DefaultCamera2D;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;

public class GraphStreamNodeRenderer implements NodeRenderer {
    private Graph graph;
    private AtlasView view;

    private final java.util.List<GraphStreamNodeComponent> components = new ArrayList<>();

    public GraphStreamNodeRenderer() {
        this.graph = new SingleGraph("Atlas");
    }

    public Graph getGraph() {
        return graph;
    }

    public void setGraph(Graph graph) {
        this.graph = graph;
    }

    @Override
    public GraphStreamNodeComponent createComponent(GraphNode node) {
        GraphStreamNodeComponent component = new GraphStreamNodeComponent(graph, node);
        this.components.add(component);
        return component;
    }

    @Override
    public void reset() {
        graph.clear();
    }

    @Override
    public AtlasView createTarget() {
        AtlasView view = this.view;
        if (view != null) {
            return view;
        }

        graph.setAttribute("ui.quality");
        graph.setAttribute("ui.antialias");

        Color backgroundColor = new JPanel().getBackground();
        graph.setAttribute("ui.stylesheet",
                String.format("graph { fill-color: rgb(%d,%d,%d); padding: 40px; }",
                        backgroundColor.getRed(), backgroundColor.getGreen(), backgroundColor.getBlue())
        );

        graph.nodes().forEach(node -> {
            node.setAttribute("ui.style", "text-alignment: above; text-padding: 3px, 2px; text-background-mode: rounded-box; text-background-color: #EB2; text-color: #222;");
        });

        graph.edges().forEach(edge -> {
            edge.setAttribute("ui.style", "shape: freeplane; size: 3px; fill-color: #888;");
        });

        SwingViewer viewer = new SwingViewer(graph, Viewer.ThreadingModel.GRAPH_IN_GUI_THREAD);

        GraphRenderer<?, ?> renderer = new SwingGraphRenderer() {
            @Override
            public View createDefaultView(Viewer viewer, String id) {
                return new AtlasView(viewer, id, this, GraphStreamNodeRenderer.this);
            }
        };

        view = (AtlasView) viewer.addView(SwingViewer.DEFAULT_VIEW_ID, renderer);
        return this.view = view;
    }

    @Override
    public void close() {
        if (this.view != null) {
            this.view.close();
        }
    }

    public void render(Graphics2D g, DefaultCamera2D camera, int x, int y, int width, int height) {
        GraphicGraph graph = view.getGraph();
        graph.computeBounds();
        camera.setBounds(graph);
        camera.setViewport((double)x, (double)y, (double)width, (double)height);
        camera.pushView(graph);
        components.forEach(components -> components.render(g, camera));
        camera.popView();
    }
}
