package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.model.node.GraphNode;

import javax.swing.*;

public interface NodeRenderer {

    /**
     * Renders a node to a given component, returning the component created.
     * @param node node to render to a component.
     * @return implementation-specific component instance.
     */
    NodeComponent createComponent(GraphNode node);

    /**
     * Resets the graph, effectively clearing all nodes and connections.
     */
    void reset();

    /**
     * Creates a swing render target for the renderer.
     * @return render target instance.
     */
    JComponent createTarget();

    /**
     * Called to deconstruct and close this node renderer.
     */
    void close();

}
