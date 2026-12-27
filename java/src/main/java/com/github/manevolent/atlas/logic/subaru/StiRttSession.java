package com.github.manevolent.atlas.logic.subaru;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32;

/**
 * Transactional Real-Time Tuning (RTT) engine for AtlasMod v2.1 on 32-bit Subaru SH7058 ECUs.
 *
 * <p>Addresses and struct offsets match the SH-2E ELF-generated {@code sti/atlasmod_layout.json}
 * placed inside provably unreferenced SH7058 SRAM ({@code 0xFFFF1300..0xFFFF1B23}, 2,084 bytes).
 * Live CAN writes use the bounded ECU-side {@code am_hook_can_b8} ({@code 0xB8} extended payload
 * {@code len >= 5}) with IEEE CRC-32 + revision conflict detection and NaN/Inf rejection.
 */
public final class StiRttSession {
    public static final int ATLASMOD_MAGIC = 0x414D4F44;      // 'AMOD'
    public static final int ATLASMOD_ABI_V21 = 0x00020100;    // v2.1
    public static final int RTT_MAGIC = 0x52545432;           // 'RTT2'

    public static final int CMD_COMMIT = 0x434D4954;          // 'CMIT'
    public static final int CMD_DISARM = 0x44495341;          // 'DISA'
    public static final int CMD_READ = 0x52454144;            // 'READ'

    /** Provably free SH7058 RAM window on AE5R100V & AE5R200V (exported from SH-2E ELF). */
    public static final int RTT_RAM_BASE = 0xFFFF1300;
    public static final int CAN_MAILBOX_BASE = 0xFFFF1B24;
    public static final int CAN_MAILBOX_BYTES = 80;
    public static final int CAN_MAILBOX_MAGIC = 0x43414E4D;    // 'CANM'
    public static final int MB_OFF_FLOAT_START = 12;
    public static final int MB_OFF_FLOAT_END = 76;
    public static final int MB_OFF_BB_CLEAR_CMD = 76;
    public static final int MB_OFF_HUD_CMD_PAD = 78;
    public static final int MB_OFF_HUD_CMD = 79;
    public static final int TELEMETRY_RAM_BASE = 0xFFFF1C8C;
    public static final int PHYSICS_RAM_BASE = 0xFFFF1F48;
    public static final int NG_MASK_AUTO_VE_LEARN = 1 << 2;
    public static final int NG_MASK_GHOST_HUD = 1 << 6;
    public static final int NG_MASK_P992_PRELOAD = 1 << 7;
    public static final int NG_MASK_ID_XTAU_FUEL = 1 << 8;
    public static final int NG_MASK_TURBO_TWIN = 1 << 9;       // Strictly optional (default OFF)
    public static final int NG_MASK_CYL4_LSPI_SHIELD = 1 << 10;
    public static final int NG_OFF_FEATURE_MASK = 8;
    public static final int NG_OFF_HUD_DEFAULT_PAGE = 492;
    public static final int NG_OFF_HUD_SHIFT_RPM = 496;
    public static final int NG_OFF_CYL4_MAX_RETARD_DEG = 752;
    public static final int EXPECTED_CFG_SIZE = 3916;
    public static final int EXPECTED_NG_CFG_SIZE = 808;

    /** Selectable Center-Dash MFD Digital Boost Screen pages for Stealth Ghost HUD. */
    public enum GhostHudPage {
        STOCK_BOOST(0, "Page 0: Stock Live Boost / Vacuum"),
        ETHANOL_PCT(1, "Page 1: Ethanol Content (E% / 10 -> +8.5 = E85)"),
        WIDEBAND_LAMBDA(2, "Page 2: Wideband Lambda (x10 -> +8.2 = 0.82 λ)"),
        KNOCK_RETARD(3, "Page 3: Total Knock Retard (FBKC + FLKC deg)"),
        DIFF_FUEL_PRESSURE(4, "Page 4: Diff Fuel Pressure (psi / 10 -> +5.8 = 58 psi)"),
        IAM_X10(5, "Page 5: Ignition Advance Multiplier (x10 -> +10.0 = 1.00)");

        public final int code;
        public final String label;

        GhostHudPage(int code, String label) {
            this.code = code;
            this.label = label;
        }

