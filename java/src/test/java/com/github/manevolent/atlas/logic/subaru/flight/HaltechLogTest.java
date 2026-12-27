package com.github.manevolent.atlas.logic.subaru.flight;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;
import static org.junit.jupiter.api.Assertions.*;

class HaltechLogTest {
    @TempDir Path dir;

    private static final String MARKER = "%DataLog%\nDataLogVersion : 1.1\n";
    private static final String RPM_META = "Channel : Speed\nID : 384\nType : EngineSpeed\n";
    private static final String MAP_META = "Channel : predicted?\nID : 224\nType : Raw\n";
    private static final String START = "Log : 20260422 12:00:00\n";

    private Flight.Capture read(String text) throws IOException {
        Path path = Files.writeString(dir.resolve("capture.csv"), text, StandardCharsets.UTF_8);
        return HaltechLog.read(path);
    }

    @Test
    void bindsIdsNotLabelsAndDecodesUnitsAcrossMixedSampleRates() throws Exception {
        String input = ("\uFEFF" + MARKER + MAP_META + "DisplayMaxMin : 5000,0\n" + RPM_META + """
                Channel : RPM
                ID : 15985
                Type : Pressure
                Channel : Charge
                ID : 228
                Type : Temperature
                Channel : Diff
                ID : 421
                Type : AbsPressure
                Channel : Calibration
                ID : 8018
                Type : AFR
                Channel : Blend
                ID : 285
                Type : Percentage
                Channel : Knock
                ID : 15597
                Type : Decibel
                Channel : Trim
                ID : 15634
                Type : Angle
                Channel : Time
                ID : 600
                Type : Time_us
                Channel : Duty
                ID : 12214
                Type : Percentage
                Log : 20260422 12:00:00
                12:00:00.003,2300,3500,2150,3032,3998,870,712,543,-21,12987,776
                12:00:00.052,,3560,,,,,,,,,
                12:00:00.053,2450,,,,,,,,,,
                12:00:00.053,,,,,,845,,,,,
                12:00:00.054,3000,3650,,,,,,,,,
                """).replace("\n", "\r\n").stripTrailing();
        Flight.Capture capture = read(input);
        assertEquals("capture.csv", capture.name());
        assertEquals(Flight.Source.HALTECH, capture.source());
        byte[] sha = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
        assertEquals(HexFormat.of().formatHex(sha), capture.sha256());
        assertEquals(2, capture.size());
        assertEquals(0, capture.at(0).ms());
        assertEquals(230, capture.at(0).get(MAP));
        assertEquals(3500, capture.at(0).get(RPM));
        // Same-timestamp rows are combined. Nothing at .054 can affect .053.
        Flight.Frame current = capture.at(1);
        assertEquals(50, current.ms());
        assertEquals(245, current.get(MAP));
        assertEquals(3560, current.get(RPM));
        assertEquals(30.05, current.get(IAT));
        assertEquals(399.8, current.get(DIFF));
        assertEquals(.845, current.get(LAMBDA));
        assertEquals(71.2, current.get(BLEND));
        assertEquals(543, current.get(K4));
        assertEquals(-2.1, current.get(TRIM2));
        assertEquals(12.987, current.get(IPW));
        assertEquals(77.6, current.get(DUTY));
        assertFalse(current.has(MAF));
        assertFalse(current.has(K1));
    }

    @Test
    void matchesCylinderNumbersEvenWhenSignalAndTrimColumnsHaveOppositeOrders() throws Exception {
        StringBuilder header = new StringBuilder(MARKER + RPM_META);
        for (int id : new int[]{15585, 15589, 15593, 15597}) {
            header.append("Channel : Knock\nID : ").append(id).append("\nType : Decibel\n");
        }
        for (int id : new int[]{15636, 15635, 15634, 15633}) {
            header.append("Channel : Trim\nID : ").append(id).append("\nType : Angle\n");
        }
        Flight.Frame frame = read(header + START + "12:00:00.000,3400,15,42,65,11,0,-25,-10,0\n").at(0);
        assertArrayEquals(new double[]{15, 42, 65, 11},
                new double[]{frame.get(K1), frame.get(K2), frame.get(K3), frame.get(K4)});
        assertArrayEquals(new double[]{0, -1, -2.5, 0},
                new double[]{frame.get(TRIM1), frame.get(TRIM2), frame.get(TRIM3), frame.get(TRIM4)});
        assertFalse(frame.has(MAP));
    }

    @Test
    void missingValuesExpireByChannelButExplicitInvalidsClearImmediately() throws Exception {
        Flight.Capture capture = read(MARKER + RPM_META + MAP_META + """
                Channel : Blend
                ID : 285
                Type : Percentage
                Channel : Air
                ID : 228
                Type : Temperature
                Channel : Lambda
                ID : 8018
                Type : AFR
                Log : 20260422 12:00:00
                12:00:00.000,3000,1234,812,3010,888
                12:00:00.025,,65535,,,-2147483617
                12:00:00.075,,1980,,,2500
                12:00:00.155,3500,,,,891
                12:00:00.300,3550,2100,,,824
                """);
        assertEquals(3000, capture.at(1).get(RPM));
        assertFalse(capture.at(1).has(MAP));
        assertFalse(capture.at(1).has(LAMBDA));
        assertFalse(capture.at(2).has(RPM));
        assertFalse(capture.at(2).has(LAMBDA));
        assertEquals(198.0, capture.at(2).get(MAP));
        assertTrue(capture.at(3).has(IAT));
        assertFalse(capture.at(4).has(IAT));
        assertTrue(capture.at(5).has(BLEND));
        assertFalse(capture.at(6).has(BLEND));
        assertEquals(.824, capture.at(6).get(LAMBDA));
    }

