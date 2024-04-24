package com.github.manevolent.atlas.ui.component.graph;

import com.github.manevolent.atlas.model.node.GraphNode;

public interface NodeComponent {

    GraphNode getNode();

    void setupNodes();

    void setupEdges();

}
