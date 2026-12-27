package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiRttSession;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

public class StiRttSessionTest {

    @Test
    void generatedSh2eElfLayoutMatchesJavaConstantsExactly() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/sti/atlasmod_layout.json")) {
            assertNotNull(in, "Missing ELF-generated /sti/atlasmod_layout.json resource!");
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int p200Idx = json.indexOf("\"AE5R200V\"");
            assertTrue(p200Idx > 0, "Missing AE5R200V profile section in atlasmod_layout.json!");
            String json100 = json.substring(0, p200Idx);
            String json200 = json.substring(p200Idx);

            for (String sub : new String[]{json100, json200}) {
                assertEquals(StiRttSession.RTT_RAM_BASE, parseHex(sub, "\"rtt_addr\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
                assertEquals(StiRttSession.RTT_TOTAL_BYTES, parseInt(sub, "\"rtt_size\"\\s*:\\s*(\\d+)"));
                assertEquals(StiRttSession.CAN_MAILBOX_BASE, parseHex(sub, "\"can_mailbox_addr\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
                assertEquals(StiRttSession.TELEMETRY_RAM_BASE, parseHex(sub, "\"telemetry_addr\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
                assertEquals(StiRttSession.PHYSICS_RAM_BASE, parseHex(sub, "\"physics_state_addr\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
                assertEquals(StiRttSession.OFF_COMMIT_CMD, parseInt(sub, "\"commit_cmd\"\\s*:\\s*(\\d+)"));
                assertEquals(StiRttSession.OFF_BOOST_TRIM_KPA, parseInt(sub, "\"live_boost_trim_kpa\"\\s*:\\s*(\\d+)"));
                assertEquals(StiRttSession.OFF_VE_TABLE, parseInt(sub, "\"ve_table_pct\"\\s*:\\s*(\\d+)"));
                assertEquals(StiRttSession.OFF_FLEX_SPARK_TABLE, parseInt(sub, "\"flex_spark_delta_deg\"\\s*:\\s*(\\d+)"));
                assertEquals(StiRttSession.EXPECTED_CFG_SIZE, parseInt(sub, "\"cfg_size\"\\s*:\\s*(\\d+)"));
                assertEquals(StiRttSession.EXPECTED_NG_CFG_SIZE, parseInt(sub, "\"ng_cfg_size\"\\s*:\\s*(\\d+)"));
            }
            assertEquals(StiRttSession.RomProfile.AE5R100V.codeBase, parseHex(json100, "\"code_base\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
            assertEquals(StiRttSession.RomProfile.AE5R100V.cfgBase, parseHex(json100, "\"cfg_base\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
            assertEquals(StiRttSession.RomProfile.AE5R100V.ngCfgBase, parseHex(json100, "\"ng_cfg_addr\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
            assertEquals(StiRttSession.RomProfile.AE5R200V.codeBase, parseHex(json200, "\"code_base\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
            assertEquals(StiRttSession.RomProfile.AE5R200V.cfgBase, parseHex(json200, "\"cfg_base\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
            assertEquals(StiRttSession.RomProfile.AE5R200V.ngCfgBase, parseHex(json200, "\"ng_cfg_addr\"\\s*:\\s*\"0x([0-9a-fA-F]+)\""));
        }
    }

    @Test
    void transactionalDeltaPushCrcCommitAndDisarmWork() throws Exception {
        StiRttSession.InMemoryRttTransport ram = new StiRttSession.InMemoryRttTransport();
        StiRttSession session = new StiRttSession(ram);
        StiRttSession.Snapshot init = session.syncFromEcu();
        assertTrue(init.isValid());
        assertEquals(0, init.activeMask());

        session.setLiveVe(8, 10, 96.5f);
        session.setLiveVe(8, 11, 98.0f);
        session.setLiveVe(8, 12, 99.5f);
        session.setLiveSpark(10, 12, 5.5f);
        session.setTrims(120.0f, -80.0f, 25.0f, 2.0f); // clamps to +55, -50, +10, 1.30
        session.setActiveMask(StiRttSession.RTT_MASK_VE | StiRttSession.RTT_MASK_FLEX_SPARK | StiRttSession.RTT_MASK_TRIMS);

        StiRttSession.PushResult res = session.pushDeltaToEcu();
        assertEquals(1, res.revisionCounter());
        assertEquals(3, res.veCellsWritten());
        assertEquals(1, res.sparkCellsWritten());
        assertEquals(4, res.transactions()); // VE chunk + Spark cell + Trims + CRC32 Commit
        assertTrue(res.isoTpCanFrames() >= 8); // Accurately counts segmented 8-byte ISO-TP frames (M7!)

        StiRttSession verify = new StiRttSession(ram);
        StiRttSession.Snapshot after = verify.syncFromEcu();
        assertEquals(1, after.revisionCounter());
        assertEquals(55.0f, after.boostTrimKpa(), 1e-3f);
        assertEquals(-50.0f, after.wgdcTrimPct(), 1e-3f);
        assertEquals(10.0f, after.timingTrimDeg(), 1e-3f);
        assertEquals(1.30f, after.fuelTrimMult(), 1e-3f);
        assertEquals(96.5f, after.veTablePct()[8][10], 1e-3f);
        assertEquals(99.5f, after.veTablePct()[8][12], 1e-3f);
        assertEquals(5.5f, after.flexSparkDeg()[10][12], 1e-3f);

        // Confirmed disarm with readback
        session.disarmRevertToFlash();
        assertEquals(0, verify.syncFromEcu().activeMask());
    }

    @Test
    void rejectsNonFiniteInputsAndPreservesDirtyStateOnTransportFailure() throws Exception {
        StiRttSession.InMemoryRttTransport ram = new StiRttSession.InMemoryRttTransport();
        StiRttSession session = new StiRttSession(ram);
        session.syncFromEcu();

        assertThrows(IllegalArgumentException.class, () -> session.setTrims(Float.NaN, 0f, 0f, 1f));
        assertThrows(IllegalArgumentException.class, () -> session.setLiveVe(0, 0, Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> session.setLiveSpark(0, 0, Float.NaN));

        // Failing transport MUST NOT clear dirty bit (H9 fix #1!)
        StiRttSession.RttTransport failing = new StiRttSession.RttTransport() {
            @Override public String transportName() { return "Failing"; }
            @Override public boolean isSimulated() { return true; }
            @Override public byte[] readRamBlock(int address32, int length) { return ram.readRamBlock(address32, length); }
            @Override public byte[] writeExtendedB8(int address32, byte[] data) throws IOException {
                throw new IOException("Simulated CAN bus disconnect");
            }
        };
        StiRttSession failSess = new StiRttSession(failing);
        failSess.syncFromEcu();
        failSess.setLiveVe(4, 4, 111.5f);
        assertTrue(failSess.isVeCellDirty(4, 4));
        assertThrows(IOException.class, failSess::pushDeltaToEcu);
        assertTrue(failSess.isVeCellDirty(4, 4), "Dirty cell must stay dirty after failed push!");
    }

    @Test
    void rejectsWritesOutsideProvablyFreeRttRamWindow() {
        byte[] payload = new byte[]{1, 2, 3, 4};
        assertThrows(IllegalArgumentException.class,
                () -> StiRttSession.CanB8Protocol.buildWriteRequest(0xFFFF12FC, payload));
        assertThrows(IllegalArgumentException.class,
                () -> StiRttSession.CanB8Protocol.buildWriteRequest(0xFFFF1B24, payload));
        assertThrows(IllegalArgumentException.class,
                () -> StiRttSession.CanB8Protocol.buildWriteRequest(0xFFFF5000, payload)); // Old OEM queue!

        byte[] frame = StiRttSession.CanB8Protocol.buildWriteRequest(0xFFFF1314, payload);
        assertEquals((byte) 0xB8, frame[0]);
        assertEquals((byte) 0xFF, frame[1]);
        assertEquals((byte) 0x13, frame[2]);
        assertEquals((byte) 0x14, frame[3]);
    }

    @Test
    void bakeIntoAtlasModRomIsStrictlyProfileBoundAndUpdatesChecksums() throws Exception {
        byte[] rom = new byte[0x100000];
        ByteBuffer bb = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        StiRttSession.RomProfile prof = StiRttSession.RomProfile.AE5R100V;
        System.arraycopy(prof.calId.getBytes(StandardCharsets.US_ASCII), 0, rom, StiRttSession.CAL_ID_ADDR, 8);
        // Valid AtlasMod v2.1 export header at codeBase + config header at cfgBase + NextGen header at ngCfgBase
        bb.putInt(prof.codeBase, StiRttSession.ATLASMOD_MAGIC);
        bb.putInt(prof.codeBase + 4, StiRttSession.ATLASMOD_ABI_V21);
        bb.putInt(prof.codeBase + 8, prof.cfgBase);
        bb.putInt(prof.codeBase + 18 * 4, prof.ngCfgBase);
        bb.putInt(prof.codeBase + 26 * 4, StiRttSession.EXPECTED_CFG_SIZE);
        bb.putInt(prof.codeBase + 27 * 4, StiRttSession.EXPECTED_NG_CFG_SIZE);
        bb.putInt(prof.cfgBase, StiRttSession.ATLASMOD_MAGIC);
        bb.putInt(prof.cfgBase + 4, StiRttSession.ATLASMOD_ABI_V21);
        bb.putInt(prof.ngCfgBase, StiRttSession.CAN_MAILBOX_MAGIC);
        bb.putInt(prof.ngCfgBase + 4, StiRttSession.ATLASMOD_ABI_V21);
        bb.putInt(prof.ngCfgBase + StiRttSession.NG_OFF_FEATURE_MASK, 1 << 4); // Pre-existing PER_CYL_KNOCK bit
        bb.putFloat(prof.ngCfgBase + StiRttSession.NG_OFF_HUD_SHIFT_RPM, 6400.0f);
        bb.putFloat(prof.ngCfgBase + 564, 0.123f); // Custom unexposed NextGen calibration scalar
        bb.putFloat(prof.ngCfgBase + StiRttSession.NG_OFF_CYL4_MAX_RETARD_DEG, -2.8f);
        for (int i = 0; i < 256; i++) {
            bb.putFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + i * 4, 70.0f);
            bb.putFloat(prof.cfgBase + StiRttSession.CFG_OFF_FLEX_SPARK_TABLE + i * 4, 0.0f);
        }

        int[][] ranges = StiChecksum.expectedActiveRanges();
        for (int i = 0; i < StiChecksum.MAX_SLOTS; i++) {
            int ent = StiChecksum.TABLE_OFFSET + i * 12;
            if (i < ranges.length) {
                bb.putInt(ent, ranges[i][0]);
                bb.putInt(ent + 4, ranges[i][1]);
                bb.putInt(ent + 8, 0);
            } else {
                bb.putInt(ent, 0);
                bb.putInt(ent + 4, 0);
                bb.putInt(ent + 8, StiChecksum.TARGET_SUM);
            }
        }
        bb.putInt(StiChecksum.TERMINATOR_OFFSET, -1);
        recalcInPlace(rom);

        StiRttSession session = new StiRttSession(new StiRttSession.InMemoryRttTransport());
        session.syncFromEcu();
        session.setLiveVe(12, 14, 108.25f);
        session.setLiveSpark(9, 11, 6.25f);

        // Wrong profile MUST be rejected!
        assertThrows(IllegalArgumentException.class,
                () -> session.bakeIntoAtlasModRom(rom, StiRttSession.RomProfile.AE5R200V));

        // H-08 + M-02: BOTH simulated AND non-simulated transports MUST refuse baking before loading source ROM!
        assertThrows(IllegalStateException.class,
                () -> session.bakeIntoAtlasModRom(rom, prof));
        StiRttSession.InMemoryRttTransport backingRam = new StiRttSession.InMemoryRttTransport();
        StiRttSession hwLikeSession = new StiRttSession(new StiRttSession.RttTransport() {
            @Override public String transportName() { return "HardwareMock"; }
            @Override public boolean isSimulated() { return false; }
            @Override public byte[] readRamBlock(int a, int l) { return backingRam.readRamBlock(a, l); }
            @Override public byte[] writeExtendedB8(int a, byte[] d) throws IOException { return backingRam.writeExtendedB8(a, d); }
        });
        hwLikeSession.syncFromEcu();
        assertThrows(IllegalStateException.class,
                () -> hwLikeSession.bakeIntoAtlasModRom(rom, prof),
                "M-02 FIXED: Non-simulated transport must also refuse baking without a loaded source ROM!");

        // M-08: Hardware-like transport backed by unrelated disarmed ECU RAM MUST NOT overwrite loaded ROM cells on sync+bake!
        byte[] tunedRomForHw = rom.clone();
        ByteBuffer.wrap(tunedRomForHw).order(ByteOrder.BIG_ENDIAN)
                .putFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (5 * 16 + 5) * 4, 99.25f);
        recalcInPlace(tunedRomForHw);
        hwLikeSession.loadTablesFromAtlasModRom(tunedRomForHw, prof);
        hwLikeSession.setLoadedSourceRomPath(java.nio.file.Paths.get("A.bin"));
        // M-09: Selecting copy B.bin on bake and attempting to save over original A.bin MUST be rejected!
        assertThrows(IllegalArgumentException.class,
                () -> hwLikeSession.ensureSafeBakeOutputPath(
                        java.nio.file.Paths.get("B.bin"), java.nio.file.Paths.get("A.bin")),
                "M-09 FIXED: Original loaded source ROM A.bin must be protected even when B.bin is selected for bake!");
        hwLikeSession.syncFromEcu(); // Backing RAM is disarmed (activeMask=0) with default ~78% VE at [5][5]!
        byte[] hwBakedClone = tunedRomForHw.clone();
        hwLikeSession.bakeIntoAtlasModRom(hwBakedClone, prof);
        assertEquals(99.25f,
                ByteBuffer.wrap(hwBakedClone).order(ByteOrder.BIG_ENDIAN)
                        .getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (5 * 16 + 5) * 4),
                1e-4f,
                "M-08 FIXED: Disarmed foreign ECU RAM must never overwrite loaded ROM calibration on bake!");

        // M-08 Round-4/5 Regressions:
        // 1) Previously bound session reset to disarmed defaults MUST observably drop isEcuProvenanceBound()!
        StiRttSession.InMemoryRttTransport boundThenResetRam = new StiRttSession.InMemoryRttTransport();
        StiRttSession boundThenResetSession = new StiRttSession(boundThenResetRam);
        boundThenResetSession.loadTablesFromAtlasModRom(tunedRomForHw, prof);
        assertTrue(boundThenResetSession.isEcuProvenanceBound());
        boundThenResetRam.initializeDefaults(); // Reset backing RAM -> disarmed default ~78% at [5][5]!
        boundThenResetSession.syncFromEcu();
        assertFalse(boundThenResetSession.isEcuProvenanceBound(),
                "M-08 FIXED: Resetting backing RAM must observably invalidate ecuProvenanceBound!");
        byte[] resetBakedClone = tunedRomForHw.clone();
        boundThenResetSession.bakeIntoAtlasModRom(resetBakedClone, prof);
        assertEquals(99.25f,
                ByteBuffer.wrap(resetBakedClone).order(ByteOrder.BIG_ENDIAN)
                        .getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (5 * 16 + 5) * 4),
                1e-4f,
                "M-08 FIXED: Resetting a previously provenance-bound transport must never overwrite ROM cells on bake!");

        // 2) Dirty-cell-only foreign armed VE-only RAM (all 255 clean cells match ROM, pushed [5][5]=102.00f
        //    replaced in backing RAM with foreign 78.00f under RTT_MASK_VE) MUST drop provenance & keep 102.00f!
        //    AND unpushed local edits ([6][6]=105.50f) MUST survive syncFromEcu() on a bound active ECU!
        StiRttSession.InMemoryRttTransport dirtySwapRam = new StiRttSession.InMemoryRttTransport();
        StiRttSession dirtySwapSession = new StiRttSession(dirtySwapRam);
        dirtySwapSession.loadTablesFromAtlasModRom(tunedRomForHw, prof);
        dirtySwapSession.setActiveMask(StiRttSession.RTT_MASK_VE);
        dirtySwapSession.setLiveVe(5, 5, 102.00f);
        dirtySwapSession.pushDeltaToEcu();
        assertTrue(dirtySwapSession.isEcuProvenanceBound());
        // Unpushed local edit on [6][6] MUST NOT be overwritten by syncFromEcu() on a matching active ECU!
        dirtySwapSession.setLiveVe(6, 6, 105.50f);
        dirtySwapSession.syncFromEcu();
        assertEquals(105.50f, dirtySwapSession.getLiveVe(6, 6), 1e-4f,
                "M-08 FIXED: syncFromEcu() on matching active ECU must preserve unpushed local user edits!");
        // Mutate ONLY the already-dirty cell [5][5] -> 78.00f in backing RAM while RTT_MASK_VE stays armed (no Auto-VE)!
        dirtySwapRam.writeExtendedB8(StiRttSession.RTT_RAM_BASE + StiRttSession.OFF_COMMIT_CMD,
                ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(StiRttSession.CMD_DISARM).array());
        dirtySwapRam.writeExtendedB8(StiRttSession.RTT_RAM_BASE + StiRttSession.OFF_VE_TABLE + (5 * 16 + 5) * 4,
                ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putFloat(78.00f).array());
        byte[] foreignPayload = dirtySwapRam.readRamBlock(StiRttSession.RTT_RAM_BASE + 20, StiRttSession.RTT_TOTAL_BYTES - 20);
        java.util.zip.CRC32 crc32 = new java.util.zip.CRC32();
        crc32.update(foreignPayload);
        int curRev = ByteBuffer.wrap(dirtySwapRam.readRamBlock(StiRttSession.RTT_RAM_BASE + 8, 4)).order(ByteOrder.BIG_ENDIAN).getInt();
        dirtySwapRam.writeExtendedB8(StiRttSession.RTT_RAM_BASE + StiRttSession.OFF_COMMIT_CMD,
                ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
                        .putInt(StiRttSession.CMD_COMMIT).putInt(curRev)
                        .putInt(StiRttSession.RTT_MASK_VE).putInt((int) crc32.getValue()).array());
        dirtySwapSession.syncFromEcu();
        assertFalse(dirtySwapSession.isEcuProvenanceBound(),
                "M-08 FIXED: Foreign VE-only RAM differing even on a previously edited dirty cell must drop provenance!");
        byte[] dirtySwapBaked = tunedRomForHw.clone();
        dirtySwapSession.bakeIntoAtlasModRom(dirtySwapBaked, prof);
        ByteBuffer dsb = ByteBuffer.wrap(dirtySwapBaked).order(ByteOrder.BIG_ENDIAN);
        assertEquals(102.00f, dsb.getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (5 * 16 + 5) * 4), 1e-4f,
                "M-08 FIXED: Foreign 78.00f in dirty cell [5][5] must NEVER replace pushed 102.00f on bake!");
        assertEquals(105.50f, dsb.getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (6 * 16 + 6) * 4), 1e-4f,
                "M-08 FIXED: Unpushed local edit [6][6]=105.50f must bake cleanly!");

        // 2b) Dirty-cell-only Spark mismatch, unpushed local Spark preservation, exact sub-1e-4f float mismatch,
        //     and malformed NaN readback MUST all be enforced cleanly!
        StiRttSession.InMemoryRttTransport spkSwapRam = new StiRttSession.InMemoryRttTransport();
        StiRttSession spkSwapSession = new StiRttSession(spkSwapRam);
        spkSwapSession.loadTablesFromAtlasModRom(tunedRomForHw, prof);
        spkSwapSession.setActiveMask(StiRttSession.RTT_MASK_FLEX_SPARK);
        spkSwapSession.setLiveSpark(4, 4, 5.25f);
        spkSwapSession.pushDeltaToEcu();
        spkSwapSession.setLiveSpark(4, 5, 3.50f); // Unpushed local Spark edit!
        spkSwapSession.syncFromEcu();
        assertEquals(3.50f, spkSwapSession.getLiveSpark(4, 5), 1e-4f,
                "Pending local Flex Spark edit must survive syncFromEcu()!");
        spkSwapRam.writeExtendedB8(StiRttSession.RTT_RAM_BASE + StiRttSession.OFF_COMMIT_CMD,
                ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(StiRttSession.CMD_DISARM).array());
        spkSwapRam.writeExtendedB8(StiRttSession.RTT_RAM_BASE + StiRttSession.OFF_FLEX_SPARK_TABLE + (4 * 16 + 4) * 4,
                ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putFloat(-2.00f).array());
        byte[] spkPay = spkSwapRam.readRamBlock(StiRttSession.RTT_RAM_BASE + 20, StiRttSession.RTT_TOTAL_BYTES - 20);
        java.util.zip.CRC32 spkCrc = new java.util.zip.CRC32();
        spkCrc.update(spkPay);
        int spkRev = ByteBuffer.wrap(spkSwapRam.readRamBlock(StiRttSession.RTT_RAM_BASE + 8, 4)).order(ByteOrder.BIG_ENDIAN).getInt();
        spkSwapRam.writeExtendedB8(StiRttSession.RTT_RAM_BASE + StiRttSession.OFF_COMMIT_CMD,
                ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
                        .putInt(StiRttSession.CMD_COMMIT).putInt(spkRev)
                        .putInt(StiRttSession.RTT_MASK_FLEX_SPARK).putInt((int) spkCrc.getValue()).array());
        spkSwapSession.syncFromEcu();
        assertFalse(spkSwapSession.isEcuProvenanceBound(),
                "Dirty-only Flex Spark mismatch must drop provenance!");

        // Sub-1e-4f binary float change (102.0f -> Math.nextUp(102.0f)) MUST also drop provenance!
        StiRttSession.InMemoryRttTransport ulpRam = new StiRttSession.InMemoryRttTransport();
        StiRttSession ulpSession = new StiRttSession(ulpRam);
        ulpSession.loadTablesFromAtlasModRom(tunedRomForHw, prof);
        ulpSession.setActiveMask(StiRttSession.RTT_MASK_VE);
        ulpSession.setLiveVe(5, 5, 102.0f);
        ulpSession.pushDeltaToEcu();
        StiRttSession foreignUlpWriter = new StiRttSession(ulpRam);
        foreignUlpWriter.syncFromEcu();
        foreignUlpWriter.setActiveMask(StiRttSession.RTT_MASK_VE);
        foreignUlpWriter.setLiveVe(5, 5, Math.nextUp(102.0f));
        foreignUlpWriter.pushDeltaToEcu();
        ulpSession.syncFromEcu();
        assertFalse(ulpSession.isEcuProvenanceBound(),
                "1-ULP sub-tolerance float substitution must drop exact IEEE-754 provenance!");

        // 3) Foreign Session B commits with RTT_MASK_VE | RTT_MASK_AUTOVE_ARMED MUST NEVER bypass provenance
        //    (neither when Session A was VE-only NOR when Session A was already Auto-VE armed on an Auto-VE ROM)!
        byte[] autoVeEnabledRom = tunedRomForHw.clone();
        int curNgMask = ByteBuffer.wrap(autoVeEnabledRom).order(ByteOrder.BIG_ENDIAN)
                .getInt(prof.ngCfgBase + StiRttSession.NG_OFF_FEATURE_MASK);
        ByteBuffer.wrap(autoVeEnabledRom).order(ByteOrder.BIG_ENDIAN)
                .putInt(prof.ngCfgBase + StiRttSession.NG_OFF_FEATURE_MASK,
                        curNgMask | StiRttSession.NG_MASK_AUTO_VE_LEARN);
        recalcInPlace(autoVeEnabledRom);

        for (boolean sessionAArmedAutoVe : new boolean[]{false, true}) {
            StiRttSession.InMemoryRttTransport sharedRam = new StiRttSession.InMemoryRttTransport();
            StiRttSession sessionA = new StiRttSession(sharedRam);
            sessionA.loadTablesFromAtlasModRom(autoVeEnabledRom, prof);
            sessionA.setActiveMask(sessionAArmedAutoVe
                    ? (StiRttSession.RTT_MASK_VE | StiRttSession.RTT_MASK_AUTOVE_ARMED)
                    : StiRttSession.RTT_MASK_VE);
            sessionA.setLiveVe(5, 5, 102.00f);
            sessionA.pushDeltaToEcu();
            assertTrue(sessionA.isEcuProvenanceBound());

            StiRttSession sessionB = new StiRttSession(sharedRam);
            sessionB.syncFromEcu();
            sessionB.setActiveMask(StiRttSession.RTT_MASK_VE | StiRttSession.RTT_MASK_AUTOVE_ARMED);
            sessionB.setLiveVe(5, 5, 78.00f);
            sessionB.pushDeltaToEcu();

            sessionA.syncFromEcu();
            assertFalse(sessionA.isEcuProvenanceBound(),
                    "M-08 Round-5 FIXED: External Auto-VE-armed commit from Session B must drop Session A provenance!");
            byte[] bakedA = autoVeEnabledRom.clone();
            sessionA.bakeIntoAtlasModRom(bakedA, prof);
            assertEquals(102.00f,
                    ByteBuffer.wrap(bakedA).order(ByteOrder.BIG_ENDIAN)
                            .getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (5 * 16 + 5) * 4),
                    1e-4f,
                    "M-08 Round-5 FIXED: Foreign Auto-VE commit must NEVER overwrite Session A's 102.00f on bake!");
        }

        // 3b) M-08.1: Foreign Session B armed commit with UNCHANGED grids (changing only a trim to arm Auto-VE)
        //     followed by firmware learning MUST NEVER grant Auto-VE authorization to Session A!
        {
            StiRttSession.InMemoryRttTransport sharedUnchangedGridRam = new StiRttSession.InMemoryRttTransport();
            StiRttSession sessA = new StiRttSession(sharedUnchangedGridRam);
            sessA.loadTablesFromAtlasModRom(autoVeEnabledRom, prof);
            sessA.setActiveMask(StiRttSession.RTT_MASK_VE);
            sessA.setLiveVe(8, 10, 92.000f);
            sessA.pushDeltaToEcu();

            StiRttSession sessB = new StiRttSession(sharedUnchangedGridRam);
            sessB.syncFromEcu();
            sessB.setActiveMask(StiRttSession.RTT_MASK_VE | StiRttSession.RTT_MASK_AUTOVE_ARMED);
            sessB.setTrims(1.5f, 0.0f, 0.0f, 1.0f); // Grids stay identical to sessA!
            sessB.pushDeltaToEcu();

            sessA.syncFromEcu(); // Exact-grid match, but sessA NEVER authorized Auto-VE!
            sharedUnchangedGridRam.simulateFirmwareAutoVeLearn(8, 10, 95.125f);
            sessA.syncFromEcu();
            assertFalse(sessA.isEcuProvenanceBound(),
                    "M-08.1 FIXED: Foreign Auto-VE authorization on unchanged grids must never let Session A import learning!");
            byte[] bakedM081 = autoVeEnabledRom.clone();
            sessA.bakeIntoAtlasModRom(bakedM081, prof);
            assertEquals(92.000f,
                    ByteBuffer.wrap(bakedM081).order(ByteOrder.BIG_ENDIAN)
                            .getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (8 * 16 + 10) * 4),
                    0.0f,
                    "M-08.1 FIXED: Session A must bake its own 92.000f, never Session B's 95.125f learning!");
        }

        // 4) Genuine firmware Auto-VE learning + M-08.2 intervening unchanged sync + L-01.2 1-ULP local edit preservation!
        StiRttSession.InMemoryRttTransport autoVeRam = new StiRttSession.InMemoryRttTransport();
        StiRttSession autoVeSession = new StiRttSession(autoVeRam);
        autoVeSession.loadTablesFromAtlasModRom(autoVeEnabledRom, prof);
        autoVeSession.setActiveMask(StiRttSession.RTT_MASK_VE | StiRttSession.RTT_MASK_AUTOVE_ARMED);
        autoVeSession.pushDeltaToEcu();
        float base910 = autoVeSession.getLiveVe(9, 10);
        float ulpEdit910 = Math.nextUp(base910);
        autoVeSession.setLiveVe(9, 10, ulpEdit910); // L-01.2: 1-ULP pending local edit on colliding cell [9][10]!
        assertTrue(autoVeSession.isVeCellDirty(9, 10), "L-01.2 FIXED: 1-ULP local edit must register as dirty!");
        autoVeRam.simulateFirmwareAutoVeLearn(8, 10, 91.75f);
        autoVeRam.simulateFirmwareAutoVeLearn(9, 10, 88.50f);
        autoVeSession.syncFromEcu(); // Poll #1 after first learning wave
        assertTrue(autoVeSession.isEcuProvenanceBound());
        autoVeSession.syncFromEcu(); // M-08.2: Intervening UNCHANGED poll between learning events!
        assertTrue(autoVeSession.isEcuProvenanceBound());
        autoVeRam.simulateFirmwareAutoVeLearn(8, 10, 92.25f); // Second learning wave after unchanged poll!
        autoVeSession.syncFromEcu();
        assertTrue(autoVeSession.isEcuProvenanceBound(),
                "M-08.2 FIXED: Genuine Auto-VE learning must keep importing after an intervening unchanged sync!");
        byte[] autoVeBaked = autoVeEnabledRom.clone();
        autoVeSession.bakeIntoAtlasModRom(autoVeBaked, prof);
        ByteBuffer avbb = ByteBuffer.wrap(autoVeBaked).order(ByteOrder.BIG_ENDIAN);
        assertEquals(92.25f,
                avbb.getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (8 * 16 + 10) * 4),
                0.0f,
                "M-08.2 FIXED: Second post-unchanged-poll Auto-VE update (92.25f) must be imported and baked!");
        assertEquals(Float.floatToRawIntBits(ulpEdit910),
                Float.floatToRawIntBits(avbb.getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (9 * 16 + 10) * 4)),
                "L-01.2 FIXED: 1-ULP pending local edit on colliding cell [9][10] must survive learning and bake exact bits!");

        // Malformed NaN readback at Spark [15][15] during Auto-VE learning MUST drop provenance and refuse import!
        StiRttSession.InMemoryRttTransport nanBackingRam = new StiRttSession.InMemoryRttTransport();
        boolean[] injectNan = {false};
        StiRttSession nanSession = new StiRttSession(new StiRttSession.RttTransport() {
            @Override public String transportName() { return "MalformedReadbackMock"; }
            @Override public boolean isSimulated() { return false; }
            @Override public byte[] readRamBlock(int a, int l) {
                byte[] b = nanBackingRam.readRamBlock(a, l);
                int spk15Addr = StiRttSession.RTT_RAM_BASE + StiRttSession.OFF_FLEX_SPARK_TABLE + 255 * 4;
                if (injectNan[0] && a <= spk15Addr && a + l >= spk15Addr + 4) {
                    ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN).putInt(spk15Addr - a, 0x7FC00000);
                }
                return b;
            }
            @Override public byte[] writeExtendedB8(int a, byte[] d) throws IOException {
                return nanBackingRam.writeExtendedB8(a, d);
            }
        });
        nanSession.syncFromEcu();
        nanSession.loadTablesFromAtlasModRom(autoVeEnabledRom, prof);
        nanSession.setActiveMask(StiRttSession.RTT_MASK_VE | StiRttSession.RTT_MASK_AUTOVE_ARMED);
        nanSession.pushDeltaToEcu();
        nanBackingRam.simulateFirmwareAutoVeLearn(7, 10, 93.25f);
        injectNan[0] = true;
        nanSession.syncFromEcu();
        assertFalse(nanSession.isEcuProvenanceBound(),
                "Malformed NaN Spark readback must drop provenance and block Auto-VE import!");

        // L-01.1: Malformed trim-only NaN readback with UNCHANGED grids MUST drop provenance and keep live trims finite!
        injectNan[0] = false;
        boolean[] injectTrimNan = {false};
        StiRttSession trimNanSession = new StiRttSession(new StiRttSession.RttTransport() {
            @Override public String transportName() { return "MalformedTrimReadbackMock"; }
            @Override public boolean isSimulated() { return false; }
            @Override public byte[] readRamBlock(int a, int l) {
                byte[] b = nanBackingRam.readRamBlock(a, l);
                int bstAddr = StiRttSession.RTT_RAM_BASE + StiRttSession.OFF_BOOST_TRIM_KPA;
                if (injectTrimNan[0] && a <= bstAddr && a + l >= bstAddr + 4) {
                    ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN).putInt(bstAddr - a, 0x7FC00000);
                }
                return b;
            }
            @Override public byte[] writeExtendedB8(int a, byte[] d) throws IOException {
                return nanBackingRam.writeExtendedB8(a, d);
            }
        });
        trimNanSession.syncFromEcu();
        trimNanSession.loadTablesFromAtlasModRom(autoVeEnabledRom, prof);
        trimNanSession.setActiveMask(StiRttSession.RTT_MASK_VE);
        trimNanSession.pushDeltaToEcu();
        assertTrue(trimNanSession.isEcuProvenanceBound());
        injectTrimNan[0] = true;
        trimNanSession.syncFromEcu();
        assertFalse(trimNanSession.isEcuProvenanceBound(),
                "L-01.1 FIXED: Trim-only NaN readback with unchanged grids must drop provenance!");
        assertTrue(Float.isFinite(trimNanSession.getBoostTrimKpa()),
                "L-01.1 FIXED: Trim-only NaN readback must never pollute live boostTrimKpa with NaN!");

        // M-05: +20 deg Flex Spark cell in ROM MUST be rejected (aligned -15..+15 deg across ROM & firmware RTT!)
        byte[] outOfRangeSpkRom = rom.clone();
        ByteBuffer.wrap(outOfRangeSpkRom).order(ByteOrder.BIG_ENDIAN)
                .putFloat(prof.cfgBase + StiRttSession.CFG_OFF_FLEX_SPARK_TABLE, 20.0f);
        recalcInPlace(outOfRangeSpkRom);
        assertThrows(IllegalArgumentException.class,
                () -> session.loadTablesFromAtlasModRom(outOfRangeSpkRom, prof));

        // M-04: Case-insensitive _baked.bin output path & same-file overwrite guard!
        assertEquals("TUNE_baked.bin",
                StiRttSession.suggestBakedOutputFile(new java.io.File("TUNE.BIN")).getName());
        assertThrows(IllegalArgumentException.class,
                () -> StiRttSession.ensureDistinctOutputPath(
                        java.nio.file.Paths.get("TUNE.BIN"), java.nio.file.Paths.get("TUNE.BIN")));

        // H9: Incoming checksum corruption MUST be rejected on load (never laundered)!
        byte[] corruptedLoadRom = rom.clone();
        corruptedLoadRom[0x004938] ^= 0x01;
        assertThrows(IllegalArgumentException.class,
                () -> session.loadTablesFromAtlasModRom(corruptedLoadRom, prof));

        // M4: Zeroed NextGen header pointer/size (0 / 0) MUST be rejected even with valid checksum!
        byte[] zeroNgRom = rom.clone();
        ByteBuffer zbb = ByteBuffer.wrap(zeroNgRom).order(ByteOrder.BIG_ENDIAN);
        zbb.putInt(prof.codeBase + 18 * 4, 0);
        zbb.putInt(prof.codeBase + 27 * 4, 0);
        recalcInPlace(zeroNgRom);
        assertThrows(IllegalArgumentException.class,
                () -> session.loadTablesFromAtlasModRom(zeroNgRom, prof));

        // H8: NaN VE cell in ROM MUST be rejected on load!
        bb.putFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE, Float.NaN);
        recalcInPlace(rom);
        assertThrows(IllegalArgumentException.class, () -> session.loadTablesFromAtlasModRom(rom, prof));
        bb.putFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE, 70.0f);

        // Seed an existing tuned cell in target ROM and verify load -> edit -> bake preserves it
        bb.putFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (3 * 16 + 3) * 4, 72.5f);
        recalcInPlace(rom);
        session.loadTablesFromAtlasModRom(rom, prof);

        // M5: Failed subsequent load MUST NOT wipe pending live edits or source binding!
        session.setLiveVe(5, 5, 99.25f);
        byte[] badVeLate = rom.clone();
        ByteBuffer.wrap(badVeLate).order(ByteOrder.BIG_ENDIAN)
                .putFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + 255 * 4, Float.NaN);
        recalcInPlace(badVeLate);
        assertThrows(IllegalArgumentException.class, () -> session.loadTablesFromAtlasModRom(badVeLate, prof));
        assertTrue(session.isVeCellDirty(5, 5), "Failed load must preserve existing dirty VE edits!");

        // H8 + M-03: Push edit to ECU, bake clone, call syncFromEcu(), and bake fresh clone AGAIN -> edit MUST survive!
        session.pushDeltaToEcu();
        byte[] veOnlyClone = rom.clone();
        session.bakeIntoAtlasModRom(veOnlyClone, prof);
        session.syncFromEcu();
        byte[] postSyncClone = rom.clone();
        session.bakeIntoAtlasModRom(postSyncClone, prof);
        ByteBuffer vebb = ByteBuffer.wrap(postSyncClone).order(ByteOrder.BIG_ENDIAN);
        assertEquals(99.25f, vebb.getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (5 * 16 + 5) * 4), 1e-4f,
                "M-03 FIXED: syncFromEcu() must preserve immutable romBaselineVe so pushed edits still bake!");
        assertEquals(1 << 4, vebb.getInt(prof.ngCfgBase + StiRttSession.NG_OFF_FEATURE_MASK));
        assertEquals(0.123f, vebb.getFloat(prof.ngCfgBase + 564), 1e-6f);

        // H9: Corrupted incoming target ROM on bake MUST be rejected!
        byte[] corruptedBakeRom = rom.clone();
        corruptedBakeRom[0x004938] ^= 0x01;
        assertThrows(IllegalArgumentException.class, () -> session.bakeIntoAtlasModRom(corruptedBakeRom, prof));

        // H7 + H8: Baking onto a DIFFERENT same-CalID tune (either VE table OR NextGen mask differs) MUST be rejected!
        byte[] otherTuneB = rom.clone();
        ByteBuffer.wrap(otherTuneB).order(ByteOrder.BIG_ENDIAN)
                .putFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (3 * 16 + 3) * 4, 118.0f);
        recalcInPlace(otherTuneB);
        assertThrows(IllegalStateException.class, () -> session.bakeIntoAtlasModRom(otherTuneB, prof));

