package com.github.manevolent.atlas.protocol.obdx;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ObdxDviTransportTest {

    @Test
    void checksumMatchesOfficialObdxDviProtocolReferenceExamples() {
        // Examples verified directly against OBDX-Pro-DVI-Protocol-Reference.pdf:
        // 25 00 DA, 35 00 CA, 24 02 05 01 D3, 34 02 18 01 B0
        assertEquals("2500DA", HexFormat.of().withUpperCase().formatHex(ObdxDviTransport.buildShortFrame(0x25)));
        assertEquals("3500CA", HexFormat.of().withUpperCase().formatHex(ObdxDviTransport.buildShortFrame(0x35)));
        assertEquals("24020501D3", HexFormat.of().withUpperCase().formatHex(
                ObdxDviTransport.buildShortFrame(0x24, (byte) 0x05, (byte) 0x01)));
        assertEquals("34021801B0", HexFormat.of().withUpperCase().formatHex(
                ObdxDviTransport.buildShortFrame(0x34, (byte) 0x18, (byte) 0x01)));
        // Long frame example from PDF p.10: 27 00 03 04 10 68 59
        assertEquals("27000304106859", HexFormat.of().withUpperCase().formatHex(
                ObdxDviTransport.buildLongFrame(0x27, (byte) 0x04, (byte) 0x10, (byte) 0x68)));
    }

    @Test
    void initializesHscanIsoTpReadsDlcVoltageAndResetsOnClose() throws IOException {
        var mock = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12000, null, 0x31);
        try (var dvi = new ObdxDviTransport(mock)) {
            String id = dvi.connectDviOnly();
            assertEquals("OBDX Pro VX v2.1 [DVI]", id);
            assertTrue(dvi.isDviActive());
            assertFalse(dvi.isHscanConfigured());
            assertEquals(12.000, dvi.readDlcVoltage(), 0.0001);

            dvi.initializeHscanIsoTp();
            assertTrue(dvi.isHscanConfigured());

            // Verify exact HSCAN 500 kbps + Filter 0 (7E8/7FF -> 7E0) + Network ON commands were sent
            List<String> sentHex = mock.getReceivedDviFrames().stream()
                    .map(b -> HexFormat.of().withUpperCase().formatHex(b))
                    .toList();
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("31020102")), "HSCAN protocol select");
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("34021506")), "500 kbps baud index 6");
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("34110000000101000007E8000007FF000007E0")),
                    "Filter 0 11-bit FLOW 7E8/7FF -> 7E0");
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("3409093000000000000000")), "Flow control 30 00...");
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("34020B01")), "Auto format RX");
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("34020F01")), "Auto format TX");
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("31020201")), "Network mode ON");
        }
        assertFalse(mock.isDviMode(), "close() must send 25 00 DA to restore ELM mode");
        assertTrue(mock.isClosed());
    }

    @Test
    void enforcesStrictReadOnlyCanPayloadBoundary() throws IOException {
        // Allowed read-only payloads
        ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x09, 0x04});
        ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x01, 0x0C});
        ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xA8, 0x00, (byte) 0xFF, 0x6B, (byte) 0xD9});
        ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xA0, 0x00, 0x00, 0x00, 0x00, 0x7F});

        // Blocked non-read-only or out-of-bounds payloads
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7DF, new byte[]{0x01, 0x0C}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xB8, 0x00, 0x00, 0x00, 0x0E}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xB0, 0x00, 0x00, 0x00, 0x00, 0x01}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x27, 0x01})); // SecurityAccess
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x34, 0x00, 0x44})); // RequestDownload
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x36, 0x01, 0x00})); // TransferData
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x2E, (byte) 0xF1, (byte) 0x90})); // WriteDataById
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xA8, 0x00, (byte) 0xFF, 0x00, 0x00}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xA0, 0x00, 0x0F, (byte) 0xFF, (byte) 0x80, (byte) 0xFF}));
    }

    @Test
    void drivesFull27ChannelSsm2LoggingAndResponsePendingOverNativeDviLink() throws IOException {
        var mock = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12450, null, 0x31);
        mock.setRespondPendingOnce(true); // First CAN transaction receives 7F 09 78 before real 49 04 reply
        try (var dvi = new ObdxDviTransport(mock);
             var link = new ObdxDviLink(dvi)) {
            var diag = new VxDiagnostics(link);
            String id = diag.initialize();
            assertEquals("OBDX Pro VX v2.1 [DVI]", id);
            assertEquals("AE5R200V", diag.calibrationId());
            assertEquals(12.45, dvi.readDlcVoltage(), 0.001);

            VxDiagnostics.Sample obd = diag.sample();
            assertEquals(0.0, obd.rpm(), 0.001);
            assertEquals(21.0, obd.coolantC(), 0.01);

            var ssm = new Ssm2Logger(link, "AE5R200V");
            ssm.configureLongMessages();
            assertEquals(27, ssm.getChannels().size());
            Ssm2Logger.Sample s = ssm.sample();
            assertEquals(1.0, s.get("iam"), 0.0001);
            assertEquals(0.0, s.get("fbkc_deg"), 0.001);
            assertEquals(0.0, s.get("flkc_deg"), 0.001);
            assertEquals(0.0, s.get("load_g_rev"), 0.001);
            assertEquals(0.0, s.get("target_boost_psi"), 0.01);
            assertEquals(14.7, s.get("afr"), 0.01);
        }
    }
}
