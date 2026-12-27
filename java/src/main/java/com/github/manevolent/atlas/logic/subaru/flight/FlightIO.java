package com.github.manevolent.atlas.logic.subaru.flight;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.stream.Collectors;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.*;
import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Plain, reviewable measurement clips. They contain no ROM bytes or computed replay columns. */
public final class FlightIO {
    private static final String MAGIC = "#atlas-flight-v1 ";
    private static final String HEADER = "elapsed_ms," + CHANNELS.stream().map(Channel::name).collect(Collectors.joining(","));
    private static final Map<String, Channel> SSM = Map.ofEntries(
            Map.entry("rpm", RPM), Map.entry("map_psia", MAP), Map.entry("map_kpa_abs", MAP),
            Map.entry("baro_kpa_abs", BARO), Map.entry("throttle_pct", TPS), Map.entry("iat_c", IAT),
            Map.entry("coolant_c", ECT), Map.entry("maf_g_s", MAF), Map.entry("ipw_ms", IPW),
            Map.entry("timing_deg", TIMING), Map.entry("afr", LAMBDA), Map.entry("gear", GEAR),
            Map.entry("fbkc_deg", FBKC), Map.entry("roughness_cyl1", R1), Map.entry("roughness_cyl2", R2),
            Map.entry("roughness_cyl3", R3), Map.entry("roughness_cyl4", R4));
    private static final Gson JSON = new Gson();
    private FlightIO() {}

    public record Session(Capture capture, Long triggerMs, String triggerLabel) {
        public Session(Capture c) { this(c, null, ""); }
        public Session slice(int first, int last) {
            if (first == 0 && last == capture.size() - 1) return this;
            boolean include = triggerMs != null && triggerMs >= capture.at(first).ms() && triggerMs <= capture.at(last).ms();
            return new Session(new Capture(capture.name(), capture.sha256(), capture.source(), capture.notes(),
                    capture.frames().subList(first, last + 1)), include ? triggerMs : null, include ? triggerLabel : "");
        }
    }

    // Some Atlas distributions also ship Ghidra's older Gson, which predates record support.
    private static final class Header {
        String name, sha256, notes, triggerLabel;
        Source source;
        Long triggerMs;
        Header() {}
        Header(Capture c, Session s) {
            name = c.name(); sha256 = c.sha256(); source = c.source(); notes = c.notes();
            triggerMs = s.triggerMs; triggerLabel = s.triggerLabel;
        }
    }

