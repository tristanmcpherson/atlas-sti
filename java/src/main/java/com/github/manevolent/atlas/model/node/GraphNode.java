package com.github.manevolent.atlas.model.node;

import com.github.manevolent.atlas.model.Anchored;
import org.kordamp.ikonli.Ikon;

import java.awt.*;
import java.util.List;

public interface GraphNode extends Anchored {

    float getX();

    /**
     * Sets the X coordinate for this node in screen space.
     * @param x x coordinate.
     */
    void setX(float x);

    float getY();

    /**
     * Sets the Y coordinate for this node in screen space.
     * @param y y coordinate.
     */
    void setY(float y);

    /**
     * Gets the icon used for this node in the editor.
     * @return Iconli Ikon instance.
     */
    Ikon getIcon();

    /**
     * Gets the represented label for this node.
     * @return human-readable label.
     */
    String getLabel();

    /**
     * Gets the color for this node's label.
     * @return label color.
     */
    Color getLabelColor();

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
     * Gets an output from the given stored name.
     * @param name name stored in configuration.
     * @return node output instance.
     */
    NodeOutput<?> getOutput(String name);

    /**
     * Gets an input from the given stored name.
     * @param name name stored in configuration.
     * @return node input instance.
     */
    NodeInput<?> getInput(String name);

    /**
     * Creates a new NodeConnection instance for this node
     * @param mine my endpoint to add a connection from.
     * @param them the graph node with an endpoint to connect to.
     * @param theirs their endpoint to connect to.
     */
    NodeConnection createConnection(NodeEndpoint<?> mine, GraphNode them, NodeEndpoint<?> theirs);
}