        public static GhostHudPage fromCode(int code) {
            for (GhostHudPage p : values()) {
                if (p.code == code) return p;
            }
            return STOCK_BOOST;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public static final int VE_ROWS = 16;
    public static final int VE_COLS = 16;
    public static final int SPARK_ROWS = 16;
    public static final int SPARK_COLS = 16;

    /* Exact big-endian struct offsets matching firmware/atlasmod/include/atlasmod_config.h (v2.1) */
    public static final int OFF_MAGIC = 0;
    public static final int OFF_ACTIVE_MASK = 4;
    public static final int OFF_REVISION = 8;
    public static final int OFF_PAYLOAD_CRC32 = 12;
    public static final int OFF_COMMIT_CMD = 16;
    public static final int OFF_BOOST_TRIM_KPA = 20;
    public static final int OFF_WGDC_TRIM_PCT = 24;
    public static final int OFF_TIMING_TRIM_DEG = 28;
    public static final int OFF_FUEL_TRIM_MULT = 32;
    public static final int OFF_VE_TABLE = 36;                // 16*16*4 = 1024 bytes
    public static final int OFF_FLEX_SPARK_TABLE = 1060;      // 16*16*4 = 1024 bytes
    public static final int RTT_TOTAL_BYTES = 2084;           // 0x824 bytes

    /* Verified ROM Config offsets matching atlasmod_layout.json */
    public static final int CFG_OFF_VE_TABLE = 172;
    public static final int CFG_OFF_FLEX_SPARK_TABLE = 1704;
    public static final int CAL_ID_ADDR = 0x002004;

    public static final int RTT_MASK_VE = 1 << 0;
    public static final int RTT_MASK_FLEX_SPARK = 1 << 1;
    public static final int RTT_MASK_TRIMS = 1 << 2;
    public static final int RTT_MASK_AUTOVE_ARMED = 1 << 3;

    /* Hard safety clamps matching firmware/atlasmod/src/atlasmod_rtt.c */
    public static final float BOOST_TRIM_MIN_KPA = -100.0f;
    public static final float BOOST_TRIM_MAX_KPA = 55.0f;
    public static final float WGDC_TRIM_MIN_PCT = -50.0f;
    public static final float WGDC_TRIM_MAX_PCT = 30.0f;
    public static final float TIMING_TRIM_MIN_DEG = -15.0f;
    public static final float TIMING_TRIM_MAX_DEG = 10.0f;
    public static final float FUEL_TRIM_MIN_MULT = 0.70f;
    public static final float FUEL_TRIM_MAX_MULT = 1.30f;

    public static final float[] DEFAULT_RPM_AXIS = {
            500, 750, 1000, 1500, 2000, 2500, 3000, 3500,
            4000, 4500, 5000, 5500, 6000, 6500, 7000, 7500
    };
    public static final float[] DEFAULT_MAP_KPA_AXIS = {
            20, 35, 50, 65, 80, 100, 125, 155,
            185, 215, 245, 275, 305, 335, 365, 400
    };
    public static final float[] DEFAULT_LOAD_AXIS = {
            0.2f, 0.4f, 0.6f, 0.8f, 1.0f, 1.2f, 1.4f, 1.6f,
            1.8f, 2.0f, 2.2f, 2.5f, 2.8f, 3.1f, 3.5f, 4.0f
    };

    /** Profile-bound ROM addresses (NEVER magic-scans ROM to prevent code overwrite!). */
    public enum RomProfile {
        AE5R100V("AE5R100V", 0x0B6348, 0x0F079C, 0x0F16E8),
        AE5R200V("AE5R200V", 0x0B6504, 0x0F0938, 0x0F1884);

        public final String calId;
        public final int codeBase;
        public final int cfgBase;
        public final int ngCfgBase;

        RomProfile(String calId, int codeBase, int cfgBase, int ngCfgBase) {
            this.calId = calId;
            this.codeBase = codeBase;
            this.cfgBase = cfgBase;
            this.ngCfgBase = ngCfgBase;
        }
    }

    /** Pluggable transport for reading/writing ECU RAM. */
    public interface RttTransport extends AutoCloseable {
        String transportName();
        boolean isSimulated();
        byte[] readRamBlock(int address32, int length) throws IOException;
        byte[] writeExtendedB8(int address32, byte[] data) throws IOException;
        @Override
        default void close() {}
    }

    /** Immutable snapshot of live RTT RAM state. */
    public record Snapshot(
            int magic,
            int activeMask,
            int revisionCounter,
            int payloadCrc32,
            float boostTrimKpa,
            float wgdcTrimPct,
            float timingTrimDeg,
            float fuelTrimMult,
            float[][] veTablePct,
            float[][] flexSparkDeg
    ) {
        public boolean isValid() {
            return magic == RTT_MAGIC;
        }
    }

    /** Summary of a transactional delta push operation (counting actual classic ISO-TP CAN frames!). */
    public record PushResult(
            int revisionCounter,
            int payloadCrc32,
            int veCellsWritten,
            int sparkCellsWritten,
            int transactions,
            int isoTpCanFrames
    ) {}

    /** Bounded CAN SSM2 0xB8 extended RTT framing helpers (matches am_hook_can_b8 in SH-2E firmware). */
    public static final class CanB8Protocol {
        public static final byte SVC_WRITE_EXT = (byte) 0xB8;
        public static final byte SVC_WRITE_EXT_RESP = (byte) 0xF8;
        public static final byte SVC_READ_ADDRS = (byte) 0xA8;
        public static final byte SVC_READ_ADDRS_RESP = (byte) 0xE8;

        private CanB8Protocol() {}

        /**
         * Builds a bounded CAN 0xB8 extended write payload: [0xB8, addr24(3B), data...].
         * Total payload after 0xB8 must be 5..128 bytes (distinguishing from stock 4-byte 0xB8 PID writes!).
         */
        public static byte[] buildWriteRequest(int address32, byte[] data) {
            validateRttWriteRange(address32, data.length);
            int payloadLen = 3 + data.length;
            if (payloadLen < 5 || payloadLen > 128) {
                throw new IllegalArgumentException("Extended CAN 0xB8 data must be 2..125 bytes (got " + data.length + ")");
            }
            int addr24 = address32 & 0xFFFFFF;
            byte[] out = new byte[1 + payloadLen];
            out[0] = SVC_WRITE_EXT;
            out[1] = (byte) ((addr24 >>> 16) & 0xFF);
            out[2] = (byte) ((addr24 >>> 8) & 0xFF);
            out[3] = (byte) (addr24 & 0xFF);
            System.arraycopy(data, 0, out, 4, data.length);
            return out;
        }

        /**
         * Builds a bounded CAN 0xB8 extended write targeting {@code AtlasModCanMailbox}
         * ({@code 0xFFFF1B24..0xFFFF1B73}), enforcing 4-byte float alignment on offsets {@code 12..76}.
         */
        public static byte[] buildMailboxWriteRequest(int address32, byte[] data) {
            validateCanMailboxRange(address32, data.length);
            int payloadLen = 3 + data.length;
            if (payloadLen < 5 || payloadLen > 128) {
                throw new IllegalArgumentException("Extended CAN 0xB8 mailbox write must be 2..125 bytes (got " + data.length + ")");
            }
            int off = address32 - CAN_MAILBOX_BASE;
            if (off < MB_OFF_FLOAT_END) {
                if ((address32 & 3) != 0 || (data.length & 3) != 0) {
                    throw new IllegalArgumentException("Misaligned CAN mailbox header/float write rejected (H-05/H4)");
                }
            }
            int addr24 = address32 & 0xFFFFFF;
            byte[] out = new byte[1 + payloadLen];
            out[0] = SVC_WRITE_EXT;
            out[1] = (byte) ((addr24 >>> 16) & 0xFF);
            out[2] = (byte) ((addr24 >>> 8) & 0xFF);
            out[3] = (byte) (addr24 & 0xFF);
            System.arraycopy(data, 0, out, 4, data.length);
            return out;
        }

        /** Counts actual classic 8-byte ISO-TP CAN frames required to carry a payload of {@code totalBytes}. */
        public static int countIsoTpFrames(int totalBytes) {
            if (totalBytes <= 7) return 1; // Single Frame (SF)
            int rem = totalBytes - 6;      // First Frame (FF) carries 6 bytes
            return 1 + (rem + 6) / 7;      // Consecutive Frames (CF) carry 7 bytes each
        }
    }

    /**
     * Offline / bench in-memory SH7058 RAM simulator enforcing the EXACT same rules as
     * {@code am_hook_can_b8} on silicon (bounds, NaN/Inf reject, active-table lock, CRC32 & revision check).
     */
    public static final class InMemoryRttTransport implements RttTransport {
        private final byte[] rttRam = new byte[RTT_TOTAL_BYTES];
        private final byte[] canMailboxRam = new byte[CAN_MAILBOX_BYTES];
        private int writeCount;
        private int totalIsoTpFrames;

        public InMemoryRttTransport() {
            initializeDefaults();
        }

        public void initializeDefaults() {
            Arrays.fill(canMailboxRam, (byte) 0);
            ByteBuffer.wrap(canMailboxRam).order(ByteOrder.BIG_ENDIAN).putInt(0, CAN_MAILBOX_MAGIC);
            ByteBuffer bb = ByteBuffer.wrap(rttRam).order(ByteOrder.BIG_ENDIAN);
            bb.putInt(OFF_MAGIC, RTT_MAGIC);
            bb.putInt(OFF_ACTIVE_MASK, 0);
            bb.putInt(OFF_REVISION, 0);
            bb.putInt(OFF_COMMIT_CMD, 0);
            bb.putFloat(OFF_BOOST_TRIM_KPA, 0.0f);
            bb.putFloat(OFF_WGDC_TRIM_PCT, 0.0f);
            bb.putFloat(OFF_TIMING_TRIM_DEG, 0.0f);
            bb.putFloat(OFF_FUEL_TRIM_MULT, 1.0f);
            for (int r = 0; r < VE_ROWS; r++) {
                for (int c = 0; c < VE_COLS; c++) {
                    float ve = 58.0f + c * 2.8f + ((r >= 5 && r <= 11) ? 6.0f : 0.0f);
                    bb.putFloat(OFF_VE_TABLE + (r * VE_COLS + c) * 4, ve);
                    float spk = (c >= 6 && r >= 4) ? 4.5f : 0.0f;
                    bb.putFloat(OFF_FLEX_SPARK_TABLE + (r * SPARK_COLS + c) * 4, spk);
                }
            }
            bb.putInt(OFF_PAYLOAD_CRC32, computePayloadCrc32(rttRam));
        }

        /** Seeds simulated ECU shadow RAM from a real AtlasMod ROM so pushes & bakes preserve target tables. */
        public void seedTablesFromRom(float[][] ve, float[][] spark) {
            ByteBuffer bb = ByteBuffer.wrap(rttRam).order(ByteOrder.BIG_ENDIAN);
            for (int r = 0; r < VE_ROWS; r++) {
                for (int c = 0; c < VE_COLS; c++) {
                    bb.putFloat(OFF_VE_TABLE + (r * VE_COLS + c) * 4, ve[r][c]);
                }
            }
            for (int r = 0; r < SPARK_ROWS; r++) {
                for (int c = 0; c < SPARK_COLS; c++) {
                    bb.putFloat(OFF_FLEX_SPARK_TABLE + (r * SPARK_COLS + c) * 4, spark[r][c]);
                }
            }
            bb.putInt(OFF_PAYLOAD_CRC32, computePayloadCrc32(rttRam));
        }

        /**
         * Simulates genuine SH-2E firmware Auto-VE cell learning ({@code atlasmod_nextgen.c:725-726}):
         * requires {@code RTT_MASK_VE | RTT_MASK_AUTOVE_ARMED}, updates the learned VE cell, increments
         * {@code revision_counter++}, and leaves {@code payload_crc32} equal to the last committed CRC!
         */
        public void simulateFirmwareAutoVeLearn(int row, int col, float learnedVePct) {
            validateVeCell(row, col, learnedVePct);
            ByteBuffer bb = ByteBuffer.wrap(rttRam).order(ByteOrder.BIG_ENDIAN);
            int mask = bb.getInt(OFF_ACTIVE_MASK);
            if ((mask & (RTT_MASK_VE | RTT_MASK_AUTOVE_ARMED)) != (RTT_MASK_VE | RTT_MASK_AUTOVE_ARMED)) {
                throw new IllegalStateException("Auto-VE firmware learning requires RTT_MASK_VE | RTT_MASK_AUTOVE_ARMED");
            }
            bb.putFloat(OFF_VE_TABLE + (row * VE_COLS + col) * 4, learnedVePct);
            bb.putInt(OFF_REVISION, bb.getInt(OFF_REVISION) + 1);
        }

        public int getWriteCount() { return writeCount; }
        public int getTotalIsoTpFrames() { return totalIsoTpFrames; }

        @Override
        public String transportName() {
            return "SIMULATION ONLY — In-Memory SH7058 RTT RAM (0xFFFF1300)";
        }

        @Override
        public boolean isSimulated() {
            return true;
        }

        @Override
        public byte[] readRamBlock(int address32, int length) {
            if (isInsideCanMailbox(address32, length)) {
                int off = address32 - CAN_MAILBOX_BASE;
                return Arrays.copyOfRange(canMailboxRam, off, off + length);
            }
            validateRttWriteRange(address32, length);
            int off = address32 - RTT_RAM_BASE;
            return Arrays.copyOfRange(rttRam, off, off + length);
        }

        @Override
        public byte[] writeExtendedB8(int address32, byte[] data) throws IOException {
            if (isInsideCanMailbox(address32, data.length)) {
                byte[] req = CanB8Protocol.buildMailboxWriteRequest(address32, data);
                totalIsoTpFrames += CanB8Protocol.countIsoTpFrames(req.length);
                int off = address32 - CAN_MAILBOX_BASE;
                int end = off + data.length;
                if (off < MB_OFF_FLOAT_END && end > MB_OFF_FLOAT_START) {
                    ByteBuffer db = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
                    for (int i = 0; i < data.length; i += 4) {
                        int a = off + i;
                        if (a >= MB_OFF_FLOAT_START && a + 4 <= MB_OFF_FLOAT_END && !Float.isFinite(db.getFloat(i))) {
                            throw new IOException("ECU NRC 0x31 non-finite mailbox float rejected");
                        }
                    }
                }
                System.arraycopy(data, 0, canMailboxRam, off, data.length);
                writeCount++;
                int seq = ByteBuffer.wrap(canMailboxRam).order(ByteOrder.BIG_ENDIAN).getInt(4);
                return ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
                        .put(CanB8Protocol.SVC_WRITE_EXT_RESP).put((byte) 0x00)
                        .putInt(seq).array();
            }
            byte[] req = CanB8Protocol.buildWriteRequest(address32, data);
            totalIsoTpFrames += CanB8Protocol.countIsoTpFrames(req.length);
            int off = address32 - RTT_RAM_BASE;
            ByteBuffer bb = ByteBuffer.wrap(rttRam).order(ByteOrder.BIG_ENDIAN);

            if (off == OFF_COMMIT_CMD) {
                ByteBuffer db = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
                int cmd = db.getInt(0);
                if (cmd == CMD_READ && data.length == 8) {
                    int rOff = Short.toUnsignedInt(db.getShort(4));
                    int rLen = Short.toUnsignedInt(db.getShort(6));
                    if (rLen == 0 || rLen > 64 || rOff + rLen > RTT_TOTAL_BYTES) {
                        throw new IOException("ECU NRC 0x31 invalid RTT read bounds");
                    }
                    byte[] out = new byte[2 + rLen];
                    out[0] = CanB8Protocol.SVC_WRITE_EXT_RESP;
                    out[1] = 0x00;
                    System.arraycopy(rttRam, rOff, out, 2, rLen);
                    return out;
                }
                if (cmd == CMD_DISARM && data.length == 4) {
                    bb.putInt(OFF_ACTIVE_MASK, 0);
                    int rev = bb.getInt(OFF_REVISION) + 1;
                    bb.putInt(OFF_REVISION, rev);
                    writeCount++;
                    return ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN)
                            .put(CanB8Protocol.SVC_WRITE_EXT_RESP).put((byte) 0x00)
                            .putInt(0).putInt(rev).array();
                }
                if (cmd == CMD_COMMIT && data.length == 16) {
                    int expRev = db.getInt(4);
                    int newMask = db.getInt(8) & (RTT_MASK_VE | RTT_MASK_FLEX_SPARK | RTT_MASK_TRIMS | RTT_MASK_AUTOVE_ARMED);
                    int expCrc = db.getInt(12);
                    int curRev = bb.getInt(OFF_REVISION);
                    int calcCrc = computePayloadCrc32(rttRam);
                    if (expRev != curRev || expCrc != calcCrc) {
                        throw new IOException(String.format(
                                "ECU NRC 0x72 commit rejected (rev exp=%d cur=%d, crc exp=0x%08X calc=0x%08X)",
                                expRev, curRev, expCrc, calcCrc));
                    }
                    validateActiveRttPayload(bb, newMask);
                    bb.putInt(OFF_PAYLOAD_CRC32, calcCrc);
                    bb.putInt(OFF_ACTIVE_MASK, newMask);
                    bb.putInt(OFF_REVISION, curRev + 1);
                    writeCount++;
                    return ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN)
                            .put(CanB8Protocol.SVC_WRITE_EXT_RESP).put((byte) 0x00)
                            .putInt(newMask).putInt(curRev + 1).array();
                }
                throw new IOException("ECU NRC 0x31 invalid RTT command");
            }

            if (off < OFF_BOOST_TRIM_KPA || (off & 3) != 0 || (data.length & 3) != 0) {
                throw new IOException("ECU NRC 0x31 misaligned or header-protected RTT write");
            }
            int activeMask = bb.getInt(OFF_ACTIVE_MASK);
            // C-04 fix: forbid ANY write (even 4 bytes) to trims/VE/Spark while that bit is active!
            if ((activeMask & RTT_MASK_TRIMS) != 0 && off < OFF_VE_TABLE) {
                throw new IOException("ECU NRC 0x22 refusing write to active trims (disarm first)");
            }
            if ((activeMask & RTT_MASK_VE) != 0 && off < OFF_FLEX_SPARK_TABLE && (off + data.length) > OFF_VE_TABLE) {
                throw new IOException("ECU NRC 0x22 refusing write to active VE table (disarm first)");
            }
            if ((activeMask & RTT_MASK_FLEX_SPARK) != 0 && (off + data.length) > OFF_FLEX_SPARK_TABLE) {
                throw new IOException("ECU NRC 0x22 refusing write to active Spark table (disarm first)");
            }
            ByteBuffer db = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
            for (int i = 0; i < data.length; i += 4) {
                float f = db.getFloat(i);
                if (!Float.isFinite(f)) {
                    throw new IOException("ECU NRC 0x31 non-finite float rejected");
                }
            }
            System.arraycopy(data, 0, rttRam, off, data.length);
            writeCount++;
            return ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
                    .put(CanB8Protocol.SVC_WRITE_EXT_RESP).put((byte) 0x00)
                    .putInt(bb.getInt(OFF_REVISION)).array();
        }

