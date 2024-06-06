package com.github.manevolent.atlas.logic;

import com.github.manevolent.atlas.model.DTC;

public interface SupportedDTC {

    DTC getDTC();

    boolean isEnabled();

    void setEnabled(boolean enabled);

}
