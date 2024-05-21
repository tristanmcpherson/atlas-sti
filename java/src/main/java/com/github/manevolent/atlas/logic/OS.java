package com.github.manevolent.atlas.logic;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.OSType;
import com.github.manevolent.atlas.model.Variant;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;
import com.github.manevolent.atlas.ui.util.Jobs;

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
    OSType getType();

    /**
     * Gets the calibration that corresponds to this OS instance.
     * @return calibration.
     */
    Calibration getCalibration();


    /**
     * Gets the variant that corresponds to this OS calibration.
     * @return calibration variant.
     */
    default Variant getVariant() {
        return getCalibration().getVariant();
    }

    /**
     * Finds table structures in a calibration/ROM.
     *
     * @param listener          a progress listener to relay progress information to a UI.
     * @return a list of table structures.
     */
    default List<TableStructure> findTableStructures(ProgressListener listener)
            throws IOException {
        List<DataReference> dataReferences = getDataReferences(listener)
                .stream()
                .filter(ref -> getCalibration().getSection().intersects(ref.getInstruction().getAddress(), 1))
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
                    throw new IOException();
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

    TableFunction createFunction(long offset) throws IOException;

    /**
     * Attempts to find a table structure at a given offset. The offset should be the pointer that assembly
     * code references.
     * @param offset offset to look for a table structure at.
     * @return TableStructure instance if a table was found, null otherwise.
     * @throws IOException if there is an I/O problem reading or finding the table structure.
     */
    TableStructure inspectTableStructure(long offset) throws IOException;

    /**
     * Gets data references in a calibration/ROM by searching for instructions that point at data regions.
     * @param progressListener a progress listener to relay progress information to a UI.
     * @return a list of data references.
     */
    List<DataReference> getDataReferences(ProgressListener progressListener) throws IOException;

}
