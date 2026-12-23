package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiRom;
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

class StiRomTest {
    @TempDir Path temp;

    @Test
    void rejectsWrongLengthUnknownRevisionAndInconsistentImages() throws IOException {
        Path file = temp.resolve("test.bin");
        assertThrows(IOException.class, () -> StiRom.load(Files.write(file, new byte[1024])));
        assertThrows(IOException.class, () -> StiRom.load(Files.write(file, new byte[0x100001])));
        byte[] image = new byte[0x100000];
        System.arraycopy("AE5L700L".getBytes(US_ASCII), 0, image, 0x2004, 8);
        assertThrows(IOException.class, () -> StiRom.load(Files.write(file, image)));
        image[0x200B] = 'V';
        assertTrue(assertThrows(IOException.class, () -> StiRom.load(Files.write(file, image)))
                .getMessage().contains("ECU ID"));
        System.arraycopy(HexFormat.of().parseHex("8A12787107"), 0, image, 0xDAD98, 5);
        assertTrue(assertThrows(IOException.class, () -> StiRom.load(Files.write(file, image)))
                .getMessage().contains("table layout"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void referenceRomsRoundTrip() throws IOException {
        for (String id : new String[]{"AE5L500V", "AE5L700V"}) {
            Path sample = Path.of(System.getenv("STI_ROM_DIR"), id + ".hex");
            Project imported = StiRom.load(sample);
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
                    StiRom.load(Files.write(temp.resolve("invalid.bin"), damaged))).getMessage().contains("axis"));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void editableTuningCopyChecksumsAndBinExportRoundTrip() throws IOException {
        var storage = ProjectStorageType.FOLDER.getStorageFactory().createStorage();
        for (String id : new String[]{"AE5L500V", "AE5L700V", "AE5R100V", "AE5R200V"}) {
            Path sample = Path.of(System.getenv("STI_ROM_DIR"), id + ".hex");
            Project project = StiRom.load(sample);
            Calibration stock = project.getCalibrations().getFirst();
            assertTrue(stock.isReadonly());

            Calibration tune = StiRom.createEditableCopy(project, stock, id + " Stage 1");
            assertFalse(tune.isReadonly());
            assertTrue(tune.isConfidential());
            assertEquals(2, project.getCalibrations().size());

            // Edit a 0-axis scalar (inverse-divide), a plain 0-axis scalar, a 1D curve cell, and a 2D map cell
            Table injScalar = project.findTableByName("Injector flow scaling (cc/min)");
            Table revCut = project.findTableByName("Rev limit fuel cut (on)");
            Table maf = project.findTableByName("MAF transfer curve");
            Table boost = project.findTableByName("Boost target relative to sea level");

            assertEquals(562.45377f, injScalar.getCell(tune), 0.05f, id);
            assertEquals(6700f, revCut.getCell(tune), 0.01f, id);

            injScalar.setCell(tune, 1050.0f);
            revCut.setCell(tune, 7000.0f);
            maf.setCell(tune, 12.5f, 10);
            boost.setCell(tune, 18.0f, 5, 5);

            assertEquals(1050.0f, injScalar.getCell(tune), 0.1f, id);
            assertEquals(7000.0f, revCut.getCell(tune), 0.1f, id);
            assertEquals(12.5f, maf.getCell(tune, 10), 0.001f, id);
            assertEquals(18.0f, boost.getCell(tune, 5, 5), 0.05f, id);
            // Stock must remain completely untouched
            assertEquals(562.45377f, injScalar.getCell(stock), 0.05f, id);
            assertEquals(6700f, revCut.getCell(stock), 0.01f, id);
            assertTrue(injScalar.compareTo(tune, injScalar, stock) > 0f);

            // Checksums are stale right after editing cells
            assertTrue(StiChecksum.verify(tune.getSource().readFully()).invalidBlocks() > 0, id);

            // Saving the project recalculates checksums on the editable calibration and preserves both on reopen
            Path folder = Files.createDirectory(temp.resolve("edit-" + id));
            storage.save(project, folder.toFile());
            Project reopened = storage.load(folder.toFile());
            assertEquals(2, reopened.getCalibrations().size());
            Calibration reopenedStock = reopened.getCalibrations().get(0);
            Calibration reopenedTune = reopened.getCalibrations().get(1);
            assertTrue(reopenedStock.isReadonly());
            assertFalse(reopenedTune.isReadonly());
            assertArrayEquals(Files.readAllBytes(sample), reopenedStock.getSource().readFully());
            assertTrue(StiChecksum.verify(reopenedTune.getSource().readFully()).valid(), id);
            assertEquals(1050.0f, reopened.findTableByName("Injector flow scaling (cc/min)").getCell(reopenedTune), 0.1f);
            assertEquals(7000.0f, reopened.findTableByName("Rev limit fuel cut (on)").getCell(reopenedTune), 0.1f);

            // Export flash-ready 1 MiB .bin with verified SH7058 checksums
            Path exported = temp.resolve(id + "_tuned.bin");
            StiRom.ExportSummary summary = StiRom.exportBin(reopenedTune, exported);
            byte[] exportedBytes = Files.readAllBytes(exported);
            assertEquals(0x100000, exportedBytes.length);
            assertEquals(id, summary.calibrationId());
            assertEquals(12, summary.activeBlocks());
            assertTrue(StiChecksum.verify(exportedBytes).valid(), id);
            assertFalse(java.util.Arrays.equals(Files.readAllBytes(sample), exportedBytes));

            // Non-referenceOnly exported ROMs can be re-imported cleanly as standalone ROMs
            if (!id.equals("AE5R200V")) {
                Project reimported = StiRom.load(exported);
                Calibration rc = reimported.getCalibrations().getFirst();
                assertEquals(1050.0f, reimported.findTableByName("Injector flow scaling (cc/min)").getCell(rc), 0.1f);
                assertEquals(7000.0f, reimported.findTableByName("Rev limit fuel cut (on)").getCell(rc), 0.1f);
            }
        }
    }

    private void checkMaps(Project project, String id) throws IOException {
        assertNull(project.getConnectionType());
        Calibration cal = project.getCalibrations().getFirst();
        assertEquals(id, cal.getVariant().getName());
        assertNull(cal.getVariant().getOSType());
        assertTrue(cal.isReadonly());
        assertTrue(cal.isConfidential());
        assertEquals(86, project.getTables().size());
        int cells = 0;
        for (Table table : project.getTables()) {
            assertTrue(table.isVariantSupported(cal.getVariant()));
            for (float v : table.getData().getAll(cal)) {
                assertTrue(Float.isFinite(v), table.getName());
                cells++;
            }
        }
        assertEquals(9521, cells);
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
        Table latency = project.findTableByName("Injector latency");
        assertEquals(0.80625f, latency.getCell(cal, 3, 0), 0.001f);
        Table rev = project.findTableByName("Rev limit fuel cut (on)");
        assertEquals(6700f, rev.getCell(cal), 0.01f);
        Table inj = project.findTableByName("Injector flow scaling (cc/min)");
        assertEquals(562.45377f, inj.getCell(cal), 0.05f);
    }
}
