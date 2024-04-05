package com.github.manevolent.atlas.protocol.isotp;

import com.github.manevolent.atlas.Addressed;
import com.github.manevolent.atlas.Frame;
import com.github.manevolent.atlas.protocol.can.CANArbitrationId;

public class ISOTPFrame implements Frame, Addressed {
    private final CANArbitrationId address;
    private final byte[] reassembled;

    public ISOTPFrame(CANArbitrationId address, byte[] reassembled) {
        this.address = address;
        this.reassembled = reassembled;
    }

    @Override
    public byte[] getData() {
        return reassembled;
    }

    @Override
    public String toString() {
        return toHexString();
    }

    @Override
    public CANArbitrationId getAddress() {
        return address;
    }
}
