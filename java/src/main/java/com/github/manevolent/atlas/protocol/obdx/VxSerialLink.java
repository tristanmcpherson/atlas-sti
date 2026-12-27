package com.github.manevolent.atlas.protocol.obdx;

import com.fazecast.jSerialComm.SerialPort;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** One caller, one explicitly selected USB serial port, one prompt per command. */
public final class VxSerialLink implements VxDiagnostics.Link, AutoCloseable {
    private final SerialPort port;
    private String inputCheckId;

    void bindInputCheck(String actualId) throws IOException {
        inputCheckId = null;
        if (!StiInputCheck.supports(actualId)) throw new IOException("Unrecognized 2015 STI calibration ID.");
        // These fixed monitor sets need ISO-TP payloads beyond a short CAN frame.
        requireLongMessages(this);
        inputCheckId = actualId;
    }

    static void requireLongMessages(VxDiagnostics.Link link) throws IOException {
        String reply = link.exchange("ATAL").strip();
        if (reply.regionMatches(true, 0, "ATAL", 0, 4)) reply = reply.substring(4).strip();
        if (!"OK".equalsIgnoreCase(reply)) {
            throw new IOException("The ASCII adapter did not confirm long messages. No samples taken.");
        }
    }

    public VxSerialLink(SerialPort port, int baud) throws IOException {
        this.port = port;
        if (!port.setComPortParameters(baud, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
                || !port.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED)
                || !port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING
                        | SerialPort.TIMEOUT_WRITE_BLOCKING, 100, 1000)
                || !port.openPort()) {
            throw new IOException("Cannot open " + port.getSystemPortName() + ". Check the port and close other OBD software.");
        }
        port.flushIOBuffers();
    }

    @Override
    public String exchange(String command) throws IOException {
        checkInterrupted();
        if ("ATZ".equals(command) || "0904".equals(command)) inputCheckId = null;
        byte[] request = encodeRequest(command, inputCheckId);
        if (port.writeBytes(request, request.length) != request.length) throw new IOException("USB write failed.");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(command.equals("ATZ") ? 5 : 3);
        byte[] bytes = new byte[256];
        StringBuilder reply = new StringBuilder();
        while (System.nanoTime() < deadline) {
            checkInterrupted();
            int length = port.readBytes(bytes, bytes.length);
            if (length < 0) throw new IOException("USB read failed. Check the adapter connection.");
            for (int i = 0; i < length; i++) {
                if (bytes[i] == '>') return reply.toString();
                if (reply.length() >= 4096) throw new IOException("Unexpected USB response. Check the port and baud rate.");
                reply.append((char) (bytes[i] & 255));
            }
        }
        throw new IOException("No prompt after " + command + ". Check the VX port, baud rate and adapter power.");
    }

    // The only serial write boundary. Reject whitespace, extra lines, repeated commands
    // and any service outside the fixed read-only set, even if a caller changes.
    static byte[] encodeRequest(String command) throws IOException {
        return encodeRequest(command, null);
    }

    static byte[] encodeRequest(String command, String inputCheckId) throws IOException {
        if (command == null) {
            throw new IOException("Unsupported diagnostic command. Nothing sent.");
        }
        switch (command) {
            case "ATI", "ATZ", "ATE0", "ATH1", "ATM0", "ATTP6", "ATSH7E0", "ATAL",
                 "0904", "010C", "0105", "010F", "010B", "0110", "0111", "010D":
                return (command + "\r").getBytes(US_ASCII);
            default:
                if (StiInputCheck.allowed(inputCheckId, command) || StiCylinderWatch.allowed(inputCheckId, command)
                        || isAllowedSsm2Read(command)) {
                    return (command + "\r").getBytes(US_ASCII);
                }
                throw new IOException("Unsupported diagnostic command. Nothing sent.");
        }
    }

    private static boolean isAllowedSsm2Read(String command) {
        if (!command.startsWith("A800")) return false;
        int hexLen = command.length() - 4;
        if (hexLen < 6 || hexLen > 120 || (hexLen % 6) != 0) return false;
        for (int i = 4; i < command.length(); i++) {
            char c = command.charAt(i);
            boolean upperHex = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F');
            if (!upperHex) return false;
        }
        for (int i = 4; i < command.length(); i += 6) {
            int addr = Integer.parseInt(command, i, i + 6, 16);
            if (!Ssm2Channel.isAllowedAddress(addr)) return false;
        }
        return true;
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Stopped");
    }

    @Override
    public void close() {
        port.closePort();
    }
}
