package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.Architecture;
import com.github.manevolent.atlas.logic.OS;
import com.github.manevolent.atlas.logic.Pointer;
import com.github.manevolent.atlas.logic.TableStructure;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;

import java.io.IOException;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public class SubaruDIOS implements OS {
    private final Architecture architecture;

    public SubaruDIOS(Architecture architecture) {
        this.architecture = architecture;
    }

    @Override
    public String getName() {
        return "Subaru DI - " + getArchitecture().toString();
    }

    @Override
    public Architecture getArchitecture() {
        return architecture;
    }

    @Override
    public Stream<TableStructure> findTables(Calibration calibration, ProgressListener listener) {
        int length = calibration.getLength();
        return IntStream.range(0, length - 4).boxed().flatMap(offs -> {
            if (Thread.interrupted()) {
                throw new RuntimeException(new InterruptedException());
            }

            try {
                return Stream.of(findTable(calibration, calibration.getBaseAddress() + offs));
            } catch (IOException e) {
                throw new RuntimeException(e);
            } catch (IllegalArgumentException e) {
                // Ignore
            } finally {
                listener.updateProgress("Searching...", (float)offs / (float)length);
            }

            return Stream.empty();
        });
    }

    @Override
    public TableStructure findTable(Calibration calibration, long offset) throws IOException {
        SubaruDITableStructureA a = new SubaruDITableStructureA(calibration, new Pointer(offset, 4));

        // Try to read the header
        a.readHeader();

        return a;
    }
}
