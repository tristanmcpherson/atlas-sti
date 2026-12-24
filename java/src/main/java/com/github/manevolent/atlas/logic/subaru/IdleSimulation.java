package com.github.manevolent.atlas.logic.subaru;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import static com.github.manevolent.atlas.logic.subaru.RotationalIdle.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A bounded, synthetic firing-event trace. No project memory or diagnostic transport is involved. */
public final class IdleSimulation {
    private static final String FORMAT = "atlas-sti/rotational-idle-simulation/1";
    public static final int TRACE_LIMIT = 1024;
    public static final String DEMO = "DEMO";

    /** Only simulated inputs are persisted. No switch, permits or live state survive a load. */
    public record Profile(String calibration, int interval, int rpm, int targetRpm, int coolantC) {
        public Profile {
            if (calibration == null || !calibration.matches("[A-Z0-9]{4,16}"))
                throw new IllegalArgumentException("Invalid calibration label");
            if (!validInterval(interval) || rpm < 400 || rpm > 2000 || targetRpm < 650 || targetRpm > 1200
                    || coolantC < 0 || coolantC > 125) throw new IllegalArgumentException("Invalid simulation settings");
        }

        public static Profile demo(String id) {
            return new Profile(id, 9, 900, 800, 85);
        }

        public void save(Path file) throws IOException {
            requireSuffix(file, ".ri.json");
            try (var writer = new JsonWriter(Files.newBufferedWriter(file, UTF_8, StandardOpenOption.CREATE_NEW))) {
                writer.setIndent("  ");
                writer.beginObject().name("format").value(FORMAT).name("calibration").value(calibration)
                        .name("interval").value(interval).name("rpm").value(rpm)
                        .name("targetRpm").value(targetRpm).name("coolantC").value(coolantC).endObject();
            }
        }

        public static Profile load(Path file, String expectedId) throws IOException {
            requireSuffix(file, ".ri.json");
            if (Files.size(file) > 4096) throw new IOException("Profile is too large");
            try (var reader = new JsonReader(Files.newBufferedReader(file, UTF_8))) {
                var seen = new HashSet<String>();
                String format = null, id = null;
                int interval = -1, rpm = -1, target = -1, coolant = -1;
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    if (!seen.add(key)) throw new IOException("Duplicate profile field");
                    switch (key) {
                        case "format" -> format = string(reader);
                        case "calibration" -> id = string(reader);
                        case "interval" -> interval = integer(reader);
                        case "rpm" -> rpm = integer(reader);
                        case "targetRpm" -> target = integer(reader);
                        case "coolantC" -> coolant = integer(reader);
                        default -> throw new IOException("Unknown profile field");
                    }
                }
                reader.endObject();
                if (reader.peek() != JsonToken.END_DOCUMENT || !FORMAT.equals(format))
                    throw new IOException("Expected an Atlas-STI rotational idle simulation profile");
                if (!expectedId.equals(id))
                    throw new IOException("Profile does not match this calibration label (" + expectedId + ")");
                return new Profile(id, interval, rpm, target, coolant);
            } catch (IllegalArgumentException | IllegalStateException invalid) {
                throw new IOException("Invalid simulation profile", invalid);
            }
        }

        private static int integer(JsonReader input) throws IOException {
            if (input.peek() != JsonToken.NUMBER) throw new IOException("Expected a numeric profile value");
            return Integer.parseInt(input.nextString());
        }

        private static String string(JsonReader input) throws IOException {
            if (input.peek() != JsonToken.STRING) throw new IOException("Expected a text profile value");
            return input.nextString();
        }
    }

    public record Frame(Event event, Decision decision) {}
    private final ArrayDeque<Frame> history = new ArrayDeque<>();
    private final RotationalIdle scheduler;
    private final String label;
    private final int interval;
    private final int[] skips = new int[5];
    private long timeUs;
    private int serial;
    private int cylinder = 1;

    public IdleSimulation(Profile profile) {
        label = profile.calibration;
        interval = profile.interval;
        scheduler = new RotationalIdle(interval);
    }

    public Frame advance(Profile profile, boolean switchOn, int permits) {
        if (profile.interval != interval || !label.equals(profile.calibration))
            throw new IllegalArgumentException("Start a new simulation to change the cadence or calibration");
        Event event = new Event((int)(timeUs / 1000), serial++, cylinder, switchOn ? 1 : 0, permits,
                profile.rpm, profile.targetRpm, profile.coolantC);
        Frame frame = new Frame(event, scheduler.step(event));
        if (frame.decision.skip()) skips[cylinder]++;
        if (history.size() == TRACE_LIMIT) history.removeFirst();
        history.addLast(frame);
        // Four-stroke, four-cylinder model. Two firing opportunities per crank revolution.
        timeUs += Math.round(30_000_000.0 / profile.rpm);
        cylinder = following(cylinder);
        return frame;
    }

    public int skipCount(int cylinder) { return skips[cylinder]; }
    public List<Frame> frames() { return List.copyOf(history); }

    public void saveTrace(Path file) throws IOException {
        requireSuffix(file, ".csv");
        if (history.isEmpty()) throw new IOException("No simulated events to save");
        try (var out = Files.newBufferedWriter(file, UTF_8, StandardOpenOption.CREATE_NEW)) {
            out.write("source,calibration,interval,ms,serial,cylinder,switch,permits,rpm,target_rpm,coolant_c,phase,omit_fuel,next_cylinder\n");
            for (Frame frame : history) {
                Event e = frame.event();
                Decision d = frame.decision();
                out.write("simulation," + label + "," + interval + "," + Integer.toUnsignedString(e.ms()) + ","
                        + Integer.toUnsignedString(e.serial()) + "," + e.cylinder() + "," + e.request() + ","
                        + e.permits() + "," + e.rpm() + "," + e.targetRpm() + "," + e.coolantC() + ","
                        + d.phase() + "," + (d.skip() ? 1 : 0) + "," + d.nextCylinder() + "\n");
            }
        }
    }

    private static void requireSuffix(Path path, String suffix) throws IOException {
        if (path.getFileName() == null || !path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(suffix))
            throw new IOException("Choose a " + suffix + " file");
    }
}
