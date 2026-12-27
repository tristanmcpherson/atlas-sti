package com.github.manevolent.atlas.protocol.obdx;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Synthetic, engine-off ELM/SSM2 transcript scoped strictly to a single simulated calibration ID.
 * Extended RAM addresses are populated ONLY for {@code calibrationId} (unknown or cross-revision
 * extended addresses return ISO-TP NRC {@code 0x31}). This implementation owns no serial device.
 */
public final class StiDemo implements VxDiagnostics.Link {
    private static final Map<Integer, Integer> STANDARD_DEMO_BYTES = buildStandardBytes();

    private final String calibrationId;
    private final Map<Integer, Integer> demoBytes;
    private boolean rejectExtendedRam;

    public StiDemo() {
        this("AE5R200V");
    }

    public StiDemo(String calibrationId) {
        this.calibrationId = calibrationId;
        this.demoBytes = buildBytesForCalibration(calibrationId);
    }

    public void setRejectExtendedRam(boolean rejectExtendedRam) {
        this.rejectExtendedRam = rejectExtendedRam;
    }

    private static Map<Integer, Integer> buildStandardBytes() {
        Map<Integer, Integer> m = new HashMap<>();
        m.put(0x00000E, 0x00); m.put(0x00000F, 0x00); // RPM = 0
        m.put(0x000024, 0x80);                        // Boost = 0.00 psi
        m.put(0x00000D, 0x64);                        // MAP = 14.51 psia
        m.put(0x000013, 0x00); m.put(0x000014, 0x00); // MAF = 0.00 g/s
        m.put(0x000011, 0x80);                        // Timing = 0.0 deg
        m.put(0x000022, 0x80);                        // Knock corr adv = 0.0 deg
        m.put(0x000046, 0x80);                        // AFR = 14.70
        m.put(0x000009, 0x80);                        // STFT = 0.0%
        m.put(0x00000A, 0x80);                        // LTFT = 0.0%
        m.put(0x000030, 0x00);                        // WGDC = 0.0%
        m.put(0x000020, 0x00);                        // IPW = 0.0 ms
        m.put(0x000015, 0x24);                        // Throttle = 14.1%
        m.put(0x000029, 0x00);                        // Pedal = 0.0%
        m.put(0x00003C, 0x32); m.put(0x00003D, 0x32); // Intake AVCS R/L = 0 deg
        m.put(0x000118, 0x32); m.put(0x000119, 0x32); // Exhaust AVCS R/L = 0 deg
        m.put(0x000008, 0x3D);                        // Coolant = 21 C
        m.put(0x000012, 0x3C);                        // IAT = 20 C
        m.put(0x00001C, 0x9B);                        // Battery = 12.40 V
        m.put(0x00004A, 0x00);                        // Gear = 1
        m.put(0x000010, 0x00);                        // Speed = 0 km/h
        return Map.copyOf(m);
    }

    private static Map<Integer, Integer> buildBytesForCalibration(String cid) {
        Map<Integer, Integer> m = new HashMap<>(STANDARD_DEMO_BYTES);
        if (StiInputCheck.supports(cid)) {
            m.put(0x34, 173); // Left 3.46 V, right 2.82 V. Synthetic and deliberately distinct.
            m.put(0x33, 141);
            m.put(0x23, 99);  // Atmospheric and secondary-air values for the engine-off demo.
            m.put(0x108, 98);
        }
        if (StiCylinderWatch.supports(cid)) {
            // Distinct synthetic stored counts, not new events during the engine-off demo.
            m.put(0xCE, 1);
            m.put(0xCF, 0);
            m.put(0xD8, 2);
            m.put(0xD9, 5);
        }
        for (Ssm2Channel ch : Ssm2Channel.extendedForCalibration(cid)) {
            switch (ch.id()) {
                case "E96" -> m.put(ch.address(), 0x10); // IAM = 1.000
                case "E94", "E95" -> m.put(ch.address(), 0x80); // FBKC/FLKC = 0.0 deg
                case "E86" -> m.put(ch.address(), 0x00); // Load = 0.0 g/rev
                case "E90" -> {
                    m.put(ch.address(), 0x02);
                    m.put(ch.address() + 1, 0xF8); // Target Boost = 760 mmHg -> 0.0 psi rel
                }
                default -> {}
            }
        }
        return Map.copyOf(m);
    }

