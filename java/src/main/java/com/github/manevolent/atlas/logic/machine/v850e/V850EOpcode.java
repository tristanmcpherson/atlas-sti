package com.github.manevolent.atlas.logic.machine.v850e;

import com.github.manevolent.atlas.BitReader;
import com.github.manevolent.atlas.logic.machine.*;
import com.github.manevolent.atlas.ssm4.Crypto;

import java.io.IOException;
import java.nio.ByteOrder;
import java.util.function.Function;

public enum V850EOpcode implements Opcode {
    ADD_i(0xE0070000, 0xC0010000, format_i()),
    ADD_ii(0xE0070000, 0x40020000, format_ii()),
    ADD_vi(0xE0070000, 0x00060000, format_vi(V850EFieldType.IMM16_SIGNED)),
    ADDI_i(0xE0070000, 0x00060000, format_i()),

    AND_vi(0xE0070000, 0xC0060000, format_vi(V850EFieldType.IMM16_UNSIGNED)),

    BC_iii(0x8F070000, 0x81050000, format_iii()),
    BH_iii(0x8F070000, 0x8B050000, format_iii()),
    BR_iii(0x8F070000, 0x85050000, format_iii()),
    BNE_iii(0x8F070000, 0x8A050000, format_iii()),
    BP_iii(0x8F070000, 0x8C050000, format_iii()),
    BE_iii(0x8F070000, 0x82050000, format_iii()),
    BGT_iii(0x8F070000, 0x8F050000, format_iii()),
    BLT_iii(0x8F070000, 0x86050000, format_iii()),
    BGE_iii(0x8F070000, 0x8E050000, format_iii()),
    BNC_iii(0x8F070000, 0x89050000, format_iii()),
    BNH_iii(0x8F070000, 0x83050000, format_iii()),
    BLE_iii(0x8F070000, 0x87050000, format_iii()),

    CMOVC(0xE007FF07, 0xE0072203, (reader, ins) -> {
        reader.read(3);

        V850ERegister r1 = V850ERegister.values()[(int) reader.read(5)];
        V850ERegister r2 = V850ERegister.values()[(int) reader.read(5)];

        reader.read(3);
        int flags = reader.readByte();

        V850ERegister r3 = V850ERegister.values()[(int) reader.read(5)];

        ins.addOperand(new RegisterOperand(r1));
        ins.addOperand(new RegisterOperand(r2));
        ins.addOperand(new RegisterOperand(r3));

        return 4;
    }),

    CMOVH(0xE007FF07, 0xE0073603, (reader, ins) -> {
        reader.read(3);

        V850ERegister r1 = V850ERegister.values()[(int) reader.read(5)];
        V850ERegister r2 = V850ERegister.values()[(int) reader.read(5)];

        reader.read(3);
        int flags = reader.readByte();

        V850ERegister r3 = V850ERegister.values()[(int) reader.read(5)];

        ins.addOperand(new RegisterOperand(r1));
        ins.addOperand(new RegisterOperand(r2));
        ins.addOperand(new RegisterOperand(r3));

        return 4;
    }),

    CMOVGT_xii(0xE007FF07, 0xE0073E03, format_xii()),

    CMP_i(0xE0070000, 0xE0010000, format_i()),
    CMP_ii(0xE0070000, 0x60020000, format_ii()),

    CMOVLE_xi(0xE007FF07, 0xE0072E03, format_xi()),
    CMOVLT_xi(0xE007FF07, 0xE0072C03, format_xi()),

    DIV_qu_xii(0xE007FF07, 0xE007FE02, format_xii()),
    DIV_xi(0xE007FF07, 0xE007FC02, format_xi()),

    FNH_i(0xFF07FFFF, 0xE3070000, format_i()),

    JMP(0xE0FF0000, 0x60000000, (reader, ins) -> {
        reader.read(3);

        // r

        Register r = V850ERegister.values()[(int) reader.read(5)];

        ins.addOperand(new RegisterOperand(r));

        return 2;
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
    }),