    public static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    public static Session read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("Select a local log or capture file.");
        String name = path.getFileName().toString();
        try (var stream = Files.newInputStream(path)) {
            byte[] prefix = stream.readNBytes(32);
            String probe = new String(prefix, UTF_8).replace("\uFEFF", "");
            if (probe.startsWith("%DataLog%")) return new Session(HaltechLog.read(path));
            if (probe.startsWith("BBOX")) {
                if (Files.size(path) != BlackBox.SIZE) throw new IOException("BBOX must contain exactly 536 bytes.");
                BlackBox.Snapshot box = BlackBox.decode(name, Files.readAllBytes(path));
                return new Session(box.capture(), box.reason() == 0 ? null : box.triggerMs(), box.title());
            }
            if (probe.startsWith("source,time_ns")) throw new IOException("Open these edges in Crank balance with a matching reference.");
            if (!probe.startsWith(MAGIC) && !probe.startsWith("utc,elapsed_s,"))
                throw new IOException("Expected a Haltech NSP raw CSV, Atlas SSM2 CSV, BBOX or Atlas flight clip.");
        }
        if (Files.size(path) > 128L * 1024 * 1024) throw new IOException("Clip or SSM2 log exceeds 128 MiB.");
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            try (var in = new BufferedReader(new InputStreamReader(new DigestInputStream(Files.newInputStream(path), sha), UTF_8))) {
                String first = in.readLine().replace("\uFEFF", "");
                if (first.length() > 8192) throw new IOException("Excessive header length.");
                boolean ssm = first.startsWith("utc,elapsed_s,");
                Header meta = null;
                if (!ssm) {
                    meta = JSON.fromJson(first.substring(MAGIC.length()), Header.class);
                    if (meta == null || meta.name == null || meta.notes == null || meta.source == null
                            || meta.sha256 == null || !meta.sha256.matches("[a-f0-9]{64}")
                            || meta.triggerLabel == null || !HEADER.equals(in.readLine()))
                        throw new IOException("Invalid Atlas flight clip header.");
                }
                String[] columns = ssm ? first.split(",", -1) : HEADER.split(",");
                if (ssm && (!Arrays.asList(columns).contains("rpm") || new HashSet<>(Arrays.asList(columns)).size() != columns.length))
                    throw new IOException("SSM2 requires RPM and unique columns.");
                int start = ssm ? 2 : 1;
                Channel[] mapping = new Channel[columns.length];
                EnumSet<Channel> found = EnumSet.noneOf(Channel.class);
                for (int j = start; j < columns.length; j++) {
                    mapping[j] = ssm ? SSM.get(columns[j]) : Channel.valueOf(columns[j]);
                    if (mapping[j] != null && !found.add(mapping[j])) throw new IOException("Ambiguous channel " + mapping[j]);
                }
                var frames = new ArrayList<Frame>();
                long last = -1;
                for (String line; (line = in.readLine()) != null;) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Load cancelled.");
                    if (line.length() > 8192 || frames.size() >= 500_000) throw new IOException("Clip exceeds import limits.");
                    String[] row = line.split(",", -1);
                    int rowNo = frames.size() + (ssm ? 2 : 3);
                    if (row.length != columns.length) throw new IOException("Wrong column count at line " + rowNo);
                    double t = Double.parseDouble(row[start - 1]) * (ssm ? 1000 : 1);
                    long ms = Math.round(t);
                    if (!Double.isFinite(t) || t < 0 || t > 1e12 || ms <= last)
                        throw new IOException("Invalid or non-increasing time at line " + rowNo);
                    last = ms;
                    double[] values = empty();
                    for (int i = start; i < columns.length; i++) {
                        Channel ch = mapping[i];
                        if (ch == null || row[i].isBlank()) continue;
                        double x = Double.parseDouble(row[i]);
                        if (!Double.isFinite(x) || Math.abs(x) > (ch == TICK ? 4294967295L : 1e8))
                            throw new IOException("Invalid " + ch.label + " at line " + rowNo);
                        if (ch.ordinal() >= R1.ordinal() && ch.ordinal() <= R4.ordinal() && (x < 0 || x > 255 || x != Math.rint(x)))
                            throw new IOException("Invalid roughness count at line " + rowNo);
                        values[ch.ordinal()] = switch (columns[i]) {
                            case "map_psia" -> x * 6.894757293168;
                            case "afr" -> x / 14.7;
                            default -> x;
                        };
                    }
                    frames.add(new Frame(ms, values));
                }
                if (frames.isEmpty()) throw new IOException("No samples in this recording.");
                if (ssm) return new Session(new Capture(name, HexFormat.of().formatHex(sha.digest()), Source.SSM2,
                        "Subaru SSM2 • elapsed log time. AFR ÷ 14.7. Roughness is a resettable counter, not torque.", frames));
                return new Session(new Capture(meta.name, meta.sha256, meta.source, meta.notes, frames),
                        meta.triggerMs, meta.triggerLabel);
            }
        } catch (IllegalArgumentException | JsonParseException e) {
            throw new IOException("Invalid flight data. " + e.getMessage(), e);
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    public static void write(Path path, Session session) throws IOException {
        var c = session.capture;
        Header meta = new Header(c, session);
        try (BufferedWriter out = Files.newBufferedWriter(path, UTF_8, CREATE_NEW)) {
            out.write(MAGIC + JSON.toJson(meta) + "\n" + HEADER + "\n");
            for (Frame f : c.frames()) {
                out.write(Long.toString(f.ms()));
                for (Channel ch : CHANNELS) {
                    out.write(',');
                    if (f.has(ch)) out.write(Double.toString(f.get(ch)));
                }
                out.newLine();
            }
        }
    }
}
