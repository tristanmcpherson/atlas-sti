package com.github.manevolent.atlas.logic.machine;

public class RegisterOperand implements Operand {
    private final Register register;

    public RegisterOperand(Register register) {
        this.register = register;
    }

    @Override
    public OperandType getType() {
        return OperandType.REGISTER;
    }

    @Override
    public String toString() {
        return register.getName();
    }
}
