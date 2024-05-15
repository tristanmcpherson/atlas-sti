package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.Frame;
import com.github.manevolent.atlas.logic.Pointer;
import com.github.manevolent.atlas.model.Calibration;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

public class SubaruDITableStructureA extends AbstractSubaruDITableStructure {
    public  SubaruDITableStructureA(Calibration calibration, Pointer base) {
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
        long headerBase = getBase().getAddress();
        if (calibration.getLength() + calibration.getBaseAddress() <= headerBase + headerSize) {
            throw new EOFException();
        } else if (calibration.getBaseAddress() > headerBase) {
            throw new EOFException();
        }

        byte[] header = calibration.read(getBase().getAddress(), headerSize);
        int a = header[0] & 0xFF;
        int b = header[1] & 0xFF;
        int c = header[2] & 0xFF;
        int d = header[3] & 0xFF;

        if (a == 0) {
            throw new IllegalArgumentException("Invalid header: " + Frame.toHexString(header));
        }

        int dimensions = 0;
        Pointer xPointer = null;
        Pointer yPointer = null;
        Pointer zPointer = null;
        Pointer dataPointer = null;

        if (b > 1 && c == 0 && d == 0) {
            if (a > 1) {
                dimensions = 2;
                byte[] body = calibration.read(getBase().getAddress() + headerSize, 3 * 4);
                IntBuffer intBuffer = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
                yPointer = new Pointer(intBuffer.get(), a);
                xPointer = new Pointer(intBuffer.get(), b);
                dataPointer = new Pointer(intBuffer.get(), a * b);

                if (xPointer.getAddress() == dataPointer.getAddress() ||
                    yPointer.getAddress() == dataPointer.getAddress() ||
                    xPointer.getAddress() == yPointer.getAddress()) {
                    dimensions = 0;
                }
            }
        } else if (a > 1 && b == 0 && c == 0 && d == 0) {
            dimensions = 1;
            byte[] body = calibration.read(getBase().getAddress() + headerSize, 2 * 4);
            IntBuffer intBuffer = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            xPointer = new Pointer(intBuffer.get(), a);
            dataPointer = new Pointer(intBuffer.get(), a);

            if (xPointer.getAddress() == dataPointer.getAddress()) {
                dimensions = 0;
            }
        }

        if (dimensions == 0) {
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

        if (yPointer != null && !getCalibration().getSection().intersects(yPointer.getAddress(), 4)) {
            throw new IllegalArgumentException("Invalid table 0x" + Integer.toHexString((int)getBase().getAddress())
                    + ": y axis is out of bounds: 0x" + Integer.toHexString((int) yPointer.getAddress()));
        }

        if (zPointer != null && !getCalibration().getSection().intersects(zPointer.getAddress(), 4)) {
            throw new IllegalArgumentException("Invalid table 0x" + Integer.toHexString((int)getBase().getAddress())
                    + ": z axis is out of bounds: 0x" + Integer.toHexString((int) zPointer.getAddress()));
        }

        return new Header(dimensions, xPointer, yPointer, zPointer, dataPointer);
    }
}
