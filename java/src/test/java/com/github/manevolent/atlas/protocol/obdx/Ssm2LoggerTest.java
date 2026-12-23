package com.github.manevolent.atlas.protocol.obdx;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class Ssm2LoggerTest {
    @TempDir Path temp;

    @Test
    void enforcesStrictReadOnlyAndRevisionScopedAllowlist() throws IOException {
        assertEquals("ATAL\r", new String(VxSerialLink.encodeRequest("ATAL"), StandardCharsets.US_ASCII));
        assertEquals("A80000000E00000F\r",
                new String(VxSerialLink.encodeRequest("A80000000E00000F"), StandardCharsets.US_ASCII));
        assertEquals("A800FF6BC5\r",
                new String(VxSerialLink.encodeRequest("A800FF6BC5"), StandardCharsets.US_ASCII));
        assertEquals("A800FF6BD9\r",
                new String(VxSerialLink.encodeRequest("A800FF6BD9"), StandardCharsets.US_ASCII));

        // M9: Revision-scoped extended RAM check
        assertTrue(Ssm2Channel.isAllowedAddress(0x00000E, "AE5L500V"));
        assertTrue(Ssm2Channel.isAllowedAddress(0xFF68A5, "AE5L500V"));
        assertFalse(Ssm2Channel.isAllowedAddress(0xFF6BD9, "AE5L500V"), "R200V RAM must not be allowed in L500V session");
        assertTrue(Ssm2Channel.isAllowedAddress(0xFF6BD9, "AE5R200V"));
        assertFalse(Ssm2Channel.isAllowedAddress(-1, "AE5R200V"));
        assertFalse(Ssm2Channel.isAllowedAddress(0x01000000, "AE5R200V"));

        for (String bad : List.of(
                "B80000000E",         // SSM2 Write Address - must NEVER be allowed
                "B00000000E",         // SSM2 Write Block
                "A00000000E",         // Unlisted Block Read on ELM serial link
                "A80100000E",         // Non-zero pad byte
                "A800",               // Empty address list
                "A8000000",           // Truncated address
                "A800FF0000",         // Unwhitelisted RAM address
                "A800123456",         // Arbitrary address
                "A80000000e",         // Lowercase hex
                "A80000000E\r",       // Embedded CR
                "A800" + "00000E".repeat(21) // Exceeds 20-address cap
        )) {
            assertThrows(IOException.class, () -> VxSerialLink.encodeRequest(bad), bad);
        }
    }

    @Test
    void pollsAll27ChannelsOn2013And2015RevisionsWithStrictPerRevisionDemoIsolation() throws IOException {
        for (String cid : List.of("AE5L500V", "AE5L700V", "AE5R100V", "AE5R200V")) {
            var trace = new ArrayList<String>();
            var demo = new StiDemo(cid);
            VxDiagnostics.Link checkedLink = cmd -> {
                trace.add(new String(VxSerialLink.encodeRequest(cmd), StandardCharsets.US_ASCII));
                return demo.exchange(cmd);
            };
            var diag = new VxDiagnostics(checkedLink);
            diag.initialize();
            assertEquals(cid, diag.calibrationId());

            var logger = new Ssm2Logger(checkedLink, cid);
            logger.configureLongMessages();
            assertTrue(logger.probeExtendedRam());
            assertTrue(logger.isExtendedRamConfirmed());
            assertEquals(27, logger.getChannels().size());

            Ssm2Logger.Sample sample = logger.sample();
            assertEquals(0.0, sample.get("rpm"), 0.001);
            assertEquals(0.0, sample.get("boost_psi"), 0.01);
            assertEquals(0.0, sample.get("target_boost_psi"), 0.01);
            assertEquals(1.0, sample.get("iam"), 0.0001);
            assertEquals(0.0, sample.get("fbkc_deg"), 0.001);
            assertEquals(0.0, sample.get("flkc_deg"), 0.001);
            assertEquals(0.0, sample.get("load_g_rev"), 0.001);
            assertEquals(14.7, sample.get("afr"), 0.01);
            assertEquals(21.0, sample.get("coolant_c"), 0.01);
            assertEquals(12.4, sample.get("battery_v"), 0.01);
        }

        // H13: StiDemo("AE5R100V") must reject AE5R200V RAM address (no cross-revision bleed)
        var demo100 = new StiDemo("AE5R100V");
        assertEquals("7E8 03 7F A8 31", demo100.exchange("A800FF6BD9"));

        // Other revisions (e.g. 2016 AE5T110V) use the 22 universal standard channels
        var demoOther = new StiDemo("AE5T110V");
        var loggerOther = new Ssm2Logger(demoOther, "AE5T110V");
        assertFalse(loggerOther.probeExtendedRam());
        assertEquals(22, loggerOther.getChannels().size());
        assertTrue(Double.isNaN(loggerOther.sample().get("iam")));
    }

    @Test
    void downgradesGracefullyToStandardChannelsWhenEcuRejectsExtendedRam() throws IOException {
        // H12: ECU rejects extended RAM with NRC 0x31 while supporting all 22 standard channels
        var demo = new StiDemo("AE5R200V");
        demo.setRejectExtendedRam(true);
        var logger = new Ssm2Logger(demo, "AE5R200V");
        logger.configureLongMessages();
        assertFalse(logger.probeExtendedRam());
        assertTrue(logger.isExtendedRamDowngraded());
        assertEquals(22, logger.getChannels().size());
        Ssm2Logger.Sample s = logger.sample();
        assertEquals(14.7, s.get("afr"), 0.01);
        assertTrue(Double.isNaN(s.get("iam")));
    }

    @Test
    void fallsBackToCoherentWholeChannelReadsAfterAtalSucceedsWithoutTearingMultiByteChannels() throws IOException {
        // H14 + M7: Adapter accepts ATAL, then rejects multi-address A800 (>2 addrs) with "?".
        // RPM transitions from 0x0FFF -> 0x1000 between requests; 2-byte RPM MUST be read in ONE 2-address request!
        var commands = new ArrayList<String>();
        var demo = new StiDemo("AE5R100V");
        AtomicInteger rpmTick = new AtomicInteger(0);
        VxDiagnostics.Link legacyElm = cmd -> {
            VxSerialLink.encodeRequest(cmd);
            commands.add(cmd);
            if (cmd.equals("ATAL")) return "OK";
            if (cmd.startsWith("A800") && (cmd.length() - 4) / 6 > 2) return "?";
            if (cmd.equals("A80000000E00000F")) {
                int raw = rpmTick.getAndIncrement() == 0 ? 0x0FFF : 0x1000;
                return StiDemo.formatIsoTpFrames(new byte[]{(byte) 0xE8, (byte) (raw >> 8), (byte) (raw & 0xFF)});
            }
            return demo.exchange(cmd);
        };
        var logger = new Ssm2Logger(legacyElm, "AE5R100V");
        logger.configureLongMessages();
        assertTrue(logger.probeExtendedRam());
        Ssm2Logger.Sample s1 = logger.sample();
        Ssm2Logger.Sample s2 = logger.sample();
        assertEquals(0x0FFF / 4.0, s1.get("rpm"), 0.001, "No torn RPM bytes");
        assertEquals(0x1000 / 4.0, s2.get("rpm"), 0.001, "No torn RPM bytes");
        assertTrue(commands.contains("A80000000E00000F"), "2-byte RPM must be requested coherently");
        assertFalse(commands.contains("A80000000E"), "Must NEVER split high byte of RPM into separate CAN frame");
    }

    @Test
    void handlesGenuine7ByteSingleFrameOnlyAdapterAndPropagatesLostAtalPrompt() throws IOException {
        // R7: Classic 7-byte ISO-TP single-frame-only adapter rejects ANY >1-address A800 (8+ app bytes) with "?"
        var demo = new StiDemo("AE5R200V");
        var sent = new ArrayList<String>();
        VxDiagnostics.Link sevenByteElm = cmd -> {
            sent.add(cmd);
            if (cmd.equals("ATAL")) return "?";
            if (cmd.startsWith("A800") && (cmd.length() - 4) / 6 > 1) return "?";
            return demo.exchange(cmd);
        };
        var logger = new Ssm2Logger(sevenByteElm, "AE5R200V");
        logger.configureLongMessages();
        assertTrue(logger.probeExtendedRam());
        assertTrue(logger.isSingleFrameOnlyAdapter());
        Ssm2Logger.Sample s = logger.sample();
        // Single-byte channels work cleanly; 2-byte channels marked NaN rather than split/torn!
        assertEquals(14.7, s.get("afr"), 0.01);
        assertEquals(1.0, s.get("iam"), 0.001);
        assertTrue(Double.isNaN(s.get("rpm")), "2-byte RPM must be NaN on 7-byte-only adapter, never torn");
        assertTrue(Double.isNaN(s.get("maf_g_s")));
        assertTrue(Double.isNaN(s.get("target_boost_psi")));
        assertFalse(sent.contains("A80000000E"), "Must NEVER poll RPM high byte independently");

        // Lost ATAL prompt must propagate IOException instead of being swallowed
        var brokenLink = new Ssm2Logger(cmd -> {
            throw new IOException("No prompt after ATAL");
        }, "AE5R200V");
        assertThrows(IOException.class, brokenLink::configureLongMessages);

        // R3: Default 27-channel batching splits 30 bytes into distinct consecutive lengths (16 + 14, NOT 15 + 15)
        var batchLengths = new ArrayList<Integer>();
        var d2 = new StiDemo("AE5R200V");
        var l2 = new Ssm2Logger(cmd -> {
            if (cmd.startsWith("A800")) batchLengths.add((cmd.length() - 4) / 6);
            return d2.exchange(cmd);
        }, "AE5R200V");
        l2.configureLongMessages();
        l2.sample();
        assertEquals(List.of(16, 14), batchLengths, "Consecutive SSM2 batches must have distinct lengths");
    }

    @Test
    void doesNotFallbackOnEcuNrcAndHandlesIsoTpSequenceWrapAndCsvSchemaGuard() throws IOException {
        // M7: ECU NRC on a batch must NOT trigger single-channel retry storm
        AtomicInteger calls = new AtomicInteger();
        var nrcLogger = new Ssm2Logger(cmd -> {
            calls.incrementAndGet();
            return "7E8 03 7F A8 31";
        }, List.of(Ssm2Channel.STANDARD.get(0), Ssm2Channel.STANDARD.get(1)), 15);
        IOException ex = assertThrows(Ssm2Logger.EcuNegativeResponseException.class, nrcLogger::sample);
        assertTrue(ex.getMessage().contains("0x31"));
        assertEquals(1, calls.get(), "NRC must propagate immediately without fallback retries");

        // N3: Direct independent ISO-TP sequence wrap test (0x2F -> 0x20) over 120 bytes (18 frames)
        StringBuilder rawFrames = new StringBuilder();
        byte[] expected = new byte[120];
        expected[0] = (byte) 0xE8;
        for (int i = 1; i < expected.length; i++) expected[i] = (byte) (i & 0xFF);
        rawFrames.append(String.format("7E8 10 78 %02X %02X %02X %02X %02X %02X\r",
                expected[0] & 0xFF, expected[1] & 0xFF, expected[2] & 0xFF,
                expected[3] & 0xFF, expected[4] & 0xFF, expected[5] & 0xFF));
        int pos = 6;
        int seq = 1;
        while (pos < expected.length) {
            rawFrames.append(String.format("7E8 %02X", 0x20 | (seq & 0x0F)));
            for (int j = 0; j < 7; j++) {
                int v = pos < expected.length ? (expected[pos++] & 0xFF) : 0x00;
                rawFrames.append(String.format(" %02X", v));
            }
            rawFrames.append('\r');
            seq = (seq + 1) & 0x0F;
        }
        assertArrayEquals(expected, Ssm2Logger.parseIsoTpResponse(rawFrames.toString(), expected.length));

        // L2: CSV export enforces fixed schema, CREATE_NEW, and monotonic elapsed time
        var demo = new StiDemo("AE5R100V");
        var logger = new Ssm2Logger(demo, "AE5R100V");
        Path csv = temp.resolve("ssm2.csv");
        Instant t0 = Instant.parse("2026-12-22T18:00:00Z");
        try (var log = new Ssm2Log(csv)) {
            Ssm2Logger.Sample s27 = logger.sample();
            log.append(t0, 1_000_000_000L, s27);
            log.append(t0.minusSeconds(5), 1_040_000_000L, s27); // Wall clock jumped back, monotonic +0.040s!
            Ssm2Logger.Sample mismatched = new Ssm2Logger.Sample(Ssm2Channel.STANDARD, s27.values());
            assertThrows(IOException.class, () -> log.append(t0.plusMillis(80), 1_080_000_000L, mismatched));
        }
        List<String> lines = Files.readAllLines(csv);
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).endsWith(",iam,fbkc_deg,flkc_deg,load_g_rev,target_boost_psi"));
        assertTrue(lines.get(2).contains(",0.040,"), "Monotonic elapsed_s must not move backwards");
        assertThrows(IOException.class, () -> new Ssm2Log(csv));
    }
}
