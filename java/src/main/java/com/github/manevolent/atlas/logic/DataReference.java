package com.github.manevolent.atlas.logic;

import com.github.manevolent.atlas.logic.machine.Instruction;

public class DataReference {
    private final Instruction instruction;
    private final Pointer data;

    public DataReference(Instruction instruction, Pointer data) {
        this.instruction = instruction;
        this.data = data;
    }

    public Instruction getInstruction() {
        return instruction;
    }

    public Pointer getCode() {
        return getInstruction().getLocation();
    }

    public Pointer getData() {
        return data;
    }
}
