package com.github.manevolent.atlas.logic.subaru.flight;

import com.github.manevolent.atlas.logic.subaru.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.*;
import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;

/** Separate address spaces for the reference, each experimental SDF3 pass and the AtlasMod recorder. */
public final class FlightReplay {
    private FlightReplay() {}
    public static final List<String> IDS = List.of("AE5R100V", "AE5R200V");

    public static final class Rom {
        private final byte[] bytes;
        private final String id;
        public Rom(byte[] image) throws IOException {
            bytes = image.clone();
            id = IDS.stream().filter(k -> StiRom.matchesReferenceDigest(k, bytes)).findFirst()
                    .orElseThrow(() -> new IOException("Use an exact 1 MiB AE5R100V or AE5R200V stock reference. Digest did not match."));
        }
        public static Rom read(Path path) throws IOException {
            if (Files.size(path) != 1048576) throw new IOException("Expected a 1 MiB 2015 reference.");
            return new Rom(Files.readAllBytes(path));
        }
        public byte[] image() { return bytes.clone(); }
        public String id() { return id; }
        public String sha256() { return FlightIO.digest(bytes); }
        @Override public String toString() { return id; }
    }

    public enum Scenario {
        PRESSURE("Pressure drop", "Reduce modeled injector differential over 300 ms and hold it below the original trace."),
        CORRECTION("FBKC pulse", "Send a simulated −4° feedback correction to the recorder for 150 ms. No timing command is changed."),
        BLEND("E10 comparison", "Model the same inputs with 10% ethanol throughout pass B.");
        public final String label, description;
        Scenario(String label, String description) { this.label = label; this.description = description; }
        @Override public String toString() { return label; }
    }

    public record Point(long ms, long sourceMs, double rpm, double map, double aDiff, double bDiff,
                        double load, double stockTiming, double aTiming, double bTiming,
                        double aBaseMs, double bBaseMs, boolean aCut, boolean bCut,
                        double fbkc, int flags, boolean pressurePending) {}
    public record Result(Rom rom, Scenario scenario, int lossKpa, long anchor, List<Point> points,
                         long engineSteps, long recorderSteps, long referenceSteps, String assumptions,
                         byte[] box, BlackBox.Snapshot snapshot, Source source, String sourceDigest) {
        public Result { box = box.clone(); }
        @Override public byte[] box() { return box.clone(); }
        public long first() { return points.getFirst().ms; }
        public long last() { return points.getLast().ms; }
        public long triggerAt() { return first() + (snapshot.triggerTick() - 1) * 10L; }
        public long firstCut() { return points.stream().filter(Point::bCut).mapToLong(Point::ms).findFirst().orElse(-1); }
        public long firstLow() { return points.stream().filter(Point::pressurePending).mapToLong(Point::ms).findFirst().orElse(-1); }
        public Point at(long ms) {
            return points.get((int)Math.clamp(Math.round((ms - first()) / 10.0), 0, points.size() - 1));
        }
    }

    private static StiCarSimulator simulator(Rom rom) throws IOException {
        var sim = new StiCarSimulator(rom.bytes, rom.id, StiSdFlexPatch.Config.defaults());
        if (!sim.patchedRom().checksumsValid()) throw new IOException("SDF3 in-memory checksum failure.");
        sim.setScenario(StiCarSimulator.Scenario.MANUAL_BENCH);
        return sim;
    }

    private static double input(Frame f, Channel ch, double fallback, double lo, double hi) throws IOException {
        double x = f.has(ch) ? f.get(ch) : fallback;
        if (!Double.isFinite(x) || x < lo || x > hi)
            throw new IOException(ch.label + " outside replay range at " + f.ms() + " ms. Pick another event.");
        return x;
    }

