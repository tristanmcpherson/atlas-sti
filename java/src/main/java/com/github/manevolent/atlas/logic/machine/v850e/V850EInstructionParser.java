package com.github.manevolent.atlas.logic.machine.v850e;

import com.github.manevolent.atlas.BitReader;
import com.github.manevolent.atlas.logic.machine.Instruction;

import java.io.IOException;

public interface V850EInstructionParser {

    int parse(BitReader reader, Instruction instruction) throws IOException;

}
