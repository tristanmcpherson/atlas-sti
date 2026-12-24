package com.github.manevolent.atlas.logic.subaru;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Deterministic Renesas SH-2E (SH7058) big-endian CPU + single-precision FPU emulator.
 *
 * <p>Loads a real 1 MiB Subaru Denso SH7058 ROM ({@code 0x000000..0x0FFFFF}) plus 64 KiB
 * on-chip RAM ({@code 0xFFFF0000..0xFFFFFFFF}) and executes actual SH-2E machine code with
 * strict pre-flash safety traps:
 * <ul>
 *   <li>Flash write protection (stores below {@code 0x100000} throw {@link EmuFault})</li>
 *   <li>Unmapped address and alignment enforcement</li>
 *   <li>Delay-slot execution with illegal branch-in-delay-slot detection</li>
 *   <li>Non-finite ({@code NaN}/{@code Infinity}) float store tripwire</li>
 *   <li>Instruction watchdog and automatic SH-2E ABI checker ({@code r15}, {@code r8..r14},
 *       {@code fr12..fr15}, {@code GBR})</li>
 * </ul>
 */
public final class Sh2eEmulator {
    public static final int ROM_SIZE = 0x100000;
    public static final int RAM_BASE = 0xFFFF0000;
    public static final int RAM_SIZE = 0x10000;
    public static final int RETURN_SENTINEL = 0x00FFFFFE;

    public static final class EmuFault extends RuntimeException {
        public EmuFault(String message) {
            super(message);
        }
    }

    public record CallReport(
            int entryPc,
            int steps,
            int r0,
            float fr0,
            int stackDelta,
            int maxStackDepthBytes,
            int isrPreemptionsTested,
            List<String> clobberedRegs
    ) {}

    private final byte[] rom;
    private final byte[] ram = new byte[RAM_SIZE];
    private final int[] r = new int[16];
    private final float[] fr = new float[16];
    private final boolean trapNanStores;

    private int pc;
    private int pr;
    private int gbr;
    private int vbr;
    private int srT, srS, srQ, srM;
    private int mach, macl;
    private int fpul;
    private int fpscr = 0x00040001;
    private long totalSteps;

    // Temporary branch target holder to avoid per-instruction allocations
    private boolean branchTaken;
    private int branchTarget;
    private boolean branchDelayed;

    public Sh2eEmulator(byte[] rom) {
        this(rom, true);
    }

    public Sh2eEmulator(byte[] rom, boolean trapNanStores) {
        if (rom == null || rom.length != ROM_SIZE) {
            throw new IllegalArgumentException("Expected 1 MiB (0x100000) SH7058 ROM");
        }
        this.rom = rom.clone();
        this.trapNanStores = trapNanStores;
        resetCpu();
    }

    public void resetCpu() {
        Arrays.fill(r, 0);
        Arrays.fill(fr, 0f);
        r[15] = 0xFFFFBFA0; // AE5R100V reset SP
        pc = 0;
        pr = 0;
        gbr = 0;
        vbr = 0;
        srT = srS = srQ = srM = 0;
        mach = macl = 0;
        fpul = 0;
        fpscr = 0x00040001;
    }

    public void resetRam() {
        Arrays.fill(ram, (byte) 0);
    }

    public long totalSteps() {
        return totalSteps;
    }

    public int getR(int idx) {
        return r[idx];
    }

    public void setR(int idx, int val) {
        r[idx] = val;
    }

    public float getFr(int idx) {
        return fr[idx];
    }

    public void setFr(int idx, float val) {
        fr[idx] = val;
    }

    // --- Memory accessors ---

    private void checkAlign(int addr, int size) {
        if ((addr & (size - 1)) != 0) {
            throw new EmuFault(String.format("Unaligned %d-byte access at 0x%08X (PC=0x%06X)", size, addr, pc));
        }
    }

    public int readU8(int addr) {
        if (addr >= 0 && addr < ROM_SIZE) {
            return rom[addr] & 0xFF;
        }
        int off = addr - RAM_BASE;
        if (off >= 0 && off < RAM_SIZE) {
            return ram[off] & 0xFF;
        }
        throw new EmuFault(String.format("Unmapped u8 read at 0x%08X (PC=0x%06X)", addr, pc));
    }

