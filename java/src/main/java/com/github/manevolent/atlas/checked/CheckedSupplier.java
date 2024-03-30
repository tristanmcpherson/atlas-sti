package com.github.manevolent.atlas.checked;

public interface CheckedSupplier<T> {

    T supply() throws Exception;

}