    public static Result run(Capture c, long event, Rom rom, Scenario scenario, int lossKpa) throws IOException {
        Objects.requireNonNull(rom);
        Objects.requireNonNull(scenario);
        if (lossKpa < 0 || lossKpa > 300) throw new IOException("Simulated pressure loss must be 0–300 kPa.");
        int i = c.nearest(event);
        long t0 = c.at(i).ms();
        if (!c.has(MAP) || !c.has(RPM)) throw new IOException("Replay requires RPM and absolute manifold pressure.");
        var required = EnumSet.of(RPM, MAP);
        var assumptions = new ArrayList<String>();
        for (var ch : List.of(IAT, BARO, TPS, ECT, BLEND, DIFF)) if (c.has(ch)) required.add(ch);
        if (!required.contains(IAT)) assumptions.add("IAT 25 °C");
        if (!required.contains(BARO)) assumptions.add("baro 101.3 kPa");
        if (!required.contains(TPS)) assumptions.add("throttle 50%");
        if (!required.contains(ECT)) assumptions.add("coolant 90 °C");
        if (!required.contains(DIFF)) assumptions.add("ΔP 400 kPa");
        assumptions.add(required.contains(BLEND) ? "secondary fuel % used as ethanol %" : "E10");
        if (!complete(c.at(i), required)) throw new IOException("Missing inputs or stopped engine at cursor. Select a running segment.");
        int start = i, end = i;
        while (start > 0 && c.at(start - 1).ms() >= t0 - 2600 && connected(c, start - 1, required)) start--;
        while (end + 1 < c.size() && c.at(end + 1).ms() <= t0 + 1800 && connected(c, end, required)) end++;
        long from = t0 - (t0 - c.at(start).ms()) / 10L * 10L, to = c.at(end).ms();
        if (to - from < 100) throw new IOException("Need at least 100 ms of contiguous input. Gaps above 250 ms end replay.");
        int needed = switch (scenario) { case PRESSURE -> 300; case CORRECTION -> 150; case BLEND -> 0; };
        if (to - t0 < needed)
            throw new IOException("Select an earlier point. This scenario needs " + needed
                    + " ms of continuous data after the cursor. Only " + (to-t0) + " ms remain.");
        var a = simulator(rom);
        var b = simulator(rom);
        var nativeCpu = new Sh2eEmulator(rom.bytes);
        var p = StiSdFlexPatch.profile(rom.id);
        var recorder = new RecorderCpu();
        var points = new ArrayList<Point>();
        int cursor = start;
        try {
            for (long ms = from; ms <= to; ms += 10) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Replay cancelled.");
                while (cursor < end && c.at(cursor + 1).ms() <= ms) cursor++;
                var f = c.at(cursor);
                double rpm = input(f, RPM, Double.NaN, 300, 10000);
                double map = input(f, MAP, Double.NaN, 5, 450);
                double baro = input(f, BARO, 101.3, 50, 120);
                double iat = input(f, IAT, 25, -50, 160);
                double ect = input(f, ECT, 90, -50, 160);
                double tps = input(f, TPS, 50, 0, 100);
                double eth = input(f, BLEND, 10, 0, 100);
                double diff = input(f, DIFF, 400, 0, 800);
                double bDiff = scenario == Scenario.PRESSURE
                        ? Math.max(0, diff - lossKpa * Math.clamp((ms - t0) / 300.0, 0, 1)) : diff;
                if (map + bDiff < 101.3)
                    throw new IOException("Rail pressure exceeds the modeled D11 range. Reduce the loss or change event.");
                var x = a.stepRecorded((ms - from) / 1000., rpm, map, baro, iat, ect, tps, eth, diff);
                var y = b.stepRecorded((ms - from) / 1000., rpm, map, baro, iat, ect, tps,
                        scenario == Scenario.BLEND ? 10 : eth, bDiff);
                if (x.ecu().faultD11() || y.ecu().faultD11())
                    throw new IOException("D11 rail sensor outside the simulated voltage range at " + ms + " ms.");
                if (x.abiClobberCount() != 0 || y.abiClobberCount() != 0
                        || x.ecu().magic() != StiSdFlexPatch.PATCH_MAGIC || y.ecu().magic() != StiSdFlexPatch.PATCH_MAGIC)
                    throw new IOException("Simulator execution check failed.");
                // Unmodified OEM lookup, evaluated at A's modeled load. Not final commanded timing.
                nativeCpu.setR(4, p.descTimingPower());
                nativeCpu.setFr(4, (float) x.oemLoadGRev());
                nativeCpu.setFr(5, (float) rpm);
                var lookup = nativeCpu.call(StiSdFlexPatch.STOCK_3D_LOOKUP_ADDR, 5000, true);
                if (!lookup.clobberedRegs().isEmpty() || !Float.isFinite(lookup.fr0())) throw new IOException("OEM lookup failed.");
                // Explicit translation. The two programs are separate builds with different status bits.
                int faults = (y.ecu().safetyFpLow() ? 4 : 0) | (y.ecu().safetyFpLatched() ? 8 : 0)
                        | (y.ecu().overboost() ? 0x10 : 0);
                float fbkc = scenario == Scenario.CORRECTION && ms >= t0 && ms < t0 + 150 ? -4f :
                        (f.has(FBKC) ? (float) f.get(FBKC) : 0f);
                recorder.step((float)rpm, (float)map, f.has(LAMBDA) ? (float)f.get(LAMBDA) : 0f,
                        (float)(y.oemBaseTimingDeg() - x.oemBaseTimingDeg()), y.ecu().fpDiffKpa(), fbkc, faults);
                points.add(new Point(ms, f.ms(), rpm, map, x.ecu().fpDiffKpa(), y.ecu().fpDiffKpa(),
                        x.oemLoadGRev(), lookup.fr0(), x.oemBaseTimingDeg(), y.oemBaseTimingDeg(),
                        x.oemBaseIpwMs(), y.oemBaseIpwMs(), x.oemFuelCutByte() != 0, y.oemFuelCutByte() != 0,
                        fbkc, faults, y.ecu().safetyFpLow()));
            }
        } catch (Sh2eEmulator.EmuFault e) { throw new IOException("SH-2E execution stopped. " + e.getMessage(), e); }
        var bytes = recorder.bytes();
        return new Result(rom, scenario, lossKpa, t0, List.copyOf(points), a.latest().sh2eTotalSteps() + b.latest().sh2eTotalSteps(),
                recorder.steps(), nativeCpu.totalSteps(), String.join(" · ", assumptions), bytes, BlackBox.decode("Simulated BBOX", bytes),
                c.source(), c.sha256());
    }

    private static boolean complete(Frame f, Set<Channel> required) {
        return f.get(RPM) >= 300 && required.stream().allMatch(f::has);
    }
    private static boolean connected(Capture c, int left, Set<Channel> required) {
        return c.at(left + 1).ms() - c.at(left).ms() <= 250 && complete(c.at(left), required) && complete(c.at(left + 1), required);
    }

    public static void writeCsv(Path path, Result r) throws IOException {
        try (var w = Files.newBufferedWriter(path, java.nio.charset.StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            w.write("model_ms,held_source_ms,event_offset_ms,rpm,map_kpa_abs,a_diff_kpa,b_diff_kpa,a_load_g_rev,stock_lookup_deg,a_timing_deg,b_timing_deg,a_base_ms,b_base_ms,a_cut,b_cut,recorder_fbkc_deg,recorder_fault_bits,b_low_flag,reference_id,scenario,loss_kpa,source_type,source_sha256,assumptions\n");
            String metadata = "," + r.rom.id + "," + r.scenario.name() + "," + (r.scenario == Scenario.PRESSURE ? r.lossKpa : "")
                    + "," + r.source + "," + r.sourceDigest + "," + r.assumptions;
            for (var p : r.points) {
                w.write(p.ms + "," + p.sourceMs + "," + (p.ms-r.anchor) + "," + p.rpm + "," + p.map + "," + p.aDiff + ","
                        + p.bDiff + "," + p.load + "," + p.stockTiming + "," + p.aTiming + "," + p.bTiming + ","
                        + p.aBaseMs + "," + p.bBaseMs + "," + p.aCut + "," + p.bCut + "," + p.fbkc + "," + p.flags + "," + p.pressurePending + metadata + "\n");
            }
        }
    }
}
