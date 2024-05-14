package com.github.manevolent.atlas.logic.machine;

import com.github.manevolent.atlas.BitReader;

public interface InstructionDescriptor {

    Instruction parse(BitReader reader);

}
