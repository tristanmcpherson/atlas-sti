package com.github.manevolent.atlas.model.node;

import com.github.manevolent.atlas.model.AbstractAnchored;

import java.util.ArrayList;
import java.util.List;

public abstract class AbstractGraphNode extends AbstractAnchored implements GraphNode {
    // The upper-left corner of the node itself
    private float x = 0, y = 0;

    /**
     * The outgoing connections on this graph node
     */
    private List<NodeConnection> connections = new ArrayList<>();

    @Override
    public float getY() {
        return y;
    }

    @Override
    public void setY(float y) {
        this.y = y;
    }

    @Override
    public float getX() {
        return x;
    }

    @Override
    public void setX(float x) {
        this.x = x;
    }

    @Override
    public void setConnections(List<NodeConnection> connections) {
        this.connections = connections;
    }

    @Override
    public List<NodeConnection> getConnections() {
        return connections;
    }


}
