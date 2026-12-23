package com.github.manevolent.atlas.protocol.obdx;

import java.io.IOException;
import java.util.*;

/**
 * Read-only Subaru SSM2-over-CAN (ISO 15765 / 0x7E0 -> 0x7E8, service 0xA8) datalogger.
 *
 * <p>Requests batches of whitelisted 24-bit addresses using {@code A8 00 <addr1> ...} and
 * parses single-frame or multi-frame ISO-TP {@code E8 <b1> ...} responses. If an adapter
 * declines multi-frame TX, it automatically falls back to 1-address single-frame reads.
 */
public final class Ssm2Logger {
    public static final int DEFAULT_BATCH_BYTES = 15;

    public record Sample(List<Ssm2Channel> channels, Map<String, Double> values) {
        public double get(String csvHeader) {
            return values.getOrDefault(csvHeader, Double.NaN);
        }
    }

    private final VxDiagnostics.Link link;
    private final List<Ssm2Channel> channels;
    private final int batchBytes;
    private boolean allowMultiAddress = true;

    public Ssm2Logger(VxDiagnostics.Link link, String calibrationId) {
        this(link, Ssm2Channel.forCalibration(calibrationId), DEFAULT_BATCH_BYTES);
    }

    public Ssm2Logger(VxDiagnostics.Link link, List<Ssm2Channel> channels, int batchBytes) {
        this.link = Objects.requireNonNull(link, "link");
        this.channels = List.copyOf(channels);
        this.batchBytes = Math.max(1, Math.min(20, batchBytes));
    }

    public List<Ssm2Channel> getChannels() {
        return channels;
    }

    /** Enables long ISO-TP messages on adapters that support ATAL; safe to call after VxDiagnostics.initialize(). */
    public void configureLongMessages() {
        try {
            String reply = exchange("ATAL");
            if (!reply.equalsIgnoreCase("OK")) {
                allowMultiAddress = false;
            }
        } catch (IOException ignored) {
            allowMultiAddress = false;
        }
    }

    public Sample sample() throws IOException {
        int totalBytes = 0;
        for (Ssm2Channel ch : channels) totalBytes += ch.length();
        int[] addresses = new int[totalBytes];
        int idx = 0;
        for (Ssm2Channel ch : channels) {
            for (int i = 0; i < ch.length(); i++) {
                addresses[idx++] = ch.address() + i;
            }
        }

        byte[] rawValues = new byte[totalBytes];
        int pos = 0;
        while (pos < totalBytes) {
            int chunkLen = allowMultiAddress ? Math.min(batchBytes, totalBytes - pos) : 1;
            int[] chunk = Arrays.copyOfRange(addresses, pos, pos + chunkLen);
            byte[] reply = readAddressesWithFallback(chunk);
            System.arraycopy(reply, 0, rawValues, pos, reply.length);
            pos += reply.length;
        }

        Map<String, Double> values = new LinkedHashMap<>(channels.size());
        int offset = 0;
        for (Ssm2Channel ch : channels) {
            values.put(ch.csvHeader(), ch.decode(rawValues, offset));
            offset += ch.length();
        }
        return new Sample(channels, Collections.unmodifiableMap(values));
    }

    private byte[] readAddressesWithFallback(int[] addresses) throws IOException {
        if (addresses.length == 1) {
            return readAddresses(addresses);
        }
        try {
            return readAddresses(addresses);
        } catch (IOException multiError) {
            // Adapter may reject multi-frame TX on ELM327; fall back cleanly to single-address reads.
            byte[] out = new byte[addresses.length];
            for (int i = 0; i < addresses.length; i++) {
                byte[] single = readAddresses(new int[]{addresses[i]});
                out[i] = single[0];
            }
            allowMultiAddress = false;
            return out;
        }
    }

