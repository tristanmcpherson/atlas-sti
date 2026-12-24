package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.model.storage.ProjectStorageType;
import com.github.manevolent.atlas.settings.Settings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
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
            int axis = Math.toIntExact(imported.findTableByName(StiRom.catalogTableName("maf")).getSeries(Axis.X)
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
            assertTrue(StiRom.isStockReferenceCalibration(stock));

            Calibration tune = StiRom.createEditableCopy(project, stock, id + " Stage 1");
            assertFalse(tune.isReadonly());
            assertFalse(StiRom.isStockReferenceCalibration(tune));
            assertTrue(tune.isConfidential());
            assertEquals(2, project.getCalibrations().size());

            Table injScalar = project.findTableByName(StiRom.catalogTableName("injectorFlowScaling"));
            Table revCut = project.findTableByName(StiRom.catalogTableName("revLimitCut"));
            Table maf = project.findTableByName(StiRom.catalogTableName("maf"));
            Table boost = project.findTableByName(StiRom.catalogTableName("boost"));
            Table mapMult = project.findTableByName(StiRom.catalogTableName("mapSensorMultiplier"));
            Table mapOff = project.findTableByName(StiRom.catalogTableName("mapSensorOffset"));
            Table fpMed = project.findTableByName(StiRom.catalogTableName("fuelPumpDutyMedium"));
            Table fpLow = project.findTableByName(StiRom.catalogTableName("fuelPumpDutyLow"));
            Table dtcP2257 = project.findTableByName(StiRom.catalogTableName("dtcP2257"));
            Table dtcP2432 = project.findTableByName(StiRom.catalogTableName("dtcP2432"));
            Table dtcP2004 = project.findTableByName(StiRom.catalogTableName("dtcP2004"));

            assertEquals(562.45377f, injScalar.getCell(tune), 0.05f, id);
            assertEquals(6700f, revCut.getCell(tune), 0.01f, id);
            assertEquals(514.2f, mapMult.getCell(tune), 0.05f, id);
            assertEquals(-293.0f, mapOff.getCell(tune), 0.05f, id);
            assertEquals(66.7f, fpMed.getCell(tune), 0.05f, id);
            assertEquals(33.3f, fpLow.getCell(tune), 0.05f, id);
            assertEquals(1.0f, dtcP2257.getCell(tune), 0.001f, id);
            assertEquals(1.0f, dtcP2432.getCell(tune), 0.001f, id);
            assertEquals(1.0f, dtcP2004.getCell(tune), 0.001f, id);

            // H3: Reject zero / negative / nonfinite inverse-scaled inputs BEFORE mutating ROM
            assertThrows(IOException.class, () -> injScalar.setCell(tune, 0.0f));
            assertThrows(IOException.class, () -> injScalar.setCell(tune, -10.0f));
            assertThrows(IOException.class, () -> injScalar.setCell(tune, Float.NaN));
            assertThrows(IOException.class, () -> injScalar.setCell(tune, Float.POSITIVE_INFINITY));
            assertEquals(562.45377f, injScalar.getCell(tune), 0.05f, id);

            // C1 regression: edit -> save -> edit AGAIN in same in-memory project -> save -> export!
            injScalar.setCell(tune, 1050.0f);
            revCut.setCell(tune, 7000.0f);
            maf.setCell(tune, 12.5f, 10);
            boost.setCell(tune, 18.0f, 5, 5);
            mapMult.setCell(tune, 775.0f);
            mapOff.setCell(tune, -387.5f);
            fpMed.setCell(tune, 100.0f);
            fpLow.setCell(tune, 100.0f);
            dtcP2257.setCell(tune, 0.0f);
            dtcP2004.setCell(tune, 0.0f);

            // M2: Scalar compareTo returns meaningful engineering difference (not ~1e-36) and Scale.range is finite
            assertEquals(1050.0f - 562.45377f, injScalar.compareTo(tune, injScalar, stock), 0.5f, id);
            assertTrue(Float.isFinite(injScalar.getData().getScale().range(1050.0f)));

            // Save #1 updates checksums and syncs backing source
            Path folder = Files.createDirectory(temp.resolve("edit-" + id));
            storage.save(project, folder.toFile());

            // Edit #2 WITHOUT reopening — C1 previously lost this edit!
            revCut.setCell(tune, 7100.0f);
            assertEquals(7100.0f, revCut.getCell(tune), 0.01f, id);
            int revOffset = Math.toIntExact(revCut.getData().getOffset(tune));
            float rawRevInSource = ByteBuffer.wrap(tune.getSource().readFully())
                    .order(ByteOrder.BIG_ENDIAN).getFloat(revOffset);
            assertEquals(7100.0f, rawRevInSource, 0.01f, "C1: backing source must reflect post-save edit!");

            // Manual checksum fix + another edit (C1 manual path)
            StiChecksum.UpdateResult manualFix = StiChecksum.update(tune.getSource().readFully());
            tune.updateSource(manualFix.image());
            revCut.setCell(tune, 7150.0f);
            assertEquals(7150.0f, ByteBuffer.wrap(tune.getSource().readFully())
                    .order(ByteOrder.BIG_ENDIAN).getFloat(revOffset), 0.01f);

            // Creating a second copy after save + edits preserves latest edits
            Calibration tune2 = StiRom.createEditableCopy(project, tune, id + " Stage 2");
            assertEquals(7150.0f, revCut.getCell(tune2), 0.01f, id);

            // H5: Locking a derived tuning copy (including AE5R200V referenceOnly!) must still save and reopen cleanly!
            tune.setReadonly(true);
            storage.save(project, folder.toFile());
            Project reopened = storage.load(folder.toFile());
            assertEquals(3, reopened.getCalibrations().size());
            Calibration reopenedStock = reopened.getCalibrations().get(0);
            Calibration reopenedTune = reopened.getCalibrations().get(1);
            assertTrue(reopenedStock.isReadonly());
            assertTrue(StiRom.isStockReferenceCalibration(reopenedStock));
            assertTrue(reopenedTune.isReadonly());
            assertFalse(StiRom.isStockReferenceCalibration(reopenedTune));
            assertArrayEquals(Files.readAllBytes(sample), reopenedStock.getSource().readFully());
            assertTrue(StiChecksum.verify(reopenedTune.getSource().readFully()).valid(), id);
            assertEquals(1050.0f, reopened.findTableByName(StiRom.catalogTableName("injectorFlowScaling")).getCell(reopenedTune), 0.1f);
            assertEquals(7150.0f, reopened.findTableByName(StiRom.catalogTableName("revLimitCut")).getCell(reopenedTune), 0.1f);
            assertEquals(775.0f, reopened.findTableByName(StiRom.catalogTableName("mapSensorMultiplier")).getCell(reopenedTune), 0.1f);
            assertEquals(-387.5f, reopened.findTableByName(StiRom.catalogTableName("mapSensorOffset")).getCell(reopenedTune), 0.1f);
            assertEquals(100.0f, reopened.findTableByName(StiRom.catalogTableName("fuelPumpDutyMedium")).getCell(reopenedTune), 0.1f);
            assertEquals(0.0f, reopened.findTableByName(StiRom.catalogTableName("dtcP2257")).getCell(reopenedTune), 0.001f);
            assertEquals(1.0f, reopened.findTableByName(StiRom.catalogTableName("dtcP2432")).getCell(reopenedTune), 0.001f);
            assertEquals(0.0f, reopened.findTableByName(StiRom.catalogTableName("dtcP2004")).getCell(reopenedTune), 0.001f);

            // H11: exportBin(cal, path) enforces CREATE_NEW by default; overwrite requires explicit allowOverwrite=true
            Path exported = temp.resolve(id + "_tuned.bin");
            StiRom.ExportSummary summary = StiRom.exportBin(reopenedTune, exported);
            byte[] exportedBytes = Files.readAllBytes(exported);
            assertEquals(0x100000, exportedBytes.length);
            assertEquals(id, summary.calibrationId());
            assertEquals(12, summary.activeBlocks());
            assertTrue(StiChecksum.verify(exportedBytes).valid(), id);
            assertEquals(7150.0f, ByteBuffer.wrap(exportedBytes).order(ByteOrder.BIG_ENDIAN).getFloat(revOffset), 0.01f);
            assertThrows(FileAlreadyExistsException.class, () -> StiRom.exportBin(reopenedTune, exported));
            StiRom.ExportSummary overwritten = StiRom.exportBin(reopenedTune, exported, true);
            assertEquals(summary.sha256(), overwritten.sha256());

            // All four verified 2013/2015 STI revisions reimport modified exports cleanly
            Project reimported = StiRom.load(exported);
            Calibration rc = reimported.getCalibrations().getFirst();
            assertEquals(1050.0f, reimported.findTableByName(StiRom.catalogTableName("injectorFlowScaling")).getCell(rc), 0.1f);
            assertEquals(7150.0f, reimported.findTableByName(StiRom.catalogTableName("revLimitCut")).getCell(rc), 0.1f);
            assertFalse(rc.isReadonly(), "Modified reimport must open editable without creating a copy");
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void verifiesCorrectedAxesRawFloatValidationIamPrecisionAndSaveRollback() throws IOException {
        Path sample = Path.of(System.getenv("STI_ROM_DIR"), "AE5R100V.hex");
        Project project = StiRom.load(sample);
        Calibration stock = project.getCalibrations().getFirst();

        // H6: Load compensation X-axis decodes mmHg -> relative PSI (-10.635 .. +3.867 psi, NOT 210..960 psi)
        for (String name : new String[]{StiRom.catalogTableName("loadCompCruise"), StiRom.catalogTableName("loadCompPower")}) {
            Table loadComp = project.findTableByName(name);
            Series x = loadComp.getSeries(Axis.X);
            assertEquals(Unit.PSI, x.getUnit());
            assertEquals(-10.635f, x.get(stock, 0), 0.02f, name);
            assertEquals(0.0f, x.get(stock, 8), 0.02f, name);
            assertEquals(3.867f, x.get(stock, 10), 0.02f, name);
        }

        // H7: Min primary base enrichment axes are X=Coolant °C (-40..110), Y=Engine Load (0.4..1.8 g/rev)
        Table minEnrich = project.findTableByName(StiRom.catalogTableName("minBaseEnrichCruise"));
        assertEquals(Unit.CELSIUS, minEnrich.getSeries(Axis.X).getUnit());
        assertEquals(-40.0f, minEnrich.getSeries(Axis.X).get(stock, 0), 0.01f);
        assertEquals(110.0f, minEnrich.getSeries(Axis.X).get(stock, 15), 0.01f);
        assertEquals(Unit.G_PER_REV, minEnrich.getSeries(Axis.Y).getUnit());
        assertEquals(0.4f, minEnrich.getSeries(Axis.Y).get(stock, 0), 0.01f);
        assertEquals(1.8f, minEnrich.getSeries(Axis.Y).get(stock, 8), 0.01f);

        // H8: IAM scalars format with 2 decimal places (NOT "0" / "1")
        Table iamDisable = project.findTableByName(StiRom.catalogTableName("boostDisableIam"));
        Table iamEnable = project.findTableByName(StiRom.catalogTableName("boostEnableIam"));
        Table iamSwitch = project.findTableByName(StiRom.catalogTableName("olFuelIamSwitch"));
        assertEquals("0.20", iamDisable.getData().formatPreferred(stock, 0));
        assertEquals("0.65", iamEnable.getData().formatPreferred(stock, 0));
        assertEquals("0.35", iamSwitch.getData().formatPreferred(stock, 0));

        // H3: Raw +Infinity injected into Injector Flow Scaling MUST be rejected by validateImage!
        byte[] infRom = Files.readAllBytes(sample);
        int injOff = Math.toIntExact(project.findTableByName(StiRom.catalogTableName("injectorFlowScaling")).getData().getOffset(stock));
        ByteBuffer.wrap(infRom).order(ByteOrder.BIG_ENDIAN).putFloat(injOff, Float.POSITIVE_INFINITY);
        assertThrows(IOException.class, () -> StiRom.validateImage(infRom, "AE5R100V", true));

        // H4: Failed validation during save must leave previously saved project intact on disk!
        var storage = ProjectStorageType.FOLDER.getStorageFactory().createStorage();
        Calibration tune = StiRom.createEditableCopy(project, stock, "SafeSaveTest");
        Path folder = Files.createDirectory(temp.resolve("safe-save"));
        storage.save(project, folder.toFile());

        // Inject raw NaN directly into tune's MAF curve in memory
        byte[] corrupted = tune.getSource().readFully().clone();
        int mafOff = Math.toIntExact(project.findTableByName(StiRom.catalogTableName("maf")).getData().getOffset(tune));
        ByteBuffer.wrap(corrupted).order(ByteOrder.BIG_ENDIAN).putFloat(mafOff, Float.NaN);
        tune.updateSource(corrupted);
        assertThrows(IOException.class, () -> storage.save(project, folder.toFile()));

        // Prior saved project MUST still reload cleanly!
        Project intact = storage.load(folder.toFile());
        assertEquals(2, intact.getCalibrations().size());

        // H9: Raw byte snapshot/restore is 100% bit-exact across tables where setAll(getAll) previously drifted
        Table boost = project.findTableByName(StiRom.catalogTableName("boost"));
        byte[] rawBefore = boost.getData().readRawBytes(stock);
        Calibration rawTest = StiRom.createEditableCopy(project, stock, "RawUndoTest");
        boost.setCell(rawTest, 16.0f, 5, 5);
        assertFalse(Arrays.equals(rawBefore, boost.getData().readRawBytes(rawTest)));
        boost.getData().writeRawBytes(rawTest, rawBefore);
        assertArrayEquals(rawBefore, boost.getData().readRawBytes(rawTest));

        // C2: Verify out-of-range raw saturation (e.g. passing seconds-converted latency) is rejected by Series.reverseValidated
        Table latency = project.findTableByName(StiRom.catalogTableName("injectorLatency"));
        assertThrows(IOException.class, () -> latency.setCell(rawTest, 3178.47f, 0, 0));
        float prev = latency.getCell(rawTest, 0, 0);
        float scaled = prev * 1.01f;
        latency.setCell(rawTest, scaled, 0, 0);
        assertEquals(scaled, latency.getCell(rawTest, 0, 0), 0.001f);
        // Ensure preferred unit setting (SECOND vs MILLISECOND) doesn't affect engineering setCell
        Unit prevTime = Settings.getPreferredUnit(UnitClass.TIME);
        try {
            Settings.setPreferredUnit(UnitClass.TIME, Unit.SECOND);
            latency.setCell(rawTest, prev * 1.02f, 0, 0);
            assertEquals(prev * 1.02f, latency.getCell(rawTest, 0, 0), 0.001f);
            // R6: Injector latency in preferred SECOND must NOT display as "0.00" across all cells!
            String formattedSec = latency.getData().formatPreferred(stock, 0);
            assertNotEquals("0.00", formattedSec, "R6: latency in seconds must show sufficient decimals");
            assertTrue(Double.parseDouble(formattedSec) > 0.0005, formattedSec);
        } finally {
            Settings.setPreferredUnit(UnitClass.TIME, prevTime);
        }

        // R6: No-op setAll(getAll()) round-trip must preserve 100% byte identity across ALL 131 tables!
        Calibration roundTrip = StiRom.createEditableCopy(project, stock, "RoundTripIdentity");
        byte[] stockBytes = stock.getSource().readFully();
        for (Table t : project.getTables()) {
            t.getData().setAll(roundTrip, t.getData().getAll(roundTrip));
        }
        assertArrayEquals(stockBytes, roundTrip.getSource().readFully(),
                "R6: identity setAll(getAll()) must not mutate a single byte across all 131 tables");

        // R2 + R5: Old-project axis migration & TRUE presence-aware YAML provenance distinction!
        Project legacyProj = StiRom.load(sample);
        Calibration legacyStock = legacyProj.getCalibrations().getFirst();
        // 1) Byte-identical derived copy explicitly marked readonly with stockReference=false MUST NOT become stock!
        Calibration unmodifiedLockedCopy = StiRom.createEditableCopy(legacyProj, legacyStock, "Locked Unmodified Copy");
        unmodifiedLockedCopy.setReadonly(true);
        // 2) Modified derived copy named "(reference only)" locked readonly MUST NOT become stock!
        Calibration derivedNamedRef = StiRom.createEditableCopy(legacyProj, legacyStock, "MyTune (reference only)");
        legacyProj.findTableByName(StiRom.catalogTableName("revLimitCut")).setCell(derivedNamedRef, 6900f);
        derivedNamedRef.setReadonly(true);
        // Simulate 647ea0d buggy axes AND flat legacy table names serialized into project YAML
        Table lc = legacyProj.findTableByName(StiRom.catalogTableName("loadCompCruise"));
        lc.setName("Engine load compensation (cruise)");
        lc.getSeries(Axis.X).setScale(Scale.builder().withName("OldPsi").withUnit(Unit.PSI).withFormat(DataFormat.FLOAT).build());
        Table me = legacyProj.findTableByName(StiRom.catalogTableName("minBaseEnrichCruise"));
        me.setName("Min primary base enrichment 1 (cruise)");
        me.getSeries(Axis.X).setScale(Scale.builder().withName("OldLoad").withUnit(Unit.G_PER_REV).withFormat(DataFormat.FLOAT).build());
        me.getSeries(Axis.Y).setScale(Scale.builder().withName("OldRpm").withUnit(Unit.RPM).withFormat(DataFormat.FLOAT).build());
        Path legacyDir = Files.createDirectory(temp.resolve("legacy-migration"));
        storage.save(legacyProj, legacyDir.toFile());

        // Strip ONLY the first calibration's stockReference line from confidential_project.yaml to simulate
        // a genuine pre-stockReference legacy YAML where the property was ABSENT (not false)!
        Path confYaml = legacyDir.resolve("confidential_project.yaml");
        String yamlText = Files.readString(confYaml, java.nio.charset.StandardCharsets.UTF_16);
        String patchedYaml = yamlText.replaceFirst("(?m)^\\s*stockReference:\\s*true\\r?\\n", "");
        assertNotEquals(yamlText, patchedYaml, "Expected stockReference: true line in confidential_project.yaml");
        Files.writeString(confYaml, patchedYaml, java.nio.charset.StandardCharsets.UTF_16);

        Project migrated = storage.load(legacyDir.toFile());
        Calibration migStock = migrated.getCalibrations().get(0);
        Calibration migUnmodifiedDerived = migrated.getCalibrations().get(1);
        Calibration migDerivedNamed = migrated.getCalibrations().get(2);
        assertTrue(StiRom.isStockReferenceCalibration(migStock),
                "R5: legacy stock with ABSENT stockReference property and matching SHA-256 must migrate to true");
        assertEquals(Boolean.FALSE, migUnmodifiedDerived.getStockReference(),
                "R5: byte-identical read-only derived copy with explicit stockReference: false MUST stay false!");
        assertFalse(StiRom.isStockReferenceCalibration(migUnmodifiedDerived));
        assertFalse(StiRom.isStockReferenceCalibration(migDerivedNamed),
                "R5: derived calibration named '(reference only)' must NOT become stock");
        assertEquals(-10.635f, migrated.findTableByName(StiRom.catalogTableName("loadCompCruise"))
                .getSeries(Axis.X).get(migStock, 0), 0.02f, "R2: migrated loadComp X-axis must decode relative PSI");
        assertEquals(Unit.CELSIUS, migrated.findTableByName(StiRom.catalogTableName("minBaseEnrichCruise"))
                .getSeries(Axis.X).getUnit(), "R2: migrated minBaseEnrich X-axis must be CELSIUS");
        assertEquals(Unit.G_PER_REV, migrated.findTableByName(StiRom.catalogTableName("minBaseEnrichCruise"))
                .getSeries(Axis.Y).getUnit(), "R2: migrated minBaseEnrich Y-axis must be G_PER_REV");

        // R5: Modified non-referenceOnly ROM import is NOT mislabeled stockReference=true and opens EDITABLE
        byte[] modBytes = Files.readAllBytes(sample);
        modBytes[0x003000] ^= 0x01;
        Path modPath = Files.write(temp.resolve("modified-r100v.bin"), modBytes);
        Project modImported = StiRom.load(modPath);
        assertFalse(StiRom.isStockReferenceCalibration(modImported.getCalibrations().getFirst()));
        assertFalse(modImported.getCalibrations().getFirst().isReadonly(),
                "Modified import must open editable without requiring a separate copy");
        assertTrue(modImported.getCalibrations().getFirst().getName().contains("modified import"));

        // Generic SINT regression check (40000 > Short.MAX_VALUE must be accepted by DataFormat.SINT)
        Series sintSeries = Series.builder()
                .withName("sint-test")
                .withScale(Scale.builder().withName("sint").withUnit(Unit.NONE).withFormat(DataFormat.SINT).build())
                .withAddress(MemoryAddress.builder().build())
                .withLength(1)
                .build();
        assertEquals(40000f, sintSeries.reverseValidated(40000f), 0.01f);
    }

    private void checkMaps(Project project, String id) throws IOException {
        assertNull(project.getConnectionType());
        Calibration cal = project.getCalibrations().getFirst();
        assertEquals(id, cal.getVariant().getName());
        assertNull(cal.getVariant().getOSType());
        assertTrue(cal.isReadonly());
        assertTrue(cal.isConfidential());
        assertEquals(160, project.getTables().size());
        int cells = 0;
        for (Table table : project.getTables()) {
            assertTrue(table.isVariantSupported(cal.getVariant()));
            for (float v : table.getData().getAll(cal)) {
                assertTrue(Float.isFinite(v), table.getName());
                cells++;
            }
        }
        assertEquals(9624, cells);
        Table maf = project.findTableByName(StiRom.catalogTableName("maf"));
        assertEquals(0.92454f, maf.getCell(cal, 0), 0.00001f);
        assertEquals(383.89050f, maf.getCell(cal, 53), 0.0001f);
        assertThrows(IOException.class, () -> maf.setCell(cal, 1f, 0));
        Table sport = project.findTableByName(StiRom.catalogTableName("sport"));
        assertEquals(100f, sport.getSeries(Axis.X).get(cal, 15));
        assertEquals(4400f, sport.getSeries(Axis.Y).get(cal, 9));
        assertEquals(430.28125f, sport.getCell(cal, 15, 9));
        Table fuel = project.findTableByName(StiRom.catalogTableName("fuel1"));
        assertEquals(14.7f / (1 + 47f / 128), fuel.getCell(cal, 18, 9), 0.0001f);
        Table boost = project.findTableByName(StiRom.catalogTableName("boost"));
        assertEquals(14.6959452f, boost.getData().getMax(cal), 0.0001f);
        Table latency = project.findTableByName(StiRom.catalogTableName("injectorLatency"));
        assertEquals(0.80625f, latency.getCell(cal, 3, 0), 0.001f);
        Table rev = project.findTableByName(StiRom.catalogTableName("revLimitCut"));
        assertEquals(6700f, rev.getCell(cal), 0.01f);
        Table inj = project.findTableByName(StiRom.catalogTableName("injectorFlowScaling"));
        assertEquals(562.45377f, inj.getCell(cal), 0.05f);
    }
}
