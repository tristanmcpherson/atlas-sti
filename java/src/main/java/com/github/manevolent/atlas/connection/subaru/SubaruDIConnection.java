package com.github.manevolent.atlas.connection.subaru;

import com.github.manevolent.atlas.BitWriter;
import com.github.manevolent.atlas.connection.*;
import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.model.uds.SecurityAccessProperty;
import com.github.manevolent.atlas.protocol.isotp.ISOTPFrameReader;
import com.github.manevolent.atlas.protocol.isotp.ISOTPSpyDevice;
import com.github.manevolent.atlas.protocol.j2534.ISOTPDevice;
import com.github.manevolent.atlas.protocol.j2534.J2534Device;
import com.github.manevolent.atlas.protocol.j2534.J2534DeviceProvider;
import com.github.manevolent.atlas.protocol.subaru.SubaruProtocols;
import com.github.manevolent.atlas.protocol.subaru.SubaruSecurityAccessCommandAES;
import com.github.manevolent.atlas.protocol.subaru.uds.request.SubaruStatus1Request;
import com.github.manevolent.atlas.protocol.uds.*;
import com.github.manevolent.atlas.protocol.uds.request.*;
import com.github.manevolent.atlas.protocol.uds.response.UDSReadDataByIDResponse;
import com.github.manevolent.atlas.protocol.uds.response.UDSReadMemoryByAddressResponse;
import com.github.manevolent.atlas.protocol.uds.response.UDSRoutineControlResponse;
import com.github.manevolent.atlas.ssm4.Crypto;
import com.google.common.collect.Sets;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

import static com.github.manevolent.atlas.protocol.subaru.SubaruDITComponent.*;
import static com.github.manevolent.atlas.protocol.subaru.SubaruDITComponent.CENTRAL_GATEWAY;

public class SubaruDIConnection extends UDSConnection {
    private static final String securityAccessPropertyFormat = "subaru.dit.securityaccess.%s";
    private static final String gatewayKeyProperty = String.format(securityAccessPropertyFormat, "gateway");
    private static final String memoryReadKeyProperty = String.format(securityAccessPropertyFormat, "memory_read");
    private static final String memoryWriteKeyProperty = String.format(securityAccessPropertyFormat, "memory_write");
    private static final String flashWriteKeyProperty = String.format(securityAccessPropertyFormat, "flash_write");
    private static final String datalogKeyProperty = String.format(securityAccessPropertyFormat, "datalog");

    private static final Set<ConnectionFeature> supportedFeatures = Collections.unmodifiableSet(
            Sets.newHashSet(Arrays.asList(ConnectionFeature.DATALOG, ConnectionFeature.READ_MEMORY)));

    private static final UDSProtocol protocol = SubaruProtocols.DIT;

    /**
     * ECU orders things in non-native order
     * @param array array to reverse
     */
    private static void reverse(byte[] array) {
        for (int i = 0; i < array.length / 2; i++) {
            byte temp = array[i];
            array[i] = array[array.length - 1 - i];
            array[array.length - 1 - i] = temp;
        }
    }

    private static final int DEFAULT_DID = 0xF300;
    private final Set<MemoryParameter> activeParameters = new LinkedHashSet<>();

    private final int did;

    public SubaruDIConnection(J2534DeviceProvider<?> provider) {
        super(provider);
        did = DEFAULT_DID;
    }

    @Override
    protected UDSComponent getECUComponent() {
        return ENGINE_1;
    }

    @Override
    public UDSSession newSession(SessionType type) throws IOException, TimeoutException, InterruptedException {
        J2534Device device = findDevice();
        if (device == null) {
            throw new NullPointerException("No J2534 device found");
        }

        AsyncUDSSession session;

        if (type == SessionType.NORMAL) {
            ISOTPDevice isotpDevice = device.openISOTOP(ENGINE_1, ENGINE_2, BODY_CONTROL, CENTRAL_GATEWAY);
            session = new AsyncUDSSession(isotpDevice, protocol);
        } else if (type == SessionType.SPY) {
            ISOTPFrameReader isotpReader = new ISOTPFrameReader(device.openCAN().reader());
            ISOTPSpyDevice spyDevice = new ISOTPSpyDevice(isotpReader);
            session = new AsyncUDSSession(spyDevice, protocol);
        } else {
            throw new UnsupportedEncodingException();
        }

        return session;
    }

