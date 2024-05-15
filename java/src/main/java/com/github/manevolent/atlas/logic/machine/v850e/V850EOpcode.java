package com.github.manevolent.atlas.logic.machine.v850e;

import com.github.manevolent.atlas.logic.machine.DisplacementOperand;
import com.github.manevolent.atlas.logic.machine.ImmediateOperand;
import com.github.manevolent.atlas.logic.machine.Opcode;
import com.github.manevolent.atlas.logic.machine.RegisterOperand;
import com.github.manevolent.atlas.ssm4.Crypto;

import java.nio.ByteOrder;

public enum V850EOpcode implements Opcode {

    MOV_rr(0xE007, 0x0000, (reader, ins) -> {

    }),

    MOV_imm32(0xE0FF0000, 0x20060000, (reader, ins) -> {
        // Read 001
        reader.read(3);

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        // Read opcode
        reader.read(8);

        // Read IMM
        byte[] imm = reader.readBytes(4);

        if (ins.getInstructionSet().getByteOrder() == ByteOrder.LITTLE_ENDIAN) {
            Crypto.reverse(imm);
        }

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 6;
    }),

    JR_disp32(0xFFFF0000, 0xE0020000, (reader, ins) -> {
        reader.read(16);

        // Read displacement
        int disp = reader.readInt();

        if (ins.getInstructionSet().getByteOrder() == ByteOrder.LITTLE_ENDIAN) {
            disp = Integer.reverseBytes(disp);
        }

        ins.addOperand(new DisplacementOperand(disp));

        return 6;
    }),

    JARL_disp32(0xE0FF0100, 0xE0020000, (reader, ins) -> {
        reader.read(16);

        // Read displacement
        int disp = reader.readInt();

        if (ins.getInstructionSet().getByteOrder() == ByteOrder.LITTLE_ENDIAN) {
            disp = Integer.reverseBytes(disp);
        }

        ins.addOperand(new DisplacementOperand(disp));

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
