package com.github.manevolent.atlas.util;

import com.github.manevolent.atlas.*;
import com.github.manevolent.atlas.connection.subaru.SubaruDIPlatform;
import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.protocol.can.CANArbitrationId;
import com.github.manevolent.atlas.protocol.isotp.ISOTPFrame;
import com.github.manevolent.atlas.protocol.j2534.*;
import com.github.manevolent.atlas.protocol.subaru.SubaruDITComponent;
import com.github.manevolent.atlas.protocol.subaru.SubaruProtocols;
import com.github.manevolent.atlas.protocol.subaru.uds.request.SubaruStatus1Request;
import com.github.manevolent.atlas.protocol.subaru.uds.response.SubaruStatus1Response;
import com.github.manevolent.atlas.protocol.uds.*;
import com.github.manevolent.atlas.protocol.uds.request.UDSDiagSessionControlRequest;
import com.github.manevolent.atlas.protocol.uds.request.UDSDownloadRequest;
import com.github.manevolent.atlas.protocol.uds.request.UDSRoutineControlRequest;
import com.github.manevolent.atlas.protocol.uds.request.UDSSecurityAccessRequest;
import com.github.manevolent.atlas.protocol.uds.response.*;
import com.github.manevolent.atlas.ssm4.AES;

import java.io.IOException;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.logging.Level;

/**
 * A virtual ECU that acts like any typical Renesas-based Subaru DI ECU (2015-2022)
 * Used to run unit tests, so we can be at least somewhat sure we don't brick people's ECUs with bad code
 */
public class SubaruDIVirtualECU implements Runnable {
    private final SubaruDIPlatform platform;
    private final UDSProtocol protocol;
    private final byte[] flash;

    private final byte[] gatewayKey, engineKey1;
    private byte[] gatewaySeed, ecuSeed;

    private final LinkedBlockingDeque<Packet> testerToEcu = new LinkedBlockingDeque<>();
    private final LinkedBlockingDeque<Packet> ecuToTester = new LinkedBlockingDeque<>();

    private boolean running;

    private UDSSessionState ecuSession = new UDSSessionState();
    private UDSSessionState gatewaySession = new UDSSessionState();

    private boolean gatewayUnlocked = false;

    public SubaruDIVirtualECU(SubaruDIPlatform platform) {
        this.platform = platform;
        this.flash = new byte[(int) (platform.getFlashEnd() - platform.getFlashStart())];
        this.protocol = SubaruProtocols.DIT;

        Random random = new Random(1234123412341234L);
        random.nextBytes(this.gatewayKey = new byte[16]);
        random.nextBytes(this.engineKey1 = new byte[16]);
    }

    public byte[] getEngineKey1() {
        return engineKey1;
    }

    public byte[] getGatewayKey() {
        return gatewayKey;
    }

    public SubaruDIPlatform getPlatform() {
        return platform;
    }

    public J2534DeviceProvider<?> getDeviceProvider() {
        return new J2534DeviceProvider<>() {
            @Override
            public void setDefaultDevice(J2534DeviceDescriptor descriptor) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<J2534DeviceDescriptor> getAllDevices() {
                return Collections.singletonList(new DeviceDescriptor());
            }
        };
    }

    public boolean isRunning() {
        return running;
    }

    private UDSFrame readUdsFrame() throws InterruptedException, IOException {
        Packet packet = testerToEcu.take();
        UDSFrame frame = packet.toUDSFrame();
        frame.setAddress(packet.address);
        System.out.println(frame);
        return frame;
    }

    @Override
    public void run() {
        try {
            while (running) {
                try {
                    handle(readUdsFrame());
                } catch (InterruptedException e) {
                    break;
                } catch (IOException e) {
                    Log.can().log(Level.SEVERE, "Problem handling UDS frame", e);
                }
            }
        } finally {
            running = false;
        }
    }

