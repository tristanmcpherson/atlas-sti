package com.github.manevolent.atlas.protocol.obdx;

import com.fazecast.jSerialComm.SerialPort;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** One caller, one explicitly selected USB serial port, one prompt per command. */
public final class VxSerialLink implements VxDiagnostics.Link, AutoCloseable {
    private final SerialPort port;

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
        byte[] request = (command + "\r").getBytes(US_ASCII);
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

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Stopped");
    }

    @Override
    public void close() {
        port.closePort();
    }
}