    public int readU16(int addr) {
        checkAlign(addr, 2);
        if (addr >= 0 && addr + 2 <= ROM_SIZE) {
            return ((rom[addr] & 0xFF) << 8) | (rom[addr + 1] & 0xFF);
        }
        int off = addr - RAM_BASE;
        if (off >= 0 && off + 2 <= RAM_SIZE) {
            return ((ram[off] & 0xFF) << 8) | (ram[off + 1] & 0xFF);
        }
        throw new EmuFault(String.format("Unmapped u16 read at 0x%08X (PC=0x%06X)", addr, pc));
    }

    public int readU32(int addr) {
        checkAlign(addr, 4);
        if (addr >= 0 && addr + 4 <= ROM_SIZE) {
            return ((rom[addr] & 0xFF) << 24)
                    | ((rom[addr + 1] & 0xFF) << 16)
                    | ((rom[addr + 2] & 0xFF) << 8)
                    | (rom[addr + 3] & 0xFF);
        }
        int off = addr - RAM_BASE;
        if (off >= 0 && off + 4 <= RAM_SIZE) {
            return ((ram[off] & 0xFF) << 24)
                    | ((ram[off + 1] & 0xFF) << 16)
                    | ((ram[off + 2] & 0xFF) << 8)
                    | (ram[off + 3] & 0xFF);
        }
        throw new EmuFault(String.format("Unmapped u32 read at 0x%08X (PC=0x%06X)", addr, pc));
    }

    public float readF32(int addr) {
        return Float.intBitsToFloat(readU32(addr));
    }

    public void writeU8(int addr, int val) {
        if (addr >= 0 && addr < ROM_SIZE) {
            throw new EmuFault(String.format("Illegal write to ROM flash at 0x%08X (PC=0x%06X)", addr, pc));
        }
        int off = addr - RAM_BASE;
        if (off >= 0 && off < RAM_SIZE) {
            ram[off] = (byte) val;
            return;
        }
        throw new EmuFault(String.format("Unmapped u8 write at 0x%08X (PC=0x%06X)", addr, pc));
    }

    public void writeU16(int addr, int val) {
        checkAlign(addr, 2);
        if (addr >= 0 && addr < ROM_SIZE) {
            throw new EmuFault(String.format("Illegal write to ROM flash at 0x%08X (PC=0x%06X)", addr, pc));
        }
        int off = addr - RAM_BASE;
        if (off >= 0 && off + 2 <= RAM_SIZE) {
            ram[off] = (byte) (val >>> 8);
            ram[off + 1] = (byte) val;
            return;
        }
        throw new EmuFault(String.format("Unmapped u16 write at 0x%08X (PC=0x%06X)", addr, pc));
    }

    public void writeU32(int addr, int val) {
        checkAlign(addr, 4);
        if (addr >= 0 && addr < ROM_SIZE) {
            throw new EmuFault(String.format("Illegal write to ROM flash at 0x%08X (PC=0x%06X)", addr, pc));
        }
        int off = addr - RAM_BASE;
        if (off >= 0 && off + 4 <= RAM_SIZE) {
            ram[off] = (byte) (val >>> 24);
            ram[off + 1] = (byte) (val >>> 16);
            ram[off + 2] = (byte) (val >>> 8);
            ram[off + 3] = (byte) val;
            return;
        }
        throw new EmuFault(String.format("Unmapped u32 write at 0x%08X (PC=0x%06X)", addr, pc));
    }

    public void writeF32(int addr, float val) {
        if (trapNanStores && !Float.isFinite(val)) {
            throw new EmuFault(String.format("Non-finite float store (%s) to 0x%08X (PC=0x%06X)", val, addr, pc));
        }
        writeU32(addr, Float.floatToRawIntBits(val));
    }

    // --- Execution ---

    private void setBranch(int target, boolean delayed, boolean inDelaySlot, int op, int curPc) {
        if (inDelaySlot) {
            throw new EmuFault(String.format("SH-2E illegal branch 0x%04X inside delay slot at 0x%06X", op, curPc));
        }
        branchTaken = true;
        branchTarget = target;
        branchDelayed = delayed;
    }

