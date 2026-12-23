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

/** Writes timestamped SSM2-over-CAN tuning datalogs to CSV without overwriting existing files. */
public final class Ssm2Log implements AutoCloseable {
    private final BufferedWriter out;
    private Instant firstTimestamp;
    private List<Ssm2Channel> headerChannels;

    public Ssm2Log(Path path) throws IOException {
        out = Files.newBufferedWriter(path, UTF_8, CREATE_NEW);
    }

    public void append(Instant timestamp, Ssm2Logger.Sample sample) throws IOException {
        if (headerChannels == null) {
            headerChannels = sample.channels();
            firstTimestamp = timestamp;
            out.write("utc,elapsed_s");
            for (Ssm2Channel ch : headerChannels) {
                out.write(',');
                out.write(ch.csvHeader());
            }
            out.newLine();
        }
        double elapsedS = Duration.between(firstTimestamp, timestamp).toNanos() / 1_000_000_000.0;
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

    @Override
    public void close() throws IOException {
        out.close();
    }
}
