package com.github.manevolent.atlas.logic.subaru.flight;

import com.github.manevolent.atlas.protocol.obdx.Ssm2Logger;
import com.github.manevolent.atlas.protocol.obdx.StiCylinderWatch;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.*;
import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Host-side rolling capture for Cylinder watch. A single polling thread calls
 * accept/close. Only the background writer serializes clips or touches files.
 * Elapsed times follow the host's monotonic clock, not crankshaft events.
 */
public final class CylinderRecorder implements AutoCloseable {
    private static final long PRE_MS = 5000, POST_MS = 3000, GAP_MS = 250, QUIET_MS = 1000;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(4), Thread.ofPlatform().name("Cylinder clip writer").daemon(true).factory());
    private final Path csv;
    private final String stem, calibrationId;
    private final Source source;
    private final ArrayDeque<Frame> history = new ArrayDeque<>();
    private record Clip(long triggerMs, String label, ArrayList<Frame> frames) {}
    private Clip active;
    private long lastRise = -1;
    private int submitted, skipped;
    private boolean closed;
    private volatile int saved;
    private volatile Path latest;
    private volatile String failure;

    /** Explicit provenance is required. The port-free demo uses SYNTHETIC only. */
    public CylinderRecorder(Path csv, String calibrationId, Source source) {
        if (!StiCylinderWatch.supports(calibrationId) || (source != Source.SSM2 && source != Source.SYNTHETIC)) {
            throw new IllegalArgumentException("Expected a Cylinder watch session and explicit sample origin");
        }
        this.csv = csv;
        this.calibrationId = calibrationId;
        this.source = source;
        String name = csv.getFileName().toString();
        stem = name.toLowerCase(Locale.ROOT).endsWith(".csv") ? name.substring(0, name.length() - 4) : name;
    }

    /** The first sample establishes the baseline, even when stored counts are nonzero. */
    public void accept(long elapsedMs, Ssm2Logger.Sample sample) {
        if (closed) throw new IllegalStateException("Cylinder recorder is closed");
        Frame previous = history.peekLast();
        if (elapsedMs < 0 || elapsedMs > 1_000_000_000_000L
                || (previous != null && elapsedMs <= previous.ms())
                || !sample.channels().equals(StiCylinderWatch.CHANNELS)) {
            skipped++;
            discontinuity();
            return;
        }
        Frame current = normalize(elapsedMs, sample);
        if (current == null) {
            skipped++;
            discontinuity();
            return;
        }
        if (previous != null && elapsedMs - previous.ms() > GAP_MS) {
            discontinuity();
            previous = null;
        }
        while (!history.isEmpty() && history.getFirst().ms() < elapsedMs - PRE_MS) history.removeFirst();
        history.addLast(current);
        // The endpoint belongs to this clip even if another counter rises on it.
        boolean covered = active != null && elapsedMs - active.triggerMs <= POST_MS;
        if (covered) active.frames.add(current);
        if (active != null && elapsedMs - active.triggerMs >= POST_MS) submit("");
        String label = rise(previous, current);
        if (label != null) {
            // Keep the first trigger and a fixed post-window. A continuous burst
            // cannot extend it forever or produce a succession of duplicate clips.
            if (!covered && (lastRise < 0 || elapsedMs - lastRise >= QUIET_MS)) {
                active = new Clip(elapsedMs, label, new ArrayList<>(history));
            }
            lastRise = elapsedMs;
        }
    }

    private static Frame normalize(long ms, Ssm2Logger.Sample s) {
        double[] v = empty();
        v[RPM.ordinal()] = s.get("rpm");
        v[MAP.ordinal()] = s.get("map_kpa_abs");
        v[BARO.ordinal()] = s.get("baro_kpa_abs");
        v[TPS.ordinal()] = s.get("throttle_pct");
        v[IAT.ordinal()] = s.get("iat_c");
        v[ECT.ordinal()] = s.get("coolant_c");
        v[MAF.ordinal()] = s.get("maf_g_s");
        v[IPW.ordinal()] = s.get("ipw_ms");
        v[TIMING.ordinal()] = s.get("timing_deg");
        v[LAMBDA.ordinal()] = s.get("afr") / 14.7;
        for (int i = 0; i < 4; i++) {
            double value = s.get("roughness_cyl" + (i + 1));
            if (!Double.isFinite(value) || value < 0 || value > 255 || value != Math.rint(value)) return null;
            v[FlightEvents.COUNT.get(i).ordinal()] = value;
        }
        for (double value : v) if (Double.isInfinite(value)) return null;
        return new Frame(ms, v);
    }

    private static String rise(Frame before, Frame after) {
        if (before == null) return null;
        StringBuilder label = null;
        for (int i = 0; i < 4; i++) {
            var channel = FlightEvents.COUNT.get(i);
            int gain = (int) (after.get(channel) - before.get(channel));
            if (gain <= 0) continue; // A lower value is a reset, not a wrap.
            if (label == null) label = new StringBuilder("Roughness • ");
            else label.append(", ");
            label.append("C").append(i + 1).append(" +").append(gain);
        }
        return label == null ? null : label.toString();
    }

    private void discontinuity() {
        submit("Partial post-window due to a recording gap. ");
        history.clear();
        lastRise = -1;
    }

    private void submit(String note) {
        if (active == null) return;
        Clip clip = active;
        active = null;
        submitted++;
        try {
            writer.execute(() -> {
                try {
                    latest = save(clip, note);
                    saved++;
                } catch (IOException | RuntimeException error) {
                    failure = "Clip save failed. " + error.getMessage();
                }
            });
        } catch (RejectedExecutionException full) {
            failure = "Clip writer queue full. Use the CSV to recover missed events.";
        }
    }

    private Path save(Clip clip, String note) throws IOException {
        // Canonical .flight data rows, excluding metadata and column header. Use
        // LF regardless of the platform's on-disk line terminator.
        var rows = new StringBuilder();
        for (Frame f : clip.frames) {
            rows.append(f.ms());
            for (Channel c : CHANNELS) {
                rows.append(',');
                if (f.has(c)) rows.append(f.get(c));
            }
            rows.append('\n');
        }
        String name = source == Source.SYNTHETIC ? "Cylinder watch demo" : csv.getFileName().toString();
        String notes = (source == Source.SYNTHETIC ? "Synthetic SSM2. " : "Subaru SSM2. ")
                + calibrationId + " • host time. " + note
                + "SHA-256 covers normalized sample rows (UTF-8, LF), not the source CSV. "
                + "AFR ÷ 14.7. Counts may reset or saturate at 255.";
        var capture = new Capture(name, FlightIO.digest(rows.toString().getBytes(UTF_8)), source, notes, clip.frames);
        var session = new FlightIO.Session(capture, clip.triggerMs, clip.label);
        String base = stem + "-roughness-" + clip.triggerMs + "ms";
        // Publish only after a successful close. A full disk must not expose a
        // truncated .flight that looks like a complete post-trigger recording.
        Path staging = Files.createTempDirectory(csv.toAbsolutePath().getParent(), ".atlas-");
        Path pending = staging.resolve("clip.tmp");
        try {
            FlightIO.write(pending, session);
            for (int slot = 1; slot <= 100; slot++) {
                Path path = csv.resolveSibling(base + (slot == 1 ? "" : "-" + slot) + ".flight");
                try {
                    // Same volume. Deliberately omit REPLACE_EXISTING and ATOMIC_MOVE,
                    // which can replace an existing target on some file systems.
                    return Files.move(pending, path);
                } catch (FileAlreadyExistsException collision) {
                    // Retry under a distinct name without modifying existing files.
                }
            }
            throw new IOException("No unused clip name for " + base);
        } finally {
            Files.deleteIfExists(pending);
            Files.deleteIfExists(staging);
        }
    }

    public Path latestPath() { return latest; }
    public int savedCount() { return saved; }

    public String status() {
        String detail;
        if (failure != null) detail = failure + " Saved " + saved + "/" + submitted + ".";
        else if (active != null) detail = active.label + " • capturing";
        else if (saved < submitted) detail = "Saving .flight clip…";
        else if (closed && latest != null) detail = saved + " saved • " + latest.getFileName();
        else if (closed) detail = "No count increases recorded.";
        else detail = saved + " clips saved";
        return skipped == 0 ? detail : detail + " Skipped " + skipped + " invalid samples.";
    }

    /** Drain on the session worker, never on the Swing event thread. Stop interrupts
     * the polling thread, so do not propagate its interruption to the clip writer. */
    @Override public void close() {
        if (closed) return;
        closed = true;
        submit("Partial post-window at the end of recording. ");
        history.clear();
        writer.shutdown();
        boolean interrupted = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!writer.isTerminated()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            try { writer.awaitTermination(remaining, TimeUnit.NANOSECONDS); }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