    private void execInsn(int op, int curPc, boolean inDelaySlot) {
        branchTaken = false;
        int hi = (op >>> 12) & 0xF;
        int n = (op >>> 8) & 0xF;
        int m = (op >>> 4) & 0xF;
        int lo = op & 0xF;
        int imm8 = op & 0xFF;

        switch (hi) {
            case 0x0 -> {
                if (op == 0x0009) return; // nop
                if (op == 0x000B) { setBranch(pr, true, inDelaySlot, op, curPc); return; } // rts
                if (op == 0x0008) { srT = 0; return; }
                if (op == 0x0018) { srT = 1; return; }
                if (op == 0x0028) { mach = 0; macl = 0; return; }
                if (op == 0x0019) { srM = srQ = srT = 0; return; }
                switch (lo) {
                    case 0x4 -> { writeU8(r[0] + r[n], r[m]); return; }
                    case 0x5 -> { writeU16(r[0] + r[n], r[m]); return; }
                    case 0x6 -> { writeU32(r[0] + r[n], r[m]); return; }
                    case 0x7 -> { macl = r[n] * r[m]; return; }
                    case 0xC -> { r[n] = (byte) readU8(r[0] + r[m]); return; }
                    case 0xD -> { r[n] = (short) readU16(r[0] + r[m]); return; }
                    case 0xE -> { r[n] = readU32(r[0] + r[m]); return; }
                }
                switch (imm8) {
                    case 0x02 -> { r[n] = (srM << 9) | (srQ << 8) | (srS << 1) | srT; return; }
                    case 0x12 -> { r[n] = gbr; return; }
                    case 0x22 -> { r[n] = vbr; return; }
                    case 0x0A -> { r[n] = mach; return; }
                    case 0x1A -> { r[n] = macl; return; }
                    case 0x2A -> { r[n] = pr; return; }
                    case 0x5A -> { r[n] = fpul; return; }
                    case 0x6A -> { r[n] = fpscr; return; }
                    case 0x29 -> { r[n] = srT; return; }
                    case 0x03 -> { pr = curPc + 4; setBranch(curPc + 4 + r[n], true, inDelaySlot, op, curPc); return; }
                    case 0x23 -> { setBranch(curPc + 4 + r[n], true, inDelaySlot, op, curPc); return; }
                }
                throw new EmuFault(String.format("Unimplemented 0xxx op 0x%04X at 0x%06X", op, curPc));
            }
            case 0x1 -> writeU32(r[n] + lo * 4, r[m]);
            case 0x2 -> {
                switch (lo) {
                    case 0x0 -> writeU8(r[n], r[m]);
                    case 0x1 -> writeU16(r[n], r[m]);
                    case 0x2 -> writeU32(r[n], r[m]);
                    case 0x4 -> { r[n] -= 1; writeU8(r[n], r[m]); }
                    case 0x5 -> { r[n] -= 2; writeU16(r[n], r[m]); }
                    case 0x6 -> { r[n] -= 4; writeU32(r[n], r[m]); }
                    case 0x7 -> { srQ = (r[n] >>> 31) & 1; srM = (r[m] >>> 31) & 1; srT = srQ ^ srM; }
                    case 0x8 -> srT = (r[n] & r[m]) == 0 ? 1 : 0;
                    case 0x9 -> r[n] &= r[m];
                    case 0xA -> r[n] ^= r[m];
                    case 0xB -> r[n] |= r[m];
                    case 0xC -> {
                        int t = r[n] ^ r[m];
                        srT = ((t & 0xFF) == 0 || ((t >>> 8) & 0xFF) == 0
                                || ((t >>> 16) & 0xFF) == 0 || ((t >>> 24) & 0xFF) == 0) ? 1 : 0;
                    }
                    case 0xD -> r[n] = ((r[m] & 0xFFFF) << 16) | ((r[n] >>> 16) & 0xFFFF);
                    case 0xE -> macl = (r[n] & 0xFFFF) * (r[m] & 0xFFFF);
                    case 0xF -> macl = ((short) r[n]) * ((short) r[m]);
                    default -> throw new EmuFault(String.format("Unimplemented 2xxx op 0x%04X at 0x%06X", op, curPc));
                }
            }
            case 0x3 -> {
                switch (lo) {
                    case 0x0 -> srT = r[n] == r[m] ? 1 : 0;
                    case 0x2 -> srT = Integer.compareUnsigned(r[n], r[m]) >= 0 ? 1 : 0;
                    case 0x3 -> srT = r[n] >= r[m] ? 1 : 0;
                    case 0x4 -> {
                        int oldQ = srQ;
                        srQ = (r[n] >>> 31) & 1;
                        r[n] = (r[n] << 1) | srT;
                        int tmp0 = r[n];
                        if (oldQ == srM) {
                            r[n] -= r[m];
                            int tmp1 = Integer.compareUnsigned(r[n], tmp0) > 0 ? 1 : 0;
                            srQ = srM == 0 ? (srQ ^ tmp1) : (srQ ^ (1 - tmp1));
                        } else {
                            r[n] += r[m];
                            int tmp1 = Integer.compareUnsigned(r[n], tmp0) < 0 ? 1 : 0;
                            srQ = srM == 0 ? (srQ ^ tmp1) : (srQ ^ (1 - tmp1));
                        }
                        srT = 1 - (srQ ^ srM);
                    }
                    case 0x5 -> {
                        long prod = Integer.toUnsignedLong(r[n]) * Integer.toUnsignedLong(r[m]);
                        mach = (int) (prod >>> 32);
                        macl = (int) prod;
                    }
                    case 0x6 -> srT = Integer.compareUnsigned(r[n], r[m]) > 0 ? 1 : 0;
                    case 0x7 -> srT = r[n] > r[m] ? 1 : 0;
                    case 0x8 -> r[n] -= r[m];
                    case 0xA -> {
                        long diff = Integer.toUnsignedLong(r[n]) - Integer.toUnsignedLong(r[m]) - srT;
                        srT = diff < 0 ? 1 : 0;
                        r[n] = (int) diff;
                    }
                    case 0xC -> r[n] += r[m];
                    case 0xD -> {
                        long prod = ((long) r[n]) * ((long) r[m]);
                        mach = (int) (prod >>> 32);
                        macl = (int) prod;
                    }
                    case 0xE -> {
                        long sum = Integer.toUnsignedLong(r[n]) + Integer.toUnsignedLong(r[m]) + srT;
                        srT = (sum >>> 32) != 0 ? 1 : 0;
                        r[n] = (int) sum;
                    }
                    default -> throw new EmuFault(String.format("Unimplemented 3xxx op 0x%04X at 0x%06X", op, curPc));
                }
            }
            case 0x4 -> {
                switch (imm8) {
                    case 0x00 -> { srT = (r[n] >>> 31) & 1; r[n] <<= 1; }
                    case 0x01 -> { srT = r[n] & 1; r[n] >>>= 1; }
                    case 0x04 -> { srT = (r[n] >>> 31) & 1; r[n] = (r[n] << 1) | srT; }
                    case 0x05 -> { srT = r[n] & 1; r[n] = (r[n] >>> 1) | (srT << 31); }
                    case 0x08 -> r[n] <<= 2;
                    case 0x09 -> r[n] >>>= 2;
                    case 0x10 -> { r[n] -= 1; srT = r[n] == 0 ? 1 : 0; }
                    case 0x11 -> srT = r[n] >= 0 ? 1 : 0;
                    case 0x15 -> srT = r[n] > 0 ? 1 : 0;
                    case 0x18 -> r[n] <<= 8;
                    case 0x19 -> r[n] >>>= 8;
                    case 0x20 -> { srT = (r[n] >>> 31) & 1; r[n] <<= 1; }
                    case 0x21 -> { srT = r[n] & 1; r[n] >>= 1; }
                    case 0x24 -> { int t = (r[n] >>> 31) & 1; r[n] = (r[n] << 1) | srT; srT = t; }
                    case 0x25 -> { int t = r[n] & 1; r[n] = (r[n] >>> 1) | (srT << 31); srT = t; }
                    case 0x28 -> r[n] <<= 16;
                    case 0x29 -> r[n] >>>= 16;
                    case 0x0B -> { pr = curPc + 4; setBranch(r[n], true, inDelaySlot, op, curPc); }
                    case 0x2B -> setBranch(r[n], true, inDelaySlot, op, curPc);
                    case 0x02 -> { r[n] -= 4; writeU32(r[n], mach); }
                    case 0x12 -> { r[n] -= 4; writeU32(r[n], macl); }
                    case 0x22 -> { r[n] -= 4; writeU32(r[n], pr); }
                    case 0x52 -> { r[n] -= 4; writeU32(r[n], fpul); }
                    case 0x62 -> { r[n] -= 4; writeU32(r[n], fpscr); }
                    case 0x03 -> { r[n] -= 4; writeU32(r[n], (srM << 9) | (srQ << 8) | (srS << 1) | srT); }
                    case 0x13 -> { r[n] -= 4; writeU32(r[n], gbr); }
                    case 0x23 -> { r[n] -= 4; writeU32(r[n], vbr); }
                    case 0x06 -> { mach = readU32(r[n]); r[n] += 4; }
                    case 0x16 -> { macl = readU32(r[n]); r[n] += 4; }
                    case 0x26 -> { pr = readU32(r[n]); r[n] += 4; }
                    case 0x56 -> { fpul = readU32(r[n]); r[n] += 4; }
                    case 0x66 -> { fpscr = readU32(r[n]); r[n] += 4; }
                    case 0x07 -> {
                        int v = readU32(r[n]); r[n] += 4;
                        srM = (v >>> 9) & 1; srQ = (v >>> 8) & 1; srS = (v >>> 1) & 1; srT = v & 1;
                    }
                    case 0x17 -> { gbr = readU32(r[n]); r[n] += 4; }
                    case 0x27 -> { vbr = readU32(r[n]); r[n] += 4; }
                    case 0x0A -> mach = r[n];
                    case 0x1A -> macl = r[n];
                    case 0x2A -> pr = r[n];
                    case 0x5A -> fpul = r[n];
                    case 0x6A -> fpscr = r[n];
                    case 0x0E -> {
                        int v = r[n];
                        srM = (v >>> 9) & 1; srQ = (v >>> 8) & 1; srS = (v >>> 1) & 1; srT = v & 1;
                    }
                    case 0x1E -> gbr = r[n];
                    case 0x2E -> vbr = r[n];
                    default -> throw new EmuFault(String.format("Unimplemented 4xxx op 0x%04X at 0x%06X", op, curPc));
                }
            }
            case 0x5 -> r[n] = readU32(r[m] + lo * 4);
            case 0x6 -> {
                switch (lo) {
                    case 0x0 -> r[n] = (byte) readU8(r[m]);
                    case 0x1 -> r[n] = (short) readU16(r[m]);
                    case 0x2 -> r[n] = readU32(r[m]);
                    case 0x3 -> r[n] = r[m];
                    case 0x4 -> { int v = (byte) readU8(r[m]); if (n != m) r[m] += 1; r[n] = v; }
                    case 0x5 -> { int v = (short) readU16(r[m]); if (n != m) r[m] += 2; r[n] = v; }
                    case 0x6 -> { int v = readU32(r[m]); if (n != m) r[m] += 4; r[n] = v; }
                    case 0x7 -> r[n] = ~r[m];
                    case 0x8 -> r[n] = (r[m] & 0xFFFF0000) | ((r[m] & 0xFF) << 8) | ((r[m] >>> 8) & 0xFF);
                    case 0x9 -> r[n] = ((r[m] & 0xFFFF) << 16) | ((r[m] >>> 16) & 0xFFFF);
                    case 0xA -> { int t = r[m] + srT; srT = (r[m] != 0 || srT != 0) ? 1 : 0; r[n] = -t; }
                    case 0xB -> r[n] = -r[m];
                    case 0xC -> r[n] = r[m] & 0xFF;
                    case 0xD -> r[n] = r[m] & 0xFFFF;
                    case 0xE -> r[n] = (byte) r[m];
                    case 0xF -> r[n] = (short) r[m];
                }
            }
            case 0x7 -> r[n] += (byte) imm8;
            case 0x8 -> {
                switch (n) {
                    case 0x0 -> writeU8(r[m] + lo, r[0]);
                    case 0x1 -> writeU16(r[m] + lo * 2, r[0]);
                    case 0x4 -> r[0] = (byte) readU8(r[m] + lo);
                    case 0x5 -> r[0] = (short) readU16(r[m] + lo * 2);
                    case 0x8 -> srT = r[0] == (byte) imm8 ? 1 : 0;
                    case 0x9 -> { if (srT == 1) setBranch(curPc + 4 + ((byte) imm8) * 2, false, inDelaySlot, op, curPc); }
                    case 0xB -> { if (srT == 0) setBranch(curPc + 4 + ((byte) imm8) * 2, false, inDelaySlot, op, curPc); }
                    case 0xD -> { if (srT == 1) setBranch(curPc + 4 + ((byte) imm8) * 2, true, inDelaySlot, op, curPc); }
                    case 0xF -> { if (srT == 0) setBranch(curPc + 4 + ((byte) imm8) * 2, true, inDelaySlot, op, curPc); }
                    default -> throw new EmuFault(String.format("Unimplemented 8xxx op 0x%04X at 0x%06X", op, curPc));
                }
            }
            case 0x9 -> r[n] = (short) readU16(curPc + 4 + imm8 * 2);
            case 0xA -> {
                int disp = op & 0xFFF;
                if ((disp & 0x800) != 0) disp -= 0x1000;
                setBranch(curPc + 4 + disp * 2, true, inDelaySlot, op, curPc);
            }
            case 0xB -> {
                int disp = op & 0xFFF;
                if ((disp & 0x800) != 0) disp -= 0x1000;
                pr = curPc + 4;
                setBranch(curPc + 4 + disp * 2, true, inDelaySlot, op, curPc);
            }
            case 0xC -> {
                switch (n) {
                    case 0x0 -> writeU8(gbr + imm8, r[0]);
                    case 0x1 -> writeU16(gbr + imm8 * 2, r[0]);
                    case 0x2 -> writeU32(gbr + imm8 * 4, r[0]);
                    case 0x4 -> r[0] = (byte) readU8(gbr + imm8);
                    case 0x5 -> r[0] = (short) readU16(gbr + imm8 * 2);
                    case 0x6 -> r[0] = readU32(gbr + imm8 * 4);
                    case 0x7 -> r[0] = ((curPc + 4) & ~3) + imm8 * 4;
                    case 0x8 -> srT = (r[0] & imm8) == 0 ? 1 : 0;
                    case 0x9 -> r[0] &= imm8;
                    case 0xA -> r[0] ^= imm8;
                    case 0xB -> r[0] |= imm8;
                    case 0xC -> srT = (readU8(gbr + r[0]) & imm8) == 0 ? 1 : 0;
                    case 0xD -> { int a = gbr + r[0]; writeU8(a, readU8(a) & imm8); }
                    case 0xE -> { int a = gbr + r[0]; writeU8(a, readU8(a) ^ imm8); }
                    case 0xF -> { int a = gbr + r[0]; writeU8(a, readU8(a) | imm8); }
                    default -> throw new EmuFault(String.format("Unimplemented Cxxx op 0x%04X at 0x%06X", op, curPc));
                }
            }
            case 0xD -> r[n] = readU32(((curPc + 4) & ~3) + imm8 * 4);
            case 0xE -> r[n] = (byte) imm8;
            case 0xF -> {
                switch (lo) {
                    case 0x0 -> fr[n] = fr[n] + fr[m];
                    case 0x1 -> fr[n] = fr[n] - fr[m];
                    case 0x2 -> fr[n] = fr[n] * fr[m];
                    case 0x3 -> {
                        if (fr[m] == 0.0f) {
                            throw new EmuFault(String.format("FPU divide-by-zero at 0x%06X", curPc));
                        }
                        fr[n] = fr[n] / fr[m];
                    }
                    case 0x4 -> srT = (!Float.isNaN(fr[n]) && !Float.isNaN(fr[m]) && fr[n] == fr[m]) ? 1 : 0;
                    case 0x5 -> srT = (!Float.isNaN(fr[n]) && !Float.isNaN(fr[m]) && fr[n] > fr[m]) ? 1 : 0;
                    case 0x6 -> fr[n] = readF32(r[0] + r[m]);
                    case 0x7 -> writeF32(r[0] + r[n], fr[m]);
                    case 0x8 -> fr[n] = readF32(r[m]);
                    case 0x9 -> { fr[n] = readF32(r[m]); r[m] += 4; }
                    case 0xA -> writeF32(r[n], fr[m]);
                    case 0xB -> { r[n] -= 4; writeF32(r[n], fr[m]); }
                    case 0xC -> fr[n] = fr[m];
                    case 0xE -> fr[n] = fr[n] + fr[0] * fr[m];
                    case 0xD -> {
                        switch (m) {
                            case 0x0 -> fr[n] = Float.intBitsToFloat(fpul);
                            case 0x1 -> fpul = Float.floatToRawIntBits(fr[n]);
                            case 0x2 -> fr[n] = (float) fpul;
                            case 0x3 -> {
                                float v = fr[n];
                                if (Float.isNaN(v)) fpul = 0x80000000;
                                else if (v >= 2147483647.0f) fpul = 0x7FFFFFFF;
                                else if (v <= -2147483648.0f) fpul = 0x80000000;
                                else fpul = (int) v;
                            }
                            case 0x4 -> fr[n] = -fr[n];
                            case 0x5 -> fr[n] = Math.abs(fr[n]);
                            case 0x6 -> {
                                if (fr[n] < 0.0f) throw new EmuFault(String.format("fsqrt of negative at 0x%06X", curPc));
                                fr[n] = (float) Math.sqrt(fr[n]);
                            }
                            case 0x8 -> fr[n] = 0.0f;
                            case 0x9 -> fr[n] = 1.0f;
                            default -> throw new EmuFault(String.format("Unimplemented FxxD op 0x%04X at 0x%06X", op, curPc));
                        }
                    }
                    default -> throw new EmuFault(String.format("Unimplemented Fxxx op 0x%04X at 0x%06X", op, curPc));
                }
            }
            default -> throw new EmuFault(String.format("Unreachable op 0x%04X at 0x%06X", op, curPc));
        }
    }

