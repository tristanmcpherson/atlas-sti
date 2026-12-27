package com.github.manevolent.atlas.logic.subaru.balance;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.StringJoiner;

import static com.github.manevolent.atlas.logic.subaru.balance.CycleMeasurements.*;

/**
 * Offline phase-indexed, four-cylinder crank-speed comparison. The caller must supply the
 * engine's 720-degree phase (zero = #1 firing TDC) and a comparable healthy reference.
 * Neither cylinder identity nor crank motion can be recovered from an ordinary RPM log.
 */
public final class CrankBalance {
    private CrankBalance() {}

    static final int MAX_EDGES = 500_000;
    private static final int MIN_CYCLES = 24;
    private static final int MIN_NEIGHBORS = 5;
    private static final int MAX_NEIGHBORS = 31;
    private static final int[] ORDER = {1, 3, 2, 4};

    /** Unwrapped integer nanoseconds and cycle index, with nominal angle within that cycle. */
    public record Edge(long timeNs, long cycle, double phaseDeg) {
        public Edge {
            if (timeNs < 0 || cycle < 0) throw new IllegalArgumentException("Negative timestamp or cycle.");
            if (!Double.isFinite(phaseDeg) || phaseDeg < 0 || phaseDeg >= 720)
                throw new IllegalArgumentException("Expected a phase in [0, 720) degrees.");
            if (phaseDeg == 0) phaseDeg = 0.0; // Canonicalize negative zero for strict CSV round trips.
        }
    }

    public record Capture(String name, boolean synthetic, List<Edge> edges) {
        public Capture {
            Objects.requireNonNull(name);
            if (edges.isEmpty() || edges.size() > MAX_EDGES)
                throw new IllegalArgumentException("Expected 1 to " + MAX_EDGES + " crank edges.");
            edges = List.copyOf(edges);
            for (int i = 1; i < edges.size(); i++) {
                Edge a = edges.get(i - 1), b = edges.get(i);
                if (b.timeNs <= a.timeNs)
                    throw new IllegalArgumentException("Time must increase at edge " + (i + 1) + ".");
                long step = b.cycle - a.cycle;
                if (step < 0 || step > 1 || (step == 0 && b.phaseDeg <= a.phaseDeg))
                    throw new IllegalArgumentException("Cycle gap or lost phase at edge " + (i + 1) + ".");
            }
        }
    }

    /** Response units are basis points of mean cycle speed. Time is relative to the first edge. */
    public record Sample(long cycle, double seconds, double rpm, int cylinder, double deltaBp,
                         double runBp, double referenceBp, double referenceSpreadBp) {}

    /** Median matched difference and 1.4826 × median absolute deviation across the run. */
    public record Cylinder(int number, double deltaBp, double spreadBp, boolean flagged, int cycles) {}

    public record Report(boolean usable, String message, int totalCycles, int matchedCycles,
                         List<Cylinder> cylinders, List<Sample> samples) {
        public Report {
            cylinders = List.copyOf(cylinders);
            samples = List.copyOf(samples);
        }

        private static Report withheld(String why, int total, int matched) {
            return new Report(false, why, total, matched, List.of(), List.of());
        }
    }

    public static Capture read(Path path) throws IOException {
        return CrankCsv.read(path);
    }

    /** Always creates a new file. A pre-existing capture is never silently replaced. */
    public static void write(Path path, Capture capture) throws IOException {
        CrankCsv.write(path, capture);
    }

    public static Capture demoReference() {
        return CrankWaveforms.sweep(0, true);
    }

    /** Zero gives a control run. Values 1–4 attenuate the corresponding synthetic pulse. */
    public static Capture demoRun(int weakCylinder) {
        return CrankWaveforms.sweep(weakCylinder, false);
    }

