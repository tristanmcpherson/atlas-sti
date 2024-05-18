package com.github.manevolent.atlas.logic;

import ghidra.program.model.address.Address;

public interface EmulatedTable {

    Address getTableAddress();

    int getNumDimensions();

    float emulate(int... coordinates);

}
