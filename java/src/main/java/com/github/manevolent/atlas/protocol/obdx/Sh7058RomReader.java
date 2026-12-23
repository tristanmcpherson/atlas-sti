package com.github.manevolent.atlas.protocol.obdx;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiRom;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Experimental read-only Subaru 32-bit Denso SH7058 CAN ROM dumper ({@code 0x000000..0x0FFFFF},
 * 1,048,576 bytes).
 *
 * <p>Uses strictly read-only SSM2 Read Block requests ({@code A0 00 <addr3> <len-1>}) over ISO-TP
 * {@code 7E0 -> 7E8}. No write, flash, erase, or bootloader upload services are ever transmitted.
 *
 * <p>Note: Stock Subaru SH7058 runtime firmware typically rejects unprivileged CAN flash reads
 * with an ISO-TP Negative Response unless a bench/CAN read kernel is active on {@code 7E0 -> 7E8}.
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
            String checksumError,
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
            checkNotInterrupted("ROM dump cancelled at 0x" + Integer.toHexString(offset));
            int chunk = Math.min(blockSize, ROM_SIZE - offset);
            byte[] block = readBlock(offset, chunk);
            System.arraycopy(block, 0, rom, offset, chunk);
            offset += chunk;
            if (progress != null) {
                progress.onProgress(offset, ROM_SIZE);
            }
        }
        checkNotInterrupted("ROM dump cancelled after final block");
        return rom;
    }

    /** Reads a single {@code 1..256}-byte block from {@code address} via {@code A0 00 <addr3> <len-1>}. */
    public byte[] readBlock(int address, int length) throws IOException {
        if (length < 1 || length > 256 || address < 0 || address > ROM_SIZE - length) {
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
            int rejectedSvc = resp[1] & 0xFF;
            int nrc = resp[2] & 0xFF;
            if (rejectedSvc != 0xA0) {
                throw new IOException(String.format(
                        "Unexpected negative response for service 0x%02X (NRC 0x%02X) while reading ROM block at 0x%06X.",
                        rejectedSvc, nrc, address));
            }
            if (address == 0 && (nrc == 0x11 || nrc == 0x22 || nrc == 0x31 || nrc == 0x33)) {
                throw new IOException(String.format(
                        "ECU rejected SSM2 0xA0 read at 0x000000 (NRC 0x%02X). "
                                + "On stock SH7058 firmware, direct CAN flash reads are typically blocked unless a bench/CAN read kernel is active on 7E0/7E8.",
                        nrc));
            }
            throw new IOException(String.format(
                    "ECU rejected SSM2 0xA0 ROM block read at 0x%06X (NRC 0x%02X).", address, nrc));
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

    /**
     * Dumps the full 1 MiB ROM via a sibling temporary file + readback SHA-256 verification and
     * publishes to {@code outputPath} without overwriting an existing file.
     */
    public DumpResult dumpToFile(Path outputPath, ProgressListener progress) throws IOException {
        Objects.requireNonNull(outputPath, "outputPath");
        Path normalized = outputPath.toAbsolutePath().normalize();
        if (Files.exists(normalized)) {
            throw new FileAlreadyExistsException(normalized.toString());
        }
        long startNs = System.nanoTime();
        byte[] rom = readRom(progress);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        checkNotInterrupted("ROM dump cancelled before verification");
        String calibrationId = extractCalibrationId(rom);
        boolean checksumValid = false;
        int activeBlocks = 0;
        int invalidBlocks = 0;
        String checksumError = "";
        try {
            StiChecksum.Report report = StiChecksum.verify(rom);
            checksumValid = report.valid();
            activeBlocks = report.activeBlocks();
            invalidBlocks = report.invalidBlocks();
        } catch (IOException ex) {
            checksumError = ex.getMessage() == null ? "Checksum table verification failed" : ex.getMessage();
        }

        String sha256 = sha256(rom);
        checkNotInterrupted("ROM dump cancelled before file publication");

        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tempFile = Files.createTempFile(parent != null ? parent : Path.of("."), ".sti-dump-", ".tmp");
        try {
            Files.write(tempFile, rom, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            byte[] readback = Files.readAllBytes(tempFile);
            if (readback.length != ROM_SIZE || !sha256(readback).equals(sha256)) {
                throw new IOException("ROM dump write readback mismatch; destination untouched.");
            }
            checkNotInterrupted("ROM dump cancelled before file publish");
            if (Files.exists(normalized)) {
                throw new FileAlreadyExistsException(normalized.toString());
            }
            Files.move(tempFile, normalized);
        } finally {
            Files.deleteIfExists(tempFile);
        }

        return new DumpResult(
                normalized,
                calibrationId,
                rom.length,
                checksumValid,
                activeBlocks,
                invalidBlocks,
                checksumError,
                sha256,
                elapsedMs
        );
    }

    /** Delegates to {@link StiRom#extractCalibrationId(byte[])} so 8- and 11-char CIDs match identically. */
    public static String extractCalibrationId(byte[] rom) {
        return StiRom.extractCalibrationId(rom);
    }

    private static void checkNotInterrupted(String message) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException(message);
        }
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
