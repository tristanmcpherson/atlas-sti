package com.github.manevolent.atlas.model;

import com.github.manevolent.atlas.logic.Architecture;
import com.github.manevolent.atlas.logic.OS;
import com.github.manevolent.atlas.logic.subaru.SubaruDIOS;

public enum OSType {
    SUBARU_DI_RENESAS_RH850_LE(new SubaruDIOS(Architecture.RENESAS_RH850_LE));

    private final OS os;

    OSType(SubaruDIOS os) {
        this.os = os;
    }

    public OS getOS() {
        return os;
    }

    @Override
    public String toString() {
        return getOS().getName();
    }
}
