package com.github.manevolent.atlas.logic;

import ghidra.program.model.lang.InstructionPrototype;
import ghidra.program.model.listing.CodeUnit;
import ghidra.program.model.listing.Instruction;

public class DataReference {
    private final Pointer instruction;
    private final Pointer data;

    public DataReference(Pointer instruction, Pointer data) {
        this.instruction = instruction;
        this.data = data;
    }

    public Pointer getInstruction() {
        return instruction;
    }

    public Pointer getData() {
        return data;
    }
}
