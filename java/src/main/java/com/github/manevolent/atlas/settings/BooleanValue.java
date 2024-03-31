package com.github.manevolent.atlas.settings;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

public class BooleanValue implements SettingValue<Boolean> {

    @Override
    public Boolean fromJson(JsonElement element) {
        return element.getAsBoolean();
    }

    @Override
    public JsonElement toJson(Boolean value) {
        return new JsonPrimitive(value);
    }

}