    public CallReport call(int entryPc) {
        return call(entryPc, 50_000, true, 0);
    }

    public CallReport call(int entryPc, int maxSteps, boolean checkAbi) {
        return call(entryPc, maxSteps, checkAbi, 0);
    }

    public CallReport call(int entryPc, int maxSteps, boolean checkAbi, int isrStressStride) {
        int savedSp = r[15];
        int minSp = savedSp;
        int savedGbr = gbr;
        int[] savedCalleeR = new int[7];
        System.arraycopy(r, 8, savedCalleeR, 0, 7);
        int[] savedCalleeFr = new int[4];
        for (int i = 0; i < 4; i++) savedCalleeFr[i] = Float.floatToRawIntBits(fr[12 + i]);

        pr = RETURN_SENTINEL;
        pc = entryPc;
        int steps = 0;
        int isrCount = 0;

        while (pc != RETURN_SENTINEL) {
            if (steps >= maxSteps) {
                throw new EmuFault(String.format("Watchdog tripped after %d instructions (entry=0x%06X, PC=0x%06X)",
                        maxSteps, entryPc, pc));
            }
            if (isrStressStride > 0 && (steps % isrStressStride) == 0) {
                isrCount++;
                // SH-2E has no red zone: poison 64 bytes below current r15 to trap any below-SP access
                int off = (r[15] - 64) - RAM_BASE;
                if (off >= 0 && off + 64 <= RAM_SIZE) {
                    Arrays.fill(ram, off, off + 64, (byte) 0xA5);
                }
            }
            int curPc = pc;
            int op = readU16(curPc);
            steps++;
            totalSteps++;
            execInsn(op, curPc, false);
            if (r[15] < minSp) minSp = r[15];
            if (!branchTaken) {
                pc = curPc + 2;
            } else {
                int target = branchTarget;
                if (branchDelayed) {
                    int dsPc = curPc + 2;
                    int dsOp = readU16(dsPc);
                    steps++;
                    totalSteps++;
                    execInsn(dsOp, dsPc, true);
                    if (r[15] < minSp) minSp = r[15];
                }
                pc = target;
            }
        }

        int stackDelta = r[15] - savedSp;
        int maxStackDepth = Math.max(0, savedSp - minSp);
        List<String> clobbered = new ArrayList<>();
        if (checkAbi) {
            if (stackDelta != 0) clobbered.add("r15(delta=" + stackDelta + ")");
            if (gbr != savedGbr) clobbered.add(String.format("gbr(0x%08X->0x%08X)", savedGbr, gbr));
            for (int i = 0; i < 7; i++) {
                if (r[8 + i] != savedCalleeR[i]) clobbered.add("r" + (8 + i));
            }
            for (int i = 0; i < 4; i++) {
                if (Float.floatToRawIntBits(fr[12 + i]) != savedCalleeFr[i]) clobbered.add("fr" + (12 + i));
            }
        }
        return new CallReport(entryPc, steps, r[0], fr[0], stackDelta, maxStackDepth, isrCount, List.copyOf(clobbered));
    }
}
