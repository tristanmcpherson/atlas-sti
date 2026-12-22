package com.github.manevolent.atlas.protocol.obdx;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class VxLogTest {
    @Test
    void savesMissingDataAsBlankAndNeverReplacesLogs(@TempDir Path dir) throws IOException {
        Path path = dir.resolve("readings.csv");
        try (VxLog log = new VxLog(path)) {
            log.append(Instant.EPOCH, new VxDiagnostics.Sample(2000, 90, 10, 100, 25, 20, Double.NaN));
            assertEquals(2, Files.readAllLines(path).size());
        }
        assertThrows(FileAlreadyExistsException.class, () -> new VxLog(path));
        var rows = Files.readAllLines(path);
        assertEquals("utc,rpm,coolant_c,intake_c,map_kpa_absolute,maf_g_s,throttle_pct,speed_kph", rows.getFirst());
        assertEquals("1970-01-01T00:00:00Z,2000.0,90.0,10.0,100.0,25.0,20.0,", rows.getLast());
    }
}
