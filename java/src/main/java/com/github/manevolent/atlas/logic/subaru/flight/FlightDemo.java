package com.github.manevolent.atlas.logic.subaru.flight;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

import static com.github.manevolent.atlas.logic.subaru.flight.Flight.*;
import static com.github.manevolent.atlas.logic.subaru.flight.Flight.Channel.*;

/** Self-contained fallback when no local log was supplied. */
public final class FlightDemo {
    private FlightDemo() {}
    public static FlightIO.Session example() {
        var frames = new ArrayList<Frame>();
        for (int i = 0; i <= 900; i++) {
            double t = i / 100.;
            double load = 1/(1+Math.exp(-(t-2)*3)) * 1/(1+Math.exp((t-7)*10));
            double[] v = empty();
            v[RPM.ordinal()] = Math.rint(2350 + 555*t - Math.max(0,t-7)*1150 + 20*Math.sin(t*3));
            v[MAP.ordinal()] = 58 + load*(199 + 17*Math.cos(t*2.4));
            v[TPS.ordinal()] = 5 + 91*load;
            v[BARO.ordinal()] = 100;
            v[ECT.ordinal()] = 90;
            v[IAT.ordinal()] = 25 + t;
            v[DIFF.ordinal()] = 403 + 5*Math.cos(t*8) - 9*load;
            v[TARGET.ordinal()] = 1 - .21*load;
            v[LAMBDA.ordinal()] = v[TARGET.ordinal()] + .012*Math.sin(7*t);
            v[BLEND.ordinal()] = 65;
            v[TIMING.ordinal()] = 31 - 15*load;
            frames.add(new Frame(i*10L,v));
        }
        return new FlightIO.Session(new Capture("Example sweep", FlightIO.digest("atlas-demo-1".getBytes(StandardCharsets.UTF_8)),
                Source.SYNTHETIC, "Generated inputs at 100 Hz, including modeled pressure and lambda. No vehicle data.", frames));
    }
}
