package com.github.manevolent.atlas.logic.subaru;

import com.github.manevolent.atlas.logic.SupportedDTC;

public class SubaruDISupportedDTC implements SupportedDTC {
    private final SubaruDIOS os;
    private final int code;

    public SubaruDISupportedDTC(SubaruDIOS os, int code) {
        this.os = os;
        this.code = code;
    }

    @Override
    public int getCode() {
        return code;
    }

    @Override
    public String getName() {
        return "";
    }

    @Override
    public boolean isEnabled() {
        return false;
    }

    @Override
    public void setEnabled(boolean enabled) {

    }
}
