package com.github.manevolent.atlas.logic.machine;

import com.github.manevolent.atlas.Frame;

public class ImmediateOperand implements Operand {
    private final byte[] data;

    public ImmediateOperand(byte[] data) {
        this.data = data;
    }

    @Override
    public OperandType getType() {
        return OperandType.STATIC;
    }

    public byte[] getData() {
        return data;
    }

    @Override
    public String toString() {
        return Frame.toHexString(getData());
    }
}