    @Test
    void rollsOverMidnightAndRetainsElapsedTimeWithoutExpandingLongGaps() throws Exception {
        Flight.Capture capture = read(MARKER + RPM_META + MAP_META + START + """
                23:59:59.975,1550,1450
                00:00:00.025,1600,1550
                00:10:00.020,2000,
                00:10:00.025,2050,
                """);
        assertEquals(1600, capture.at(1).get(RPM));
        assertTrue(capture.size() < 12);
        Flight.Frame end = capture.at(capture.size() - 1);
        assertEquals(600_050, end.ms());
        assertEquals(2050, end.get(RPM));
        assertFalse(end.has(MAP));
        assertFalse(capture.at(capture.size() - 2).has(RPM));
    }

    @Test
    void nativeWindowRetainsBriefPeaksAndPriorFreshValuesWithoutUsingFutureRows() throws Exception {
        Path path = Files.writeString(dir.resolve("peak.csv"), MARKER + RPM_META + MAP_META + START + """
                12:00:00.001,3000,1750
                12:00:00.010,3100,
                12:00:00.013,3150,
                12:00:00.013,,1990
                12:00:00.017,3190,
                12:00:00.021,3200,1800
                12:00:00.051,3350,
                """);
        Flight.Capture overview = HaltechLog.read(path);
        Flight.Capture window = HaltechLog.readWindow(path, 9, 16);
        assertEquals(overview.sha256(), window.sha256());
        assertEquals(180, overview.at(1).get(MAP));
        assertEquals(List.of(9L, 12L, 16L), window.frames().stream().map(Flight.Frame::ms).toList());
        assertEquals(175, window.at(0).get(MAP));
        assertEquals(3150, window.at(1).get(RPM));
        assertEquals(199, window.at(1).get(MAP));
        assertEquals(199, window.at(2).get(MAP));
        assertEquals(3190, window.at(2).get(RPM));
        assertEquals(1, HaltechLog.readWindow(path, 50, 50).size());
    }

    @Test
    void nativeWindowSkipsGapsAndChecksBoundsAndExpiryAcrossMidnight() throws Exception {
        Path path = Files.writeString(dir.resolve("sparse.csv"), MARKER + RPM_META + MAP_META + START + """
                23:59:59.995,1500,1000
                00:00:00.000,1510,
                00:00:00.990,1600,
                00:00:00.992,1610,1150
                00:00:00.993,,65535
                """);
        Flight.Capture window = HaltechLog.readWindow(path, 5, 30_005);
        assertEquals(List.of(5L, 995L, 997L, 998L), window.frames().stream().map(Flight.Frame::ms).toList());
        assertEquals(100, window.at(0).get(MAP));
        assertFalse(window.at(1).has(MAP));
        assertEquals(115, window.at(2).get(MAP));
        assertFalse(window.at(3).has(MAP));
        assertFalse(HaltechLog.readWindow(path, 995, 995).at(0).has(MAP));
        assertThrows(IOException.class, () -> HaltechLog.readWindow(path, 6, 994));
        assertThrows(IOException.class, () -> HaltechLog.readWindow(path, 0, 30_001));
        assertThrows(IOException.class, () -> HaltechLog.readWindow(path, -1, 10));
        assertThrows(IOException.class, () -> HaltechLog.readWindow(path, 10, 0));
    }

    @Test
    void rejectsAmbiguousMalformedAndTruncatedData() {
        String header = MARKER + RPM_META + MAP_META + START;
        String row = "12:00:00.000,2300,1400\n";
        for (String input : List.of(
                RPM_META + MAP_META + row,
                "\n" + RPM_META + MAP_META + row,
                MARKER + MAP_META + START + row,
                MARKER + RPM_META + RPM_META + START + row,
                MARKER + RPM_META.replace("EngineSpeed", "Percentage") + MAP_META + START + row,
                MARKER + "Channel : unknown\n" + RPM_META + MAP_META + START + row,
                header + "12:00:00.000,2300\n",
                header + "12:00:00.000,2300,1400,\n",
                header + "12:00:00.000,2300,X\n",
                header + "12:00:00.000,65535,1000\n",
                header + "12:00:60.000,123,2000\n",
                header + row + "11:59:59.000,2400,1500\n",
                header + row + "X".repeat(65_536))) {
            assertThrows(IOException.class, () -> read(input), () -> input.substring(0, Math.min(input.length(), 300)));
        }
    }

    @Test
    void cancellationDoesNotClearThreadInterrupt() throws Exception {
        Path file = Files.writeString(dir.resolve("cancel.csv"), MARKER + RPM_META + START + "12:00:00.000,2100");
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> HaltechLog.read(file));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