        byte[] otherNgTune = rom.clone();
        ByteBuffer.wrap(otherNgTune).order(ByteOrder.BIG_ENDIAN)
                .putInt(prof.ngCfgBase + StiRttSession.NG_OFF_FEATURE_MASK, (1 << 4) | 1);
        recalcInPlace(otherNgTune);
        assertThrows(IllegalStateException.class, () -> session.bakeIntoAtlasModRom(otherNgTune, prof));

        // H6: Tampered ngCfgSize (808 -> 816) MUST be rejected before overwriting executable code!
        byte[] tamperedSize = rom.clone();
        ByteBuffer.wrap(tamperedSize).order(ByteOrder.BIG_ENDIAN).putInt(prof.codeBase + 27 * 4, 816);
        recalcInPlace(tamperedSize);
        assertThrows(IllegalArgumentException.class, () -> session.bakeIntoAtlasModRom(tamperedSize, prof));

        assertFalse(session.isTurboTwinRomEnabled(), "Optional Virtual Turbo Digital Twin must default OFF");
        session.setLiveVe(12, 14, 108.25f);
        session.setLiveSpark(9, 11, 6.25f);
        // L1: shiftLightRpm = 0.0f (disabled shift light) MUST be accepted and round-trip cleanly!
        session.setGhostHudRomConfig(true, StiRttSession.GhostHudPage.KNOCK_RETARD, 0.0f);
        // Enable P992 Preload, ID+X-Tau, and Cyl#4+LSPI while keeping optional Turbo Twin OFF!
        session.setPhysicsSuiteRomConfig(true, true, true, false, -3.2f);

