package com.github.manevolent.atlas.model.node;

import com.github.manevolent.atlas.model.AbstractAnchored;
import com.github.manevolent.atlas.ui.component.graph.NodeComponent;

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

    @Override
    public void addConnection(NodeEndpoint<?> mine, GraphNode them, NodeEndpoint<?> theirs) {
        if (!getInputs().contains(mine) && !getOutputs().contains(mine)) {
            throw new IllegalArgumentException("Endpoint doesn't exist on " + toString() + ": " + mine.toString());
        }

        if (mine instanceof NodeInput<?> && theirs instanceof NodeInput<?>) {
            throw new IllegalArgumentException("Cannot connect two inputs");
        } else if (mine instanceof NodeOutput<?> && theirs instanceof NodeOutput<?>) {
            throw new IllegalArgumentException("Cannot connect two outputs");
        }

        NodeConnection connection = new NodeConnection();
        if (mine instanceof NodeInput<?> input && theirs instanceof NodeOutput<?> output) {
            connection.setTarget(this);
            connection.setInput(input);

            connection.setSource(them);
            connection.setOutput(output);
        } else if (mine instanceof NodeOutput<?> output && theirs instanceof NodeInput<?> input) {
            connection.setSource(this);
            connection.setOutput(output);

            connection.setTarget(them);
            connection.setInput(input);
        } else {
            // This shouldn't happen unless we have anything other that inputs & outputs
            throw new UnsupportedOperationException("Unsupported endpoint configuration: " + mine + ", " + theirs);
        }

        if (connections.stream().noneMatch(c -> c.equals(connection))) {
            connections.add(connection);
        }
    }


}
