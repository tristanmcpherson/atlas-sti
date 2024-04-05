package com.github.manevolent.atlas.protocol.j2534.serial;

import com.fazecast.jSerialComm.SerialPort;
import com.github.manevolent.atlas.logging.Log;
import com.github.manevolent.atlas.protocol.j2534.J2534DeviceDescriptor;
import com.github.manevolent.atlas.protocol.j2534.J2534DeviceProvider;
import com.github.manevolent.atlas.protocol.j2534.tactrix.SerialTactrixOpenPort;

import java.io.IOException;
import java.io.Serial;
import java.util.*;
import java.util.logging.Level;

public class SerialTactrixOpenPortProvider implements J2534DeviceProvider<SerialTactrixOpenPort.SerialPortDescriptor> {
    public SerialTactrixOpenPortProvider() {
    }

    @Override
    public void setDefaultDevice(J2534DeviceDescriptor descriptor) {

    }

    @Override
    public List<SerialTactrixOpenPort.SerialPortDescriptor> getAllDevices() {
        return Arrays.stream(SerialPort.getCommPorts())
                .map(SerialTactrixOpenPort.SerialPortDescriptor::new).toList();
    }
}
