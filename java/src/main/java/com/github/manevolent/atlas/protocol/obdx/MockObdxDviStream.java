package com.github.manevolent.atlas.protocol.obdx;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Deterministic in-memory OBDX Pro VX (DVI) + Subaru STI ECU simulator implementing
 * {@link ObdxDviTransport.ByteStream}.
 *
 * <p>Used both for unit testing the exact binary DVI wire protocol (including fragmentation,
 * coalescing, stale CAN responses, config echo mismatches, and response-pending storms) and for
 * running the hardware-free "2015 STI demo" in native DVI mode inside {@code VxDialog}.
 */
public final class MockObdxDviStream implements ObdxDviTransport.ByteStream {
    private final String adapterName;
    private final String calibrationId;
    private final int dlcMillivolts;
    private final byte[] romImage;
    private final int romRejectNrc;
    private final StiDemo elmFallback;

    private final ArrayDeque<Byte> rxQueue = new ArrayDeque<>();
    private final ByteArrayOutputStream asciiBuffer = new ByteArrayOutputStream();
    private final List<byte[]> receivedDviFrames = new ArrayList<>();
    private boolean dviMode;
    private boolean closed;
    private int respondPendingCount;
    private int maxBytesPerRead = Integer.MAX_VALUE;
    private boolean simulateElmBufferResidue;
    private byte[] injectStaleBeforeNextAck;
    private int mismatchCanConfigSubcommand = -1;
    private int suppressCanResponseForService = -1;

    public MockObdxDviStream(String calibrationId) {
        this("OBDX Pro VX simulation", calibrationId, 12400, null, 0x31);
    }

    public MockObdxDviStream(String adapterName, String calibrationId, int dlcMillivolts,
                             byte[] romImage, int romRejectNrc) {
        this.adapterName = adapterName;
        this.calibrationId = calibrationId;
        this.dlcMillivolts = dlcMillivolts;
        this.romImage = romImage;
        this.romRejectNrc = romRejectNrc;
        this.elmFallback = new StiDemo(calibrationId);
    }

    public void setRespondPendingOnce(boolean respondPendingOnce) {
        this.respondPendingCount = respondPendingOnce ? 1 : 0;
    }

    public void setRespondPendingCount(int count) {
        this.respondPendingCount = Math.max(0, count);
    }

    public void setMaxBytesPerRead(int maxBytesPerRead) {
        this.maxBytesPerRead = Math.max(1, maxBytesPerRead);
    }

    /** Simulates an adapter already in ELM ASCII mode where raw {@code 25 00 DA} sits in the ASCII line buffer until {@code \r}. */
    public void setSimulateElmBufferResidue(boolean simulateElmBufferResidue) {
        this.simulateElmBufferResidue = simulateElmBufferResidue;
    }

    /** Injects a stale CAN RX frame (0x7E8) into the stream immediately BEFORE the next DVI TX ACK. */
    public void setInjectStaleBeforeNextAck(byte[] stalePayload) {
        this.injectStaleBeforeNextAck = stalePayload == null ? null : stalePayload.clone();
    }

    /** Forces a CAN config subcommand (0x34) to echo back 0x00 instead of the requested value (valid checksum, wrong config). */
    public void setMismatchCanConfigSubcommand(int subcommand) {
        this.mismatchCanConfigSubcommand = subcommand;
    }

    /** Suppresses the ECU CAN response for a service byte (simulates timeout / NO DATA). */
    public void setSuppressCanResponseForService(int serviceByte) {
        this.suppressCanResponseForService = serviceByte;
    }

    public List<byte[]> getReceivedDviFrames() {
        return List.copyOf(receivedDviFrames);
    }

