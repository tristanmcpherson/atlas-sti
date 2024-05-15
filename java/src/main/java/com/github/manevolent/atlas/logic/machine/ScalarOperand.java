package com.github.manevolent.atlas.logic.machine;

import com.github.manevolent.atlas.Frame;

public class ScalarOperand implements Operand {
    private final long data;

    public ScalarOperand(long data) {
        this.data = data;
    }

    @Override
    public OperandType getType() {
        return OperandType.STATIC;
    }

    public long getScalar() {
        return data;
    }

    @Override
    public String toString() {
        return Long.toString(data);
    }
}
