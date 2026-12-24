#!/usr/bin/env python3
"""
Deterministic Renesas SH-2E (SH7058) Big-Endian CPU + Single-Precision FPU Emulator.

Loads a real 1 MiB Subaru Denso SH7058 ROM (0x000000..0x0FFFFF) plus 64 KiB on-chip RAM
(0xFFFF0000..0xFFFFFFFF) and executes actual SH-2E machine code with strict safety checks:
  - Flash write protection (any store to 0x000000..0x0FFFFF raises EmuFault)
  - Out-of-bounds memory access detection (unmapped address -> EmuFault)
  - SH-2E delay-slot execution & branch-in-delay-slot hazard detection
  - ABI verification on function return: stack pointer (r15), callee-saved r8..r14,
    fr12..fr15, and GBR preservation checks
  - Instruction-count watchdog (prevents infinite loops / runaway patches)
  - Optional NaN/Inf float store tripwire

Designed to validate stock 2015 STI (AE5R100V / AE5R200V) routines AND custom SH-2E
patches (Speed Density, D10 Flex Fuel, D11 Fuel Rail Pressure, Rotational Idle) in full
ROM context before a single byte is ever flashed to real hardware.
"""

from __future__ import annotations

import math
import struct
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Set, Tuple

ROM_SIZE = 0x100000
RAM_BASE = 0xFFFF0000
RAM_SIZE = 0x10000
RETURN_SENTINEL = 0x00FFFFFE  # Unmapped even sentinel address pushed as PR for top-level call


class EmuFault(RuntimeError):
    """Raised on illegal instruction, unmapped memory, flash write, ABI violation, or timeout."""


def u32(x: int) -> int:
    return x & 0xFFFFFFFF


def s32(x: int) -> int:
    x &= 0xFFFFFFFF
    return x - 0x100000000 if x & 0x80000000 else x


def s16(x: int) -> int:
    x &= 0xFFFF
    return x - 0x10000 if x & 0x8000 else x


def s8(x: int) -> int:
    x &= 0xFF
    return x - 0x100 if x & 0x80 else x


def f32(x: float) -> float:
    return struct.unpack(">f", struct.pack(">f", x))[0]


def f32_to_u32(x: float) -> int:
    return struct.unpack(">I", struct.pack(">f", x))[0]


def u32_to_f32(x: int) -> float:
    return struct.unpack(">f", struct.pack(">I", x & 0xFFFFFFFF))[0]


@dataclass
class CallReport:
    entry_pc: int
    steps: int
    r0: int
    fr0: float
    stack_delta: int
    max_stack_depth: int = 0
    isr_preemptions_tested: int = 0
    clobbered_regs: List[str] = field(default_factory=list)
    writes: List[Tuple[int, int, int]] = field(default_factory=list)  # (pc, addr, size)


