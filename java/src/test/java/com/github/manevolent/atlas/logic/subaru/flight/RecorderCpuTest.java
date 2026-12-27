package com.github.manevolent.atlas.logic.subaru.flight;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

/** The complete capture digests are from firmware/atlasmod/tools/recorder/bench.py. */
class RecorderCpuTest {
    private static String sha(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    @Test
    void pressureCaptureMatchesCompiledRecorderThroughWrapAndRecovery() throws Exception {
        RecorderCpu cpu = new RecorderCpu();
        for (int i = 1; i <= 260; ++i) {
            int sag = Math.max(0, Math.min(35, Math.min(i - 183, 263 - i)));
            boolean alert = i >= 213 && i < 233;
            cpu.step(2550 + 11 * i, 130f + 0.5f * Math.min(245, i), 0.796875f + sag / 256f,
                    alert ? -4.5f : 0, 400 - 4 * sag, 0, alert ? 12 : i >= 233 ? 8 : 0,
                    alert ? 2 : 0, 1.75f);
            assertEquals(i == 260, cpu.frozen());
        }
        byte[] bytes = cpu.bytes();
        assertEquals("8559da06cc5638cc266a2c2b1697a259480509288ca6a6ad6a5f7e55fca0a74b", sha(bytes));
        ByteBuffer b = ByteBuffer.wrap(bytes);
        assertEquals(213, b.getInt(12));
        assertEquals(110, b.getInt(24 + 32 * b.getInt(16)));
        long steps = cpu.steps();
        assertTrue(steps > 260);
        cpu.step(0, 0, 0, 0, 0, -6, 0xffff);
        assertEquals(steps, cpu.steps());
        assertEquals(260, cpu.tick());
        assertArrayEquals(bytes, cpu.bytes());
        bytes[0] = 0;
        assertEquals('B', cpu.bytes()[0]);
    }

    @Test
    void exactFbkcThresholdTriggersBetweenFrames() throws Exception {
        RecorderCpu cpu = new RecorderCpu();
        for (int i = 1; i <= 220; ++i) {
            boolean knock = i >= 171 && i < 196;
            cpu.step(2950 + 9 * i, 140f + 0.5f * Math.min(180, i), 0.8125f,
                    i >= 171 ? -2 : 0, 394 + i % 7, knock ? -3 : 0, knock ? 0x20 : 0);
        }
        assertTrue(cpu.frozen());
        assertEquals("3f1bde5c74defc1753d1fbcaae1f08829548878c329bf1123afd82e3347d92c4", sha(cpu.bytes()));
    }

    @Test
    void pulseBeforeFirstFrameStillLatchesAndHeedsFixedCadence() throws Exception {
        RecorderCpu cpu = new RecorderCpu();
        for (int i = 1; i <= 50; ++i)
            cpu.step(4100, 240, 0.8125f, 0, 400, 0, i == 2 ? 0x10 : 0);
        assertTrue(cpu.frozen());
        assertEquals("93537a344e445c5383bfbcb7d6125bd92e6647a1694e7ac24ca17c3e3aae15b0", sha(cpu.bytes()));
    }

    @Test
    void persistentFpLatchAloneDoesNotTriggerOrDiscardHistory() throws Exception {
        RecorderCpu cpu = new RecorderCpu();
        for (int i = 1; i <= 200; ++i)
            cpu.step(4000, 180, 0.83f, 0, 402, -2.99f, 8);
        assertFalse(cpu.frozen());
        assertEquals(0, ByteBuffer.wrap(cpu.bytes()).getInt(8));
        // FP wins a simultaneous trigger. A new later trigger may not move the original tick.
        cpu.step(4000, 180, 0.83f, 0, 270, -5, 0xffff);
        for (int i = 202; i <= 250; ++i)
            cpu.step(3900, 130, 0.84f, 0, 390, -4, 0x1000);
        assertTrue(cpu.frozen());
        ByteBuffer b = ByteBuffer.wrap(cpu.bytes());
        assertEquals(2, b.getInt(8));
        assertEquals(201, b.getInt(12));
    }

    @Test
    void invalidInputsDoNotAdvanceTheTickOrExposeAFalseCapture() throws Exception {
        RecorderCpu cpu = new RecorderCpu();
        assertThrows(IllegalStateException.class, cpu::bytes);
        assertThrows(IOException.class, () -> cpu.step(5000, 100, Float.NaN, 0, 340, 0, 4));
        assertThrows(IOException.class, () -> cpu.step(5000, 100, 1, 0, 340, 0, 0x10000));
        assertThrows(IOException.class, () -> cpu.step(5000, 100, 1, 0, 340, -Float.MAX_VALUE, 0));
        assertEquals(0, cpu.tick());
        cpu.step(1550, 99, 1, 0, 398, 0, 0);
        assertEquals(1, cpu.tick());
        assertFalse(cpu.frozen());
    }
}
