package com.github.manevolent.atlas.logic.subaru.flight;

import com.github.manevolent.atlas.logic.subaru.Sh2eEmulator;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Runs the existing AtlasMod v2.1 recorder in a blank SH-2E address space.
 * One input represents one nominal 100 Hz post-arbitration tick. The caller
 * owns signal interpretation, fault derivation and sampling. No OEM ROM,
 * vehicle I/O, actuator logic or tune is loaded by this class.
 *
 * Source and reproducible payload build: firmware/atlasmod/tools/recorder.
 */
public final class RecorderCpu {
    public static final int TICK_HZ = 100;
    public static final int SIZE = 536;
    public static final String CODE_SHA256 =
            "e5e18f1bf4f8c8bf0ab38f63d4c478b066c5468bc877675c91e73280f31bb696";
    private static final String RESOURCE = "/sti/recorder/v21.hex.txt";
    private static final int ENTRY = 0x10000;
    private static final int INPUT = 0xFFFF1000, BOX = 0xFFFF2000, STATE = 0xFFFF3000;
    private static final int MAGIC = 0x42424F58;

    private final Sh2eEmulator cpu;
    private long tick;
    private boolean failed;

    public RecorderCpu() throws IOException {
        byte[] code;
        try (InputStream in = RecorderCpu.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IOException("Missing AtlasMod recorder program");
            String hex = new String(in.readNBytes(20_000), StandardCharsets.US_ASCII);
            code = HexFormat.of().parseHex(hex.replace("\r", "").replace("\n", ""));
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(code);
            if (in.read() != -1 || !HexFormat.of().formatHex(digest).equals(CODE_SHA256))
                throw new IOException("AtlasMod recorder program checksum mismatch");
        } catch (IllegalArgumentException | NoSuchAlgorithmException e) {
            throw new IOException("Cannot verify the AtlasMod recorder program", e);
        }
        byte[] image = new byte[Sh2eEmulator.ROM_SIZE];
        System.arraycopy(code, 0, image, ENTRY, code.length);
        cpu = new Sh2eEmulator(image);
    }

    /**
     * Emulate the recorder with no mode override and no wheel slip. A frozen
     * capture holds its original bytes, including the original trigger tick.
     */
    public void step(float rpm, float mapKpa, float lambda, float timingDelta,
                     float diffKpa, float fbkc, int faultBits) throws IOException {
        step(rpm, mapKpa, lambda, timingDelta, diffKpa, fbkc, faultBits, 0, 0f);
    }

    public void step(float rpm, float mapKpa, float lambda, float timingDelta, float diffKpa,
                     float fbkc, int faultBits, int activeMode, float slipPct) throws IOException {
        if (failed) throw new IOException("Recorder execution failed. Start a new recording.");
        if (frozen()) return;
        if (!Float.isFinite(rpm) || rpm < 0 || rpm > 12000 ||
                !valid(mapKpa) || !valid(lambda) || !valid(timingDelta) ||
                !valid(diffKpa) || !valid(fbkc) || !valid(slipPct) ||
                (faultBits & ~0xffff) != 0 || activeMode < 0 || activeMode > 10)
            throw new IOException("Invalid recorder input at tick " + (tick + 1));
        try {
            cpu.writeU32(INPUT, (int) (tick + 1));
            cpu.writeF32(INPUT + 4, rpm);
            cpu.writeF32(INPUT + 8, mapKpa);
            cpu.writeF32(INPUT + 12, lambda);
            cpu.writeF32(INPUT + 16, timingDelta);
            cpu.writeF32(INPUT + 20, diffKpa);
            cpu.writeF32(INPUT + 24, fbkc);
            cpu.writeU32(INPUT + 28, faultBits);
            cpu.writeF32(INPUT + 32, slipPct);
            cpu.writeU8(INPUT + 36, activeMode);
            cpu.setR(4, INPUT);
            cpu.setR(5, BOX);
            cpu.setR(6, STATE);
            cpu.setR(7, tick == 0 ? 1 : 0);
            Sh2eEmulator.CallReport call = cpu.call(ENTRY, 20_000, true);
            if (!call.clobberedRegs().isEmpty() || cpu.readU32(BOX) != MAGIC ||
                    (call.r0() & ~1) != 0 || call.r0() != cpu.readU32(BOX + 4) ||
                    (cpu.readU32(BOX + 16) & ~15) != 0) {
                failed = true;
                throw new IOException("AtlasMod recorder ABI check failed at tick " + (tick + 1));
            }
            ++tick;
        } catch (Sh2eEmulator.EmuFault e) {
            failed = true;
            throw new IOException("AtlasMod recorder stopped at tick " + (tick + 1), e);
        }
    }

    // Same range as am_is_finite, including its exclusion of sentinel magnitudes.
    private static boolean valid(float value) { return Math.abs(value) < 1e20f; }

    public long tick() { return tick; }
    public long steps() { return cpu.totalSteps(); }
    public boolean frozen() { return !failed && cpu.readU32(BOX + 4) == 1; }

    /** Copy the raw big-endian RAM structure, without reordering or synthesizing frames. */
    public byte[] bytes() {
        if (failed || tick == 0) throw new IllegalStateException("No valid AtlasMod recorder state");
        byte[] result = new byte[SIZE];
        for (int i = 0; i < result.length; ++i) result[i] = (byte) cpu.readU8(BOX + i);
        return result;
    }
}
