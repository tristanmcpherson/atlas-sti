package com.github.manevolent.atlas.protocol.obdx;

import com.fazecast.jSerialComm.SerialPort;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Native OBDX Pro VX binary DVI transport (ISO 15765 / HSCAN 500 kbps, 11-bit {@code 7E0 -> 7E8}).
 *
 * <p>Implements the framing, one's-complement checksum, initialization, DLC voltage readout, and
 * HSCAN ISO-TP configuration documented in the official OBDX Pro DVI Protocol Reference.
 *
 * <p>Strictly read-only: requests are defensively snapshotted and validated by
 * {@link #validateReadOnlyCanPayload(int, byte[], String)} before any bytes are written to the port.
 */
public final class ObdxDviTransport implements CanIsoTpTransport {
    private static final int CMD_RX_SHORT = 0x08;
    private static final int CMD_RX_LONG = 0x09;
    private static final int CMD_TX_SHORT = 0x10;
    private static final int CMD_TX_LONG = 0x11;
    private static final int CMD_TX_SHORT_ACK = 0x20;
    private static final int CMD_TX_LONG_ACK = 0x21;
    private static final int CMD_RESET_TO_ELM = 0x25;
    private static final int CMD_RESET_TO_ELM_ACK = 0x35;
    private static final int CMD_NET_CONFIG = 0x31;
    private static final int CMD_NET_CONFIG_ACK = 0x41;
    private static final int CMD_CAN_CONFIG = 0x34;
    private static final int CMD_CAN_CONFIG_ACK = 0x44;
    private static final int CMD_ADC = 0x3A;
    private static final int CMD_ADC_ACK = 0x4A;
    private static final int CMD_ERROR = 0x7F;

    private static final int MAX_PENDING_RESPONSES = 8;
    private static final long MAX_PENDING_TOTAL_MS = 15_000L;

    private static final Set<Integer> ALLOWED_OBD_MODE01_PIDS = Set.of(
            0x0C, 0x05, 0x0F, 0x0B, 0x10, 0x11, 0x0D
    );

    /** Thrown when the adapter confirmed CAN TX, but the ECU sent zero bytes before the timeout. */
    public static final class EcuNoResponseException extends IOException {
        public EcuNoResponseException(String message) {
            super(message);
        }
    }

    /** Internal typed timeout when zero bytes arrived for the next DVI frame (distinguished from truncated frames). */
    private static final class FrameStartTimeoutException extends IOException {
        FrameStartTimeoutException(String message) {
            super(message);
        }
    }

    /** Minimal byte stream abstraction so the DVI state machine is 100% unit-testable. */
    public interface ByteStream extends AutoCloseable {
        void write(byte[] data) throws IOException;

        /** Reads up to {@code len} bytes within {@code timeoutMs}; returns 0 on timeout, -1 on EOF/error. */
        int read(byte[] buf, int off, int len, int timeoutMs) throws IOException;

        /** Non-blocking read of bytes already buffered in the OS/driver receive queue (never blocks). */
        default int readAvailable(byte[] buf, int off, int len) throws IOException {
            return 0;
        }

        void flushInput();

        @Override
        void close();
    }

    /** {@link ByteStream} backed by a {@link SerialPort} with a reusable read buffer. */
    public static final class SerialByteStream implements ByteStream {
        private final SerialPort port;
        private byte[] scratch = new byte[512];
        private int lastTimeoutMs = 50;

        public SerialByteStream(SerialPort port, int baud) throws IOException {
            this.port = Objects.requireNonNull(port, "port");
            if (!port.setComPortParameters(baud, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
                    || !port.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED)
                    || !port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING
                            | SerialPort.TIMEOUT_WRITE_BLOCKING, lastTimeoutMs, 1000)
                    || !port.openPort()) {
                throw new IOException("Cannot open " + port.getSystemPortName()
                        + ". Check the port and close other OBD software.");
            }
            port.flushIOBuffers();
        }

        @Override
        public void write(byte[] data) throws IOException {
            int written = port.writeBytes(data, data.length);
            if (written != data.length) {
                throw new IOException("USB write failed (" + written + "/" + data.length + " bytes).");
            }
        }

        @Override
        public int read(byte[] buf, int off, int len, int timeoutMs) throws IOException {
            int clampedTimeout = Math.max(10, Math.min(200, timeoutMs));
            if (Math.abs(clampedTimeout - lastTimeoutMs) >= 20) {
                port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING
                        | SerialPort.TIMEOUT_WRITE_BLOCKING, clampedTimeout, 1000);
                lastTimeoutMs = clampedTimeout;
            }
            if (off == 0) {
                return port.readBytes(buf, len);
            }
            if (scratch.length < len) {
                scratch = new byte[len];
            }
            int n = port.readBytes(scratch, len);
            if (n > 0) {
                System.arraycopy(scratch, 0, buf, off, n);
            }
            return n;
        }

        @Override
        public int readAvailable(byte[] buf, int off, int len) throws IOException {
            int avail = port.bytesAvailable();
            if (avail <= 0) return avail < 0 ? -1 : 0;
            int toRead = Math.min(len, avail);
            if (off == 0) {
                return port.readBytes(buf, toRead);
            }
            if (scratch.length < toRead) {
                scratch = new byte[toRead];
            }
            int n = port.readBytes(scratch, toRead);
            if (n > 0) {
                System.arraycopy(scratch, 0, buf, off, n);
            }
            return n;
        }

        @Override
        public void flushInput() {
            port.flushIOBuffers();
        }

        @Override
        public void close() {
            port.closePort();
        }
    }

    public record DviFrame(int command, byte[] body) {}

    private final ByteStream stream;
    private final Object sessionLock = new Object();
    private final ArrayDeque<Byte> rxBuffer = new ArrayDeque<>();
    private final byte[] ioScratch = new byte[512];

    private boolean dviActive;
    private boolean dviSwitchAttempted;
    private boolean hscanConfigured;
    private boolean closed;
    private String boundCalibrationId;
    private String identity = "OBDX Pro VX (DVI)";

    public ObdxDviTransport(SerialPort port, int baud) throws IOException {
        this(new SerialByteStream(port, baud));
    }

    public ObdxDviTransport(ByteStream stream) {
        this.stream = Objects.requireNonNull(stream, "stream");
    }

    /** Optionally binds extended RAM allowlisting to the identified session calibration ID. */
    public void bindCalibrationId(String calibrationId) {
        synchronized (sessionLock) {
            this.boundCalibrationId = (calibrationId == null || calibrationId.isBlank()) ? null : calibrationId;
        }
    }

    /** One's-complement 8-bit checksum defined by the OBDX Pro DVI specification. */
    public static int checksum(byte[] data, int off, int len) {
        int sum = 0;
        for (int i = 0; i < len; i++) {
            sum += data[off + i] & 0xFF;
        }
        return (~sum) & 0xFF;
    }

    public static byte[] buildShortFrame(int cmd, byte... body) {
        if (body.length > 255) {
            throw new IllegalArgumentException("Short DVI frame body exceeds 255 bytes: " + body.length);
        }
        byte[] frame = new byte[3 + body.length];
        frame[0] = (byte) (cmd & 0xFF);
        frame[1] = (byte) (body.length & 0xFF);
        System.arraycopy(body, 0, frame, 2, body.length);
        frame[frame.length - 1] = (byte) checksum(frame, 0, frame.length - 1);
        return frame;
    }

    public static byte[] buildLongFrame(int cmd, byte... body) {
        if (body.length > 0xFFFF) {
            throw new IllegalArgumentException("Long DVI frame body exceeds 65535 bytes: " + body.length);
        }
        byte[] frame = new byte[4 + body.length];
        frame[0] = (byte) (cmd & 0xFF);
        frame[1] = (byte) ((body.length >> 8) & 0xFF);
        frame[2] = (byte) (body.length & 0xFF);
        System.arraycopy(body, 0, frame, 3, body.length);
        frame[frame.length - 1] = (byte) checksum(frame, 0, frame.length - 1);
        return frame;
    }

    public static void validateReadOnlyCanPayload(int txId, byte[] payload) throws IOException {
        validateReadOnlyCanPayload(txId, payload, null);
    }

    /**
     * Strict read-only CAN payload boundary enforced on an immutable snapshot before transmitting.
     * Permits only OBD-II {@code 09 04}, standard Mode {@code 01} PIDs, whitelisted SSM2
     * {@code A8 00} addresses (scoped to {@code calibrationId} when bound), and read-only SH7058
     * {@code A0 00} flash block reads ({@code 0x000000..0x0FFFFF}).
     */
    public static void validateReadOnlyCanPayload(int txId, byte[] payload, String calibrationId) throws IOException {
        if (txId != ECU_TX_ID) {
            throw new IOException(String.format("Blocked CAN TX ID 0x%X (only 0x7E0 is allowed).", txId));
        }
        if (payload == null || payload.length < 2) {
            throw new IOException("Blocked empty or truncated CAN payload.");
        }
        int service = payload[0] & 0xFF;
        if (service == 0x09) {
            if (payload.length == 2 && (payload[1] & 0xFF) == 0x04) return;
            throw new IOException("Blocked unsupported Mode 09 request.");
        }
        if (service == 0x01) {
            if (payload.length == 2 && ALLOWED_OBD_MODE01_PIDS.contains(payload[1] & 0xFF)) return;
            throw new IOException("Blocked unsupported Mode 01 PID.");
        }
        if (service == 0xA8) {
            if (StiInputCheck.allowed(calibrationId, payload) || StiCylinderWatch.allowed(calibrationId, payload)) return;
            if ((payload[1] & 0xFF) != 0x00) {
                throw new IOException("Blocked non-zero SSM2 pad byte.");
            }
            int addrBytes = payload.length - 2;
            if (addrBytes < 3 || addrBytes > 60 || (addrBytes % 3) != 0) {
                throw new IOException("Blocked invalid SSM2 A8 address list length.");
            }
            for (int i = 2; i < payload.length; i += 3) {
                int addr = ((payload[i] & 0xFF) << 16)
                        | ((payload[i + 1] & 0xFF) << 8)
                        | (payload[i + 2] & 0xFF);
                if (!Ssm2Channel.isAllowedAddress(addr, calibrationId)) {
                    throw new IOException(String.format("Blocked unwhitelisted SSM2 address 0x%06X.", addr));
                }
            }
            return;
        }
        if (service == 0xA0) {
            if (payload.length != 6 || (payload[1] & 0xFF) != 0x00) {
                throw new IOException("Blocked malformed SSM2 A0 block read request.");
            }
            int addr = ((payload[2] & 0xFF) << 16)
                    | ((payload[3] & 0xFF) << 8)
                    | (payload[4] & 0xFF);
            int count = (payload[5] & 0xFF) + 1; // 1..256 bytes
            if (addr < 0 || addr > 0x100000 - count) {
                throw new IOException(String.format(
                        "Blocked A0 read outside 1 MiB SH7058 ROM range: 0x%06X+%d.", addr, count));
            }
            return;
        }
        throw new IOException(String.format(
                "Blocked non-read-only CAN service 0x%02X. Nothing sent.", service));
    }

    /**
     * Connects to the OBDX Pro adapter and switches into native binary DVI mode without
     * configuring or touching the vehicle CAN bus.
     */
    public String connectDviOnly() throws IOException {
        synchronized (sessionLock) {
            ensureOpen();
            if (dviActive) return identity;
            checkInterrupted();

            // Step 1: Best-effort reset from DVI back to ELM if a prior session left DVI active.
            flushAllInput();
            stream.write(buildShortFrame(CMD_RESET_TO_ELM));
            boolean resetConfirmed = false;
            try {
                DviFrame resetReply = readDviFrame(300);
                resetConfirmed = (resetReply.command() == CMD_RESET_TO_ELM
                        || resetReply.command() == CMD_RESET_TO_ELM_ACK);
            } catch (IOException ignored) {
                // Expected when the adapter is already in ELM ASCII mode.
            }
            if (!resetConfirmed) {
                // Clear any raw 25 00 DA bytes sitting in the ELM ASCII command buffer before ATZ.
                stream.write(new byte[]{'\r'});
                try {
                    exchangeAscii("", 200);
                } catch (IOException ignored) {
                    // Best-effort prompt drain.
                }
            }
            flushAllInput();

            // Step 2: ELM reset ("ATZ \r") + adapter identity ("ATI\r").
            String atz = exchangeAscii("ATZ \r", 5000);
            String atzUp = atz.toUpperCase(Locale.ROOT).replace(" ", "");
            if (!atzUp.contains("OK") && !atzUp.contains("OBDX") && !atzUp.contains("ELM327")) {
                throw new IOException("Unexpected ATZ reply before DVI switch: " + atz);
            }
            String ati = exchangeAscii("ATI\r", 2000).replaceFirst("(?i)^ATI\\s*", "").strip();
            if (!ati.isEmpty()) {
                identity = ati + " [DVI]";
            }

            // Step 3: Enter native binary DVI mode ("DXDP1 \r").
            // Mark switch attempted BEFORE sending so close() attempts 25 00 DA recovery on partial timeout.
            dviSwitchAttempted = true;
            String dxdp = exchangeAscii("DXDP1 \r", 3000);
            if (!dxdp.toUpperCase(Locale.ROOT).contains("OK")) {
                throw new IOException("Adapter rejected DXDP1 binary DVI mode: " + dxdp);
            }
            flushAllInput();
            dviActive = true;
            return identity;
        }
    }

    /**
     * Switches to DVI mode (if needed) and configures HSCAN 500 kbps ISO-TP ({@code 7E0 -> 7E8}),
     * validating every echoed configuration response body byte-for-byte.
     */
    public String initializeHscanIsoTp() throws IOException {
        synchronized (sessionLock) {
            connectDviOnly();
            if (hscanConfigured) return identity;

            // 1. Select HSCAN protocol (0x02)
            sendAndExpectExactAck(CMD_NET_CONFIG, CMD_NET_CONFIG_ACK, new byte[]{0x01, 0x02});
            // 2. Reset CAN defaults (subcommand 0x42)
            sendAndExpectExactAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x42});
            // 3. Set 500 kbps CAN baud rate (subcommand 0x15, index 0x06)
            sendAndExpectExactAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x15, 0x06});
            // 4. Clear all CAN filters (subcommand 0x24)
            sendAndExpectExactAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x24});
            // 5. Filter 0: 11-bit (00), FLOW (01), Enabled (01), ID=0x7E8, Mask=0x7FF, FlowID=0x7E0
            sendAndExpectExactAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{
                    0x00, 0x00, 0x00, 0x01, 0x01,
                    0x00, 0x00, 0x07, (byte) 0xE8,
                    0x00, 0x00, 0x07, (byte) 0xFF,
                    0x00, 0x00, 0x07, (byte) 0xE0
            });
            // 6. Flow control frame: 30 00 00 00 00 00 00 00 (subcommand 0x09)
            sendAndExpectExactAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{
                    0x09, 0x30, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
            });
            // 7. Enable CAN frame padding (subcommand 0x0E = 0x01)
            sendAndExpectExactAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x0E, 0x01});
            // 8. Enable Auto Format RX (ISO-TP reassembly, subcommand 0x0B = 0x01)
            sendAndExpectExactAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x0B, 0x01});
            // 9. Enable Auto Format TX (ISO-TP segmentation, subcommand 0x0F = 0x01)
            sendAndExpectExactAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x0F, 0x01});
            // 10. Enable ISO-TP Response Pending (7F xx 78, subcommand 0x08 = 0x01)
            sendAndExpectExactAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x08, 0x01});
            // 11. Turn Vehicle Network Mode ON (0x01)
            sendAndExpectExactAck(CMD_NET_CONFIG, CMD_NET_CONFIG_ACK, new byte[]{0x02, 0x01});

            hscanConfigured = true;
            return identity;
        }
    }

    @Override
    public String adapterIdentity() {
        return identity;
    }

    public boolean isDviActive() {
        return dviActive;
    }

    public boolean isHscanConfigured() {
        return hscanConfigured;
    }

    /** Reads OBD-II DLC battery supply voltage via DVI ADC command {@code 3A 02 00 FE CC}. */
    @Override
    public double readDlcVoltage() throws IOException {
        synchronized (sessionLock) {
            ensureOpen();
            if (!dviActive) connectDviOnly();
            flushAllInput();
            stream.write(buildShortFrame(CMD_ADC, (byte) 0x00, (byte) 0xFE));
            DviFrame reply = readDviFrame(1500);
            if (reply.command() == CMD_ERROR) {
                return Double.NaN;
            }
            if (reply.command() != CMD_ADC_ACK || reply.body().length != 4
                    || (reply.body()[0] & 0xFF) != 0x00 || (reply.body()[1] & 0xFF) != 0xFE) {
                throw new IOException(String.format("Unexpected DLC voltage reply 0x%02X.", reply.command()));
            }
            int millivolts = ((reply.body()[2] & 0xFF) << 8) | (reply.body()[3] & 0xFF);
            if (millivolts == 0xFFFF) return Double.NaN;
            return millivolts / 1000.0;
        }
    }

    @Override
    public byte[] transactIsoTp(int txId, int rxId, byte[] requestPayload, int timeoutMs) throws IOException {
        // Snapshot caller buffer BEFORE validation and BEFORE any initialization work (prevents TOCTOU race).
        final byte[] snapshot = requestPayload == null ? null : requestPayload.clone();
        synchronized (sessionLock) {
            ensureOpen();
            validateReadOnlyCanPayload(txId, snapshot, boundCalibrationId);
            if (!hscanConfigured) {
                initializeHscanIsoTp();
            }
            checkInterrupted();

            // Discard any stale buffered bytes from an earlier timed-out or unsolicited CAN frame.
            flushAllInput();

            byte[] txBody = new byte[4 + snapshot.length];
            txBody[0] = (byte) ((txId >>> 24) & 0xFF);
            txBody[1] = (byte) ((txId >>> 16) & 0xFF);
            txBody[2] = (byte) ((txId >>> 8) & 0xFF);
            txBody[3] = (byte) (txId & 0xFF);
            System.arraycopy(snapshot, 0, txBody, 4, snapshot.length);

            boolean useLong = txBody.length > 250;
            int txCmd = useLong ? CMD_TX_LONG : CMD_TX_SHORT;
            int expectedAck = useLong ? CMD_TX_LONG_ACK : CMD_TX_SHORT_ACK;
            byte[] wire = useLong ? buildLongFrame(txCmd, txBody) : buildShortFrame(txCmd, txBody);
            stream.write(wire);

            long effectiveTimeoutMs = Math.max(200L, timeoutMs);
            long startNs = System.nanoTime();
            long deadlineNs = startNs + TimeUnit.MILLISECONDS.toNanos(effectiveTimeoutMs);
            long hardDeadlineNs = startNs + TimeUnit.MILLISECONDS.toNanos(Math.max(effectiveTimeoutMs, MAX_PENDING_TOTAL_MS));

            boolean acked = false;
            int pendingCount = 0;
            int requestedService = snapshot[0] & 0xFF;

            while (true) {
                checkInterrupted();
                long nowNs = System.nanoTime();
                long effectiveEndNs = Math.min(deadlineNs, hardDeadlineNs);
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(effectiveEndNs - nowNs);
                if (remainingMs <= 0) {
                    if (acked) {
                        throw new EcuNoResponseException("Timed out waiting for ECU CAN response from 0x"
                                + Integer.toHexString(rxId).toUpperCase(Locale.ROOT));
                    }
                    throw new IOException("Timed out waiting for DVI transmit ACK.");
                }
                DviFrame frame;
                try {
                    frame = readDviFrameExactDeadline(effectiveEndNs);
                } catch (FrameStartTimeoutException noBytes) {
                    if (acked) {
                        throw new EcuNoResponseException("Timed out waiting for ECU CAN response from 0x"
                                + Integer.toHexString(rxId).toUpperCase(Locale.ROOT));
                    }
                    throw new IOException("Timed out waiting for DVI transmit ACK.", noBytes);
                }
                if (frame.command() == CMD_ERROR) {
                    throw formatDviError(frame.body());
                }
                if (!acked) {
                    if (frame.command() == expectedAck) {
                        if (frame.body().length != 1 || frame.body()[0] != 0x00) {
                            int status = frame.body().length >= 1 ? (frame.body()[0] & 0xFF) : -1;
                            throw new IOException(String.format("DVI CAN transmit failed (status 0x%02X).", status));
                        }
                        acked = true;
                        continue;
                    }
                    // Ignore any stale CAN RX frame that arrived BEFORE our transmit was acknowledged.
                    continue;
                }
                if (frame.command() == CMD_RX_SHORT || frame.command() == CMD_RX_LONG) {
                    byte[] body = frame.body();
                    if (body.length < 5) continue;
                    int id = ((body[0] & 0xFF) << 24)
                            | ((body[1] & 0xFF) << 16)
                            | ((body[2] & 0xFF) << 8)
                            | (body[3] & 0xFF);
                    if (id != rxId) continue;
                    byte[] payload = Arrays.copyOfRange(body, 4, body.length);
                    if (!matchesRequestedService(snapshot, requestedService, payload)) {
                        // Discard unrelated CAN traffic / mismatched service replies.
                        continue;
                    }
                    // Handle ISO-TP Response Pending (7F <svc> 78) with bounded count and hard deadline.
                    if (payload.length >= 3 && (payload[0] & 0xFF) == 0x7F
                            && (payload[1] & 0xFF) == requestedService
                            && (payload[2] & 0xFF) == 0x78) {
                        pendingCount++;
                        if (pendingCount > MAX_PENDING_RESPONSES) {
                            throw new IOException("ECU exceeded maximum response-pending (0x78) extensions.");
                        }
                        deadlineNs = Math.min(hardDeadlineNs,
                                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(effectiveTimeoutMs));
                        continue;
                    }
                    // R3: Detect ambiguous duplicate CAN RX frames already queued behind this reply
                    // (e.g. a stale post-ACK duplicate followed by the real reply in the same stream).
                    if (hasQueuedDuplicateResponse(rxId, snapshot, requestedService)) {
                        flushAllInput();
                        throw new IOException("Ambiguous duplicate CAN response detected for service 0x"
                                + String.format(Locale.ROOT, "%02X", requestedService)
                                + "; transaction aborted to prevent stale data.");
                    }
                    return payload;
                }
            }
        }
    }

    /**
     * Drains any already-available bytes from the underlying stream via non-blocking
     * {@link ByteStream#readAvailable} (identical code path for both real serial and mock streams)
     * and scans queued DVI frames for an ambiguous duplicate matching {@code rxId} + service.
     */
    private boolean hasQueuedDuplicateResponse(int rxId, byte[] request, int requestedService) {
        try {
            int n;
            while ((n = stream.readAvailable(ioScratch, 0, ioScratch.length)) > 0) {
                for (int i = 0; i < n; i++) {
                    rxBuffer.addLast(ioScratch[i]);
                }
            }
        } catch (IOException ignored) {
            return false;
        }
        if (rxBuffer.isEmpty()) return false;
        Byte[] peek = rxBuffer.toArray(new Byte[0]);
        int pos = 0;
        while (pos < peek.length) {
            int cmd = peek[pos] & 0xFF;
            boolean isLong = (cmd == CMD_RX_LONG || cmd == CMD_TX_LONG || cmd == 0x27 || cmd == 0x37);
            int headerLen = isLong ? 3 : 2;
            if (pos + headerLen > peek.length) {
                // Partial CAN RX frame immediately behind our response is ambiguous on 08/09
                return cmd == CMD_RX_SHORT || cmd == CMD_RX_LONG;
            }
            int len = isLong
                    ? (((peek[pos + 1] & 0xFF) << 8) | (peek[pos + 2] & 0xFF))
                    : (peek[pos + 1] & 0xFF);
            int frameEnd = pos + headerLen + len + 1;
            if (cmd == CMD_RX_SHORT || cmd == CMD_RX_LONG) {
                if (pos + headerLen + 4 <= peek.length) {
                    int id = ((peek[pos + headerLen] & 0xFF) << 24)
                            | ((peek[pos + headerLen + 1] & 0xFF) << 16)
                            | ((peek[pos + headerLen + 2] & 0xFF) << 8)
                            | (peek[pos + headerLen + 3] & 0xFF);
                    if (id == rxId) {
                        if (frameEnd > peek.length) {
                            return true; // Partial duplicate CAN RX from our ECU already in flight
                        }
                        if (len >= 5) {
                            byte[] nextPayload = new byte[len - 4];
                            for (int i = 0; i < nextPayload.length; i++) {
                                nextPayload[i] = peek[pos + headerLen + 4 + i];
                            }
                            if (matchesRequestedService(request, requestedService, nextPayload)) {
                                return true;
                            }
                        }
                    }
                } else {
                    return true;
                }
            }
            if (frameEnd > peek.length) {
                break;
            }
            pos = frameEnd;
        }
        return false;
    }

    private static boolean matchesRequestedService(byte[] request, int requestedService, byte[] response) {
        if (response.length == 0) return false;
        int respSid = response[0] & 0xFF;
        if (respSid == 0x7F) {
            return response.length >= 3 && (response[1] & 0xFF) == requestedService;
        }
        if (respSid != ((requestedService + 0x40) & 0xFF)) {
            return false;
        }
        // For Mode 01 and Mode 09, also require echoed PID/infoType match.
        if ((requestedService == 0x01 || requestedService == 0x09) && request.length >= 2) {
            return response.length >= 2 && response[1] == request[1];
        }
        return true;
    }

    private void sendAndExpectExactAck(int cmd, int expectedAck, byte[] body) throws IOException {
        stream.write(buildShortFrame(cmd, body));
        DviFrame reply = readDviFrame(2000);
        if (reply.command() == CMD_ERROR) {
            throw formatDviError(reply.body());
        }
        if (reply.command() != expectedAck) {
            throw new IOException(String.format(
                    "Unexpected DVI reply 0x%02X to command 0x%02X (expected 0x%02X).",
                    reply.command(), cmd, expectedAck));
        }
        if (!Arrays.equals(reply.body(), body)) {
            throw new IOException(String.format(
                    "DVI configuration mismatch for command 0x%02X: sent %s, adapter confirmed %s.",
                    cmd,
                    HexFormat.of().withUpperCase().formatHex(body),
                    HexFormat.of().withUpperCase().formatHex(reply.body())));
        }
    }

    private static IOException formatDviError(byte[] body) {
        if (body.length >= 2) {
            return new IOException(String.format("OBDX DVI error for command 0x%02X: code 0x%02X.",
                    body[0] & 0xFF, body[1] & 0xFF));
        }
        return new IOException("OBDX DVI error frame received.");
    }

    DviFrame readDviFrame(int timeoutMs) throws IOException {
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(10, timeoutMs));
        return readDviFrameExactDeadline(deadlineNs);
    }

    private DviFrame readDviFrameExactDeadline(long deadlineNs) throws IOException {
        int cmd;
        try {
            cmd = readExactByte(deadlineNs, true);
        } catch (FrameStartTimeoutException e) {
            throw e;
        }
        boolean isLong = (cmd == CMD_RX_LONG || cmd == CMD_TX_LONG || cmd == 0x27 || cmd == 0x37);
        int len;
        byte[] header;
        if (isLong) {
            int lenH = readExactByte(deadlineNs, false);
            int lenL = readExactByte(deadlineNs, false);
            len = (lenH << 8) | lenL;
            header = new byte[]{(byte) cmd, (byte) lenH, (byte) lenL};
        } else {
            len = readExactByte(deadlineNs, false);
            header = new byte[]{(byte) cmd, (byte) len};
        }
        if (len > 4300) {
            throw new IOException("Unreasonable DVI frame length: " + len);
        }
        byte[] body = readExactBytes(len, deadlineNs);
        int rxChecksum = readExactByte(deadlineNs, false);

        int sum = 0;
        for (byte b : header) sum += b & 0xFF;
        for (byte b : body) sum += b & 0xFF;
        int expectedChecksum = (~sum) & 0xFF;
        if (rxChecksum != expectedChecksum) {
            throw new IOException(String.format(
                    "DVI checksum mismatch on cmd 0x%02X: got 0x%02X, expected 0x%02X.",
                    cmd, rxChecksum, expectedChecksum));
        }
        return new DviFrame(cmd, body);
    }

    private String exchangeAscii(String command, int timeoutMs) throws IOException {
        if (!command.isEmpty()) {
            stream.write(command.getBytes(StandardCharsets.US_ASCII));
        }
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(20, timeoutMs));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            checkInterrupted();
            int b = readExactByte(deadlineNs, false);
            if (b == '>') {
                return out.toString(StandardCharsets.US_ASCII).strip();
            }
            if (out.size() >= 4096) {
                throw new IOException("Unexpected ASCII response during DVI handshake.");
            }
            out.write(b);
        }
    }

    private int readExactByte(long deadlineNs, boolean frameStart) throws IOException {
        while (rxBuffer.isEmpty()) {
            checkInterrupted();
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
            if (remainingMs <= 0) {
                if (frameStart) {
                    throw new FrameStartTimeoutException("Timed out waiting for start of OBDX DVI frame.");
                }
                throw new IOException("Truncated OBDX DVI frame timed out mid-transfer.");
            }
            int n = stream.read(ioScratch, 0, ioScratch.length, (int) Math.min(remainingMs, 100));
            if (n < 0) throw new IOException("USB stream closed while reading DVI data.");
            for (int i = 0; i < n; i++) {
                rxBuffer.addLast(ioScratch[i]);
            }
        }
        return rxBuffer.removeFirst() & 0xFF;
    }

    private byte[] readExactBytes(int count, long deadlineNs) throws IOException {
        byte[] out = new byte[count];
        for (int i = 0; i < count; i++) {
            out[i] = (byte) readExactByte(deadlineNs, false);
        }
        return out;
    }

    private void flushAllInput() {
        rxBuffer.clear();
        stream.flushInput();
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("OBDX DVI transport is closed.");
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Stopped");
        }
    }

    @Override
    public void close() {
        synchronized (sessionLock) {
            if (closed) return;
            closed = true;
            if (dviActive || dviSwitchAttempted) {
                try {
                    stream.write(buildShortFrame(CMD_RESET_TO_ELM));
                } catch (IOException ignored) {
                    // Best-effort restore to ELM mode on disconnect.
                }
                dviActive = false;
                dviSwitchAttempted = false;
                hscanConfigured = false;
            }
            rxBuffer.clear();
            stream.close();
        }
    }
}
