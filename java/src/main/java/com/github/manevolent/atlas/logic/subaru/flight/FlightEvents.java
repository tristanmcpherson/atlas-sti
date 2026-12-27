package com.github.manevolent.atlas.logic.subaru.flight;

import java.util.*;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.*;
import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;

/** Bookmarks for inspection, not protection thresholds or diagnoses. */
public final class FlightEvents {
    private FlightEvents() {}

    public record Event(long ms, String title, String detail) {}
    public static final List<Channel> COUNT = List.of(R1, R2, R3, R4);
    public static final List<Channel> CORRECTION = List.of(TRIM1, TRIM2, TRIM3, TRIM4);
    public static final List<Channel> KNOCK = List.of(K1, K2, K3, K4);
    private static String fmt(String format, Object... args) { return String.format(Locale.ROOT, format, args); }
    private static boolean loaded(Frame f) {
        return f.get(RPM) >= 2000 && f.get(MAP) >= 140 && f.get(TPS) >= 60;
    }
    private static boolean running(Frame f) { return f.get(RPM) >= 500 && f.get(RPM) <= 12000; }

    public static List<Event> find(FlightIO.Session session) {
        var c = session.capture();
        var events = new ArrayList<Event>();
        if (session.triggerMs() != null)
            events.add(new Event(session.triggerMs(), session.triggerLabel(), c.source() == Source.BBOX
                    ? "Firmware trigger • nominal time" : "Capture trigger • host time"));
        Frame high = null, minDiff = null, maxDuty = null, peakRev = null, worstTrim = null, low = null;
        Frame lambda = null;
        double delta = 0, trim = 0;
        Channel trimSource = null;
        List<Channel> trims = List.of(TRIM1, TRIM2, TRIM3, TRIM4, FBKC);
        int gapCount = 0;
        long continuousFrom = c.at(0).ms();
        for (int i = 0; i < c.size(); i++) {
            Frame f = c.at(i);
            if (i > 0) {
                Frame p = c.at(i - 1);
                long gap = f.ms() - p.ms();
                if (gap > 250 || !p.has(RPM)) continuousFrom = f.ms();
                if (gap > 250 && gapCount++ < 3)
                    events.add(new Event(f.ms(), "Recording gap", fmt("%.3f s since prior frame", gap / 1000.0)));
                if (gap <= 250 && events.size() < 100) {
                    for (int k = 0; k < 4; k++) {
                        Channel ch = COUNT.get(k);
                        double a = p.get(ch), b = f.get(ch);
                        if (a != b && p.has(ch) && f.has(ch))
                            events.add(new Event(f.ms(), "Cyl " + (k + 1) + (b < a ? " counter reset" : " count increased"),
                                    fmt("%.0f → %.0f counts", a, b)));
                    }
                }
            }
            if (!running(f)) continue;
            if (f.has(MAP) && (high == null || f.get(MAP) > high.get(MAP))) high = f;
            if (peakRev == null || f.get(RPM) > peakRev.get(RPM)) peakRev = f;
            if (f.get(RPM) < 900 && f.get(TPS) < 10 && (low == null || f.get(RPM) < low.get(RPM))) {
                Frame prev = c.at(c.nearest(f.ms() - 900));
                if (prev.ms() >= continuousFrom && f.ms() - prev.ms() >= 700 && f.ms() - prev.ms() <= 1100 && prev.get(RPM) > f.get(RPM) + 500)
                    low = f;
            }
            for (Channel ch : trims) if (f.get(ch) < trim) {
                trim = f.get(ch);
                trimSource = ch;
                worstTrim = f;
            }
            if (!loaded(f)) continue;
            if (f.has(DIFF) && (minDiff == null || f.get(DIFF) < minDiff.get(DIFF))) minDiff = f;
            if (f.has(DUTY) && (maxDuty == null || f.get(DUTY) > maxDuty.get(DUTY))) maxDuty = f;
            double d = f.get(LAMBDA) - f.get(TARGET);
            if (Math.abs(d) > Math.abs(delta)) { delta = d; lambda = f; }
        }
        if (high != null) events.add(new Event(high.ms(), "Peak MAP", fmt("%.1f kPa abs  ·  %,.0f rpm", high.get(MAP), high.get(RPM))));
        if (peakRev != null) events.add(new Event(peakRev.ms(), "Peak RPM", fmt("%,.0f rpm", peakRev.get(RPM))));
        if (minDiff != null) events.add(new Event(minDiff.ms(), "Lowest loaded ΔP", fmt("%.1f kPa  ·  %,.0f rpm", minDiff.get(DIFF), minDiff.get(RPM))));
        if (maxDuty != null) events.add(new Event(maxDuty.ms(), "Peak loaded duty", fmt("%.1f%% injector duty", maxDuty.get(DUTY))));
        if (lambda != null) events.add(new Event(lambda.ms(), "Largest loaded λ gap", fmt("%+.3f from target", delta)));
        if (worstTrim != null) events.add(new Event(worstTrim.ms(), trimSource.label, fmt("%+.1f°  ·  %,.0f rpm", trim, worstTrim.get(RPM))));
        if (low != null) events.add(new Event(low.ms(), "RPM dip", fmt("%,.0f rpm after a drop", low.get(RPM))));
        if (events.isEmpty()) events.add(new Event(c.at(0).ms(), "Recording start", c.size() + " frames"));
        events.sort(Comparator.comparingLong(Event::ms));
        return List.copyOf(events);
    }

    public static Event focus(FlightIO.Session s, List<Event> events) {
        if (s.triggerMs() != null)
            return events.stream().filter(e -> e.ms() == s.triggerMs()).findFirst().orElseThrow();
        return events.stream().filter(e -> e.title().equals("Peak MAP")).findFirst().orElse(events.getFirst());
    }
}
