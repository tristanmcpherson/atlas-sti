package com.github.manevolent.atlas.logic;

import com.github.manevolent.atlas.logic.instruction.InstructionSet;
import com.github.manevolent.atlas.logic.instruction.RH850InstructionSet;

import java.nio.ByteOrder;

/**
 * Describes an architecture for an ECU
 */
public enum Architecture {
    RENESAS_RH850_LE("Renesas", "RH850", 32, new RH850InstructionSet(ByteOrder.LITTLE_ENDIAN));

    private final String vendor;
    private final String name;
    private final int bits;
    private final InstructionSet instructionSet;

    Architecture(String vendor, String name, int bits, InstructionSet instructionSet) {
        this.vendor = vendor;
        this.name = name;
        this.bits = bits;
        this.instructionSet = instructionSet;
    }

    public String getVendor() {
        return vendor;
    }

    public String getName() {
        return name;
    }

    public int getBits() {
        return bits;
    }

    public InstructionSet getInstructionSet() {
        return instructionSet;
    }

    public ByteOrder getByteOrder() {
        return getInstructionSet().getByteOrder();
    }

    @Override
    public String toString() {
        return String.format("%s %s (%s-bit " + (
                getByteOrder() == ByteOrder.LITTLE_ENDIAN ? "LE" : "BE") + ")",
                getVendor(), getName(), getBits());
    }
}
