package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.model.storage.ProjectStorageType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class StiCoverageTest {
    @TempDir Path temp;

    private static Path sample(String id) {
        String fileId = id.equals("AE5Z800A00G") ? "AE5Z800A" : id;
        return Path.of(System.getenv("STI_ROM_DIR"), fileId + ".hex");
    }

    @Test
    void distinguishesIdentificationFromLayoutSupport() {
        assertTrue(StiRom.describe("AE5R100V").contains("2015"));
        assertTrue(StiRom.describe("AE5R200V").contains("offline definition"));
        assertTrue(StiRom.describe("AE5T300V").contains("reference file only"));
        for (String id : List.of("AE5R101V","AE5R300V","AE5Z520V00G","AE5Z900A00G")) {
            assertTrue(StiRom.describe(id).contains("ID only"));
            byte[] fake = new byte[0x100000];
            System.arraycopy(id.getBytes(US_ASCII), 0, fake, 0x2004, id.length());
            assertTrue(assertThrows(IOException.class,
                    () -> StiRom.read(new ByteArrayInputStream(fake))).getMessage().contains("identification only"));
        }
        assertTrue(StiRom.describe("AE5Z120W").contains("Type RA"));
        assertFalse(StiRom.describe("AE5Z120V").contains("Type RA"));
        assertEquals("Unknown ID", StiRom.describe("AE5Z800A"));
        assertEquals("Unknown ID", StiRom.describe("AE5Z800A00H"));
        assertTrue(StiRom.describe("AE5Z800A00G").contains("2021"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void allModelYearsAndTypeRaSurviveRoundTrip() throws IOException {
        int count = 0, cells = 0;
        var store = ProjectStorageType.FOLDER.getStorageFactory().createStorage();
        for (String id : List.of("AE5L500V","AE5L700V","AE5Q100V","AE5Q200V","AE5R100V","AE5R200V",
                "AE5T110V","AE5T200V","AE5T300V","AE5W200V","AE5Z120V","AE5Z120W","AE5Z330V",
                "AE5Z510V00G","AE5Z800A00G")) {
            Path file = sample(id);
            Project project = StiRom.load(file);
            Path folder = temp.resolve(id);
            store.save(project, folder.toFile());
            Project reopened = store.load(folder.toFile());
            Calibration cal = reopened.getCalibrations().getFirst();
            assertEquals(id, cal.getVariant().getName());
            assertTrue(cal.isReadonly());
            assertTrue(cal.isConfidential());
            assertNull(reopened.getConnectionType());
            assertArrayEquals(Files.readAllBytes(file), cal.getSource().readFully());
            StiChecksum.Report checksumReport = StiChecksum.verify(cal.getSource().readFully());
            assertTrue(checksumReport.valid(), id);
            assertEquals(12, checksumReport.activeBlocks(), id);
            Table maf = reopened.findTableByName(StiRom.catalogTableName("maf"));
            boolean large = List.of("AE5Z120W","AE5Z330V","AE5Z510V00G","AE5Z800A00G").contains(id);
            assertEquals(large ? 1.559892 : 0.92454, maf.getCell(cal, 0), .00001, id);
            Table boost = reopened.findTableByName(StiRom.catalogTableName("boost"));
            assertEquals(large ? 15 : 14, boost.getSeries(Axis.Y).getLength(), id);
            assertEquals(((large ? 1595 : 1520) - 760) * .01933677, boost.getData().getMax(cal), .0001, id);
            for (Table table : reopened.getTables()) {
                count++;
                assertTrue(table.isVariantSupported(cal.getVariant()));
                for (float cell : table.getData().getAll(cal)) {
                    assertTrue(Float.isFinite(cell));
                    cells++;
                }
            }
            if (StiRom.describe(id).contains("reference file only")) {
                byte[] altered = Files.readAllBytes(file);
                altered[0x80] ^= 1;
                assertTrue(assertThrows(IOException.class, () -> StiRom.read(new ByteArrayInputStream(altered)))
                        .getMessage().contains("reference image"));
            }
        }
        assertEquals(452 + 4 * 129, count);
        assertEquals(5 * 7635 + 4 * 9624 + 5551 + 5583 + 6807 + 7157 + 2 * 7701, cells);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void rejectsSubstitutedProjectImageEvenWhenBothRevisionsAreValid() throws IOException {
        var store = ProjectStorageType.FOLDER.getStorageFactory().createStorage();
        store.save(StiRom.load(sample("AE5R100V")), temp.toFile());
        try (var files = Files.list(temp)) {
            Path bin = files.filter(f -> f.toString().endsWith(".bin")).findFirst().orElseThrow();
            Files.write(bin, Files.readAllBytes(sample("AE5R200V")));
        }
        assertTrue(assertThrows(IOException.class, () -> store.load(temp.toFile()))
                .getMessage().contains("does not match"));
    }
}
