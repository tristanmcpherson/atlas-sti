package com.github.manevolent.atlas.logic.machine;

import java.io.IOException;

public interface Emulator {

    Instruction step() throws IOException;

}
