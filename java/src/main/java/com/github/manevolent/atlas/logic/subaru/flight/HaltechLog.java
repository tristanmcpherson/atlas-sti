package com.github.manevolent.atlas.logic.subaru.flight;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;

/**
 * Reads Haltech NSP raw-channel CSV in one pass. Each row updates only some channels.
 * The full-log overview uses a causal 20 Hz grid. A bounded window preserves the
 * original observation times, including changes that fall between overview ticks.
 */
public final class HaltechLog {
    private HaltechLog() {}

    private static final int STEP_MS = 50;
    private static final int MAX_FRAMES = 288_000; // Four hours of continuous 20 Hz output.
    private static final int MAX_CHANNELS = 4096;
    private static final int DAY_MS = 86_400_000;

    // Source labels can be misleading (e.g. on some NSP builds ID 224 is a sentence,
    // type Raw). Use data IDs and validate their encoding before interpreting a value.
    private record Field(int id, Flight.Channel channel, String type, int maxAgeMs) {
        Field(int id, Flight.Channel channel, String type) {
            this(id, channel, type, 50);
        }

        boolean accepts(String actual) {
            return type.equals(actual) || (id == 224 && actual.equals("Raw"))
                    || (type.equals("Pressure") && actual.equals("AbsPressure"));
        }

        double decode(int v) {
            // A *present* invalid reading clears the previous reading immediately.
            if (v == 65535 || v <= -2_000_000_000 || v >= 2_000_000_000) return Double.NaN;
            return switch (channel) {
                case RPM -> v >= 0 && v <= 20_000 ? v : Double.NaN;
                case MAP, BARO -> v > 0 && v <= 10_000 ? v / 10.0 : Double.NaN;
                case DIFF -> v / 10.0; // Differential can be negative, e.g. at power-up.
                case TPS, BLEND -> v >= 0 && v <= 1000 ? v / 10.0 : Double.NaN;
                case DUTY -> v >= 0 ? v / 10.0 : Double.NaN;
                case TIMING, TRIM1, TRIM2, TRIM3, TRIM4 -> v / 10.0;
                case LAMBDA, TARGET -> v > 0 && v < 2500 ? v / 1000.0 : Double.NaN;
                case IAT, ECT -> v > 0 ? (v * 10.0 - 27315) / 100.0 : Double.NaN;
                case IPW -> v >= 0 ? v / 1000.0 : Double.NaN; // ID 600 is microseconds.
                case GEAR, AUX, K1, K2, K3, K4 -> v;
                default -> throw new IllegalStateException("Missing decoder for " + channel);
            };
        }
    }

    private static final List<Field> FIELDS = List.of(
            new Field(384, RPM, "EngineSpeed"), new Field(224, MAP, "Pressure"),
            new Field(225, TPS, "Percentage"), new Field(228, IAT, "Temperature", 150),
            new Field(229, ECT, "Temperature", 150), new Field(257, BARO, "Pressure"),
            new Field(285, BLEND, "Percentage", 250), new Field(421, DIFF, "Pressure"),
            new Field(8018, LAMBDA, "AFR"), new Field(132, TARGET, "AFR"),
            new Field(518, TIMING, "Angle"), new Field(12214, DUTY, "Percentage"),
            new Field(405, GEAR, "Gear"), new Field(1529, AUX, "Raw"),
            new Field(15585, K1, "Decibel"), new Field(15589, K2, "Decibel"),
            new Field(15593, K3, "Decibel"), new Field(15597, K4, "Decibel"),
            new Field(15633, TRIM1, "Angle"), new Field(15634, TRIM2, "Angle"),
            new Field(15635, TRIM3, "Angle"), new Field(15636, TRIM4, "Angle"),
            new Field(600, IPW, "Time_us"));

    public static Flight.Capture read(Path path) throws IOException {
        return parse(path, null);
    }

