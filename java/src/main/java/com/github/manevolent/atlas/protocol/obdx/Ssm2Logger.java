package com.github.manevolent.atlas.protocol.obdx;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.*;

/**
 * Read-only Subaru SSM2-over-CAN (ISO 15765 / 0x7E0 -> 0x7E8, service 0xA8) datalogger.
 *
 * <p>Batches whole channels (never splitting a 2-byte channel across separate CAN transactions)
 * using {@code A8 00 <addr1> ...} and parses single-frame or multi-frame ISO-TP {@code E8}
 * responses. If the adapter explicitly rejects multi-frame TX, it falls back cleanly to
 * single-channel requests ({@code 1..2} addresses = {@code 5..8} payload bytes per CAN frame)
 * so multi-byte channels like RPM, MAF, and Target Boost remain coherent.
 */
public final class Ssm2Logger {
    /** 16 bytes -> splits 30-byte 27-channel set into distinct 16-byte + 14-byte batches (never identical length). */
    public static final int DEFAULT_BATCH_BYTES = 16;

    /** Thrown when the adapter rejects a multi-address command length (triggering coherent single-channel fallback). */
    public static final class AdapterLengthRejectedException extends IOException {
        public AdapterLengthRejectedException(String message) {
            super(message);
        }
    }

    /** Thrown when the ECU explicitly declines an SSM2 read with ISO-TP NRC {@code 7F A8 <nrc>}. */
    public static final class EcuNegativeResponseException extends IOException {
        private final int nrc;

        public EcuNegativeResponseException(int nrc) {
            super(String.format("ECU rejected SSM2 read (NRC 0x%02X).", nrc));
            this.nrc = nrc;
        }

        public int nrc() {
            return nrc;
        }
    }

    public record Sample(List<Ssm2Channel> channels, Map<String, Double> values) {
        public double get(String csvHeader) {
            return values.getOrDefault(csvHeader, Double.NaN);
        }
    }

    private final VxDiagnostics.Link link;
    private List<Ssm2Channel> channels;
    private final int batchBytes;
    private boolean allowMultiChannel = true;
    private boolean singleFrameOnlyAdapter;
    private boolean extendedRamConfirmed;
    private boolean extendedRamDowngraded;
    private String extendedRamNote = "";

    public Ssm2Logger(VxDiagnostics.Link link, String calibrationId) {
        this(link, Ssm2Channel.forCalibration(calibrationId), DEFAULT_BATCH_BYTES);
    }

    public Ssm2Logger(VxDiagnostics.Link link, List<Ssm2Channel> channels, int batchBytes) {
        this.link = Objects.requireNonNull(link, "link");
        this.channels = List.copyOf(channels);
        this.batchBytes = Math.max(2, Math.min(20, batchBytes));
    }

    public List<Ssm2Channel> getChannels() {
        return channels;
    }

    public boolean isExtendedRamConfirmed() {
        return extendedRamConfirmed;
    }

    public boolean isExtendedRamDowngraded() {
        return extendedRamDowngraded;
    }

    public String getExtendedRamNote() {
        return extendedRamNote;
    }

    public boolean isSingleFrameOnlyAdapter() {
        return singleFrameOnlyAdapter;
    }

    /**
     * Enables long ISO-TP messages on adapters that support ATAL; safe to call after
     * {@link VxDiagnostics#initialize()}. Only disables batching on explicit non-OK adapter replies
     * (e.g. {@code ?}); propagates genuine serial timeouts/faults instead of swallowing them.
     */
    public void configureLongMessages() throws IOException {
        String reply = exchange("ATAL");
        if (!reply.equalsIgnoreCase("OK")) {
            allowMultiChannel = false;
        }
    }

    /**
     * Probes extended RAM channels once before live streaming / CSV header creation.
     * If the connected ECU rejects {@code 0xFFxxxx} RAM reads with an ISO-TP NRC, downgrades
     * cleanly to {@link Ssm2Channel#STANDARD} so standard 22-channel logging continues uninterrupted.
     */
    public boolean probeExtendedRam() throws IOException {
        List<Ssm2Channel> ext = channels.stream().filter(Ssm2Channel::extended).toList();
        if (ext.isEmpty()) {
            extendedRamConfirmed = false;
            return false;
        }
        try {
            readChannelGroupWithFallback(ext);
            extendedRamConfirmed = true;
            extendedRamDowngraded = false;
            extendedRamNote = "Extended RAM readable (" + ext.size() + " ch; verify values on live ECU)";
            return true;
        } catch (EcuNegativeResponseException nrc) {
            this.channels = channels.stream().filter(c -> !c.extended()).toList();
            extendedRamConfirmed = false;
            extendedRamDowngraded = true;
            extendedRamNote = String.format(
                    "ECU declined extended RAM (NRC 0x%02X); using %d standard SSM2 channels",
                    nrc.nrc(), this.channels.size());
            return false;
        }
    }

