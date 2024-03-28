package com.github.manevolent.atlas.connection;

public enum ConnectionFeature {

    FLASH("Flash new calibrations"),
    READ_MEMORY("Read memory"),
    DATALOG("Data Logging");

    private String name;

    ConnectionFeature(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }


}
