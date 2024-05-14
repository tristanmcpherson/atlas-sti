package com.github.manevolent.atlas.logic.machine.v850e;

import com.github.manevolent.atlas.BitReader;
import com.github.manevolent.atlas.logic.machine.AbstractInstructionSet;
import com.github.manevolent.atlas.logic.machine.InstructionDecoder;
import com.github.manevolent.atlas.model.MemorySource;

import java.nio.ByteOrder;

public class V850EInstructionSet extends AbstractInstructionSet {
    public V850EInstructionSet(ByteOrder byteOrder) {
        super(byteOrder);
    }

    @Override
    public InstructionDecoder newDecoder(MemorySource memorySource, long offset) {
        return new V850EInstructionDecoder(this, memorySource, offset);
    }
}
