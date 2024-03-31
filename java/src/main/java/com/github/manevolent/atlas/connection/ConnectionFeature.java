package com.github.manevolent.atlas.connection;

public enum ConnectionFeature {

    FLASH(ConnectionMode.FLASH_ROM, "Writing new calibrations"),
    READ_MEMORY(ConnectionMode.READ_MEMORY, "Reading memory"),
    DATALOG(ConnectionMode.DATALOG, "Data logging");

    private final ConnectionMode connectionMode;
    private final String name;

    ConnectionFeature(ConnectionMode connectionMode, String name) {
        this.connectionMode = connectionMode;
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public ConnectionMode getConnectionMode() {
        return connectionMode;
    }
}
