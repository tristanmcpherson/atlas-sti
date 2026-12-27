package com.github.manevolent.atlas.logic.subaru.flight;

import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance;
import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.Capture;
import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.Edge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CrankCpuTest {
    private static final List<String> IDS = List.of("AE5R100V", "AE5R200V");

    private static byte[] stock(String id) throws IOException {
        return Files.readAllBytes(Path.of(System.getenv("STI_ROM_DIR"), id + ".hex"));
    }

    @Test
    void refusesUntrustedCode() {
        var trace = new Capture("short", false, List.of(new Edge(0, 0, 0)));
        assertThrows(IOException.class, () -> CrankCpu.run(new byte[0], IDS.getFirst(), trace));
        assertThrows(IOException.class, () -> CrankCpu.run(new byte[1 << 20], "AE5L500V", trace));
        assertThrows(IOException.class, () -> CrankCpu.run(new byte[1 << 20], IDS.getFirst(), trace));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void stockImagesDecodeTheSameNativeSweepsAndLeaveInputUntouched() throws Exception {
        for (var trace : List.of(CrankBalance.demoReference(), CrankBalance.demoRun(4))) {
            CrankCpu.Report prior = null;
            for (String id : IDS) {
                var rom = stock(id);
                var result = CrankCpu.run(rom, id, trace);
                assertArrayEquals(stock(id), rom);
                assertEquals(id, result.calibrationId());
                assertTrue(result.synthetic());
                assertTrue(result.steps() > trace.edges().size());
                assertTrue(result.samples().size() > 4_000);
                assertTrue(result.windows().size() > 700);
                assertTrue(result.samples().getFirst().rpm() < result.samples().getLast().rpm());
                assertTrue(result.maxRpmError() < 0.0005);
                if (prior != null) {
                    assertEquals(prior.samples(), result.samples());
                    assertEquals(prior.windows(), result.windows());
                }
                prior = result;
            }
        }
    }

    /**
     * Full encoder, with distinct periods in each of the four 90° windows.
     * The absolute time begins just before an emulated 32-bit timer wrap.
     */
    private static Capture encoder(long startTick) {
        long t = startTick;
        var edges = new ArrayList<Edge>();
        for (int i = 0; i < 72 * 5; i++) {
            int phase = (i % 72) * 10;
            edges.add(new Edge(t * 250 + 37, i / 72, phase));
            if (phase >= 100 && phase < 190) t += 1_750;
            else if (phase >= 280 && phase < 370) t += 2_150;
            else if (phase >= 460 && phase < 550) t += 1_950;
            else if (phase >= 640 || phase < 10) t += 2_050;
            else t += 2_000;
            t += i / 6;  // Break the four-event periodicity so an off-by-one cycle is visible.
        }
        return new Capture("encoder fixture", false, edges);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void timerWrapSectorBoundariesAndPrimaryPreprocessing() throws Exception {
        var trace = encoder((1L << 32) - 63_000);
        var byTime = new HashMap<Long, Integer>();
        long origin = trace.edges().getFirst().timeNs();
        for (int i = 0; i < trace.edges().size(); i++)
            byTime.put(trace.edges().get(i).timeNs() - origin, i);
        for (String id : IDS) {
            var rom = stock(id);
            var r = CrankCpu.run(rom, id, trace);
            assertFalse(r.synthetic());
            var shifted = CrankCpu.run(rom, id, encoder(100_000));
            assertEquals(shifted.samples(), r.samples());
            assertEquals(shifted.windows(), r.windows());
            double maxError = 0;
            for (var s : r.samples()) {
                int end = byTime.get(Math.round(s.seconds() * 1e9));
                long ns = trace.edges().get(end).timeNs() - trace.edges().get(end - 18).timeNs();
                assertEquals(30e9 / ns, s.analyticalRpm(), 1e-9);
                assertEquals((float) (30e9 / ns), s.rpm());
                assertEquals(trace.edges().get(end).phaseDeg(), s.phaseDeg());
                maxError = Math.max(maxError, Math.abs(s.analyticalRpm() - s.rpm()));
            }
            assertEquals(maxError, r.maxRpmError());
            assertTrue(r.windows().size() >= 12);
            boolean[] seen = new boolean[4];
            for (var w : r.windows()) {
                int end = byTime.get(Math.round(w.seconds() * 1e9));
                int ordinal = w.ordinal();
                seen[ordinal] = true;
                assertEquals((190 + 180 * ordinal) % 720, trace.edges().get(end).phaseDeg());
                float[] speed = new float[6];
                for (int k = 0; k < 6; k++) {
                    int stop = end - 18 * k;
                    long span = trace.edges().get(stop).timeNs() - trace.edges().get(stop - 9).timeNs();
                    speed[k] = (6_666_666f * 9) / (span / 250);
                }
                assertEquals(speed[0], w.rpm());
                assertEquals(Math.max(0, speed[2] - speed[3]), w.riseRpm());
                assertEquals(Math.max(0, speed[4] - speed[5]), w.priorRiseRpm());
            }
            for (boolean covered : seen) assertTrue(covered);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "STI_ROM_DIR", matches = ".+")
    void rejectsWrongRomMissingEdgesBadTimeAndNoSynchronization() throws Exception {
        String id = IDS.getFirst();
        byte[] rom = stock(id);
        var fixture = encoder(0);
        assertThrows(IOException.class, () -> CrankCpu.run(rom, IDS.getLast(), fixture));
        byte[] altered = rom.clone();
        altered[0x7A72] ^= 1;
        assertThrows(IOException.class, () -> CrankCpu.run(altered, id, fixture));
        var bad = new ArrayList<>(fixture.edges());
        var sample = bad.remove(123);
        assertThrows(IOException.class, () -> CrankCpu.run(rom, id, new Capture("gap", false, bad)));
        bad.add(123, new Edge(sample.timeNs() + 1, sample.cycle(), sample.phaseDeg()));
        assertThrows(IOException.class, () -> CrankCpu.run(rom, id, new Capture("off grid", false, bad)));
        var nativeEdges = CrankBalance.demoReference().edges();
        bad.clear();
        for (int k = 0; k < 240; k++) {
            var e = nativeEdges.get(k);
            // The timestamps do not show the expected longer intervals over missing teeth.
            bad.add(new Edge(k * 500_000L, e.cycle(), e.phaseDeg()));
        }
        assertThrows(IOException.class, () -> CrankCpu.run(rom, id, new Capture("false phase", false, bad)));
    }
}