    /**
     * Adds a word value, whose higher 16 bits are specified by the 16-bit immediate data and lower
     * 16 bits are 0, to the word data of general-purpose register reg1 and stores the result in
     * general-purpose register reg2. The data of general-purpose register reg1 is not affected. The
     * flags are not affected by the addition.
     * Do not specify r0 as the destination register reg2
     * This instruction is used to generate the higher 16 bits of a 32-bit address.
     */
    MOVHI(0xE0070000, 0x40060000, format_vi(V850EFieldType.IMM16_UNSIGNED)),

    PREPARE(0x00FF1F00, 0x0070100, format_xiii()),

    LD_h_vii(0xE0070000, 0x20070000, format_vii(false, true)),
    LD_b_vii(0xE0070000, 0x00070000, format_vii(false, true)),
    LD_W_vii(0xE0070100, 0x20070100, format_vii(false, true)),
    LD_hu_vii(0xE0070100, 0xE0070100, format_vii(false, false)),
    LD_bu_vii(0xC0070100, 0x80070100, format_vii(true, false)),

    MACU_xi(0xE007E007, 0xE007E003, format_xi()),

    MOV_i(0xE0070000, 0x00000000, format_i()),
    MOV_ii(0xE0070000, 0x00020000, format_ii()),

    MOV_imm32(0xE0FF0000, 0x20060000, (reader, ins) -> {
        // Read 001
        reader.read(3);

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        // Read opcode
        reader.read(8);

        // Read IMM
        int imm = (int) reader.read(32);

        if (ins.getInstructionSet().getByteOrder() == ByteOrder.LITTLE_ENDIAN) {
            imm = Integer.reverseBytes(imm);
        }

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 6;
    }),

    // This needs to be here, earlier
    SXH_i(0xE0FF0000, 0xE0000000, format_i()),

    LOOP_vii(0xE0FF0100, 0xE0060100, format_vii(false, false)),

    MOVA_vi(0xE0070000, 0x20060000, format_vi(V850EFieldType.IMM16_SIGNED)),

    MULH_ii(0xE0070000, 0xE0000000, format_ii()),
    MULHI_ii(0xE0070000, 0xE0060000, format_vi(V850EFieldType.IMM16_SIGNED)),

    MULU_xii(0xE007FF07, 0xE0072202, format_xii()),

    MUL_xii(0xE007FF07, 0xE0072002, format_xii()),

    ORI_vi(0xE0070000, 0x80060000, format_vi(V850EFieldType.IMM16_UNSIGNED)),

    SAR_ii(0xE0070000, 0xA0020000, format_ii()),

    SETFC(0xFF07FFFF, 0xE1070000, format_i()),

    /**
     * Adds the 7-bit displacement, zero-extended to word length, to the element pointer to
     * generate a 32-bit address. Byte data is read from the generated address, sign-extended
     * to word length, and stored in reg2.
     */
    SLD_b(0xE0070000, 0x00030000, (reader, ins) -> {
        // 0dddddd0 rrrrr101

        reader.read(1);
        int imm = ((int) reader.read(7)) << 1;

        if ((imm & 0x80) == 0x80) {
            imm = -(((imm ^ 0xFF)) + 1 & 0xFF);
        }

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 2;
    }),

    /**
     *  Adds the 8-bit displacement, zero-extended to word length, to the element pointer to
     * generate a 32-bit address. Halfword data is read from this 32-bit address with bit 0
     * masked by 0, sign-extended to word length, and stored in reg2.
     */
    SLD_h(0x80070000, 0x00040000, (reader, ins) -> {
        // 0ddddddd rrrrr101

        reader.read(1);
        int imm = ((int) reader.read(7)) << 1;

        if ((imm & 0x80) == 0x80) {
            imm = -(((imm ^ 0xFF)) + 1 & 0xFF);
        }

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 2;
    }),

    /**
     * Adds the 8-bit displacement, zero-extended to word length, to the element pointer to
     * generate a 32-bit address. Word data is read from this 32-bit address with bits 0 and 1
     * masked by 0, and stored in reg2.
     */
    SLD_w(0x81070000, 0x00050000, (reader, ins) -> {
        // 0dddddd0 rrrrr101

        reader.read(1);
        int imm = ((int) reader.read(6)) << 1;

        if ((imm & 0x80) == 0x80) {
            imm = -(((imm ^ 0xFF)) + 1 & 0xFF);
        }

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 2;
    }),

