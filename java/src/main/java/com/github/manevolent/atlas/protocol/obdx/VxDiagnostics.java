package com.github.manevolent.atlas.protocol.obdx;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

/** One serial session. Only standard OBD services 01 and 09 are exposed. */
public final class VxDiagnostics {
    @FunctionalInterface
    public interface Link {
        /** Send a command and return everything before the next ELM prompt. */
        String exchange(String command) throws IOException;
    }

    public record Sample(double rpm, double coolantC, double intakeC, double mapKpa,
                         double mafGps, double throttlePct, double speedKph) {}

    private final Link link;
    private final Set<String> unavailable = new HashSet<>();
    private boolean ready;

    public VxDiagnostics(Link link) {
        this.link = link;
    }

    /** Query the USB interface only. No CAN configuration or ECU requests. */
    public String adapterIdentity() throws IOException {
        String identity = exchange("ATI");
        if (!isElmIdentity(identity)) throw new IOException("Unexpected ATI reply. Check port and baud rate.");
        return identity;
    }

    public String initialize() throws IOException {
        ready = false;
        unavailable.clear();
        // VX firmware may simply acknowledge the reset. Query the identity separately.
        String reset = exchange("ATZ");
        if (!reset.equals("OK") && !isElmIdentity(reset)) {
            throw new IOException("Unexpected ATZ reply: " + reset);
        }
        configure("ATE0");
        String identity = adapterIdentity();
        configure("ATH1"); // Keep the CAN ID and ISO-TP bytes for validation.
        // ELM SP saves a default. Disable protocol memory and try 11-bit, 500 kbit/s for this session.
        configure("ATM0");
        configure("ATTP6");
        configure("ATSH7E0");
        ready = true;
        return identity;
    }

    private static boolean isElmIdentity(String reply) {
        String id = reply.toUpperCase(Locale.ROOT).replace(" ", "");
        return id.contains("OBDX") || id.contains("ELM327");
    }

    private String exchange(String command) throws IOException {
        String reply = link.exchange(command).strip();
        if (reply.regionMatches(true, 0, command, 0, command.length())) {
            reply = reply.substring(command.length()).strip();
        }
        if (reply.isEmpty()) throw new IOException("Empty response to " + command);
        return reply;
    }

    private void configure(String command) throws IOException {
        String reply = exchange(command);
        if (!reply.equalsIgnoreCase("OK")) throw new IOException("Adapter rejected " + command + ": " + reply);
    }

    /** Empty only when the ECU declines this request or the adapter explicitly reports NO DATA. */
    public String calibrationId() throws IOException {
        byte[] message = request("0904", 19);
        if (message == null) return "";
        if (message[2] != 1) throw new IOException("Expected a single calibration ID.");
        int end = message.length;
        while (end > 3 && (message[end - 1] == 0 || message[end - 1] == ' ')) end--;
        if (end == 3) throw new IOException("Empty calibration ID.");
        for (int i = 3; i < end; i++) {
            if (message[i] < 32 || message[i] > 126) throw new IOException("Invalid calibration ID.");
        }
        return new String(message, 3, end - 3, StandardCharsets.US_ASCII).strip();
    }

    public Sample sample() throws IOException {
        double rpm = pid("010C", 2) / 4;
        return new Sample(rpm, pid("0105", 1) - 40, pid("010F", 1) - 40, pid("010B", 1),
                pid("0110", 2) / 100, pid("0111", 1) * 100 / 255, pid("010D", 1));
    }

    private double pid(String command, int width) throws IOException {
        if (unavailable.contains(command)) return Double.NaN;
        byte[] message = request(command, 2 + width);
        if (message == null) {
            if (command.equals("010C")) throw new IOException("No engine speed response (010C). Check ignition and CAN.");
            unavailable.add(command);
            return Double.NaN;
        }
        int first = message[2] & 0xFF;
        return width == 1 ? first : first * 256 + (message[3] & 0xFF);
    }

    // Header display is on. The ELM handles flow control, but the host sees the individual CAN frames.
    private byte[] request(String command, int length) throws IOException {
        if (!ready) throw new IOException("Initialize the adapter before reading the ECU.");
        String reply = exchange(command).toUpperCase(Locale.ROOT).replace("SEARCHING...", "").strip();
        if (reply.equals("NO DATA")) return null;
        byte[] message = new byte[length];
        int service = Integer.parseInt(command, 0, 2, 16);
        boolean rejected = false;
        int used = 0;
        int sequence = 1;
        for (String line : reply.split("\\R+")) {
            String hex = line.replaceAll("\\s", "");
            if (hex.isEmpty()) continue;
            if (!hex.matches("[0-9A-F]{3}([0-9A-F]{2}){2,8}")) {
                throw new IOException("Invalid response to " + command + ": " + line);
            }
            if (!hex.startsWith("7E8")) continue;
            byte[] frame = HexFormat.of().parseHex(hex, 3, hex.length());
            if (rejected) throw invalidFrame(command);
            if (used == 0 && frame.length >= 4 && frame[0] == 3 && frame[1] == 0x7F
                    && frame[2] == service && frame[3] != 0 && frame[3] != 0x78) {
                rejected = true;
                continue;
            }
            int header = 1;
            if (used == 0 && length > 7) {
                if (frame[0] != 0x10 || frame[1] != length) throw invalidFrame(command);
                header = 2;
            } else if (used == 0) {
                if (frame[0] != length) throw invalidFrame(command);
            } else if (used == length || frame[0] != (0x20 | sequence++)) {
                throw invalidFrame(command);
            }
            int count = Math.min(8 - header, length - used);
            if (frame.length < header + count) throw invalidFrame(command);
            System.arraycopy(frame, header, message, used, count);
            used += count;
        }
        if (rejected) return null;
        if (used != length || message[0] != 0x40 + service
                || message[1] != Integer.parseInt(command, 2, 4, 16)) {
            throw invalidFrame(command);
        }
        return message;
    }

    private static IOException invalidFrame(String command) {
        return new IOException("Missing or malformed engine ECU response (7E8) to " + command + ".");
    }
}