    public Sample sample() throws IOException {
        List<List<Ssm2Channel>> groups = buildChannelGroups(channels, allowMultiChannel ? batchBytes : 2);
        Map<String, Double> values = new LinkedHashMap<>(channels.size());
        for (List<Ssm2Channel> group : groups) {
            Map<Ssm2Channel, byte[]> rawByChannel = readChannelGroupWithFallback(group);
            for (Ssm2Channel ch : group) {
                byte[] raw = rawByChannel.get(ch);
                values.put(ch.csvHeader(), raw == null ? Double.NaN : ch.decode(raw, 0));
            }
        }
        return new Sample(channels, Collections.unmodifiableMap(values));
    }

    /** Groups channels without ever splitting a multi-byte channel across two separate CAN requests. */
    private static List<List<Ssm2Channel>> buildChannelGroups(List<Ssm2Channel> list, int maxBytesPerGroup) {
        List<List<Ssm2Channel>> groups = new ArrayList<>();
        List<Ssm2Channel> current = new ArrayList<>();
        int currentBytes = 0;
        for (Ssm2Channel ch : list) {
            if (!current.isEmpty() && currentBytes + ch.length() > maxBytesPerGroup) {
                groups.add(current);
                current = new ArrayList<>();
                currentBytes = 0;
            }
            current.add(ch);
            currentBytes += ch.length();
        }
        if (!current.isEmpty()) {
            groups.add(current);
        }
        return groups;
    }

    private Map<Ssm2Channel, byte[]> readChannelGroupWithFallback(List<Ssm2Channel> group) throws IOException {
        if (group.size() == 1 || !allowMultiChannel) {
            return readCoherentSingleChannels(group);
        }
        try {
            byte[] flat = readAddresses(flattenAddresses(group));
            Map<Ssm2Channel, byte[]> byChannel = new LinkedHashMap<>(group.size());
            int pos = 0;
            for (Ssm2Channel ch : group) {
                byChannel.put(ch, Arrays.copyOfRange(flat, pos, pos + ch.length()));
                pos += ch.length();
            }
            return byChannel;
        } catch (AdapterLengthRejectedException lengthRejected) {
            // Adapter rejected multi-frame TX. Fall back to coherent whole-channel reads
            // (never splitting a 2-byte channel into two separate CAN requests).
            allowMultiChannel = false;
            try {
                return readCoherentSingleChannels(group);
            } catch (IOException fallbackError) {
                fallbackError.addSuppressed(lengthRejected);
                throw fallbackError;
            }
        }
    }

    private Map<Ssm2Channel, byte[]> readCoherentSingleChannels(List<Ssm2Channel> group) throws IOException {
        Map<Ssm2Channel, byte[]> out = new LinkedHashMap<>(group.size());
        for (Ssm2Channel ch : group) {
            if (singleFrameOnlyAdapter && ch.length() > 1) {
                // Classic 7-byte ISO-TP single-frame-only adapter cannot send 8-byte 2-address A800 requests.
                // Mark multi-byte channel unavailable (NaN) rather than tearing high/low bytes across requests.
                out.put(ch, null);
                continue;
            }
            int[] addrs = new int[ch.length()];
            for (int i = 0; i < ch.length(); i++) {
                addrs[i] = ch.address() + i;
            }
            try {
                out.put(ch, readAddresses(addrs));
            } catch (AdapterLengthRejectedException e) {
                if (ch.length() > 1) {
                    singleFrameOnlyAdapter = true;
                    out.put(ch, null);
                } else {
                    throw e;
                }
            }
        }
        return out;
    }

    private static int[] flattenAddresses(List<Ssm2Channel> group) {
        int total = 0;
        for (Ssm2Channel ch : group) total += ch.length();
        int[] out = new int[total];
        int idx = 0;
        for (Ssm2Channel ch : group) {
            for (int i = 0; i < ch.length(); i++) {
                out[idx++] = ch.address() + i;
            }
        }
        return out;
    }

    public byte[] readAddresses(int[] addresses) throws IOException {
        if (addresses.length == 0 || addresses.length > 20) {
            throw new IOException("Invalid SSM2 address batch size: " + addresses.length);
        }
        StringBuilder cmd = new StringBuilder(4 + addresses.length * 6);
        cmd.append("A800");
        for (int addr : addresses) {
            if (addr < 0 || addr > 0xFFFFFF) {
                throw new IOException(String.format("SSM2 address out of 24-bit range: 0x%X", addr));
            }
            cmd.append(String.format(Locale.ROOT, "%06X", addr));
        }
        String command = cmd.toString();
        String reply = exchange(command).toUpperCase(Locale.ROOT).replace("SEARCHING...", "").strip();
        if (addresses.length > 1 && (reply.equals("?") || reply.contains("BUFFER FULL"))) {
            throw new AdapterLengthRejectedException(
                    "Adapter rejected multi-address SSM2 request (" + reply + ").");
        }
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
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Stopped");
        }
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
                throw new EcuNegativeResponseException(nrc);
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
