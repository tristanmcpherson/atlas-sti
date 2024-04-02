package com.github.manevolent.atlas;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.MemoryByteOrder;
import com.github.manevolent.atlas.model.MemorySection;
import com.github.manevolent.atlas.model.MemoryType;
import com.github.manevolent.atlas.model.crypto.MemoryEncryptionType;
import com.github.manevolent.atlas.model.crypto.SubaruDIChecksum;
import com.github.manevolent.atlas.ssm4.Crypto;
import org.checkerframework.checker.units.qual.C;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SubaruDIChecksumTest {

    private static Calibration createCalibration(byte[] data) {
        Calibration calibration = new Calibration("Test");
        calibration.setReadonly(false);
        calibration.setSection(MemorySection.builder()
                .withBaseAddress(0x00000000)
                .withLength(data.length)
                .withType(MemoryType.CODE)
                .withEncryptionType(MemoryEncryptionType.NONE)
                .withByteOrder(MemoryByteOrder.LITTLE_ENDIAN)
                .build());
        calibration.updateSource(data);
        return calibration;
    }

    @Test
    public void testChecksum() throws IOException {
        byte[] data = Crypto.toByteArray("FFAEB039BEEF0283AAFABCDEF01234567890");
        Calibration badCalibration = createCalibration(data);
        for (int i = 0; i <= 0xFFFF; i ++) {
            data[0] = (byte)((i >> 8) & 0xFF);
            data[1] = (byte)(i & 0xFF);

            SubaruDIChecksum checksum = new SubaruDIChecksum(0x2);
            assertFalse(checksum.validate(badCalibration));
            checksum.correct(badCalibration);
            assertTrue(checksum.validate(badCalibration));
        }
    }

}