        private static void validateActiveRttPayload(ByteBuffer bb, int mask) throws IOException {
            if ((mask & RTT_MASK_TRIMS) != 0) {
                float bst = bb.getFloat(OFF_BOOST_TRIM_KPA);
                float wg = bb.getFloat(OFF_WGDC_TRIM_PCT);
                float spk = bb.getFloat(OFF_TIMING_TRIM_DEG);
                float fuel = bb.getFloat(OFF_FUEL_TRIM_MULT);
                if (!Float.isFinite(bst) || bst < BOOST_TRIM_MIN_KPA || bst > BOOST_TRIM_MAX_KPA ||
                        !Float.isFinite(wg) || wg < WGDC_TRIM_MIN_PCT || wg > WGDC_TRIM_MAX_PCT ||
                        !Float.isFinite(spk) || spk < TIMING_TRIM_MIN_DEG || spk > TIMING_TRIM_MAX_DEG ||
                        !Float.isFinite(fuel) || fuel < FUEL_TRIM_MIN_MULT || fuel > FUEL_TRIM_MAX_MULT) {
                    throw new IOException("ECU NRC 0x72 commit rejected: trims out of firmware bounds");
                }
            }
            if ((mask & RTT_MASK_VE) != 0) {
                for (int i = 0; i < VE_ROWS * VE_COLS; i++) {
                    float v = bb.getFloat(OFF_VE_TABLE + i * 4);
                    if (!Float.isFinite(v) || v < 25.0f || v > 165.0f) {
                        throw new IOException("ECU NRC 0x72 commit rejected: VE cell out of 25..165% bounds");
                    }
                }
            }
            if ((mask & RTT_MASK_FLEX_SPARK) != 0) {
                for (int i = 0; i < SPARK_ROWS * SPARK_COLS; i++) {
                    float s = bb.getFloat(OFF_FLEX_SPARK_TABLE + i * 4);
                    if (!Float.isFinite(s) || s < -15.0f || s > 15.0f) {
                        throw new IOException("ECU NRC 0x72 commit rejected: Flex Spark cell out of -15..+15 deg bounds");
                    }
                }
            }
        }
    }

    /** Hard address-range safety gate: NEVER allows writes outside AtlasModRttRam (0xFFFF1300..0xFFFF1B23). */
    public static void validateRttWriteRange(int address32, int length) {
        long start = Integer.toUnsignedLong(address32);
        long end = start + length;
        long min = Integer.toUnsignedLong(RTT_RAM_BASE);
        long max = min + RTT_TOTAL_BYTES;
        if (length <= 0 || start < min || end > max) {
            throw new IllegalArgumentException(String.format(
                    "Refusing RTT RAM access outside 0x%08X..0x%08X (got 0x%08X len=%d)",
                    RTT_RAM_BASE, RTT_RAM_BASE + RTT_TOTAL_BYTES - 1, address32, length));
        }
    }

    private static boolean isInsideCanMailbox(int address32, int length) {
        long start = Integer.toUnsignedLong(address32);
        long end = start + length;
        long min = Integer.toUnsignedLong(CAN_MAILBOX_BASE);
        long max = min + CAN_MAILBOX_BYTES;
        return length > 0 && start >= min && end <= max;
    }

    public static void validateCanMailboxRange(int address32, int length) {
        if (!isInsideCanMailbox(address32, length)) {
            throw new IllegalArgumentException(String.format(
                    "Refusing CAN mailbox access outside 0x%08X..0x%08X (got 0x%08X len=%d)",
                    CAN_MAILBOX_BASE, CAN_MAILBOX_BASE + CAN_MAILBOX_BYTES - 1, address32, length));
        }
    }

    public static int computePayloadCrc32(byte[] fullRttRam) {
        if (fullRttRam == null || fullRttRam.length < RTT_TOTAL_BYTES) {
            throw new IllegalArgumentException("Expected " + RTT_TOTAL_BYTES + " bytes");
        }
        CRC32 crc = new CRC32();
        crc.update(fullRttRam, OFF_BOOST_TRIM_KPA, RTT_TOTAL_BYTES - OFF_BOOST_TRIM_KPA);
        return (int) (crc.getValue() & 0xFFFFFFFFL);
    }

    private final RttTransport transport;
    private int activeMask;
    private int ecuActiveMask;
    private int revisionCounter;
    private float boostTrimKpa;
    private float wgdcTrimPct;
    private float timingTrimDeg;
    private float fuelTrimMult = 1.0f;

    private final float[][] romBaselineVe = new float[VE_ROWS][VE_COLS];
    private final float[][] confirmedEcuVe = new float[VE_ROWS][VE_COLS];
    private final float[][] baselineVe = new float[VE_ROWS][VE_COLS];
    private final float[][] liveVe = new float[VE_ROWS][VE_COLS];
    private final float[][] ecuVe = new float[VE_ROWS][VE_COLS];

    private final float[][] romBaselineSpark = new float[SPARK_ROWS][SPARK_COLS];
    private final float[][] confirmedEcuSpark = new float[SPARK_ROWS][SPARK_COLS];
    private final float[][] baselineSpark = new float[SPARK_ROWS][SPARK_COLS];
    private final float[][] liveSpark = new float[SPARK_ROWS][SPARK_COLS];
    private final float[][] ecuSpark = new float[SPARK_ROWS][SPARK_COLS];

