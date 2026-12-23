package com.github.manevolent.atlas.protocol.obdx;

import com.github.manevolent.atlas.logic.subaru.StiChecksum;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.model.Project;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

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

            // Use 128-byte blocks (DVI short 08 RX) for AE5R100V and 256-byte blocks (DVI long 09 RX) for AE5R200V!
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
                assertArrayEquals(original, Files.readAllBytes(outBin), "Byte-for-byte ROM match");

                // Verify CREATE_NEW refuses to overwrite an existing dump
                assertThrows(IOException.class, () -> reader.dumpToFile(outBin, null));
            }

            // Verify dumped .bin loads directly into Atlas-STI with all 86 tables!
            Project project = StiRom.load(outBin);
            assertEquals(expectedCid, project.getVariants().getFirst().getName());
            assertEquals(86, project.getTables().size());
            assertTrue(StiChecksum.verify(Files.readAllBytes(outBin)).valid());
        }
    }

    @Test
    void reportsClearMessageWhenStockEcuRejectsUnprivilegedRomRead() throws IOException {
        var mock = new MockObdxDviStream("OBDX Pro VX", "AE5R200V", 12400, null, 0x31);
        try (var dvi = new ObdxDviTransport(mock)) {
            dvi.initializeHscanIsoTp();
            var reader = new Sh7058RomReader(dvi);
            IOException ex = assertThrows(IOException.class, () -> reader.dumpToFile(temp.resolve("blocked.bin"), null));
            assertTrue(ex.getMessage().contains("NRC 0x31"), ex.getMessage());
            assertTrue(ex.getMessage().contains("kernel"), ex.getMessage());
            assertFalse(Files.exists(temp.resolve("blocked.bin")), "Must not create partial file on rejection");
        }
    }

    @Test
    void supportsCleanCancellationMidRead() throws IOException {
        byte[] synthetic = new byte[Sh7058RomReader.ROM_SIZE];
        var mock = new MockObdxDviStream("OBDX Pro VX", "AE5R200V", 12400, synthetic, 0x31);
        try (var dvi = new ObdxDviTransport(mock)) {
            dvi.initializeHscanIsoTp();
            var reader = new Sh7058RomReader(dvi, 128, 3000);
            try {
                assertThrows(InterruptedIOException.class, () -> reader.readRom((read, total) -> {
                    if (read >= 1024) {
                        Thread.currentThread().interrupt();
                    }
                }));
            } finally {
                // Clear interrupt flag for JUnit thread hygiene
                Thread.interrupted();
            }
        }
    }
}
