package com.github.manevolent.atlas.protocol.obdx;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class VxBoundaryTest {
    @Test
    void rejectsControlCharactersAndCommandsOutsideTheReadList() throws IOException {
        for (String command : List.of("", " ", "\r", "0904\n", "ATI\r010C", "AT", "010C ", "010c",
                "0100", "0902", "AT SP 6", "010C\u0000", "ATSH000", "arbitrary")) {
            assertThrows(IOException.class, () -> VxSerialLink.encodeRequest(command));
        }
        // Exhaustively check the short numeric command space, without opening a port.
        var expected = List.of("0105","010B","010C","010D","010F","0110","0111","0904");
        var accepted = new ArrayList<String>();
        for (int i = 0; i < 65536; i++) {
            String command = java.util.HexFormat.of().withUpperCase().toHexDigits((short)i);
            try {
                byte[] bytes = VxSerialLink.encodeRequest(command);
                assertEquals(command + "\r", new String(bytes, StandardCharsets.US_ASCII));
                accepted.add(command);
            } catch (IOException blocked) {
                // Not in the transport allowlist.
            }
        }
        assertEquals(expected, accepted);
    }

    @Test
    void usbIdentityUsesOnlyAtiAndDemoCanReadAStoppedEngine() throws IOException {
        var trace = new ArrayList<String>();
        var fixture = new StiDemo();
        var vx = new VxDiagnostics(command -> {
            trace.add(new String(VxSerialLink.encodeRequest(command), StandardCharsets.US_ASCII));
            return fixture.exchange(command);
        });
        assertTrue(vx.adapterIdentity().contains("simulation"));
        assertThrows(IOException.class, vx::calibrationId);
        assertEquals(List.of("ATI\r"), trace);
        vx.initialize();
        assertEquals("AE5R200V", vx.calibrationId());
        assertEquals(0.0, vx.sample().rpm());
        assertEquals(16, trace.size());
    }

    @Test
    void keepsElevenCharacterIdsIntact() throws IOException {
        var fixture = new StiDemo();
        var vx = new VxDiagnostics(command -> command.equals("0904")
                ? "7E8 10 13 49 04 01 41 45 35\r7E8 21 5A 38 30 30 41 30 30\r7E8 22 47 00 00 00 00 00 00"
                : fixture.exchange(command));
        vx.initialize();
        assertEquals("AE5Z800A00G", vx.calibrationId());
    }
}
