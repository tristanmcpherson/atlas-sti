package com.github.manevolent.atlas.logic.subaru.balance;

import java.util.ArrayList;
import java.util.List;

import static com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.*;

/** Converts indexed edges to four speed responses without assuming a uniform tooth wheel. */
final class CycleMeasurements {
    private CycleMeasurements() {}

    private static final double PHASE_TOLERANCE = 0.001;
    private static final int MAX_PER_CYCLE = 360;
    private static final int[] BOUNDS = {0, 30, 75, 105, 150};

    record Segment(int from, int to) {
        int size() { return to - from; }
    }

    record Cycle(long number, double rpm, double trend, double[] seconds, double[] response,
                 double commonBp, boolean hasPulse) {}

    static List<Segment> segments(Capture capture) {
        var edges = capture.edges();
        List<Segment> result = new ArrayList<>();
        int from = 0;
        for (int i = 1; i < edges.size(); i++) {
            if (edges.get(i).cycle() != edges.get(from).cycle()) {
                result.add(new Segment(from, i));
                from = i;
            }
        }
        result.add(new Segment(from, edges.size()));
        return result;
    }

    /** Infer the repeating template from the reference, never from a single possibly damaged cycle. */
    static double[] geometry(Capture capture, List<Segment> segments) {
        int[] frequency = new int[MAX_PER_CYCLE + 1];
        int size = 0;
        var inside = segments.subList(1, segments.size() - 1);
        for (var segment : inside) {
            int count = segment.size();
            if (count <= MAX_PER_CYCLE && ++frequency[count] > frequency[size]) size = count;
        }
        if (size < 24 || size % 2 != 0 || frequency[size] < 0.85 * inside.size()) return null;
        double[] angles = new double[size];
        double[] observations = new double[frequency[size]];
        for (int tooth = 0; tooth < size; tooth++) {
            int k = 0;
            for (var segment : inside) if (segment.size() == size)
                observations[k++] = capture.edges().get(segment.from + tooth).phaseDeg();
            angles[tooth] = median(observations);
        }
        for (int i = 0; i < size; i++) {
            double gap = angles[i] - (i == 0 ? angles[size - 1] - 720 : angles[i - 1]);
            if (gap < 0.5 || gap > 30 + PHASE_TOLERANCE) return null;
            if (i >= size / 2 && Math.abs(angles[i] - angles[i - size / 2] - 360) > PHASE_TOLERANCE)
                return null;
        }
        return angles;
    }

    static List<Cycle> measure(Capture capture, List<Segment> segments, double[] pattern) {
        List<Cycle> result = new ArrayList<>();
        long tick = observedQuantum(capture.edges());
        // Both neighboring edges are required to interpolate TDC on a wheel with arbitrary offset.
        for (int i = 1; i < segments.size() - 1; i++) {
            var segment = segments.get(i);
            if (segment.size() != pattern.length) continue;
            Cycle cycle = measure(capture.edges(), segment, pattern, tick);
            if (cycle != null) result.add(cycle);
        }
        return result;
    }

    // A common time divisor catches coarse integer clocks. A single non-quantized
    // sample can reduce this estimate, so first differences are also screened.
    private static long observedQuantum(List<Edge> edges) {
        long tick = 0;
        for (int i = 1; i < edges.size() && tick != 1; i++) {
            long dt = edges.get(i).timeNs() - edges.get(i - 1).timeNs();
            while (dt != 0) {
                long remainder = tick % dt;
                tick = dt;
                dt = remainder;
            }
        }
        return tick;
    }

    static boolean repeatable(List<Cycle> data) {
        double[] changes = new double[(data.size() - 1) * 4];
        for (int n = 1; n < data.size(); n++) {
            for (int i = 0; i < 4; i++)
                changes[4 * (n - 1) + i] = Math.abs(data.get(n).response[i] - data.get(n - 1).response[i]);
        }
        // Robust first-difference scale. A moving baseline is not an independent noise sample,
        // so use this only as a conservative repeatability gate, never as a confidence interval.
        double scale = median(changes) * 1.4826 / Math.sqrt(2);
        return median(data.stream().mapToDouble(Cycle::commonBp).toArray()) > 5 * scale;
    }

    private static Cycle measure(List<Edge> edges, Segment segment, double[] pattern, long tick) {
        long origin = edges.get(segment.from - 1).timeNs();
        double[] t = new double[21];
        int next = 0;
        double prevAngle = pattern[pattern.length - 1] - 720;
        if (Math.abs(edges.get(segment.from - 1).phaseDeg() - 720 - prevAngle) > PHASE_TOLERANCE) return null;
        long prevTime = 0;
        double minSpeed = Double.POSITIVE_INFINITY, maxSpeed = 0, previousSpeed = 0;
        for (int i = segment.from; i <= segment.to; i++) {
            Edge edge = edges.get(i);
            double expected = i == segment.to ? pattern[0] : pattern[i - segment.from];
            if (Math.abs(edge.phaseDeg() - expected) > PHASE_TOLERANCE) return null;
            double angle = i == segment.to ? expected + 720 : expected;
            long time = edge.timeNs() - origin; // Subtract before conversion. A logger may use epoch nanoseconds.
            double speed = (angle - prevAngle) / (time - prevTime);
            if (previousSpeed > 0 && Math.abs(speed / previousSpeed - 1) > 0.12) return null;
            minSpeed = Math.min(minSpeed, speed);
            maxSpeed = Math.max(maxSpeed, speed);
            previousSpeed = speed;
            while (next < t.length) {
                int boundary = 180 * (next / 5) + BOUNDS[next % 5];
                if (boundary > angle) break;
                t[next++] = prevTime + (boundary - prevAngle) / speed;
            }
            prevTime = time;
            prevAngle = angle;
        }
        double duration = t[20] - t[0];
        double rpm = 120_000_000_000.0 / duration;
        if (rpm < 500 || rpm > 10_000 || minSpeed * duration < 0.75 * 720 || maxSpeed * duration > 1.25 * 720)
            return null;

        double[] response = new double[4], seconds = new double[4];
        double floor = Math.max(6, 4 * tick * 24.0 * 10_000 / duration);
        int pulses = 0;
        for (int i = 0; i < 4; i++) {
            int start = 5 * i;
            seconds[i] = ((origin - edges.getFirst().timeNs()) + t[start]) * 1e-9;
            // Mean angular speed over three equal-width windows. The symmetric second
            // difference cancels a speed ramp linear in angle, leaving local curvature.
            double early = 30 / (t[start + 1] - t[start]);
            double mid = 30 / (t[start + 3] - t[start + 2]);
            double late = 30 / (t[start + 5] - t[start + 4]);
            response[i] = (mid - 0.5 * (early + late)) * duration / 720 * 10_000;
            if (response[i] > floor) pulses++;
        }
        double common = median(response.clone());
        for (int i = 0; i < 4; i++) response[i] -= common;

        // Difference between mean speeds of final and initial 180° sectors, normalized by cycle speed.
        double trend = duration * 0.25 * (1 / (t[20] - t[15]) - 1 / (t[5] - t[0]));
        return new Cycle(edges.get(segment.from).cycle(), rpm, trend, seconds, response, common, pulses >= 3);
    }
}
