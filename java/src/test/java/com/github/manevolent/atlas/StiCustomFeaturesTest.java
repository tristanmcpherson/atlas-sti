package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiCustomPresets;
import com.github.manevolent.atlas.logic.subaru.StiDtcCatalog;
import com.github.manevolent.atlas.logic.subaru.StiPatchCatalog;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.logic.subaru.StiSdFlexPatch;
import com.github.manevolent.atlas.model.Axis;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.model.storage.ProjectStorageType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StiCustomFeaturesTest {
    @TempDir Path temp;

    private static Path romPath(String id) {
        return Path.of(System.getenv("STI_ROM_DIR"), id + ".hex");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void installEditSaveAndRevertSdf3PatchExposesNativeAtlasTables() throws IOException {
        Project project = StiRom.load(romPath("AE5R100V"));
        Calibration stock = project.getCalibrations().getFirst();
        assertEquals(160, project.getTables().size());
        assertEquals(StiSdFlexPatch.PatchStatus.NOT_INSTALLED,
                StiSdFlexPatch.inspectStatus(stock.getSource().readFully(), "AE5R100V").status());

        // Create editable tuning copy and install SDF3 patch
        Calibration tune = StiRom.createEditableCopy(project, stock, "AE5R100V SD Flex");
        StiSdFlexPatch.PatchedRom patched = StiSdFlexPatch.apply(
                tune.getSource().readFully(), "AE5R100V", StiSdFlexPatch.Config.defaults());
        assertTrue(patched.checksumsValid());
        tune.updateSource(patched.image());

        int customCount = StiRom.syncCustomPatchTables(project, tune);
        assertEquals(12, customCount);
        assertEquals(172, project.getTables().size());
        assertEquals(StiSdFlexPatch.PatchStatus.INSTALLED,
                StiSdFlexPatch.inspectStatus(tune.getSource().readFully(), "AE5R100V").status());

        // Verify unplugged-MAF voltage failsafe was disabled by apply()
        Table mafLow = project.findTableByName(StiRom.catalogTableName("mafSensorFaultLow"));
        Table mafHigh = project.findTableByName(StiRom.catalogTableName("mafSensorFaultHigh"));
        assertNotNull(mafLow);
        assertNotNull(mafHigh);
        assertEquals(0.0f, mafLow.getCell(tune, 0), 0.001f);
        assertEquals(5.0f, mafHigh.getCell(tune, 0), 0.01f);

        // Verify native Atlas editing on Custom Features - SDF3 16x16 VE and E10 boost cap!
        Table ve = project.findTableByName(StiRom.CUSTOM_SDF3_PREFIX + "Speed Density VE (16x16)");
        assertNotNull(ve);
        assertEquals("Speed Density VE (16x16)", ve.getTreeLeafName());
        assertEquals(16, ve.getSeries(Axis.X).getLength());
        assertEquals(16, ve.getSeries(Axis.Y).getLength());
        float origVe = ve.getCell(tune, 10, 8);
        assertTrue(origVe > 50f && origVe < 140f, "Expected realistic VE cell, got " + origVe);
        ve.setCell(tune, origVe + 1.5f, 10, 8);
        assertEquals(origVe + 1.5f, ve.getCell(tune, 10, 8), 0.01f);

        // Verify updateConfig() changes feature bitmask WITHOUT overwriting user-tuned VE table!
        StiSdFlexPatch.Config cfg = StiSdFlexPatch.readConfig(tune.getSource().readFully(), "AE5R100V");
        assertEquals(14, cfg.featureBitmask());
        StiSdFlexPatch.Config doubleFlex = cfg.withFeatureFlags(true, true, true, true);
        assertEquals(15, doubleFlex.featureBitmask());
        StiChecksum.UpdateResult cfgRes = StiSdFlexPatch.updateConfig(tune.getSource().readFully(), "AE5R100V", doubleFlex);
        assertTrue(cfgRes.report().valid());
        tune.updateSource(cfgRes.image());
        assertEquals(origVe + 1.5f, ve.getCell(tune, 10, 8), 0.01f, "updateConfig must preserve tuned VE cells");
        StiPatchCatalog.PatchInspection ins = StiPatchCatalog.inspectSdf3(tune.getSource().readFully(), "AE5R100V");
        assertEquals(5, ins.hooks().size());
        assertTrue(ins.hasDoubleFlexWarning());
        tune.updateSource(StiSdFlexPatch.updateConfig(tune.getSource().readFully(), "AE5R100V", cfg).image());
        assertFalse(StiPatchCatalog.inspectSdf3(tune.getSource().readFully(), "AE5R100V").hasDoubleFlexWarning());

        Table e10Cap = project.findTableByName(StiRom.CUSTOM_SDF3_PREFIX + "E10 Pump-Gas Boost Cap");
        assertNotNull(e10Cap);
        e10Cap.setCell(tune, 18.0f, 0);
        assertEquals(18.0f, e10Cap.getCell(tune, 0), 0.05f);

        // Save to FOLDER project storage and reopen — all 172 tables (including 12 custom SDF3) must survive!
        var folderStore = ProjectStorageType.FOLDER.getStorageFactory().createStorage();
        Path projectDir = temp.resolve("ae5r100v-sdf3");
        folderStore.save(project, projectDir.toFile());
        Project reopened = folderStore.load(projectDir.toFile());
        assertEquals(172, reopened.getTables().size());
        Calibration reopenedTune = reopened.getCalibrations().stream()
                .filter(c -> "AE5R100V SD Flex".equals(c.getName())).findFirst().orElseThrow();
        Table reopenedVe = reopened.findTableByName(StiRom.CUSTOM_SDF3_PREFIX + "Speed Density VE (16x16)");
        assertEquals(origVe + 1.5f, reopenedVe.getCell(reopenedTune, 10, 8), 0.01f);

        // H-10: Legacy SDF3 ROM using colliding 0xFFFFB000 RAM base MUST report CONFLICT and isPatched=false,
        // while still allowing clean revert() or re-apply() to relocate to 0xFFFF1F00!
        byte[] legacyB000 = tune.getSource().readFully();
        StiSdFlexPatch.RevisionProfile rev100 = StiSdFlexPatch.profile("AE5R100V");
        ByteBuffer.wrap(legacyB000).order(ByteOrder.BIG_ENDIAN)
                .putInt(rev100.patchBase() + StiSdFlexPatch.OFF_CONFIG + 0x14, 0xFFFFB000);
        assertFalse(StiSdFlexPatch.isPatched(legacyB000, "AE5R100V"));
        assertEquals(StiSdFlexPatch.PatchStatus.CONFLICT,
                StiSdFlexPatch.inspectStatus(legacyB000, "AE5R100V").status());
        StiSdFlexPatch.PatchedRom relocated = StiSdFlexPatch.apply(
                legacyB000, "AE5R100V", StiSdFlexPatch.Config.defaults());
        assertTrue(StiSdFlexPatch.isPatched(relocated.image(), "AE5R100V"));
        assertEquals(StiSdFlexPatch.PatchStatus.INSTALLED,
                StiSdFlexPatch.inspectStatus(relocated.image(), "AE5R100V").status());

        // Revert SDF3 back to stock hooks + blank 0xFF + remove custom tables cleanly!
        StiChecksum.UpdateResult reverted = StiSdFlexPatch.revert(tune.getSource().readFully(), "AE5R100V");
        assertTrue(reverted.report().valid());
        tune.updateSource(reverted.image());
        assertEquals(StiSdFlexPatch.PatchStatus.NOT_INSTALLED,
                StiSdFlexPatch.inspectStatus(tune.getSource().readFully(), "AE5R100V").status());
        assertEquals(0, StiRom.syncCustomPatchTables(project, tune));
        assertEquals(160, project.getTables().size());
        assertFalse(project.getTables().stream().anyMatch(t ->
                (StiRom.CUSTOM_SDF3_PREFIX + "Speed Density VE (16x16)").equals(t.getName())));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void conversionPresetsPreviewApplyAndPreserveBaroFailsafe() throws IOException {
        Project project = StiRom.load(romPath("AE5R100V"));
        Calibration stock = project.getCalibrations().getFirst();

        // Read-only stock reference must be rejected
        assertThrows(IOException.class,
                () -> StiCustomPresets.apply(project, stock, StiCustomPresets.Preset.MAF_LESS_SPEED_DENSITY));

        Calibration tune = StiRom.createEditableCopy(project, stock, "AE5R100V Presets");
        for (StiCustomPresets.Preset preset : StiCustomPresets.Preset.values()) {
            List<StiCustomPresets.PreviewEntry> preview =
                    StiCustomPresets.preview(tune.getSource().readFully(), "AE5R100V", preset);
            assertFalse(preview.isEmpty(), preset.name());
            StiCustomPresets.ApplyResult res = StiCustomPresets.apply(project, tune, preset);
            assertTrue(res.checksumsValid(), preset.name());
        }

        byte[] img = tune.getSource().readFully();
        ByteBuffer buf = ByteBuffer.wrap(img).order(ByteOrder.BIG_ENDIAN);

        // 1. MAF-less Speed Density
        assertEquals(StiSdFlexPatch.PatchStatus.INSTALLED, StiSdFlexPatch.inspectStatus(img, "AE5R100V").status());
        assertEquals(0, buf.getShort(0x0DF89E) & 0xFFFF);
        assertEquals(65535, buf.getShort(0x0DF89C) & 0xFFFF);
        assertEquals(0, img[0x0ED740] & 0xFF); // P0101
        assertEquals(0, img[0x0ED707] & 0xFF); // P0102

        // 2. Full-Time Open Loop (No Front O2) + P2432/P2433 preserved!
        assertEquals(-0.01f, buf.getFloat(0x0D1A0C), 1e-5f);
        assertEquals(0, buf.getShort(0x0D1550) & 0xFFFF);
        assertEquals(0.0f, buf.getFloat(0x0D1948), 1e-6f);
        assertEquals(0.0f, buf.getFloat(0x0D1960), 1e-6f);
        assertEquals(0, img[0x0ED737] & 0xFF); // P0031 disabled
        assertEquals(1, img[StiRom.catalogTableAddress("AE5R100V", "dtcP2432")] & 0xFF); // P2432 PRESERVED!
        assertEquals(1, img[StiRom.catalogTableAddress("AE5R100V", "dtcP2433")] & 0xFF); // P2433 PRESERVED!

        // 3. Single-Pump 20 psi Safe Mode
        Table fpcLow = project.findTableByName(StiRom.catalogTableName("fuelPumpDutyLow"));
        Table fpcMed = project.findTableByName(StiRom.catalogTableName("fuelPumpDutyMedium"));
        assertEquals(100.0f, fpcLow.getCell(tune, 0), 0.01f);
        assertEquals(100.0f, fpcMed.getCell(tune, 0), 0.01f);
        StiSdFlexPatch.Config cfg = StiSdFlexPatch.readConfig(img, "AE5R100V");
        assertEquals(1793.0f, cfg.e10BoostCapMmhg(), 0.1f);
        assertEquals(1793.0f, cfg.e80BoostCapMmhg(), 0.1f);

        // Export .bin from Atlas and verify 12/12 checksums + full structural validation!
        Path outBin = temp.resolve("ae5r100v-presets-out.bin");
        StiRom.ExportSummary exported = StiRom.exportBin(tune, outBin);
        assertEquals("AE5R100V", exported.calibrationId());
        assertEquals(12, exported.activeBlocks());

        // Re-preview Open Loop preset — P2432/P2433 must show PROTECTED and all changes NO_CHANGE!
        List<StiCustomPresets.PreviewEntry> rePreview =
                StiCustomPresets.preview(tune.getSource().readFully(), "AE5R100V", StiCustomPresets.Preset.OPEN_LOOP_NO_FRONT_O2);
        assertTrue(rePreview.stream().anyMatch(e -> e.status() == StiCustomPresets.PreviewStatus.PROTECTED));
        assertTrue(rePreview.stream().noneMatch(e -> e.status() == StiCustomPresets.PreviewStatus.CHANGE));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void dtcCatalogGroupingSafetyAndMigrationWork() throws IOException {
        List<StiDtcCatalog.DtcEntry> dtcs = StiDtcCatalog.entriesForRom("AE5R100V");
        assertEquals(57, dtcs.size());
        assertEquals(2, dtcs.stream().filter(StiDtcCatalog.DtcEntry::isCriticalBaroFailsafe).count());
        assertEquals(4, dtcs.stream().filter(e -> e.severity() == StiDtcCatalog.Severity.CAUTION).count());
        assertEquals(24, dtcs.stream().filter(StiDtcCatalog.DtcEntry::emissionsTagged).count());

        Project project = StiRom.load(romPath("AE5R100V"));
        Calibration stock = project.getCalibrations().getFirst();
        Calibration tune = StiRom.createEditableCopy(project, stock, "DTC Edit Test");
        StiDtcCatalog.DtcEntry p2004 = dtcs.stream().filter(e -> "P2004".equals(e.code())).findFirst().orElseThrow();
        assertTrue(StiDtcCatalog.isEnabled(tune.getSource().readFully(), "AE5R100V", p2004));
        assertEquals(1, StiDtcCatalog.applySwitchValues(tune, List.of(p2004), false));
        assertFalse(StiDtcCatalog.isEnabled(tune.getSource().readFully(), "AE5R100V", p2004));
        assertTrue(StiChecksum.verify(tune.getSource().readFully()).valid());

        // Legacy Custom (SDF3): prefix migrates cleanly to Custom Features - SDF3 -
        Table t = new Table(StiRom.LEGACY_CUSTOM_SDF3_PREFIX + "Speed Density VE (16x16)");
        project.addTable(t);

        // Both flat legacyName AND previous 1-level folder name migrate cleanly to current 2-level sub-folder name
        Table flatBoost = new Table("Boost target relative to sea level");
        Table prevBoost = new Table("Boost & Wastegate - Boost target relative to sea level");
        project.addTable(flatBoost);
        project.addTable(prevBoost);

        StiRom.migrateProjectDefinitions(project);
        assertEquals(StiRom.CUSTOM_SDF3_PREFIX + "Speed Density VE (16x16)", t.getName());
        assertEquals("Speed Density VE (16x16)", t.getTreeLeafName());
        assertEquals(StiRom.catalogTableName("boost"), flatBoost.getName());
        assertEquals(StiRom.catalogTableName("boost"), prevBoost.getName());
        assertEquals("Boost target relative to sea level", flatBoost.getTreeLeafName());
    }

    @Test
    void loadsAtlasModV21EmulatedRomsExposesOrganizedNativeTablesAndExportsCleanly() throws IOException {
        Path buildDir = Path.of("..", "firmware", "atlasmod", "build").toAbsolutePath().normalize();
        for (String romId : List.of("AE5R100V", "AE5R200V")) {
            Path romFile = buildDir.resolve(romId + "_AtlasMod_v2.1_emulated.bin");
            org.junit.jupiter.api.Assumptions.assumeTrue(
                    java.nio.file.Files.exists(romFile), "Skipping: local emulated AtlasMod v2.1 ROM not built at " + romFile);

            // StiRom.load validates every OEM + AtlasMod v2.1 table for finite cells and monotonic axes!
            Project project = StiRom.load(romFile);
            Calibration cal = project.getCalibrations().getFirst();
            assertTrue(StiRom.isAtlasModV21Patched(cal.getSource().readFully(), romId));

            long amTables = project.getTables().stream()
                    .filter(t -> t.getName() != null && t.getName().startsWith(StiRom.CUSTOM_ATLASMOD_PREFIX))
                    .count();
            assertEquals(95, amTables, "Expected 95 organized AtlasMod v2.1 tables on " + romId);

            Table ve = project.findTableByName(StiRom.CUSTOM_ATLASMOD_VE_TABLE);
            assertNotNull(ve);
            assertEquals(2, ve.getDimensions());
            assertEquals(16, ve.getSeries(Axis.X).getLength());
            assertEquals(16, ve.getSeries(Axis.Y).getLength());
            float midVe = ve.getCell(cal, 8, 8);
            assertTrue(midVe >= 45.0f && midVe <= 135.0f, "Expected physical VE%, got " + midVe);

            Table spk = project.findTableByName(StiRom.CUSTOM_ATLASMOD_FLEX_SPARK_TABLE);
            assertNotNull(spk);
            assertEquals(2, spk.getDimensions());

            Table wotLambda = project.findTableByName(
                    StiRom.CUSTOM_ATLASMOD_PREFIX + "Closed-Loop WOT & Auto-VE - Target WOT Lambda (8x8)");
            assertNotNull(wotLambda);
            float highLoadLambda = wotLambda.getCell(cal, 7, 5);
            assertTrue(highLoadLambda >= 0.72f && highLoadLambda <= 0.92f,
                    "Expected rich WOT target lambda, got " + highLoadLambda);

            Table spwa = project.findTableByName(
                    StiRom.CUSTOM_ATLASMOD_PREFIX + "Physics Suite - ID Ballistic Short-Pulse Adder (SPWA)");
            assertNotNull(spwa);
            assertEquals(1, spwa.getDimensions());
            assertEquals(8, spwa.getSeries(Axis.X).getLength());

            Table lspi = project.findTableByName(
                    StiRom.CUSTOM_ATLASMOD_PREFIX + "Physics Suite - LSPI Low-RPM Safe MAP Ceiling (E10)");
            assertNotNull(lspi);
            assertEquals(1, lspi.getDimensions());
            assertEquals(6, lspi.getSeries(Axis.X).getLength());

            Table cyl4 = project.findTableByName(
                    StiRom.CUSTOM_ATLASMOD_PREFIX + "Physics Suite - Cyl #4 Max Thermal-Soak Retard");
            assertNotNull(cyl4);
            assertEquals(0, cyl4.getDimensions());
            assertEquals(-2.8f, cyl4.getCell(cal, 0), 0.01f);

            Table shiftRpm = project.findTableByName(
                    StiRom.CUSTOM_ATLASMOD_PREFIX + "Protections & Ghost HUD - Ghost HUD Shift-Light RPM");
            assertNotNull(shiftRpm);
            assertEquals(6400.0f, shiftRpm.getCell(cal, 0), 1.0f);

            // Verify conversion presets work cleanly on AtlasMod v2.1 without clobbering AtlasMod with SDF3
            List<StiCustomPresets.PreviewEntry> sdPreview = StiCustomPresets.preview(
                    cal.getSource().readFully(), romId, StiCustomPresets.Preset.MAF_LESS_SPEED_DENSITY);
            assertEquals(StiCustomPresets.PreviewStatus.NO_CHANGE, sdPreview.getFirst().status());
            assertTrue(sdPreview.getFirst().target().contains("AtlasMod v2.1"));

            Calibration amCopy = StiRom.createEditableCopy(project, cal, romId + " Safe 20psi");
            StiCustomPresets.ApplyResult safeRes = StiCustomPresets.apply(
                    project, amCopy, StiCustomPresets.Preset.SINGLE_PUMP_20PSI_SAFE);
            assertTrue(safeRes.checksumsValid());
            assertTrue(StiRom.isAtlasModV21Patched(amCopy.getSource().readFully(), romId));
            Table e85Cap = project.findTableByName(StiRom.CUSTOM_ATLASMOD_PREFIX + "Flex Fuel - E85 Flex Boost Cap (abs)");
            assertEquals(239.2f, e85Cap.getCell(amCopy, 0), 0.2f);

            // Edit an AtlasMod v2.1 table cell, persist via FOLDER storage, reopen, and export checksum-verified .bin
            ve.setCell(cal, midVe + 1.25f, 8, 8);
            var folderStore = ProjectStorageType.FOLDER.getStorageFactory().createStorage();
            Path projDir = temp.resolve("am21-" + romId);
            folderStore.save(project, projDir.toFile());
            Project reopened = folderStore.load(projDir.toFile());
            Calibration reopenedCal = reopened.getCalibrations().getFirst();
            assertEquals(midVe + 1.25f, reopened.findTableByName(StiRom.CUSTOM_ATLASMOD_VE_TABLE).getCell(reopenedCal, 8, 8), 0.01f);

            Path exportedBin = temp.resolve(romId + "-am21-exported.bin");
            StiRom.ExportSummary summary = StiRom.exportBin(reopenedCal, exportedBin);
            assertEquals(romId, summary.calibrationId());
            assertEquals(12, summary.activeBlocks());
        }
    }
}
