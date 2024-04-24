package com.github.manevolent.atlas.model.node;

import java.awt.*;

public interface NodeOutput<E extends GraphNode> extends NodeEndpoint<E> {

    String getLabel();

    Color getColor();

}
