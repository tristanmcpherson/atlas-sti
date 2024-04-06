package com.github.manevolent.atlas;

import java.io.Closeable;
import java.io.IOException;

public interface FrameReader<T extends Frame>  extends Closeable {
    T read() throws IOException;
}
