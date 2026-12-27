package com.github.manevolent.atlas.logic.subaru.balance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Predicate;

import static com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.*;
import static org.junit.jupiter.api.Assertions.*;

class CrankBalanceTest {
    private static List<Integer> flags(Report report) {
        assertTrue(report.usable(), report.message());
        return report.cylinders().stream().filter(Cylinder::flagged).map(Cylinder::number).toList();
    }

    private static void withheld(Report report) {
        assertFalse(report.usable(), report.message());
        assertFalse(report.message().isBlank());
        assertTrue(report.cylinders().isEmpty());
        assertTrue(report.samples().isEmpty());
    }

    @Test void demoRunsRecoverOnlyTheInjectedPulseAndShowOnset() {
        var reference = demoReference();
        assertTrue(reference.synthetic());
        assertTrue(reference.edges().stream().allMatch(e -> e.timeNs() % 250 == 0));
        assertTrue(flags(compare(reference, demoRun(0))).isEmpty());
        for (int n = 1; n <= 4; n++) {
            int weak = n;
            var report = compare(reference, demoRun(n));
            assertEquals(List.of(n), flags(report));
            assertEquals(List.of(1, 3, 2, 4), report.cylinders().stream().map(Cylinder::number).toList());
            assertEquals(report.totalCycles(), report.matchedCycles());
            assertEquals(4 * report.matchedCycles(), report.samples().size());
            double last = -1;
            for (var sample : report.samples()) {
                assertTrue(sample.seconds() > last);
                last = sample.seconds();
                assertTrue(sample.rpm() > 1700 && sample.rpm() < 5000);
                assertEquals(sample.deltaBp(), sample.runBp() - sample.referenceBp(), 1e-10);
                assertTrue(sample.referenceSpreadBp() >= 0);
            }
            var series = report.samples().stream().filter(s -> s.cylinder() == weak).toList();
            assertEquals(0, series.stream().limit(15).mapToDouble(Sample::deltaBp).average().orElseThrow(), 3);
            assertTrue(series.stream().skip(40).mapToDouble(Sample::deltaBp).average().orElseThrow() < -15);
            var cylinder = report.cylinders().stream().filter(Cylinder::flagged).findFirst().orElseThrow();
            assertTrue(cylinder.deltaBp() < -15);
            assertTrue(cylinder.spreadBp() > 0);
            assertEquals(report.matchedCycles(), cylinder.cycles());
        }
        assertThrows(IllegalArgumentException.class, () -> demoRun(5));
    }

    // Independent analytic time law, not the integrated waveform used by the demo.
    // Alpha > 0 shortens successive periods. The sine modulates the local period
    // while preserving the exact net time integral of a complete firing sector.
    private static Capture wave(boolean sparse, double offset, int weak, int rpm, double alpha,
                                double magnitude, double jitter, long seed) {
        Random noise = new Random(seed);
        int[] order = {1, 3, 2, 4};
        var edges = new ArrayList<Edge>();
        int cycles = 140;
        double speed = 1e9 / (6.0 * rpm);
        for (int cycle = 0; cycle < cycles; cycle++) {
            for (int slot = 0; slot < (sparse ? 24 : 72); slot++) {
                int tooth = slot % 36;
                if (!sparse && (tooth == 1 || tooth == 2 || tooth == 9 || tooth == 10 || tooth == 30 || tooth == 31))
                    continue;
                double angle = offset + slot * (sparse ? 30 : 10);
                double position = cycle * 720 + angle;
                double envelope = position / (720 * cycles);
                int cylinder = order[(int) (angle / 180)];
                double strength = cylinder == weak ? 0.48 : 1;
                double ripple = strength * magnitude * 180 / (2 * Math.PI) * Math.sin(angle * Math.PI / 90);
                double t = speed * (position * (1 - alpha * envelope * 0.5) + ripple * (1 - alpha * envelope));
                edges.add(new Edge(250 * Math.round((1e6 + t + noise.nextGaussian() * jitter) / 250), cycle, angle));
            }
        }
        return new Capture("Independent waveform", true, edges);
    }

