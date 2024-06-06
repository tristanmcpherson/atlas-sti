package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.AbstractSupportedDTC;

import com.github.manevolent.atlas.model.DTC;

public class SubaruDISupportedDTC extends AbstractSupportedDTC {
    private final SubaruDIOS os;

    public SubaruDISupportedDTC(SubaruDIOS os, DTC dtc) {
        super(dtc);

        this.os = os;
    }

    @Override
    public boolean isEnabled() {
        return false;
    }

    @Override
    protected void setEnabledUncontrolled(boolean enabled) {

    }
}
