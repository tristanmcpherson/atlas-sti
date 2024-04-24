package com.github.manevolent.atlas.model.node;

import com.github.manevolent.atlas.model.AbstractAnchored;

public class NodeConnection extends AbstractAnchored {

    private GraphNode source;
    private NodeOutput<?> output;

    private GraphNode target;
    private NodeInput<?> input;

    public NodeConnection() {

    }

    public NodeConnection(GraphNode source, NodeOutput<?> output, GraphNode target, NodeInput<?> input) {
        this.source = source;
        this.output = output;
        this.target = target;
        this.input = input;
    }

    public GraphNode getSource() {
        return source;
    }

    public void setSource(GraphNode source) {
        this.source = source;
    }

    public NodeOutput<?> getOutput() {
        return output;
    }

    public void setOutput(NodeOutput<?> output) {
        this.output = output;
    }

    public GraphNode getTarget() {
        return target;
    }

    public void setTarget(GraphNode target) {
        this.target = target;
    }

    public NodeInput<?> getInput() {
        return input;
    }

    public void setInput(NodeInput<?> input) {
        this.input = input;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof NodeConnection conn && equals(conn);
    }

    public boolean equals(NodeConnection other) {
        return other.getOutput() == getOutput() && other.getInput() == getInput()
                && other.getSource() == getSource() && other.getTarget() == getTarget();
    }
}
