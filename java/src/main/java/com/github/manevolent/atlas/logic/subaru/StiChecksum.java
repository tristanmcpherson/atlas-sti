package com.github.manevolent.atlas.logic.subaru;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Verifies and recalculates Subaru 32-bit Denso SH7058 ROM checksums for 2013–2021 USDM STI ROMs.
 *
 * <p>All 15 cataloged USDM STI 1 MiB images share the exact 17-slot checksum table at
 * {@code 0x0FFB80..0x0FFC4B} followed by the {@code 0xFFFFFFFF} terminator at {@code 0x0FFC4C}:
 * 12 active {@code (start, end, fix)} blocks followed by 5 empty {@code (0, 0, 0x5AA5A55A)}
 * placeholders. For each active block, the 32-bit unsigned word sum over {@code [start, end]}
 * plus {@code fix} must equal {@code 0x5AA5A55A} modulo 2^32.
 */
public final class StiChecksum {
    public static final int ROM_SIZE = 0x100000;
    public static final int TABLE_OFFSET = 0x0FFB80;
    public static final int MAX_SLOTS = 17;
    public static final int TERMINATOR_OFFSET = TABLE_OFFSET + MAX_SLOTS * 12; // 0x0FFC4C
    public static final int TARGET_SUM = 0x5AA5A55A;

    /** Exact 12 active checksum ranges shared across all 15 cataloged 2013–2021 USDM STI ROMs. */
    private static final int[][] EXPECTED_ACTIVE_RANGES = {
            {0x002000, 0x0FFAF7},
            {0x0BB400, 0x0BBEFF},
            {0x0BBF00, 0x0BC9FF},
            {0x0BCA00, 0x0BD4FF},
            {0x0BD500, 0x0BDFFF},
            {0x0BE000, 0x0BEAFF},
            {0x0BEB00, 0x0BF5FF},
            {0x0F8900, 0x0F93FF},
            {0x0F9400, 0x0F9EFF},
            {0x0F9F00, 0x0FA9FF},
            {0x0FAA00, 0x0FB4FF},
            {0x0FB500, 0x0FBFFF}
    };

    public static int expectedActiveBlockCount() {
        return EXPECTED_ACTIVE_RANGES.length;
    }

    public static int[][] expectedActiveRanges() {
        int[][] copy = new int[EXPECTED_ACTIVE_RANGES.length][2];
        for (int i = 0; i < EXPECTED_ACTIVE_RANGES.length; i++) {
            copy[i][0] = EXPECTED_ACTIVE_RANGES[i][0];
            copy[i][1] = EXPECTED_ACTIVE_RANGES[i][1];
        }
        return copy;
    }

    public record Block(int index, int entryOffset, int start, int end, int storedFix, int expectedFix) {
        public boolean valid() {
            return storedFix == expectedFix;
        }
    }

    public record Report(List<Block> blocks) {
        public int activeBlocks() {
            return blocks.size();
        }

        public int invalidBlocks() {
            int count = 0;
            for (Block block : blocks) {
                if (!block.valid()) count++;
            }
            return count;
        }

        public boolean valid() {
            return blocks.size() == EXPECTED_ACTIVE_RANGES.length && invalidBlocks() == 0;
        }
    }

    public record UpdateResult(byte[] image, int updatedBlocks, Report report) {}

    private StiChecksum() {}

    public static Report verify(byte[] rom) throws IOException {
        if (rom == null || rom.length != ROM_SIZE) {
            throw new IOException("Expected a 1,048,576-byte SH7058 ROM image.");
        }
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        List<Block> blocks = new ArrayList<>(EXPECTED_ACTIVE_RANGES.length);
        for (int slot = 0; slot < MAX_SLOTS; slot++) {
            int entryOffset = TABLE_OFFSET + slot * 12;
            int start = buf.getInt(entryOffset);
            int end = buf.getInt(entryOffset + 4);
            int storedFix = buf.getInt(entryOffset + 8);

            if (slot < EXPECTED_ACTIVE_RANGES.length) {
                int expectedStart = EXPECTED_ACTIVE_RANGES[slot][0];
                int expectedEnd = EXPECTED_ACTIVE_RANGES[slot][1];
                if (start != expectedStart || end != expectedEnd) {
                    throw new IOException(String.format(
                            "Unexpected SH7058 checksum range in slot %d at 0x%06X: 0x%08X..0x%08X (expected 0x%06X..0x%06X).",
                            slot, entryOffset, start, end, expectedStart, expectedEnd));
                }
                int wordSum = sumWords(buf, start, end);
                int expectedFix = TARGET_SUM - wordSum;
                blocks.add(new Block(slot, entryOffset, start, end, storedFix, expectedFix));
            } else {
                if (start != 0 || end != 0 || storedFix != TARGET_SUM) {
                    throw new IOException(String.format(
                            "Unexpected SH7058 empty checksum placeholder in slot %d at 0x%06X: (0x%08X, 0x%08X, 0x%08X).",
                            slot, entryOffset, start, end, storedFix));
                }
            }
        }
        int terminator = buf.getInt(TERMINATOR_OFFSET);
        if (terminator != -1) {
            throw new IOException(String.format(
                    "Missing SH7058 checksum table terminator 0xFFFFFFFF at 0x%06X (found 0x%08X).",
                    TERMINATOR_OFFSET, terminator));
        }
        return new Report(List.copyOf(blocks));
    }

    public static UpdateResult update(byte[] rom) throws IOException {
        Report before = verify(rom);
        byte[] copy = rom.clone();
        ByteBuffer buf = ByteBuffer.wrap(copy).order(ByteOrder.BIG_ENDIAN);
        int updated = 0;
        for (Block block : before.blocks()) {
            if (!block.valid()) {
                buf.putInt(block.entryOffset() + 8, block.expectedFix());
                updated++;
            }
        }
        Report after = verify(copy);
        if (!after.valid()) {
            throw new IOException("SH7058 checksum recalculation failed verification.");
        }
        return new UpdateResult(copy, updated, after);
    }

    private static int sumWords(ByteBuffer buf, int start, int end) {
        int sum = 0;
        for (int pos = start; pos <= end; pos += 4) {
            sum += buf.getInt(pos);
        }
        return sum;
    }
}
