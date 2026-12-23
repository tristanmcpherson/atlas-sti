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

import static org.junit.jupiter.api.Assertions.*;

class Ssm2LoggerTest {
    @TempDir Path temp;

    @Test
    void enforcesStrictReadOnlySsm2Allowlist() throws IOException {
        assertEquals("ATAL\r", new String(VxSerialLink.encodeRequest("ATAL"), StandardCharsets.US_ASCII));
        assertEquals("A80000000E00000F\r",
                new String(VxSerialLink.encodeRequest("A80000000E00000F"), StandardCharsets.US_ASCII));
        assertEquals("A800FF6BC5\r",
                new String(VxSerialLink.encodeRequest("A800FF6BC5"), StandardCharsets.US_ASCII));
        assertEquals("A800FF6BD9\r",
                new String(VxSerialLink.encodeRequest("A800FF6BD9"), StandardCharsets.US_ASCII));

        for (String bad : List.of(
                "B80000000E",         // SSM2 Write Address - must NEVER be allowed
                "B00000000E",         // SSM2 Write Block
                "A00000000E",         // Unlisted Block Read
                "A80100000E",         // Continuous K-line pad byte != 00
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
    void pollsAll27ChannelsOnVerified2013And2015RevisionsAnd22OnStandard() throws IOException {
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
            // 30 bytes in batches of 15 -> only 2 A800 CAN round-trips per full sample!
            long a8Count = trace.stream().filter(s -> s.startsWith("A800")).count();
            assertEquals(2, a8Count, cid);
        }

        // Other revisions (e.g. 2016 AE5T110V) use the 22 universal standard SSM2 channels without guessing RAM
        var demoOther = new StiDemo("AE5T110V");
        var loggerOther = new Ssm2Logger(demoOther, "AE5T110V");
        assertEquals(22, loggerOther.getChannels().size());
        Ssm2Logger.Sample sOther = loggerOther.sample();
        assertEquals(14.7, sOther.get("afr"), 0.01);
        assertTrue(Double.isNaN(sOther.get("iam")));
    }

    @Test
    void fallsBackToSingleAddressReadsWhenMultiFrameTxIsRejected() throws IOException {
        var demo = new StiDemo("AE5R100V");
        var commands = new ArrayList<String>();
        VxDiagnostics.Link legacyElm = cmd -> {
            VxSerialLink.encodeRequest(cmd);
            commands.add(cmd);
            if (cmd.equals("ATAL")) return "?";
            if (cmd.startsWith("A800") && cmd.length() > 10) return "?";
            return demo.exchange(cmd);
        };
        var logger = new Ssm2Logger(legacyElm, "AE5R100V");
        logger.configureLongMessages();
        Ssm2Logger.Sample s = logger.sample();
        assertEquals(1.0, s.get("iam"), 0.0001);
        assertEquals(21.0, s.get("coolant_c"), 0.01);
        // Should have fallen back cleanly to 30 single-address 5-byte CAN requests
        assertTrue(commands.stream().filter(c -> c.startsWith("A800")).allMatch(c -> c.length() == 10));
    }

    @Test
    void handlesNegativeResponseAndCsvExport() throws IOException {
        var nrcLogger = new Ssm2Logger(cmd -> "7E8 03 7F A8 31", List.of(Ssm2Channel.STANDARD.getFirst()), 1);
        IOException ex = assertThrows(IOException.class, nrcLogger::sample);
        assertTrue(ex.getMessage().contains("0x31"));

        var demo = new StiDemo("AE5R100V");
        var logger = new Ssm2Logger(demo, "AE5R100V");
        Path csv = temp.resolve("ssm2.csv");
        Instant t0 = Instant.parse("2026-12-22T18:00:00Z");
        try (var log = new Ssm2Log(csv)) {
            log.append(t0, logger.sample());
            log.append(t0.plusMillis(40), logger.sample());
        }
        List<String> lines = Files.readAllLines(csv);
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).startsWith("utc,elapsed_s,rpm,boost_psi,"));
        assertTrue(lines.get(0).endsWith(",iam,fbkc_deg,flkc_deg,load_g_rev,target_boost_psi"));
        assertTrue(lines.get(2).contains(",0.040,"));
        assertThrows(IOException.class, () -> new Ssm2Log(csv)); // CREATE_NEW refuses overwrite
    }
}
