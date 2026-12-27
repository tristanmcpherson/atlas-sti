package com.github.manevolent.atlas.protocol.obdx;

import java.io.IOException;
import java.util.HexFormat;
import java.util.List;

/**
 * One read-only SSM2 request per sample. P63/P64/P69/P70 are unsigned roughness
 * counters, not torque estimates. The 2015 getters return saturating counts that
 * the ECU can reset. A decrease must not be treated as an unsigned rollover.
 */
public final class StiCylinderWatch {
    private StiCylinderWatch() {}

    // Keep a separate, fixed allowlist at the serial and DVI boundaries. Never admit
    // the individual counter addresses (or arbitrary batches) through STANDARD.
    private static final String REQUEST = "A800"
            + "00000E00000F00000D000023000015000012000008"
            + "000013000014000020000011000046"
            + "0000CE0000CF0000D80000D9";
    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    public static final List<Ssm2Channel> CHANNELS = List.of(
            standard("P8"), pressure("P7"), pressure("P24"), standard("P13"),
            standard("P11"), standard("P2"), standard("P12"), standard("P21"),
            standard("P10"), standard("P58"),
            counter("P63", 1, 0xCE), counter("P64", 2, 0xCF),
            counter("P69", 3, 0xD8), counter("P70", 4, 0xD9)
    );

    private static Ssm2Channel standard(String id) {
        return Ssm2Channel.STANDARD.stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }

    private static Ssm2Channel pressure(String id) {
        return StiInputCheck.PRESSURES.stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }

    private static Ssm2Channel counter(String id, int cylinder, int address) {
        return new Ssm2Channel(id, "roughness_cyl" + cylinder, "Cyl " + cylinder + " roughness",
                "count", address, 1, false, x -> x);
    }

    public static boolean supports(String id) {
        return "AE5R100V".equals(id) || "AE5R200V".equals(id);
    }

    static boolean allowed(String id, String command) {
        return supports(id) && REQUEST.equals(command);
    }

    static boolean allowed(String id, byte[] payload) {
        return payload != null && payload.length == REQUEST.length() / 2 && allowed(id, HEX.formatHex(payload));
    }

    /** actualId must come from this session's Mode 09 reply, never a project or a file name. */
    public static Ssm2Logger open(VxDiagnostics.Link link, String actualId) throws IOException {
        if (!supports(actualId)) {
            throw new IOException("Cylinder watch requires ECU calibration AE5R100V or AE5R200V.");
        }
        if (link instanceof VxSerialLink serial) {
            serial.bindInputCheck(actualId);
        } else {
            VxSerialLink.requireLongMessages(link);
            if (link instanceof ObdxDviLink binary) binary.getTransport().bindCalibrationId(actualId);
        }
        return new Ssm2Logger(command -> {
            // Refuse the logger's normal fallback to individual reads. Staggered
            // requests could put another cylinder's count on the wrong RPM row.
            if (!REQUEST.equals(command)) {
                throw new IOException("Cylinder watch requires one grouped SSM2 read. Sample discarded.");
            }
            return link.exchange(command);
        }, CHANNELS, Ssm2Logger.DEFAULT_BATCH_BYTES);
    }
}
