package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class StiChecksumTest {
    private static byte[] syntheticRom() {
        byte[] rom = new byte[StiChecksum.ROM_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        // Write some sample payload words inside primary and calibration ranges
        buf.putInt(0x002000, 0x12345678);
        buf.putInt(0x0BB400, 0xCAFEBABE);
        // Slot 0: primary range 0x002000..0x0FFAF7
        buf.putInt(StiChecksum.TABLE_OFFSET, 0x002000);
        buf.putInt(StiChecksum.TABLE_OFFSET + 4, 0x0FFAF7);
        // Slot 1: calibration block 0x0BB400..0x0BBEFF
        buf.putInt(StiChecksum.TABLE_OFFSET + 12, 0x0BB400);
        buf.putInt(StiChecksum.TABLE_OFFSET + 16, 0x0BBEFF);
        // Remaining 15 empty slots with TARGET_SUM
        for (int slot = 2; slot < StiChecksum.MAX_SLOTS; slot++) {
            buf.putInt(StiChecksum.TABLE_OFFSET + slot * 12 + 8, StiChecksum.TARGET_SUM);
        }
        buf.putInt(StiChecksum.TABLE_OFFSET + StiChecksum.MAX_SLOTS * 12, 0xFFFFFFFF);
        return rom;
    }

    @Test
    void detectsInvalidFixesAndRecalculatesCleanly() throws IOException {
        byte[] rom = syntheticRom();
        StiChecksum.Report before = StiChecksum.verify(rom);
        assertEquals(2, before.activeBlocks());
        assertEquals(2, before.invalidBlocks());
        assertFalse(before.valid());

        StiChecksum.UpdateResult updated = StiChecksum.update(rom);
        assertEquals(2, updated.updatedBlocks());
        assertTrue(updated.report().valid());
        assertEquals(0, StiChecksum.verify(updated.image()).invalidBlocks());

        // Flip a byte inside both ranges -> both blocks become invalid
        byte[] edited = updated.image().clone();
        edited[0x0BB404] ^= 0x01;
        StiChecksum.Report afterFlip = StiChecksum.verify(edited);
        assertEquals(2, afterFlip.invalidBlocks());

        // Recalculate again -> valid
        StiChecksum.UpdateResult fixed = StiChecksum.update(edited);
        assertEquals(2, fixed.updatedBlocks());
        assertTrue(fixed.report().valid());
    }

    @Test
    void rejectsWrongLengthAndBadTableRanges() {
        assertThrows(IOException.class, () -> StiChecksum.verify(new byte[1024]));
        byte[] bad = new byte[StiChecksum.ROM_SIZE];
        assertThrows(IOException.class, () -> StiChecksum.verify(bad));
    }
}
