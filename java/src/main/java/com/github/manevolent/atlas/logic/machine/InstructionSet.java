package com.github.manevolent.atlas.logic.machine;


import com.github.manevolent.atlas.model.MemorySource;

import java.nio.ByteOrder;

public interface InstructionSet {

    ByteOrder getByteOrder();

    InstructionDecoder newDecoder(MemorySource memorySource, long offset);

}
