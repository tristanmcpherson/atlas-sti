package com.github.manevolent.atlas.protocol.obdx;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class StiInputCheckTest {
    private static final String PAIR = "A800000034000033";
    private static final String ID = "AE5R200V";

    @Test void asciiAdapterMustAcknowledgeLongMessagesForTheEightBytePayload() throws IOException {
        for (var reply : List.of("OK\r", "ATAL\r\nOK", "ok")) {
            var trace = new ArrayList<String>();
            VxSerialLink.requireLongMessages(cmd -> { trace.add(cmd); return reply; });
            assertEquals(List.of("ATAL"), trace);
        }
        for (var reply : List.of("?", "ERROR", "ATAL", "OK\rERROR", "")) {
            assertThrows(IOException.class, () -> VxSerialLink.requireLongMessages(cmd -> reply));
        }
        assertThrows(IOException.class, () -> VxSerialLink.requireLongMessages(cmd -> {
            throw new IOException("USB timeout");
        }));
    }

    @Test void requiresActualFull2015IdBeforeAnyQuery() throws IOException {
        var commands = new ArrayList<String>();
        VxDiagnostics.Link link = cmd -> {
            commands.add(cmd);
            return "7E8 03 E8 AD 8D";
        };
        for (String invalid : new String[]{null, "", "AE5L700V", "AE5R200", "AE5R200V00G", "unknown"}) {
            assertThrows(IOException.class, () -> StiInputCheck.open(link, invalid));
            assertThrows(IOException.class, () -> VxSerialLink.encodeRequest(PAIR, invalid));
            assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(
                    0x7E0, HexFormat.of().parseHex(PAIR), invalid));
        }
        assertTrue(commands.isEmpty());
        for (String id : List.of("AE5R100V", "AE5R101V", "AE5R200V", "AE5R300V")) {
            var s = StiInputCheck.open(link, id).sample();
            assertEquals(3.46, s.get("tgv_l_d10_v"), 1e-9);
            assertEquals(2.82, s.get("tgv_r_d11_v"), 1e-9);
            var values = StiInputCheck.compare(s);
            assertEquals(74.0, values.ethanolPercent(), 1e-9);
            assertEquals(501.326, values.railKpaAbsolute(), 1e-8);
        }
        assertEquals(List.of(PAIR,PAIR,PAIR,PAIR), commands);
    }

    @Test void onlyTheFixedPairIsAdmittedAndRearOxygenIsExcluded() throws IOException {
        assertEquals(PAIR + "\r", new String(VxSerialLink.encodeRequest(PAIR, ID), US_ASCII));
        var hex = HexFormat.of();
        ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, hex.parseHex(PAIR), ID);
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7DF, hex.parseHex(PAIR), ID));
        for (String invalid : List.of("A800000033", "A800000034", "A800000033000034", PAIR + "00000E",
                "A800000018000019", "A801000034000033", "B800000034000033", "04", "14FFFFFF")) {
            assertThrows(IOException.class, () -> VxSerialLink.encodeRequest(invalid, ID), invalid);
            assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(
                    0x7E0, hex.parseHex(invalid), ID), invalid);
        }
        assertEquals(22, Ssm2Channel.STANDARD.size());
        assertEquals(27, Ssm2Channel.forCalibration(ID).size());
        assertTrue(Ssm2Channel.forCalibration(ID).stream().noneMatch(StiInputCheck.CHANNELS::contains));
    }

    @Test void bothAdaptersReturnTheSamePairAndCsvDoesNotPretendTheseArePressureMeasurements(@TempDir Path scratch)
            throws IOException {
        var transcript = new ArrayList<String>();
        StiDemo mock = new StiDemo(ID);
        var sample = StiInputCheck.open(cmd -> {
            transcript.add(cmd);
            VxSerialLink.encodeRequest(cmd, ID);
            return mock.exchange(cmd);
        }, ID).sample();
        assertEquals(List.of(PAIR), transcript);
        var stream = new MockObdxDviStream(ID);
        stream.setMaxBytesPerRead(1);
        try (var link = new ObdxDviLink(new ObdxDviTransport(stream))) {
            var diag = new VxDiagnostics(link);
            diag.initialize();
            var reported = diag.calibrationId();
            assertEquals(ID, reported);
            var reader = StiInputCheck.open(link, reported);
            assertEquals(sample.values(), reader.sample().values());
        }
        var out = scratch.resolve("bench.csv");
        try (var csv = new Ssm2Log(out)) { csv.append(Instant.EPOCH, 0L, sample); }
        assertEquals(List.of("utc,elapsed_s,tgv_l_d10_v,tgv_r_d11_v",
                "1970-01-01T00:00:00Z,0.000,3.4600,2.8200"), Files.readAllLines(out));
        assertThrows(FileAlreadyExistsException.class, () -> new Ssm2Log(out));
    }

    @Test void engineOffPressureCheckMatchesBinaryAndAsciiWithDistinctReadings(@TempDir Path scratch)
            throws IOException {
        var transcript = new ArrayList<String>();
        var demo = new StiDemo(ID);
        var reader = StiInputCheck.openPressures(cmd -> {
            transcript.add(cmd);
            VxSerialLink.encodeRequest(cmd, ID);
            return demo.exchange(cmd);
        }, ID);
        var sample = StiInputCheck.pressureSample(reader);
        assertEquals(List.of("A80000000E00000F", "A80000000D000023", "A800000108"), transcript);
        assertEquals(Map.of("rpm", 0.0, "map_kpa_abs", 100.0, "baro_kpa_abs", 99.0,
                "secondary_air_kpa_abs", 98.0), sample.values());
        var stream = new MockObdxDviStream(ID);
        stream.setMaxBytesPerRead(2);
        try (var link = new ObdxDviLink(new ObdxDviTransport(stream))) {
            var diag = new VxDiagnostics(link);
            diag.initialize();
            var logger = StiInputCheck.openPressures(link, diag.calibrationId());
            assertEquals(sample.values(), StiInputCheck.pressureSample(logger).values());
        }
        var csv = scratch.resolve("pressures.csv");
        try (var log = new Ssm2Log(csv)) { log.append(Instant.EPOCH, 0L, sample); }
        assertEquals(List.of("utc,elapsed_s,rpm,map_kpa_abs,baro_kpa_abs,secondary_air_kpa_abs",
                "1970-01-01T00:00:00Z,0.000,0.0000,100.0000,99.0000,98.0000"), Files.readAllLines(csv));
    }

    @Test void pressureCheckRejectsNonzeroRpmAndUnusableOrMissingReplies() throws IOException {
        var demo = new StiDemo(ID);
        var running = StiInputCheck.openPressures(cmd ->
                cmd.equals("A80000000E00000F") ? "7E8 03 E8 0C 80" : demo.exchange(cmd), ID);
        assertTrue(assertThrows(IOException.class, () -> StiInputCheck.pressureSample(running))
                .getMessage().contains("engine speed of zero"));
        for (String bad : List.of("?", "NO DATA", "7E8 03 7F A8 31", "7E8 02 E8", "BUFFER FULL")) {
            for (String which : List.of("A80000000E00000F", "A80000000D000023", "A800000108")) {
                var reader = StiInputCheck.openPressures(cmd -> cmd.equals(which) ? bad : demo.exchange(cmd), ID);
                assertThrows(IOException.class, () -> StiInputCheck.pressureSample(reader), bad);
            }
        }
        assertThrows(IOException.class, () -> StiInputCheck.pressureSample(StiInputCheck.open(demo, ID)));
    }

    @Test void pressureReadsRemainScopedToKnownIdsAndSeparateFromTheTgvCheck() throws IOException {
        var demo = new StiDemo(ID);
        var unrecognized = "AE5L700V";
        var issued = new ArrayList<String>();
        assertThrows(IOException.class, () -> StiInputCheck.openPressures(cmd -> {
            issued.add(cmd);
            return demo.exchange(cmd);
        }, unrecognized));
        assertTrue(issued.isEmpty());
        for (String cmd : List.of("A80000000D000023", "A800000108")) {
            byte[] raw = HexFormat.of().parseHex(cmd);
            assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, raw, unrecognized));
            assertThrows(IOException.class, () -> VxSerialLink.encodeRequest(cmd, unrecognized));
        }
        for (String mixed : List.of("A800000023", "A800000108000034", "A800000033000023",
                "A80000002300000D", "A800000108000109", "A80000000D000023000108")) {
            assertThrows(IOException.class, () -> VxSerialLink.encodeRequest(mixed, ID));
            assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(
                    0x7E0, HexFormat.of().parseHex(mixed), ID));
        }
        assertThrows(IOException.class, () -> StiInputCheck.open(demo, ID).readAddresses(new int[]{0x108}));
        assertThrows(IOException.class, () -> StiInputCheck.openPressures(demo, ID).readAddresses(new int[]{0x34,0x33}));
    }

    @Test void aMissingRejectedOrIncompletePairNeverTriggersASplitRead() {
        for (String reply : List.of("?", "BUFFER FULL", "NO DATA", "7E8 02 E8 81", "7E8 03 7F A8 31", "")) {
            var trace = new ArrayList<String>();
            assertThrows(IOException.class, () -> StiInputCheck.open(cmd -> {
                trace.add(cmd);
                return reply;
            }, ID).sample());
            assertEquals(List.of(PAIR), trace, reply);
        }
    }

    @Test void scaleBothEndpointsWithoutClampingOutOfRangeOrMissingValues() {
        for (double voltage : new double[]{-1, 0, .48, .5, 2.5, 4.5, 4.52, 5.1, Double.NaN, Double.POSITIVE_INFINITY}) {
            var s = new Ssm2Logger.Sample(StiInputCheck.CHANNELS,
                    Map.of("tgv_l_d10_v", voltage, "tgv_r_d11_v", voltage));
            var c = StiInputCheck.compare(s);
            if (voltage == .5 || voltage == 2.5 || voltage == 4.5) {
                assertEquals(voltage == .5 ? 0 : voltage == 2.5 ? 50 : 100, c.ethanolPercent(), 1e-8);
                assertEquals(voltage == .5 ? 101.3 : voltage == 2.5 ? 446.15 : 791, c.railKpaAbsolute(), 1e-8);
            } else {
                assertTrue(Double.isNaN(c.ethanolPercent()));
                assertTrue(Double.isNaN(c.railKpaAbsolute()));
            }
        }
        var onlyLeft = new Ssm2Logger.Sample(StiInputCheck.CHANNELS, Map.of("tgv_l_d10_v", 3.46));
        assertTrue(Double.isNaN(StiInputCheck.compare(onlyLeft).railKpaAbsolute()));
    }
}
