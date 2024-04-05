package com.github.manevolent.atlas.protocol.j2534.tactrix;

import com.github.manevolent.atlas.*;
import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.protocol.can.CANArbitrationId;
import com.github.manevolent.atlas.protocol.can.CANFrame;
import com.github.manevolent.atlas.protocol.can.CANFrameReader;
import com.github.manevolent.atlas.protocol.isotp.ISOTPFrame;
import com.github.manevolent.atlas.protocol.isotp.ISOTPWireFrame;
import com.github.manevolent.atlas.protocol.j2534.J2534Error;
import org.checkerframework.checker.units.qual.C;

import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.logging.Level;

// Much appreciation for https://github.com/brandonros/rust-tactrix-openport/blob/master/src/lib.rs
public abstract class OpenPort2FrameReader<F extends Frame> implements FrameReader<F>, AutoCloseable {
    /**
     * "ar" in ASCII
     */
    private static final byte[] READ_DATA_HEADER = new byte[] {
            0x61,
            0x72
    };

    /**
     * "are" in ASCII
     */
    private static final byte READ_DATA_HEADER_ERROR = (byte) 0x65;

    private static final byte OK_HEADER = (byte) 0x6F;

    private final InputStream inputStream;

    public OpenPort2FrameReader(InputStream inputStream) {
        this.inputStream = inputStream;
    }

    @Override
    public void close() throws Exception {
        inputStream.close();
    }

    protected abstract F createFrame(byte[] header, int arbitrationId, byte[] data);

    @Override
    public synchronized F read() throws IOException {
        while (true) {
            // Expect header
            for (byte expected : READ_DATA_HEADER) {
                int data = inputStream.read();
                if (data < 0) {
                    throw new EOFException();
                }
                byte read = (byte) (data & 0xFF);
                if (expected != read) {
                    throw new IllegalArgumentException((read & 0xFF) + " != " + (expected & 0xFF));
                }
            }

            int i = inputStream.read();
            if (i < 0) {
                throw new EOFException();
            }

            char b = (char) (i & 0xFF);
            if (b == '5' || b == '6') {
                int size = inputStream.read();
                if (size < 0) {
                    throw new EOFException();
                }

                byte[] frame = new byte[size];
                for (int n = 0; n < frame.length; n ++) {
                    int r = inputStream.read();
                    if (r < 0) {
                        throw new EOFException();
                    }
                    frame[n] = (byte) r;
                }

                BitReader frameReader = new BitReader(frame);
                byte[] header = new byte[5];
                frameReader.read(header);
                int arbitrationId = frameReader.readInt();
                byte[] body = frameReader.readRemaining();
                return createFrame(header, arbitrationId, body);
            } else if (b == OK_HEADER) {
                while ((char) inputStream.read() != '\n') {
                    // Do nothing, just consume this frame
                }
            } else if (b == READ_DATA_HEADER_ERROR) {
                StringBuilder sb = new StringBuilder();
                while (true) {
                    char c = (char) inputStream.read();
                    if (c == ' ') continue;
                    if (c == '\r') continue;
                    if (c == '\n') break;

                    sb.append(c);
                }
                int code = Integer.parseInt(sb.toString());
                J2534Error error = Arrays.stream(J2534Error.values()).filter(err -> err.getCode() == code)
                        .findFirst().orElse(null);
                throw new IOException(code + "/" + error);
            } else {
                throw new IllegalArgumentException("Unexpected header: " + b);
            }
        }
    }
}
