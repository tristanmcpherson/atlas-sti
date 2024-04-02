package com.github.manevolent.atlas.settings;

import java.util.Arrays;
import java.util.stream.Collectors;

public final class Setting<T extends SettingValue<?>> {
    private static <R extends SettingValue<?>> Setting<R> setting(Class<R> clazz, String name) {
        return new Setting<>(clazz, name);
    }

    private static Setting<StringValue> string(String name) {
        return setting(StringValue.class, name);
    }


    private static Setting<IntValue> integer(String name) {
        return setting(IntValue.class, name);
    }

    public static final Setting<StringValue> DEVICE_PROVIDER = string("can.device.provider");
    public static final Setting<StringValue> LAST_OPENED_PROJECT = string("editor.project.last_opened_file");
    public static final Setting<IntValue> DATALOG_FREQUENCY = integer("datalog.frequency");

    private final String name;
    private final Class<T> valueClass;

    public <C extends Class<T>> Setting(C valueClass, String name) {
        this.name = name;
        this.valueClass = valueClass;
    }

    public <C extends Class<T>> Setting(C valueClass, Object... nameParts) {
        this.name = Arrays.stream(nameParts).map(Object::toString).collect(Collectors.joining("."));
        this.valueClass = valueClass;
    }

    public String getName() {
        return name;
    }

    public T getValueClass() {
        try {
            return valueClass.getDeclaredConstructor().newInstance();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

}