    @Test void thirtyDegreeCountersSupportAnyKnownPhaseOffset() {
        for (double offset : new double[]{0, 1, 7, 12.5, 15, 20, 21.25, 29.875}) {
            var ref = wave(true, offset, 0, 2700, 0.4, 0.004, 65, 5);
            for (int n = 1; n <= 4; n++) {
                var run = wave(true, offset, n, 2710, 0.4, 0.004, 65, 41);
                var report = compare(ref, run);
                assertEquals(List.of(n), flags(report), "phase " + offset);
            }
        }
    }

    @Test void unequalPitchAndCommonAmplitudeChangesDoNotBecomeAWeakCylinder() {
        var ref = wave(false, 3.5, 0, 2400, 0.46, 0.004, 100, 19);
        var run = wave(false, 3.5, 0, 2425, 0.46, 0.005, 100, 7);
        assertTrue(flags(compare(ref, run)).isEmpty());
        for (int n = 1; n <= 4; n++)
            assertEquals(List.of(n), flags(compare(ref, wave(false, 3.5, n, 2425, 0.46, 0.004, 100, 7))));
    }

    private static Capture withToothBias(Capture input) {
        // Same repeatable pickup error on both revolutions. Positions in the file remain nominal.
        var edges = input.edges().stream().map(e -> new Edge(e.timeNs()
                + 250 * Math.round(8 * Math.sin(Math.toRadians(5 * e.phaseDeg()))),
                e.cycle(), e.phaseDeg())).toList();
        return new Capture("Fixed pickup bias", true, edges);
    }

    @Test void repeatingPickupBiasAndFallingSpeedAreHandledByTheMatchedReference() {
        var reference = withToothBias(wave(false, 0, 0, 4700, -0.42, 0.005, 100, 45));
        for (int n = 0; n <= 4; n++) {
            var run = withToothBias(wave(false, 0, n, 4730, -0.42, 0.005, 100, 82));
            assertEquals(n == 0 ? List.of() : List.of(n), flags(compare(reference, run)));
        }
    }

    @Test void aConstantRpmSignalAccelerationAloneAndRandomJitterDoNotCountAsPulses() {
        var ref = wave(true, 0, 0, 2400, 0.36, 0.004, 100, 1);
        for (double slope : new double[]{0, 0.35})
            for (double noise : new double[]{0, 100, 2000})
                withheld(compare(ref, wave(true, 0, 0, 2400, slope, 0, noise, 3)));
        withheld(compare(wave(true, 0, 0, 2410, 0.35, 0, 0, 10), ref));
    }

    @Test void baselineNeedsComparableSpeedAndGeometryAndAnIndependentSource() {
        var ref = wave(true, 7, 0, 2200, 0, 0.004, 100, 1);
        withheld(compare(ref, ref));
        withheld(compare(ref, new Capture("Other", false, demoRun(3).edges())));
        withheld(compare(ref, wave(true, 7, 2, 4500, 0, 0.004, 100, 5)));
        withheld(compare(ref, wave(true, 12, 2, 2200, 0, 0.004, 100, 5)));
        withheld(compare(ref, wave(false, 7, 2, 2200, 0, 0.004, 100, 5)));
        withheld(compare(ref, wave(true, 7, 2, 2200, 0.5, 0.004, 100, 5)));
        withheld(compare(ref, new Capture("Short", true, ref.edges().subList(0, 350))));
    }

    private static Capture without(Capture run, Predicate<Edge> absent) {
        return new Capture("Dropped edges", run.synthetic(), run.edges().stream().filter(absent.negate()).toList());
    }

    @Test void droppedEdgesAreExcludedRatherThanBridgedAndSustainedLossWithholdsResults() {
        var original = demoRun(3);
        var missing = without(original, e -> e.cycle() == 72 && e.phaseDeg() == 220);
        var result = compare(demoReference(), missing);
        assertEquals(List.of(3), flags(result));
        assertEquals(result.totalCycles() - 1, result.matchedCycles());
        assertTrue(result.samples().stream().noneMatch(s -> s.cycle() == 72));
        var unreliable = without(original, e -> e.cycle() % 5 == 0 && e.phaseDeg() == 220);
        withheld(compare(demoReference(), unreliable));
        withheld(compare(unreliable, demoRun(0)));
        assertThrows(IllegalArgumentException.class, () -> without(original, e -> e.cycle() == 25));
    }