class Sh2eEmulator:
    """Renesas SH-2E (SH7058) big-endian CPU + FPU emulator."""

    def __init__(self, rom: bytes, trap_nan_stores: bool = True) -> None:
        if len(rom) != ROM_SIZE:
            raise ValueError(f"Expected 1 MiB (0x100000) ROM, got {len(rom)} bytes")
        self.rom = bytearray(rom)
        self.ram = bytearray(RAM_SIZE)
        self.trap_nan_stores = trap_nan_stores
        self.r: List[int] = [0] * 16
        self.fr: List[float] = [0.0] * 16
        self.pc: int = 0
        self.pr: int = 0
        self.gbr: int = 0
        self.vbr: int = 0
        self.sr_t: int = 0
        self.sr_s: int = 0
        self.sr_q: int = 0
        self.sr_m: int = 0
        self.mach: int = 0
        self.macl: int = 0
        self.fpul: int = 0
        self.fpscr: int = 0x00040001
        self.steps: int = 0
        self.record_writes: bool = False
        self.writes: List[Tuple[int, int, int]] = []
        self._trace_hook = None
        # Default stack top inside SH7058 RAM (matches AE5R100V reset SP 0xFFFFBFA0)
        self.r[15] = 0xFFFFBFA0

    # --- Memory helpers ---

    def _check_align(self, addr: int, size: int) -> None:
        if (addr & (size - 1)) != 0:
            raise EmuFault(f"Unaligned {size}-byte access at 0x{addr:08X} (PC=0x{self.pc:06X})")

    def read_u8(self, addr: int) -> int:
        addr &= 0xFFFFFFFF
        if addr < ROM_SIZE:
            return self.rom[addr]
        if RAM_BASE <= addr < RAM_BASE + RAM_SIZE:
            return self.ram[addr - RAM_BASE]
        raise EmuFault(f"Unmapped u8 read at 0x{addr:08X} (PC=0x{self.pc:06X})")

    def read_u16(self, addr: int) -> int:
        addr &= 0xFFFFFFFF
        self._check_align(addr, 2)
        if addr + 2 <= ROM_SIZE:
            return struct.unpack_from(">H", self.rom, addr)[0]
        if RAM_BASE <= addr and addr + 2 <= RAM_BASE + RAM_SIZE:
            return struct.unpack_from(">H", self.ram, addr - RAM_BASE)[0]
        raise EmuFault(f"Unmapped u16 read at 0x{addr:08X} (PC=0x{self.pc:06X})")

    def read_u32(self, addr: int) -> int:
        addr &= 0xFFFFFFFF
        self._check_align(addr, 4)
        if addr + 4 <= ROM_SIZE:
            return struct.unpack_from(">I", self.rom, addr)[0]
        if RAM_BASE <= addr and addr + 4 <= RAM_BASE + RAM_SIZE:
            return struct.unpack_from(">I", self.ram, addr - RAM_BASE)[0]
        raise EmuFault(f"Unmapped u32 read at 0x{addr:08X} (PC=0x{self.pc:06X})")

    def read_f32(self, addr: int) -> float:
        return u32_to_f32(self.read_u32(addr))

    def write_u8(self, addr: int, val: int) -> None:
        addr &= 0xFFFFFFFF
        if addr < ROM_SIZE:
            raise EmuFault(f"Illegal write to ROM flash at 0x{addr:08X} (PC=0x{self.pc:06X})")
        if RAM_BASE <= addr < RAM_BASE + RAM_SIZE:
            self.ram[addr - RAM_BASE] = val & 0xFF
            if self.record_writes:
                self.writes.append((self.pc, addr, 1))
            return
        raise EmuFault(f"Unmapped u8 write at 0x{addr:08X} (PC=0x{self.pc:06X})")

    def write_u16(self, addr: int, val: int) -> None:
        addr &= 0xFFFFFFFF
        self._check_align(addr, 2)
        if addr < ROM_SIZE:
            raise EmuFault(f"Illegal write to ROM flash at 0x{addr:08X} (PC=0x{self.pc:06X})")
        if RAM_BASE <= addr and addr + 2 <= RAM_BASE + RAM_SIZE:
            struct.pack_into(">H", self.ram, addr - RAM_BASE, val & 0xFFFF)
            if self.record_writes:
                self.writes.append((self.pc, addr, 2))
            return
        raise EmuFault(f"Unmapped u16 write at 0x{addr:08X} (PC=0x{self.pc:06X})")

    def write_u32(self, addr: int, val: int) -> None:
        addr &= 0xFFFFFFFF
        self._check_align(addr, 4)
        if addr < ROM_SIZE:
            raise EmuFault(f"Illegal write to ROM flash at 0x{addr:08X} (PC=0x{self.pc:06X})")
        if RAM_BASE <= addr and addr + 4 <= RAM_BASE + RAM_SIZE:
            struct.pack_into(">I", self.ram, addr - RAM_BASE, val & 0xFFFFFFFF)
            if self.record_writes:
                self.writes.append((self.pc, addr, 4))
            return
        raise EmuFault(f"Unmapped u32 write at 0x{addr:08X} (PC=0x{self.pc:06X})")

    def write_f32(self, addr: int, val: float) -> None:
        if self.trap_nan_stores and (math.isnan(val) or math.isinf(val)):
            raise EmuFault(f"Non-finite float store ({val}) to 0x{addr:08X} at PC=0x{self.pc:06X}")
        self.write_u32(addr, f32_to_u32(val))

    # --- Execution ---

    def _exec_insn(self, op: int, pc: int, in_delay_slot: bool) -> Optional[Tuple[int, bool]]:
        """
        Execute one 16-bit SH-2E instruction at `pc`.
        Returns None for fallthrough (next = pc + 2),
        or (target_pc, has_delay_slot) for control transfer.
        """
        hi = (op >> 12) & 0xF
        n = (op >> 8) & 0xF
        m = (op >> 4) & 0xF
        lo = op & 0xF
        imm8 = op & 0xFF
        r = self.r
        fr = self.fr

        def branch(target: int, delayed: bool) -> Tuple[int, bool]:
            if in_delay_slot:
                raise EmuFault(f"SH-2E illegal branch instruction 0x{op:04X} inside delay slot at 0x{pc:06X}")
            return (u32(target), delayed)

        # ---- Group 0: 0xxx ----
        if hi == 0x0:
            if op == 0x0009:  # nop
                return None
            if op == 0x000B:  # rts
                return branch(self.pr, True)
            if op == 0x0008:  # clrt
                self.sr_t = 0
                return None
            if op == 0x0018:  # sett
                self.sr_t = 1
                return None
            if op == 0x0028:  # clrmac
                self.mach = 0
                self.macl = 0
                return None
            if op == 0x0019:  # div0u
                self.sr_m = self.sr_q = self.sr_t = 0
                return None
            if lo == 0x4:  # mov.b Rm, @(R0, Rn)
                self.write_u8(u32(r[0] + r[n]), r[m])
                return None
            if lo == 0x5:  # mov.w Rm, @(R0, Rn)
                self.write_u16(u32(r[0] + r[n]), r[m])
                return None
            if lo == 0x6:  # mov.l Rm, @(R0, Rn)
                self.write_u32(u32(r[0] + r[n]), r[m])
                return None
            if lo == 0x7:  # mul.l Rm, Rn
                self.macl = u32(s32(r[n]) * s32(r[m]))
                return None
            if lo == 0xC:  # mov.b @(R0, Rm), Rn
                r[n] = u32(s8(self.read_u8(u32(r[0] + r[m]))))
                return None
            if lo == 0xD:  # mov.w @(R0, Rm), Rn
                r[n] = u32(s16(self.read_u16(u32(r[0] + r[m]))))
                return None
            if lo == 0xE:  # mov.l @(R0, Rm), Rn
                r[n] = self.read_u32(u32(r[0] + r[m]))
                return None
            if imm8 == 0x02:  # stc SR, Rn
                r[n] = (self.sr_m << 9) | (self.sr_q << 8) | (self.sr_s << 1) | self.sr_t
                return None
            if imm8 == 0x12:  # stc GBR, Rn
                r[n] = self.gbr
                return None
            if imm8 == 0x22:  # stc VBR, Rn
                r[n] = self.vbr
                return None
            if imm8 == 0x0A:  # sts MACH, Rn
                r[n] = self.mach
                return None
            if imm8 == 0x1A:  # sts MACL, Rn
                r[n] = self.macl
                return None
            if imm8 == 0x2A:  # sts PR, Rn
                r[n] = self.pr
                return None
            if imm8 == 0x5A:  # sts FPUL, Rn
                r[n] = self.fpul
                return None
            if imm8 == 0x6A:  # sts FPSCR, Rn
                r[n] = self.fpscr
                return None
            if imm8 == 0x29:  # movt Rn
                r[n] = self.sr_t
                return None
            if imm8 == 0x03:  # bsrf Rn
                self.pr = u32(pc + 4)
                return branch(pc + 4 + s32(r[n]), True)
            if imm8 == 0x23:  # braf Rn
                return branch(pc + 4 + s32(r[n]), True)
            raise EmuFault(f"Unimplemented 0xxx op 0x{op:04X} at 0x{pc:06X}")

        # ---- Group 1: mov.l Rm, @(disp*4, Rn) ----
        if hi == 0x1:
            self.write_u32(u32(r[n] + lo * 4), r[m])
            return None

        # ---- Group 2: 2xxx ----
        if hi == 0x2:
            if lo == 0x0:  # mov.b Rm, @Rn
                self.write_u8(r[n], r[m])
            elif lo == 0x1:  # mov.w Rm, @Rn
                self.write_u16(r[n], r[m])
            elif lo == 0x2:  # mov.l Rm, @Rn
                self.write_u32(r[n], r[m])
            elif lo == 0x4:  # mov.b Rm, @-Rn
                r[n] = u32(r[n] - 1)
                self.write_u8(r[n], r[m])
            elif lo == 0x5:  # mov.w Rm, @-Rn
                r[n] = u32(r[n] - 2)
                self.write_u16(r[n], r[m])
            elif lo == 0x6:  # mov.l Rm, @-Rn
                r[n] = u32(r[n] - 4)
                self.write_u32(r[n], r[m])
            elif lo == 0x7:  # div0s Rm, Rn
                self.sr_q = (r[n] >> 31) & 1
                self.sr_m = (r[m] >> 31) & 1
                self.sr_t = self.sr_q ^ self.sr_m
            elif lo == 0x8:  # tst Rm, Rn
                self.sr_t = 1 if (r[n] & r[m]) == 0 else 0
            elif lo == 0x9:  # and Rm, Rn
                r[n] = u32(r[n] & r[m])
            elif lo == 0xA:  # xor Rm, Rn
                r[n] = u32(r[n] ^ r[m])
            elif lo == 0xB:  # or Rm, Rn
                r[n] = u32(r[n] | r[m])
            elif lo == 0xC:  # cmp/str Rm, Rn
                t = r[n] ^ r[m]
                self.sr_t = 1 if any(((t >> s) & 0xFF) == 0 for s in (0, 8, 16, 24)) else 0
            elif lo == 0xD:  # xtrct Rm, Rn
                r[n] = u32(((r[m] & 0xFFFF) << 16) | ((r[n] >> 16) & 0xFFFF))
            elif lo == 0xE:  # mulu.w Rm, Rn
                self.macl = u32((r[n] & 0xFFFF) * (r[m] & 0xFFFF))
            elif lo == 0xF:  # muls.w Rm, Rn
                self.macl = u32(s16(r[n]) * s16(r[m]))
            else:
                raise EmuFault(f"Unimplemented 2xxx op 0x{op:04X} at 0x{pc:06X}")
            return None

        # ---- Group 3: 3xxx ----
        if hi == 0x3:
            if lo == 0x0:  # cmp/eq Rm, Rn
                self.sr_t = 1 if r[n] == r[m] else 0
            elif lo == 0x2:  # cmp/hs Rm, Rn (unsigned >=)
                self.sr_t = 1 if r[n] >= r[m] else 0
            elif lo == 0x3:  # cmp/ge Rm, Rn (signed >=)
                self.sr_t = 1 if s32(r[n]) >= s32(r[m]) else 0
            elif lo == 0x4:  # div1 Rm, Rn
                old_q = self.sr_q
                self.sr_q = (r[n] >> 31) & 1
                r[n] = u32((r[n] << 1) | self.sr_t)
                tmp0 = r[n]
                if old_q == 0:
                    if self.sr_m == 0:
                        r[n] = u32(r[n] - r[m])
                        tmp1 = 1 if r[n] > tmp0 else 0
                        self.sr_q = (self.sr_q ^ tmp1)
                    else:
                        r[n] = u32(r[n] + r[m])
                        tmp1 = 1 if r[n] < tmp0 else 0
                        self.sr_q = 1 - (self.sr_q ^ tmp1)
                else:
                    if self.sr_m == 0:
                        r[n] = u32(r[n] + r[m])
                        tmp1 = 1 if r[n] < tmp0 else 0
                        self.sr_q = (self.sr_q ^ tmp1)
                    else:
                        r[n] = u32(r[n] - r[m])
                        tmp1 = 1 if r[n] > tmp0 else 0
                        self.sr_q = 1 - (self.sr_q ^ tmp1)
                self.sr_t = 1 if (self.sr_q == self.sr_m) else 0
            elif lo == 0x5:  # dmulu.l Rm, Rn
                prod = r[n] * r[m]
                self.mach = u32(prod >> 32)
                self.macl = u32(prod)
            elif lo == 0x6:  # cmp/hi Rm, Rn (unsigned >)
                self.sr_t = 1 if r[n] > r[m] else 0
            elif lo == 0x7:  # cmp/gt Rm, Rn (signed >)
                self.sr_t = 1 if s32(r[n]) > s32(r[m]) else 0
            elif lo == 0x8:  # sub Rm, Rn
                r[n] = u32(r[n] - r[m])
            elif lo == 0xA:  # subc Rm, Rn
                tmp1 = u32(r[n] - r[m])
                tmp0 = r[n]
                r[n] = u32(tmp1 - self.sr_t)
                c = 1 if tmp0 < tmp1 else 0
                if tmp1 < r[n]:
                    c = 1
                self.sr_t = c
            elif lo == 0xC:  # add Rm, Rn
                r[n] = u32(r[n] + r[m])
            elif lo == 0xD:  # dmuls.l Rm, Rn
                prod = s32(r[n]) * s32(r[m])
                self.mach = u32(prod >> 32)
                self.macl = u32(prod)
            elif lo == 0xE:  # addc Rm, Rn
                tmp = r[n] + r[m] + self.sr_t
                self.sr_t = 1 if tmp > 0xFFFFFFFF else 0
                r[n] = u32(tmp)
            else:
                raise EmuFault(f"Unimplemented 3xxx op 0x{op:04X} at 0x{pc:06X}")
            return None

        # ---- Group 4: 4xxx ----
        if hi == 0x4:
            if imm8 == 0x00:  # shll Rn
                self.sr_t = (r[n] >> 31) & 1
                r[n] = u32(r[n] << 1)
            elif imm8 == 0x01:  # shlr Rn
                self.sr_t = r[n] & 1
                r[n] = u32(r[n] >> 1)
            elif imm8 == 0x04:  # rotl Rn
                self.sr_t = (r[n] >> 31) & 1
                r[n] = u32((r[n] << 1) | self.sr_t)
            elif imm8 == 0x05:  # rotr Rn
                self.sr_t = r[n] & 1
                r[n] = u32((r[n] >> 1) | (self.sr_t << 31))
            elif imm8 == 0x08:  # shll2 Rn
                r[n] = u32(r[n] << 2)
            elif imm8 == 0x09:  # shlr2 Rn
                r[n] = u32(r[n] >> 2)
            elif imm8 == 0x18:  # shll8 Rn
                r[n] = u32(r[n] << 8)
            elif imm8 == 0x19:  # shlr8 Rn
                r[n] = u32(r[n] >> 8)
            elif imm8 == 0x28:  # shll16 Rn
                r[n] = u32(r[n] << 16)
            elif imm8 == 0x29:  # shlr16 Rn
                r[n] = u32(r[n] >> 16)
            elif imm8 == 0x20:  # shal Rn
                self.sr_t = (r[n] >> 31) & 1
                r[n] = u32(r[n] << 1)
            elif imm8 == 0x21:  # shar Rn
                self.sr_t = r[n] & 1
                r[n] = u32(s32(r[n]) >> 1)
            elif imm8 == 0x24:  # rotcl Rn
                new_t = (r[n] >> 31) & 1
                r[n] = u32((r[n] << 1) | self.sr_t)
                self.sr_t = new_t
            elif imm8 == 0x25:  # rotcr Rn
                new_t = r[n] & 1
                r[n] = u32((r[n] >> 1) | (self.sr_t << 31))
                self.sr_t = new_t
            elif imm8 == 0x10:  # dt Rn
                r[n] = u32(r[n] - 1)
                self.sr_t = 1 if r[n] == 0 else 0
            elif imm8 == 0x11:  # cmp/pz Rn
                self.sr_t = 1 if s32(r[n]) >= 0 else 0
            elif imm8 == 0x15:  # cmp/pl Rn
                self.sr_t = 1 if s32(r[n]) > 0 else 0
            elif imm8 == 0x0B:  # jsr @Rn
                self.pr = u32(pc + 4)
                return branch(r[n], True)
            elif imm8 == 0x2B:  # jmp @Rn
                return branch(r[n], True)
            elif imm8 == 0x02:  # sts.l MACH, @-Rn
                r[n] = u32(r[n] - 4); self.write_u32(r[n], self.mach)
            elif imm8 == 0x12:  # sts.l MACL, @-Rn
                r[n] = u32(r[n] - 4); self.write_u32(r[n], self.macl)
            elif imm8 == 0x22:  # sts.l PR, @-Rn
                r[n] = u32(r[n] - 4); self.write_u32(r[n], self.pr)
            elif imm8 == 0x52:  # sts.l FPUL, @-Rn
                r[n] = u32(r[n] - 4); self.write_u32(r[n], self.fpul)
            elif imm8 == 0x62:  # sts.l FPSCR, @-Rn
                r[n] = u32(r[n] - 4); self.write_u32(r[n], self.fpscr)
            elif imm8 == 0x03:  # stc.l SR, @-Rn
                r[n] = u32(r[n] - 4)
                self.write_u32(r[n], (self.sr_m << 9) | (self.sr_q << 8) | (self.sr_s << 1) | self.sr_t)
            elif imm8 == 0x13:  # stc.l GBR, @-Rn
                r[n] = u32(r[n] - 4); self.write_u32(r[n], self.gbr)
            elif imm8 == 0x23:  # stc.l VBR, @-Rn
                r[n] = u32(r[n] - 4); self.write_u32(r[n], self.vbr)
            elif imm8 == 0x06:  # lds.l @Rn+, MACH
                self.mach = self.read_u32(r[n]); r[n] = u32(r[n] + 4)
            elif imm8 == 0x16:  # lds.l @Rn+, MACL
                self.macl = self.read_u32(r[n]); r[n] = u32(r[n] + 4)
            elif imm8 == 0x26:  # lds.l @Rn+, PR
                self.pr = self.read_u32(r[n]); r[n] = u32(r[n] + 4)
            elif imm8 == 0x56:  # lds.l @Rn+, FPUL
                self.fpul = self.read_u32(r[n]); r[n] = u32(r[n] + 4)
            elif imm8 == 0x66:  # lds.l @Rn+, FPSCR
                self.fpscr = self.read_u32(r[n]); r[n] = u32(r[n] + 4)
            elif imm8 == 0x07:  # ldc.l @Rn+, SR
                v = self.read_u32(r[n]); r[n] = u32(r[n] + 4)
                self.sr_m = (v >> 9) & 1; self.sr_q = (v >> 8) & 1; self.sr_s = (v >> 1) & 1; self.sr_t = v & 1
            elif imm8 == 0x17:  # ldc.l @Rn+, GBR
                self.gbr = self.read_u32(r[n]); r[n] = u32(r[n] + 4)
            elif imm8 == 0x27:  # ldc.l @Rn+, VBR
                self.vbr = self.read_u32(r[n]); r[n] = u32(r[n] + 4)
            elif imm8 == 0x0A:  # lds Rn, MACH
                self.mach = r[n]
            elif imm8 == 0x1A:  # lds Rn, MACL
                self.macl = r[n]
            elif imm8 == 0x2A:  # lds Rn, PR
                self.pr = r[n]
            elif imm8 == 0x5A:  # lds Rn, FPUL
                self.fpul = r[n]
            elif imm8 == 0x6A:  # lds Rn, FPSCR
                self.fpscr = r[n]
            elif imm8 == 0x0E:  # ldc Rn, SR
                v = r[n]
                self.sr_m = (v >> 9) & 1; self.sr_q = (v >> 8) & 1; self.sr_s = (v >> 1) & 1; self.sr_t = v & 1
            elif imm8 == 0x1E:  # ldc Rn, GBR
                self.gbr = r[n]
            elif imm8 == 0x2E:  # ldc Rn, VBR
                self.vbr = r[n]
            else:
                raise EmuFault(f"Unimplemented 4xxx op 0x{op:04X} at 0x{pc:06X}")
            return None

        # ---- Group 5: mov.l @(disp*4, Rm), Rn ----
        if hi == 0x5:
            r[n] = self.read_u32(u32(r[m] + lo * 4))
            return None

        # ---- Group 6: 6xxx ----
        if hi == 0x6:
            if lo == 0x0:  # mov.b @Rm, Rn
                r[n] = u32(s8(self.read_u8(r[m])))
            elif lo == 0x1:  # mov.w @Rm, Rn
                r[n] = u32(s16(self.read_u16(r[m])))
            elif lo == 0x2:  # mov.l @Rm, Rn
                r[n] = self.read_u32(r[m])
            elif lo == 0x3:  # mov Rm, Rn
                r[n] = r[m]
            elif lo == 0x4:  # mov.b @Rm+, Rn
                v = u32(s8(self.read_u8(r[m])))
                if n != m: r[m] = u32(r[m] + 1)
                r[n] = v
            elif lo == 0x5:  # mov.w @Rm+, Rn
                v = u32(s16(self.read_u16(r[m])))
                if n != m: r[m] = u32(r[m] + 2)
                r[n] = v
            elif lo == 0x6:  # mov.l @Rm+, Rn
                v = self.read_u32(r[m])
                if n != m: r[m] = u32(r[m] + 4)
                r[n] = v
            elif lo == 0x7:  # not Rm, Rn
                r[n] = u32(~r[m])
            elif lo == 0x8:  # swap.b Rm, Rn
                v = r[m]
                r[n] = u32((v & 0xFFFF0000) | ((v & 0x00FF) << 8) | ((v & 0xFF00) >> 8))
            elif lo == 0x9:  # swap.w Rm, Rn
                v = r[m]
                r[n] = u32(((v & 0xFFFF) << 16) | ((v >> 16) & 0xFFFF))
            elif lo == 0xA:  # negc Rm, Rn
                tmp = u32(0 - r[m])
                r[n] = u32(tmp - self.sr_t)
                c = 1 if (0 < tmp) or (tmp < r[n]) else 0
                self.sr_t = c
            elif lo == 0xB:  # neg Rm, Rn
                r[n] = u32(-r[m])
            elif lo == 0xC:  # extu.b Rm, Rn
                r[n] = r[m] & 0xFF
            elif lo == 0xD:  # extu.w Rm, Rn
                r[n] = r[m] & 0xFFFF
            elif lo == 0xE:  # exts.b Rm, Rn
                r[n] = u32(s8(r[m]))
            elif lo == 0xF:  # exts.w Rm, Rn
                r[n] = u32(s16(r[m]))
            return None

        # ---- Group 7: add #imm8, Rn ----
        if hi == 0x7:
            r[n] = u32(r[n] + s8(imm8))
            return None

        # ---- Group 8: 8xxx ----
        if hi == 0x8:
            sub = n
            if sub == 0x0:  # mov.b R0, @(disp, Rm)
                self.write_u8(u32(r[m] + lo), r[0])
            elif sub == 0x1:  # mov.w R0, @(disp*2, Rm)
                self.write_u16(u32(r[m] + lo * 2), r[0])
            elif sub == 0x4:  # mov.b @(disp, Rm), R0
                r[0] = u32(s8(self.read_u8(u32(r[m] + lo))))
            elif sub == 0x5:  # mov.w @(disp*2, Rm), R0
                r[0] = u32(s16(self.read_u16(u32(r[m] + lo * 2))))
            elif sub == 0x8:  # cmp/eq #imm8, R0
                self.sr_t = 1 if r[0] == u32(s8(imm8)) else 0
            elif sub == 0x9:  # bt disp
                if self.sr_t:
                    return branch(pc + 4 + s8(imm8) * 2, False)
            elif sub == 0xB:  # bf disp
                if not self.sr_t:
                    return branch(pc + 4 + s8(imm8) * 2, False)
            elif sub == 0xD:  # bt/s disp
                if self.sr_t:
                    return branch(pc + 4 + s8(imm8) * 2, True)
            elif sub == 0xF:  # bf/s disp
                if not self.sr_t:
                    return branch(pc + 4 + s8(imm8) * 2, True)
            else:
                raise EmuFault(f"Unimplemented 8xxx op 0x{op:04X} at 0x{pc:06X}")
            return None

        # ---- Group 9: mov.w @(disp*2, PC), Rn ----
        if hi == 0x9:
            addr = u32(pc + 4 + imm8 * 2)
            r[n] = u32(s16(self.read_u16(addr)))
            return None

        # ---- Group A: bra disp12 ----
        if hi == 0xA:
            disp = op & 0xFFF
            if disp & 0x800:
                disp -= 0x1000
            return branch(pc + 4 + disp * 2, True)

        # ---- Group B: bsr disp12 ----
        if hi == 0xB:
            disp = op & 0xFFF
            if disp & 0x800:
                disp -= 0x1000
            self.pr = u32(pc + 4)
            return branch(pc + 4 + disp * 2, True)

        # ---- Group C: GBR / R0 imm ops ----
        if hi == 0xC:
            sub = n
            if sub == 0x0:  # mov.b R0, @(disp, GBR)
                self.write_u8(u32(self.gbr + imm8), r[0])
            elif sub == 0x1:  # mov.w R0, @(disp*2, GBR)
                self.write_u16(u32(self.gbr + imm8 * 2), r[0])
            elif sub == 0x2:  # mov.l R0, @(disp*4, GBR)
                self.write_u32(u32(self.gbr + imm8 * 4), r[0])
            elif sub == 0x4:  # mov.b @(disp, GBR), R0
                r[0] = u32(s8(self.read_u8(u32(self.gbr + imm8))))
            elif sub == 0x5:  # mov.w @(disp*2, GBR), R0
                r[0] = u32(s16(self.read_u16(u32(self.gbr + imm8 * 2))))
            elif sub == 0x6:  # mov.l @(disp*4, GBR), R0
                r[0] = self.read_u32(u32(self.gbr + imm8 * 4))
            elif sub == 0x7:  # mova @(disp*4, PC), R0
                r[0] = u32(((pc + 4) & ~3) + imm8 * 4)
            elif sub == 0x8:  # tst #imm8, R0
                self.sr_t = 1 if (r[0] & imm8) == 0 else 0
            elif sub == 0x9:  # and #imm8, R0
                r[0] = u32(r[0] & imm8)
            elif sub == 0xA:  # xor #imm8, R0
                r[0] = u32(r[0] ^ imm8)
            elif sub == 0xB:  # or #imm8, R0
                r[0] = u32(r[0] | imm8)
            elif sub == 0xC:  # tst.b #imm8, @(R0, GBR)
                self.sr_t = 1 if (self.read_u8(u32(self.gbr + r[0])) & imm8) == 0 else 0
            elif sub == 0xD:  # and.b #imm8, @(R0, GBR)
                a = u32(self.gbr + r[0])
                self.write_u8(a, self.read_u8(a) & imm8)
            elif sub == 0xE:  # xor.b #imm8, @(R0, GBR)
                a = u32(self.gbr + r[0])
                self.write_u8(a, self.read_u8(a) ^ imm8)
            elif sub == 0xF:  # or.b #imm8, @(R0, GBR)
                a = u32(self.gbr + r[0])
                self.write_u8(a, self.read_u8(a) | imm8)
            else:
                raise EmuFault(f"Unimplemented Cxxx op 0x{op:04X} at 0x{pc:06X}")
            return None

        # ---- Group D: mov.l @(disp*4, PC), Rn ----
        if hi == 0xD:
            addr = u32(((pc + 4) & ~3) + imm8 * 4)
            r[n] = self.read_u32(addr)
            return None

        # ---- Group E: mov #imm8, Rn ----
        if hi == 0xE:
            r[n] = u32(s8(imm8))
            return None

        # ---- Group F: SH-2E Single-Precision FPU ----
        if hi == 0xF:
            if lo == 0x0:  # fadd FRm, FRn
                fr[n] = f32(fr[n] + fr[m])
            elif lo == 0x1:  # fsub FRm, FRn
                fr[n] = f32(fr[n] - fr[m])
            elif lo == 0x2:  # fmul FRm, FRn
                fr[n] = f32(fr[n] * fr[m])
            elif lo == 0x3:  # fdiv FRm, FRn
                if fr[m] == 0.0:
                    raise EmuFault(f"FPU divide-by-zero at 0x{pc:06X}")
                fr[n] = f32(fr[n] / fr[m])
            elif lo == 0x4:  # fcmp/eq FRm, FRn
                self.sr_t = 1 if (not math.isnan(fr[n]) and not math.isnan(fr[m]) and fr[n] == fr[m]) else 0
            elif lo == 0x5:  # fcmp/gt FRm, FRn  (T=1 if FRn > FRm)
                self.sr_t = 1 if (not math.isnan(fr[n]) and not math.isnan(fr[m]) and fr[n] > fr[m]) else 0
            elif lo == 0x6:  # fmov.s @(R0, Rm), FRn
                fr[n] = self.read_f32(u32(r[0] + r[m]))
            elif lo == 0x7:  # fmov.s FRm, @(R0, Rn)
                self.write_f32(u32(r[0] + r[n]), fr[m])
            elif lo == 0x8:  # fmov.s @Rm, FRn
                fr[n] = self.read_f32(r[m])
            elif lo == 0x9:  # fmov.s @Rm+, FRn
                fr[n] = self.read_f32(r[m])
                r[m] = u32(r[m] + 4)
            elif lo == 0xA:  # fmov.s FRm, @Rn
                self.write_f32(r[n], fr[m])
            elif lo == 0xB:  # fmov.s FRm, @-Rn
                r[n] = u32(r[n] - 4)
                self.write_f32(r[n], fr[m])
            elif lo == 0xC:  # fmov FRm, FRn
                fr[n] = fr[m]
            elif lo == 0xE:  # fmac FR0, FRm, FRn  (FRn += FR0 * FRm)
                fr[n] = f32(fr[n] + fr[0] * fr[m])
            elif lo == 0xD:
                if m == 0x0:  # fsts FPUL, FRn
                    fr[n] = u32_to_f32(self.fpul)
                elif m == 0x1:  # flds FRm, FPUL (here n is register)
                    self.fpul = f32_to_u32(fr[n])
                elif m == 0x2:  # float FPUL, FRn
                    fr[n] = f32(float(s32(self.fpul)))
                elif m == 0x3:  # ftrc FRn, FPUL (truncate toward zero, clamped to s32)
                    v = fr[n]
                    if math.isnan(v):
                        self.fpul = 0x80000000
                    elif v >= 2147483647.0:
                        self.fpul = 0x7FFFFFFF
                    elif v <= -2147483648.0:
                        self.fpul = 0x80000000
                    else:
                        self.fpul = u32(int(v))
                elif m == 0x4:  # fneg FRn
                    fr[n] = f32(-fr[n])
                elif m == 0x5:  # fabs FRn
                    fr[n] = f32(abs(fr[n]))
                elif m == 0x6:  # fsqrt FRn
                    if fr[n] < 0.0:
                        raise EmuFault(f"fsqrt of negative {fr[n]} at 0x{pc:06X}")
                    fr[n] = f32(math.sqrt(fr[n]))
                elif m == 0x8:  # fldi0 FRn
                    fr[n] = 0.0
                elif m == 0x9:  # fldi1 FRn
                    fr[n] = 1.0
                else:
                    raise EmuFault(f"Unimplemented FxxD op 0x{op:04X} at 0x{pc:06X}")
            else:
                raise EmuFault(f"Unimplemented Fxxx op 0x{op:04X} at 0x{pc:06X}")
            return None

        raise EmuFault(f"Unreachable op 0x{op:04X} at 0x{pc:06X}")

    def call(
        self,
        entry_pc: int,
        r_args: Optional[Dict[int, int]] = None,
        fr_args: Optional[Dict[int, float]] = None,
        max_steps: int = 50_000,
        check_abi: bool = True,
        record_writes: bool = False,
        isr_stress_stride: int = 0,
        isr_invariant_addrs: Optional[List[int]] = None,
    ) -> CallReport:
        """
        Invoke a subroutine at `entry_pc` using the SH-2E ABI and run until `rts` returns to
        RETURN_SENTINEL. Verifies stack balance, worst-case stack depth, callee-saved registers,
        and optional simulated SH7058 ISR preemption (clobbering below-SP red-zone memory and
        checking float invariants at every interrupt boundary).
        """
        if r_args:
            for k, v in r_args.items():
                self.r[k] = u32(v)
        if fr_args:
            for k, v in fr_args.items():
                self.fr[k] = f32(v)

        saved_sp = self.r[15]
        min_sp = saved_sp
        saved_gbr = self.gbr
        saved_callee_r = {k: self.r[k] for k in range(8, 15)}
        saved_callee_fr = {k: self.fr[k] for k in range(12, 16)}

        self.pr = RETURN_SENTINEL
        self.pc = u32(entry_pc)
        self.record_writes = record_writes
        self.writes = []
        start_steps = self.steps
        isr_count = 0

        def simulate_isr(cur_pc: int) -> None:
            nonlocal isr_count
            isr_count += 1
            # SH-2E has NO red zone: an asynchronous hardware interrupt immediately pushes
            # SR/PC + ISR frame below current r15. Poison 64 bytes below r15 to catch any
            # code that illegally reads/caches below SP!
            sp = self.r[15]
            if sp - 64 >= RAM_BASE:
                off = (sp - 64) - RAM_BASE
                self.ram[off : off + 64] = b"\xA5" * 64
            # Verify any monitored shared RAM floats remain finite (never torn/NaN) if an ISR reads them
            if isr_invariant_addrs:
                for addr in isr_invariant_addrs:
                    val = self.read_f32(addr)
                    if math.isnan(val) or math.isinf(val):
                        raise EmuFault(
                            f"ISR preemption at PC=0x{cur_pc:06X} observed non-finite float ({val}) at 0x{addr:08X}"
                        )

        while self.pc != RETURN_SENTINEL:
            local_steps = self.steps - start_steps
            if local_steps >= max_steps:
                raise EmuFault(
                    f"Watchdog tripped after {max_steps} instructions (entry=0x{entry_pc:06X}, PC=0x{self.pc:06X})"
                )
            pc = self.pc
            if isr_stress_stride > 0 and (local_steps % isr_stress_stride) == 0:
                simulate_isr(pc)
            op = self.read_u16(pc)
            self.steps += 1
            res = self._exec_insn(op, pc, in_delay_slot=False)
            if self.r[15] < min_sp:
                min_sp = self.r[15]
            if res is None:
                self.pc = u32(pc + 2)
            else:
                target, delayed = res
                if delayed:
                    ds_pc = u32(pc + 2)
                    ds_op = self.read_u16(ds_pc)
                    self.steps += 1
                    self._exec_insn(ds_op, ds_pc, in_delay_slot=True)
                    if self.r[15] < min_sp:
                        min_sp = self.r[15]
                self.pc = target

        stack_delta = s32(self.r[15] - saved_sp)
        max_stack_depth = max(0, s32(saved_sp - min_sp))
        clobbered: List[str] = []
        if check_abi:
            if stack_delta != 0:
                clobbered.append(f"r15(delta={stack_delta:+d})")
            if self.gbr != saved_gbr:
                clobbered.append(f"gbr(0x{saved_gbr:08X}->0x{self.gbr:08X})")
            for k, old in saved_callee_r.items():
                if self.r[k] != old:
                    clobbered.append(f"r{k}")
            for k, old in saved_callee_fr.items():
                if f32_to_u32(self.fr[k]) != f32_to_u32(old):
                    clobbered.append(f"fr{k}")

        return CallReport(
            entry_pc=entry_pc,
            steps=self.steps - start_steps,
            r0=self.r[0],
            fr0=self.fr[0],
            stack_delta=stack_delta,
            max_stack_depth=max_stack_depth,
            isr_preemptions_tested=isr_count,
            clobbered_regs=clobbered,
            writes=list(self.writes),
        )
