package com.github.manevolent.atlas;

import com.github.manevolent.atlas.ghidra.AtlasGhidraApplicationLayout;
import com.github.manevolent.atlas.ghidra.AtlasLogger;
import com.github.manevolent.atlas.logic.*;
import com.github.manevolent.atlas.model.Axis;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.DataFormat;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.storage.ProjectStorage;
import com.github.manevolent.atlas.model.storage.ProjectStorageType;
import ghidra.framework.Application;
import ghidra.framework.ApplicationConfiguration;
import ghidra.util.ErrorLogger;
import ghidra.util.Msg;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.stream.Collectors;

import static com.github.manevolent.atlas.model.Axis.X;
import static com.github.manevolent.atlas.model.Axis.Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class SubaruDITableTest_LHBHB10B00G {
    private static final String projectFile = "projects/Subaru/WRX/USDM_2022_MT";
    private static final String calibrationName = "LHBHB10B00G";

    @BeforeAll
    public static void initializeGhidra() throws IOException {
        Application.initializeApplication(new AtlasGhidraApplicationLayout(), new ApplicationConfiguration());
        Msg.setErrorLogger(new AtlasLogger());
    }

    private static Project loadProject() throws IOException {
        ProjectStorage storage = ProjectStorageType.FOLDER.getStorageFactory().createStorage();
        return storage.load(new File(projectFile));
    }

    private static OS loadOS() throws IOException {
        Calibration calibration = loadProject().getCalibrations().stream()
                .filter(c -> c.getName().equals(calibrationName))
                .findFirst().orElseThrow(() -> new AssertionError(calibrationName));

        return calibration.getOS();
    }

    private TableStructure loadTableStructure(long offset) throws IOException {
        OS os = loadOS();

        TableExecution execution = os.inspectCode(offset);

        System.out.println("*** Got execution ***");
        System.out.println("Code: " + Long.toHexString(execution.getFunction().getOffset()));
        System.out.println("Data: " + Long.toHexString(execution.getDataOffset()));

        TableFunction function = execution.getFunction();

        System.out.println("*** Got function ***");

        TablePlan layout = function.inspect();

        System.out.println("*** Got layout ***");
        System.out.println("Dimensions: " + layout.getDimensions());

        TableStructure structure = layout.getStructure(execution);
        System.out.println("*** Got structure ***");
        System.out.println("Root: " + Long.toHexString(structure.getRootOffset()));
        System.out.println("Data: " + Long.toHexString(structure.getDataOffset()));
        System.out.println("Axes: " + structure.getAxes().stream().map(Axis::name).collect(Collectors.joining(",")));
        System.out.println("Data format: " + structure.getDataFormat());

        for (Axis axis : structure.getAxes()) {
            System.out.println(axis.name() + ": " + Long.toHexString(structure.getSeriesOffset(axis)) + " len="
                    + structure.getSeriesLength(axis) + " format="
                    + structure.getDataFormat(axis));
        }

        return structure;
    }

    @Test
    public void test_wastegate_table_a() throws IOException {
        TableStructure structure = loadTableStructure(0x002dc6bc);

        assertEquals(structure.getSeriesLength(X), 16);
        assertEquals(structure.getSeriesLength(Y), 18);

        assertEquals(structure.getDataFormat(X), DataFormat.UBYTE);
        assertEquals(structure.getDataFormat(Y), DataFormat.USHORT);
    }

    @Test
    public void test_wastegate_table_b() throws IOException {
        TableStructure structure = loadTableStructure(0x002dc69c);

        assertEquals(structure.getSeriesLength(X), 30);
        assertEquals(structure.getSeriesLength(Y), 18);

        assertEquals(structure.getDataFormat(X), DataFormat.USHORT);
        assertEquals(structure.getDataFormat(Y), DataFormat.USHORT);
    }

    @Test
    public void test_wastegate_table_c() throws IOException {
        TableStructure structure = loadTableStructure(0x002dc6dc);

        assertEquals(structure.getSeriesLength(X), 16);
        assertEquals(structure.getSeriesLength(Y), 18);

        assertEquals(structure.getDataFormat(X), DataFormat.USHORT);
        assertEquals(structure.getDataFormat(Y), DataFormat.USHORT);
    }

    @Test
    public void test_fuel_table_a() throws IOException {
        TableStructure structure = loadTableStructure(0x001a434c);

        assertEquals(structure.getSeriesLength(X), 30);
        assertEquals(structure.getSeriesLength(Y), 24);

        assertEquals(structure.getDataFormat(X), DataFormat.UBYTE);
        assertEquals(structure.getDataFormat(Y), DataFormat.USHORT);
    }

    @Test
    public void test_fuel_table_b() throws IOException {
        TableStructure structure = loadTableStructure(0x001a444e);
        assertEquals(structure.getSeriesLength(X), 16);
        assertEquals(structure.getDataFormat(X), DataFormat.UBYTE);
    }

    @Test
    public void test_dam_table_a() throws IOException {
        TableStructure structure = loadTableStructure(0x001ce7d4);

        assertEquals(structure.getSeriesLength(X), 30);
        assertEquals(structure.getSeriesLength(Y), 21);

        assertEquals(structure.getDataFormat(X), DataFormat.USHORT);
        assertEquals(structure.getDataFormat(Y), DataFormat.USHORT);
    }

    @Test
    public void test_ign_comp_shift_a() throws IOException {
        TableStructure structure = loadTableStructure(0x001c5c60);

        assertEquals(structure.getSeriesLength(X), 20);
        assertEquals(structure.getSeriesLength(Y), 6);

        assertEquals(structure.getDataFormat(X), DataFormat.USHORT);
        assertEquals(structure.getDataFormat(Y), DataFormat.UBYTE);
    }

    /**
     * Added this table because its data series was getting confused with one of its axis series
     */
    @Test
    public void test_problematic_a() throws IOException {
        TableStructure structure = loadTableStructure(0x0010857c);

        assertEquals(structure.getDataOffset(), 0x00011820L);

        assertEquals(structure.getSeriesLength(X), 20);
        assertEquals(structure.getSeriesLength(Y), 21);

        assertEquals(structure.getDataFormat(X), DataFormat.USHORT);
        assertEquals(structure.getDataFormat(Y), DataFormat.USHORT);
    }

    /**
     * Added this table because its data series format was getting misidentified as uint
     */
    @Test
    public void test_problematic_b() throws IOException {
        TableStructure structure = loadTableStructure(0x00192afe);

        assertEquals(structure.getDataFormat(), DataFormat.USHORT);

        assertEquals(structure.getSeriesLength(X), 26);
        assertEquals(structure.getSeriesLength(Y), 22);

        assertEquals(structure.getDataFormat(X), DataFormat.UBYTE);
        assertEquals(structure.getDataFormat(Y), DataFormat.USHORT);
    }

    /**
     * Added this table because its data series was getting confused with one of its axis series
     */
    @Test
    public void test_problematic_c() throws IOException {
        TableStructure structure = loadTableStructure(0x002dc418);
    }
}
