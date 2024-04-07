package com.github.manevolent.atlas.connection;

import com.github.manevolent.atlas.BitReader;
import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.model.MemoryParameter;
import com.github.manevolent.atlas.model.Project;
import com.github.manevolent.atlas.protocol.j2534.DeviceNotFoundException;
import com.github.manevolent.atlas.protocol.j2534.J2534Device;
import com.github.manevolent.atlas.protocol.j2534.J2534DeviceDescriptor;
import com.github.manevolent.atlas.protocol.j2534.J2534DeviceProvider;
import com.github.manevolent.atlas.protocol.uds.*;
import com.github.manevolent.atlas.protocol.uds.request.UDSClearDTCInformationRequest;
import com.github.manevolent.atlas.protocol.uds.request.UDSECUResetRequest;
import com.github.manevolent.atlas.protocol.uds.request.UDSReadDTCRequest;
import com.github.manevolent.atlas.protocol.uds.request.UDSReadDataByIDRequest;
import com.github.manevolent.atlas.protocol.uds.response.UDSReadDTCResponse;
import com.github.manevolent.atlas.ui.util.Job;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;

public abstract class UDSConnection extends AbstractConnection<UDSConnectionListener> {
    private final Supplier<J2534DeviceProvider<?>> deviceProvider;
    private final Set<MemoryParameter> parameters = new LinkedHashSet<>();

    private ConnectionMode connectionMode = ConnectionMode.DISCONNECTED;

    private UDSSession session;
    private SessionType sessionType;

    private Project project;

    private KeepAliveThread keepAliveThread ;
    private final Object stateObject = new Object();
    private long lastFrameRead = 0L;
    private long lastFrameSent = 0L;

    private boolean changing;

    public UDSConnection(Supplier<J2534DeviceProvider<?>> deviceProvider) {
        this.deviceProvider = deviceProvider;
    }

    @Override
    public boolean isConnectionModeChanging() {
        return changing;
    }

    @Override
    public boolean isConnected() {
        return session != null && getConnectionMode() != ConnectionMode.DISCONNECTED;
    }

    @Override
    public ConnectionMode getConnectionMode() {
        return connectionMode;
    }

    /**
     * Finds a J2534 device using the system device provider (see: Devices class)
     * @return J2534 device identified by the current configuration.
     */
    protected J2534Device findDevice() throws IOException, TimeoutException, InterruptedException {
        AtomicReference<IOException> ioException = new AtomicReference<>();
        AtomicReference<J2534Device> device = new AtomicReference<>();
        J2534DeviceProvider<?> provider = deviceProvider.get();

        Thread thread = Job.fork(() -> {
            try {
                J2534DeviceDescriptor descriptor = provider.autoselectDevice();
                device.set(descriptor.createDevice(project));
            } catch (DeviceNotFoundException e) {
                ioException.set(new IOException(e));
            } catch (IOException e) {
                ioException.set(e);
            }
        });

        boolean completed = thread.join(Duration.of(3L, ChronoUnit.SECONDS));

        IOException e = ioException.get();
        if (e != null) {
            throw new IOException(e);
        }

        if (!completed) {
            // Do our best by interrupting the thread
            thread.interrupt();
            throw new TimeoutException("Timed out waiting to open a J2534 device" +
                    " using provider " + provider.getClass().getSimpleName() + ".");
        }

        J2534Device d = device.get();
        if (d != null) {
            fireEvent(listener -> listener.onDeviceFound(this, d));
            return d;
        } else {
            throw new NullPointerException("device");
        }
    }

    /**
     * Sets the active project for this connection.
     * @param project project instance.
     */
    public void setProject(Project project) {
        if (this.project != project) {
            fireEvent(listener -> listener.onProjectChanging(this, this.project, project));
            this.project = project;
            fireEvent(listener -> listener.onProjectChanged(this, project));
        }
    }

    /**
     * Gets the project associated with this connection.
     * @return project instance.
     */
    public Project getProject() {
        return project;
    }

    /**
     * Gets the time, in milliseconds, that the last frame was read over the wire.
     * @return time, in milliseconds.
     */
    public long getLastFrameRead() {
        return lastFrameRead;
    }

    /**
     * Gets the time, in milliseconds, that the last frame was sent over the wire.
     * @return time, in milliseconds.
     */
    public long getLastFrameSent() {
        return lastFrameSent;
    }

    protected void setLastFrameRead(long millis) {
        this.lastFrameRead = millis;
    }

    protected void setLastFrameSent(long millis) {
        this.lastFrameSent = millis;
    }

    /**
     * Gets the interval between keep-alive events, and the delay after any frame is sent where a keep-alive will first
     * be sent. This is intended to operate with "tester present" frames in UDS.
     *
     * @return milliseconds.
     */
    public long getKeepAliveInterval() {
        return 1000L;
    }