    /**
     * Adds the 4-bit displacement, zero-extended to word length, to the element pointer to
     * generate a 32-bit address. Byte data is read from the generated address, zero-extended
     * to word length, and stored in reg2.
     * Do not specify r0 as the destination register reg2.
     */
    SLD_bu(0xF0070000, 0x60000000, (reader, ins) -> {
        // 0110dddd rrrrr000

        reader.read(4);
        int imm = ((int) reader.read(4));

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 2;
    }),

    /**
     * Adds the 5-bit displacement, zero-extended to word length, to the element pointer to
     * generate a 32-bit address. Halfword data is read from this 32-bit address with bit 0
     * masked by 0, zero-extended to word length, and stored in reg2.
     * Do not specify r0 as the destination register reg2.
     */
    SLD_hu(0xF0070000, 0x70000000, (reader, ins) -> {
        // 0111dddd rrrrr000

        reader.read(4);
        int imm = ((int) reader.read(4)) << 4;

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 2;
    }),

    SHL_ii(0xE0070000, 0xC0020000, format_ii()),
    SHR_ii(0xE0070000, 0x80020000, format_ii()),

    SST_h_iv(0x80070000, 0x80040000, (reader, ins) -> {
        // 1ddddddd rrrrr100

        reader.read(1);
        int imm = ((int) reader.read(7)) << 1;

        if ((imm & 0x80) == 0x80) {
            imm = -(((imm ^ 0xFF)) + 1 & 0xFF);
        }

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 2;
    }),

    SST_b_iv(0x80070000, 0x80030000, (reader, ins) -> {
        // 0ddddddd rrrrr101

        reader.read(1);
        int imm = ((int) reader.read(7)) << 1;

        if ((imm & 0x80) == 0x80) {
            imm = -(((imm ^ 0xFF)) + 1 & 0xFF);
        }

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 2;
    }),

    SST_b_vi(0xE0070000, 0x40070000, format_vi(V850EFieldType.DISP16)),

    SST_w_iv(0x81070000, 0x01050000, (reader, ins) -> {
        // 0dddddd1 rrrrr101

        reader.read(1);
        int imm = ((int) reader.read(6)) << 2;

        if ((imm & 0x80) == 0x80) {
            imm = -(((imm ^ 0xFF)) + 1 & 0xFF);
        }

        // Read reg
        int R = (int) reader.read(5);
        V850ERegister register = V850ERegister.values()[R];

        ins.addOperand(new ImmediateOperand(imm));
        ins.addOperand(new RegisterOperand(register));

        return 2;
    }),

    SUB_i(0xE0070000, 0xA0010000, format_i()),
    SUBR_i(0xE0070000, 0x80010000, format_i()),

    SXB(0xE0FF0000, 0xA0000000, format_i()),

    ZXH(0xE0FF0000, 0xC0000000, format_i()),

    ZXB(0xE0FF0000, 0x80000000, format_i()),

    DISPOSE(0x00FF0000, 0x0060000, format_xiii());

    public static int readHalfWord(BitReader reader) throws IOException {
        int d = (int) reader.read(5);

        if ((d & 0x10) == 0x10) {
            d = -((d ^ 0xF) + 1 & 0xF);
        }

        return d;
    }

    public static V850EInstructionParser format_i() {
        return (reader, ins) -> {
            reader.read(3);

            // Read reg
            V850ERegister r1 = V850ERegister.values()[(int) reader.read(5)];
            V850ERegister r2 = V850ERegister.values()[(int) reader.read(5)];

            ins.addOperand(new RegisterOperand(r1));
            ins.addOperand(new RegisterOperand(r2));

            return 2;
        };
    }

    public static V850EInstructionParser format_ii() {
        return (reader, ins) -> {
            reader.read(3);

            int d = readHalfWord(reader);

            int R = (int) reader.read(5);

            ins.addOperand(new ScalarOperand(d));
            ins.addOperand(new RegisterOperand(V850ERegister.values()[R]));

            return 2;
        };
    }

    private static V850EInstructionParser format_iii() {
        return (reader, ins) -> {
            reader.read(1);

            int l = (int) reader.read(3);

            reader.read(4);
            int h = (int) reader.read(5);

            int d = (int) ((h << 3) | l);
            d = d << 1;

            if ((d & 0x100) == 0x100) {
                d = -(((d & 0x1FF) ^ 0x1FF) + 1);
            }

            ins.addOperand(new DisplacementOperand(d));

            return 2;
        };
    }

