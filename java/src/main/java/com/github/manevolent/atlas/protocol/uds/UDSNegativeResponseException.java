package com.github.manevolent.atlas.protocol.uds;

import com.github.manevolent.atlas.protocol.uds.response.UDSNegativeResponse;

import java.io.IOException;

public class UDSNegativeResponseException extends IOException {
    private final UDSNegativeResponse response;

    public UDSNegativeResponseException(UDSNegativeResponse response) {
        super(response.toString());
        this.response = response;
    }

    public UDSNegativeResponse getResponse() {
        return response;
    }
}
