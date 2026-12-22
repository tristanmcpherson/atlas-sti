package com.github.manevolent.atlas.protocol.obdx;

import java.io.IOException;

/** Synthetic, engine-off ELM transcript. This implementation owns no serial device. */
public final class StiDemo implements VxDiagnostics.Link {
    @Override
    public String exchange(String command) throws IOException {
        return switch (command) {
            case "ATZ", "ATE0", "ATH1", "ATM0", "ATTP6", "ATSH7E0" -> "OK";
            case "ATI" -> "OBDX Pro VX simulation";
            case "0904" -> "7E8 10 13 49 04 01 41 45 35\r7E8 21 52 32 30 30 56 00 00\r7E8 22 00 00 00 00 00 00 00";
            case "010C" -> "7E8 04 41 0C 00 00";
            case "0105" -> "7E8 03 41 05 3D";
            case "010F" -> "7E8 03 41 0F 3C";
            case "010B" -> "7E8 03 41 0B 64";
            case "0110" -> "7E8 04 41 10 00 00";
            case "0111" -> "7E8 03 41 11 24";
            case "010D" -> "7E8 03 41 0D 00";
            default -> throw new IOException("No simulated reply for this request.");
        };
    }
}
