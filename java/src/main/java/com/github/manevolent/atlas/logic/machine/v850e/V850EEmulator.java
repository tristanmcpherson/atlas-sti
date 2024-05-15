package com.github.manevolent.atlas.logic.machine.v850e;

import com.github.manevolent.atlas.logic.machine.DisplacementOperand;
import com.github.manevolent.atlas.logic.machine.Emulator;
import com.github.manevolent.atlas.logic.machine.Instruction;
import com.github.manevolent.atlas.logic.machine.Opcode;

import java.io.IOException;

public class V850EEmulator implements Emulator {
    private final V850EInstructionDecoder decoder;

    public V850EEmulator(V850EInstructionDecoder decoder) {
        this.decoder = decoder;
    }

    @Override
    public Instruction step() throws IOException {
        Instruction ins = decoder.read();
        emulate(ins);

        Opcode opcode = ins.getOpcode();
        if (opcode == V850EOpcode.JR_disp32 || opcode == V850EOpcode.JARL_disp32) {
            DisplacementOperand disp = (DisplacementOperand) ins.getOperands().get(0);
            decoder.setOffset(ins.getLocation().getAddress() + disp.getDisplacement());
        }

        return ins;
    }

    private void emulate(Instruction instruction) {

    }

}