    @Override
    public String exchange(String command) throws IOException {
        switch (command) {
            case "ATZ", "ATE0", "ATH1", "ATM0", "ATTP6", "ATSH7E0", "ATAL":
                return "OK";
            case "ATI":
                return "OBDX Pro VX simulation";
            case "0904":
                return formatCalIdResponse(calibrationId);
            case "010C": return "7E8 04 41 0C 00 00";
            case "0105": return "7E8 03 41 05 3D";
            case "010F": return "7E8 03 41 0F 3C";
            case "010B": return "7E8 03 41 0B 64";
            case "0110": return "7E8 04 41 10 00 00";
            case "0111": return "7E8 03 41 11 24";
            case "010D": return "7E8 03 41 0D 00";
            default:
                if (command.startsWith("A800") && command.length() >= 10 && (command.length() - 4) % 6 == 0) {
                    return handleSsm2Read(command);
                }
                throw new IOException("No simulated reply for this request.");
        }
    }

    private String handleSsm2Read(String command) {
        int count = (command.length() - 4) / 6;
        byte[] payload = new byte[1 + count];
        payload[0] = (byte) 0xE8;
        for (int i = 0; i < count; i++) {
            int addr = Integer.parseInt(command, 4 + i * 6, 10 + i * 6, 16);
            boolean isRam = (addr & 0xFF0000) == 0xFF0000;
            if ((rejectExtendedRam && isRam) || !demoBytes.containsKey(addr)) {
                return "7E8 03 7F A8 31";
            }
            payload[1 + i] = (byte) (demoBytes.get(addr) & 0xFF);
        }
        return formatIsoTpFrames(payload);
    }

    private static String formatCalIdResponse(String cid) {
        byte[] payload = new byte[19];
        payload[0] = 0x49;
        payload[1] = 0x04;
        payload[2] = 0x01;
        byte[] ascii = cid.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(ascii, 0, payload, 3, Math.min(ascii.length, 16));
        return formatIsoTpFrames(payload);
    }

    public static String formatIsoTpFrames(byte[] payload) {
        if (payload.length <= 7) {
            StringBuilder sb = new StringBuilder();
            sb.append("7E8 ").append(String.format(Locale.ROOT, "%02X", payload.length));
            for (byte b : payload) sb.append(' ').append(String.format(Locale.ROOT, "%02X", b & 0xFF));
            return sb.toString();
        }
        List<String> frames = new ArrayList<>();
        StringBuilder ff = new StringBuilder();
        ff.append(String.format(Locale.ROOT, "7E8 %02X %02X", 0x10 | ((payload.length >> 8) & 0x0F), payload.length & 0xFF));
        for (int i = 0; i < 6; i++) {
            ff.append(' ').append(String.format(Locale.ROOT, "%02X", payload[i] & 0xFF));
        }
        frames.add(ff.toString());
        int pos = 6;
        int seq = 1;
        while (pos < payload.length) {
            StringBuilder cf = new StringBuilder();
            cf.append(String.format(Locale.ROOT, "7E8 %02X", 0x20 | (seq & 0x0F)));
            for (int j = 0; j < 7; j++) {
                int v = pos < payload.length ? (payload[pos++] & 0xFF) : 0x00;
                cf.append(' ').append(String.format(Locale.ROOT, "%02X", v));
            }
            frames.add(cf.toString());
            seq = (seq + 1) & 0x0F;
        }
        return String.join("\r", frames);
    }
}
