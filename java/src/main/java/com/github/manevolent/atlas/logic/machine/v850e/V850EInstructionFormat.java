package com.github.manevolent.atlas.logic.machine.v850e;

import com.github.manevolent.atlas.BitReader;
import com.github.manevolent.atlas.logic.machine.Instruction;

public enum V850EInstructionFormat implements V850EInstructionParser {

    FORMAT_1,
    FORMAT_2,
    FORMAT_3,
    FORMAT_4,
    FORMAT_5,
    FORMAT_6,
    ;


    @Override
    public int parse(BitReader reader, Instruction instruction) {
        throw new UnsupportedOperationException();
    }
}
