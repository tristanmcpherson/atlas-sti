package com.github.manevolent.atlas.protocol.obdx;

import java.io.IOException;

/**
 * Read-only CAN ISO-TP (ISO 15765-2) transport over an OBD-II / J2534-style adapter.
 *
 * <p>Implementations handle CAN framing, ISO-TP segmentation/reassembly, and flow control,
 * returning the reassembled diagnostic payload from {@code rxId}.
 */
public interface CanIsoTpTransport extends AutoCloseable {
    int ECU_TX_ID = 0x7E0;
    int ECU_RX_ID = 0x7E8;

    /** Adapter identification string (for display in UI/logs). */
    String adapterIdentity();

    /** Battery / DLC supply voltage in volts, or {@code Double.NaN} if unavailable. */
    default double readDlcVoltage() throws IOException {
        return Double.NaN;
    }

    /**
     * Transmits an ISO-TP payload to {@code txId} and waits for the reassembled response from {@code rxId}.
     * Implementations enforce a strict read-only service allowlist.
     */
    byte[] transactIsoTp(int txId, int rxId, byte[] requestPayload, int timeoutMs) throws IOException;

    @Override
    void close();
}