    /**
     * Gets the maximum amount of time to wait after a keep-alive message has failed to send. Defaults to the result
     * of getKeepAliveInterval().
     * @return wait time, in milliseconds.
     */
    protected long getFailedKeepAlivePause() {
        return getKeepAliveInterval();
    }

    /**
     * Sends a keep-alive message (i.e. tester present) to the receiving endpoint
     *
     * @return
     * @throws IOException      if there is a transport error when sending the keep-alive message
     * @throws TimeoutException if there is a protocol-level timeout sending the keep-alive message
     */
    protected abstract boolean keepAlive() throws IOException, TimeoutException, InterruptedException;

    /**
     * Gets the current UDS session, or creates one if no connection exists.
     * @return UDS session.
     */
    public UDSSession getSession() {
        return session;
    }

    /**
     * Internally sets the connection mode and fires a connection mode event to any listeners.
     * @param mode new mode.
     */
    protected void setConnectionMode(ConnectionMode mode) {
        if (this.connectionMode != mode) {
            ConnectionMode old = this.connectionMode;
            this.connectionMode = mode;
            fireEvent(listener -> listener.onConnectionModeChanged(this, old, mode));
        }
    }

    /**
     * Gets the protocol associated with this connection.
     * @return protocol.
     */
    protected abstract UDSProtocol getProtocol();

    /**
     * Gets the ECU component that will be the destination for routines (memory read, etc.).
     * @return ECU component.
     */
    protected abstract UDSComponent getECUComponent();

    /**
     * Finds if the keep-alive thread should dispatch a keep-alive message by calling the keepAlive() method.
     * @param deadline the current deadline, by which a keep-alive message should be sent.
     * @return true if a keep-alive message should be sent, false otherwise.
     */
    protected boolean shouldSendKeepAlive(long deadline) {
        return System.currentTimeMillis() >= deadline;
    }

    @Override
    public SessionType getSessionType() {
        UDSSession session = getSession();
        return session != null ? sessionType : null;
    }

    @Override
    public void changeConnectionMode(SessionType sessionType, ConnectionMode newMode)
            throws IOException, TimeoutException, InterruptedException {
        ConnectionMode currentMode = connectionMode;
        if (newMode == currentMode) {
            return;
        }

        if (!sessionType.supportsMode(newMode)) {
            throw new UnsupportedEncodingException(sessionType.name() + " does not support " + newMode);
        }

        if (currentMode != ConnectionMode.DISCONNECTED && getSessionType() != sessionType) {
            disconnect();
        }

        synchronized (stateObject) {
            try {
                changing = true;

                if (currentMode == ConnectionMode.DISCONNECTED && session == null) {
                    stateObject.notifyAll();
                    session = connect(sessionType);
                    this.sessionType = sessionType;
                } else if (newMode == ConnectionMode.DISCONNECTED) {
                    if (session != null) {
                        UDSSession session_closed = session;
                        Thread thread = Job.fork(() -> {
                            try {
                                session_closed.close();
                            } catch (IOException e) {
                                throw new RuntimeException(e);
                            }
                        });

                        thread.join(1000L);

                        session = null;
                    }

                    setConnectionMode(newMode);
                    stateObject.notifyAll();
                    return;
                }

                if (!isSpying() || newMode != ConnectionMode.IDLE) {
                    change(newMode);
                }

                setConnectionMode(newMode);

                if (!isSpying() && (keepAliveThread == null || !keepAliveThread.isAlive())) {
                    keepAliveThread = new KeepAliveThread();
                    keepAliveThread.setName("UDS Keep Alive");
                    keepAliveThread.setDaemon(true);
                    keepAliveThread.start();
                }
            } finally {
                changing = false;
            }
        }
    }

    /**
     * Internal method to set the current session.
     * @param session session to set.
     * @throws IOException if there is an issue closing an existing session.
     */
    protected void setSession(UDSSession session) throws IOException {
        UDSSession current = this.session;
        if (current != session) {
            if (current != null) {
                try {
                    current.close();
                } finally {
                    fireEvent(listener -> listener.onSessionClosed(this, current));
                }
            }

            this.session = session;
            if (session != null) {
                fireEvent(listener -> listener.onSessionOpened(this, session));

                session.addListener(new UDSListener() {
                    @Override
                    public void onUDSFrameRead(UDSFrame frame) {
                        setLastFrameRead(System.currentTimeMillis());
                        fireEvent(listener -> listener.onUDSFrameRead(UDSConnection.this, frame));
                    }

                    @Override
                    public void onUDSFrameWrite(UDSFrame frame) {
                        setLastFrameSent(System.currentTimeMillis());
                        fireEvent(listener -> listener.onUDSFrameWrite(UDSConnection.this, frame));
                    }

                    @Override
                    public void onDisconnected(UDSSession session) {
                        try {
                            disconnect();
                        } catch (IOException e) {
                            Log.can().log(Level.WARNING, "Problem disconnecting UDS connection", e);
                        }

                        fireEvent(listener -> listener.onDisconnected(UDSConnection.this));
                    }
                });
            }
        }
    }