    public boolean isDviMode() {
        return dviMode;
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public synchronized void write(byte[] data) throws IOException {
        if (closed) throw new IOException("Mock stream closed.");
        if (!dviMode) {
            if (!simulateElmBufferResidue
                    && data.length == 3
                    && (data[0] & 0xFF) == 0x25 && data[1] == 0x00 && (data[2] & 0xFF) == 0xDA) {
                enqueue(ObdxDviTransport.buildShortFrame(0x35));
                return;
            }
            for (byte b : data) {
                if (b == '\r' || b == '\n') {
                    String line = asciiBuffer.toString(StandardCharsets.ISO_8859_1).strip();
                    asciiBuffer.reset();
                    if (!line.isEmpty()) handleAscii(line);
                    else if (simulateElmBufferResidue) enqueueAscii("?\r\n>");
                } else {
                    asciiBuffer.write(b);
                }
            }
            return;
        }
        handleDviFrame(data);
    }

    private void handleAscii(String line) {
        String up = line.toUpperCase(Locale.ROOT);
        if (up.equals("ATZ")) {
            enqueueAscii("ATZ\r\nOK\r\n>");
        } else if (up.equals("ATI")) {
            enqueueAscii(adapterName + "\r\n>");
        } else if (up.equals("DXDP1")) {
            dviMode = true;
            enqueueAscii("DXDP1\r\nOK\r\n>");
        } else {
            enqueueAscii("?\r\n>");
        }
    }

    private void handleDviFrame(byte[] frame) throws IOException {
        if (frame.length < 3) throw new IOException("Short DVI frame.");
        int cmd = frame[0] & 0xFF;
        boolean isLong = (cmd == 0x11 || cmd == 0x09 || cmd == 0x27);
        int headerLen = isLong ? 3 : 2;
        int len = isLong
                ? (((frame[1] & 0xFF) << 8) | (frame[2] & 0xFF))
                : (frame[1] & 0xFF);
        if (frame.length != headerLen + len + 1) {
            throw new IOException("Malformed DVI frame length.");
        }
        int expectedChk = ObdxDviTransport.checksum(frame, 0, frame.length - 1);
        int actualChk = frame[frame.length - 1] & 0xFF;
        if (expectedChk != actualChk) {
            enqueue(ObdxDviTransport.buildShortFrame(0x7F, (byte) cmd, (byte) 0x01));
            return;
        }
        receivedDviFrames.add(frame.clone());
        byte[] body = Arrays.copyOfRange(frame, headerLen, headerLen + len);

        switch (cmd) {
            case 0x25 -> {
                dviMode = false;
                enqueue(ObdxDviTransport.buildShortFrame(0x35));
            }
            case 0x31 -> enqueue(ObdxDviTransport.buildShortFrame(0x41, body));
            case 0x34 -> {
                byte[] echo = body.clone();
                if (mismatchCanConfigSubcommand >= 0 && echo.length >= 2
                        && (echo[0] & 0xFF) == mismatchCanConfigSubcommand) {
                    echo[1] = 0x00;
                }
                enqueue(ObdxDviTransport.buildShortFrame(0x44, echo));
            }
            case 0x3A -> {
                if (body.length == 2 && body[0] == 0x00 && (body[1] & 0xFF) == 0xFE) {
                    enqueue(ObdxDviTransport.buildShortFrame(0x4A,
                            (byte) 0x00, (byte) 0xFE,
                            (byte) ((dlcMillivolts >> 8) & 0xFF),
                            (byte) (dlcMillivolts & 0xFF)));
                } else {
                    enqueue(ObdxDviTransport.buildShortFrame(0x7F, (byte) 0x3A, (byte) 0x06));
                }
            }
            case 0x10, 0x11 -> {
                if (injectStaleBeforeNextAck != null) {
                    enqueueCanRx(0x7E8, injectStaleBeforeNextAck);
                    injectStaleBeforeNextAck = null;
                }
                int ackCmd = (cmd == 0x10) ? 0x20 : 0x21;
                enqueue(ObdxDviTransport.buildShortFrame(ackCmd, (byte) 0x00));
                if (body.length < 5) return;
                byte[] canPayload = Arrays.copyOfRange(body, 4, body.length);
                if ((canPayload[0] & 0xFF) == suppressCanResponseForService) {
                    return;
                }
                while (respondPendingCount > 0) {
                    respondPendingCount--;
                    enqueueCanRx(0x7E8, new byte[]{0x7F, canPayload[0], 0x78});
                }
                byte[] reply = handleCanPayload(canPayload);
                if (reply != null) {
                    enqueueCanRx(0x7E8, reply);
                }
            }
            default -> enqueue(ObdxDviTransport.buildShortFrame(0x7F, (byte) cmd, (byte) 0x06));
        }
    }

    private byte[] handleCanPayload(byte[] payload) throws IOException {
        int service = payload[0] & 0xFF;
        if (service == 0xA0 && payload.length == 6 && payload[1] == 0x00) {
            int addr = ((payload[2] & 0xFF) << 16)
                    | ((payload[3] & 0xFF) << 8)
                    | (payload[4] & 0xFF);
            int count = (payload[5] & 0xFF) + 1;
            if (romImage == null) {
                return new byte[]{0x7F, (byte) 0xA0, (byte) (romRejectNrc & 0xFF)};
            }
            if (addr + count > romImage.length) {
                return new byte[]{0x7F, (byte) 0xA0, 0x31};
            }
            byte[] out = new byte[1 + count];
            out[0] = (byte) 0xE0;
            System.arraycopy(romImage, addr, out, 1, count);
            return out;
        }
        String hexCmd = HexFormat.of().withUpperCase().formatHex(payload);
        String elmReply = elmFallback.exchange(hexCmd);
        return extractIsoTpPayloadFromElm(elmReply);
    }

    private static byte[] extractIsoTpPayloadFromElm(String elmReply) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int expectedLen = -1;
        for (String line : elmReply.split("\\R+")) {
            String hex = line.replaceAll("\\s", "");
            if (hex.isEmpty() || !hex.startsWith("7E8")) continue;
            byte[] frame = HexFormat.of().parseHex(hex, 3, hex.length());
            int pciType = (frame[0] & 0xF0) >> 4;
            if (pciType == 0) {
                int len = frame[0] & 0x0F;
                out.write(frame, 1, len);
                expectedLen = len;
            } else if (pciType == 1) {
                expectedLen = ((frame[0] & 0x0F) << 8) | (frame[1] & 0xFF);
                out.write(frame, 2, Math.min(6, expectedLen));
            } else if (pciType == 2) {
                int remaining = expectedLen - out.size();
                if (remaining > 0) {
                    out.write(frame, 1, Math.min(7, remaining));
                }
            }
        }
        return out.toByteArray();
    }