    @Override
    public int getMaximumReadSize() {
        return 0x32;
    }

    @Override
    public byte[] readMemory(MemoryAddress address, int length)
            throws IOException, TimeoutException, InterruptedException {
        long offset = address.getOffset();
        int maxReadSize = getMaximumReadSize();

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        BitWriter bitWriter = new BitWriter(baos);
        bitWriter.write(0x14);
        bitWriter.writeInt((int) (offset & 0xFFFFFFFFL));
        bitWriter.write((byte) Math.min(0xFF, length));

        AsyncUDSSession session = (AsyncUDSSession) getSession();
        try (UDSTransaction<UDSReadMemoryByAddressRequest, UDSReadMemoryByAddressResponse>
                     transaction = session.request(getECUComponent().getSendAddress(),
                new UDSReadMemoryByAddressRequest(4, offset, 1, length))) {
            byte[] data = transaction.get().getData();
            reverse(data);
            return data;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    @Override
    public Platform readPlatform() {
        return null;
    }

    @Override
    public FlashResult writeCalibration(Platform platform, Calibration calibration) throws FlashException {
        if (!(platform instanceof SubaruDIPlatform diPlatform)) {
            throw new FlashException(FlashResult.State.PREVENTED, "Platform is not a Subaru Direct Injection platform");
        }

        AsyncUDSSession session;
        try {
            session = (AsyncUDSSession) getSession();
        } catch (Exception e) {
            throw new FlashException(FlashResult.State.PREVENTED, "Failed to obtain active session", e);
        }

        if (getConnectionMode() != ConnectionMode.FLASH_ROM) {
            throw new FlashException(FlashResult.State.PREVENTED, "Not in programming session");
        }

        if (calibration.getSection().getBaseAddress() != diPlatform.getFlashStart()) {
            throw new FlashException(FlashResult.State.PREVENTED, "Calibration does not start at memory address " +
                    Integer.toHexString((int) diPlatform.getFlashStart()) + ".");
        } else if (calibration.getSection().getEndAddress() != diPlatform.getFlashEnd()) {
            throw new FlashException(FlashResult.State.PREVENTED, "Calibration does not end at memory address " +
                    Integer.toHexString((int) diPlatform.getFlashEnd()) + ".");
        }

        Checksum checksum = platform.getChecksum(calibration);
        try {
            if (!checksum.validate(calibration)) {
                throw new FlashException(FlashResult.State.PREVENTED, "Calibration checksum is invalid.");
            }
        } catch (IOException e) {
            throw new FlashException(FlashResult.State.PREVENTED, "Calibration checksum calculation failed.", e);
        }

        try {
            session.request(BROADCAST.getSendAddress(), new UDSTesterPresentRequest(new byte[]{(byte) 0x80}));
        } catch (Exception ex) {
            throw new FlashException(FlashResult.State.PREVENTED, "Tester present failed", ex);
        }

        // Clear flash
        UDSRoutineControlResponse response;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(1 + 4 + 4);
            BitWriter fieldWriter = new BitWriter(baos);
            fieldWriter.writeNibble((byte) 4);
            fieldWriter.writeNibble((byte) 4);
            fieldWriter.writeInt(diPlatform.getFlashStart());
            fieldWriter.writeInt(diPlatform.getFlashEnd());

            session.request(
                    ENGINE_1,
                    new UDSRoutineControlRequest(
                            RoutineControlSubFunction.START_ROUTINE.getCode(),
                            0xFF00,
                            baos.toByteArray()
                    ),
                    60_000
            );
        } catch (IOException e) {
            throw new FlashException(FlashResult.State.CRITICAL_FAILURE, "Clear flash failed");
        } catch (TimeoutException e) {
            throw new FlashException(FlashResult.State.CRITICAL_FAILURE, "Clear flash timed out");
        } catch (InterruptedException e) {
            throw new FlashException(FlashResult.State.CRITICAL_FAILURE, "Interrupted during flash clear", e);
        }

        try {
            session.request(BROADCAST.getSendAddress(), new UDSTesterPresentRequest(new byte[]{(byte) 0x80}));
        } catch (Exception ex) {
            throw new FlashException(FlashResult.State.PREVENTED, "Tester present failed", ex);
        }

        return null;
    }

    @Override
    protected void change(ConnectionMode newMode) throws IOException, TimeoutException, InterruptedException {
        if (newMode == ConnectionMode.DISCONNECTED) {
            setSession(null);
            return;
        }

        Project project = getProject();
        if (project == null) {
            throw new IllegalStateException("Project is not set");
        }

        AsyncUDSSession session = (AsyncUDSSession) getSession();

        // Ping the system to ensure we are connected
        session.request(
                ENGINE_2,
                new SubaruStatus1Request(0x0C)
        );

        // Change the ECU into a default session
        session.request(
                ENGINE_1,
                new UDSDiagSessionControlRequest(DiagnosticSessionType.DEFAULT_SESSION)
        );

        if (newMode == ConnectionMode.IDLE) {
            // If we're idle, exit now
            return;
        }

        // Select AES key for the gateway
        SecurityAccessProperty cgwAccessProperty;
        cgwAccessProperty = project.getProperty(gatewayKeyProperty, SecurityAccessProperty.class);

        // Set AES key for the ECU
        String propertyName;
        switch (newMode) {
            case READ_MEMORY -> propertyName = memoryReadKeyProperty;
            case WRITE_MEMORY -> propertyName = memoryWriteKeyProperty;
            case FLASH_ROM -> propertyName = flashWriteKeyProperty;
            case DATALOG -> propertyName = datalogKeyProperty;
            default -> throw new UnsupportedOperationException(newMode.name());
        }
        SecurityAccessProperty engineAccessProperty;
        engineAccessProperty = project.getProperty(propertyName, SecurityAccessProperty.class);
        if (engineAccessProperty == null) {
            throw new IllegalArgumentException("Missing security access property for " + newMode);
        }

        // Optionally authorize with the CGW if a key is present
        if (cgwAccessProperty != null) {
            session.request(
                    CENTRAL_GATEWAY,
                    new UDSDiagSessionControlRequest(DiagnosticSessionType.EXTENDED_SESSION)
            );

            // Use the CGW AES key
            new SubaruSecurityAccessCommandAES(
                    cgwAccessProperty.getLevel(),
                    CENTRAL_GATEWAY,
                    cgwAccessProperty.getKey()
            ).execute(session);

            // Instruct CGW to allow communication to ECU
            session.request(
                    CENTRAL_GATEWAY,
                    new UDSRoutineControlRequest(RoutineControlSubFunction.START_ROUTINE, 0x2, new byte[]{0x00})
            );
        }

        // Enter an extended session with the ECU
        session.request(
                ENGINE_1,
                new UDSDiagSessionControlRequest(DiagnosticSessionType.EXTENDED_SESSION)
        );

        // Use the engine AES key
        new SubaruSecurityAccessCommandAES(
                engineAccessProperty.getLevel(),
                ENGINE_1,
                engineAccessProperty.getKey()
        ).execute(session);

        keepAlive();

        // If we need to enter a programming session...
        if (newMode == ConnectionMode.FLASH_ROM) {
            session.request(
                    ENGINE_1,
                    new UDSDiagSessionControlRequest(DiagnosticSessionType.PROGRAMMING_SESSION)
            );
        }
    }

    @Override
    protected void keepAlive() throws IOException, TimeoutException, InterruptedException {
        if (getConnectionMode() == ConnectionMode.IDLE) {
            // This doesn't need tester present
            return;
        }

        getSession().request(BROADCAST.getSendAddress(), new UDSTesterPresentRequest(new byte[] { (byte) 0x80 }));
    }

    @Override
    protected UDSProtocol getProtocol() {
        return SubaruProtocols.DIT;
    }

    @Override
    public ConnectionType getType() {
        return ConnectionType.SUBARU_DI;
    }

    @Override
    public Set<ConnectionFeature> getFeatures() {
        return supportedFeatures;
    }

    @Override
    public MemoryFrame readFrame(Collection<MemoryParameter> parameters) {
        if (parameters.isEmpty()) {
            return null;
        }

        boolean changed = parameters.size() != activeParameters.size() ||
                parameters.stream().anyMatch(x -> !activeParameters.contains(x)) ||
                activeParameters.stream().anyMatch(x -> !parameters.contains(x));

        if (changed) {
            // Delete any prior DID
            try (var transaction = getSession().request(ENGINE_1.getSendAddress(),
                    new UDSDefineDataIdentifierRequest(0x3, did))) {
                // Do nothing
                transaction.get();
            } catch (Exception e) {
                // Ignore
                Log.can().log(Level.FINE, "Problem deleting prior DIDs", e);
            }

            ByteBuffer buffer = ByteBuffer.allocate(1 + (parameters.size() * 5));

            // Length and data length
            // 0x1 - data length, length (i.e. 0xFF = 255 bytes at address)
            // 0x4 - address length (i.e. 32 bit memory address / 0xFFFFFFFF)
            buffer.put((byte) 0x14);

            // Watch out - the order switches here from data length and memory to vice versa:
            for (MemoryParameter parameter : parameters) {
                buffer.putInt((int) (parameter.getAddress().getOffset() & 0xFFFFFFFFL));
                buffer.put((byte) (parameter.getScale().getFormat().getSize() & 0xFF));
            }

            // Set up new DID
            try (var transaction = getSession().request(ENGINE_1.getSendAddress(), new UDSDefineDataIdentifierRequest(
                    0x2, did, buffer.array()))) {
                // Do nothing
                transaction.get();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }

            // Ensure the order is preserved
            this.activeParameters.clear();
            this.activeParameters.addAll(new LinkedHashSet<>(parameters));
        }

        try (UDSTransaction<UDSReadDataByIDRequest, UDSReadDataByIDResponse> transaction =
                     getSession().request(ENGINE_1.getSendAddress(), new UDSReadDataByIDRequest(did))) {
            UDSReadDataByIDResponse response = transaction.get();

            MemoryFrame frame = new MemoryFrame();

            ByteArrayInputStream bais = new ByteArrayInputStream(response.getData());

            for (MemoryParameter parameter : activeParameters) {
                byte[] data = parameter.newBuffer();
                int read = bais.read(data);
                if (read != data.length) {
                    throw new EOFException("Unexpected end of data: " + read + " != " + data.length);
                }
                reverse(data);
                frame.setData(parameter, data);
            }

            return frame;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static class Factory implements ConnectionFactory {
        @Override
        public Connection createConnection(J2534DeviceProvider<?> deviceProvider) {
            return new SubaruDIConnection(deviceProvider);
        }

        @Override
        public List<PropertyDefinition> getPropertyDefinitions() {
            return Arrays.asList(
                    new PropertyDefinition(true, gatewayKeyProperty,
                            "Gateway Access Key",
                            "The security access configuration for disarming the central gateway module",
                            SecurityAccessProperty.class),
                    new PropertyDefinition(true, memoryReadKeyProperty,
                            "Memory Read Key",
                            "The security access configuration for placing the ECU into memory read mode",
                            SecurityAccessProperty.class),
                    new PropertyDefinition(true, memoryWriteKeyProperty,
                            "Memory Write Key",
                            "The security access configuration for placing the ECU into memory write mode",
                            SecurityAccessProperty.class),
                    new PropertyDefinition(true, flashWriteKeyProperty,
                            "Flash Write Key",
                            "The security access configuration for placing the ECU into programming mode",
                            SecurityAccessProperty.class),
                    new PropertyDefinition(true, datalogKeyProperty,
                            "Datalog Key",
                            "The security access configuration for placing the ECU into a datalog session",
                            SecurityAccessProperty.class)
            );
        }

        @Override
        public Set<ConnectionFeature> getSupportedFeatures() {
            return supportedFeatures;
        }
    }
}