    private final boolean[][] localPendingVe = new boolean[VE_ROWS][VE_COLS];
    private final boolean[][] localPendingSpark = new boolean[SPARK_ROWS][SPARK_COLS];
    private final boolean[][] romBakeDirtyVe = new boolean[VE_ROWS][VE_COLS];
    private final boolean[][] romBakeDirtySpark = new boolean[SPARK_ROWS][SPARK_COLS];
    private boolean ecuProvenanceBound;
    private boolean loadedRomAutoVeEnabled;
    private boolean hasConfirmedAutoVeCommit;
    private int confirmedEcuMask;
    private int confirmedEcuRevision;
    private int confirmedCommitCrc32;
    private float confirmedBoostTrimKpa;
    private float confirmedWgdcTrimPct;
    private float confirmedTimingTrimDeg;
    private float confirmedFuelTrimMult = 1.0f;
    private Path loadedSourceRomPath;

    private boolean romTablesLoaded;
    private String loadedRomCalId;
    private byte[] loadedRomSha256;
    private boolean hudCmdToggle;
    private GhostHudPage selectedHudPage = GhostHudPage.STOCK_BOOST;
    private boolean ghostHudRomEnabled;
    private float ghostHudShiftLightRpm = 6400.0f;
    private boolean p992PreloadRomEnabled;
    private boolean idXtauFuelRomEnabled;
    private boolean cyl4LspiShieldRomEnabled;
    private boolean turboTwinRomEnabled; // Optional: defaults OFF for turbos without published compressor map
    private float cyl4MaxRetardDeg = -2.8f;
    private boolean hudConfigDirty;
    private boolean physicsConfigDirty;

