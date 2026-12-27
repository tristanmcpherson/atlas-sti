package com.github.manevolent.atlas.logic.subaru.flight;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;

/** AtlasMod v2.1. The ABI has no timebase, count, CRC or origin field. */
public final class BlackBox {
    public static final int SIZE = 536;
    private static final String[] REASONS = {"Untriggered", "Knock correction", "Low fuel pressure",
            "Lean flag", "Overboost", "High EGT", "Low oil pressure", "MAP fault"};
    private BlackBox() {}

    public record Snapshot(Flight.Capture capture, boolean frozen, int reason, long triggerTick, long triggerMs) {
        public String title() { return REASONS[reason]; }
    }

    private static long distance(long a, long b) { return (b - a) & 0xffff_ffffL; }

    public static Snapshot decode(String name, byte[] data) throws IOException {
        if (data.length != SIZE) throw new IOException("Expected a 536-byte AtlasMod BBOX snapshot.");
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        if (b.getInt() != 0x42424F58) throw new IOException("Invalid BBOX signature.");
        int frozen = b.getInt(), reason = b.getInt();
        long trigger = Integer.toUnsignedLong(b.getInt());
        int next = b.getInt(), post = b.getInt();
        if (frozen < 0 || frozen > 1 || reason < 0 || reason >= REASONS.length || next < 0 || next >= 16
                || post < 0 || post >= 16 || (frozen == 1 && (reason == 0 || post != 0))
                || (reason == 0 && post != 0)) throw new IOException("Inconsistent BBOX header.");

        var frames = new ArrayList<Flight.Frame>();
        long first = 0, prev = 0;
        int skipped = 0;
        for (int i = 0; i < 16; i++) {
            int slot = (next + i) % 16;
            int offset = 24 + 32 * slot;
            boolean blank = true;
            for (int j = offset; j < offset + 32; j++) if (data[j] != 0) { blank = false; break; }
            if (blank) {
                if (!frames.isEmpty() || slot < next) throw new IOException("Hole inside the BBOX ring.");
                skipped++;
                continue;
            }
            if (skipped > 0 && slot != frames.size()) throw new IOException("Inconsistent BBOX write index.");
            b.position(offset);
            long tick = Integer.toUnsignedLong(b.getInt());
            if (frames.isEmpty()) first = tick;
            else if (distance(prev, tick) == 0 || distance(prev, tick) > 1_000_000L)
                throw new IOException("Invalid BBOX tick sequence at slot " + slot + ".");
            prev = tick;
            double[] v = Flight.empty();
            v[TICK.ordinal()] = tick;
            for (var c : new Flight.Channel[]{RPM, MAP, LAMBDA, DELTA, DIFF, FBKC}) {
                float x = b.getFloat();
                if (!Float.isFinite(x) || Math.abs(x) > 1_000_000 || (c == RPM && (x < 0 || x > 12000)))
                    throw new IOException("Invalid " + c.label + " in BBOX slot " + slot + ".");
                if (c != LAMBDA || x > 0) v[c.ordinal()] = x;
            }
            v[FAULTS.ordinal()] = Short.toUnsignedInt(b.getShort());
            v[MODE.ordinal()] = Byte.toUnsignedInt(b.get());
            v[SLIP.ordinal()] = Byte.toUnsignedInt(b.get()) / 2.0;
            frames.add(new Flight.Frame(distance(first, tick) * 10L, v));
        }
        if (frames.isEmpty()) throw new IOException("BBOX contains no samples.");
        long offset = (int) (trigger - first);
        if (reason != 0 && frozen == 1 && offset > distance(first, prev))
            throw new IOException("Frozen BBOX trigger is newer than the last frame.");
        String notes = "AtlasMod v2.1 • " + (frozen == 1 ? "frozen" : "open") + " • " + REASONS[reason]
                + (reason == 0 ? "" : " at tick " + trigger) + ". Assumes 100 Hz ticks. Origin and timebase are absent from the binary."
                + " Pre-trigger frames may predate rearming. A zero lambda field is unavailable.";
        return new Snapshot(new Flight.Capture(name, FlightIO.digest(data), Flight.Source.BBOX, notes, frames),
                frozen == 1, reason, trigger, offset * 10L);
    }
}
