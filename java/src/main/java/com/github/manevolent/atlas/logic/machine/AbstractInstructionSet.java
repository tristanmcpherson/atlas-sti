package com.github.manevolent.atlas.logic.machine;

import java.nio.ByteOrder;

public abstract class AbstractInstructionSet implements InstructionSet {
    private final ByteOrder byteOrder;

    public AbstractInstructionSet(ByteOrder byteOrder) {
        this.byteOrder = byteOrder;
    }

    @Override
    public ByteOrder getByteOrder() {
        return byteOrder;
    }
}