    @Test void clockStepsAndInconsistentEdgeVelocityInvalidateIndividualCycles() {
        List<Edge> edges = demoRun(0).edges().stream().map(e ->
                new Edge(e.timeNs() + (e.cycle() >= 80 ? 100_000_000 : 0)
                        + (e.cycle() == 120 && e.phaseDeg() == 100 ? 100_000 : 0), e.cycle(), e.phaseDeg())).toList();
        var result = compare(demoReference(), new Capture("Timing errors", true, edges));
        assertTrue(flags(result).isEmpty());
        assertTrue(result.samples().stream().noneMatch(s -> s.cycle() == 79 || s.cycle() == 80 || s.cycle() == 120));
    }

    @Test void epochTimestampsAndLongCycleCountersRetainAllPrecision() {
        var run = demoRun(2);
        var shifted = new Capture("Epoch", true, run.edges().stream().map(e ->
                new Edge(e.timeNs() + 1_740_000_000_000_000_000L, e.cycle() + 5_000_000_000L, e.phaseDeg())).toList());
        var normal = compare(demoReference(), run);
        var large = compare(demoReference(), shifted);
        assertEquals(normal.cylinders(), large.cylinders());
        assertEquals(normal.samples().getLast().seconds(), large.samples().getLast().seconds());
        withheld(compare(run, shifted));
    }

    @Test void coarseTimersAndVariableJitterCannotMasqueradeAsACleanResult() {
        var run = demoRun(4);
        for (int quantum : new int[]{250, 500, 1000, 3000, 5000, 10_000}) {
            var rounded = new Capture("Quantized", true, run.edges().stream().map(e ->
                    new Edge(quantum * Math.round(e.timeNs() / (double) quantum), e.cycle(), e.phaseDeg())).toList());
            var report = compare(demoReference(), rounded);
            if (quantum <= 1000) assertEquals(List.of(4), flags(report));
            else withheld(report);
        }
        var noise = new Random(81);
        var noisy = new Capture("Jitter", true, run.edges().stream().map(e ->
                new Edge(e.timeNs() + Math.round(noise.nextGaussian() * 3_000), e.cycle(), e.phaseDeg())).toList());
        withheld(compare(demoReference(), noisy));
    }

    @Test void csvPreservesSourcePrecisionAndRefusesDestructiveOverwrite(@TempDir Path folder) throws IOException {
        Path path = folder.resolve("sample.csv");
        var run = demoRun(4);
        write(path, run);
        assertThrows(FileAlreadyExistsException.class, () -> write(path, demoReference()));
        var imported = read(path);
        assertEquals("sample.csv", imported.name());
        assertTrue(imported.synthetic());
        assertEquals(run.edges(), imported.edges());
        assertEquals(compare(demoReference(), run), compare(demoReference(), imported));
        assertThrows(UnsupportedOperationException.class, () -> imported.edges().clear());

        Path measured = folder.resolve("capture.csv");
        Files.writeString(measured, "\ufeffsource,time_ns,cycle,phase_deg\r\ncapture,250,123,7.5\r\ncapture,500,123,37.5\r\n");
        assertFalse(read(measured).synthetic());
    }

    @Test void malformedCaptureIsNeverCoercedIntoSignal(@TempDir Path folder) throws IOException {
        Path path = folder.resolve("bad.csv");
        for (String bad : List.of("", "source,time_ns,cycle,phase_deg\n", "rpm,time\n1400,1.5\n",
                "capture,750,0,NaN", "capture,750,0,Infinity", "capture,750,0,10F",
                "capture,900,0,720", "capture,0,0,-10", "capture,0,0,0,extra",
                "synthetic,750,0,30", "capture,500,0,30", "capture,700,0,0",
                "capture,750,2,0", "capture,0.75,0,30", "capture,9223372036854775808,1,0")) {
            String content = bad.isEmpty() || bad.contains("\n") ? bad : "source,time_ns,cycle,phase_deg\ncapture,500,0,0\n" + bad;
            Files.writeString(path, content);
            assertThrows(IOException.class, () -> read(path), bad);
        }
    }
}
