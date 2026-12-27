package com.github.manevolent.atlas.logic.subaru.flight;

import com.github.manevolent.atlas.protocol.obdx.Ssm2Logger;
import com.github.manevolent.atlas.protocol.obdx.StiCylinderWatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;
import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Source.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class CylinderRecorderTest {
    @TempDir Path folder;

    private CylinderRecorder recorder() {
        return new CylinderRecorder(folder.resolve("log.csv"), "AE5R100V", SYNTHETIC);
    }

    private Ssm2Logger.Sample counts(double c1, double c4) {
        return new Ssm2Logger.Sample(StiCylinderWatch.CHANNELS,
                Map.of("rpm", 4200.0, "map_kpa_abs", 191.0, "baro_kpa_abs", 99.0, "afr", 14.7,
                        "roughness_cyl1", c1, "roughness_cyl2", 2.0, "roughness_cyl3", 3.0, "roughness_cyl4", c4));
    }

    @Test void scriptedGroupedPacketsProduceOneFocusedClipWithAnIndependentlyReproducibleDigest() throws IOException {
        Path file = CylinderRecorderDemo.write(folder);
        var session = FlightIO.read(file);
        var clip = session.capture();
        assertEquals(SYNTHETIC, clip.source());
        assertEquals(161, clip.size());
        assertEquals(1000, clip.at(0).ms());
        assertEquals(9000, clip.frames().getLast().ms());
        assertEquals(6000L, session.triggerMs());
        assertEquals("Roughness • C4 +1", session.triggerLabel());
        assertEquals(0, clip.at(99).get(R4));
        assertEquals(1, clip.at(100).get(R4));
        assertEquals(3, clip.at(115).get(R4));
        assertEquals(0, clip.at(150).get(R4));
        assertEquals(5440, clip.at(100).get(RPM));
        assertEquals(106.0 / 128, clip.at(100).get(LAMBDA), 1e-12);
        assertFalse(clip.has(DIFF));
        var events = FlightEvents.find(session);
        assertEquals(6000, FlightEvents.focus(session, events).ms());
        assertTrue(clip.notes().contains("normalized sample rows"));
        var lines = Files.readAllLines(file);
        var rows = String.join("\n", lines.subList(2, lines.size())) + "\n";
        assertEquals(clip.sha256(), FlightIO.digest(rows.getBytes(UTF_8)));
    }

    @Test void storedCountsSaturationResetsBadValuesAndGapsDoNotProduceArtificialRises() {
        try (var recorder = recorder()) {
            recorder.accept(0, counts(14, 255));
            recorder.accept(100, counts(14, 255));
            recorder.accept(200, counts(0, 0));
            recorder.accept(451, counts(255, 12)); // New baseline after 251 ms.
            recorder.accept(551, counts(255, 12));
            recorder.accept(651, counts(0, 0));
            recorder.accept(751, counts(Double.NaN, 12));
            recorder.accept(851, counts(3, 12));
            recorder.accept(951, counts(3.5, 13));
            recorder.accept(1051, counts(3, 16));
            recorder.accept(1151, counts(256, 19));
            recorder.accept(1251, counts(5, 19));
            recorder.accept(1251, counts(6, 20));
            recorder.accept(1351, counts(9, 27));
            assertTrue(recorder.status().contains("Skipped 4"));
            assertEquals(0, recorder.savedCount());
        }
        assertEquals(0, folder.toFile().list().length);
    }

    @Test void interruptedStopFlushesPendingClipAndDoesNotOverwriteAnExistingFile() throws IOException {
        var existing = Files.writeString(folder.resolve("log-roughness-50ms.flight"), "Keep this clip");
        var recorder = recorder();
        try (recorder) {
            recorder.accept(0, counts(254, 7));
            recorder.accept(50, counts(255, 9));
            recorder.accept(100, counts(255, 9));
            Thread.currentThread().interrupt();
        } finally {
            assertTrue(Thread.interrupted(), "Stop interruption must be preserved while draining the writer");
        }
        recorder.close();
        assertThrows(IllegalStateException.class, () -> recorder.accept(150, counts(255, 9)));
        assertEquals("Keep this clip", Files.readString(existing));
        assertEquals(1, recorder.savedCount());
        assertEquals("log-roughness-50ms-2.flight", recorder.latestPath().getFileName().toString());
        var session = FlightIO.read(recorder.latestPath());
        assertEquals("Roughness • C1 +1, C4 +2", session.triggerLabel());
        assertTrue(session.capture().notes().contains("Partial post-window"));
        assertEquals(3, session.capture().size());
        assertEquals(1.0, session.capture().at(1).get(LAMBDA));
        assertEquals(255, session.capture().at(1).get(R1));
    }

    @Test void gapEndsPendingClipAndRequiresANewPair() throws IOException {
        var recorder = recorder();
        try (recorder) {
            recorder.accept(0, counts(0, 0));
            recorder.accept(100, counts(1, 0));
            recorder.accept(200, counts(1, 0));
            recorder.accept(700, counts(11, 3));
            recorder.accept(800, counts(11, 4));
        }
        assertEquals(2, recorder.savedCount());
        var first = FlightIO.read(folder.resolve("log-roughness-100ms.flight"));
        assertTrue(first.capture().notes().contains("recording gap"));
        assertEquals(200, first.capture().frames().getLast().ms());
        var second = FlightIO.read(recorder.latestPath());
        assertEquals(700, second.capture().at(0).ms());
        assertEquals(800L, second.triggerMs());
        assertEquals("Roughness • C4 +1", second.triggerLabel());
    }

    @Test void aBurstDoesNotExtendThePostWindowAndOneQuietSecondRearmsIt() throws IOException {
        var recorder = recorder();
        try (recorder) {
            for (int t = 0; t <= 4000; t += 100) recorder.accept(t, counts(t / 100, 0));
            for (int t = 4100; t <= 4900; t += 100) recorder.accept(t, counts(40, 0));
            recorder.accept(5000, counts(40, 3));
            recorder.accept(5100, counts(40, 3));
        }
        assertEquals(2, recorder.savedCount());
        var first = FlightIO.read(folder.resolve("log-roughness-100ms.flight"));
        assertEquals(3100, first.capture().frames().getLast().ms());
        assertFalse(first.capture().notes().contains("Partial"));
        var second = FlightIO.read(recorder.latestPath());
        assertEquals(5000L, second.triggerMs());
        assertEquals("Roughness • C4 +3", second.triggerLabel());
    }

    @Test void failedWriterIsReportedWithoutFailingAcquisition() {
        assertThrows(IllegalArgumentException.class,
                () -> new CylinderRecorder(folder.resolve("log.csv"), "AE5R101V", SSM2));
        assertThrows(IllegalArgumentException.class,
                () -> new CylinderRecorder(folder.resolve("log.csv"), "AE5R200V", HALTECH));
        var recorder = new CylinderRecorder(folder.resolve("missing/log.csv"), "AE5R200V", SYNTHETIC);
        try (recorder) {
            for (int i = 0; i < 48; i++) recorder.accept(100L * i, counts(0, i == 0 ? 0 : 1));
        }
        assertTrue(recorder.status().contains("Clip save failed"));
        assertEquals(0, recorder.savedCount());
    }
}
