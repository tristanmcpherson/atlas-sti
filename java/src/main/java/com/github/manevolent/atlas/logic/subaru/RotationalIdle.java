package com.github.manevolent.atlas.logic.subaru;

/**
 * Offline EJ257 event model. See experimental/rotational-idle for the matching portable C core.
 * A skip represents one proposed omission of injection. A pass leaves the factory decision alone.
 * No reference to a calibration, serial adapter, wall clock or actuator is required.
 */
public final class RotationalIdle {
    public enum Phase { LOCKED, QUALIFY, READY, WAIT, ACTIVE }

    public enum Permit {
        RUNNING("Engine running"), SYNC("Crank and cam synced"), FRESH("Fresh signals"),
        HEALTHY("No faults"), STATIONARY("Stationary"), NEUTRAL("Neutral confirmed"),
        IDLING("Idle recognized"), RELEASED("Pedal released"), FUEL("Factory fuel allowed"),
        BRAKE("Brake applied");

        public final String label;
        Permit(String label) { this.label = label; }
        public int bit() { return 1 << ordinal(); }
    }

    public static final int ALL = (1 << Permit.values().length) - 1;
    public static final int MIN_COOLANT_C = 75;
    public static final int MAX_COOLANT_C = 110;
    public static final int QUALIFY_MS = 750;
    public static final int MAX_SESSION_MS = 10_000;

    /** Milliseconds and event sequence are unsigned 32-bit counters represented as Java ints. */
    public record Event(int ms, int serial, int cylinder, int request, int permits,
                        int rpm, int targetRpm, int coolantC) {}

    public record Decision(Phase phase, boolean skip, int nextCylinder, int remainingMs, String reason) {}

    private final int interval;
    private Phase phase = Phase.LOCKED;
    private Event last;
    private int started;
    private int countdown;
    private int next = 1;

    public RotationalIdle(int interval) {
        this.interval = interval;
    }

    public static boolean validInterval(int events) {
        return events == 5 || events == 9 || events == 13;
    }

    public static int following(int cylinder) {
        return switch (cylinder) {
            case 1 -> 3;
            case 3 -> 2;
            case 2 -> 4;
            case 4 -> 1;
            default -> 0;
        };
    }

    private String invalid(Event e, Event prior) {
        if (!validInterval(interval)) return "Unknown cadence";
        if (e.request != 0 && e.request != 1) return "Invalid switch";
        if (e.permits != ALL) {
            for (Permit p : Permit.values()) {
                if ((e.permits & p.bit()) == 0) return "Required indicator off • " + p.label;
            }
            return "Unknown signal flags";
        }
        if (following(e.cylinder) == 0) return "Unknown cylinder";
        if (e.targetRpm < 650 || e.targetRpm > 1200) return "Target outside the test range";
        if (e.coolantC < MIN_COOLANT_C || e.coolantC > MAX_COOLANT_C) return "Coolant outside the test range";
        if (e.rpm < e.targetRpm - 100 || e.rpm > e.targetRpm + 300) return "RPM outside the idle window";
        if (prior != null) {
            if (e.serial - prior.serial != 1 || following(prior.cylinder) != e.cylinder)
                return "Lost firing sequence";
            long dt = Integer.toUnsignedLong(e.ms - prior.ms);
            if (dt < 10 || dt > 80) return "Invalid event spacing";
        }
        return null;
    }

    private Decision lock(String reason) {
        phase = Phase.LOCKED;
        countdown = 0;
        // Keep the rotation cursor across disarms so repeated short sessions do not favor #1.
        return new Decision(phase, false, next, 0, reason);
    }

    /** Evaluate one sequential firing opportunity. A switch that was held high at reset cannot arm. */
    public Decision step(Event event) {
        Event prior = last;
        last = event;
        String error = invalid(event, prior);
        if (error != null) return lock(error);

        if (event.request == 0) {
            if (phase != Phase.QUALIFY && phase != Phase.READY) {
                started = event.ms;
                phase = Phase.QUALIFY;
                countdown = 0;
            }
            long elapsed = Integer.toUnsignedLong(event.ms - started);
            if (elapsed >= QUALIFY_MS) phase = Phase.READY;
            return phase == Phase.READY
                    ? new Decision(phase, false, next, 0, "Switch on to start the simulation")
                    : new Decision(phase, false, next, QUALIFY_MS - (int) elapsed, "Checking idle conditions");
        }
        if (phase == Phase.LOCKED || phase == Phase.QUALIFY)
            return lock("Switch off to reset");
        if (phase == Phase.READY) {
            phase = Phase.WAIT;
            started = event.ms;
            countdown = interval - 1;
        }
        long elapsed = Integer.toUnsignedLong(event.ms - started);
        if (elapsed >= MAX_SESSION_MS) return lock("Time limit reached • switch off to reset");
        int remaining = MAX_SESSION_MS - (int) elapsed;
        if (phase == Phase.ACTIVE && event.rpm <= event.targetRpm - 25) {
            phase = Phase.WAIT;
            countdown = interval - 1;
        }
        if (phase == Phase.WAIT && event.rpm >= event.targetRpm + 25) phase = Phase.ACTIVE;
        if (phase == Phase.WAIT) {
            return new Decision(phase, false, next, remaining, "Waiting for " + (event.targetRpm + 25) + " rpm");
        }
        boolean skip = false;
        if (countdown > 0) {
            countdown--;
        } else if (event.cylinder == next) {
            skip = true;
            next = following(next);
            countdown = interval - 1;
        }
        return new Decision(phase, skip, next, remaining, "Rotating fuel skips");
    }
}
