package com.github.manevolent.atlas.logic;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;

import java.io.IOException;
import java.util.stream.Stream;

/**
 * Describes an ECU OS
 */
public interface OS {

    String getName();

    Architecture getArchitecture();

    Stream<TableStructure> findTables(Calibration calibration, ProgressListener progressListener);

    TableStructure findTable(Calibration calibration, long offset) throws IOException;

}
