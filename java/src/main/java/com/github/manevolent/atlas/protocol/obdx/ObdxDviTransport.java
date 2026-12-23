package com.github.manevolent.atlas.protocol.obdx;

import com.fazecast.jSerialComm.SerialPort;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Native OBDX Pro VX binary DVI transport (ISO 15765 / HSCAN 500 kbps, 11-bit {@code 7E0 -> 7E8}).
 *
 * <p>Implements the framing, checksum, initialization, DLC voltage readout, and HSCAN ISO-TP
 * configuration documented in the official OBDX Pro DVI Protocol Reference.
 *
 * <p>Strictly read-only: {@link #validateReadOnlyCanPayload(int, byte[])} blocks all write,
 * flash, erase, and security-access CAN services before any bytes are written to the port.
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

    private static final Set<Integer> ALLOWED_OBD_MODE01_PIDS = Set.of(
            0x0C, 0x05, 0x0F, 0x0B, 0x10, 0x11, 0x0D
    );

    /** Minimal byte stream abstraction so the DVI state machine is 100% unit-testable. */
    public interface ByteStream extends AutoCloseable {
        void write(byte[] data) throws IOException;

        /** Reads up to {@code len} bytes within {@code timeoutMs}; returns 0 on timeout, -1 on EOF/error. */
        int read(byte[] buf, int off, int len, int timeoutMs) throws IOException;

        void flushInput();

        @Override
        void close();
    }

    /** {@link ByteStream} backed by a {@link SerialPort}. */
    public static final class SerialByteStream implements ByteStream {
        private final SerialPort port;

        public SerialByteStream(SerialPort port, int baud) throws IOException {
            this.port = Objects.requireNonNull(port, "port");
            if (!port.setComPortParameters(baud, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
                    || !port.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED)
                    || !port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING
                            | SerialPort.TIMEOUT_WRITE_BLOCKING, 50, 1000)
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
            byte[] tmp = new byte[len];
            int n = port.readBytes(tmp, len);
            if (n > 0) {
                System.arraycopy(tmp, 0, buf, off, n);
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
    private boolean dviActive;
    private boolean hscanConfigured;
    private String identity = "OBDX Pro VX (DVI)";

    public ObdxDviTransport(SerialPort port, int baud) throws IOException {
        this(new SerialByteStream(port, baud));
    }

    public ObdxDviTransport(ByteStream stream) {
        this.stream = Objects.requireNonNull(stream, "stream");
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

    /**
     * Strict read-only CAN payload boundary enforced before transmitting any vehicle network frame.
     * Permits only OBD-II 0904 / standard Mode 01 PIDs, whitelisted SSM2 {@code A8 00} reads,
     * and read-only SH7058 {@code A0 00} flash block reads ({@code 0x000000..0x0FFFFF}).
     */
    public static void validateReadOnlyCanPayload(int txId, byte[] payload) throws IOException {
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
                if (!Ssm2Channel.isAllowedAddress(addr)) {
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
            if (addr < 0 || addr + count > 0x100000) {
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
        if (dviActive) return identity;
        checkInterrupted();
        // Step 1: Best-effort reset from DVI back to ELM if a prior session left DVI active.
        stream.write(buildShortFrame(CMD_RESET_TO_ELM));
        try {
            DviFrame resetReply = readDviFrame(350);
            if (resetReply.command() != CMD_RESET_TO_ELM && resetReply.command() != CMD_RESET_TO_ELM_ACK) {
                // Ignore non-DVI bytes (adapter was already in ELM ASCII mode).
            }
        } catch (IOException ignored) {
            // Expected when the adapter is already in ELM ASCII mode.
        }
        stream.flushInput();

        // Step 2: ELM reset ("ATZ \r") + adapter identity ("ATI\r").
        String atz = exchangeAscii("ATZ \r", 5000);
        String atzUp = atz.toUpperCase(Locale.ROOT).replace(" ", "");
        if (!atzUp.contains("OK") && !atzUp.contains("OBDX") && !atzUp.contains("ELM327")) {
            throw new IOException("Unexpected ATZ reply before DVI switch: " + atz);
        }
        String ati = exchangeAscii("ATI\r", 2000).replace("ATI", "").strip();
        if (!ati.isEmpty()) {
            identity = ati + " [DVI]";
        }

        // Step 3: Enter native binary DVI mode ("DXDP1 \r").
        String dxdp = exchangeAscii("DXDP1 \r", 3000);
        if (!dxdp.toUpperCase(Locale.ROOT).contains("OK")) {
            throw new IOException("Adapter rejected DXDP1 binary DVI mode: " + dxdp);
        }
        stream.flushInput();
        dviActive = true;
        return identity;
    }

    /**
     * Switches to DVI mode (if needed) and configures HSCAN 500 kbps ISO-TP ({@code 7E0 -> 7E8}).
     */
    public String initializeHscanIsoTp() throws IOException {
        connectDviOnly();
        if (hscanConfigured) return identity;

        // 1. Select HSCAN protocol (0x02)
        sendAndExpectAck(CMD_NET_CONFIG, CMD_NET_CONFIG_ACK, new byte[]{0x01, 0x02});
        // 2. Reset CAN defaults (subcommand 0x42)
        sendAndExpectAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x42});
        // 3. Set 500 kbps CAN baud rate (subcommand 0x15, index 0x06)
        sendAndExpectAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x15, 0x06});
        // 4. Clear all CAN filters (subcommand 0x24)
        sendAndExpectAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x24});
        // 5. Filter 0: 11-bit (00), FLOW (01), Enabled (01), ID=0x7E8, Mask=0x7FF, FlowID=0x7E0
        sendAndExpectAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{
                0x00, 0x00, 0x00, 0x01, 0x01,
                0x00, 0x00, 0x07, (byte) 0xE8,
                0x00, 0x00, 0x07, (byte) 0xFF,
                0x00, 0x00, 0x07, (byte) 0xE0
        });
        // 6. Flow control frame: 30 00 00 00 00 00 00 00 (subcommand 0x09)
        sendAndExpectAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{
                0x09, 0x30, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        });
        // 7. Enable CAN frame padding (subcommand 0x0E = 0x01)
        sendAndExpectAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x0E, 0x01});
        // 8. Enable Auto Format RX (ISO-TP reassembly, subcommand 0x0B = 0x01)
        sendAndExpectAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x0B, 0x01});
        // 9. Enable Auto Format TX (ISO-TP segmentation, subcommand 0x0F = 0x01)
        sendAndExpectAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x0F, 0x01});
        // 10. Enable ISO-TP Response Pending (7F xx 78, subcommand 0x08 = 0x01)
        sendAndExpectAck(CMD_CAN_CONFIG, CMD_CAN_CONFIG_ACK, new byte[]{0x08, 0x01});
        // 11. Turn Vehicle Network Mode ON (0x01)
        sendAndExpectAck(CMD_NET_CONFIG, CMD_NET_CONFIG_ACK, new byte[]{0x02, 0x01});

        hscanConfigured = true;
        return identity;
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
        if (!dviActive) connectDviOnly();
        stream.write(buildShortFrame(CMD_ADC, (byte) 0x00, (byte) 0xFE));
        DviFrame reply = readDviFrame(1500);
        if (reply.command() == CMD_ERROR) {
            return Double.NaN;
        }
        if (reply.command() != CMD_ADC_ACK || reply.body().length < 4
                || (reply.body()[0] & 0xFF) != 0x00 || (reply.body()[1] & 0xFF) != 0xFE) {
            throw new IOException(String.format("Unexpected DLC voltage reply 0x%02X.", reply.command()));
        }
        int millivolts = ((reply.body()[2] & 0xFF) << 8) | (reply.body()[3] & 0xFF);
        if (millivolts == 0xFFFF) return Double.NaN;
        return millivolts / 1000.0;
    }

    @Override
    public byte[] transactIsoTp(int txId, int rxId, byte[] requestPayload, int timeoutMs) throws IOException {
        validateReadOnlyCanPayload(txId, requestPayload);
        if (!hscanConfigured) {
            initializeHscanIsoTp();
        }
        checkInterrupted();

        byte[] txBody = new byte[4 + requestPayload.length];
        txBody[0] = (byte) ((txId >>> 24) & 0xFF);
        txBody[1] = (byte) ((txId >>> 16) & 0xFF);
        txBody[2] = (byte) ((txId >>> 8) & 0xFF);
        txBody[3] = (byte) (txId & 0xFF);
        System.arraycopy(requestPayload, 0, txBody, 4, requestPayload.length);

        boolean useLong = txBody.length > 250;
        int txCmd = useLong ? CMD_TX_LONG : CMD_TX_SHORT;
        int expectedAck = useLong ? CMD_TX_LONG_ACK : CMD_TX_SHORT_ACK;
        byte[] wire = useLong ? buildLongFrame(txCmd, txBody) : buildShortFrame(txCmd, txBody);
        stream.write(wire);

        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(500, timeoutMs));
        boolean acked = false;
        int requestedService = requestPayload[0] & 0xFF;

        while (true) {
            checkInterrupted();
            int remainingMs = (int) TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
            if (remainingMs <= 0) {
                throw new IOException(acked
                        ? "Timed out waiting for ECU CAN response from 0x" + Integer.toHexString(rxId).toUpperCase(Locale.ROOT)
                        : "Timed out waiting for DVI transmit ACK.");
            }
            DviFrame frame = readDviFrame(remainingMs);
            if (frame.command() == CMD_ERROR) {
                throw formatDviError(frame.body());
            }
            if (!acked && frame.command() == expectedAck) {
                if (frame.body().length >= 1 && frame.body()[0] != 0x00) {
                    throw new IOException(String.format("DVI CAN transmit failed (status 0x%02X).",
                            frame.body()[0] & 0xFF));
                }
                acked = true;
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
                // Handle ISO-TP Response Pending (7F <svc> 78) transparently by extending deadline.
                if (payload.length >= 3 && (payload[0] & 0xFF) == 0x7F
                        && (payload[1] & 0xFF) == requestedService
                        && (payload[2] & 0xFF) == 0x78) {
                    deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(2000, timeoutMs));
                    continue;
                }
                return payload;
            }
        }
    }

    private void sendAndExpectAck(int cmd, int expectedAck, byte[] body) throws IOException {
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
    }

    private static IOException formatDviError(byte[] body) {
        if (body.length >= 2) {
            return new IOException(String.format("OBDX DVI error for command 0x%02X: code 0x%02X.",
                    body[0] & 0xFF, body[1] & 0xFF));
        }
        return new IOException("OBDX DVI error frame received.");
    }

    DviFrame readDviFrame(int timeoutMs) throws IOException {
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(100, timeoutMs));
        int cmd = readExactByte(deadlineNs);
        boolean isLong = (cmd == CMD_RX_LONG || cmd == CMD_TX_LONG || cmd == 0x27 || cmd == 0x37);
        int len;
        byte[] header;
        if (isLong) {
            int lenH = readExactByte(deadlineNs);
            int lenL = readExactByte(deadlineNs);
            len = (lenH << 8) | lenL;
            header = new byte[]{(byte) cmd, (byte) lenH, (byte) lenL};
        } else {
            len = readExactByte(deadlineNs);
            header = new byte[]{(byte) cmd, (byte) len};
        }
        if (len > 4300) {
            throw new IOException("Unreasonable DVI frame length: " + len);
        }
        byte[] body = readExactBytes(len, deadlineNs);
        int rxChecksum = readExactByte(deadlineNs);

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
        stream.write(command.getBytes(StandardCharsets.US_ASCII));
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[128];
        while (true) {
            checkInterrupted();
            int remaining = (int) TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
            if (remaining <= 0) {
                throw new IOException("No ELM prompt after " + command.strip()
                        + ". Check the VX port, baud rate, and adapter power.");
            }
            int n = stream.read(buf, 0, buf.length, Math.min(remaining, 100));
            if (n < 0) throw new IOException("USB read failed during DVI handshake.");
            for (int i = 0; i < n; i++) {
                if (buf[i] == '>') {
                    return out.toString(StandardCharsets.US_ASCII).strip();
                }
                if (out.size() >= 4096) {
                    throw new IOException("Unexpected ASCII response during DVI handshake.");
                }
                out.write(buf[i]);
            }
        }
    }

    private int readExactByte(long deadlineNs) throws IOException {
        byte[] one = readExactBytes(1, deadlineNs);
        return one[0] & 0xFF;
    }

    private byte[] readExactBytes(int count, long deadlineNs) throws IOException {
        byte[] out = new byte[count];
        int read = 0;
        while (read < count) {
            checkInterrupted();
            int remaining = (int) TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
            if (remaining <= 0) {
                throw new IOException("Timed out reading DVI frame (" + read + "/" + count + " bytes).");
            }
            int n = stream.read(out, read, count - read, Math.min(remaining, 100));
            if (n < 0) throw new IOException("USB stream closed while reading DVI frame.");
            read += n;
        }
        return out;
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Stopped");
        }
    }

    @Override
    public void close() {
        if (dviActive) {
            try {
                stream.write(buildShortFrame(CMD_RESET_TO_ELM));
            } catch (IOException ignored) {
                // Best-effort restore to ELM mode on disconnect.
            }
            dviActive = false;
            hscanConfigured = false;
        }
        stream.close();
    }
}
