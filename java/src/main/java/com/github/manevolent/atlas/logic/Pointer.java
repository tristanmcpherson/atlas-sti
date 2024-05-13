package com.github.manevolent.atlas.logic;

import com.github.manevolent.atlas.model.*;

import java.io.IOException;

public class Pointer {
    private final long address;
    private final int size;

    public Pointer(long address, int size) {
        this.address = address;
        this.size = size;
    }

    public long getAddress() {
        return address;
    }

    public int getSize() {
        return size;
    }

    public MemoryAddress toAddress(MemorySection section, Variant variant) {
        return new MemoryAddress(section, variant, address);
    }

    public MemoryAddress toAddress(Calibration calibration) {
        return new MemoryAddress(calibration.getSection(), calibration.getVariant(), address);
    }

    public byte[] read(Calibration calibration) throws IOException {
        byte[] buffer = new byte[size];
        return read(calibration, buffer, 0);
    }

    public byte[] read(Calibration calibration, byte[] buffer, int offs) throws IOException {
        calibration.read(buffer, address, offs, buffer.length);
        return buffer;
    }

    @Override
    public String toString() {
        return "0x" + Integer.toHexString((int) address).toUpperCase();
    }
}
