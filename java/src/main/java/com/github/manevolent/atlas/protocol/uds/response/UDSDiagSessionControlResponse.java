package com.github.manevolent.atlas.protocol.uds.response;

import com.github.manevolent.atlas.BitReader;
import com.github.manevolent.atlas.BitWriter;
import com.github.manevolent.atlas.Frame;
import com.github.manevolent.atlas.protocol.uds.DiagnosticSessionType;
import com.github.manevolent.atlas.protocol.uds.UDSResponse;

import java.io.IOException;
import java.util.Arrays;

public class UDSDiagSessionControlResponse extends UDSResponse implements Frame {
    private int code;
    private byte[] data;

    public UDSDiagSessionControlResponse() {

    }

    public UDSDiagSessionControlResponse(int code, byte[] data) {
        this.code = code;
        this.data = data;
    }

    public UDSDiagSessionControlResponse(DiagnosticSessionType sessionType, byte[] data) {
        this(sessionType.getCode(), data);
    }

    public UDSDiagSessionControlResponse(int code) {
        this(code, new byte[0]);
    }

    public UDSDiagSessionControlResponse(DiagnosticSessionType sessionType) {
        this(sessionType.getCode(), new byte[0]);
    }

    @Override
    public void read(BitReader reader) throws IOException {
        code = reader.readByte() & 0xFF;
        data = reader.readRemaining();
    }

    @Override
    public void write(BitWriter writer) throws IOException {
        writer.write(code & 0xFF);
        writer.write(data);
    }

    @Override
    public byte[] getData() {
        return data;
    }

    DiagnosticSessionType getSessionType() {
        return Arrays.stream(DiagnosticSessionType.values())
                .filter(sf -> sf.getCode() == this.code).findFirst()
                .orElse(null);
    }

    @Override
    public String toString() {
        DiagnosticSessionType found = getSessionType();
        if (found != null) {
            return found.name() + " data=" + toHexString();
        } else {
            return String.format("Unknown 0x%02X", code) + " data=" + toHexString();
        }
    }
}
