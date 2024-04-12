package com.github.manevolent.atlas;

import com.github.manevolent.atlas.connection.ConnectionMode;

import com.github.manevolent.atlas.connection.FlashResult;
import com.github.manevolent.atlas.connection.SessionType;
import com.github.manevolent.atlas.connection.UDSConnection;
import com.github.manevolent.atlas.connection.subaru.Calibrations;
import com.github.manevolent.atlas.connection.subaru.SubaruDIConnection;
import com.github.manevolent.atlas.connection.subaru.SubaruDIPlatform;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.KeyProperty;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.model.crypto.MemoryEncryptionType;
import com.github.manevolent.atlas.model.crypto.SubaruDIMemoryEncryption;
import com.github.manevolent.atlas.model.uds.SecurityAccessProperty;
import com.github.manevolent.atlas.connection.subaru.SubaruDIVirtualECU;

import com.github.manevolent.atlas.protocol.uds.UDSSession;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class SubaruDIFlashTest {

    @Test
    public void testWriteCalibration_Renesas() throws Exception {
        Project project = Project.builder().build();
        SubaruDIVirtualECU ecu = new SubaruDIVirtualECU(SubaruDIPlatform.USDM_2022_WRX_MT);

        project.addProperty(SubaruDIConnection.flashWriteKeyProperty,
                new SecurityAccessProperty(1, ecu.getEngineKey1()));
        project.addProperty(SubaruDIConnection.gatewayKeyProperty,
                new SecurityAccessProperty(7, ecu.getGatewayKey()));
        project.addProperty(SubaruDIMemoryEncryption.keyProperty,
                new KeyProperty(ecu.getFeistelKey()));

        ecu.setProject(project);

        SubaruDIConnection connection = new SubaruDIConnection(ecu::getDeviceProvider);

        Thread thread = ecu.start();
        try (UDSSession session = connection.connect(SessionType.NORMAL)) {
            SubaruDIPlatform platform = (SubaruDIPlatform) connection.identify();

            byte[] testData = new byte[platform.getFlashSize()];

            new Random(0x123412341234123L).nextBytes(testData);
            Calibration calibration = Calibrations.createCalibration("test", testData,
                    platform.getFlashStart(), MemoryEncryptionType.SUBARU_DIT);
            calibration.getSection().setEncryptionType(MemoryEncryptionType.SUBARU_DIT);
            calibration.getSection().setup(project);
            platform.getChecksum(calibration).correct(calibration);

            connection.setProject(project);

            FlashResult result = connection.writeCalibration(platform, calibration, (a, b) -> { /* Ignored */ });
            assertEquals(FlashResult.State.SUCCESS, result.getState());
            assertEquals(testData.length, result.getBytesWritten());
        } finally {
            thread.interrupt();
        }
    }

}
