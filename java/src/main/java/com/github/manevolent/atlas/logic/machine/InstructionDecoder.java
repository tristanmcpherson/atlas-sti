package com.github.manevolent.atlas.logic.machine;

import java.io.IOException;

public interface InstructionDecoder {

    Instruction read() throws IOException;

    Emulator emulate();

}
