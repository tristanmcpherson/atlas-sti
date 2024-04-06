package com.github.manevolent.atlas.protocol.j2534;

import com.github.manevolent.atlas.BasicFrame;
import com.github.manevolent.atlas.FrameReader;
import com.github.manevolent.atlas.FrameWriter;
import com.github.manevolent.atlas.protocol.can.CANFrame;
import com.github.manevolent.atlas.protocol.isotp.ISOTPFrame;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

public class DebugJ2534Device implements J2534Device {
    @Override
    public CANDevice openCAN(CANFilter... filters) throws IOException {
        return new DebugCANDevice();
    }

    @Override
    public DebugISOTPDevice openISOTOP(ISOTPFilter... filters) throws IOException {
        return new DebugISOTPDevice();
    }

    @Override
    public void close() throws IOException {

    }

    public static class DebugCANDevice implements CANDevice {
        @Override
        public FrameReader<CANFrame> reader() {
            throw new UnsupportedOperationException();
        }

        @Override
        public FrameWriter<CANFrame> writer() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() throws IOException {
            // Do nothing
        }
    }

    public static class DebugISOTPDevice implements com.github.manevolent.atlas.protocol.j2534.ISOTPDevice {
        @Override
        public FrameReader<ISOTPFrame> reader() {
            throw new UnsupportedOperationException();
        }

        @Override
        public FrameWriter<BasicFrame> writer() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() throws IOException {
            // Do nothing
        }
    }

    public static class Descriptor implements J2534DeviceDescriptor {
        @Override
        public J2534Device createDevice() throws IOException {
            return new DebugJ2534Device();
        }

        @Override
        public String toString() {
            return "Virtual Debug Device";
        }
    }

    public static class Provider implements J2534DeviceProvider<Descriptor> {
        @Override
        public Descriptor getDefaultDevice() throws DeviceNotFoundException {
            return new Descriptor();
        }

        @Override
        public void setDefaultDevice(J2534DeviceDescriptor descriptor) {

        }

        @Override
        public List<Descriptor> getAllDevices() {
            return Collections.singletonList(new Descriptor());
        }
    }
}
