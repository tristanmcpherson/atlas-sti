package com.github.manevolent.atlas.model.node;

import com.github.manevolent.atlas.model.Anchored;
import org.kordamp.ikonli.Ikon;

import java.util.List;

public interface GraphNode extends Anchored {

    float getX();

    void setX(float x);

    float getY();

    void setY(float y);

    Ikon getIcon();

    String getLabel();

    /**
     * Gets a list of active connections from this node's outputs to another node's inputs.
     * @return connection list.
     */
    List<NodeConnection> getConnections();

    /**
     * Sets the list of active connections for this node.
     * @param connections connection list.
     */
    void setConnections(List<NodeConnection> connections);

    /**
     * Gets the available inputs for this node.
     *
     * @return inputs
     */
    List<? extends NodeInput<?>> getInputs();

    /**
     * Gets the available outputs for this node.
     * @return outputs
     */
    List<? extends NodeOutput<?>> getOutputs();

    /**
     * Add a new connection to this node.
     * @param mine my endpoint to add a connection from.
     * @param theirs their endpoint to connect to.
     */
    void addConnection(NodeEndpoint<?> mine, GraphNode them, NodeEndpoint<?> theirs);
}
