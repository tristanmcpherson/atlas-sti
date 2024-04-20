package com.github.manevolent.atlas.checked;

import java.io.IOException;
import java.util.function.Consumer;

public interface CheckedConsumer<T, E extends Exception> extends Consumer<T> {

    @Override
    default void accept(T object) {
        try {
            accept(object);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    void acceptChecked(T object) throws E;

}
