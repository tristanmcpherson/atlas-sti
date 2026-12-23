package com.github.manevolent.atlas.logic.subaru;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Verifies and recalculates Subaru 32-bit Denso SH7058 ROM checksums.
 *
 * <p>The 1 MiB STI image stores up to 17 big-endian 12-byte entries starting at {@code 0x0FFB80}
 * (terminated by {@code 0xFFFFFFFF} at {@code 0x0FFC4C}). Each active entry holds
 * {@code (start, end, fix)} where the 32-bit unsigned word sum over {@code [start, end]}
 * plus {@code fix} must equal {@code 0x5AA5A55A} modulo 2^32.
 */
public final class StiChecksum {
    public static final int ROM_SIZE = 0x100000;
    public static final int TABLE_OFFSET = 0x0FFB80;
    public static final int MAX_SLOTS = 17;
    public static final int TARGET_SUM = 0x5AA5A55A;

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
            return !blocks.isEmpty() && invalidBlocks() == 0;
        }
    }

    public record UpdateResult(byte[] image, int updatedBlocks, Report report) {}

    private StiChecksum() {}

    public static Report verify(byte[] rom) throws IOException {
        if (rom == null || rom.length != ROM_SIZE) {
            throw new IOException("Expected a 1,048,576-byte SH7058 ROM image.");
        }
        ByteBuffer buf = ByteBuffer.wrap(rom).order(ByteOrder.BIG_ENDIAN);
        List<Block> blocks = new ArrayList<>();
        for (int slot = 0; slot < MAX_SLOTS; slot++) {
            int entryOffset = TABLE_OFFSET + slot * 12;
            int start = buf.getInt(entryOffset);
            int end = buf.getInt(entryOffset + 4);
            int storedFix = buf.getInt(entryOffset + 8);
            if (start == -1 || end == -1) {
                break;
            }
            if (start == 0 && end == 0) {
                if (storedFix != TARGET_SUM) {
                    throw new IOException(String.format(
                            "Unexpected empty checksum slot %d at 0x%06X (0x%08X).",
                            slot, entryOffset, storedFix));
                }
                continue;
            }
            if (start < 0 || end <= start || end >= TABLE_OFFSET
                    || (start & 3) != 0 || ((end + 1) & 3) != 0) {
                throw new IOException(String.format(
                        "Invalid checksum block %d at 0x%06X: 0x%06X..0x%06X.",
                        slot, entryOffset, start, end));
            }
            int wordSum = sumWords(buf, start, end);
            int expectedFix = TARGET_SUM - wordSum;
            blocks.add(new Block(slot, entryOffset, start, end, storedFix, expectedFix));
        }
        if (blocks.isEmpty()) {
            throw new IOException("No active SH7058 checksum blocks found at 0x0FFB80.");
        }
        Block first = blocks.getFirst();
        if (first.start() != 0x002000 || first.end() != 0x0FFAF7) {
            throw new IOException(String.format(
                    "Unexpected primary checksum range 0x%06X..0x%06X (expected 0x002000..0x0FFAF7).",
                    first.start(), first.end()));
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
            throw new IOException("SH7058 checksum verification failed after recalculation.");
        }
        return new UpdateResult(copy, updated, after);
    }

    private static int sumWords(ByteBuffer buf, int start, int end) {
        int sum = 0;
        for (int addr = start; addr <= end - 3; addr += 4) {
            sum += buf.getInt(addr);
        }
        return sum;
    }
}
