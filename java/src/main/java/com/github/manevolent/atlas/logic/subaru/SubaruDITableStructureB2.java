package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.Frame;
import com.github.manevolent.atlas.logic.Pointer;
import com.github.manevolent.atlas.model.Calibration;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

public class SubaruDITableStructureB2 extends AbstractSubaruDITableStructure {
    public SubaruDITableStructureB2(Calibration calibration, Pointer base) {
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
        long headerBase = getBase().getAddress() + 12;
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
        Pointer yPointer;
        Pointer dataPointer;

        if (a > 1 && b > 1 && c == 0 && d == 0) {
            int pointerArraySize = 3 * 4;
            byte[] body = calibration.read(getBase().getAddress(), pointerArraySize);
            IntBuffer intBuffer = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            dataPointer = new Pointer(intBuffer.get(), a * b);
            xPointer = new Pointer(intBuffer.get(), a);
            yPointer = new Pointer(intBuffer.get(), b);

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

        if (!getCalibration().getSection().intersects(yPointer.getAddress(), 4)) {
            throw new IllegalArgumentException("Invalid table 0x" + Integer.toHexString((int)getBase().getAddress())
                    + ": y axis is out of bounds: 0x" + Integer.toHexString((int) yPointer.getAddress()));
        }


        return new Header(2, xPointer, yPointer, null, dataPointer);
    }
}
