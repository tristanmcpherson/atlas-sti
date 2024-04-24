package com.github.manevolent.atlas.model.node;

public interface NodeEndpoint<E extends GraphNode> {

    /**
     * Gets the label for this endpoint.
     * @param instance the instance of this endpoint to construct a label for.
     * @return label string.
     */
    String getLabel(E instance);

}