    public static V850EInstructionParser format_vi(V850EFieldType fieldType) {
        return (reader, ins) -> {
            reader.read(3);

            Register r1 = V850ERegister.values()[(int) reader.read(5)];
            Register r2 =  V850ERegister.values()[(int) reader.read(5)];

            reader.read(3);

            int a = reader.readByte() & 0xFF;
            int b = reader.readByte() & 0xFF;

            int d = a | (b << 8);
            Operand op;

            switch (fieldType) {
                case DISP16:
                    d = d & 0xFFFE;
                    d = d << 1;
                    op = new DisplacementOperand(d);
                    break;
                case IMM16_SIGNED:
                    if ((d & 0x8000) == 0x8000) {
                        d = -(((d ^ 0xFFFF)) + 1 & 0xFFFF);
                    }
                case IMM16_UNSIGNED:
                    op = new ImmediateOperand(d);
                    break;
                default:
                    throw new UnsupportedOperationException(fieldType.name());
            }

            ins.addOperand(new RegisterOperand(r1));
            ins.addOperand(new RegisterOperand(r2));
            ins.addOperand(op);

            return 4;
        };
    }

    public static V850EInstructionParser format_vii(boolean sub_opcode, boolean signed) {
        return (reader, ins) -> {
            reader.read(2);

            // displacement sub-opcode
            int disp = (int) reader.read(1);

            if (!sub_opcode) {
                disp = 0;
            }

            Register r1 = V850ERegister.values()[(int) reader.read(5)];
            Register r2 =  V850ERegister.values()[(int) reader.read(5)];

            reader.read(3);

            int a = reader.readByte() & 0xFE;
            int b = reader.readByte() & 0xFF;
            int d = a | (b << 8);

            if (signed && (d & 0x8000) == 0x8000) {
                d = -(((d ^ 0xFFFF) << 1) + 1 + disp);
            } else {
                d = (d & 0xFFFE) + disp;
            }

            ins.addOperand(new RegisterOperand(r1));
            ins.addOperand(new RegisterOperand(r2));
            ins.addOperand(new ScalarOperand(d));

            return 4;
        };
    }

    public static V850EInstructionParser format_xi() {
        return (reader, ins) -> {
            reader.read(3);

            Register r1 = V850ERegister.values()[(int) reader.read(5)];
            Register r2 =  V850ERegister.values()[(int) reader.read(5)];

            reader.read(3);
            reader.read(3);

            Register r3 =  V850ERegister.values()[(int) reader.read(5)];
            Register r4 =  V850ERegister.values()[(int) reader.read(5)];

            ins.addOperand(new RegisterOperand(r1));
            ins.addOperand(new RegisterOperand(r2));
            ins.addOperand(new RegisterOperand(r3));
            ins.addOperand(new RegisterOperand(r4));

            return 4;
        };
    }

    public static V850EInstructionParser format_xii() {
        return (reader, ins) -> {
            reader.read(3);

            Register r1 = V850ERegister.values()[(int) reader.read(5)];
            Register r2 =  V850ERegister.values()[(int) reader.read(5)];

            reader.read(3);
            reader.read(8);

            Register r3 =  V850ERegister.values()[(int) reader.read(5)];

            ins.addOperand(new RegisterOperand(r1));
            ins.addOperand(new RegisterOperand(r2));
            ins.addOperand(new RegisterOperand(r3));

            return 4;
        };
    }

    public static V850EInstructionParser format_xiii() {
        return (reader, ins) -> {
            reader.read(3);

            Register r1 = V850ERegister.values()[(int) reader.read(5)];
            Register r2 =  V850ERegister.values()[(int) reader.read(5)];

            reader.read(3);

            int a = reader.readByte() & 0xFF;
            int b = reader.readByte() & 0xFF;
            int d = a | (b << 8);

            ins.addOperand(new RegisterOperand(r1));
            ins.addOperand(new RegisterOperand(r2));
            ins.addOperand(new ScalarOperand(d));

            return 4;
        };
    }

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

    public interface Field {
        Operand read(BitReader reader) throws IOException;
    }

}
