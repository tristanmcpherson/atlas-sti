package com.github.manevolent.atlas.logic.machine.v850e;

import com.github.manevolent.atlas.logic.machine.ImmediateOperand;
import com.github.manevolent.atlas.logic.machine.Opcode;
import com.github.manevolent.atlas.logic.machine.RegisterOperand;

public enum V850EOpcode implements Opcode {

    MOV_32bit(0xE0FF0000, 0x20060000, (reader, ins) -> {
        // Read 001
        reader.read(3);

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        // Read opcode
        reader.read(8);

        // Read IMM
        byte[] imm = reader.readBytes(4);

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 6;
    })
    ;

    private final int mask, opcode;
    private final V850EInstructionParser parser;

    V850EOpcode(int mask, int opcode, V850EInstructionParser parser) {
        this.parser = parser;
        this.mask = mask;
        this.opcode = opcode;
    }

    public int getOpcode() {
        return opcode;
    }

    public int getMask() {
        return mask;
    }

    public V850EInstructionParser getParser() {
        return parser;
    }

}
