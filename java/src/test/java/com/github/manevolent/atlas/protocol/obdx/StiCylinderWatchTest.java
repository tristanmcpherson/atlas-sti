package com.github.manevolent.atlas.protocol.obdx;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class StiCylinderWatchTest {
    private static final String REQUEST = "A80000000E00000F00000D000023000015000012000008"
            + "0000130000140000200000110000460000CE0000CF0000D80000D9";
    private static final HexFormat HEX = HexFormat.of().withUpperCase();
    private static final List<String> IDS = List.of("AE5R100V", "AE5R200V");

    @Test void unverifiedIdsCannotStartAndOnlyTheExactReadIsAdmitted() throws IOException {
        var trace = new ArrayList<String>();
        for (String id : new String[]{null, "", "AE5R101V", "AE5R300V", "AE5L500V", "AE5R200V00G", "AE5R200"}) {
            assertThrows(IOException.class, () -> StiCylinderWatch.open(cmd -> { trace.add(cmd); return "OK"; }, id));
            assertRejected(REQUEST, id);
        }
        assertTrue(trace.isEmpty());
        for (String id : IDS) {
            assertEquals(REQUEST + "\r", new String(VxSerialLink.encodeRequest(REQUEST, id), US_ASCII));
            ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, HEX.parseHex(REQUEST), id);
            assertThrows(IOException.class, () ->
                    ObdxDviTransport.validateReadOnlyCanPayload(0x7DF, HEX.parseHex(REQUEST), id));
            for (String invalid : List.of("A8000000CE", "A8000000CE0000CF0000D80000D9",
                    REQUEST.replace("0000CE", "0000CD"), REQUEST.replace("A800", "A801"),
                    REQUEST.replace("A800", "B800"), REQUEST + "00000E", REQUEST.substring(0, REQUEST.length() - 6))) {
                assertRejected(invalid, id);
            }
            for (int addr : new int[]{0xCE, 0xCF, 0xD8, 0xD9}) {
                assertFalse(Ssm2Channel.isAllowedAddress(addr, id));
                assertFalse(Ssm2Channel.isAllowedAddress(addr));
            }
            assertEquals(27, Ssm2Channel.forCalibration(id).size());
        }
        assertEquals(22, Ssm2Channel.STANDARD.size());
    }

    private static void assertRejected(String request, String id) {
        assertThrows(IOException.class, () -> VxSerialLink.encodeRequest(request, id));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(
                0x7E0, HEX.parseHex(request), id));
    }

    @Test void asciiAndFragmentedDviReturnTheSameSingleBatchForBothRevisions() throws IOException {
        for (String id : IDS) {
            var trace = new ArrayList<String>();
            var demo = new StiDemo(id);
            var diag = new VxDiagnostics(demo);
            diag.initialize();
            var ascii = StiCylinderWatch.open(cmd -> {
                trace.add(cmd);
                VxSerialLink.encodeRequest(cmd, id);
                return demo.exchange(cmd);
            }, diag.calibrationId()).sample();
            assertEquals(List.of("ATAL", REQUEST), trace);
            assertEquals(14, ascii.channels().size());
            assertEquals(0, ascii.get("rpm"));
            assertEquals(100, ascii.get("map_kpa_abs"));
            assertEquals(99, ascii.get("baro_kpa_abs"));
            assertEquals(1, ascii.get("roughness_cyl1"));
            assertEquals(0, ascii.get("roughness_cyl2"));
            assertEquals(2, ascii.get("roughness_cyl3"));
            assertEquals(5, ascii.get("roughness_cyl4"));
            var stream = new MockObdxDviStream(id);
            stream.setMaxBytesPerRead(1);
            try (var link = new ObdxDviLink(new ObdxDviTransport(stream))) {
                var dvi = new VxDiagnostics(link);
                dvi.initialize();
                var watch = StiCylinderWatch.open(link, dvi.calibrationId());
                stream.setRespondPendingOnce(true);
                int before = stream.getReceivedDviFrames().size();
                assertEquals(ascii.values(), watch.sample().values());
                var sent = stream.getReceivedDviFrames();
                assertEquals(before + 1, sent.size());
                assertTrue(HEX.formatHex(sent.getLast()).contains("000007E0" + REQUEST));
            }
        }
    }

    @Test void csvKeepsUnsignedCountersAcrossResetAndUsesTheMonotonicClock(@TempDir Path scratch) throws IOException {
        var samples = List.of(
                "7E8 10 11 E8 32 00 C8 63 FF\r7E8 21 3C 82 30 39 19 98 80\r7E8 22 80 FE 00 FF 00 00 00",
                "7E8 10 11 E8 32 00 C8 63 FF\r7E8 21 3C 82 30 39 19 98 80\r7E8 22 00 00 00 00 00 00 00"
        ).iterator();
        var reader = StiCylinderWatch.open(cmd -> cmd.equals("ATAL") ? "OK" : samples.next(), IDS.getFirst());
        var out = scratch.resolve("cylinder.csv");
        try (var log = new Ssm2Log(out)) {
            log.append(Instant.EPOCH, 1000, reader.sample());
            log.append(Instant.EPOCH, 50_001_000, reader.sample());
        }
        assertEquals(List.of(
                "utc,elapsed_s,rpm,map_kpa_abs,baro_kpa_abs,throttle_pct,iat_c,coolant_c,maf_g_s,ipw_ms,timing_deg,"
                        + "afr,roughness_cyl1,roughness_cyl2,roughness_cyl3,roughness_cyl4",
                "1970-01-01T00:00:00Z,0.000,3200.0000,200.0000,99.0000,100.0000,20.0000,90.0000,123.4500,"
                        + "6.4000,12.0000,14.7000,128.0000,254.0000,0.0000,255.0000",
                "1970-01-01T00:00:00Z,0.050,3200.0000,200.0000,99.0000,100.0000,20.0000,90.0000,123.4500,"
                        + "6.4000,12.0000,14.7000,0.0000,0.0000,0.0000,0.0000"
        ), Files.readAllLines(out));
    }

    @Test void incompleteOrRejectedReadsNeverFallBackToStaggeredCounters() throws IOException {
        assertThrows(IOException.class, () -> StiCylinderWatch.open(cmd -> "?", IDS.getFirst()));
        for (String reply : List.of("?", "BUFFER FULL", "NO DATA", "7E8 03 7F A8 31",
                "7E8 10 11 E8 32 00 C8 63 FF", "7E8 05 E8 00 00 00 00")) {
            var sent = new ArrayList<String>();
            var watch = StiCylinderWatch.open(cmd -> {
                sent.add(cmd);
                return cmd.equals("ATAL") ? "OK" : reply;
            }, IDS.getFirst());
            var error = assertThrows(IOException.class, watch::sample);
            if (reply.endsWith("A8 31")) {
                assertEquals(0x31, assertInstanceOf(Ssm2Logger.EcuNegativeResponseException.class, error).nrc());
            }
            assertEquals(List.of("ATAL", REQUEST), sent);
        }
    }
}
