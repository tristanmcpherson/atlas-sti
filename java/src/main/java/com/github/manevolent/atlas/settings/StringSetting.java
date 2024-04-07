package com.github.manevolent.atlas.settings;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

public class StringSetting extends Setting<String, StringSetting.Value> {
    public StringSetting(String defaultValue, Object... nameParts) {
        super(Value.class, defaultValue, nameParts);
    }

    public <C extends Class<Value>> StringSetting(String name, String defaultValue) {
        super(Value.class, name, defaultValue);
    }

    public <C extends Class<Value>> StringSetting(String name) {
        super(Value.class, name, (String) null);
    }

    public static class Value implements SettingValue<String> {
        @Override
        public String fromJson(JsonElement element) {
            return element.getAsString();
        }

        @Override
        public JsonElement toJson(String value) {
            return new JsonPrimitive(value);
        }
    }
}