    public byte[] readAddresses(int[] addresses) throws IOException {
        if (addresses.length == 0 || addresses.length > 20) {
            throw new IOException("Invalid SSM2 address batch size: " + addresses.length);
        }
        StringBuilder cmd = new StringBuilder(4 + addresses.length * 6);
        cmd.append("A800");
        for (int addr : addresses) {
            cmd.append(String.format(Locale.ROOT, "%06X", addr & 0xFFFFFF));
        }
        String command = cmd.toString();
        String reply = exchange(command).toUpperCase(Locale.ROOT).replace("SEARCHING...", "").strip();
        if (reply.equals("NO DATA") || reply.equals("?") || reply.contains("ERROR") || reply.contains("STOPPED")) {
            throw new IOException("ECU did not answer SSM2 request (" + reply + ").");
        }
        byte[] payload = parseIsoTpResponse(reply, 1 + addresses.length);
        if ((payload[0] & 0xFF) != 0xE8) {
            throw new IOException(String.format("Unexpected SSM2 response service 0x%02X (expected 0xE8).", payload[0] & 0xFF));
        }
        return Arrays.copyOfRange(payload, 1, payload.length);
    }

    private String exchange(String command) throws IOException {
        String reply = link.exchange(command).strip();
        if (reply.regionMatches(true, 0, command, 0, command.length())) {
            reply = reply.substring(command.length()).strip();
        }
        if (reply.isEmpty()) throw new IOException("Empty response to " + command);
        return reply;
    }

    static byte[] parseIsoTpResponse(String reply, int expectedLength) throws IOException {
        byte[] message = new byte[expectedLength];
        int used = 0;
        int sequence = 1;
        for (String line : reply.split("\\R+")) {
            String hex = line.replaceAll("\\s", "");
            if (hex.isEmpty()) continue;
            if (!hex.matches("[0-9A-F]{3}([0-9A-F]{2}){2,8}")) {
                throw new IOException("Invalid CAN response frame: " + line);
            }
            if (!hex.startsWith("7E8")) continue;
            byte[] frame = HexFormat.of().parseHex(hex, 3, hex.length());
            if (used == 0 && frame.length >= 4 && frame[0] == 3 && (frame[1] & 0xFF) == 0x7F
                    && (frame[2] & 0xFF) == 0xA8) {
                int nrc = frame[3] & 0xFF;
                if (nrc == 0x78) continue; // Response pending
                throw new IOException(String.format("ECU rejected SSM2 read (NRC 0x%02X).", nrc));
            }
            int pciType = (frame[0] & 0xF0) >> 4;
            int header;
            if (used == 0 && expectedLength > 7) {
                if (pciType != 1 || frame.length < 2) {
                    throw new IOException("Expected ISO-TP first frame from 7E8.");
                }
                int declaredLen = ((frame[0] & 0x0F) << 8) | (frame[1] & 0xFF);
                if (declaredLen != expectedLength) {
                    throw new IOException("Unexpected SSM2 payload length " + declaredLen + " (expected " + expectedLength + ").");
                }
                header = 2;
            } else if (used == 0) {
                if (pciType != 0 || (frame[0] & 0x0F) != expectedLength) {
                    throw new IOException("Unexpected SSM2 single-frame length from 7E8.");
                }
                header = 1;
            } else {
                int expectedPci = 0x20 | (sequence & 0x0F);
                if (used >= expectedLength || (frame[0] & 0xFF) != expectedPci) {
                    throw new IOException("Unexpected ISO-TP consecutive frame sequence from 7E8.");
                }
                sequence = (sequence + 1) & 0x0F;
                header = 1;
            }
            int count = Math.min(8 - header, expectedLength - used);
            if (frame.length < header + count) {
                throw new IOException("Truncated CAN frame from 7E8.");
            }
            System.arraycopy(frame, header, message, used, count);
            used += count;
        }
        if (used != expectedLength) {
            throw new IOException("Incomplete SSM2 response from 7E8 (" + used + "/" + expectedLength + " bytes).");
        }
        return message;
    }
}