    /**
     * You can think of this like the CAN bus in the vehicle.
     * @param frame frame sent to the gateway via the OBD2 port.
     * @throws IOException if there's a problem handling the message.
     */
    private void handle(UDSFrame frame) throws IOException {
        UDSBody request = frame.getBody();
        if (frame.getAddress() == SubaruDITComponent.ENGINE_1.getSendAddress()) {
            send(handleEngine1(request), SubaruDITComponent.ENGINE_1.getReplyAddress());
        } else if (frame.getAddress() == SubaruDITComponent.ENGINE_2.getSendAddress()) {
            send(handleEngine2(request), SubaruDITComponent.ENGINE_2.getReplyAddress());
        } else if (frame.getAddress() == SubaruDITComponent.CENTRAL_GATEWAY.getSendAddress()) {
            send(handleGateway(request), SubaruDITComponent.CENTRAL_GATEWAY.getReplyAddress());
        } else if (frame.getAddress() == SubaruDITComponent.BROADCAST.getSendAddress()) {
            send(handleGateway(request), SubaruDITComponent.CENTRAL_GATEWAY.getReplyAddress());
            send(handleEngine2(request), SubaruDITComponent.ENGINE_2.getReplyAddress());
            send(handleEngine1(request), SubaruDITComponent.ENGINE_1.getReplyAddress());
        }
    }

    private void send(UDSResponse response, CANArbitrationId replyAddress) throws IOException {
        if (response == null) {
            return;
        }

        UDSFrame frame = new UDSFrame(protocol, response);
        frame.setDirection(UDSFrame.Direction.WRITE);
        frame.setAddress(replyAddress);
        Packet packet = new Packet(replyAddress, BasicFrame.from(frame));
        System.out.println(frame);
        ecuToTester.add(packet);
    }

    private UDSNegativeResponse error(UDSBody request, NegativeResponseCode code) {
        return new UDSNegativeResponse((byte) (protocol.getSid(request.getClass()) & 0xFF), code);
    }

    private UDSResponse handleGateway(UDSBody request) {
        DiagnosticSessionType sessionType = gatewaySession.getSessionType();
        int securityLevel = gatewaySession.getSecurityLevel();

        if (sessionType == DiagnosticSessionType.DEFAULT_SESSION && gatewayUnlocked) {
            gatewayUnlocked = false;
        }

        UDSResponse response = null;

        if (request instanceof UDSDiagSessionControlRequest diagControl) {
            switch (diagControl.getSessionType()) {
                case EXTENDED_SESSION, DEFAULT_SESSION -> {
                    gatewaySession.setSessionType(diagControl.getSessionType());
                    response = new UDSDiagSessionControlResponse(diagControl.getSessionType());
                }
                case PROGRAMMING_SESSION -> {
                    return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
                }
            }
        } else if (request instanceof UDSSecurityAccessRequest securityAccess) {
            if (sessionType != DiagnosticSessionType.EXTENDED_SESSION) {
                return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
            }

            switch (securityAccess.getLevel()) {
                case 7 -> {
                    if (securityLevel == 7) {
                        return new UDSSecurityAccessResponse(7);
                    }

                    byte[] seed = new byte[16];
                    new Random(0x12341234DEADBEEFL).nextBytes(seed);
                    response = new UDSSecurityAccessResponse(7, seed);
                    this.gatewaySeed = seed;
                }
                case 8 -> {
                    byte[] key = securityAccess.getKey();
                    if (Arrays.equals(AES.answer(gatewayKey, gatewaySeed), key)) {
                        gatewaySession.setSecurityLevel(7);
                        response = new UDSSecurityAccessResponse(8);
                    } else {
                        response = error(request, NegativeResponseCode.INVALID_KEY);
                    }
                }
                default -> {
                    return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
                }
            }
        } else if (request instanceof UDSRoutineControlRequest routineControl) {
            // I am not absolutely positive that this is what this routine does, but I am assuming that it is used
            // to unlock access to the various control units in the CAN bus that the OBD2 device doesn't necessarily
            // have direct access to.
            if (sessionType != DiagnosticSessionType.EXTENDED_SESSION || securityLevel != 7) {
                return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
            }

            if (routineControl.getSubFunction() == RoutineControlSubFunction.START_ROUTINE &&
                    routineControl.getRoutineId() == 2) {
                gatewayUnlocked = true;

                response = new UDSRoutineControlResponse(RoutineControlSubFunction.START_ROUTINE.getCode(),
                        2, new byte[1]);
            } else {
                return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED);
            }
        }

