package com.github.manevolent.atlas.protocol.j2534;

import com.github.manevolent.atlas.FrameReader;
import com.github.manevolent.atlas.FrameWriter;
import com.github.manevolent.atlas.protocol.can.CANFrame;

import java.io.Closeable;

public interface CANDevice extends Closeable {

    FrameReader<CANFrame> reader();
    FrameWriter<CANFrame> writer();

}