    public StiRttSession(RttTransport transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public RttTransport getTransport() { return transport; }
    public boolean isRomTablesLoaded() { return romTablesLoaded; }
    public boolean isEcuProvenanceBound() { return ecuProvenanceBound; }
    public String getLoadedRomCalId() { return loadedRomCalId; }

    public Snapshot syncFromEcu() throws IOException {
        byte[] raw = readCoherentRttSnapshot();
        Snapshot snap = decodeSnapshot(raw);
        if (!snap.isValid()) {
            throw new IOException(String.format(
                    "AtlasMod RTT magic mismatch at 0x%08X (got 0x%08X, expected 0x%08X).",
                    RTT_RAM_BASE, snap.magic(), RTT_MAGIC));
        }
        boolean incomingTrimsValid = isValidTrimSnapshot(snap);
        this.activeMask = snap.activeMask();
        this.ecuActiveMask = snap.activeMask();
        this.revisionCounter = snap.revisionCounter();
        if (incomingTrimsValid) {
            this.boostTrimKpa = snap.boostTrimKpa();
            this.wgdcTrimPct = snap.wgdcTrimPct();
            this.timingTrimDeg = snap.timingTrimDeg();
            this.fuelTrimMult = snap.fuelTrimMult();
        }
        copyGrid(snap.veTablePct(), ecuVe);
        copyGrid(snap.flexSparkDeg(), ecuSpark);
        if (!romTablesLoaded) {
            if (!incomingTrimsValid) {
                throw new IOException("Malformed non-finite or out-of-range RTT trim readback rejected.");
            }
            copyGrid(snap.veTablePct(), confirmedEcuVe);
            copyGrid(snap.flexSparkDeg(), confirmedEcuSpark);
            this.confirmedEcuMask = snap.activeMask();
            this.confirmedEcuRevision = snap.revisionCounter();
            this.confirmedCommitCrc32 = snap.payloadCrc32();
            this.confirmedBoostTrimKpa = snap.boostTrimKpa();
            this.confirmedWgdcTrimPct = snap.wgdcTrimPct();
            this.confirmedTimingTrimDeg = snap.timingTrimDeg();
            this.confirmedFuelTrimMult = snap.fuelTrimMult();
            for (int r = 0; r < VE_ROWS; r++) {
                for (int c = 0; c < VE_COLS; c++) {
                    baselineVe[r][c] = snap.veTablePct()[r][c];
                    if (!localPendingVe[r][c]) {
                        liveVe[r][c] = snap.veTablePct()[r][c];
                    }
                }
            }
            for (int r = 0; r < SPARK_ROWS; r++) {
                for (int c = 0; c < SPARK_COLS; c++) {
                    baselineSpark[r][c] = snap.flexSparkDeg()[r][c];
                    if (!localPendingSpark[r][c]) {
                        liveSpark[r][c] = snap.flexSparkDeg()[r][c];
                    }
                }
            }
        } else {
            /* M-08.1 + M-08.2 + L-01.1 + L-01.2 exact bit-level provenance & session-owned Auto-VE authorization:
             *  - Validates incoming trims for finiteness/bounds BEFORE adopting them; any malformed trim drops
             *    provenance immediately without polluting live session trims with NaN!
             *  - `hasConfirmedAutoVeCommit` is ONLY ever granted by THIS session's own confirmed `pushDeltaToEcu()`;
             *    an exact-grid sync preserves existing authorization across intervening unchanged polls (`M-08.2`)
             *    without recomputing post-learning payload CRC, and NEVER manufactures authorization from another
             *    session's external Auto-VE commit (`M-08.1`)! */
            boolean allVeMatchesConfirmed = incomingTrimsValid && gridsMatchExactFinite(snap.veTablePct(), confirmedEcuVe);
            boolean allSpkMatchesConfirmed = incomingTrimsValid && gridsMatchExactFinite(snap.flexSparkDeg(), confirmedEcuSpark);
            boolean trimsMatchConfirmed = incomingTrimsValid
                    && floatsMatchExactFinite(snap.boostTrimKpa(), confirmedBoostTrimKpa)
                    && floatsMatchExactFinite(snap.wgdcTrimPct(), confirmedWgdcTrimPct)
                    && floatsMatchExactFinite(snap.timingTrimDeg(), confirmedTimingTrimDeg)
                    && floatsMatchExactFinite(snap.fuelTrimMult(), confirmedFuelTrimMult);
            boolean incomingAutoVeArmed = (snap.activeMask() & (RTT_MASK_VE | RTT_MASK_AUTOVE_ARMED))
                    == (RTT_MASK_VE | RTT_MASK_AUTOVE_ARMED);
            int revDelta = snap.revisionCounter() - confirmedEcuRevision;
            boolean genuineAutoVeLearning = incomingTrimsValid
                    && ecuProvenanceBound
                    && loadedRomAutoVeEnabled
                    && hasConfirmedAutoVeCommit
                    && incomingAutoVeArmed
                    && snap.activeMask() == confirmedEcuMask
                    && snap.payloadCrc32() == confirmedCommitCrc32
                    && revDelta > 0
                    && allSpkMatchesConfirmed
                    && trimsMatchConfirmed
                    && gridAllValidVe(snap.veTablePct());

            if (allVeMatchesConfirmed && allSpkMatchesConfirmed) {
                boolean preserveOwnAutoVeAuth = ecuProvenanceBound
                        && hasConfirmedAutoVeCommit
                        && loadedRomAutoVeEnabled
                        && incomingAutoVeArmed
                        && snap.activeMask() == confirmedEcuMask
                        && snap.payloadCrc32() == confirmedCommitCrc32
                        && snap.revisionCounter() == confirmedEcuRevision
                        && trimsMatchConfirmed;
                ecuProvenanceBound = true;
                confirmedEcuMask = snap.activeMask();
                confirmedEcuRevision = snap.revisionCounter();
                confirmedCommitCrc32 = snap.payloadCrc32();
                confirmedBoostTrimKpa = snap.boostTrimKpa();
                confirmedWgdcTrimPct = snap.wgdcTrimPct();
                confirmedTimingTrimDeg = snap.timingTrimDeg();
                confirmedFuelTrimMult = snap.fuelTrimMult();
                hasConfirmedAutoVeCommit = preserveOwnAutoVeAuth;
            } else if (genuineAutoVeLearning) {
                ecuProvenanceBound = true;
                confirmedEcuRevision = snap.revisionCounter();
                for (int r = 0; r < VE_ROWS; r++) {
                    for (int c = 0; c < VE_COLS; c++) {
                        float snapVal = snap.veTablePct()[r][c];
                        confirmedEcuVe[r][c] = snapVal;
                        baselineVe[r][c] = snapVal;
                        if (!localPendingVe[r][c]) {
                            liveVe[r][c] = snapVal;
                            romBakeDirtyVe[r][c] = !floatsMatchExactFinite(liveVe[r][c], romBaselineVe[r][c]);
                        }
                    }
                }
            } else {
                ecuProvenanceBound = false;
                hasConfirmedAutoVeCommit = false;
            }
        }
        return snap;
    }

    public int getActiveMask() { return activeMask; }
    public int getRevisionCounter() { return revisionCounter; }
    public float getBoostTrimKpa() { return boostTrimKpa; }
    public float getWgdcTrimPct() { return wgdcTrimPct; }
    public float getTimingTrimDeg() { return timingTrimDeg; }
    public float getFuelTrimMult() { return fuelTrimMult; }

    public void setActiveMask(int mask) {
        this.activeMask = mask & (RTT_MASK_VE | RTT_MASK_FLEX_SPARK | RTT_MASK_TRIMS | RTT_MASK_AUTOVE_ARMED);
    }

    public void setTrims(float boostKpa, float wgdcPct, float timingDeg, float fuelMult) {
        this.boostTrimKpa = requireFiniteAndClamp("boostTrimKpa", boostKpa, BOOST_TRIM_MIN_KPA, BOOST_TRIM_MAX_KPA);
        this.wgdcTrimPct = requireFiniteAndClamp("wgdcTrimPct", wgdcPct, WGDC_TRIM_MIN_PCT, WGDC_TRIM_MAX_PCT);
        this.timingTrimDeg = requireFiniteAndClamp("timingTrimDeg", timingDeg, TIMING_TRIM_MIN_DEG, TIMING_TRIM_MAX_DEG);
        this.fuelTrimMult = requireFiniteAndClamp("fuelTrimMult", fuelMult, FUEL_TRIM_MIN_MULT, FUEL_TRIM_MAX_MULT);
    }

    public float getLiveVe(int r, int c) { return liveVe[r][c]; }
    public float getBaselineVe(int r, int c) { return baselineVe[r][c]; }
    public boolean isVeCellDirty(int r, int c) { return !floatsMatchExactFinite(liveVe[r][c], ecuVe[r][c]); }

    public void setLiveVe(int r, int c, float valPct) {
        liveVe[r][c] = requireFiniteAndClamp("vePct", valPct, 25.0f, 165.0f);
        localPendingVe[r][c] = !floatsMatchExactFinite(liveVe[r][c], confirmedEcuVe[r][c]);
        if (romTablesLoaded) {
            romBakeDirtyVe[r][c] = !floatsMatchExactFinite(liveVe[r][c], romBaselineVe[r][c]);
        }
    }

    public float getLiveSpark(int r, int c) { return liveSpark[r][c]; }
    public float getBaselineSpark(int r, int c) { return baselineSpark[r][c]; }
    public boolean isSparkCellDirty(int r, int c) { return !floatsMatchExactFinite(liveSpark[r][c], ecuSpark[r][c]); }

    public void setLiveSpark(int r, int c, float deg) {
        liveSpark[r][c] = requireFiniteAndClamp("flexSparkDeg", deg, -15.0f, 15.0f);
        localPendingSpark[r][c] = !floatsMatchExactFinite(liveSpark[r][c], confirmedEcuSpark[r][c]);
        if (romTablesLoaded) {
            romBakeDirtySpark[r][c] = !floatsMatchExactFinite(liveSpark[r][c], romBaselineSpark[r][c]);
        }
    }

    public GhostHudPage getSelectedHudPage() { return selectedHudPage; }
    public boolean isGhostHudRomEnabled() { return ghostHudRomEnabled; }
    public float getGhostHudShiftLightRpm() { return ghostHudShiftLightRpm; }

    public void setGhostHudRomConfig(boolean enabled, GhostHudPage defaultPage, float shiftLightRpm) {
        GhostHudPage validPage = Objects.requireNonNull(defaultPage, "defaultPage");
        float validRpm = requireFiniteAndClamp("ghostHudShiftLightRpm", shiftLightRpm, 0.0f, 8000.0f);
        this.ghostHudRomEnabled = enabled;
        this.selectedHudPage = validPage;
        this.ghostHudShiftLightRpm = validRpm;
        this.hudConfigDirty = true;
    }

    public boolean isP992PreloadRomEnabled() { return p992PreloadRomEnabled; }
    public boolean isIdXtauFuelRomEnabled() { return idXtauFuelRomEnabled; }
    public boolean isCyl4LspiShieldRomEnabled() { return cyl4LspiShieldRomEnabled; }
    public boolean isTurboTwinRomEnabled() { return turboTwinRomEnabled; }
    public float getCyl4MaxRetardDeg() { return cyl4MaxRetardDeg; }

    public void setPhysicsSuiteRomConfig(boolean p992Preload,
                                         boolean idXtauFuel,
                                         boolean cyl4LspiShield,
                                         boolean optionalTurboTwin,
                                         float cyl4MaxRetardDeg) {
        float validRetard = requireFiniteAndClamp("cyl4MaxRetardDeg", cyl4MaxRetardDeg, -8.0f, 0.0f);
        this.p992PreloadRomEnabled = p992Preload;
        this.idXtauFuelRomEnabled = idXtauFuel;
        this.cyl4LspiShieldRomEnabled = cyl4LspiShield;
        this.turboTwinRomEnabled = optionalTurboTwin;
        this.cyl4MaxRetardDeg = validRetard;
        this.physicsConfigDirty = true;
    }

    /**
     * Sends a single-frame CAN 0xB8 Ghost HUD page-select command ({@code 0x80 | toggle | page})
     * to {@code AtlasModCanMailbox.hud_cmd_pad..hud_cmd} ({@code 0xFFFF1B72..0xFFFF1B73})
     * without touching {@code bb_clear_cmd} at offset {@code 76} (M3 fix).
     */
    public byte sendGhostHudPageCommand(GhostHudPage page) throws IOException {
        Objects.requireNonNull(page, "page");
        hudCmdToggle = !hudCmdToggle;
        byte cmd = (byte) (0x80 | (hudCmdToggle ? 0x40 : 0x00) | (page.code & 0x0F));
        byte[] resp = transport.writeExtendedB8(CAN_MAILBOX_BASE + MB_OFF_HUD_CMD_PAD, new byte[]{0x00, cmd});
        verifyPositiveB8(resp);
        this.selectedHudPage = page;
        return cmd;
    }

    /** Cycles to the next Ghost HUD MFD page ({@code op = 0x0F}) over CAN 0xB8. */
    public byte sendGhostHudNextPageCommand() throws IOException {
        hudCmdToggle = !hudCmdToggle;
        byte cmd = (byte) (0x80 | (hudCmdToggle ? 0x40 : 0x00) | 0x0F);
        byte[] resp = transport.writeExtendedB8(CAN_MAILBOX_BASE + MB_OFF_HUD_CMD_PAD, new byte[]{0x00, cmd});
        verifyPositiveB8(resp);
        this.selectedHudPage = GhostHudPage.fromCode((this.selectedHudPage.code + 1) % GhostHudPage.values().length);
        return cmd;
    }

    /**
     * Transactional delta push (H9 fixed!):
     *  1. If any active table has multi-cell edits, disarms first so ECU never reads half-written tables.
     *  2. Pushes dirty VE/Spark cells and marks them clean ONLY AFTER transport succeeds.
     *  3. Pushes global trims.
     *  4. Sends AM_RTT_CMD_COMMIT with expected revision + full IEEE CRC-32; ECU activates atomically!
     */
    public PushResult pushDeltaToEcu() throws IOException {
        int txns = 0;
        int canFrames = 0;
        int veDirtyCount = countDirty(liveVe, ecuVe);
        int spkDirtyCount = countDirty(liveSpark, ecuSpark);

        // C-04 fix: if ECU currently has ANY active RTT bit set, disarm first before writing!
        if (ecuActiveMask != 0) {
            int desiredMask = this.activeMask;
            disarmRevertToFlash();
            txns++;
            canFrames += CanB8Protocol.countIsoTpFrames(8);
            this.activeMask = desiredMask;
        }

        int[] veRes = pushGridDeltas(OFF_VE_TABLE, liveVe, ecuVe);
        int veWritten = veRes[0];
        txns += veRes[1];
        canFrames += veRes[2];

        int[] spkRes = pushGridDeltas(OFF_FLEX_SPARK_TABLE, liveSpark, ecuSpark);
        int sparkWritten = spkRes[0];
        txns += spkRes[1];
        canFrames += spkRes[2];

        // Write trims (16 bytes -> 1 extended 0xB8 transaction)
        ByteBuffer trims = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN);
        trims.putFloat(boostTrimKpa);
        trims.putFloat(wgdcTrimPct);
        trims.putFloat(timingTrimDeg);
        trims.putFloat(fuelTrimMult);
        byte[] trimResp = transport.writeExtendedB8(RTT_RAM_BASE + OFF_BOOST_TRIM_KPA, trims.array());
        verifyPositiveB8(trimResp);
        txns++;
        canFrames += CanB8Protocol.countIsoTpFrames(4 + 16);

        // Compute exact IEEE CRC-32 over committed ECU shadow state and send transactional COMMIT!
        int crc = computePayloadCrc32(serializeCurrentEcuShadow());
        ByteBuffer commit = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN);
        commit.putInt(CMD_COMMIT);
        commit.putInt(revisionCounter);
        commit.putInt(activeMask);
        commit.putInt(crc);
        byte[] commitResp = transport.writeExtendedB8(RTT_RAM_BASE + OFF_COMMIT_CMD, commit.array());
        verifyPositiveB8(commitResp);
        txns++;
        canFrames += CanB8Protocol.countIsoTpFrames(4 + 16);

        // H-07 fix: REQUIRE full 10-byte commit confirmation [0xF8, 0x00, mask:4, rev:4] matching expected state!
        if (commitResp.length < 10) {
            throw new IOException("Truncated CAN 0xB8 commit response (expected 10 bytes, got " + commitResp.length + ")");
        }
        ByteBuffer rb = ByteBuffer.wrap(commitResp).order(ByteOrder.BIG_ENDIAN);
        int confirmedMask = rb.getInt(2);
        int confirmedRev = rb.getInt(6);
        if (confirmedRev != this.revisionCounter + 1 || confirmedMask != this.activeMask) {
            throw new IOException(String.format(
                    "Commit confirmation mismatch: expected rev=%d mask=0x%X, got rev=%d mask=0x%X",
                    this.revisionCounter + 1, this.activeMask, confirmedRev, confirmedMask));
        }
        this.activeMask = confirmedMask;
        this.ecuActiveMask = confirmedMask;
        this.revisionCounter = confirmedRev;
        this.confirmedEcuMask = confirmedMask;
        this.confirmedEcuRevision = confirmedRev;
        this.confirmedCommitCrc32 = crc;
        this.confirmedBoostTrimKpa = boostTrimKpa;
        this.confirmedWgdcTrimPct = wgdcTrimPct;
        this.confirmedTimingTrimDeg = timingTrimDeg;
        this.confirmedFuelTrimMult = fuelTrimMult;
        copyGrid(ecuVe, confirmedEcuVe);
        copyGrid(ecuSpark, confirmedEcuSpark);
        clearDirtyFlags(localPendingVe);
        clearDirtyFlags(localPendingSpark);
        if (this.romTablesLoaded) {
            this.ecuProvenanceBound = true;
            this.hasConfirmedAutoVeCommit = this.loadedRomAutoVeEnabled
                    && (confirmedMask & (RTT_MASK_VE | RTT_MASK_AUTOVE_ARMED))
                            == (RTT_MASK_VE | RTT_MASK_AUTOVE_ARMED);
        }

