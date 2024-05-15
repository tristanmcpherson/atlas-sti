package com.github.manevolent.atlas.logic.machine.v850e;

import com.github.manevolent.atlas.BitReader;
import com.github.manevolent.atlas.logic.Pointer;
import com.github.manevolent.atlas.logic.machine.Emulator;
import com.github.manevolent.atlas.logic.machine.Instruction;
import com.github.manevolent.atlas.logic.machine.InstructionDecoder;
import com.github.manevolent.atlas.logic.machine.InstructionSet;
import com.github.manevolent.atlas.model.MemorySource;

import java.io.IOException;

public class V850EInstructionDecoder implements InstructionDecoder {
    private final InstructionSet instructionSet;
    private final byte[] instructionData = new byte[8];

    private final MemorySource source;
    private long offset;

    public V850EInstructionDecoder(InstructionSet instructionSet, MemorySource source, long offset) {
        this.instructionSet = instructionSet;
        this.source = source;
        this.offset = offset;
    }

    public void setOffset(long offset) {
        this.offset = offset;
    }

    public void displace(long offset) {
        this.offset += offset;
    }

    @Override
    public Instruction read() throws IOException {
        source.read(instructionData, offset, 0, instructionData.length);

        int opcode_data = ((instructionData[0] & 0xFF) << 24) |
                ((instructionData[1] & 0xFF) << 16) |
                ((instructionData[2] & 0xFF) << 8) |
                ((instructionData[3] & 0xFF));

        V850EOpcode found = null;
        for (V850EOpcode opcode : V850EOpcode.values()) {
            if ((opcode.getMask() & opcode_data) == opcode.getOpcode()) {
                found = opcode;
                break;
            }
        }

        if (found == null) {
            throw new UnsupportedOperationException("Unsupported instruction @" +
                    Integer.toHexString((int) offset) + ": " + Integer.toHexString(opcode_data));
        }

        Instruction instruction = new Instruction();
        instruction.setInstructionSet(instructionSet);
        instruction.setOpcode(found);

        int len = found.getParser().parse(new BitReader(instructionData), instruction);

        instruction.setLocation(new Pointer(offset, len));

        offset += len;

        return instruction;
    }

    @Override
    public Emulator emulate() {
        return new V850EEmulator(this);
    }
}
