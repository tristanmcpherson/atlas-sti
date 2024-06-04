package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.TableExecution;
import com.github.manevolent.atlas.logic.TableStructure;
import com.github.manevolent.atlas.model.DataFormat;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.github.manevolent.atlas.model.Axis.X;
import static com.github.manevolent.atlas.model.Axis.Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class SubaruDITableMatchTest_LHBKC40M00G extends SubaruDITableMatchTest {
    private static final String projectFile = "projects/Subaru/WRX/USDM_2022_MT";
    private static final String calibrationName_a = "LHBHB10B00G";
    private static final String calibrationName_b = "LHBKC40M00G";

    public SubaruDITableMatchTest_LHBKC40M00G() {
        super(projectFile, calibrationName_a, calibrationName_b);
    }

    @Test
    public void test_ign_primary_a() throws IOException {
        TableExecution matchedExecution = matchTable(0x001c95f6);
        assertEquals(0x00140ed4, matchedExecution.getDataOffset());
    }
}
