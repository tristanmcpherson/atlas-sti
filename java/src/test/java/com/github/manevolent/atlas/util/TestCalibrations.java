package com.github.manevolent.atlas.util;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.MemoryByteOrder;
import com.github.manevolent.atlas.model.MemorySection;
import com.github.manevolent.atlas.model.MemoryType;
import com.github.manevolent.atlas.model.crypto.MemoryEncryptionType;

public final class TestCalibrations {

    public static Calibration createCalibration(byte[] data) {
        return createCalibration(data, 0x00000000);
    }

    public static Calibration createCalibration(byte[] data, long baseAddress) {
        Calibration calibration = new Calibration("Test");
        calibration.setReadonly(false);
        calibration.setSection(MemorySection.builder()
                .withBaseAddress(baseAddress)
                .withLength(data.length)
                .withType(MemoryType.CODE)
                .withEncryptionType(MemoryEncryptionType.NONE)
                .withByteOrder(MemoryByteOrder.LITTLE_ENDIAN)
                .build());
        calibration.updateSource(data);
        return calibration;
    }

}
