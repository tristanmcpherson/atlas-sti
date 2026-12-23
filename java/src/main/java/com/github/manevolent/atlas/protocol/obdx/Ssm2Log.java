package com.github.manevolent.atlas.protocol.obdx;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/**
 * Writes timestamped SSM2-over-CAN tuning datalogs to CSV without overwriting existing files,
 * enforcing a fixed channel schema and monotonic elapsed seconds.
 */
public final class Ssm2Log implements AutoCloseable {
    private final BufferedWriter out;
    private Instant firstTimestamp;
    private long firstMonotonicNs;
    private boolean useWallClockElapsed;
    private List<Ssm2Channel> headerChannels;

    public Ssm2Log(Path path) throws IOException {
        out = Files.newBufferedWriter(path, UTF_8, CREATE_NEW);
    }

    public void append(Instant timestamp, Ssm2Logger.Sample sample) throws IOException {
        append(timestamp, -1L, sample);
    }

    public void append(Instant timestamp, long monotonicNs, Ssm2Logger.Sample sample) throws IOException {
        if (headerChannels == null) {
            headerChannels = List.copyOf(sample.channels());
            firstTimestamp = timestamp;
            firstMonotonicNs = monotonicNs;
            useWallClockElapsed = (monotonicNs < 0L);
            out.write("utc,elapsed_s");
            for (Ssm2Channel ch : headerChannels) {
                out.write(',');
                out.write(ch.csvHeader());
            }
            out.newLine();
        } else if (!schemasMatch(headerChannels, sample.channels())) {
            throw new IOException("SSM2 CSV channel schema changed mid-recording.");
        }

        double elapsedS;
        if (!useWallClockElapsed && monotonicNs >= 0L) {
            elapsedS = Math.max(0.0, (monotonicNs - firstMonotonicNs) / 1_000_000_000.0);
        } else {
            elapsedS = Math.max(0.0, Duration.between(firstTimestamp, timestamp).toNanos() / 1_000_000_000.0);
        }

        out.write(timestamp.toString());
        out.write(',');
        out.write(String.format(Locale.ROOT, "%.3f", elapsedS));
        for (Ssm2Channel ch : headerChannels) {
            out.write(',');
            double v = sample.get(ch.csvHeader());
            if (Double.isFinite(v)) {
                out.write(String.format(Locale.ROOT, "%.4f", v));
            }
        }
        out.newLine();
        out.flush();
    }

    private static boolean schemasMatch(List<Ssm2Channel> expected, List<Ssm2Channel> actual) {
        if (expected.size() != actual.size()) return false;
        for (int i = 0; i < expected.size(); i++) {
            if (!expected.get(i).csvHeader().equals(actual.get(i).csvHeader())) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void close() throws IOException {
        out.close();
    }
}
