package com.github.manevolent.atlas;

import com.github.manevolent.atlas.ghidra.AtlasGhidraApplicationLayout;
import com.github.manevolent.atlas.ghidra.AtlasLogger;
import com.github.manevolent.atlas.logic.*;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.DataFormat;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.storage.ProjectStorage;
import com.github.manevolent.atlas.model.storage.ProjectStorageType;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;
import ghidra.framework.Application;
import ghidra.framework.ApplicationConfiguration;
import ghidra.util.Msg;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.List;

import static com.github.manevolent.atlas.model.Axis.X;
import static com.github.manevolent.atlas.model.Axis.Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class SubaruDITableTest_LHBKC40M00G extends SubaruDITableTest {
    private static final String projectFile = "projects/Subaru/WRX/USDM_2022_MT";
    private static final String calibrationName = "LHBKC40M00G";

    public SubaruDITableTest_LHBKC40M00G() {
        super(projectFile, calibrationName);
    }

    @Test
    public void findTables() throws IOException {
        Calibration calibration = loadCalibration();
        OS os = calibration.getOS();
        List<TableStructure> structures = os.findTableStructures(ProgressListener.DUMMY);
        System.out.println(structures);
    }
}
