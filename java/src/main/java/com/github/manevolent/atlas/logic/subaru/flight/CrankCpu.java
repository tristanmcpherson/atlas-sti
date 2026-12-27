package com.github.manevolent.atlas.logic.subaru.flight;

import com.github.manevolent.atlas.logic.subaru.Sh2eEmulator;
import com.github.manevolent.atlas.logic.subaru.StiRom;
import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Offline replay of isolated factory crank and roughness routines from two stock 2015 images.
 * The capture supplies #1 firing TDC and the 720° phase. The ROM recognizes the 36-2-2-2
 * pattern within a revolution. This does not simulate cam acquisition, the scheduler, other
 * engine inputs, the misfire decision or its counters. No vehicle I/O or ROM changes.
 *
 * <p>Accepts nominal 10° edges separated by integer multiples of 250 ns. A complete 10°
 * encoder trace is reduced to the factory wheel by dropping its six extra edges per revolution.
 * An already gapped trace must have precisely the same pattern. No edges are interpolated.
 */
public final class CrankCpu {
    private static final int TICK_NS = 250;
    private static final int ICR0A = 0xFFFFF434, ICR10A = 0xFFFFF6D0;
    private static final int TOOTH = 0xFFFF4165, SYNC = 0xFFFF418C;
    private static final int PERIOD = 0xFFFF4174, CAPTURE = 0xFFFF4184;
    private static final int SPEED = 0xFFFF4150, ELAPSED = 0xFFFF4158;
    private static final int HISTORY = 0xFFFF4334;

    /** Six 30° periods ending at this edge. Both speeds use the same time span. */
    public record Sample(double seconds, double phaseDeg, double rpm, double analyticalRpm) {}

    /**
     * A 90° measurement repeated every 180°. Ordinals 0..3 start at 100°, 280°, 460°, 640°.
     * The factory terms lag the current window by two events. They are the positive parts
     * of two-back−three-back and four-back−five-back speeds in RPM. Neither is a diagnosis.
     */
    public record Window(double seconds, int ordinal, double rpm, double riseRpm, double priorRiseRpm) {}

    /** Times start at the first input edge. Incomplete initial windows are omitted. */
    public record Report(String calibrationId, boolean synthetic, long steps, double maxRpmError,
                         List<Sample> samples, List<Window> windows) {
        public Report {
            samples = List.copyOf(samples);
            windows = List.copyOf(windows);
        }
    }

    private final Sh2eEmulator cpu;
    private final int roughnessEntry, ramShift;
    private final List<Sample> samples = new ArrayList<>();
    private final List<Window> windows = new ArrayList<>();
    private final long[] boundaries = new long[6];
    private int boundaryCount, sectorCount, sectorOrdinal;
    private long sectorStart = -1;
    private double maxError;

    public static Report run(byte[] rom, String id, CrankBalance.Capture capture) throws IOException {
        if (!("AE5R100V".equals(id) || "AE5R200V".equals(id)) || rom == null || rom.length != StiRom.SIZE)
            throw new IOException("Choose the stock AE5R100V or AE5R200V reference image.");
        byte[] snapshot = rom.clone();
        if (!StiRom.matchesReferenceDigest(id, snapshot))
            throw new IOException("The image does not match the exact stock reference for " + id + ".");
        if (capture == null) throw new IOException("Choose a phase-indexed crank capture.");
        boolean fullGrid = validate(capture.edges());
        try {
            var replay = new CrankCpu(snapshot, id.equals("AE5R200V"));
            replay.decode(capture.edges(), fullGrid);
            if (replay.samples.isEmpty() || replay.windows.isEmpty())
                throw new IOException("Insufficient synchronized edges. Include at least two complete 720° cycles.");
            return new Report(id, capture.synthetic(), replay.cpu.totalSteps(), replay.maxError,
                    replay.samples, replay.windows);
        } catch (Sh2eEmulator.EmuFault fault) {
            throw new IOException("Stock crank replay stopped. " + fault.getMessage(), fault);
        }
    }

    private CrankCpu(byte[] rom, boolean later) throws IOException {
        cpu = new Sh2eEmulator(rom);
        roughnessEntry = later ? 0x081D28 : 0x081B6C;
        ramShift = later ? 0x14 : 0;
        // Isolate the tooth state machine from the asynchronous cam and event dispatcher.
        cpu.writeU8(0xFFFF4170, 2);
        call(0x0071CA);
        // Arguments of the primary factory window setup call at 0x810EA / 0x812A6.
        int setup = later ? 0x0C66F7 : 0x0C66E7;
        cpu.writeU8(HISTORY + 58, cpu.readU8(setup));
        cpu.writeU8(HISTORY + 59, cpu.readU8(setup + 2));
    }

    private static boolean missing(int degrees) {
        return switch (degrees % 360) {
            case 120, 130, 150, 160, 300, 310 -> true;
            default -> false;
        };
    }

