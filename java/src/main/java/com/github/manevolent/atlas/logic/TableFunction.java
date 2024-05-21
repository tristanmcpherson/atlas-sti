package com.github.manevolent.atlas.logic;

/**
 * Accurately models a table function in an OS with  adherence to OS logic/behavior.
 */
public interface TableFunction {

    /**
     * Gets the OS the function corresponds to.
     * @return OS instance.
     */
    OS getOS();

    /**
     * Gets the entry-point offset for this function
     * @return
     */
    long getOffset();

    /**
     * Gets the dimensions for this function.
     * @return
     */
    int getDimensions();

    /**
     * Inspects the layout of table structures used by this function.
     * @return function table layout.
     */
    TablePlan inspect();

    /**
     * Computes, either by informed model or by direct instruction emulation, the OS-accurate value of a cell in this table.
     * @param structureAddress the location of the address for the table structure or data.
     * @param coordinates the coordinates (in order x, y, z) of the table to look up.
     * @return the cell at the location requested, interpolated and processed as according to OS behavior.
     */
    float compute(long structureAddress, int... coordinates);

    default float compute(TableExecution execution, int... coordinates) {
        return compute(execution.getDataOffset(), coordinates);
    }

}
