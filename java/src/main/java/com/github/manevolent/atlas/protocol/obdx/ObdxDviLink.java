package com.github.manevolent.atlas.protocol.obdx;

import java.io.IOException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Adapts a native binary {@link ObdxDviTransport} to {@link VxDiagnostics.Link} so
 * {@link VxDiagnostics} and {@link Ssm2Logger} run directly over binary DVI without ELM327 ASCII
 * framing overhead.
 */
public final class ObdxDviLink implements VxDiagnostics.Link, AutoCloseable {
    private final ObdxDviTransport transport;

    public ObdxDviLink(ObdxDviTransport transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public ObdxDviTransport getTransport() {
        return transport;
    }

    @Override
    public String exchange(String command) throws IOException {
        if (command == null || command.isEmpty()) {
            throw new IOException("Empty diagnostic command.");
        }
        return switch (command) {
            case "ATI" -> transport.connectDviOnly();
            case "ATZ" -> {
                transport.connectDviOnly();
                yield "OK";
            }
            case "ATE0", "ATH1", "ATM0", "ATTP6", "ATAL" -> "OK";
            case "ATSH7E0" -> {
                transport.initializeHscanIsoTp();
                yield "OK";
            }
            default -> {
                byte[] request = HexFormat.of().parseHex(command);
                try {
                    byte[] response = transport.transactIsoTp(
                            CanIsoTpTransport.ECU_TX_ID, CanIsoTpTransport.ECU_RX_ID, request, 3000);
                    yield StiDemo.formatIsoTpFrames(response);
                } catch (ObdxDviTransport.EcuNoResponseException e) {
                    // Match ELM327 semantics for OBD-II Mode 01/09 probes so unsupported PIDs become unavailable.
                    int svc = request.length > 0 ? (request[0] & 0xFF) : 0;
                    if (svc == 0x01 || svc == 0x09) {
                        yield "NO DATA";
                    }
                    throw e;
                }
            }
        };
    }

    @Override
    public void close() {
        transport.close();
    }
}
