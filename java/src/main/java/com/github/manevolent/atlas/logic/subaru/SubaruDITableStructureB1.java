package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.Frame;
import com.github.manevolent.atlas.logic.Pointer;
import com.github.manevolent.atlas.model.Calibration;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

public class SubaruDITableStructureB1 extends AbstractSubaruDITableStructure {
    public SubaruDITableStructureB1(Calibration calibration, Pointer base) {
        super(calibration, base);
    }

    @Override
    public Pointer getRoot() throws IOException {
        return getBase();
    }

    /**
     * Read the table's header
     * @return header instance
     * @throws IOException if there is a problem reading this table
     */
    @Override
    protected Header readHeader() throws IOException {
        Calibration calibration = getCalibration();

        int headerSize = 4;
        long headerBase = getBase().getAddress() + 8;
        if (calibration.getLength() + calibration.getBaseAddress() <= headerBase + headerSize) {
            throw new EOFException();
        }

        byte[] header = calibration.read(headerBase, headerSize);
        int a = header[0] & 0xFF;
        int b = header[1] & 0xFF;
        int c = header[2] & 0xFF;
        int d = header[3] & 0xFF;

        if (a == 0) {
            throw new IllegalArgumentException("Invalid header: " + Frame.toHexString(header));
        }

        Pointer xPointer;
        Pointer dataPointer;

        if (a > 1 && b == 0 && c == 0 && d == 0) {
            int pointerArraySize = 2 * 4;
            byte[] body = calibration.read(getBase().getAddress(), pointerArraySize);
            IntBuffer intBuffer = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            xPointer = new Pointer(intBuffer.get(), a);
            dataPointer = new Pointer(intBuffer.get(), a);

            if (xPointer.getAddress() == dataPointer.getAddress()) {
                throw new IllegalArgumentException(xPointer.getAddress() + " == " + dataPointer.getAddress());
            }
        } else {
            throw new IllegalArgumentException("Invalid header: " + Frame.toHexString(header));
        }

        if (!getCalibration().getSection().intersects(dataPointer.getAddress(), 4)) {
            throw new IllegalArgumentException("Invalid table 0x" + Integer.toHexString((int)getBase().getAddress())
                    + ": data axis is out of bounds: 0x" + Integer.toHexString((int) dataPointer.getAddress()));
        }

        if (!getCalibration().getSection().intersects(xPointer.getAddress(), 4)) {
            throw new IllegalArgumentException("Invalid table 0x" + Integer.toHexString((int)getBase().getAddress())
                    + ": x axis is out of bounds: 0x" + Integer.toHexString((int) xPointer.getAddress()));
        }

        return new Header(1, xPointer, null, null, dataPointer);
    }
}
