package com.github.manevolent.atlas.protocol.obdx;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.model.Project;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class Sh7058RomReaderTest {
    @TempDir Path temp;

    @Test
    void dumpsFull1MiBReferenceRomOverSimulatedDviShortAndLongFramesAndLoadsInAtlas() throws IOException {
        String romDir = System.getenv("STI_ROM_DIR");
        assumeTrue(romDir != null && !romDir.isBlank(), "STI_ROM_DIR not set");

        for (String name : new String[]{"AE5R100V.hex", "AE5R200V.hex"}) {
            Path refPath = Path.of(romDir, name);
            assumeTrue(Files.exists(refPath), "Missing reference ROM: " + refPath);
            byte[] original = Files.readAllBytes(refPath);
            assertEquals(Sh7058RomReader.ROM_SIZE, original.length);

            int blockSize = name.contains("200V") ? 256 : 128;
            String expectedCid = name.substring(0, 8);
            var mock = new MockObdxDviStream("OBDX Pro VX Bench", expectedCid, 12600, original, 0x31);
            Path outBin = temp.resolve("dump-" + expectedCid + ".bin");

            AtomicInteger lastReported = new AtomicInteger(0);
            try (var dvi = new ObdxDviTransport(mock)) {
                dvi.initializeHscanIsoTp();
                var reader = new Sh7058RomReader(dvi, blockSize, 3000);
                Sh7058RomReader.DumpResult result = reader.dumpToFile(outBin, (read, total) -> {
                    assertEquals(Sh7058RomReader.ROM_SIZE, total);
                    assertTrue(read > lastReported.get());
                    lastReported.set(read);
                });

                assertEquals(Sh7058RomReader.ROM_SIZE, lastReported.get());
                assertEquals(Sh7058RomReader.ROM_SIZE, result.bytesRead());
                assertEquals(expectedCid, result.calibrationId());
                assertTrue(result.checksumValid(), "Expected 12/12 valid SH7058 checksums");
                assertEquals(12, result.activeChecksumBlocks());
                assertEquals(0, result.invalidChecksumBlocks());
                assertEquals("", result.checksumError());
                assertArrayEquals(original, Files.readAllBytes(outBin), "Byte-for-byte ROM match");

                assertThrows(FileAlreadyExistsException.class, () -> reader.dumpToFile(outBin, null));
            }

            Project project = StiRom.load(outBin);
            assertEquals(expectedCid, project.getVariants().getFirst().getName());
            assertEquals(136, project.getTables().size());
            assertTrue(StiChecksum.verify(Files.readAllBytes(outBin)).valid());
        }
    }

    @Test
    void extractsFull11CharCalibrationIdsAndSurfacesChecksumErrorsWithoutSilentSwallow() throws IOException {
        // M3: 11-char 2019–2021 CIDs must NOT be truncated to 8 chars
        byte[] synthetic11 = new byte[Sh7058RomReader.ROM_SIZE];
        System.arraycopy("AE5Z800A00G".getBytes(US_ASCII), 0, synthetic11, 0x2004, 11);
        assertEquals("AE5Z800A00G", Sh7058RomReader.extractCalibrationId(synthetic11));
        assertEquals("AE5Z800A00G", StiRom.extractCalibrationId(synthetic11));

        // M11: Malformed checksum table is recorded in checksumError instead of silently swallowed
        var mock = new MockObdxDviStream("OBDX Pro VX", "AE5Z800A00G", 12400, synthetic11, 0x31);
        Path out = temp.resolve("forensic.bin");
        try (var dvi = new ObdxDviTransport(mock)) {
            dvi.initializeHscanIsoTp();
            var reader = new Sh7058RomReader(dvi, 256, 3000);
            Sh7058RomReader.DumpResult result = reader.dumpToFile(out, null);
            assertEquals("AE5Z800A00G", result.calibrationId());
            assertFalse(result.checksumValid());
            assertFalse(result.checksumError().isEmpty(), "Checksum failure reason must be preserved");
        }
    }

    @Test
    void reportsClearMessageOnRejectionValidatesServiceAndPreventsAddressOverflow() throws IOException {
        var mock = new MockObdxDviStream("OBDX Pro VX", "AE5R200V", 12400, null, 0x31);
        try (var dvi = new ObdxDviTransport(mock)) {
            dvi.initializeHscanIsoTp();
            var reader = new Sh7058RomReader(dvi);
            IOException ex = assertThrows(IOException.class, () -> reader.dumpToFile(temp.resolve("blocked.bin"), null));
            assertTrue(ex.getMessage().contains("NRC 0x31"), ex.getMessage());
            assertTrue(ex.getMessage().contains("kernel"), ex.getMessage());
            assertFalse(Files.exists(temp.resolve("blocked.bin")));

            // L5: Signed int overflow in address + length must be rejected
            assertThrows(IOException.class, () -> reader.readBlock(Integer.MAX_VALUE - 10, 128));
            assertThrows(IOException.class, () -> reader.readBlock(Sh7058RomReader.ROM_SIZE - 64, 128));
        }

        // M10: Unrelated NRC service (e.g. 7F A8 31) must NOT produce kernel diagnosis
        CanIsoTpTransport wrongSvcTransport = new CanIsoTpTransport() {
            @Override public String adapterIdentity() { return "test"; }
            @Override public byte[] transactIsoTp(int txId, int rxId, byte[] req, int timeoutMs) {
                return new byte[]{0x7F, (byte) 0xA8, 0x31};
            }
            @Override public void close() {}
        };
        var reader = new Sh7058RomReader(wrongSvcTransport);
        IOException ex = assertThrows(IOException.class, () -> reader.readBlock(0, 128));
        assertTrue(ex.getMessage().contains("0xA8"), ex.getMessage());
        assertFalse(ex.getMessage().contains("kernel"), "Unrelated NRC must not claim kernel lock");
    }

    @Test
    void supportsCleanCancellationMidReadAndBeforePublication() throws IOException {
        byte[] synthetic = new byte[Sh7058RomReader.ROM_SIZE];
        var mock = new MockObdxDviStream("OBDX Pro VX", "AE5R200V", 12400, synthetic, 0x31);
        Path cancelledOut = temp.resolve("cancelled.bin");
        try (var dvi = new ObdxDviTransport(mock)) {
            dvi.initializeHscanIsoTp();
            var reader = new Sh7058RomReader(dvi, 128, 3000);
            try {
                assertThrows(InterruptedIOException.class, () -> reader.dumpToFile(cancelledOut, (read, total) -> {
                    if (read >= 1024) {
                        Thread.currentThread().interrupt();
                    }
                }));
                assertFalse(Files.exists(cancelledOut));
            } finally {
                Thread.interrupted();
            }

            // Cancel on the very last block (must not publish file!)
            try {
                assertThrows(InterruptedIOException.class, () -> reader.dumpToFile(cancelledOut, (read, total) -> {
                    if (read == total) {
                        Thread.currentThread().interrupt();
                    }
                }));
                assertFalse(Files.exists(cancelledOut), "Cancel after final block must not publish file");
            } finally {
                Thread.interrupted();
            }
        }
    }
}
