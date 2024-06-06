package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.AbstractSupportedDTC;

import com.github.manevolent.atlas.model.DTC;

import javax.help.UnsupportedOperationException;
import java.io.IOException;

public class SubaruDISupportedDTC extends AbstractSupportedDTC {
    private final SubaruDIOS os;

    private final long enabledOffset;
    private final int checkDTCNumber;
    private final int bitNumber;

    public SubaruDISupportedDTC(SubaruDIOS os, DTC dtc,
                                long enabledOffset,
                                int checkDTCNumber,
                                int bitNumber) {
        super(dtc);

        this.os = os;
        this.enabledOffset = enabledOffset;
        this.checkDTCNumber = checkDTCNumber;
        this.bitNumber = bitNumber;
    }

    @Override
    public boolean isEnabled() throws IOException {
        int b = os.getCalibration().read(enabledOffset);
        int mask = 1 << bitNumber;
        return (b & mask) == mask;
    }

    @Override
    protected void setEnabledUncontrolled(boolean enabled) {
        throw new UnsupportedOperationException();
    }
}
