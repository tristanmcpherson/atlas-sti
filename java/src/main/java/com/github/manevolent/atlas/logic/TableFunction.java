package com.github.manevolent.atlas.logic;

import ghidra.program.model.address.Address;

/**
 * Models a table function
 */
public interface TableFunction {

    Address getEntryPoint();

    int getDimensions();

    float compute(Address structureAddress, int... coordinates);

}
