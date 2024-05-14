package com.github.manevolent.atlas.logic.machine;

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

}
