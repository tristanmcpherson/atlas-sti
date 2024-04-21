package com.github.manevolent.atlas.model;

import java.util.UUID;

public abstract class AbstractAnchored implements Anchored {
    private String uniqueId = UUID.randomUUID().toString();

    @Override
    public String getUniqueId() {
        return uniqueId;
    }

    @Override
    public void setUniqueId(String uuid) {
        this.uniqueId = uuid;
    }
}
