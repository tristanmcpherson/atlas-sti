package com.github.manevolent.atlas.logic.subaru.flight;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Source measurements only. Replay results always live in a separate series. */
public final class Flight {
    private Flight() {}

    public enum Source {
        HALTECH("Haltech NSP"), SSM2("Subaru SSM2"), BBOX("AtlasMod BBOX"), SYNTHETIC("Synthetic");
        public final String label;
        Source(String label) { this.label = label; }
    }

    public enum Channel {
        RPM("Engine speed", "rpm"), MAP("Manifold absolute", "kPa"), TPS("Throttle", "%"),
        IAT("Intake air", "°C"), ECT("Coolant", "°C"), BARO("Barometer", "kPa"),
        BLEND("Secondary fuel", "%"), DIFF("Injector differential", "kPa"),
        LAMBDA("Lambda", "λ"), TARGET("Target", "λ"), TIMING("Ignition", "°"),
        DUTY("Injector duty", "%"), GEAR("Gear", ""), AUX("Aux pump state", ""),
        K1("Knock signal 1", "raw"), K2("Knock signal 2", "raw"),
        K3("Knock signal 3", "raw"), K4("Knock signal 4", "raw"),
        TRIM1("Knock trim 1", "°"), TRIM2("Knock trim 2", "°"),
        TRIM3("Knock trim 3", "°"), TRIM4("Knock trim 4", "°"),
        IPW("Injector on time", "ms"), MAF("Airflow", "g/s"),
        R1("Roughness 1", "count"), R2("Roughness 2", "count"),
        R3("Roughness 3", "count"), R4("Roughness 4", "count"),
        FBKC("Feedback correction", "°"), DELTA("Timing delta", "°"),
        SLIP("Slip correction", "%"), MODE("Mode", ""), FAULTS("Fault bits", ""),
        TICK("Recorder tick", "");
        public final String label, unit;
        Channel(String label, String unit) { this.label = label; this.unit = unit; }
    }
    public static final List<Channel> CHANNELS = List.of(Channel.values());

    public static double[] empty() {
        double[] values = new double[CHANNELS.size()];
        Arrays.fill(values, Double.NaN);
        return values;
    }

    public record Frame(long ms, double[] values) {
        public Frame {
            if (ms < 0 || values.length != CHANNELS.size()) throw new IllegalArgumentException("Invalid sample shape or time");
            values = values.clone();
            for (double v : values) if (Double.isInfinite(v)) throw new IllegalArgumentException("Infinite sample");
        }
        @Override public double[] values() { return values.clone(); }
        public double get(Channel c) { return values[c.ordinal()]; }
        public boolean has(Channel c) { return Double.isFinite(get(c)); }
    }

    public record Capture(String name, String sha256, Source source, String notes, List<Frame> frames) {
        public Capture {
            Objects.requireNonNull(name);
            Objects.requireNonNull(sha256);
            Objects.requireNonNull(source);
            Objects.requireNonNull(notes);
            frames = List.copyOf(frames);
            if (frames.isEmpty()) throw new IllegalArgumentException("No samples");
            long last = -1;
            for (Frame frame : frames) {
                if (frame.ms() <= last) throw new IllegalArgumentException("Sample time must increase");
                last = frame.ms();
            }
        }

        public int size() { return frames.size(); }
        public Frame at(int i) { return frames.get(i); }
        public int nearest(long ms) {
            int lo = 0, hi = size() - 1;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (at(mid).ms() < ms) lo = mid + 1;
                else hi = mid;
            }
            return lo > 0 && (ms - at(lo - 1).ms() < at(lo).ms() - ms) ? lo - 1 : lo;
        }
        public boolean has(Channel c) { return frames.stream().anyMatch(f -> f.has(c)); }
    }
}
