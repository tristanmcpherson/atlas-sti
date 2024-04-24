package com.github.manevolent.atlas.model.node;

import com.github.manevolent.atlas.model.Axis;
import com.github.manevolent.atlas.model.Table;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.carbonicons.CarbonIcons;

import java.awt.*;
import java.util.*;
import java.util.List;

public class TableNode extends AbstractGraphNode implements NodeOutput<TableNode> {
    private static final Map<Axis, Input> inputLookupMap = new HashMap<>();
    static {
        inputLookupMap.put(Axis.X, Input.X);
        inputLookupMap.put(Axis.Y, Input.Y);
        inputLookupMap.put(Axis.Z, Input.Z);
        inputLookupMap.put(Axis.W, Input.W);
    }

    private Table table;

    public Table getTable() {
        return table;
    }

    public void setTable(Table table) {
        this.table = table;
    }

    @Override
    public List<? extends NodeInput<?>> getInputs() {
        return table.getAxes().keySet().stream()
                .map(inputLookupMap::get)
                .map(i -> (NodeInput<?>) i)
                .toList();
    }

    @Override
    public List<NodeOutput<?>> getOutputs() {
        return Collections.singletonList(this);
    }

    @Override
    public String getLabel(TableNode instance) {
        return "Output";
    }

    @Override
    public Ikon getIcon() {
        return CarbonIcons.DATA_TABLE;
    }

    @Override
    public String getLabel() {
        return table.getName();
    }

    @Override
    public Color getColor() {
        return Color.WHITE;
    }

    public enum Input implements NodeInput<TableNode> {
        X(Axis.X, "X"),
        Y(Axis.Y, "Y"),
        Z(Axis.Z, "Z"),
        W(Axis.W, "W");

        private final Axis axis;
        private final String label;

        Input(Axis axis, String label) {
            this.axis = axis;
            this.label = label;
        }

        @Override
        public String getLabel(TableNode tableNode) {
            //TODO "X (psi)" or "Y (mm)"
            return label;
        }

        public Axis getAxis() {
            return axis;
        }
    }
}