    private void enqueueCanRx(int canId, byte[] payload) {
        byte[] body = new byte[4 + payload.length];
        body[0] = (byte) ((canId >>> 24) & 0xFF);
        body[1] = (byte) ((canId >>> 16) & 0xFF);
        body[2] = (byte) ((canId >>> 8) & 0xFF);
        body[3] = (byte) (canId & 0xFF);
        System.arraycopy(payload, 0, body, 4, payload.length);
        if (body.length <= 250) {
            enqueue(ObdxDviTransport.buildShortFrame(0x08, body));
        } else {
            enqueue(ObdxDviTransport.buildLongFrame(0x09, body));
        }
    }

    private void enqueueAscii(String text) {
        enqueue(text.getBytes(StandardCharsets.US_ASCII));
    }

    private void enqueue(byte[] bytes) {
        for (byte b : bytes) rxQueue.addLast(b);
    }

    @Override
    public synchronized int read(byte[] buf, int off, int len, int timeoutMs) throws IOException {
        if (closed) return -1;
        int limit = Math.min(len, maxBytesPerRead);
        int count = 0;
        while (count < limit && !rxQueue.isEmpty()) {
            buf[off + count++] = rxQueue.removeFirst();
        }
        return count;
    }

    @Override
    public synchronized int readAvailable(byte[] buf, int off, int len) throws IOException {
        if (closed) return -1;
        int count = 0;
        while (count < len && !rxQueue.isEmpty()) {
            buf[off + count++] = rxQueue.removeFirst();
        }
        return count;
    }

    @Override
    public synchronized void flushInput() {
        rxQueue.clear();
    }

    @Override
    public synchronized void close() {
        closed = true;
    }
}
