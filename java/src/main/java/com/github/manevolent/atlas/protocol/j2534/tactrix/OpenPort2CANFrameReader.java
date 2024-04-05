package com.github.manevolent.atlas.protocol.j2534.tactrix;

import com.github.manevolent.atlas.BitReader;
import com.github.manevolent.atlas.Frame;
import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.protocol.can.CANFrame;
import com.github.manevolent.atlas.protocol.can.CANFrameReader;
import com.github.manevolent.atlas.protocol.j2534.J2534Error;

import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.logging.Level;

// Much appreciation for https://github.com/brandonros/rust-tactrix-openport/blob/master/src/lib.rs
public class OpenPort2CANFrameReader implements CANFrameReader, AutoCloseable {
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

    public OpenPort2CANFrameReader(InputStream inputStream) {
        this.inputStream = inputStream;
    }

    @Override
    public void close() throws Exception {
        inputStream.close();
    }

    @Override
    public synchronized CANFrame read() throws IOException {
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

            char b = (char) (inputStream.read() & 0xFF);
            if (b == '5') {
                int size = inputStream.read();

                byte[] frame = inputStream.readNBytes(size);
                BitReader frameReader = new BitReader(frame);

                byte[] header = new byte[5];
                frameReader.read(header);
                int arbitrationId = frameReader.readInt();
                byte[] body = frameReader.readRemaining();
                return new OpenPort2Frame(header, arbitrationId, body);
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

    private static class OpenPort2Frame extends CANFrame {
        private final byte[] header;

        private OpenPort2Frame(byte[] header, int arbitrationId, byte[] body) {
            super(arbitrationId, body);
            this.header = header;
        }

        public byte[] getHeader() {
            return header;
        }
    }
}