        int updatedBlocks = session.bakeIntoAtlasModRom(rom, prof);
        assertTrue(updatedBlocks >= 1);
        assertTrue(StiChecksum.verify(rom).valid());

        assertEquals(72.5f, bb.getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (3 * 16 + 3) * 4), 1e-4f);
        assertEquals(108.25f, bb.getFloat(prof.cfgBase + StiRttSession.CFG_OFF_VE_TABLE + (12 * 16 + 14) * 4), 1e-4f);
        assertEquals(6.25f, bb.getFloat(prof.cfgBase + StiRttSession.CFG_OFF_FLEX_SPARK_TABLE + (9 * 16 + 11) * 4), 1e-4f);
        int bakedNgMask = bb.getInt(prof.ngCfgBase + StiRttSession.NG_OFF_FEATURE_MASK);
        assertNotEquals(0, bakedNgMask & (1 << 4), "Pre-existing PER_CYL_KNOCK bit must stay preserved!");
        assertNotEquals(0, bakedNgMask & StiRttSession.NG_MASK_GHOST_HUD);
        assertNotEquals(0, bakedNgMask & StiRttSession.NG_MASK_P992_PRELOAD);
        assertNotEquals(0, bakedNgMask & StiRttSession.NG_MASK_ID_XTAU_FUEL);
        assertNotEquals(0, bakedNgMask & StiRttSession.NG_MASK_CYL4_LSPI_SHIELD);
        assertEquals(0, bakedNgMask & StiRttSession.NG_MASK_TURBO_TWIN,
                "Optional Virtual Turbo Digital Twin must stay OFF when unchecked!");
        assertEquals(3, rom[prof.ngCfgBase + StiRttSession.NG_OFF_HUD_DEFAULT_PAGE] & 0xFF);
        assertEquals(0.0f, bb.getFloat(prof.ngCfgBase + StiRttSession.NG_OFF_HUD_SHIFT_RPM), 1e-4f);
        assertEquals(0.123f, bb.getFloat(prof.ngCfgBase + 564), 1e-6f);
        assertEquals(-3.2f, bb.getFloat(prof.ngCfgBase + StiRttSession.NG_OFF_CYL4_MAX_RETARD_DEG), 1e-4f);
    }

    @Test
    void ghostHudLiveCanB8CommandsAndRomConfigBakeWork() throws Exception {
        StiRttSession.InMemoryRttTransport ram = new StiRttSession.InMemoryRttTransport();
        StiRttSession session = new StiRttSession(ram);
        session.syncFromEcu();

        // Misaligned float write into CAN mailbox float region (12..76) MUST be rejected (H-05)
        assertThrows(IllegalArgumentException.class,
                () -> StiRttSession.CanB8Protocol.buildMailboxWriteRequest(
                        StiRttSession.CAN_MAILBOX_BASE + 13, new byte[]{0x7F, (byte) 0xC0}));

        // Select Ethanol % page -> toggle bit = 1 (0xC1), hud_cmd_pad=0x00, bb_clear_cmd at offset 76 untouched!
        byte cmd1 = session.sendGhostHudPageCommand(StiRttSession.GhostHudPage.ETHANOL_PCT);
        assertEquals((byte) 0xC1, cmd1);
        byte[] tail1 = ram.readRamBlock(StiRttSession.CAN_MAILBOX_BASE + StiRttSession.MB_OFF_HUD_CMD_PAD, 2);
        assertEquals(0x00, tail1[0] & 0xFF);
        assertEquals(0xC1, tail1[1] & 0xFF);

        // Re-sending identical page flips toggle bit (0x81) so edge-triggered ECU always sees it!
        byte cmd2 = session.sendGhostHudPageCommand(StiRttSession.GhostHudPage.ETHANOL_PCT);
        assertEquals((byte) 0x81, cmd2);

        // Cycle next -> WIDEBAND_LAMBDA (page 2)
        byte cmdNext = session.sendGhostHudNextPageCommand();
        assertEquals((byte) 0xCF, cmdNext);
        assertEquals(StiRttSession.GhostHudPage.WIDEBAND_LAMBDA, session.getSelectedHudPage());
    }

    private static void recalcInPlace(byte[] rom) throws IOException {
        byte[] updated = StiChecksum.update(rom).image();
        System.arraycopy(updated, 0, rom, 0, rom.length);
    }

    private static int parseHex(String json, String regex) {
        Matcher m = Pattern.compile(regex).matcher(json);
        assertTrue(m.find(), "Missing regex in atlasmod_layout.json: " + regex);
        return (int) Long.parseLong(m.group(1), 16);
    }

    private static int parseInt(String json, String regex) {
        Matcher m = Pattern.compile(regex).matcher(json);
        assertTrue(m.find(), "Missing regex in atlasmod_layout.json: " + regex);
        return Integer.parseInt(m.group(1));
    }
}