    /**
     * Includes every distinct source timestamp within the inclusive elapsed-time bounds.
     * Earlier rows seed the freshness state. No clipping, interpolation, time rebasing or
     * rehashing of the subset is performed.
     */
    public static Flight.Capture readWindow(Path path, long startMs, long endMs) throws IOException {
        if (startMs < 0 || endMs < startMs || endMs - startMs > 30_000) {
            throw new IOException("Select an elapsed interval of up to 30 seconds, beginning at or after 0 ms");
        }
        return parse(path, new Window(startMs, endMs));
    }

    private record Window(long start, long end) {}

    private static Flight.Capture parse(Path path, Window window) throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }

        Reader reader = new Reader(window);
        try (InputStream input = new DigestInputStream(Files.newInputStream(path), sha)) {
            reader.readLines(input);
        }
        if (reader.lastMs < 0) throw new IOException("No raw Haltech data rows found");
        reader.emitThrough(reader.lastMs);
        if (reader.frames.isEmpty()) throw new IOException("No Haltech observations in that time interval");
        if (window == null && reader.frames.stream().noneMatch(frame -> frame.has(RPM))) {
            throw new IOException("No valid RPM samples in the selected Haltech log");
        }
        String times = window == null ? "50 ms grid from the first log row. Brief peaks can fall between ticks."
                : "Native timestamps from the first log row. Channels update at different rates.";
        String notes = times + " Latest value at or before each timestamp. Maximum ages 50 ms, "
                + "IAT and coolant 150 ms, secondary fuel 250 ms. "
                + "MAP is the selected ECU value (ID 224). Knock signals are raw.";
        return new Flight.Capture(path.getFileName().toString(), HexFormat.of().formatHex(sha.digest()),
                Flight.Source.HALTECH, notes, reader.frames);
    }

    private static final class Reader {
        private final Window window;
        private final List<Flight.Frame> frames = new ArrayList<>();
        private final double[] values = Flight.empty();
        private final long[] expires = new long[values.length];
        private final List<Field> columns = new ArrayList<>();
        private final EnumSet<Flight.Channel> mapped = EnumSet.noneOf(Flight.Channel.class);
        private int line;
        private int id = -1;
        private boolean awaitingId;
        private int previousClock = -1;
        private long lastMs = -1;
        private long nextMs;

        Reader(Window window) {
            this.window = window;
        }

        // Bound memory even if an input contains no line terminators. Only the
        // requested frames are retained. Hash the actual bytes in the same pass.
        void readLines(InputStream input) throws IOException {
            byte[] block = new byte[65_536];
            int pending = 0;
            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Import cancelled");
                int read = input.read(block, pending, block.length - pending);
                if (read < 0) break;
                int start = 0;
                int limit = pending + read;
                for (int i = pending; i < limit; i++) {
                    if (block[i] != '\n') continue;
                    accept(block, start, i);
                    start = i + 1;
                }
                pending = limit - start;
                if (pending == block.length) throw error("Line exceeds 65,535 bytes");
                if (pending > 0) System.arraycopy(block, start, block, 0, pending);
            }
            if (pending > 0) accept(block, 0, pending);
        }

        private IOException error(String reason) {
            return new IOException("Haltech CSV line " + line + " — " + reason);
        }

        private void accept(byte[] block, int start, int end) throws IOException {
            line++;
            if (end > start && block[end - 1] == '\r') end--;
            if (start == end && line != 1) return;
            String row = new String(block, start, end - start, StandardCharsets.UTF_8);
            if (line == 1) {
                if (!row.equals("%DataLog%") && !row.equals("\uFEFF%DataLog%"))
                    throw error("Expected %DataLog% marker");
                return;
            }
            if (lastMs < 0 && !Character.isDigit(row.charAt(0))) {
                header(row);
                return;
            }
            if (lastMs < 0 && (id >= 0 || awaitingId || !mapped.contains(RPM))) {
                throw error("Incomplete channel metadata or missing RPM (ID 384)");
            }
            int clock = timeOfDay(row);
            int delta = previousClock == -1 ? 0 : clock - previousClock;
            if (delta < 0) {
                if (previousClock < DAY_MS - 3_600_000 || clock >= 3_600_000)
                    throw error("Time went backwards outside a midnight rollover");
                delta += DAY_MS;
            }
            previousClock = clock;
            long now = Math.max(lastMs, 0) + delta;
            // Wait for all updates with the same timestamp. Never expose the current
            // row's values to a preceding sample.
            if (now > lastMs) emitThrough(now - 1);
            lastMs = now;
            update(row, now);
        }

        private void header(String row) throws IOException {
            if (line > 24_576) throw error("Header too long or timestamps missing");
            if (row.startsWith("Channel : ")) {
                if (awaitingId || id >= 0) throw error("Incomplete channel metadata");
                if (columns.size() >= MAX_CHANNELS) throw error("Too many channels");
                awaitingId = true;
            } else if (row.startsWith("ID : ")) {
                if (!awaitingId) throw error("Unexpected channel ID");
                try {
                    id = Integer.parseUnsignedInt(row.substring(5).strip());
                } catch (NumberFormatException bad) {
                    throw error("Malformed channel ID");
                }
                if (id < 0) throw error("Channel ID out of range");
                awaitingId = false;
            } else if (row.startsWith("Type : ")) {
                if (id < 0) throw error("Channel type without an ID");
                Field field = FIELDS.stream().filter(f -> f.id == id).findFirst().orElse(null);
                if (field != null) {
                    if (!field.accepts(row.substring(7).strip())) throw error("Unexpected encoding for ID " + id);
                    if (!mapped.add(field.channel)) throw error("Duplicate channel ID " + id);
                }
                columns.add(field);
                id = -1;
            }
        }

        private int timeOfDay(String row) throws IOException {
            if (row.length() < 13 || row.charAt(2) != ':' || row.charAt(5) != ':'
                    || row.charAt(8) != '.' || row.charAt(12) != ',') throw error("Expected HH:mm:ss.SSS");
            for (int i = 0; i < 12; i++) {
                if (i != 2 && i != 5 && i != 8 && (row.charAt(i) < '0' || row.charAt(i) > '9'))
                    throw error("Invalid clock digit");
            }
            int h = Integer.parseInt(row, 0, 2, 10);
            int m = Integer.parseInt(row, 3, 5, 10);
            int s = Integer.parseInt(row, 6, 8, 10);
            if (h > 23 || m > 59 || s > 59) throw error("Clock out of range");
            return ((h * 60 + m) * 60 + s) * 1000 + Integer.parseInt(row, 9, 12, 10);
        }

        private void update(String row, long now) throws IOException {
            int start = 13;
            for (int col = 0; col < columns.size(); col++) {
                int end = row.indexOf(',', start);
                if (end < 0) {
                    if (col + 1 < columns.size()) throw error("Missing data columns");
                    end = row.length();
                }
                Field field = columns.get(col);
                if (field != null && start < end) {
                    int index = field.channel.ordinal();
                    try {
                        values[index] = field.decode(Integer.parseInt(row, start, end, 10));
                    } catch (NumberFormatException bad) {
                        throw error("Expected raw integer for ID " + field.id);
                    }
                    expires[index] = now + field.maxAgeMs;
                }
                start = end + 1;
            }
            if (start <= row.length()) throw error("Too many data columns");
        }

        void emitThrough(long limit) throws IOException {
            if (window != null) {
                if (lastMs >= window.start && lastMs <= window.end) emit(lastMs);
                return;
            }
            // Skip the interior of a gap once even the slowest channel has expired.
            while (nextMs <= Math.min(limit, lastMs + 300)) {
                emit(nextMs);
                nextMs += STEP_MS;
            }
            if (nextMs <= limit) nextMs = (limit / STEP_MS + 1) * STEP_MS;
        }

        private void emit(long ms) throws IOException {
            if (frames.size() == MAX_FRAMES) throw error("Log exceeds 288,000 output samples");
            for (int i = 0; i < values.length; i++) {
                if (expires[i] < ms) values[i] = Double.NaN;
            }
            frames.add(new Flight.Frame(ms, values));
        }
    }
}
