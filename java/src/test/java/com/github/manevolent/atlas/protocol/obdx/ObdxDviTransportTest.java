package com.github.manevolent.atlas.protocol.obdx;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ObdxDviTransportTest {

    @Test
    void checksumMatchesOfficialObdxDviProtocolReferenceExamples() {
        assertEquals("2500DA", HexFormat.of().withUpperCase().formatHex(ObdxDviTransport.buildShortFrame(0x25)));
        assertEquals("3500CA", HexFormat.of().withUpperCase().formatHex(ObdxDviTransport.buildShortFrame(0x35)));
        assertEquals("24020501D3", HexFormat.of().withUpperCase().formatHex(
                ObdxDviTransport.buildShortFrame(0x24, (byte) 0x05, (byte) 0x01)));
        assertEquals("34021801B0", HexFormat.of().withUpperCase().formatHex(
                ObdxDviTransport.buildShortFrame(0x34, (byte) 0x18, (byte) 0x01)));
        assertEquals("27000304106859", HexFormat.of().withUpperCase().formatHex(
                ObdxDviTransport.buildLongFrame(0x27, (byte) 0x04, (byte) 0x10, (byte) 0x68)));
    }

    @Test
    void initializesHscanIsoTpHandles1ByteFragmentationAndElmBufferResidueAndResetsOnClose() throws IOException {
        var mock = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12000, null, 0x31);
        mock.setMaxBytesPerRead(1); // Fragment every single byte into 1-byte reads
        mock.setSimulateElmBufferResidue(true); // Raw 25 00 DA sits in ELM ASCII buffer until \r
        try (var dvi = new ObdxDviTransport(mock)) {
            String id = dvi.connectDviOnly();
            assertEquals("OBDX Pro VX v2.1 [DVI]", id);
            assertTrue(dvi.isDviActive());
            assertFalse(dvi.isHscanConfigured());
            assertEquals(12.000, dvi.readDlcVoltage(), 0.0001);

            dvi.initializeHscanIsoTp();
            assertTrue(dvi.isHscanConfigured());

            List<String> sentHex = mock.getReceivedDviFrames().stream()
                    .map(b -> HexFormat.of().withUpperCase().formatHex(b))
                    .toList();
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("31020102")));
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("34021506")));
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("34110000000101000007E8000007FF000007E0")));
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("3409093000000000000000")));
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("34020B01")));
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("34020F01")));
            assertTrue(sentHex.stream().anyMatch(h -> h.startsWith("31020201")));
        }
        assertFalse(mock.isDviMode(), "close() must send 25 00 DA to restore ELM mode");
        assertTrue(mock.isClosed());
    }

    @Test
    void rejectsMismatchedConfigEchoStalePreAckFramesAndPendingStorms() throws IOException {
        // H16: Adapter replies with valid checksum but echoes auto-format TX = 0x00 instead of 0x01
        var badCfg = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12000, null, 0x31);
        badCfg.setMismatchCanConfigSubcommand(0x0F);
        try (var dvi = new ObdxDviTransport(badCfg)) {
            IOException ex = assertThrows(IOException.class, dvi::initializeHscanIsoTp);
            assertTrue(ex.getMessage().contains("configuration mismatch"), ex.getMessage());
            assertFalse(dvi.isHscanConfigured());
        }

        // H15: Stale 7E8 E0 block injected BEFORE transmit ACK must be discarded; real block returned!
        byte[] rom = new byte[Sh7058RomReader.ROM_SIZE];
        rom[0] = 0x11;
        rom[1] = 0x22;
        var staleMock = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12400, rom, 0x31);
        try (var dvi = new ObdxDviTransport(staleMock)) {
            dvi.initializeHscanIsoTp();
            staleMock.setInjectStaleBeforeNextAck(new byte[]{(byte) 0xE0, 0x33, 0x44});
            byte[] resp = dvi.transactIsoTp(0x7E0, 0x7E8, new byte[]{(byte) 0xA0, 0x00, 0x00, 0x00, 0x00, 0x01}, 1000);
            assertArrayEquals(new byte[]{(byte) 0xE0, 0x11, 0x22}, resp);
        }

        // M4: Repeated 7F xx 78 storm must abort cleanly instead of extending forever
        var stormMock = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12400, rom, 0x31);
        try (var dvi = new ObdxDviTransport(stormMock)) {
            dvi.initializeHscanIsoTp();
            stormMock.setRespondPendingCount(12);
            IOException ex = assertThrows(IOException.class, () ->
                    dvi.transactIsoTp(0x7E0, 0x7E8, new byte[]{0x09, 0x04}, 1000));
            assertTrue(ex.getMessage().contains("0x78"), ex.getMessage());
        }
    }

    @Test
    void enforcesStrictReadOnlyRevisionScopedAndImmutableSnapshotAllowlist() throws IOException {
        ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x09, 0x04});
        ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x01, 0x0C});
        ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xA8, 0x00, (byte) 0xFF, 0x6B, (byte) 0xD9}, "AE5R200V");
        ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xA0, 0x00, 0x00, 0x00, 0x00, 0x7F});

        // M9: Bound calibration ID blocks cross-revision RAM address
        assertThrows(IOException.class, () ->
                ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xA8, 0x00, (byte) 0xFF, 0x6B, (byte) 0xD9}, "AE5L500V"));

        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7DF, new byte[]{0x01, 0x0C}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xB8, 0x00, 0x00, 0x00, 0x0E}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xB0, 0x00, 0x00, 0x00, 0x00, 0x01}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x27, 0x01}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x34, 0x00, 0x44}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x36, 0x01, 0x00}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{0x2E, (byte) 0xF1, (byte) 0x90}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xA8, 0x00, (byte) 0xFF, 0x00, 0x00}));
        assertThrows(IOException.class, () -> ObdxDviTransport.validateReadOnlyCanPayload(0x7E0, new byte[]{(byte) 0xA0, 0x00, 0x0F, (byte) 0xFF, (byte) 0x80, (byte) 0xFF}));

        // M8: Mutating caller array during init cannot alter the transmitted frame
        byte[] mutableReq = new byte[]{0x01, 0x0C};
        var baseMock = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12400, null, 0x31);
        ObdxDviTransport.ByteStream mutatingStream = new ObdxDviTransport.ByteStream() {
            @Override
            public void write(byte[] data) throws IOException {
                if (data.length > 0 && (data[0] & 0xFF) == 0x31) {
                    mutableReq[1] = 0x7E; // Mutate caller's array mid-init!
                }
                baseMock.write(data);
            }
            @Override public int read(byte[] buf, int off, int len, int timeoutMs) throws IOException { return baseMock.read(buf, off, len, timeoutMs); }
            @Override public void flushInput() { baseMock.flushInput(); }
            @Override public void close() { baseMock.close(); }
        };
        try (var dvi = new ObdxDviTransport(mutatingStream)) {
            byte[] reply = dvi.transactIsoTp(0x7E0, 0x7E8, mutableReq, 1000);
            assertEquals(0x41, reply[0] & 0xFF);
            assertEquals(0x0C, reply[1] & 0xFF, "Snapshot must transmit original 01 0C, not mutated 01 7E");
        }
    }

    @Test
    void drivesFull27ChannelSsm2LoggingAndMapsObdTimeoutToNoDataOverNativeDviLink() throws IOException {
        var mock = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12450, null, 0x31);
        mock.setRespondPendingOnce(true);
        var dvi = new ObdxDviTransport(mock);
        try (var link = new ObdxDviLink(dvi)) {
            var diag = new VxDiagnostics(link);
            String id = diag.initialize();
            assertEquals("OBDX Pro VX v2.1 [DVI]", id);
            assertEquals("AE5R200V", diag.calibrationId());
            dvi.bindCalibrationId("AE5R200V");
            assertEquals(12.45, dvi.readDlcVoltage(), 0.001);

            VxDiagnostics.Sample obd = diag.sample();
            assertEquals(0.0, obd.rpm(), 0.001);
            assertEquals(21.0, obd.coolantC(), 0.01);

            var ssm = new Ssm2Logger(link, "AE5R200V");
            ssm.configureLongMessages();
            assertTrue(ssm.probeExtendedRam());
            assertEquals(27, ssm.getChannels().size());
            Ssm2Logger.Sample s = ssm.sample();
            assertEquals(1.0, s.get("iam"), 0.0001);
            assertEquals(14.7, s.get("afr"), 0.01);
        }

        // ECU timeout on 0904 (zero bytes after ACK) returns empty calibration ID (NO DATA) rather than throwing
        var silentCalMock = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12400, null, 0x31);
        silentCalMock.setSuppressCanResponseForService(0x09);
        try (var link = new ObdxDviLink(new ObdxDviTransport(silentCalMock))) {
            var diag = new VxDiagnostics(link);
            diag.initialize();
            assertEquals("", diag.calibrationId());
        }

        // Truncated DVI frame after ACK must throw IOException, NOT silently return NO DATA!
        var baseTrunc = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12400, null, 0x31);
        ObdxDviTransport.ByteStream truncatedAfterAck = new ObdxDviTransport.ByteStream() {
            final java.util.ArrayDeque<Byte> extra = new java.util.ArrayDeque<>();
            @Override
            public void write(byte[] data) throws IOException {
                if (data.length >= 8 && (data[0] & 0xFF) == 0x10 && (data[6] & 0xFF) == 0x09) {
                    // ACK + truncated 08 RX frame (declared len 0x17, only 2 bytes supplied)
                    for (byte b : new byte[]{0x20, 0x01, 0x00, (byte) 0xDE, 0x08, 0x17, 0x00, 0x00}) extra.addLast(b);
                    return;
                }
                baseTrunc.write(data);
            }
            @Override
            public int read(byte[] buf, int off, int len, int timeoutMs) throws IOException {
                if (!extra.isEmpty()) {
                    int n = 0;
                    while (n < len && !extra.isEmpty()) buf[off + n++] = extra.removeFirst();
                    return n;
                }
                return baseTrunc.read(buf, off, len, timeoutMs);
            }
            @Override public void flushInput() { extra.clear(); baseTrunc.flushInput(); }
            @Override public void close() { baseTrunc.close(); }
        };
        try (var link = new ObdxDviLink(new ObdxDviTransport(truncatedAfterAck))) {
            var diag = new VxDiagnostics(link);
            diag.initialize();
            assertThrows(IOException.class, diag::calibrationId, "Truncated DVI frame must NOT become NO DATA");
        }

        // R3: Duplicate post-ACK same-service response (even with an intervening unrelated 7E9 frame and
        // separate read boundary via readAvailable!) MUST be rejected!
        var baseDup = new MockObdxDviStream("OBDX Pro VX v2.1", "AE5R200V", 12400, null, 0x31);
        ObdxDviTransport.ByteStream dupAfterAck = new ObdxDviTransport.ByteStream() {
            final java.util.ArrayDeque<Byte> firstChunk = new java.util.ArrayDeque<>();
            final java.util.ArrayDeque<Byte> secondChunk = new java.util.ArrayDeque<>();
            @Override
            public void write(byte[] data) throws IOException {
                if (data.length >= 8 && (data[0] & 0xFF) == 0x10 && (data[6] & 0xFF) == 0xA0) {
                    for (byte b : ObdxDviTransport.buildShortFrame(0x20, (byte) 0x00)) firstChunk.addLast(b);
                    for (byte b : ObdxDviTransport.buildShortFrame(0x08, (byte) 0, (byte) 0, (byte) 7, (byte) 0xE8, (byte) 0xE0, (byte) 0x11, (byte) 0x22)) firstChunk.addLast(b);
                    // Put intervening unrelated 7E9 frame + second 7E8 duplicate in a separate OS buffer read!
                    for (byte b : ObdxDviTransport.buildShortFrame(0x08, (byte) 0, (byte) 0, (byte) 7, (byte) 0xE9, (byte) 0x41, (byte) 0x0C, (byte) 0x00)) secondChunk.addLast(b);
                    for (byte b : ObdxDviTransport.buildShortFrame(0x08, (byte) 0, (byte) 0, (byte) 7, (byte) 0xE8, (byte) 0xE0, (byte) 0x33, (byte) 0x44)) secondChunk.addLast(b);
                    return;
                }
                baseDup.write(data);
            }
            @Override
            public int read(byte[] buf, int off, int len, int timeoutMs) throws IOException {
                if (!firstChunk.isEmpty()) {
                    int n = 0;
                    while (n < len && !firstChunk.isEmpty()) buf[off + n++] = firstChunk.removeFirst();
                    return n;
                }
                return baseDup.read(buf, off, len, timeoutMs);
            }
            @Override
            public int readAvailable(byte[] buf, int off, int len) throws IOException {
                if (!secondChunk.isEmpty()) {
                    int n = 0;
                    while (n < len && !secondChunk.isEmpty()) buf[off + n++] = secondChunk.removeFirst();
                    return n;
                }
                return baseDup.readAvailable(buf, off, len);
            }
            @Override public void flushInput() { firstChunk.clear(); secondChunk.clear(); baseDup.flushInput(); }
            @Override public void close() { baseDup.close(); }
        };
        try (var dupDvi = new ObdxDviTransport(dupAfterAck)) {
            dupDvi.initializeHscanIsoTp();
            IOException ex = assertThrows(IOException.class, () ->
                    dupDvi.transactIsoTp(0x7E0, 0x7E8, new byte[]{(byte) 0xA0, 0x00, 0x00, 0x00, 0x02, 0x01}, 1000));
            assertTrue(ex.getMessage().contains("duplicate"), ex.getMessage());
        }
    }
}
