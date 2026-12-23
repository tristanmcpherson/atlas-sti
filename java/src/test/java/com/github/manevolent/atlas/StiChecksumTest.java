package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class StiChecksumTest {
    private static byte[] syntheticProductionLayoutRom() {
        byte[] rom = new byte[StiChecksum.ROM_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(0x002000, 0x12345678);
        buf.putInt(0x0BB400, 0xCAFEBABE);
        for (int slot = 0; slot < StiChecksum.MAX_SLOTS; slot++) {
            int entry = StiChecksum.TABLE_OFFSET + slot * 12;
            if (slot < StiChecksum.EXPECTED_ACTIVE_RANGES.length) {
                buf.putInt(entry, StiChecksum.EXPECTED_ACTIVE_RANGES[slot][0]);
                buf.putInt(entry + 4, StiChecksum.EXPECTED_ACTIVE_RANGES[slot][1]);
                buf.putInt(entry + 8, 0);
            } else {
                buf.putInt(entry, 0);
                buf.putInt(entry + 4, 0);
                buf.putInt(entry + 8, StiChecksum.TARGET_SUM);
            }
        }
        buf.putInt(StiChecksum.TERMINATOR_OFFSET, 0xFFFFFFFF);
        return rom;
    }

    @Test
    void detectsInvalidFixesAndRecalculatesAll12BlocksCleanly() throws IOException {
        byte[] rom = syntheticProductionLayoutRom();
        StiChecksum.Report before = StiChecksum.verify(rom);
        assertEquals(12, before.activeBlocks());
        assertEquals(12, before.invalidBlocks());
        assertFalse(before.valid());

        StiChecksum.UpdateResult updated = StiChecksum.update(rom);
        assertEquals(12, updated.updatedBlocks());
        assertTrue(updated.report().valid());
        assertEquals(0, StiChecksum.verify(updated.image()).invalidBlocks());

        // Flip a byte inside both primary (0x002000..0x0FFAF7) and slot 1 (0x0BB400..0x0BBEFF)
        byte[] edited = updated.image().clone();
        edited[0x0BB404] ^= 0x01;
        StiChecksum.Report afterFlip = StiChecksum.verify(edited);
        assertEquals(2, afterFlip.invalidBlocks());

        StiChecksum.UpdateResult fixed = StiChecksum.update(edited);
        assertEquals(2, fixed.updatedBlocks());
        assertTrue(fixed.report().valid());
    }

    @Test
    void rejectsTruncatedTableCorruptedPlaceholdersBadRangesAndMissingTerminator() throws IOException {
        assertThrows(IOException.class, () -> StiChecksum.verify(new byte[1024]));
        assertThrows(IOException.class, () -> StiChecksum.verify(new byte[StiChecksum.ROM_SIZE]));

        byte[] valid = StiChecksum.update(syntheticProductionLayoutRom()).image();
        assertTrue(StiChecksum.verify(valid).valid());

        // H2: Overwriting slot 1 start with 0xFFFFFFFF (truncating table to 1 block) MUST fail!
        byte[] truncated = valid.clone();
        ByteBuffer.wrap(truncated).order(ByteOrder.BIG_ENDIAN).putInt(StiChecksum.TABLE_OFFSET + 12, 0xFFFFFFFF);
        assertThrows(IOException.class, () -> StiChecksum.verify(truncated));

        // Altered secondary range MUST fail
        byte[] alteredRange = valid.clone();
        ByteBuffer.wrap(alteredRange).order(ByteOrder.BIG_ENDIAN).putInt(StiChecksum.TABLE_OFFSET + 12, 0x0BB404);
        assertThrows(IOException.class, () -> StiChecksum.verify(alteredRange));

        // Corrupted empty placeholder slot (slot 12) MUST fail
        byte[] badPlaceholder = valid.clone();
        ByteBuffer.wrap(badPlaceholder).order(ByteOrder.BIG_ENDIAN).putInt(StiChecksum.TABLE_OFFSET + 12 * 12 + 8, 0);
        assertThrows(IOException.class, () -> StiChecksum.verify(badPlaceholder));

        // Missing terminator at 0x0FFC4C MUST fail
        byte[] badTerminator = valid.clone();
        ByteBuffer.wrap(badTerminator).order(ByteOrder.BIG_ENDIAN).putInt(StiChecksum.TERMINATOR_OFFSET, 0);
        assertThrows(IOException.class, () -> StiChecksum.verify(badTerminator));
    }
}
