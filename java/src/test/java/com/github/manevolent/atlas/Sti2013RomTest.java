package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.Sti2013Rom;
import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.model.storage.ProjectStorageType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class Sti2013RomTest {
    @TempDir Path temp;

    @Test
    void rejectsWrongLengthUnknownRevisionAndInconsistentImages() throws IOException {
        Path file = temp.resolve("test.bin");
        assertThrows(IOException.class, () -> Sti2013Rom.load(Files.write(file, new byte[1024])));
        assertThrows(IOException.class, () -> Sti2013Rom.load(Files.write(file, new byte[0x100001])));
        byte[] image = new byte[0x100000];
        System.arraycopy("AE5L700L".getBytes(US_ASCII), 0, image, 0x2004, 8);
        assertThrows(IOException.class, () -> Sti2013Rom.load(Files.write(file, image)));
        image[0x200B] = 'V';
        assertTrue(assertThrows(IOException.class, () -> Sti2013Rom.load(Files.write(file, image)))
                .getMessage().contains("ECU ID"));
        System.arraycopy(HexFormat.of().parseHex("8A12787107"), 0, image, 0xDAD98, 5);
        assertTrue(assertThrows(IOException.class, () -> Sti2013Rom.load(Files.write(file, image)))
                .getMessage().contains("table layout"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void referenceRomsRoundTrip() throws IOException {
        for (String id : new String[]{"AE5L500V", "AE5L700V"}) {
            Path sample = Path.of(System.getenv("STI_ROM_DIR"), id + ".hex");
            Project imported = Sti2013Rom.load(sample);
            checkMaps(imported, id);

            var storage = ProjectStorageType.FOLDER.getStorageFactory().createStorage();
            Path folder = Files.createDirectory(temp.resolve(id));
            Path original = Files.copy(sample, folder.resolve("original.bin"));
            storage.save(imported, folder.toFile());
            assertEquals(-1, Files.mismatch(sample, original));
            Project reopened = storage.load(folder.toFile());
            checkMaps(reopened, id);
            assertArrayEquals(Files.readAllBytes(sample), reopened.getCalibrations().getFirst().getSource().readFully());
            byte[] damaged = Files.readAllBytes(sample);
            int axis = Math.toIntExact(imported.findTableByName("MAF transfer curve").getSeries(Axis.X)
                    .getOffset(imported.getCalibrations().getFirst()));
            System.arraycopy(damaged, axis, damaged, axis + 4, 4);
            assertTrue(assertThrows(IOException.class, () ->
                    Sti2013Rom.load(Files.write(temp.resolve("invalid.bin"), damaged))).getMessage().contains("axis"));
        }
    }

    private void checkMaps(Project project, String id) throws IOException {
        assertNull(project.getConnectionType());
        Calibration cal = project.getCalibrations().getFirst();
        assertEquals(id, cal.getVariant().getName());
        assertNull(cal.getVariant().getOSType());
        assertTrue(cal.isReadonly());
        assertTrue(cal.isConfidential());
        assertEquals(31, project.getTables().size());
        int cells = 0;
        for (Table table : project.getTables()) {
            assertTrue(table.isVariantSupported(cal.getVariant()));
            for (float v : table.getData().getAll(cal)) {
                assertTrue(Float.isFinite(v), table.getName());
                cells++;
            }
        }
        assertEquals(7635, cells);
        Table maf = project.findTableByName("MAF transfer curve");
        assertEquals(0.92454f, maf.getCell(cal, 0), 0.00001f);
        assertEquals(383.89050f, maf.getCell(cal, 53), 0.0001f);
        assertThrows(IOException.class, () -> maf.setCell(cal, 1f, 0));
        Table sport = project.findTableByName("SI-Drive Sport torque request (ECU units)");
        assertEquals(100f, sport.getSeries(Axis.X).get(cal, 15));
        assertEquals(4400f, sport.getSeries(Axis.Y).get(cal, 9));
        assertEquals(430.28125f, sport.getCell(cal, 15, 9));
        Table fuel = project.findTableByName("Primary open-loop fuel 1 (estimated AFR)");
        assertEquals(14.7f / (1 + 47f / 128), fuel.getCell(cal, 18, 9), 0.0001f);
        Table boost = project.findTableByName("Boost target relative to sea level");
        assertEquals(14.6959452f, boost.getData().getMax(cal), 0.0001f);
    }
}