    private static boolean validate(List<CrankBalance.Edge> edges) throws IOException {
        boolean full = edges.stream().anyMatch(e -> missing((int) e.phaseDeg()));
        int next = -1;
        long cycle = edges.getFirst().cycle();
        long origin = edges.getFirst().timeNs();
        for (int i = 0; i < edges.size(); i++) {
            var edge = edges.get(i);
            if (edge.phaseDeg() % 10 != 0 || (i > 0 && edge.phaseDeg() != next)
                    || edge.cycle() != cycle)
                throw new IOException("Edge " + (i + 1) +
                        " does not follow the 10° or Subaru 36-2-2-2 grid relative to #1 firing TDC.");
            if ((edge.timeNs() - origin) % TICK_NS != 0)
                throw new IOException("Edge " + (i + 1) + " is off the 250 ns timer grid.");
            next = ((int) edge.phaseDeg() + 10) % 720;
            if (!full) while (missing(next)) next += 10;
            if (next == 0) cycle++;
        }
        return full;
    }

    private void decode(List<CrankBalance.Edge> edges, boolean fullGrid) throws IOException {
        long origin = edges.getFirst().timeNs(), prior = -1;
        boolean locked = false;
        for (var edge : edges) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Crank replay stopped.");
            int angle = (int) edge.phaseDeg();
            if (fullGrid && missing(angle)) continue;
            long time = edge.timeNs() / TICK_NS;
            if (prior < 0) {
                prior = time;
                continue;
            }
            int period = span(time, prior);
            prior = time;
            cpu.writeU32(ICR0A, (int) time); // Free-running capture wraps modulo 2^32.
            cpu.writeU32(ICR10A, period);
            call(0x007290);
            if (!locked && cpu.readU8(SYNC) == 0) continue;
            locked = true;
            int slot = (angle / 10 + 1) % 72; // ROM slot zero is 10° before TDC.
            if (cpu.readU8(SYNC) != 1 || cpu.readU8(TOOTH) != slot % 36
                    || cpu.readU32(CAPTURE) != (int) time || cpu.readU32(0xFFFF417C) != period)
                throw new IOException("Factory tooth decoder lost alignment at cycle " +
                        edge.cycle() + ", " + angle + "°.");
            double seconds = (edge.timeNs() - origin) / 1e9;
            if (slot % 3 == 0) speed(slot, time, seconds);
            if (slot % 18 == 11 || slot % 18 == 2) sector(slot, time, seconds);
        }
    }

    private void speed(int slot, long time, double seconds) throws IOException {
        // The acquisition edge alone cannot establish a complete 30° interval.
        int index = boundaryCount % boundaries.length;
        long start = boundaries[index];
        if (boundaryCount > 0) {
            int previous = (boundaryCount - 1) % boundaries.length;
            if (cpu.readU32(PERIOD) != span(time, boundaries[previous]))
                throw new IOException("Factory sector period disagrees with the edge timestamps.");
            cpu.setR(4, slot / 3);
            call(0x007A72);
            if (boundaryCount >= boundaries.length) {
                int elapsed = span(time, start);
                double rpm = cpu.readF32(SPEED);
                double phase = cpu.readF32(0xFFFF4168);
                if (cpu.readU32(ELAPSED) != elapsed || phase != (slot * 10 + 710) % 720
                        || !Double.isFinite(rpm) || rpm <= 0)
                    throw new IOException("Factory speed history disagrees with the 180° interval.");
                double analytical = 120_000_000.0 / elapsed;
                samples.add(new Sample(seconds, phase, rpm, analytical));
                maxError = Math.max(maxError, Math.abs(rpm - analytical));
            }
        }
        boundaries[index] = time;
        boundaryCount++;
    }

    private void sector(int slot, long time, double seconds) throws IOException {
        boolean opening = slot % 18 == 11;
        if (!opening && sectorStart < 0) return;
        cpu.writeU8(0xFFFF4166, 1);          // Phase comes from the capture, not inferred cam sync.
        cpu.writeU8(0xFFFF4167, slot / 3);
        cpu.writeU8(0xFFFF457C, 1);          // Model an already pending event. No task dispatch.
        cpu.setR(4, 0);                      // Primary window bank.
        call(0x00BC00);
        if (opening) {
            sectorStart = time;
            sectorOrdinal = slot / 18;
            return;
        }
        int elapsed = span(time, sectorStart);
        sectorStart = -1;
        int ordinal = cpu.readU8(HISTORY + 60);
        float rpm = cpu.readF32(HISTORY);
        if (ordinal != sectorOrdinal || cpu.readU32(HISTORY + 48) != elapsed
                || !Float.isFinite(rpm) || rpm <= 0)
            throw new IOException("Factory roughness window lost phase.");
        if (++sectorCount < 6) return;

        // Mirror the six-value primary history copy (0x810A8 / 0x81264).
        // The next factory routine reads the older four entries, starting at A61C / A630.
        for (int n = 0; n < 6; n++)
            cpu.writeF32(0xFFFFA614 + ramShift + n * 4, cpu.readF32(HISTORY + n * 4));
        call(roughnessEntry);
        windows.add(new Window(seconds, ordinal, rpm,
                cpu.readF32(0xFFFF9F40 + ramShift), cpu.readF32(0xFFFF9F44 + ramShift)));
    }

    private static int span(long end, long start) throws IOException {
        long ticks = end - start;
        if (ticks <= 0 || ticks > Integer.MAX_VALUE)
            throw new IOException("Crank interval is outside the supported timer range.");
        return (int) ticks;
    }

    private void call(int entry) throws IOException {
        var result = cpu.call(entry, 2_000, true);
        if (!result.clobberedRegs().isEmpty())
            throw new IOException("Factory crank routine did not preserve registers at 0x%06X.".formatted(entry));
    }
}
