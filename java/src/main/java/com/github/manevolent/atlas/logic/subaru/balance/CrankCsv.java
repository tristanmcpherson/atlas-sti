package com.github.manevolent.atlas.logic.subaru.balance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.*;

/** Strict numeric interchange. No RPM-to-edge conversion and no implicit units. */
final class CrankCsv {
    private CrankCsv() {}

    private static final String HEADER = "source,time_ns,cycle,phase_deg";
    private static final Pattern ANGLE = Pattern.compile("[0-9]+(?:\\.[0-9]+)?(?:[Ee][+-]?[0-9]+)?");

    static Capture read(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) > 48L * 1024 * 1024)
            throw new IOException("Choose a crank CSV file up to 48 MiB.");
        try (var in = Files.newBufferedReader(path)) {
            String header = in.readLine();
            if (!HEADER.equals(header) && !("\ufeff" + HEADER).equals(header))
                throw new IOException("Expected " + HEADER + ". RPM logs lack indexed crank edges.");
            List<Edge> edges = new ArrayList<>();
            String source = null;
            for (String line; (line = in.readLine()) != null; ) {
                if (edges.size() == MAX_EDGES) throw new IOException("Limit each capture to " + MAX_EDGES + " edges.");
                int row = edges.size() + 2;
                if (line.length() > 128) throw new IOException("Oversized row " + row + ".");
                var fields = line.split(",", -1);
                if (fields.length != 4 || !(fields[0].equals("capture") || fields[0].equals("synthetic")))
                    throw new IOException("Expected capture or synthetic and three numeric fields at row " + row + ".");
                if (source == null) source = fields[0];
                if (!source.equals(fields[0])) throw new IOException("Source changed at row " + row + ".");
                try {
                    if (!ANGLE.matcher(fields[3]).matches()) throw new NumberFormatException("Invalid phase.");
                    edges.add(new Edge(Long.parseLong(fields[1]), Long.parseLong(fields[2]), Double.parseDouble(fields[3])));
                } catch (IllegalArgumentException e) {
                    throw new IOException("Invalid crank edge at row " + row + ". " + e.getMessage(), e);
                }
            }
            try {
                return new Capture(path.getFileName().toString(), "synthetic".equals(source), edges);
            } catch (IllegalArgumentException e) {
                throw new IOException(e.getMessage(), e);
            }
        }
    }

    static void write(Path path, Capture capture) throws IOException {
        String source = capture.synthetic() ? "synthetic," : "capture,";
        try (var out = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW)) {
            out.write(HEADER + "\n");
            for (Edge e : capture.edges())
                out.write(source + e.timeNs() + "," + e.cycle() + "," + e.phaseDeg() + "\n");
        }
    }
}