    protected abstract UDSSession newSession(SessionType type)
            throws IOException, TimeoutException, InterruptedException;

    @Override
    public final UDSSession connect(SessionType sessionType) throws IOException, TimeoutException, InterruptedException {
        UDSSession session = getSession();
        if (sessionType != this.sessionType) {
            disconnect();
            session = null;
        }

        if (session == null) {
            session = newSession(sessionType);
            setSession(session);

            if (session instanceof AsyncUDSSession asyncUDSSession) {
                asyncUDSSession.start();
            }

            setConnectionMode(ConnectionMode.IDLE);
            this.sessionType = sessionType;
        }

        return session;
    }

    @Override
    public boolean isSpying() {
        return getSessionType() == SessionType.SPY;
    }

    @Override
    public void disconnect() throws IOException {
        if (session != null) {
            session.close();
            session = null;

            sessionType = null;
            setConnectionMode(ConnectionMode.DISCONNECTED);
        }
    }

    /**
     * Called by the UDSConnection class to indicate to a subclass that it should perform vendor-specific routines to
     * change the current connection mode. For example, this is where you should implement security access functionality
     * in order to place the ECU into an authorized session to read/write memory, etc. When this method returns, the
     * ECU should be in the requested session and should be ready to accept related commands (such as reading or
     * writing memory) with no risk of an authorization failure.
     *
     * @param newMode new connection mode that is being requested by the caller to UDSConnection.
     * @throws IOException if there is a protocol-level exception during the session change; session wasn't changed.
     * @throws TimeoutException if there was a timeout calling routines that would place the ECU into the requested
     *                          session; session wasn't changed
     * @throws InterruptedException if an interruption occurred during the session change; session may not have been
     *                              changed.
     */
    protected abstract void change(ConnectionMode newMode) throws IOException, TimeoutException, InterruptedException;

    @Override
    public void clearDTC() throws IOException, TimeoutException {
        try {
            try (var transaction = getSession().request(getECUComponent().getSendAddress(),
                    new UDSClearDTCInformationRequest(new byte[] {
                            (byte)0xFF, (byte)0xFF, (byte)0xFF
                    }))) {
                transaction.join(2000);
            }
        } catch (IOException | TimeoutException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    @Override
    public List<Integer> readDTC() throws IOException, TimeoutException {
        try {
            try (var transaction = getSession().request(getECUComponent().getSendAddress(),
                    new UDSReadDTCRequest(DTC.REPORT_DTC_BY_MASK, DTC.MASK_CONFIRMED))) {
                UDSReadDTCResponse response = transaction.get();

                List<Integer> dtc = new ArrayList<>();;
                BitReader reader = new BitReader(response.getData());
                reader.readByte(); // Skip report type
                reader.readByte(); // Skip availability mask

                while (reader.remainingBytes() >= 4) {
                    dtc.add((int) (reader.read(24) & 0xFFFFFF));
                    reader.readByte(); // Skip the status bit
                }
                return dtc;

            }
        } catch (IOException | TimeoutException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    @Override
    public void resetECU(ECUResetMode mode) throws IOException, TimeoutException {
        try {
            try (var transaction = getSession().request(getECUComponent().getSendAddress(),
                    new UDSECUResetRequest(mode))) {
                transaction.join(5000);
            }
        } catch (IOException | TimeoutException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    @Override
    public byte[] readDID(short did) throws IOException, TimeoutException {
        try {
            try (var transaction = getSession().request(getECUComponent().getSendAddress(),
                    new UDSReadDataByIDRequest(did))) {
                var response = transaction.get();
                return response.getData();
            }
        } catch (IOException | TimeoutException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    /**
     * Internal class to help with issuing KeepAlives to the ECU to ensure any elevated session stays alive.
     */
    private class KeepAliveThread extends Thread {
        @Override
        public void run() {
            synchronized (stateObject) {
                while (getConnectionMode() != ConnectionMode.DISCONNECTED && session != null) {
                    long deadline = getLastFrameSent() + getKeepAliveInterval();
                    if (shouldSendKeepAlive(deadline)) {
                        try {
                            if (!keepAlive()) {
                                stateObject.wait(getKeepAliveInterval());
                            }
                            fireEvent(listener -> listener.onKeepAliveSent(UDSConnection.this));
                        } catch (IOException | TimeoutException e) {
                            Log.can().log(Level.WARNING, "Failed to send keep-alive message", e);
                            fireEvent(listener -> listener.onKeepAliveException(UDSConnection.this, e));

                            try {
                                stateObject.wait(getFailedKeepAlivePause());
                            } catch (InterruptedException ex) {
                                break;
                            }
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                    } else {
                        long toWait = deadline - System.currentTimeMillis();
                        if (toWait > 0L) {
                            try {
                                stateObject.wait(toWait);
                            } catch (InterruptedException e) {
                                break;
                            }
                        }
                    }
                }
            }
        }
    }
}