        return new PushResult(revisionCounter, crc, veWritten, sparkWritten, txns, canFrames);
    }

    /** Sends transactional DISARM command and confirms active_mask == 0 in ECU response & readback! */
    public void disarmRevertToFlash() throws IOException {
        byte[] cmd = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(CMD_DISARM).array();
        byte[] resp = transport.writeExtendedB8(RTT_RAM_BASE + OFF_COMMIT_CMD, cmd);
        verifyPositiveB8(resp);
        // Confirm active_mask == 0 on readback (never trust bare ACK alone!)
        byte[] hdr = transport.readRamBlock(RTT_RAM_BASE, 12);
        ByteBuffer hb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN);
        int confirmedMask = hb.getInt(OFF_ACTIVE_MASK);
        if (confirmedMask != 0) {
            throw new IOException("RTT disarm failed readback verification: active_mask=0x"
                    + Integer.toHexString(confirmedMask));
        }
        this.activeMask = 0;
        this.ecuActiveMask = 0;
        this.revisionCounter = hb.getInt(OFF_REVISION);
        this.confirmedEcuMask = 0;
        this.confirmedEcuRevision = this.revisionCounter;
        this.hasConfirmedAutoVeCommit = false;
    }

    /**
     * Transactional ROM loader (H8, H9, M4, M5 fixed!):
     *  - Validates incoming SH7058 checksums, base config size (3916 B), NextGen header (808 B),
     *    all 256 VE cells, all 256 Spark cells, and NextGen scalars into temporaries BEFORE mutating
     *    any live session state!
     *  - Binds session to exact 1 MiB SHA-256 digest of the loaded source ROM.
     */
    public void loadTablesFromAtlasModRom(byte[] romBytes, RomProfile profile) {
        validateAtlasModRom(romBytes, profile);
        ByteBuffer bb = ByteBuffer.wrap(romBytes).order(ByteOrder.BIG_ENDIAN);
        int veOff = profile.cfgBase + CFG_OFF_VE_TABLE;
        int flexSpkOff = profile.cfgBase + CFG_OFF_FLEX_SPARK_TABLE;
        float[][] ve = new float[VE_ROWS][VE_COLS];
        float[][] spk = new float[SPARK_ROWS][SPARK_COLS];
        for (int r = 0; r < VE_ROWS; r++) {
            for (int c = 0; c < VE_COLS; c++) {
                float v = bb.getFloat(veOff + (r * VE_COLS + c) * 4);
                validateVeCell(r, c, v);
                ve[r][c] = v;
            }
        }
        for (int r = 0; r < SPARK_ROWS; r++) {
            for (int c = 0; c < SPARK_COLS; c++) {
                float s = bb.getFloat(flexSpkOff + (r * SPARK_COLS + c) * 4);
                validateSparkCell(r, c, s);
                spk[r][c] = s;
            }
        }
        int ngCfgAddr = bb.getInt(profile.codeBase + 18 * 4);
        int ngMask = bb.getInt(ngCfgAddr + NG_OFF_FEATURE_MASK);
        int rawPage = romBytes[ngCfgAddr + NG_OFF_HUD_DEFAULT_PAGE] & 0xFF;
        if (rawPage >= GhostHudPage.values().length) {
            throw new IllegalArgumentException("Invalid Ghost HUD default page in ROM: " + rawPage);
        }
        float shiftRpm = bb.getFloat(ngCfgAddr + NG_OFF_HUD_SHIFT_RPM);
        if (!Float.isFinite(shiftRpm) || shiftRpm < 0.0f || shiftRpm > 8000.0f) {
            throw new IllegalArgumentException("Invalid Ghost HUD shiftLightRpm in ROM: " + shiftRpm);
        }
        float cyl4Ret = bb.getFloat(ngCfgAddr + NG_OFF_CYL4_MAX_RETARD_DEG);
        if (!Float.isFinite(cyl4Ret) || cyl4Ret < -8.0f || cyl4Ret > 0.0f) {
            throw new IllegalArgumentException("Invalid Cyl #4 max thermal retard in ROM: " + cyl4Ret);
        }
        byte[] digest = sha256(romBytes);

        /* All validations succeeded — commit atomically to session state (M5 + M-03)!
         * romBaselineVe / romBaselineSpark remain immutable across syncFromEcu() calls! */
        copyGrid(ve, romBaselineVe);
        copyGrid(ve, confirmedEcuVe);
        copyGrid(ve, baselineVe);
        copyGrid(ve, liveVe);
        copyGrid(spk, romBaselineSpark);
        copyGrid(spk, confirmedEcuSpark);
        copyGrid(spk, baselineSpark);
        copyGrid(spk, liveSpark);
        clearDirtyFlags(localPendingVe);
        clearDirtyFlags(localPendingSpark);
        clearDirtyFlags(romBakeDirtyVe);
        clearDirtyFlags(romBakeDirtySpark);
        this.loadedRomAutoVeEnabled = (ngMask & NG_MASK_AUTO_VE_LEARN) != 0;
        this.hasConfirmedAutoVeCommit = false;
        if (transport instanceof InMemoryRttTransport mem) {
            mem.seedTablesFromRom(ve, spk);
            copyGrid(ve, ecuVe);
            copyGrid(spk, ecuSpark);
            byte[] hdr = mem.readRamBlock(RTT_RAM_BASE, 36);
            ByteBuffer hb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN);
            this.confirmedEcuMask = hb.getInt(OFF_ACTIVE_MASK);
            this.confirmedEcuRevision = hb.getInt(OFF_REVISION);
            this.confirmedCommitCrc32 = hb.getInt(OFF_PAYLOAD_CRC32);
            this.confirmedBoostTrimKpa = hb.getFloat(OFF_BOOST_TRIM_KPA);
            this.confirmedWgdcTrimPct = hb.getFloat(OFF_WGDC_TRIM_PCT);
            this.confirmedTimingTrimDeg = hb.getFloat(OFF_TIMING_TRIM_DEG);
            this.confirmedFuelTrimMult = hb.getFloat(OFF_FUEL_TRIM_MULT);
            this.ecuProvenanceBound = true;
        } else {
            this.confirmedEcuMask = 0;
            this.confirmedEcuRevision = 0;
            this.confirmedCommitCrc32 = 0;
            this.confirmedBoostTrimKpa = 0.0f;
            this.confirmedWgdcTrimPct = 0.0f;
            this.confirmedTimingTrimDeg = 0.0f;
            this.confirmedFuelTrimMult = 1.0f;
            this.ecuProvenanceBound = false;
        }
        this.loadedSourceRomPath = null;
        this.ghostHudRomEnabled = (ngMask & NG_MASK_GHOST_HUD) != 0;
        this.p992PreloadRomEnabled = (ngMask & NG_MASK_P992_PRELOAD) != 0;
        this.idXtauFuelRomEnabled = (ngMask & NG_MASK_ID_XTAU_FUEL) != 0;
        this.turboTwinRomEnabled = (ngMask & NG_MASK_TURBO_TWIN) != 0;
        this.cyl4LspiShieldRomEnabled = (ngMask & NG_MASK_CYL4_LSPI_SHIELD) != 0;
        this.selectedHudPage = GhostHudPage.fromCode(rawPage);
        this.ghostHudShiftLightRpm = shiftRpm;
        this.cyl4MaxRetardDeg = cyl4Ret;
        this.hudConfigDirty = false;
        this.physicsConfigDirty = false;
        this.loadedRomSha256 = digest;
        this.romTablesLoaded = true;
        this.loadedRomCalId = profile.calId;
    }

    private static void validateVeCell(int r, int c, float v) {
        if (!Float.isFinite(v) || v < 25.0f || v > 165.0f) {
            throw new IllegalArgumentException(String.format(
                    "Invalid VE cell [%d][%d]=%s (expected finite 25.0..165.0%%)", r, c, v));
        }
    }

    private static void validateSparkCell(int r, int c, float s) {
        if (!Float.isFinite(s) || s < -15.0f || s > 15.0f) {
            throw new IllegalArgumentException(String.format(
                    "Invalid Flex Spark cell [%d][%d]=%s (expected finite -15.0..+15.0 deg)", r, c, s));
        }
    }

    private static void validateNextGenCfgHeader(ByteBuffer bb, RomProfile profile, int ngCfgAddr, int ngCfgSize) {
        /* H6 + L-02 fix: require exact profile-pinned ngCfgBase and exact 808-byte layout so executable code
         * placed immediately after AtlasModNextGenConfig in CAL_CAVE can NEVER be overwritten! */
        if (ngCfgAddr != profile.ngCfgBase || ngCfgSize != EXPECTED_NG_CFG_SIZE) {
            throw new IllegalArgumentException(String.format(
                    "NextGen config layout mismatch for %s: expected addr=0x%06X size=%d, got addr=0x%06X size=%d",
                    profile.calId, profile.ngCfgBase, EXPECTED_NG_CFG_SIZE, ngCfgAddr, ngCfgSize));
        }
        int ngMagic = bb.getInt(ngCfgAddr);
        int ngAbi = bb.getInt(ngCfgAddr + 4);
        if (ngMagic != CAN_MAILBOX_MAGIC || ngAbi != ATLASMOD_ABI_V21) {
            throw new IllegalArgumentException(String.format(
                    "Invalid AtlasModNextGenConfig header at 0x%06X (magic=0x%08X abi=0x%08X)",
                    ngCfgAddr, ngMagic, ngAbi));
        }
    }

    private static void validateAtlasModRom(byte[] romBytes, RomProfile profile) {
        Objects.requireNonNull(profile, "profile");
        if (romBytes == null || romBytes.length != StiSdFlexPatch.ROM_SIZE) {
            throw new IllegalArgumentException("Expected 1 MiB STI ROM image.");
        }
        String foundCalId = new String(romBytes, CAL_ID_ADDR, 8, StandardCharsets.US_ASCII);
        if (!profile.calId.equals(foundCalId)) {
            throw new IllegalArgumentException(String.format(
                    "ROM calibration ID mismatch at 0x%06X: expected '%s', got '%s'.",
                    CAL_ID_ADDR, profile.calId, foundCalId));
        }
        /* H9 fix: verify incoming SH7058 ROM checksums BEFORE accepting or baking so unrelated ROM
         * corruption can NEVER be silently laundered into a checksum-valid output! */
        final StiChecksum.Report incomingChk;
        try {
            incomingChk = StiChecksum.verify(romBytes);
        } catch (IOException e) {
            throw new IllegalArgumentException("Incoming STI ROM failed SH7058 checksum table inspection: " + e.getMessage(), e);
        }
        if (!incomingChk.valid()) {
            throw new IllegalArgumentException("Incoming STI ROM failed SH7058 checksum verification: "
                    + incomingChk.invalidBlocks() + " invalid block(s).");
        }
        ByteBuffer bb = ByteBuffer.wrap(romBytes).order(ByteOrder.BIG_ENDIAN);
        int hdrMagic = bb.getInt(profile.codeBase);
        int hdrAbi = bb.getInt(profile.codeBase + 4);
        int hdrCfgAddr = bb.getInt(profile.codeBase + 8);
        int hdrCfgSize = bb.getInt(profile.codeBase + 26 * 4);
        int ngCfgAddr = bb.getInt(profile.codeBase + 18 * 4);
        int ngCfgSize = bb.getInt(profile.codeBase + 27 * 4);
        if (hdrMagic != ATLASMOD_MAGIC || hdrAbi != ATLASMOD_ABI_V21 ||
                hdrCfgAddr != profile.cfgBase || hdrCfgSize != EXPECTED_CFG_SIZE) {
            throw new IllegalArgumentException(String.format(
                    "ROM at 0x%06X is not a valid AtlasMod v2.1 %s image (magic=0x%08X abi=0x%08X cfg=0x%06X size=%d).",
                    profile.codeBase, profile.calId, hdrMagic, hdrAbi, hdrCfgAddr, hdrCfgSize));
        }
        int cfgMagic = bb.getInt(profile.cfgBase);
        int cfgAbi = bb.getInt(profile.cfgBase + 4);
        if (cfgMagic != ATLASMOD_MAGIC || cfgAbi != ATLASMOD_ABI_V21) {
            throw new IllegalArgumentException(String.format(
                    "Invalid AtlasModConfig header at 0x%06X (magic=0x%08X abi=0x%08X).",
                    profile.cfgBase, cfgMagic, cfgAbi));
        }
        /* M4 fix: unconditionally require valid profile-pinned NextGen config header (reject 0/0 bypass!) */
        validateNextGenCfgHeader(bb, profile, ngCfgAddr, ngCfgSize);
    }

    /** Case-insensitive `_baked.bin` output filename generator (M-04 fix: `TUNE.BIN` -> `TUNE_baked.bin`). */
    public static File suggestBakedOutputFile(File sourceFile) {
        Objects.requireNonNull(sourceFile, "sourceFile");
        String name = sourceFile.getName();
        String base = name.replaceFirst("(?i)\\.(bin|rom|hex)$", "");
        if (base.isEmpty()) base = name;
        return new File(sourceFile.getParentFile(), base + "_baked.bin");
    }

    public void setLoadedSourceRomPath(Path sourceRomPath) {
        this.loadedSourceRomPath = (sourceRomPath != null) ? sourceRomPath.toAbsolutePath().normalize() : null;
    }

    public Path getLoadedSourceRomPath() {
        return loadedSourceRomPath;
    }

    /** Guards BOTH the selected bake input path AND the originally loaded source ROM path (M-04 + M-09 fix). */
    public void ensureSafeBakeOutputPath(Path selectedBakeInputPath, Path targetOutputPath) throws IOException {
        ensureDistinctOutputPath(selectedBakeInputPath, targetOutputPath);
        if (loadedSourceRomPath != null) {
            ensureDistinctOutputPath(loadedSourceRomPath, targetOutputPath);
        }
    }

    private static void clearDirtyFlags(boolean[][] flags) {
        for (boolean[] row : flags) {
            Arrays.fill(row, false);
        }
    }

    private static boolean isValidTrimSnapshot(Snapshot snap) {
        return Float.isFinite(snap.boostTrimKpa())
                && snap.boostTrimKpa() >= BOOST_TRIM_MIN_KPA && snap.boostTrimKpa() <= BOOST_TRIM_MAX_KPA
                && Float.isFinite(snap.wgdcTrimPct())
                && snap.wgdcTrimPct() >= WGDC_TRIM_MIN_PCT && snap.wgdcTrimPct() <= WGDC_TRIM_MAX_PCT
                && Float.isFinite(snap.timingTrimDeg())
                && snap.timingTrimDeg() >= TIMING_TRIM_MIN_DEG && snap.timingTrimDeg() <= TIMING_TRIM_MAX_DEG
                && Float.isFinite(snap.fuelTrimMult())
                && snap.fuelTrimMult() >= FUEL_TRIM_MIN_MULT && snap.fuelTrimMult() <= FUEL_TRIM_MAX_MULT;
    }

    private static boolean floatsMatchExactFinite(float a, float b) {
        return Float.isFinite(a) && Float.isFinite(b)
                && Float.floatToRawIntBits(a) == Float.floatToRawIntBits(b);
    }

    private static boolean gridsMatchExactFinite(float[][] a, float[][] b) {
        for (int r = 0; r < a.length; r++) {
            for (int c = 0; c < a[r].length; c++) {
                if (!floatsMatchExactFinite(a[r][c], b[r][c])) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean gridAllValidVe(float[][] ve) {
        for (int r = 0; r < ve.length; r++) {
            for (int c = 0; c < ve[r].length; c++) {
                float v = ve[r][c];
                if (!Float.isFinite(v) || v < 25.0f || v > 165.0f) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Prevents overwriting the loaded source ROM image in place during Save Baked ROM (M-04 fix). */
    public static void ensureDistinctOutputPath(Path sourcePath, Path targetPath) throws IOException {
        Objects.requireNonNull(sourcePath, "sourcePath");
        Objects.requireNonNull(targetPath, "targetPath");
        Path normSrc = sourcePath.toAbsolutePath().normalize();
        Path normDst = targetPath.toAbsolutePath().normalize();
        if (normSrc.equals(normDst) || (Files.exists(normSrc) && Files.exists(normDst) && Files.isSameFile(normSrc, normDst))) {
            throw new IllegalArgumentException(
                    "Refusing to overwrite the source ROM file in place; save the baked ROM to a distinct filename.");
        }
    }

    /**
     * Source-bound, transactional ROM baking (H8, H9, M4, M5, M-02, M-03 fixed!):
     *  - Unconditionally requires a loaded source ROM across ALL transports (simulated & hardware)!
     *  - Requires incoming checksum validity + exact 1 MiB SHA-256 match against loaded source ROM!
     *  - Diffs against immutable romBaselineVe / romBaselineSpark so syncFromEcu() never drops pushed edits!
     */
    public int bakeIntoAtlasModRom(byte[] romBytes, RomProfile profile) throws IOException {
        validateAtlasModRom(romBytes, profile);
        if (!romTablesLoaded) {
            throw new IllegalStateException(
                    "Refusing to bake tables into ROM without a loaded source ROM baseline: load tables from this exact AtlasMod v2.1 ROM first.");
        }
        if (!profile.calId.equals(loadedRomCalId)) {
            throw new IllegalArgumentException(String.format(
                    "Loaded ROM tables belong to '%s' and cannot be baked into '%s'.",
                    loadedRomCalId, profile.calId));
        }
        if (loadedRomSha256 == null || !Arrays.equals(sha256(romBytes), loadedRomSha256)) {
            throw new IllegalStateException(
                    "Target ROM differs from loaded source ROM image; load tables from this exact ROM first.");
        }
        byte[] staged = romBytes.clone();
        ByteBuffer bb = ByteBuffer.wrap(staged).order(ByteOrder.BIG_ENDIAN);
        int ngCfgAddr = bb.getInt(profile.codeBase + 18 * 4);
        int veOff = profile.cfgBase + CFG_OFF_VE_TABLE;
        int flexSpkOff = profile.cfgBase + CFG_OFF_FLEX_SPARK_TABLE;

        for (int r = 0; r < VE_ROWS; r++) {
            for (int c = 0; c < VE_COLS; c++) {
                validateVeCell(r, c, bb.getFloat(veOff + (r * VE_COLS + c) * 4));
                validateVeCell(r, c, liveVe[r][c]);
            }
        }
        for (int r = 0; r < SPARK_ROWS; r++) {
            for (int c = 0; c < SPARK_COLS; c++) {
                validateSparkCell(r, c, bb.getFloat(flexSpkOff + (r * SPARK_COLS + c) * 4));
                validateSparkCell(r, c, liveSpark[r][c]);
            }
        }

        for (int r = 0; r < VE_ROWS; r++) {
            for (int c = 0; c < VE_COLS; c++) {
                if (romBakeDirtyVe[r][c] && !floatsMatchExactFinite(liveVe[r][c], romBaselineVe[r][c])) {
                    bb.putFloat(veOff + (r * VE_COLS + c) * 4, liveVe[r][c]);
                }
            }
        }
        for (int r = 0; r < SPARK_ROWS; r++) {
            for (int c = 0; c < SPARK_COLS; c++) {
                if (romBakeDirtySpark[r][c] && !floatsMatchExactFinite(liveSpark[r][c], romBaselineSpark[r][c])) {
                    bb.putFloat(flexSpkOff + (r * SPARK_COLS + c) * 4, liveSpark[r][c]);
                }
            }
        }

        int ngMask = bb.getInt(ngCfgAddr + NG_OFF_FEATURE_MASK);
        if (hudConfigDirty) {
            ngMask = setBit(ngMask, NG_MASK_GHOST_HUD, ghostHudRomEnabled);
            staged[ngCfgAddr + NG_OFF_HUD_DEFAULT_PAGE] = (byte) (selectedHudPage.code & 0xFF);
            bb.putFloat(ngCfgAddr + NG_OFF_HUD_SHIFT_RPM, ghostHudShiftLightRpm);
        }
        if (physicsConfigDirty) {
            ngMask = setBit(ngMask, NG_MASK_P992_PRELOAD, p992PreloadRomEnabled);
            ngMask = setBit(ngMask, NG_MASK_ID_XTAU_FUEL, idXtauFuelRomEnabled);
            ngMask = setBit(ngMask, NG_MASK_TURBO_TWIN, turboTwinRomEnabled);
            ngMask = setBit(ngMask, NG_MASK_CYL4_LSPI_SHIELD, cyl4LspiShieldRomEnabled);
            bb.putFloat(ngCfgAddr + NG_OFF_CYL4_MAX_RETARD_DEG, cyl4MaxRetardDeg);
        }
        if (hudConfigDirty || physicsConfigDirty) {
            bb.putInt(ngCfgAddr + NG_OFF_FEATURE_MASK, ngMask);
        }

        StiChecksum.UpdateResult res = StiChecksum.update(staged);
        System.arraycopy(res.image(), 0, romBytes, 0, romBytes.length);
        return res.updatedBlocks();
    }

    private int[] pushGridDeltas(int tableOffset, float[][] live, float[][] ecu) throws IOException {
        int rows = live.length;
        int cols = live[0].length;
        int totalCells = rows * cols;
        int writtenCells = 0;
        int txns = 0;
        int canFrames = 0;

        int i = 0;
        while (i < totalCells) {
            int r = i / cols, c = i % cols;
            if (floatsMatchExactFinite(live[r][c], ecu[r][c])) {
                i++;
                continue;
            }
            // Coalesce up to 16 contiguous dirty floats (64 bytes <= 125 B extended 0xB8 limit)
            List<Float> run = new ArrayList<>(16);
            int startIdx = i;
            int scan = i;
            while (scan < totalCells && run.size() < 16) {
                int rr = scan / cols, cc = scan % cols;
                if (floatsMatchExactFinite(live[rr][cc], ecu[rr][cc])) break;
                run.add(live[rr][cc]);
                scan++;
            }
            ByteBuffer chunk = ByteBuffer.allocate(run.size() * 4).order(ByteOrder.BIG_ENDIAN);
            for (float f : run) chunk.putFloat(f);
            byte[] resp = transport.writeExtendedB8(RTT_RAM_BASE + tableOffset + startIdx * 4, chunk.array());
            verifyPositiveB8(resp);

            // H9 fix #1: Mark cells clean ONLY AFTER transport write succeeds!
            for (int k = 0; k < run.size(); k++) {
                int idx = startIdx + k;
                ecu[idx / cols][idx % cols] = run.get(k);
            }
            writtenCells += run.size();
            txns++;
            canFrames += CanB8Protocol.countIsoTpFrames(4 + run.size() * 4);
            i = scan;
        }
        return new int[]{writtenCells, txns, canFrames};
    }

    private byte[] serializeCurrentEcuShadow() {
        byte[] buf = new byte[RTT_TOTAL_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN);
        bb.putInt(OFF_MAGIC, RTT_MAGIC);
        bb.putInt(OFF_ACTIVE_MASK, activeMask);
        bb.putInt(OFF_REVISION, revisionCounter);
        bb.putFloat(OFF_BOOST_TRIM_KPA, boostTrimKpa);
        bb.putFloat(OFF_WGDC_TRIM_PCT, wgdcTrimPct);
        bb.putFloat(OFF_TIMING_TRIM_DEG, timingTrimDeg);
        bb.putFloat(OFF_FUEL_TRIM_MULT, fuelTrimMult);
        for (int r = 0; r < VE_ROWS; r++) {
            for (int c = 0; c < VE_COLS; c++) {
                bb.putFloat(OFF_VE_TABLE + (r * VE_COLS + c) * 4, ecuVe[r][c]);
            }
        }
        for (int r = 0; r < SPARK_ROWS; r++) {
            for (int c = 0; c < SPARK_COLS; c++) {
                bb.putFloat(OFF_FLEX_SPARK_TABLE + (r * SPARK_COLS + c) * 4, ecuSpark[r][c]);
            }
        }
        return buf;
    }

    private static void verifyPositiveB8(byte[] resp) throws IOException {
        if (resp == null || resp.length < 2 || resp[0] != CanB8Protocol.SVC_WRITE_EXT_RESP || resp[1] != 0x00) {
            throw new IOException("ECU declined CAN 0xB8 RTT write (resp=" +
                    (resp == null ? "null" : Arrays.toString(resp)) + ")");
        }
    }

    private byte[] readCoherentRttSnapshot() throws IOException {
        for (int attempt = 0; attempt < 3; attempt++) {
            byte[] h1 = transport.readRamBlock(RTT_RAM_BASE, 16);
            byte[] body = readChunked(RTT_RAM_BASE, RTT_TOTAL_BYTES);
            byte[] h2 = transport.readRamBlock(RTT_RAM_BASE, 16);
            boolean bodyMatchesH1 = true;
            for (int i = 0; i < 16; i++) {
                if (h1[i] != body[i] || h1[i] != h2[i]) {
                    bodyMatchesH1 = false;
                    break;
                }
            }
            if (bodyMatchesH1) {
                return body;
            }
        }
        throw new IOException("Concurrent ECU RTT header mutation persisted across 3 readback attempts.");
    }

    private byte[] readChunked(int baseAddr, int totalLen) throws IOException {
        byte[] out = new byte[totalLen];
        int off = 0;
        while (off < totalLen) {
            int n = Math.min(64, totalLen - off);
            byte[] part = transport.readRamBlock(baseAddr + off, n);
            System.arraycopy(part, 0, out, off, n);
            off += n;
        }
        return out;
    }

    public static Snapshot decodeSnapshot(byte[] raw) {
        if (raw == null || raw.length < RTT_TOTAL_BYTES) {
            throw new IllegalArgumentException("Expected " + RTT_TOTAL_BYTES + " bytes for AtlasModRttRam.");
        }
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        int magic = bb.getInt(OFF_MAGIC);
        int mask = bb.getInt(OFF_ACTIVE_MASK);
        int rev = bb.getInt(OFF_REVISION);
        int crc = bb.getInt(OFF_PAYLOAD_CRC32);
        float bst = bb.getFloat(OFF_BOOST_TRIM_KPA);
        float wg = bb.getFloat(OFF_WGDC_TRIM_PCT);
        float spk = bb.getFloat(OFF_TIMING_TRIM_DEG);
        float fuel = bb.getFloat(OFF_FUEL_TRIM_MULT);

        float[][] ve = new float[VE_ROWS][VE_COLS];
        for (int r = 0; r < VE_ROWS; r++) {
            for (int c = 0; c < VE_COLS; c++) {
                ve[r][c] = bb.getFloat(OFF_VE_TABLE + (r * VE_COLS + c) * 4);
            }
        }
        float[][] flexSpk = new float[SPARK_ROWS][SPARK_COLS];
        for (int r = 0; r < SPARK_ROWS; r++) {
            for (int c = 0; c < SPARK_COLS; c++) {
                flexSpk[r][c] = bb.getFloat(OFF_FLEX_SPARK_TABLE + (r * SPARK_COLS + c) * 4);
            }
        }
        return new Snapshot(magic, mask, rev, crc, bst, wg, spk, fuel, ve, flexSpk);
    }

    private static int countDirty(float[][] live, float[][] ecu) {
        int n = 0;
        for (int r = 0; r < live.length; r++) {
            for (int c = 0; c < live[0].length; c++) {
                if (!floatsMatchExactFinite(live[r][c], ecu[r][c])) n++;
            }
        }
        return n;
    }

    private static void copyGrid(float[][] src, float[][] dst) {
        for (int r = 0; r < src.length; r++) {
            System.arraycopy(src[r], 0, dst[r], 0, src[r].length);
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Missing SHA-256 MessageDigest", ex);
        }
    }

    private static int setBit(int mask, int bit, boolean enabled) {
        return enabled ? (mask | bit) : (mask & ~bit);
    }

    private static float requireFiniteAndClamp(String name, float v, float lo, float hi) {
        if (!Float.isFinite(v)) {
            throw new IllegalArgumentException("Non-finite RTT value rejected for " + name + ": " + v);
        }
        return Math.max(lo, Math.min(hi, v));
    }
}
