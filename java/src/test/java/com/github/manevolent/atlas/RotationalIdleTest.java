package com.github.manevolent.atlas;

import com.github.manevolent.atlas.logic.subaru.IdleSimulation;
import com.github.manevolent.atlas.logic.subaru.IdleSimulation.Profile;
import com.github.manevolent.atlas.logic.subaru.RotationalIdle;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static com.github.manevolent.atlas.logic.subaru.RotationalIdle.*;
import static com.github.manevolent.atlas.logic.subaru.RotationalIdle.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

class RotationalIdleTest {
    private static final int[] ORDER = {1, 3, 2, 4};

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void onlyMatchingImagesSupplyTheSharedWarmIdleReference() throws IOException {
        Path images = Path.of(System.getenv("STI_ROM_DIR"));
        assertTrue(StiRom.warmIdleReference(null).isEmpty());
        for (String id : List.of("AE5L500V", "AE5L700V", "AE5R100V", "AE5R200V")) {
            byte[] original = Files.readAllBytes(images.resolve(id + ".hex"));
            var project = StiRom.load(images.resolve(id + ".hex"));
            var ref = project.getCalibrations().getFirst();
            assertEquals(700, StiRom.warmIdleReference(ref).orElseThrow(), id);
            var edited = StiRom.createEditableCopy(project, ref, "Test");
            project.findTableByName(StiRom.catalogTableName("maf")).setCell(edited, 12.5f, 10);
            assertTrue(StiRom.warmIdleReference(edited).isEmpty());
            assertArrayEquals(original, ref.readFully());
            assertArrayEquals(original, ref.getSource().readFully());
        }
        var later = StiRom.load(images.resolve("AE5Z800A.hex"));
        assertTrue(StiRom.warmIdleReference(later.getCalibrations().getFirst()).isEmpty());
    }

    @Test void sittingExactlyAtTargetCannotCreateArtificialRpmHeadroom() {
        var model = new RotationalIdle(5);
        for (int i = 0; i < 200; i++) {
            var d = model.step(sample(i, i >= 31, 900, ALL));
            if (i >= 31) assertEquals(WAIT, d.phase());
            assertFalse(d.skip());
        }
    }

    private static Event sample(int index, boolean on, int rpm, int permits) {
        return new Event(index * 25, index, ORDER[index % 4], on ? 1 : 0, permits, rpm, 900, 85);
    }

    @Test void allCadencesRotateAcrossEveryCylinderAndExpireBeforeAnotherCut() {
        for (int interval : List.of(5, 9, 13)) {
            RotationalIdle model = new RotationalIdle(interval);
            int lastSkip = -1, skipped = 0;
            for (int i = 0; i < 500; i++) {
                Event event = sample(i, i >= 31, 950, ALL);
                Decision d = model.step(event);
                assertEquals(i < 30 ? QUALIFY : i == 30 ? READY : i < 431 ? ACTIVE : LOCKED, d.phase());
                if (d.skip()) {
                    assertEquals(ACTIVE, d.phase());
                    assertEquals(ORDER[skipped++ % 4], event.cylinder());
                    if (lastSkip >= 0) assertEquals(interval, i - lastSkip);
                    else assertTrue(i - 31 >= interval - 1);
                    lastSkip = i;
                }
            }
            assertTrue(skipped >= 29);
        }
    }

    @Test void invalidCadencesAndHeldHighAtStartupStayLocked() {
        for (int n : List.of(-1, 0, 4, 5, 8, 12, 256)) {
            RotationalIdle model = new RotationalIdle(n);
            for (int i = 0; i < 500; i++) {
                Decision d = model.step(sample(i, n == 5 || i >= 40, 1000, ALL));
                assertEquals(LOCKED, d.phase());
                assertFalse(d.skip());
            }
        }
    }

    @Test void everyLostConditionBlocksTheDueEventAndRequiresANewSwitchEdge() {
        for (Permit permit : Permit.values()) {
            RotationalIdle model = new RotationalIdle(5);
            for (int i = 0; i <= 90; i++) {
                boolean on = (i >= 31 && i < 50) || i >= 81;
                Decision d = model.step(sample(i, on, 950, i == 36 ? ALL ^ permit.bit() : ALL));
                if (i >= 36 && i < 50) assertEquals(LOCKED, d.phase(), permit.label);
                if (i < 88) assertFalse(d.skip());
                if (i == 88) assertTrue(d.skip());
            }
        }
    }

    @Test void anRpmDipPausesTheSequenceWithoutRestartingItOnNumberOne() {
        RotationalIdle model = new RotationalIdle(5);
        List<Integer> skipped = new ArrayList<>();
        for (int i = 0; i < 83; i++) {
            int speed = i < 40 || i >= 55 ? 925 : i == 40 ? 875 : 924;
            Event event = sample(i, i >= 31, speed, ALL);
            var d = model.step(event);
            if (i >= 40 && i < 55) assertEquals(WAIT, d.phase());
            if (d.skip()) skipped.add(event.cylinder());
        }
        assertEquals(List.of(1,3,2,4,1,3), skipped);
    }

    @Test void staleOrMisorderedSamplesNeverProduceARequest() {
        for (int fault = 0; fault < 6; fault++) {
            RotationalIdle model = new RotationalIdle(5);
            for (int i = 0; i < 36; i++) model.step(sample(i, i >= 31, 950, ALL));
            var bad = new Event(fault == 0 ? 1040 : 900, fault == 1 ? 35 : 36, fault == 2 ? 4 : 1,
                    fault == 3 ? 2 : 1, ALL, fault == 4 ? 790 : 950, 900, fault == 5 ? 111 : 85);
            Decision d = model.step(bad);
            assertEquals(LOCKED, d.phase());
            assertFalse(d.skip());
        }
    }

