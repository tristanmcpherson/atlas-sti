package com.github.manevolent.atlas.logic;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;

import java.io.IOException;
import java.util.List;

/**
 * Describes an ECU OS
 */
public interface OS {

    /**
     * Gets the name of this OS
     * @return OS name
     */
    String getName();

    /**
     * Gets the architecture of this OS
     * @return platform/SoC architecture
     */
    Architecture getArchitecture();

    /**
     * Finds table structures in a calibration/ROM.
     *
     * @param calibration      calibration to search for tables in.
     * @param progressListener a progress listener to relay progress information to a UI.
     * @return a list of table structures.
     */
    List<TableStructure> findTableStructures(Calibration calibration, ProgressListener progressListener);

    /**
     * Attempts to find a table structure at a given offset. The offset should be the pointer that assembly
     * code references.
     * @param calibration calibration to read.
     * @param offset offset to look for a table structure at.
     * @return TableStructure instance if a table was found, null otherwise.
     * @throws IOException if there is an I/O problem reading or finding the table structure.
     */
    TableStructure findTableStructure(Calibration calibration, long offset) throws IOException;

    /**
     * Gets data references in a calibration/ROM by searching for instructions that point at data regions.
     * @param calibration      calibration to search for data references in.
     * @param progressListener a progress listener to relay progress information to a UI.
     * @return a list of data references.
     */
    List<DataReference> getDataReferences(Calibration calibration, ProgressListener progressListener);

}
