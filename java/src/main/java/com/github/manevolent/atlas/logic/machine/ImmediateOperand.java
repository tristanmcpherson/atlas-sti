package com.github.manevolent.atlas.logic.machine;

import com.github.manevolent.atlas.Frame;

public class ImmediateOperand implements Operand {
    private final int data;

    public ImmediateOperand(int data) {
        this.data = data;
    }

    @Override
    public OperandType getType() {
        return OperandType.STATIC;
    }

    public int getData() {
        return data;
    }

    @Override
    public String toString() {
        return Integer.toString(getData());
    }
}
