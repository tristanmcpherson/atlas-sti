package com.github.manevolent.atlas.protocol.obdx;

import java.io.IOException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * Separate, read-only TGV and engine-off pressure checks. Neither probes extended RAM nor
 * reads the rear O2 input. The ECU can filter values or supply substitutes for a missing sensor.
 */
public final class StiInputCheck {
    private StiInputCheck() {}

    private static final Set<String> IDS = Set.of("AE5R100V", "AE5R101V", "AE5R200V", "AE5R300V");
    public static final List<Ssm2Channel> CHANNELS = List.of(
            new Ssm2Channel("P40", "tgv_l_d10_v", "D10  /  Left TGV", "V", 0x34, 1, false, x -> x / 50.0),
            new Ssm2Channel("P39", "tgv_r_d11_v", "D11  /  Right TGV", "V", 0x33, 1, false, x -> x / 50.0)
    );
    private static final String PAIR = "A800000034000033";
    // EN(STI)(diag)-406. RomRaider v290 defines all three diagnostic pressures as 1 kPa/count.
    public static final List<Ssm2Channel> PRESSURES = List.of(
            Ssm2Channel.STANDARD.stream().filter(ch -> ch.id().equals("P8")).findFirst().orElseThrow(),
            new Ssm2Channel("P7", "map_kpa_abs", "Manifold", "kPa absolute", 0x0D, 1, false, x -> x),
            new Ssm2Channel("P24", "baro_kpa_abs", "Atmospheric", "kPa absolute", 0x23, 1, false, x -> x),
            new Ssm2Channel("P244", "secondary_air_kpa_abs", "Secondary-air pipe", "kPa absolute", 0x108, 1, false, x -> x)
    );
    private static final String RPM = "A80000000E00000F";
    private static final String MAP_BARO = "A80000000D000023";
    private static final String AIR_PIPE = "A800000108";
    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    public static boolean supports(String id) {
        return id != null && IDS.contains(id);
    }

    // Keep additions out of the general channel list and disallow arbitrary batches.
    static boolean allowed(String id, String command) {
        return supports(id) && (PAIR.equals(command) || MAP_BARO.equals(command) || AIR_PIPE.equals(command));
    }

    static boolean allowed(String id, byte[] payload) {
        return payload != null && (payload.length == 8 || payload.length == 5)
                && allowed(id, HEX.formatHex(payload));
    }

    private static void bind(VxDiagnostics.Link link, String actualId) throws IOException {
        if (!supports(actualId))
            throw new IOException("Input check needs a recognized 2015 USDM STI calibration ID from the ECU.");
        if (link instanceof VxSerialLink serial) serial.bindInputCheck(actualId);
        if (link instanceof ObdxDviLink binary) binary.getTransport().bindCalibrationId(actualId);
    }

    public static Ssm2Logger open(VxDiagnostics.Link link, String actualId) throws IOException {
        bind(link, actualId);
        return new Ssm2Logger(command -> {
            if (!PAIR.equals(command))
                throw new IOException("Both TGV monitors must be returned together. No separate samples taken.");
            return link.exchange(command);
        }, CHANNELS, 2);
    }

    /** Keep every request at most eight bytes, including the two bytes of engine speed. */
    public static Ssm2Logger openPressures(VxDiagnostics.Link link, String actualId) throws IOException {
        bind(link, actualId);
        return new Ssm2Logger(command -> {
            if (!RPM.equals(command) && !MAP_BARO.equals(command) && !AIR_PIPE.equals(command))
                throw new IOException("Adapter could not return the pressure check as requested.");
            String reply = link.exchange(command);
            if (reply == null || reply.strip().equals("?") || reply.contains("BUFFER FULL"))
                throw new IOException("Adapter did not accept the pressure check. No partial sample recorded.");
            return reply;
        }, PRESSURES, 2);
    }

    public static Ssm2Logger.Sample pressureSample(Ssm2Logger reader) throws IOException {
        if (!reader.getChannels().equals(PRESSURES)) throw new IOException("Wrong pressure monitor set.");
        Ssm2Logger.Sample sample = reader.sample();
        if (sample.get("rpm") != 0.0)
            throw new IOException("The pressure check requires a reported engine speed of zero. Sample discarded.");
        return sample;
    }

    /**
     * A display-only comparison with this car's saved S3 C109 two-point scales. Never infer
     * control readiness, clamp to a valid-looking reading or calculate differential pressure.
     */
    public record Comparison(double ethanolPercent, double railKpaAbsolute) {}

    public static Comparison compare(Ssm2Logger.Sample sample) {
        double left = sample.get(CHANNELS.get(0).csvHeader());
        double right = sample.get(CHANNELS.get(1).csvHeader());
        return new Comparison(inSpan(left) ? (left - 0.5) * 25.0 : Double.NaN,
                inSpan(right) ? 101.3 + (right - 0.5) * (791.0 - 101.3) / 4.0 : Double.NaN);
    }

    private static boolean inSpan(double voltage) {
        return voltage >= 0.5 && voltage <= 4.5;
    }
}
