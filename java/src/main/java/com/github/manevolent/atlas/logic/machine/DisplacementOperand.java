package com.github.manevolent.atlas.logic.machine;

public class DisplacementOperand implements Operand {
    private final long displacement;

    public DisplacementOperand(long displacement) {
        this.displacement = displacement;
    }

    @Override
    public OperandType getType() {
        return OperandType.STATIC;
    }

    public long getDisplacement() {
        return displacement;
    }

    @Override
    public String toString() {
        return Long.toString(displacement);
    }
}
