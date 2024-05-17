package com.github.manevolent.atlas.logic;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.MemorySection;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;
import com.github.manevolent.atlas.ui.util.Jobs;
import ghidra.program.model.lang.Language;
import ghidra.program.model.listing.Program;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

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
     * Gets the Ghidra Language instance of this OS.
     * @return platform/SoC architecture (language).
     */
    Language getLanguage();

    /**
     * Gets a Ghidra program from an input Calibration instance.
     * @param calibration calibration to create a program for.
     * @return Program instance.
     */
    Program getProgram(Calibration calibration) throws IOException;

    /**
     * Finds a table structure in a calibration/ROM.
     *
     * @param calibration      calibration to search for tables in.
     * @param offset           exact offset to look for a table at
     * @param listener         a progress listener to relay progress information to a UI.
     * @return a list of table structures.
     */
    default TableStructure findTableStructure(Calibration calibration,
                                                    long offset,
                                                    ProgressListener listener) throws IOException {
        return findTableStructures(calibration, listener).stream().filter(x -> {
            try {
                return x.getRoot().getAddress() == offset || x.getData().getAddress() == offset;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }).findFirst().orElse(null);
    }

    /**
     * Finds table structures in a calibration/ROM.
     *
     * @param calibration      calibration to search for tables in.
     * @param listener          a progress listener to relay progress information to a UI.
     * @return a list of table structures.
     */
    default List<TableStructure> findTableStructures(Calibration calibration, ProgressListener listener)
            throws IOException {
        List<DataReference> dataReferences = getDataReferences(calibration, listener)
                .stream()
                .filter(ref -> calibration.getSection().intersects(ref.getCode().getAddress(), 1))
                .toList();

        AtomicInteger completed = new AtomicInteger();

        try {
            return Jobs.parallelize(dataReferences.stream().parallel()
                    .flatMap(ref -> {
                if (Thread.interrupted()) {
                    throw new RuntimeException(new InterruptedException());
                }

                int num = completed.incrementAndGet();
                listener.updateProgress("Searching for tables...", (float)num /(float) dataReferences.size());

                TableStructure structure;

                try {
                    structure = inspectReference(calibration, ref);
                } catch (IllegalArgumentException ex) {
                    structure = null;
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }

                if (structure != null) {
                    return Stream.of(structure);
                } else {
                    return Stream.empty();
                }
            }));
        } catch (ExecutionException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Attempts to find a table structure at a given offset. The offset should be the pointer that assembly
     * code references.
     * @param calibration calibration to read.
     * @param offset offset to look for a table structure at.
     * @return TableStructure instance if a table was found, null otherwise.
     * @throws IOException if there is an I/O problem reading or finding the table structure.
     */
    TableStructure guessTableStructure(Calibration calibration, long offset) throws IOException;

    /**
     * Gets data references in a calibration/ROM by searching for instructions that point at data regions.
     * @param calibration      calibration to search for data references in.
     * @param progressListener a progress listener to relay progress information to a UI.
     * @return a list of data references.
     */
    List<DataReference> getDataReferences(Calibration calibration, ProgressListener progressListener) throws IOException;

    /**
     * Inspects code at a given location for the table dimensions, etc.
     * @param calibration calibration to read.
     * @param reference code data reference to look for a table at.
     * @return TableStructure instance if a table was found, null otherwise.
     * @throws IOException if there is an I/O problem reading or finding the table structure.
     */
    default TableStructure inspectReference(Calibration calibration, DataReference reference) throws IOException {
        return guessTableStructure(calibration, reference.getData().getAddress());
    }

}