        return response;
    }

    private UDSResponse handleEngine1(UDSBody request) throws IOException {
        DiagnosticSessionType sessionType = ecuSession.getSessionType();
        int securityLevel = ecuSession.getSecurityLevel();

        UDSResponse response = null;

        // Any functions below this statement are typically locked by the gateway unless authorization is provided
        if (!gatewayUnlocked) {
            return response;
        }

        if (request instanceof UDSDiagSessionControlRequest diagControl) {
            switch (diagControl.getSessionType()) {
                case EXTENDED_SESSION, DEFAULT_SESSION -> {
                    ecuSession.setSessionType(diagControl.getSessionType());
                }
                case PROGRAMMING_SESSION -> {
                    if (securityLevel != 1) {
                        return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
                    }

                    ecuSession.setSessionType(diagControl.getSessionType());
                }
            }

            response = new UDSDiagSessionControlResponse(diagControl.getSessionType());
        }

        if (request instanceof UDSSecurityAccessRequest securityAccess) {
            if (sessionType != DiagnosticSessionType.EXTENDED_SESSION) {
                return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
            }

            switch (securityAccess.getLevel()) {
                case 1 -> {
                    if (securityLevel != 0) {
                        return new UDSSecurityAccessResponse(1);
                    }

                    byte[] seed = new byte[16];
                    new Random(0x12341234DEADBEEFL).nextBytes(seed);
                    response = new UDSSecurityAccessResponse(1, seed);
                    this.ecuSeed = seed;
                }
                case 2 -> {
                    byte[] key = securityAccess.getKey();
                    if (Arrays.equals(AES.answer(engineKey1, ecuSeed), key)) {
                        ecuSession.setSecurityLevel(1);
                        response = new UDSSecurityAccessResponse(2);
                    } else {
                        response = error(request, NegativeResponseCode.INVALID_KEY);
                    }
                }
                default -> {
                    return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
                }
            }
        } else if (request instanceof UDSRoutineControlRequest routineControl) {
            if (sessionType == DiagnosticSessionType.DEFAULT_SESSION) {
                return null;
            }

            if (((UDSRoutineControlRequest) request).getSubFunction() != RoutineControlSubFunction.START_ROUTINE) {
                return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED);
            }

            if (routineControl.getRoutineId() == 0xFF00) {
                // CLEAR FLASH!
                if (sessionType != DiagnosticSessionType.PROGRAMMING_SESSION) {
                    return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
                }

                BitReader bitReader = new BitReader(routineControl.getData());
                long len1 = bitReader.read(4);
                long len2 = bitReader.read(4);
                long addr = bitReader.readInt() & 0xFFFFFFFFL;
                long sz = bitReader.readInt() & 0xFFFFFFFFL;

                if (len1 != 4) {
                    return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
                } else if (len2 != 4) {
                    return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
                } else if (addr != platform.getFlashStart()) {
                    return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
                } else if (sz != platform.getFlashSize()) {
                    return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
                }

                // The ECU normally takes time to do this, so wait about 5 seconds and reproduce the NRC too
                for (int i = 0; i < 5; i ++) {
                    try {
                        Thread.sleep(1000L);
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }

                    try {
                        send(error(request, NegativeResponseCode.RESPONSE_PENDING),
                                SubaruDITComponent.ENGINE_1.getReplyAddress());
                        ecuSession.testerPresent();
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }

                response = new UDSRoutineControlResponse(routineControl.getControlFunctionId(),
                        routineControl.getRoutineId(), new byte[0]);
            } else if (routineControl.getRoutineId() == 0xFF01) {
                // Check flash
                if (sessionType != DiagnosticSessionType.PROGRAMMING_SESSION) {
                    return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
                }

                Calibration calibration = TestCalibrations.createCalibration(flash);
                int code;
                try {
                    code = platform.getChecksum(calibration).validate(calibration) ? 1 : 0;
                } catch (IOException e) {
                    Log.can().log(Level.WARNING, "Problem validating flash", e);
                    code = 0;
                }

                response = new UDSRoutineControlResponse(routineControl.getControlFunctionId(),
                        routineControl.getRoutineId(), new byte[] { (byte) code });
            } else {
                return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED);
            }
        } else if (request instanceof UDSDownloadRequest downloadRequest) {
            if (sessionType != DiagnosticSessionType.PROGRAMMING_SESSION) {
                return error(request, NegativeResponseCode.SERVICE_NOT_SUPPORTED_IN_SESSION);
            }

            if (downloadRequest.getDataCompression() != 0) {
                return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
            } else if (downloadRequest.getDataEncryption() != 4) {
                return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
            } else if (downloadRequest.getMemorySizeBytes() != 4) {
                return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
            } else if (downloadRequest.getMemoryAddressBytes() != 4) {
                return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
            } else if (downloadRequest.getMemoryAddress() != platform.getFlashStart()) {
                return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
            } else if (downloadRequest.getMemorySize() != platform.getFlashSize()) {
                return error(request, NegativeResponseCode.INVALID_MESSAGE_LEN_OR_FORMAT);
            }

            int bufferSize = 256;
            int overhead = 6;
            return new UDSDownloadResponse(4, bufferSize + overhead);
        }

        return response;
    }

    private UDSResponse handleEngine2(UDSBody request) {
        UDSResponse response = null;

        if (request instanceof SubaruStatus1Request status1Request) {
            switch (status1Request.getCodes()[0]) {
                case 0x00: // Get vehicle
                    int calibrationId = platform.getCalibrationId();
                    ByteBuffer buffer = ByteBuffer.allocate(4);
                    buffer.asIntBuffer().put(calibrationId);
                    response = new SubaruStatus1Response(0x00, buffer.array());
                    break;
                case 0x0C: // Ping
                    response = new SubaruStatus1Response(0x0C, new byte[2]);
                    break;
            }
        }

        return response;
    }

    public Thread start() {
        Thread thread = new Thread(this, getClass().getSimpleName());
        thread.setDaemon(true);

        running = true;
        thread.start();

        return thread;
    }

    private class UDSSessionState {
        private DiagnosticSessionType sessionType = DiagnosticSessionType.DEFAULT_SESSION;
        private long testerLastSeen = System.currentTimeMillis();
        private int securityLevel = 0;

        public DiagnosticSessionType getSessionType() {
            if (System.currentTimeMillis() - testerLastSeen >= 1000L) {
                setSessionType(DiagnosticSessionType.DEFAULT_SESSION);
                setSecurityLevel(0);
            }

            return sessionType;
        }

        public void setSessionType(DiagnosticSessionType sessionType) {
            this.sessionType = sessionType;
            testerPresent();
        }

        public long getTesterLastSeen() {
            return testerLastSeen;
        }

        public void setTesterLastSeen(long testerLastSeen) {
            this.testerLastSeen = testerLastSeen;
        }

        public void testerPresent() {
            this.testerLastSeen = System.currentTimeMillis();
        }

        public int getSecurityLevel() {
            return securityLevel;
        }

        public void setSecurityLevel(int securityLevel) {
            this.securityLevel = securityLevel;
        }
    }

    private class Packet {
        private final Address address;
        private final BasicFrame frame;

        private Packet(Address address, BasicFrame frame) {
            this.address = address;
            this.frame = frame;
        }

        public ISOTPFrame toISOTPFrame() {
            return new ISOTPFrame(address, frame.getData());
        }

        public UDSFrame toUDSFrame() throws IOException {
            return UDSFrameReader.convert(protocol, frame);
        }
    }

    public class VirtualISOTPDevice implements ISOTPDevice, FrameReader<ISOTPFrame>, FrameWriter<BasicFrame> {
        @Override
        public FrameReader<ISOTPFrame> reader() {
            return this;
        }

        @Override
        public FrameWriter<BasicFrame> writer() {
            return this;
        }

        @Override
        public void close() throws Exception {

        }

        /**
         * Called when the client-side wants to read a frame from the virtual ECU. This is a blocking method.
         * @return ISOTPFrame to return to the caller.
         * @throws IOException if there is an exception reading a frame
         */
        @Override
        public ISOTPFrame read() throws IOException {
            Packet packet;
            try {
                packet = ecuToTester.take();
            } catch (InterruptedException e) {
                throw new IOException(e);
            }

            return packet.toISOTPFrame();
        }

        @Override
        public void write(Address address, BasicFrame frame) throws IOException {
            testerToEcu.add(new Packet(address, frame));
        }
    }

    public class VirtualJ2534Device implements J2534Device {
        @Override
        public CANDevice openCAN(CANFilter... filters) throws IOException {
            throw new UnsupportedOperationException();
        }

        @Override
        public ISOTPDevice openISOTOP(ISOTPFilter... filters) throws IOException {
            return new VirtualISOTPDevice();
        }
    }

    public class DeviceDescriptor implements J2534DeviceDescriptor {
        @Override
        public J2534Device createDevice() throws IOException {
            return new VirtualJ2534Device();
        }
    }
}
