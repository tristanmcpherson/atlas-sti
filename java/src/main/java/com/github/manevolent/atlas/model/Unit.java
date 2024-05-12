package com.github.manevolent.atlas.model;

import java.util.function.Supplier;

public enum Unit {
    NONE(() -> UnitClass.NONE, ""),
    CELSIUS(() -> UnitClass.TEMPERATURE, "\u00B0C", GaugeDisplayType.DIAL),
    FAHRENHEIT(() -> UnitClass.TEMPERATURE, "\u00B0F", GaugeDisplayType.DIAL),
    DEGREES(() -> UnitClass.NONE, "\u00B0"),
    RPM(() -> UnitClass.NONE, "RPM", GaugeDisplayType.DIAL),
    FT_LB(() -> UnitClass.TORQUE, "ft-lb"),
    NM(() -> UnitClass.TORQUE, "Nm"),
    PERCENT(() -> UnitClass.NONE, "%"),
    PSI(() -> UnitClass.PRESSURE, "psi", GaugeDisplayType.DIAL),
    KPA(() -> UnitClass.PRESSURE, "kPa", GaugeDisplayType.DIAL),
    IN_HG(() -> UnitClass.PRESSURE, "inHg", GaugeDisplayType.DIAL),
    VOLTS(() -> UnitClass.NONE, "V"),
    HZ(() -> UnitClass.NONE, "Hz", GaugeDisplayType.DIAL),
    G_PER_REV(() -> UnitClass.NONE, "g/rev"),
    G_PER_SEC(() -> UnitClass.NONE, "g/sec"),
    LAMBDA(() -> UnitClass.NONE, "\u03BB"),
    STEPS(() -> UnitClass.NONE, "steps"),
    REV_PER_MI(() -> UnitClass.NONE, "rev/mi", GaugeDisplayType.DIAL),

    METER(() -> UnitClass.DISTANCE, "m"),
    MILLIMETER(() -> UnitClass.DISTANCE, "mm"),

    KMH(() -> UnitClass.SPEED, "kmh", GaugeDisplayType.DIAL),
    MPH(() -> UnitClass.SPEED, "mph", GaugeDisplayType.DIAL),

    SECOND(() -> UnitClass.TIME, "s", GaugeDisplayType.NUMBER),
    MILLISECOND(() -> UnitClass.TIME, "ms", GaugeDisplayType.NUMBER),;

    private final Supplier<UnitClass> unitClass;
    private final String text;
    private final GaugeDisplayType defaultDisplayType;

    Unit(Supplier<UnitClass> unitClass, String text, GaugeDisplayType defaultDisplayType) {
        this.unitClass = unitClass;
        this.text = text;
        this.defaultDisplayType = defaultDisplayType;
    }

    Unit(Supplier<UnitClass> unitClass, String text) {
        this.unitClass = unitClass;
        this.text = text;
        this.defaultDisplayType = GaugeDisplayType.NUMBER;
    }

    public GaugeDisplayType getDefaultDisplayType() {
        return defaultDisplayType;
    }

    public UnitClass getUnitClass() {
        return unitClass.get();
    }

    public float convert(float value, Unit target) {
        return getUnitClass().convert(this, value, target);
    }

    public void convert(float[] values, Unit target) {
        for (int i = 0; i < values.length; i ++) {
            values[i] = convert(values[i], target);
        }
    }

    public String getText() {
        return text;
    }


    @Override
    public String toString() {
        return getText();
    }
}
