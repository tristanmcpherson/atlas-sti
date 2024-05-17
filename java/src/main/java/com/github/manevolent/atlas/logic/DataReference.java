package com.github.manevolent.atlas.logic;

import ghidra.program.model.lang.InstructionPrototype;
import ghidra.program.model.listing.CodeUnit;

public class DataReference {
    private final InstructionPrototype instruction;
    private final Pointer data;

    public DataReference(InstructionPrototype instruction, Pointer data) {
        this.instruction = instruction;
        this.data = data;
    }

    public InstructionPrototype getInstruction() {
        return instruction;
    }

    public Pointer getCode() {
        return null;
    }

    public Pointer getData() {
        return data;
    }
}