    @Test void profilesBindToTheFullIdAndNeverSaveTheSwitchOrReplaceFiles(@TempDir Path tmp) throws IOException {
        var p = new Profile("AE5Z800A00G", 5, 975, 800, 82);
        Path file = tmp.resolve("sample.ri.json");
        p.save(file);
        assertEquals(p, Profile.load(file, p.calibration()));
        assertThrows(IOException.class, () -> Profile.load(file, "AE5Z800A"));
        assertThrows(IOException.class, () -> p.save(tmp.resolve("not-a-profile.bin")));
        assertThrows(FileAlreadyExistsException.class, () -> Profile.demo(p.calibration()).save(file));
        String valid = Files.readString(file);
        assertFalse(valid.contains("switch"));
        for (String bad : List.of(valid + "{}", valid.replace("5,", "4,"),
                valid.replaceFirst("\\{", "{\"switch\":true,"),
                valid.replaceFirst("\\{", "{\"rpm\":900,"), valid.replace("975", "\"975\""))) {
            Path malformed = Files.writeString(tmp.resolve("bad.ri.json"), bad);
            assertThrows(IOException.class, () -> Profile.load(malformed, p.calibration()), bad);
        }
        assertEquals(p, Profile.load(file, p.calibration()));
    }

    @Test void exportedTraceDistinguishesSimulationAndNeverOverwritesFiles(@TempDir Path tmp) throws IOException {
        Profile p = Profile.demo("AE5L500V");
        IdleSimulation sim = new IdleSimulation(p);
        for (int i = 0; i < 160; i++) sim.advance(p, i > 30, ALL);
        var file = tmp.resolve("events.csv");
        sim.saveTrace(file);
        var lines = Files.readAllLines(file);
        assertEquals(161, lines.size());
        assertTrue(lines.getFirst().contains("omit_fuel"));
        assertTrue(lines.get(1).startsWith("simulation,AE5L500V,9,0,0,1,0,1023,"));
        assertTrue(lines.stream().anyMatch(line -> line.contains(",ACTIVE,1,")));
        assertThrows(FileAlreadyExistsException.class, () -> sim.saveTrace(file));
        assertThrows(IOException.class, () -> sim.saveTrace(tmp.resolve("output.bin")));
        for (int i = 0; i < 1100; i++) sim.advance(p, false, ALL);
        assertEquals(IdleSimulation.TRACE_LIMIT, sim.frames().size());
        assertEquals(lines, Files.readAllLines(file));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ATLAS_IDLE_TRACE", matches = ".+")
    void nativeModelAgreesAcrossWrapFaultsHysteresisAndRearming(@TempDir Path tmp) throws Exception {
        var rng = new Random(0x5AFE2013L);
        for (int gap : List.of(5, 9, 13)) {
            var model = new RotationalIdle(gap);
            int now = -1200, seq = -80, skips = 0, disruptions = 0;
            Path input = tmp.resolve("input" + gap);
            Path output = tmp.resolve("output" + gap);
            List<String> expected = new ArrayList<>();
            try (var writer = Files.newBufferedWriter(input)) {
                for (int i = 0; i < 40_000; i++) {
                    int batch = i / 500, pos = i % 500;
                    boolean disrupted = batch % 2 == 1 && pos == 200;
                    if (disrupted) disruptions++;
                    boolean on = pos >= 55 && !(batch % 3 == 1 && pos >= 250 && pos < 300);
                    int permits = ALL;
                    int cyl = ORDER[i % 4];
                    int rpm = switch (pos) {
                        case 88, 89 -> 875;
                        case 90, 91 -> 924;
                        default -> 925 + rng.nextInt(130);
                    };
                    now += 25 + rng.nextInt(15);
                    seq++;
                    if (disrupted) {
                        switch (rng.nextInt(5)) {
                            case 0 -> seq += 4;
                            case 1 -> now += 500;
                            case 2 -> cyl = ORDER[(i + 1) % 4];
                            case 3 -> permits ^= 1 << rng.nextInt(10);
                            case 4 -> rpm = 799;
                        }
                    }
                    var e = new Event(now, seq, cyl, on ? 1 : 0, permits, rpm, 900, 85);
                    var d = model.step(e);
                    if (d.skip()) skips++;
                    expected.add(d.phase() + (d.skip() ? " 1" : " 0"));
                    writer.write(Integer.toUnsignedString(now) + " " + Integer.toUnsignedString(seq) + " "
                            + cyl + " " + e.request() + " " + permits + " " + rpm + " 900 85\n");
                }
            }
            assertTrue(skips > 1000 && disruptions == 40);
            var process = new ProcessBuilder(System.getenv("ATLAS_IDLE_TRACE"), String.valueOf(gap))
                    .redirectInput(input.toFile()).redirectOutput(output.toFile())
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try { assertTrue(process.waitFor(30, TimeUnit.SECONDS)); }
            finally { if (process.isAlive()) process.destroyForcibly(); }
            assertEquals(0, process.exitValue());
            var actual = Files.readAllLines(output);
            assertEquals(expected.size(), actual.size());
            for (int i = 0; i < expected.size(); i++)
                assertEquals(expected.get(i), actual.get(i), "interval=" + gap + ", event=" + i);
        }
    }
}
