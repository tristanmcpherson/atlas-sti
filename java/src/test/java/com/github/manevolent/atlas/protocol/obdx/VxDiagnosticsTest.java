package com.github.manevolent.atlas.protocol.obdx;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VxDiagnosticsTest {
    private static final String CAL = "7E8 10 13 49 04 01 41 45 35\r\n"
            + "7E8 21 4C 37 30 30 56 00 00\r\n7E8 22 00 00 00 00 00 00 AA";

    private static class Adapter implements VxDiagnostics.Link {
        final List<String> commands = new ArrayList<>();
        String calibration = CAL;
        String rpm = "7E8 04 41 0C 2E E1 00 00 00";

        @Override
        public String exchange(String command) throws IOException {
            commands.add(command);
            return switch (command) {
                case "ATZ" -> "ATZ \r\nOK\r";
                case "ATI" -> "OBDX Pro VX\r";
                case "ATE0", "ATH1", "ATM0", "ATTP6", "ATSH7E0" -> "OK\r\n";
                case "0904" -> calibration;
                case "010C" -> rpm;
                case "0105" -> "7e803410586";
                case "010F" -> "7E8 03 41 0F 1E";
                case "010B" -> "7E8 03 41 0B BF";
                case "0110" -> "7E8 04 41 10 82 12";
                case "0111" -> "7E8 03 41 11 CC";
                case "010D" -> "NO DATA";
                default -> throw new AssertionError("Unexpected command " + command);
            };
        }
    }

    @Test
    void configuresTemporaryCanSessionAndReadsOnlyTheEngineId() throws IOException {
        Adapter adapter = new Adapter();
        VxDiagnostics vx = new VxDiagnostics(adapter);
        assertThrows(IOException.class, vx::sample);
        assertTrue(adapter.commands.isEmpty());
        assertEquals("OBDX Pro VX", vx.initialize());
        adapter.calibration = "0904\rSEARCHING...\r7E9 03 7F 09 12\r" + CAL;
        assertEquals("AE5L700V", vx.calibrationId());
        assertEquals(List.of("ATZ", "ATE0", "ATI", "ATH1", "ATM0", "ATTP6", "ATSH7E0", "0904"),
                adapter.commands);
        adapter.calibration = CAL.replace("00", "20").replace(" ", "");
        assertEquals("AE5L700V", vx.calibrationId());
    }

    @Test
    void separatesUnsupportedCalIdFromCorruptOrLostReplies() throws IOException {
        Adapter adapter = new Adapter();
        VxDiagnostics vx = new VxDiagnostics(adapter);
        vx.initialize();
        for (String unsupported : List.of("NO DATA", "7E8 03 7F 09 12 00 00 00 00")) {
            adapter.calibration = unsupported;
            assertEquals("", vx.calibrationId());
        }
        for (String invalid : List.of("", "CAN ERROR", "7E8 03 7F 01 12", "7E8 03 7F 09",
                CAL.replace("7E8", "7E9"), CAL.replace("21", "22"), CAL.replace("49 04", "49 02"),
                CAL.replace("04 01", "04 02"), CAL.replace("13", "14"), CAL.substring(0, 35),
                CAL.replace("45", "FF"), CAL + "\r" + CAL)) {
            adapter.calibration = invalid;
            assertThrows(IOException.class, vx::calibrationId, invalid);
        }
    }

    @Test
    void decodesUnsignedDataAndSkipsUnavailablePidsUntilReconnect() throws IOException {
        Adapter adapter = new Adapter();
        VxDiagnostics vx = new VxDiagnostics(adapter);
        vx.initialize();
        VxDiagnostics.Sample s = vx.sample();
        assertEquals(3000.25, s.rpm());
        assertEquals(94, s.coolantC());
        assertEquals(-10, s.intakeC());
        assertEquals(191, s.mapKpa());
        assertEquals(332.98, s.mafGps(), 0.001);
        assertEquals(80, s.throttlePct());
        assertTrue(Double.isNaN(s.speedKph()));
        adapter.rpm = "7E8 04 41 0C 00 00";
        assertEquals(0, vx.sample().rpm());
        assertEquals(1, Collections.frequency(adapter.commands, "010D"));
        vx.initialize();
        vx.sample();
        assertEquals(2, Collections.frequency(adapter.commands, "010D"));
        for (String bad : List.of("NO DATA", "7E8 04 41 10 11 22", "7E8 04 41 0C FF")) {
            adapter.rpm = bad;
            assertThrows(IOException.class, vx::sample);
        }
    }

    @Test
    void abortsOnRejectedSetupOrLostPrompt() throws IOException {
        Adapter adapter = new Adapter();
        VxDiagnostics vx = new VxDiagnostics(command -> command.equals("ATTP6") ? "?" : adapter.exchange(command));
        assertTrue(assertThrows(IOException.class, vx::initialize).getMessage().contains("ATTP6"));
        assertThrows(IOException.class, vx::sample);
        VxDiagnostics timeout = new VxDiagnostics(command -> {
            if (command.equals("0904")) throw new IOException("Missing prompt");
            return adapter.exchange(command);
        });
        timeout.initialize();
        assertEquals("Missing prompt", assertThrows(IOException.class, timeout::calibrationId).getMessage());
    }
}