    public static Report compare(Capture reference, Capture run) {
        var runSegments = segments(run);
        int total = Math.max(0, runSegments.size() - 2);
        if (reference.synthetic != run.synthetic)
            return Report.withheld("Choose two captures of the same type. Synthetic and recorded edges cannot mix.", total, 0);
        if (sameIntervals(reference.edges, run.edges))
            return Report.withheld("Choose a separate reference and run. These contain the same edges.", total, 0);
        var base = segments(reference);
        if (Math.min(base.size() - 2, total) < MIN_CYCLES)
            return Report.withheld("Need at least 24 complete cycles plus two boundary cycles in each capture.", total, 0);

        double[] pattern = geometry(reference, base);
        if (pattern == null)
            return Report.withheld("Reference needs a repeating crank pattern with gaps of at most 30°.", total, 0);
        var baseline = measure(reference, base, pattern);
        var target = measure(run, runSegments, pattern);
        for (boolean isReference : new boolean[]{true, false}) {
            var data = isReference ? baseline : target;
            int count = isReference ? base.size() - 2 : total;
            String who = isReference ? "Reference" : "Run";
            if (data.size() < MIN_CYCLES || data.size() < 0.85 * count)
                return Report.withheld(who + " has only " + data.size() + "/" + count
                        + " valid cycles. Check edge timing, missing teeth and phase alignment.", total, 0);
            if (data.stream().filter(Cycle::hasPulse).count() < 0.75 * data.size())
                return Report.withheld(who + " lacks a consistent firing response at this timer resolution.", total, 0);
            if (!repeatable(data))
                return Report.withheld(who + " varies too much between cycles to isolate the crank response.", total, 0);
        }

        baseline.sort(Comparator.comparingDouble(Cycle::rpm));
        List<Sample> samples = new ArrayList<>();
        for (Cycle cycle : target) {
            List<Cycle> nearby = neighbors(baseline, cycle);
            if (nearby.size() < MIN_NEIGHBORS) continue;
            double[] values = new double[nearby.size()];
            for (int i = 0; i < 4; i++) {
                for (int n = 0; n < values.length; n++) values[n] = nearby.get(n).response()[i];
                double ref = median(values);
                double response = cycle.response()[i];
                samples.add(new Sample(cycle.number(), cycle.seconds()[i], cycle.rpm(), ORDER[i],
                        response - ref, response, ref, spread(values, ref)));
            }
        }

        int matched = samples.size() / 4;
        if (matched < MIN_CYCLES || matched < 0.75 * total)
            return Report.withheld("Only " + matched + "/" + total
                    + " cycles overlap. Match RPM and acceleration to the reference.", total, matched);

        List<Cylinder> summary = new ArrayList<>();
        StringJoiner flags = new StringJoiner(", ");
        for (int i = 0; i < 4; i++) {
            double[] delta = new double[matched];
            for (int n = 0; n < matched; n++) delta[n] = samples.get(4 * n + i).deltaBp;
            double center = median(delta);
            double variability = spread(delta, center);
            int persistent = 0;
            for (int n = 0; n < matched; n++) {
                var sample = samples.get(4 * n + i);
                double floor = Math.max(6, 3 * sample.referenceSpreadBp);
                if (Math.signum(center) * sample.deltaBp > floor) persistent++;
            }
            boolean flagged = Math.abs(center) > 2 * variability && persistent >= 0.70 * matched;
            if (flagged) flags.add("#" + ORDER[i]);
            summary.add(new Cylinder(ORDER[i], center, variability, flagged, matched));
        }

        String finding = flags.length() == 0 ? "No persistent shift detected." : "Repeatable shift at " + flags + ".";
        return new Report(true, finding + " " + matched + "/" + total + " cycles matched.", total, matched, summary, samples);
    }

    private static boolean sameIntervals(List<Edge> a, List<Edge> b) {
        if (a.size() != b.size()) return false;
        long offset = a.getFirst().timeNs - b.getFirst().timeNs;
        for (int i = 1; i < a.size(); i++)
            if (a.get(i).timeNs - b.get(i).timeNs != offset) return false;
        return true;
    }

    // Stratify large neighborhoods so a long steady-state log does not turn into a quadratic search.
    private static List<Cycle> neighbors(List<Cycle> reference, Cycle cycle) {
        int lo = lowerBound(reference, cycle.rpm() * 0.95);
        int hi = lowerBound(reference, cycle.rpm() / 0.95);
        int count = Math.min(hi - lo, MAX_NEIGHBORS);
        List<Cycle> nearby = new ArrayList<>(count);
        for (int n = 0; n < count; n++) {
            int index = lo + (int) ((n + 0.5) * (hi - lo) / count);
            Cycle candidate = reference.get(index);
            if (Math.abs(candidate.trend() - cycle.trend()) <= 0.02) nearby.add(candidate);
        }
        return nearby;
    }

    private static int lowerBound(List<Cycle> sorted, double rpm) {
        int lo = 0, hi = sorted.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted.get(mid).rpm() < rpm) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    static double median(double[] values) {
        Arrays.sort(values);
        int n = values.length;
        return (values[n / 2] + values[(n - 1) / 2]) * 0.5;
    }

    static double spread(double[] values, double median) {
        double[] deviations = new double[values.length];
        for (int i = 0; i < values.length; i++) deviations[i] = Math.abs(values[i] - median);
        return 1.4826 * median(deviations);
    }
}
