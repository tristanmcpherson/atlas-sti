package com.github.manevolent.atlas.protocol.obdx;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** A timestamp marks the beginning of a sequential set of OBD-II requests. */
public final class VxLog implements AutoCloseable {
    private final BufferedWriter out;
    private boolean started;

    public VxLog(Path path) throws IOException {
        out = Files.newBufferedWriter(path, CREATE_NEW);
    }

    public void append(Instant start, VxDiagnostics.Sample sample) throws IOException {
        if (!started) {
            out.write("utc,rpm,coolant_c,intake_c,map_kpa_absolute,maf_g_s,throttle_pct,speed_kph\n");
            started = true;
        }
        out.write(start.toString());
        for (double v : new double[]{sample.rpm(), sample.coolantC(), sample.intakeC(), sample.mapKpa(),
                sample.mafGps(), sample.throttlePct(), sample.speedKph()}) {
            out.write(',');
            if (Double.isFinite(v)) out.write(Double.toString(v));
        }
        out.newLine();
        out.flush();
    }

    @Override
    public void close() throws IOException {
        out.close();
    }
}
