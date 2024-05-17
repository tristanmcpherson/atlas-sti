package com.github.manevolent.atlas.logic;

import ghidra.program.model.lang.InstructionPrototype;
import ghidra.program.model.listing.CodeUnit;
import ghidra.program.model.listing.Instruction;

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
        return null;
    }

    public Pointer getData() {
        return data;
    }
}
