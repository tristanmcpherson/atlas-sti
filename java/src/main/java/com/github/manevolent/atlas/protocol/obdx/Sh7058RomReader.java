package com.github.manevolent.atlas.protocol.obdx;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Read-only Subaru 32-bit Denso SH7058 CAN ROM dumper ({@code 0x000000..0x0FFFFF}, 1,048,576 bytes).
 *
 * <p>Uses strictly read-only SSM2 Read Block requests ({@code A0 00 <addr3> <len-1>}) over ISO-TP
 * {@code 7E0 -> 7E8}. No write, flash, erase, or bootloader upload services are ever transmitted.
 *
 * <p>Note: Stock Subaru SH7058 runtime firmware rejects unprivileged flash reads over CAN with an
 * ISO-TP Negative Response (typically NRC {@code 0x11}, {@code 0x22}, or {@code 0x31}) unless a
 * bench/CAN read kernel is already running on {@code 7E0 -> 7E8}. This reader probes block 0 first
 * and surfaces a clear diagnostic message when the ECU declines unprivileged flash access.
 */
public final class Sh7058RomReader {
    public static final int ROM_SIZE = StiChecksum.ROM_SIZE;
    public static final int DEFAULT_BLOCK_SIZE = 128;

    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(int bytesRead, int totalBytes);
    }

    public record DumpResult(
            Path outputPath,
            String calibrationId,
            int bytesRead,
            boolean checksumValid,
            int activeChecksumBlocks,
            int invalidChecksumBlocks,
            String sha256,
            long elapsedMs
    ) {}

    private final CanIsoTpTransport transport;
    private final int blockSize;
    private final int blockTimeoutMs;

    public Sh7058RomReader(CanIsoTpTransport transport) {
        this(transport, DEFAULT_BLOCK_SIZE, 3000);
    }

    public Sh7058RomReader(CanIsoTpTransport transport, int blockSize, int blockTimeoutMs) {
        this.transport = Objects.requireNonNull(transport, "transport");
        if (blockSize < 1 || blockSize > 256) {
            throw new IllegalArgumentException("SSM2 A0 block size must be 1..256 bytes, got: " + blockSize);
        }
        this.blockSize = blockSize;
        this.blockTimeoutMs = Math.max(500, blockTimeoutMs);
    }

    /** Reads all 1,048,576 bytes ({@code 0x000000..0x0FFFFF}) via read-only {@code A0 00} block reads. */
    public byte[] readRom(ProgressListener progress) throws IOException {
        byte[] rom = new byte[ROM_SIZE];
        int offset = 0;
        while (offset < ROM_SIZE) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("ROM dump cancelled at 0x" + Integer.toHexString(offset));
            }
            int chunk = Math.min(blockSize, ROM_SIZE - offset);
            byte[] block = readBlock(offset, chunk);
            System.arraycopy(block, 0, rom, offset, chunk);
            offset += chunk;
            if (progress != null) {
                progress.onProgress(offset, ROM_SIZE);
            }
        }
        return rom;
    }

    /** Reads a single {@code 1..256}-byte block from {@code address} via {@code A0 00 <addr3> <len-1>}. */
    public byte[] readBlock(int address, int length) throws IOException {
        if (address < 0 || length < 1 || length > 256 || address + length > ROM_SIZE) {
            throw new IOException(String.format("Invalid SH7058 read block 0x%06X+%d.", address, length));
        }
        byte[] req = new byte[]{
                (byte) 0xA0,
                0x00,
                (byte) ((address >>> 16) & 0xFF),
                (byte) ((address >>> 8) & 0xFF),
                (byte) (address & 0xFF),
                (byte) ((length - 1) & 0xFF)
        };
        byte[] resp = transport.transactIsoTp(
                CanIsoTpTransport.ECU_TX_ID, CanIsoTpTransport.ECU_RX_ID, req, blockTimeoutMs);
        if (resp == null || resp.length == 0) {
            throw new IOException(String.format("Empty response reading ROM block at 0x%06X.", address));
        }
        int sid = resp[0] & 0xFF;
        if (sid == 0x7F && resp.length >= 3) {
            int nrc = resp[2] & 0xFF;
            if (address == 0) {
                throw new IOException(String.format(
                        "ECU rejected unprivileged ROM read at 0x000000 (NRC 0x%02X). "
                                + "Stock SH7058 firmware blocks direct CAN flash reads unless a bench/CAN read kernel is active on 7E0/7E8.",
                        nrc));
            }
            throw new IOException(String.format("ECU rejected ROM block read at 0x%06X (NRC 0x%02X).", address, nrc));
        }
        if (sid != 0xE0) {
            throw new IOException(String.format(
                    "Unexpected response service 0x%02X reading ROM block at 0x%06X (expected 0xE0).",
                    sid, address));
        }
        if (resp.length != 1 + length) {
            throw new IOException(String.format(
                    "Truncated ROM block at 0x%06X: received %d bytes, expected %d.",
                    address, resp.length - 1, length));
        }
        byte[] data = new byte[length];
        System.arraycopy(resp, 1, data, 0, length);
        return data;
    }

    /** Dumps the full 1 MiB ROM to a new file ({@code CREATE_NEW}), verifies SH7058 checksums, and computes SHA-256. */
    public DumpResult dumpToFile(Path outputPath, ProgressListener progress) throws IOException {
        Objects.requireNonNull(outputPath, "outputPath");
        if (Files.exists(outputPath)) {
            throw new IOException("Refusing to overwrite existing ROM file: " + outputPath.getFileName());
        }
        long startNs = System.nanoTime();
        byte[] rom = readRom(progress);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        String calibrationId = extractCalibrationId(rom);
        boolean checksumValid = false;
        int activeBlocks = 0;
        int invalidBlocks = 0;
        try {
            StiChecksum.Report report = StiChecksum.verify(rom);
            checksumValid = report.valid();
            activeBlocks = report.activeBlocks();
            invalidBlocks = report.invalidBlocks();
        } catch (IOException ignored) {
            // Keep the dumped image even if its checksum table layout is non-standard.
        }

        String sha256 = sha256(rom);
        Files.write(outputPath, rom, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return new DumpResult(
                outputPath,
                calibrationId,
                rom.length,
                checksumValid,
                activeBlocks,
                invalidBlocks,
                sha256,
                elapsedMs
        );
    }

    public static String extractCalibrationId(byte[] rom) {
        if (rom == null || rom.length < 0x200C) return "";
        for (int i = 0x2004; i < 0x200C; i++) {
            int b = rom[i] & 0xFF;
            if (b < 0x20 || b > 0x7E) return "";
        }
        return new String(rom, 0x2004, 8, StandardCharsets.US_ASCII).strip();
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
