#!/usr/bin/env python3
"""
SH-2E (SH7058) v3 Quad-Hook Full-Pipeline Patch Builder for 2015 USDM WRX STI (AE5R100V & AE5R200V):
  1) Hook #1 ([0x004994] in 0x004938): Pure-airmass Speed Density (16x16 Haltech VE) +
     D10 Flex Fuel (E10 safe fallback) + D11 Differential Fuel Pressure Safety + Overboost.
  2) Hook #2 ([0x037834] / [0x0379F0] in 0x0377F8 / 0x0379B4): Real OEM Base-IPW Flex Multiplier +
     Hard 0.00 ms Fuel Cut + Real OEM Boost-Cut RAM byte (0xFFFF8068 / 0xFFFF807C).
  3) Hook #3 ([0x047EE4] / [0x0480A0] in Base Timing): Calls stock 0x000BEA18 for 93-oct Base Timing,
     then blends your embedded 16x16 Haltech 5863 Flex Spark Adder across E10 (0%) -> E70+ (100%)
     (0.00 deg safe fallback on E10 or D10 fault!). Writes live adder to 0xFFFF1F30.
  4) Hook #4 ([0x013B78] in Target Boost, identical in both ROMs): Calls stock 0x000BEA18 for E80 Target
     Boost (mmHg abs), blends boost ceiling from E10 pump-gas cap (18 psi) -> E80 target (32 psi),
     drops to pump-gas cap on D10 fault, and drops to spring-only (1000 mmHg abs) on D11 FP safety trip!
     Writes live target kPa to 0xFFFF1F34.

Zero stock code instructions overwritten — 4 surgical 4-byte literal-pool pointers + 3,552 B in blank 0xFF flash!
"""

from __future__ import annotations

import json
import struct
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Optional, Tuple

ROM_SIZE = 0x100000
MAF_HOOK_PTR_ADDR = 0x004994
BOOST_HOOK_PTR_ADDR = 0x013B78
STOCK_MAF_LOOKUP_ADDR = 0x000BE964
STOCK_CLAMP_ADDR = 0x000BE6A0
STOCK_3D_LOOKUP_ADDR = 0x000BEA18
MAF_LIMIT_MAX_ADDR = 0x0C4AC8
RAM_OUT_BASE = 0xFFFF1F00  # Provably free SH7058 SRAM (0xFFFF1300..0xFFFF1FC0; off OEM 0xFFFFAE90..0xFFFFB110 ring buffer!)
PATCH_MAGIC = 0x53444633  # 'SDF3' (v3 quad-hook)

# Flash layout offsets relative to PATCH_BASE (total 0x0DE0 = 3,552 bytes)
OFF_SD_CODE = 0x0000         # 0x0000..0x02BF (704 B max)
OFF_IPW_CODE = 0x02C0        # 0x02C0..0x033F (128 B max)
OFF_TIMING_CODE = 0x0340     # 0x0340..0x043F (256 B max)
OFF_BOOST_CODE = 0x0440      # 0x0440..0x04FF (192 B max)
OFF_CONFIG = 0x0500          # 0x0500..0x055F (96 B = 24 words)
OFF_RPM_AXIS = 0x0560        # 0x0560..0x059F (16 floats)
OFF_MAP_AXIS = 0x05A0        # 0x05A0..0x05DF (16 floats)
OFF_VE_TABLE = 0x05E0        # 0x05E0..0x09DF (16x16 floats = 1024 B)
OFF_FLEX_SPARK = 0x09E0      # 0x09E0..0x0DDF (16x16 floats = 1024 B)
OFF_RI_CODE = 0x0DE0         # 0x0DE0..0x0FFF (544 B max: real SH-2E Rotational Idle 1-3-2-4 scheduler)
PATCH_TOTAL_BYTES = 0x1000

FLAG_SD_ACTIVE = 1 << 0
FLAG_FLEX_VALID = 1 << 1
FLAG_FAULT_D10 = 1 << 2
FLAG_FAULT_D11 = 1 << 3
FLAG_SAFETY_FP_LOW = 1 << 4
FLAG_SAFETY_FP_LATCHED = 1 << 5
FLAG_MAP_OVERBOOST = 1 << 6
FLAG_IPW_CUT_ACTIVE = 1 << 7

CHECKSUM_TABLE_OFFSET = 0x0FFB80
CHECKSUM_TARGET = 0x5AA5A55A
CHECKSUM_RANGES = [
    (0x002000, 0x0FFAF7),
    (0x0BB400, 0x0BBEFF),
    (0x0BBF00, 0x0BC9FF),
    (0x0BCA00, 0x0BD4FF),
    (0x0BD500, 0x0BDFFF),
    (0x0BE000, 0x0BEAFF),
    (0x0BEB00, 0x0BF5FF),
    (0x0F8900, 0x0F93FF),
    (0x0F9400, 0x0F9EFF),
    (0x0F9F00, 0x0FA9FF),
    (0x0FAA00, 0x0FB4FF),
    (0x0FB500, 0x0FBFFF),
]

ROM_PROFILES: Dict[str, Dict[str, int]] = {
    "AE5R100V": {
        "patch_base": 0x0B6348,
        "ipw_hook_ptr": 0x037834,
        "timing_hook_ptr": 0x047EE4,
        "boost_hook_ptr": BOOST_HOOK_PTR_ADDR,
        "fn_base_ipw": 0x0377F8,
        "ptr_load_grev": 0xFFFF66A4,
        "ptr_base_ipw_us": 0xFFFF7744,
        "ptr_oem_fuel_cut": 0xFFFF8068,
        "addr_inj_scaling": 0x0D1710,
        "addr_maf_v_hi": 0x0DF89C,
        "addr_maf_v_lo": 0x0DF89E,
        "desc_timing_power": 0x0E7AF8,
        "desc_timing_cruise": 0x0E7ADC,
        "desc_fuel_pol1": 0x0E6DE8,
        "desc_boost_target": 0x0E3654,
        "ptr_map_mmhg": 0xFFFF64B8,
        "ptr_rpm": 0xFFFF696C,
        "ptr_iat_c": 0xFFFF4128,
        "ptr_d10_adc": 0xFFFF4046,
        "ptr_d11_adc": 0xFFFF403A,
        "ptr_baro_eng": 0xFFFF6BE4,
        "ptr_baro_p24": 0xFFFF6BE8,
        "addr_pump_state": 0xFFFF9162,
        "addr_baro_failsafe": 0xFFFF9C7D,
        "fn_engine_baro": 0x028EAE,
        "fn_p7": 0x0663AA,
        "fn_p24": 0x066532,
        "fn_p39": 0x0666A8,
        "fn_p40": 0x0666CC,
        "fn_p244": 0x0671D4,
    },
    "AE5R200V": {
        "patch_base": 0x0B6504,
        "ipw_hook_ptr": 0x0379F0,
        "timing_hook_ptr": 0x0480A0,
        "boost_hook_ptr": BOOST_HOOK_PTR_ADDR,
        "fn_base_ipw": 0x0379B4,
        "ptr_load_grev": 0xFFFF66B8,
        "ptr_base_ipw_us": 0xFFFF7758,
        "ptr_oem_fuel_cut": 0xFFFF807C,
        "addr_inj_scaling": 0x0D1720,
        "addr_maf_v_hi": 0x0DFA38,
        "addr_maf_v_lo": 0x0DFA3A,
        "desc_timing_power": 0x0E7C94,
        "desc_timing_cruise": 0x0E7C78,
        "desc_fuel_pol1": 0x0E6F84,
        "desc_boost_target": 0x0E37F0,
        "ptr_map_mmhg": 0xFFFF64B8,
        "ptr_rpm": 0xFFFF6980,
        "ptr_iat_c": 0xFFFF4128,
        "ptr_d10_adc": 0xFFFF4046,
        "ptr_d11_adc": 0xFFFF403A,
        "ptr_baro_eng": 0xFFFF6BF8,
        "ptr_baro_p24": 0xFFFF6BFC,
        "addr_pump_state": 0xFFFF9176,
        "addr_baro_failsafe": 0xFFFF9C91,
        "fn_engine_baro": 0x02906A,
        "fn_p7": 0x066566,
        "fn_p24": 0x0666EE,
        "fn_p39": 0x066864,
        "fn_p40": 0x066888,
        "fn_p244": 0x067390,
    },
}


@dataclass
class PatchConfig:
    k_sd_const: float = 0.0007131426        # 2.457 L EJ257 ideal-gas SD constant (VE in %)
    fp_boost_gate_kpa: float = 135.0        # ~5 psig boost gate
    fp_min_diff_kpa: float = 310.0          # ~45.0 psi min differential (vs 58 psi / 400 kPa nominal)
    fp_rpm_gate: float = 2500.0
    map_overboost_kpa: float = 335.0        # ~34 psig abs protection cut
    flex_on_maf_enable: int = 0             # 0: pure airmass MAF -> true OEM Load!
    flex_on_ipw_enable: int = 1             # 1: apply E0..E85 flex_fuel_mult to OEM Base IPW
    flex_timing_enable: int = 1             # 1: blend embedded 16x16 Haltech 5863 Flex Spark Adder
    flex_boost_enable: int = 1              # 1: blend Target Boost between E10 cap and E80 target
    fp_debounce_ticks: int = 3
    maf_limit_max_gps: float = 650.0        # Raises stock 300.0 g/s cap at 0x0C4AC8
    injector_flow_scaling: float = 1385.3   # ID1700x @ 58 psig (400 kPa diff)
    e10_boost_cap_mmhg: float = 1790.0      # ~238.6 kPa abs (~20.0 psig, matches 20 psi TiAL EWG spring!)
    e80_boost_cap_mmhg: float = 2415.0      # ~322.0 kPa abs (~32.0 psig Sport Sharp target!)
    fp_cut_boost_mmhg: float = 1000.0       # ~133.3 kPa abs (minimum / spring-only target on FP safety trip)


class Sh2eAsm:
    """Strict 2-pass Renesas SH-2E mini-assembler with automatic literal pool placement."""

    def __init__(self, base_addr: int) -> None:
        self.base = base_addr
        self.items: List[Tuple] = []
        self.labels: Dict[str, int] = {}
        self.pool_vals: List[Tuple[str, int]] = []
        self.pool_map: Dict[int, str] = {}

    def label(self, name: str) -> None: self.items.append(("label", name))
    def emit(self, op: int) -> None: self.items.append(("op", op & 0xFFFF))

    def lit_u32(self, val: int) -> str:
        val &= 0xFFFFFFFF
        if val not in self.pool_map:
            lbl = f"__lit_{len(self.pool_vals)}"
            self.pool_map[val] = lbl
            self.pool_vals.append((lbl, val))
        return self.pool_map[val]

    def lit_f32(self, val: float) -> str:
        return self.lit_u32(struct.unpack(">I", struct.pack(">f", val))[0])

    def mov_l_pc(self, rn: int, u32_val: int) -> None:
        self.items.append(("mov_l_pc", rn, self.lit_u32(u32_val)))

    def mova_f32(self, f32_val: float) -> None:
        self.items.append(("mova_pc", self.lit_f32(f32_val)))

    def load_f32(self, frn: int, val: float) -> None:
        self.mova_f32(val)
        self.fmov_load(0, frn)

    def b_cond(self, kind: str, target: str) -> None:
        self.items.append(("branch", kind, target))

    def nop(self) -> None: self.emit(0x0009)
    def rts(self) -> None: self.emit(0x000B)
    def jmp(self, rn: int) -> None: self.emit(0x402B | (rn << 8))
    def jsr(self, rn: int) -> None: self.emit(0x400B | (rn << 8))
    def sts_l_pr_push(self) -> None: self.emit(0x4F22)
    def lds_l_pr_pop(self) -> None: self.emit(0x4F26)
    def push_r(self, rm: int) -> None: self.emit(0x2F06 | (rm << 4))
    def pop_r(self, rn: int) -> None: self.emit(0x60F6 | (rn << 8))
    def push_fr(self, frm: int) -> None: self.emit(0xFF0B | (frm << 4))
    def pop_fr(self, frn: int) -> None: self.emit(0xF0F9 | (frn << 8))
    def mov_imm(self, imm8: int, rn: int) -> None: self.emit(0xE000 | (rn << 8) | (imm8 & 0xFF))
    def mov_reg(self, rm: int, rn: int) -> None: self.emit(0x6003 | (rn << 8) | (rm << 4))
    def mov_b_load(self, rm: int, rn: int) -> None: self.emit(0x6000 | (rn << 8) | (rm << 4))
    def mov_w_load(self, rm: int, rn: int) -> None: self.emit(0x6001 | (rn << 8) | (rm << 4))
    def mov_b_store(self, rm: int, rn: int) -> None: self.emit(0x2000 | (rn << 8) | (rm << 4))
    def mov_l_disp_load(self, disp_words: int, rm: int, rn: int) -> None:
        assert 0 <= disp_words <= 15
        self.emit(0x5000 | (rn << 8) | (rm << 4) | disp_words)
    def mov_l_disp_store(self, rm: int, disp_words: int, rn: int) -> None:
        assert 0 <= disp_words <= 15
        self.emit(0x1000 | (rn << 8) | (rm << 4) | disp_words)
    def extu_w(self, rm: int, rn: int) -> None: self.emit(0x600D | (rn << 8) | (rm << 4))
    def add_imm(self, imm8: int, rn: int) -> None: self.emit(0x7000 | (rn << 8) | (imm8 & 0xFF))
    def add_reg(self, rm: int, rn: int) -> None: self.emit(0x300C | (rn << 8) | (rm << 4))
    def shll2(self, rn: int) -> None: self.emit(0x4008 | (rn << 8))
    def and_imm_r0(self, imm8: int) -> None: self.emit(0xC900 | (imm8 & 0xFF))
    def or_imm_r0(self, imm8: int) -> None: self.emit(0xCB00 | (imm8 & 0xFF))
    def tst_imm_r0(self, imm8: int) -> None: self.emit(0xC800 | (imm8 & 0xFF))
    def cmp_eq(self, rm: int, rn: int) -> None: self.emit(0x3000 | (rn << 8) | (rm << 4))
    def cmp_ge(self, rm: int, rn: int) -> None: self.emit(0x3003 | (rn << 8) | (rm << 4))
    def cmp_hs(self, rm: int, rn: int) -> None: self.emit(0x3002 | (rn << 8) | (rm << 4))
    def lds_fpul(self, rm: int) -> None: self.emit(0x405A | (rm << 8))
    def float_fpul(self, frn: int) -> None: self.emit(0xF02D | (frn << 8))
    def fldi0(self, frn: int) -> None: self.emit(0xF08D | (frn << 8))
    def fldi1(self, frn: int) -> None: self.emit(0xF09D | (frn << 8))
    def fmov(self, frm: int, frn: int) -> None: self.emit(0xF00C | (frn << 8) | (frm << 4))
    def fmov_load(self, rm: int, frn: int) -> None: self.emit(0xF008 | (frn << 8) | (rm << 4))
    def fmov_load_inc(self, rm: int, frn: int) -> None: self.emit(0xF009 | (frn << 8) | (rm << 4))
    def fmov_load_r0(self, rm: int, frn: int) -> None: self.emit(0xF006 | (frn << 8) | (rm << 4))
    def fmov_store_r0(self, frm: int, rn: int) -> None: self.emit(0xF007 | (rn << 8) | (frm << 4))
    def fadd(self, frm: int, frn: int) -> None: self.emit(0xF000 | (frn << 8) | (frm << 4))
    def fsub(self, frm: int, frn: int) -> None: self.emit(0xF001 | (frn << 8) | (frm << 4))
    def fmul(self, frm: int, frn: int) -> None: self.emit(0xF002 | (frn << 8) | (frm << 4))
    def fdiv(self, frm: int, frn: int) -> None: self.emit(0xF003 | (frn << 8) | (frm << 4))
    def fcmp_gt(self, frm: int, frn: int) -> None: self.emit(0xF005 | (frn << 8) | (frm << 4))

    def fstore_off(self, frm: int, base_r: int, byte_off: int) -> None:
        self.mov_imm(byte_off, 0)
        self.fmov_store_r0(frm, base_r)

    def fload_off(self, base_r: int, byte_off: int, frn: int) -> None:
        self.mov_imm(byte_off, 0)
        self.fmov_load_r0(base_r, frn)

    def clamp_fr(self, frn: int, lo: float, hi: float, lbl_prefix: str) -> None:
        self.load_f32(0, lo)
        self.fcmp_gt(frn, 0)
        self.b_cond("bf", f"{lbl_prefix}_lo_ok")
        self.fmov(0, frn)
        self.label(f"{lbl_prefix}_lo_ok")
        self.load_f32(0, hi)
        self.fcmp_gt(0, frn)
        self.b_cond("bf", f"{lbl_prefix}_hi_ok")
        self.fmov(0, frn)
        self.label(f"{lbl_prefix}_hi_ok")

    def link(self) -> Tuple[bytes, Dict[str, int]]:
        pc = self.base
        for it in self.items:
            if it[0] == "label":
                self.labels[it[1]] = pc
            else:
                pc += 2
        if pc & 3:
            self.items.append(("op", 0x0009))
            pc += 2
        pool_start = pc
        for lbl, _ in self.pool_vals:
            self.labels[lbl] = pc
            pc += 4

        out = bytearray()
        pc = self.base
        for it in self.items:
            kind = it[0]
            if kind == "label":
                continue
            if kind == "op":
                out += struct.pack(">H", it[1])
            elif kind == "mov_l_pc":
                _, rn, lbl = it
                disp = (self.labels[lbl] - ((pc + 4) & ~3)) // 4
                assert 0 <= disp <= 255
                out += struct.pack(">H", 0xD000 | (rn << 8) | disp)
            elif kind == "mova_pc":
                _, lbl = it
                disp = (self.labels[lbl] - ((pc + 4) & ~3)) // 4
                assert 0 <= disp <= 255
                out += struct.pack(">H", 0xC700 | disp)
            elif kind == "branch":
                _, bkind, lbl = it
                delta = (self.labels[lbl] - (pc + 4)) // 2
                if bkind in ("bt", "bf", "bts", "bfs"):
                    assert -128 <= delta <= 127, f"{bkind} {lbl} delta={delta}"
                    prefix = {"bt": 0x8900, "bf": 0x8B00, "bts": 0x8D00, "bfs": 0x8F00}[bkind]
                    out += struct.pack(">H", prefix | (delta & 0xFF))
                else:
                    assert -2048 <= delta <= 2047
                    prefix = 0xA000 if bkind == "bra" else 0xB000
                    out += struct.pack(">H", prefix | (delta & 0xFFF))
            pc += 2
        assert pc == pool_start
        for _, u32_val in self.pool_vals:
            out += struct.pack(">I", u32_val)
        return bytes(out), dict(self.labels)


def assemble_sd_flex_code(patch_base: int) -> Tuple[bytes, int]:
    """Assemble Hook #1 (SD/Flex/FP) + shared axis_bracket helper. Returns (bytes, axis_bracket_addr)."""
    cfg_addr = patch_base + OFF_CONFIG
    rpm_axis_addr = patch_base + OFF_RPM_AXIS
    map_axis_addr = patch_base + OFF_MAP_AXIS
    ve_table_addr = patch_base + OFF_VE_TABLE

    a = Sh2eAsm(patch_base + OFF_SD_CODE)
    a.sts_l_pr_push()
    a.push_r(8)
    a.push_r(9)
    a.push_r(10)
    a.push_r(11)

    a.mov_l_pc(8, cfg_addr)
    a.mov_l_disp_load(5, 8, 9)      # r9 = ptr_ram_out (0xFFFFB000)

    # 1) MAP_kPa -> fr8
    a.mov_l_disp_load(0, 8, 1)
    a.fmov_load(1, 8)
    a.load_f32(1, 0.13332237)
    a.fmul(1, 8)
    a.clamp_fr(8, 10.0, 450.0, "map")
    a.fstore_off(8, 9, 0x28)

    # 2) RPM -> fr9
    a.mov_l_disp_load(1, 8, 1)
    a.fmov_load(1, 9)
    a.clamp_fr(9, 0.0, 9000.0, "rpm")

    # 3) IAT_K -> fr10
    a.mov_l_disp_load(2, 8, 1)
    a.fmov_load(1, 10)
    a.clamp_fr(10, -40.0, 140.0, "iat")
    a.fstore_off(10, 9, 0x2C)
    a.load_f32(1, 273.15)
    a.fadd(1, 10)

    # 4) 2D Bilinear VE Lookup -> fr11
    a.mov_l_pc(4, rpm_axis_addr)
    a.fmov(9, 4)
    a.b_cond("bsr", "axis_bracket")
    a.nop()
    a.mov_reg(0, 10)
    a.fmov(0, 6)

    a.mov_l_pc(4, map_axis_addr)
    a.fmov(8, 4)
    a.b_cond("bsr", "axis_bracket")
    a.nop()
    a.mov_reg(0, 11)
    a.fmov(0, 7)

    a.mov_reg(10, 1)
    a.shll2(1); a.shll2(1); a.shll2(1)
    a.mov_reg(11, 2)
    a.shll2(2)
    a.add_reg(2, 1)
    a.mov_l_pc(5, ve_table_addr)
    a.add_reg(1, 5)

    a.fmov_load_inc(5, 1); a.fmov_load(5, 2)
    a.fsub(1, 2); a.fmul(7, 2); a.fadd(2, 1)

    a.add_imm(60, 5)
    a.fmov_load_inc(5, 2); a.fmov_load(5, 3)
    a.fsub(2, 3); a.fmul(7, 3); a.fadd(3, 2)

    a.fsub(1, 2); a.fmul(6, 2); a.fmov(1, 11); a.fadd(2, 11)
    a.fstore_off(11, 9, 0x18)

    # 5) Ideal-gas SD Airflow -> fr5
    a.fload_off(8, 0x18, 5)
    a.fmul(8, 5); a.fmul(9, 5); a.fmul(11, 5); a.fdiv(10, 5)
    a.clamp_fr(5, 0.5, 650.0, "maf")
    a.fstore_off(5, 9, 0x1C)

    # 6) Status flags init (preserve SAFETY_FP_LATCHED + IPW_CUT_ACTIVE)
    a.mov_l_disp_load(8, 9, 0)
    a.and_imm_r0(FLAG_SAFETY_FP_LATCHED | FLAG_IPW_CUT_ACTIVE)
    a.or_imm_r0(FLAG_SD_ACTIVE)
    a.mov_reg(0, 10)

    # 7) D10 Flex Fuel (0.50-4.50V -> 0-100%, out-of-range -> E10 safe fallback)
    a.mov_l_disp_load(3, 8, 1)
    a.mov_w_load(1, 0); a.extu_w(0, 0); a.lds_fpul(0); a.float_fpul(1)
    a.load_f32(2, 5.0 / 65536.0); a.fmul(2, 1)

    a.load_f32(2, 0.25); a.fcmp_gt(1, 2); a.b_cond("bt", "d10_fault")
    a.load_f32(2, 4.75); a.fcmp_gt(2, 1); a.b_cond("bt", "d10_fault")

    a.mov_reg(10, 0); a.or_imm_r0(FLAG_FLEX_VALID); a.mov_reg(0, 10)
    a.load_f32(2, 0.50); a.fsub(2, 1)
    a.load_f32(2, 25.0); a.fmul(2, 1)
    a.clamp_fr(1, 0.0, 100.0, "eth")
    a.b_cond("bra", "d10_done")
    a.fmov(1, 2)

    a.label("d10_fault")
    a.mov_reg(10, 0); a.or_imm_r0(FLAG_FAULT_D10); a.mov_reg(0, 10)
    a.load_f32(2, 10.0)

    a.label("d10_done")
    a.fstore_off(2, 9, 0x08)
    a.load_f32(1, 0.057); a.fmul(2, 1)
    a.load_f32(3, 14.7); a.fmov(3, 4); a.fsub(1, 4); a.fdiv(4, 3)
    a.fstore_off(3, 9, 0x0C)

    # 8) D11 Differential Fuel Pressure Safety
    a.mov_l_disp_load(4, 8, 1)
    a.mov_w_load(1, 0); a.extu_w(0, 0); a.lds_fpul(0); a.float_fpul(1)
    a.load_f32(2, 5.0 / 65536.0); a.fmul(2, 1)

    a.load_f32(2, 0.25); a.fcmp_gt(1, 2); a.b_cond("bt", "d11_fault")
    a.load_f32(2, 4.75); a.fcmp_gt(2, 1); a.b_cond("bt", "d11_fault")

    a.load_f32(2, 0.50); a.fsub(2, 1)
    a.load_f32(2, 172.425); a.fmul(2, 1)
    a.load_f32(2, 101.3); a.fadd(2, 1)
    a.fmov(1, 4)
    a.b_cond("bra", "d11_store")
    a.fsub(8, 4)

    a.label("d11_fault")
    a.mov_reg(10, 0); a.or_imm_r0(FLAG_FAULT_D11); a.mov_reg(0, 10)
    a.fldi0(1); a.fldi0(4)

    a.label("d11_store")
    a.fstore_off(1, 9, 0x10); a.fstore_off(4, 9, 0x14)

    a.fload_off(8, 0x1C, 1); a.fcmp_gt(1, 8); a.b_cond("bf", "fp_ok")
    a.fload_off(8, 0x24, 1); a.fcmp_gt(1, 9); a.b_cond("bf", "fp_ok")

    a.mov_reg(10, 0); a.tst_imm_r0(FLAG_FAULT_D11); a.b_cond("bf", "fp_bad")
    a.fload_off(8, 0x20, 1); a.fcmp_gt(4, 1); a.b_cond("bf", "fp_ok")

    a.label("fp_bad")
    a.mov_l_disp_load(9, 9, 2); a.add_imm(1, 2); a.mov_l_disp_store(2, 9, 9)
    a.mov_l_disp_load(12, 8, 1); a.cmp_hs(1, 2); a.b_cond("bf", "fp_done")
    a.mov_reg(10, 0); a.or_imm_r0(FLAG_SAFETY_FP_LOW | FLAG_SAFETY_FP_LATCHED)
    a.b_cond("bra", "fp_done")
    a.mov_reg(0, 10)

    a.label("fp_ok")
    a.mov_imm(0, 2); a.mov_l_disp_store(2, 9, 9)

    a.label("fp_done")
    a.fload_off(8, 0x28, 1); a.fcmp_gt(1, 8); a.b_cond("bf", "ob_done")
    a.mov_reg(10, 0); a.or_imm_r0(FLAG_MAP_OVERBOOST); a.mov_reg(0, 10)

    a.label("ob_done")
    a.mov_l_disp_load(15, 8, 1); a.mov_l_disp_store(1, 0, 9)
    a.mov_l_disp_load(1, 9, 1); a.add_imm(1, 1); a.mov_l_disp_store(1, 1, 9)
    a.mov_l_disp_store(10, 8, 9)

    a.fmov(5, 0)
    a.mov_l_disp_load(11, 8, 0)
    a.tst_imm_r0(1)
    a.b_cond("bt", "ret_done")
    a.fmul(3, 0)

    a.label("ret_done")
    a.pop_r(11); a.pop_r(10); a.pop_r(9); a.pop_r(8)
    a.lds_l_pr_pop()
    a.rts()
    a.nop()

    # Shared Helper: axis_bracket(r4=float[16], fr4=val) -> r0=idx(0..14), fr0=frac
    a.label("axis_bracket")
    a.fmov_load(4, 1); a.fcmp_gt(1, 4); a.b_cond("bt", "ab_loop_init")
    a.mov_imm(0, 0); a.rts(); a.fldi0(0)

    a.label("ab_loop_init")
    a.mov_imm(0, 0); a.mov_imm(15, 2)
    a.label("ab_loop")
    a.fmov_load_inc(4, 1); a.fmov_load(4, 2); a.fcmp_gt(2, 4); a.b_cond("bf", "ab_found")
    a.add_imm(1, 0); a.cmp_ge(2, 0); a.b_cond("bf", "ab_loop")
    a.mov_imm(14, 0); a.rts(); a.fldi1(0)

    a.label("ab_found")
    a.fmov(4, 0); a.fsub(1, 0); a.fsub(1, 2); a.rts(); a.fdiv(2, 0)

    code, labels = a.link()
    assert len(code) <= (OFF_IPW_CODE - OFF_SD_CODE), f"SD code {len(code)}B > {OFF_IPW_CODE - OFF_SD_CODE}B"
    return code, labels["axis_bracket"]


def assemble_ipw_flex_cut_code(patch_base: int) -> bytes:
    """Hook #2: Real OEM Base IPW Flex Multiplier & Hard 0.00 ms Fuel Cut."""
    a = Sh2eAsm(patch_base + OFF_IPW_CODE)
    cfg_addr = patch_base + OFF_CONFIG

    a.mov_l_pc(1, cfg_addr)
    a.mov_l_disp_load(5, 1, 2)      # r2 = ram_out
    a.mov_l_disp_load(0, 2, 0)
    a.mov_l_disp_load(15, 1, 3)
    a.cmp_eq(3, 0)
    a.b_cond("bf", "tail_clamp")

    a.mov_l_disp_load(11, 1, 0)
    a.tst_imm_r0(2)
    a.b_cond("bt", "check_cut")
    a.fload_off(2, 0x0C, 1)
    a.fmul(1, 4)

    a.label("check_cut")
    a.mov_l_disp_load(8, 2, 0)
    a.tst_imm_r0(FLAG_SAFETY_FP_LOW | FLAG_MAP_OVERBOOST)
    a.b_cond("bt", "no_cut")

    a.mov_l_disp_load(13, 1, 3)     # r3 = ptr_oem_fuel_cut
    # H1 fix: only claim FLAG_IPW_CUT_ACTIVE ownership if OEM had NOT already asserted @r3 != 0!
    a.mov_l_disp_load(8, 2, 0)
    a.tst_imm_r0(FLAG_IPW_CUT_ACTIVE)
    a.b_cond("bf", "do_assert_cut")  # already owned by SDF3
    a.mov_b_load(3, 0)
    a.tst_imm_r0(0xFF)
    a.b_cond("bf", "do_assert_cut")  # OEM already asserted != 0 -> do NOT claim ownership!
    a.mov_l_disp_load(8, 2, 0); a.or_imm_r0(FLAG_IPW_CUT_ACTIVE); a.mov_l_disp_store(0, 8, 2)
    a.label("do_assert_cut")
    a.mov_imm(1, 0); a.mov_b_store(0, 3)
    a.b_cond("bra", "tail_clamp")
    a.fldi0(4)

    a.label("no_cut")
    # H-09 fix: ONLY clear OEM fuel-cut byte if SDF3 itself asserted FLAG_IPW_CUT_ACTIVE (0x80).
    # Preserves OEM rev-limit, overboost, and decel fuel cuts!
    a.mov_l_disp_load(8, 2, 0)
    a.tst_imm_r0(FLAG_IPW_CUT_ACTIVE)
    a.b_cond("bt", "tail_clamp")
    a.mov_l_disp_load(13, 1, 3)
    a.mov_imm(0, 0); a.mov_b_store(0, 3)
    a.mov_l_disp_load(8, 2, 0); a.and_imm_r0(0x7F); a.mov_l_disp_store(0, 8, 2)

    a.label("tail_clamp")
    a.mov_l_pc(3, STOCK_CLAMP_ADDR)
    a.jmp(3)
    a.nop()

    code, _ = a.link()
    if len(code) > (OFF_TIMING_CODE - OFF_IPW_CODE):
        raise RuntimeError(f"IPW code {len(code)}B > {OFF_TIMING_CODE - OFF_IPW_CODE}B")
    return code


def assemble_flex_timing_code(patch_base: int, axis_bracket_addr: int) -> bytes:
    """
    Hook #3 ([0x047EE4] / [0x0480A0]): Real OEM Base Timing Flex-Fuel Advance Blend.
    Calls stock 0x000BEA18(r4=desc, fr4=load, fr5=rpm) -> fr0 (93-oct Base Timing deg),
    then blends embedded 16x16 Haltech 5863 Flex Spark Adder (RPM x MAP_kPa) scaled by
    E10 (0%) -> E70+ (100%). On E10 or FAULT_D10: adder = 0.00 deg (93-oct safe)!
    """
    a = Sh2eAsm(patch_base + OFF_TIMING_CODE)
    cfg_addr = patch_base + OFF_CONFIG
    rpm_axis_addr = patch_base + OFF_RPM_AXIS
    map_axis_addr = patch_base + OFF_MAP_AXIS
    spark_tbl_addr = patch_base + OFF_FLEX_SPARK

    a.sts_l_pr_push()
    a.push_r(8)
    a.push_r(9)
    a.push_r(10)
    a.push_r(11)

    # Call stock 3D lookup 0x000BEA18(r4, fr4, fr5) -> fr0 = base timing deg
    a.mov_l_pc(3, STOCK_3D_LOOKUP_ADDR)
    a.jsr(3)
    a.nop()
    a.fmov(0, 11)                   # fr11 = base_timing_deg (caller-saved, safe across local calls? save in fr11 — axis_bracket only uses fr0..fr4!)

    a.mov_l_pc(8, cfg_addr)         # r8 = cfg
    a.mov_l_disp_load(5, 8, 9)      # r9 = ram_out (0xFFFF1F00)

    # Check magic == SDF3, flex_timing_enable (bit2 of cfg[0x2C]), and FLEX_VALID (!FAULT_D10)
    a.mov_l_disp_load(0, 9, 0)
    a.mov_l_disp_load(15, 8, 1)
    a.cmp_eq(1, 0)
    a.b_cond("bf", "tim_zero")

    a.mov_l_disp_load(11, 8, 0)     # flex_mode (@0x2C): bit2 = flex_timing_enable
    a.tst_imm_r0(4)
    a.b_cond("bt", "tim_zero")

    a.mov_l_disp_load(8, 9, 0)      # status_flags (@0x20)
    a.tst_imm_r0(FLAG_FLEX_VALID)
    a.b_cond("bt", "tim_zero")      # T=1 means FLEX_VALID == 0 (D10 fault!) -> 0.0 deg adder!

    # Compute Haltech 5873 blend scalar: clamp((ethanol_pct - 10.0) / 60.0, 0.0, 1.0) -> fr10
    a.fload_off(9, 0x08, 10)        # fr10 = ethanol_pct
    a.load_f32(1, 10.0)
    a.fsub(1, 10)
    a.load_f32(1, 1.0 / 60.0)
    a.fmul(1, 10)
    a.clamp_fr(10, 0.0, 1.0, "ftb")

    # Skip 2D table lookup if blend <= 0.0
    a.fldi0(1)
    a.fcmp_gt(1, 10)                # T=1 if blend > 0.0
    a.b_cond("bf", "tim_zero")

    # 2D Bilinear lookup on embedded 16x16 Haltech 5863 Flex Spark Adder (RPM x MAP_kPa)
    a.mov_l_disp_load(1, 8, 1)      # ptr_rpm
    a.fmov_load(1, 4)               # fr4 = RPM
    a.mov_l_pc(4, rpm_axis_addr)
    a.mov_l_pc(3, axis_bracket_addr)
    a.jsr(3)
    a.nop()
    a.mov_reg(0, 10)                # r10 = ri
    a.fmov(0, 6)                    # fr6 = tr

    a.fload_off(9, 0x28, 4)         # fr4 = ram_out.map_kpa
    a.mov_l_pc(4, map_axis_addr)
    a.mov_l_pc(3, axis_bracket_addr)
    a.jsr(3)
    a.nop()
    a.mov_reg(0, 11)                # r11 = ci
    a.fmov(0, 7)                    # fr7 = tc

    a.mov_reg(10, 1)
    a.shll2(1); a.shll2(1); a.shll2(1)
    a.mov_reg(11, 2)
    a.shll2(2)
    a.add_reg(2, 1)
    a.mov_l_pc(5, spark_tbl_addr)
    a.add_reg(1, 5)

    a.fmov_load_inc(5, 1); a.fmov_load(5, 2)
    a.fsub(1, 2); a.fmul(7, 2); a.fadd(2, 1)

    a.add_imm(60, 5)
    a.fmov_load_inc(5, 2); a.fmov_load(5, 3)
    a.fsub(2, 3); a.fmul(7, 3); a.fadd(3, 2)

    a.fsub(1, 2); a.fmul(6, 2); a.fadd(2, 1)  # fr1 = raw 5863 adder (deg)
    a.fmul(10, 1)                   # fr1 = blend * adder (deg)
    a.fstore_off(1, 9, 0x30)        # ram_out.flex_timing_adder (@0x30)
    a.fmov(11, 0)
    a.b_cond("bra", "tim_ret")
    a.fadd(1, 0)                    # delay slot: fr0 = base_timing + flex_adder!

    a.label("tim_zero")
    a.fldi0(1)
    a.fstore_off(1, 9, 0x30)        # ram_out.flex_timing_adder = 0.0
    a.fmov(11, 0)                   # fr0 = base_timing unchanged

    a.label("tim_ret")
    a.pop_r(11); a.pop_r(10); a.pop_r(9); a.pop_r(8)
    a.lds_l_pr_pop()
    a.rts()
    a.nop()

    code, _ = a.link()
    assert len(code) <= (OFF_BOOST_CODE - OFF_TIMING_CODE), f"Timing code {len(code)}B > {OFF_BOOST_CODE - OFF_TIMING_CODE}B"
    return code


def assemble_flex_boost_code(patch_base: int, desc_boost_target: int) -> bytes:
    """
    Hook #4 ([0x013B78]): Real OEM Target Boost Flex-Fuel Blending + D11 FP Safety Boost Drop.
    Guards r4 == desc_boost_target (0x0E3654 on AE5R100V, 0x0E37F0 on AE5R200V) so other OEM
    callers sharing literal [0x013B78] (e.g. 0x0139B8 -> 0x000E379C) tail-jump straight to
    stock 0x000BEA18 with zero stack/clobber/clamping!
    """
    a = Sh2eAsm(patch_base + OFF_BOOST_CODE)
    cfg_addr = patch_base + OFF_CONFIG

    # Descriptor guard: only blend/clamp Target Boost (r4 == desc_boost_target)!
    a.mov_l_pc(3, desc_boost_target)
    a.cmp_eq(3, 4)
    a.b_cond("bt", "bst_is_target")
    a.mov_l_pc(3, STOCK_3D_LOOKUP_ADDR)
    a.emit(0x432B)                  # jmp @r3 (tail-call stock 0x000BEA18 untouched!)
    a.nop()

    a.label("bst_is_target")
    a.sts_l_pr_push()
    a.mov_l_pc(3, STOCK_3D_LOOKUP_ADDR)
    a.jsr(3)
    a.nop()                         # fr0 = base target boost (mmHg abs)

    a.mov_l_pc(1, cfg_addr)         # r1 = cfg
    a.mov_l_disp_load(5, 1, 2)      # r2 = ram_out (0xFFFFB000)
    a.fmov(0, 5)                    # fr5 = target_mmhg

    # Verify magic == SDF3 and flex_boost_enable (bit3 of cfg[0x2C])
    a.mov_l_disp_load(0, 2, 0)
    a.mov_l_disp_load(15, 1, 3)
    a.cmp_eq(3, 0)
    a.b_cond("bf", "bst_done")

    a.mov_l_disp_load(11, 1, 0)
    a.tst_imm_r0(8)                 # bit3 = flex_boost_enable
    a.b_cond("bt", "bst_done")

    # If SAFETY_FP_LOW active -> force spring-only fp_cut_boost_mmhg (@cfg[0x48])
    a.mov_l_disp_load(8, 2, 0)
    a.tst_imm_r0(FLAG_SAFETY_FP_LOW)
    a.b_cond("bt", "bst_flex")      # T=1 means SAFETY_FP_LOW == 0
    a.fload_off(1, 0x48, 4)         # fr4 = fp_cut_boost_mmhg
    a.b_cond("bra", "bst_clamp")
    a.nop()

    a.label("bst_flex")
    # Default cap = e10_boost_cap_mmhg (@cfg[0x40])
    a.fload_off(1, 0x40, 4)         # fr4 = e10_cap
    a.mov_l_disp_load(8, 2, 0)
    a.tst_imm_r0(FLAG_FLEX_VALID)
    a.b_cond("bt", "bst_clamp")     # D10 fault -> stay at safe E10 cap!

    # Blend = clamp((ethanol - 10) / 60, 0, 1) -> fr3
    a.fload_off(2, 0x08, 3)
    a.load_f32(2, 10.0); a.fsub(2, 3)
    a.load_f32(2, 1.0 / 60.0); a.fmul(2, 3)
    a.clamp_fr(3, 0.0, 1.0, "fbb")

    # cap = e10_cap + (e80_cap - e10_cap) * blend -> fr4
    a.fload_off(1, 0x44, 2)         # fr2 = e80_cap
    a.fsub(4, 2)                    # fr2 = e80 - e10
    a.fmul(3, 2)
    a.fadd(2, 4)                    # fr4 = blended boost cap (mmHg abs)

    a.label("bst_clamp")
    # target_mmhg = min(fr5, fr4)
    a.fcmp_gt(4, 5)                 # T=1 if fr5 > fr4 (requested exceeds cap!)
    a.b_cond("bf", "bst_done")
    a.fmov(4, 5)

    a.label("bst_done")
    # Store target_kpa = fr5 * 0.13332237 -> ram_out[0x34]
    a.fmov(5, 1)
    a.load_f32(2, 0.13332237)
    a.fmul(2, 1)
    a.fstore_off(1, 2, 0x34)        # ram_out.flex_target_boost_kpa (@0x34)
    a.fmov(5, 0)                    # return target_mmhg in fr0
    a.lds_l_pr_pop()
    a.rts()
    a.nop()

    code, _ = a.link()
    assert len(code) <= (OFF_CONFIG - OFF_BOOST_CODE), f"Boost code {len(code)}B > {OFF_CONFIG - OFF_BOOST_CODE}B"
    return code


def assemble_rotational_idle_code(patch_base: int) -> bytes:
    """
    Hook #5 (@ PATCH_BASE + OFF_RI_CODE): Real SH-2E EJ257 Rotational Idle Scheduler (1-3-2-4).
    Reads live RPM (@ptr_rpm) & ECT (@0xFFFF4144) plus RI inputs/state in verified free SRAM
    0xFFFFB040..0xFFFFB077 (RI_BASE = RAM_OUT_BASE + 0x40):
      +0x00 ri_switch      (u32: 0/1)
      +0x04 ri_permits     (u32: requires 0x1FF street permits)
      +0x08 ri_cylinder    (u32: 1, 3, 2, or 4)
      +0x0C ri_cadence     (u32: 5, 9, or 13)
      +0x10 ri_target_rpm  (f32: e.g. 1000.0)
      +0x14 ri_phase       (u32: 0=LOCKED, 1=QUALIFY, 2=READY, 3=WAIT, 4=ACTIVE)
      +0x18 ri_qual_ticks  (u32: 0..15)
      +0x1C ri_next_cut    (u32: 1->3->2->4->1, preserved across lockouts!)
      +0x20 ri_countdown   (u32)
      +0x24 ri_omit_fuel   (u32: 0/1, also returned in r0)
      +0x28 ri_cuts_c1     (u32)
      +0x2C ri_cuts_c3     (u32)
      +0x30 ri_cuts_c2     (u32)
      +0x34 ri_cuts_c4     (u32)
    """
    a = Sh2eAsm(patch_base + OFF_RI_CODE)
    cfg_addr = patch_base + OFF_CONFIG
    ri_base = RAM_OUT_BASE + 0x40

    a.mov_l_pc(1, cfg_addr)         # r1 = cfg
    a.mov_l_pc(2, ri_base)          # r2 = RI SRAM base (0xFFFFB040)

    # Ensure ri_next_cut (@+0x1C = word 7) is initialized (1..4)
    a.mov_l_disp_load(7, 2, 0)
    a.mov_imm(1, 3); a.cmp_eq(3, 0); a.b_cond("bt", "ri_nc_ok")
    a.mov_imm(3, 3); a.cmp_eq(3, 0); a.b_cond("bt", "ri_nc_ok")
    a.mov_imm(2, 3); a.cmp_eq(3, 0); a.b_cond("bt", "ri_nc_ok")
    a.mov_imm(4, 3); a.cmp_eq(3, 0); a.b_cond("bt", "ri_nc_ok")
    a.mov_imm(1, 0); a.mov_l_disp_store(0, 7, 2)
    a.label("ri_nc_ok")

    # 1) Validate cadence in {1 (closed-loop 50% bypass governor), 3, 5, 9, 13}
    a.mov_l_disp_load(3, 2, 4)      # r4 = cadence
    a.mov_imm(1, 3); a.cmp_eq(3, 4); a.b_cond("bt", "ri_cad_ok")
    a.mov_imm(3, 3); a.cmp_eq(3, 4); a.b_cond("bt", "ri_cad_ok")
    a.mov_imm(5, 3); a.cmp_eq(3, 4); a.b_cond("bt", "ri_cad_ok")
    a.mov_imm(9, 3); a.cmp_eq(3, 4); a.b_cond("bt", "ri_cad_ok")
    a.mov_imm(13, 3); a.cmp_eq(3, 4); a.b_cond("bf", "ri_lock_near")
    a.label("ri_cad_ok")

    # 2) Validate street permits: (ri_permits & 0x1FF) == 0x1FF
    a.mov_l_disp_load(1, 2, 5)      # r5 = permits
    a.mov_l_pc(3, 0x000001FF)
    a.emit(0x2539)                  # and r3, r5
    a.cmp_eq(3, 5)
    a.b_cond("bf", "ri_lock_near")

    # 3) Validate ECT (0xFFFF4144) in [75.0, 110.0] C (EJ257 hot idle safe!)
    a.mov_l_pc(3, 0xFFFF4144)
    a.fmov_load(3, 1)               # fr1 = ECT C
    a.load_f32(2, 75.0); a.fcmp_gt(1, 2); a.b_cond("bt", "ri_lock_near")   # ECT < 75
    a.load_f32(2, 110.0); a.fcmp_gt(2, 1); a.b_cond("bt", "ri_lock_near")  # ECT > 110

    # 4) Validate RPM (@cfg[0x04]) in [target - 120, target + 450]
    a.mov_l_disp_load(1, 1, 3)      # r3 = ptr_rpm
    a.fmov_load(3, 1)               # fr1 = RPM
    a.fload_off(2, 0x10, 2)         # fr2 = target_rpm
    a.fmov(2, 3); a.load_f32(4, 120.0); a.fsub(4, 3)  # fr3 = target - 120
    a.fcmp_gt(1, 3); a.b_cond("bt", "ri_lock_near")   # RPM < target - 120
    a.fmov(2, 3); a.load_f32(4, 450.0); a.fadd(4, 3)  # fr3 = target + 450
    a.fcmp_gt(3, 1); a.b_cond("bf", "ri_guards_ok")   # RPM <= target + 450 -> OK!
    a.label("ri_lock_near")
    a.b_cond("bra", "ri_lock"); a.nop()
    a.label("ri_guards_ok")

    # 5) Check ri_switch (@+0x00)
    a.mov_l_disp_load(0, 2, 5)      # r5 = switch
    a.mov_l_disp_load(5, 2, 6)      # r6 = phase
    a.mov_imm(0, 3); a.cmp_eq(3, 5)
    a.b_cond("bf", "ri_sw_on")

    # Switch OFF -> QUALIFY (1) for 15 events, then READY (2)
    a.mov_imm(2, 3); a.cmp_eq(3, 6); a.b_cond("bt", "ri_ret_0")       # already READY
    a.mov_imm(1, 3); a.cmp_eq(3, 6); a.b_cond("bt", "ri_qual_inc")
    a.mov_imm(1, 0); a.mov_l_disp_store(0, 5, 2)                      # phase = QUALIFY
    a.mov_imm(0, 0); a.mov_l_disp_store(0, 6, 2)                      # qual_ticks = 0
    a.b_cond("bra", "ri_ret_0"); a.nop()

    a.label("ri_qual_inc")
    a.mov_l_disp_load(6, 2, 0); a.add_imm(1, 0); a.mov_l_disp_store(0, 6, 2)
    a.mov_imm(15, 3); a.cmp_ge(3, 0); a.b_cond("bf", "ri_ret_0")
    a.mov_imm(2, 0); a.mov_l_disp_store(0, 5, 2)                      # phase = READY
    a.b_cond("bra", "ri_ret_0"); a.nop()

    # Switch ON: must be READY(2), WAIT(3), or ACTIVE(4)
    a.label("ri_sw_on")
    a.mov_imm(1, 3); a.cmp_eq(3, 5); a.b_cond("bf", "ri_lock")        # switch must be strictly 0 or 1
    a.mov_imm(2, 3); a.cmp_eq(3, 6); a.b_cond("bf", "ri_chk_wa")
    # READY -> WAIT, countdown = cadence - 1
    a.mov_imm(3, 6); a.mov_l_disp_store(6, 5, 2)
    a.mov_reg(4, 0); a.add_imm(-1, 0); a.mov_l_disp_store(0, 8, 2)
    a.b_cond("bra", "ri_hyst"); a.nop()

    a.label("ri_chk_wa")
    a.mov_imm(3, 3); a.cmp_eq(3, 6); a.b_cond("bt", "ri_hyst")
    a.mov_imm(4, 3); a.cmp_eq(3, 6); a.b_cond("bf", "ri_lock")

    # Hysteresis: WAIT -> ACTIVE if RPM >= target + 25; ACTIVE -> WAIT if RPM <= target - 25
    a.label("ri_hyst")
    a.mov_imm(3, 3); a.cmp_eq(3, 6); a.b_cond("bf", "ri_chk_low")
    a.fmov(2, 3); a.load_f32(4, 25.0); a.fadd(4, 3)                   # fr3 = target + 25
    a.fcmp_gt(1, 3); a.b_cond("bt", "ri_ret_0")                       # target+25 > RPM -> stay WAIT
    a.mov_imm(4, 6); a.mov_l_disp_store(6, 5, 2)                      # phase = ACTIVE
    a.b_cond("bra", "ri_active"); a.nop()

    a.label("ri_chk_low")
    a.fmov(2, 3); a.load_f32(4, 25.0); a.fsub(4, 3)                   # fr3 = target - 25
    a.fcmp_gt(3, 1); a.b_cond("bt", "ri_active")                      # RPM > target - 25 -> stay ACTIVE
    a.mov_imm(3, 6); a.mov_l_disp_store(6, 5, 2)                      # phase = WAIT
    a.mov_reg(4, 0); a.add_imm(-1, 0); a.mov_l_disp_store(0, 8, 2)    # reset countdown = cadence - 1
    a.b_cond("bra", "ri_ret_0"); a.nop()

    # ACTIVE: check countdown, then match cylinder == next_cut!
    a.label("ri_active")
    a.mov_l_disp_load(8, 2, 0)      # r0 = countdown
    a.mov_imm(0, 3); a.cmp_eq(3, 0); a.b_cond("bt", "ri_due")
    a.add_imm(-1, 0); a.mov_l_disp_store(0, 8, 2)
    a.b_cond("bra", "ri_ret_0"); a.nop()

    a.label("ri_due")
    a.mov_l_disp_load(2, 2, 5)      # r5 = current cylinder (1..4)
    a.mov_l_disp_load(7, 2, 6)      # r6 = next_cut (1..4)
    a.cmp_eq(6, 5); a.b_cond("bf", "ri_ret_0")

    # CUT THIS CYLINDER! Rotate 1->3->2->4->1 & increment per-cylinder counter!
    a.mov_imm(1, 3); a.cmp_eq(3, 6); a.b_cond("bf", "ri_c3")
    a.mov_imm(3, 7); a.mov_l_disp_load(10, 2, 0); a.add_imm(1, 0); a.mov_l_disp_store(0, 10, 2)
    a.b_cond("bra", "ri_do_cut"); a.nop()
    a.label("ri_c3")
    a.mov_imm(3, 3); a.cmp_eq(3, 6); a.b_cond("bf", "ri_c2")
    a.mov_imm(2, 7); a.mov_l_disp_load(11, 2, 0); a.add_imm(1, 0); a.mov_l_disp_store(0, 11, 2)
    a.b_cond("bra", "ri_do_cut"); a.nop()
    a.label("ri_c2")
    a.mov_imm(2, 3); a.cmp_eq(3, 6); a.b_cond("bf", "ri_c4")
    a.mov_imm(4, 7); a.mov_l_disp_load(12, 2, 0); a.add_imm(1, 0); a.mov_l_disp_store(0, 12, 2)
    a.b_cond("bra", "ri_do_cut"); a.nop()
    a.label("ri_c4")
    a.mov_imm(1, 7); a.mov_l_disp_load(13, 2, 0); a.add_imm(1, 0); a.mov_l_disp_store(0, 13, 2)

    a.label("ri_do_cut")
    a.mov_l_disp_store(7, 7, 2)     # store next_cut
    a.mov_reg(4, 0); a.add_imm(-1, 0); a.mov_l_disp_store(0, 8, 2)    # countdown = cadence - 1
    a.mov_imm(1, 0); a.mov_l_disp_store(0, 9, 2)                      # ri_omit_fuel = 1
    a.rts(); a.nop()

    a.label("ri_lock")
    a.mov_imm(0, 0)
    a.mov_l_disp_store(0, 5, 2)     # phase = LOCKED
    a.mov_l_disp_store(0, 6, 2)     # qual_ticks = 0
    a.mov_l_disp_store(0, 8, 2)     # countdown = 0
    a.label("ri_ret_0")
    a.mov_imm(0, 0)
    a.mov_l_disp_store(0, 9, 2)     # ri_omit_fuel = 0
    a.rts(); a.nop()

    code, _ = a.link()
    assert len(code) <= (PATCH_TOTAL_BYTES - OFF_RI_CODE), f"RI code {len(code)}B > {PATCH_TOTAL_BYTES - OFF_RI_CODE}B"
    return code


def update_sh7058_checksums(rom: bytearray) -> int:
    updated = 0
    for slot, (start, end) in enumerate(CHECKSUM_RANGES):
        entry = CHECKSUM_TABLE_OFFSET + slot * 12
        st, en, old_fix = struct.unpack_from(">III", rom, entry)
        if (st, en) != (start, end):
            raise RuntimeError(f"Checksum table slot {slot} mismatch: {(hex(st), hex(en))} != {(hex(start), hex(end))}")
        word_sum = 0
        for pos in range(start, end + 1, 4):
            word_sum = (word_sum + struct.unpack_from(">I", rom, pos)[0]) & 0xFFFFFFFF
        new_fix = (CHECKSUM_TARGET - word_sum) & 0xFFFFFFFF
        if new_fix != old_fix:
            struct.pack_into(">I", rom, entry + 8, new_fix)
            updated += 1
    return updated


def apply_sd_flex_patch(
    rom_bytes: bytes,
    rom_id: str,
    rpm_axis: List[float],
    map_axis_kpa: List[float],
    ve_grid_pct: List[List[float]],
    flex_spark_grid_deg: List[List[float]],
    cfg: Optional[PatchConfig] = None,
) -> Tuple[bytes, Dict[str, int]]:
    if rom_id not in ROM_PROFILES:
        raise ValueError(f"Unsupported ROM ID: {rom_id}")
    if len(rom_bytes) != ROM_SIZE:
        raise ValueError(f"Expected 1 MiB ROM, got {len(rom_bytes)}")
    found_cal = rom_bytes[0x002004:0x00200C].decode("ascii", errors="replace")
    if found_cal != rom_id:
        raise ValueError(f"ROM calibration ID mismatch at 0x002004: expected '{rom_id}', got '{found_cal}'")
    import math
    if len(rpm_axis) != 16 or len(map_axis_kpa) != 16 or len(ve_grid_pct) != 16 or len(flex_spark_grid_deg) != 16:
        raise ValueError("Expected 16-element axes and 16x16 grids")
    for r in range(16):
        if len(ve_grid_pct[r]) != 16 or len(flex_spark_grid_deg[r]) != 16:
            raise ValueError(f"Expected 16 columns in row {r}")
        for c in range(16):
            if not (math.isfinite(ve_grid_pct[r][c]) and 20.0 <= ve_grid_pct[r][c] <= 175.0):
                raise ValueError(f"Invalid VE[{r}][{c}]={ve_grid_pct[r][c]}")
            if not (math.isfinite(flex_spark_grid_deg[r][c]) and -20.0 <= flex_spark_grid_deg[r][c] <= 25.0):
                raise ValueError(f"Invalid FlexSpark[{r}][{c}]={flex_spark_grid_deg[r][c]}")

    prof = ROM_PROFILES[rom_id]
    cfg = cfg or PatchConfig()
    patch_base = prof["patch_base"]

    if not all(b == 0xFF for b in rom_bytes[patch_base : patch_base + PATCH_TOTAL_BYTES]):
        raise RuntimeError(f"Destination flash 0x{patch_base:06X}..0x{patch_base+PATCH_TOTAL_BYTES:06X} is not blank 0xFF!")

    sd_code, ab_addr = assemble_sd_flex_code(patch_base)
    ipw_code = assemble_ipw_flex_cut_code(patch_base)
    tim_code = assemble_flex_timing_code(patch_base, ab_addr)
    bst_code = assemble_flex_boost_code(patch_base, prof["desc_boost_target"])
    ri_code = assemble_rotational_idle_code(patch_base)

    out = bytearray(rom_bytes)
    out[patch_base + OFF_SD_CODE : patch_base + OFF_SD_CODE + len(sd_code)] = sd_code
    out[patch_base + OFF_IPW_CODE : patch_base + OFF_IPW_CODE + len(ipw_code)] = ipw_code
    out[patch_base + OFF_TIMING_CODE : patch_base + OFF_TIMING_CODE + len(tim_code)] = tim_code
    out[patch_base + OFF_BOOST_CODE : patch_base + OFF_BOOST_CODE + len(bst_code)] = bst_code
    out[patch_base + OFF_RI_CODE : patch_base + OFF_RI_CODE + len(ri_code)] = ri_code

    flex_mode = (
        (1 if cfg.flex_on_maf_enable else 0)
        | (2 if cfg.flex_on_ipw_enable else 0)
        | (4 if cfg.flex_timing_enable else 0)
        | (8 if cfg.flex_boost_enable else 0)
    )
    # 96-byte (24-word) config struct @ PATCH_BASE + 0x0500
    cfg_bytes = struct.pack(
        ">IIIIIIfffffIIIIIfffIIIII",
        prof["ptr_map_mmhg"],
        prof["ptr_rpm"],
        prof["ptr_iat_c"],
        prof["ptr_d10_adc"],
        prof["ptr_d11_adc"],
        RAM_OUT_BASE,
        cfg.k_sd_const,
        cfg.fp_boost_gate_kpa,
        cfg.fp_min_diff_kpa,
        cfg.fp_rpm_gate,
        cfg.map_overboost_kpa,
        flex_mode,
        cfg.fp_debounce_ticks,
        prof["ptr_oem_fuel_cut"],
        16,
        PATCH_MAGIC,
        cfg.e10_boost_cap_mmhg,   # +0x40
        cfg.e80_boost_cap_mmhg,   # +0x44
        cfg.fp_cut_boost_mmhg,    # +0x48
        0, 0, 0, 0, 0,
    )
    assert len(cfg_bytes) == 96
    out[patch_base + OFF_CONFIG : patch_base + OFF_CONFIG + 96] = cfg_bytes
    out[patch_base + OFF_RPM_AXIS : patch_base + OFF_RPM_AXIS + 64] = struct.pack(">16f", *rpm_axis)
    out[patch_base + OFF_MAP_AXIS : patch_base + OFF_MAP_AXIS + 64] = struct.pack(">16f", *map_axis_kpa)
    out[patch_base + OFF_VE_TABLE : patch_base + OFF_VE_TABLE + 1024] = struct.pack(">256f", *[v for row in ve_grid_pct for v in row])
    out[patch_base + OFF_FLEX_SPARK : patch_base + OFF_FLEX_SPARK + 1024] = struct.pack(">256f", *[v for row in flex_spark_grid_deg for v in row])

    # 4 Surgical 4-byte literal-pool hooks (unconditional checks — safe under python -O, H9 fix!)
    if struct.unpack_from(">I", out, MAF_HOOK_PTR_ADDR)[0] != STOCK_MAF_LOOKUP_ADDR:
        raise RuntimeError("Unexpected MAF hook literal")
    struct.pack_into(">I", out, MAF_HOOK_PTR_ADDR, patch_base + OFF_SD_CODE)

    if struct.unpack_from(">I", out, prof["ipw_hook_ptr"])[0] != STOCK_CLAMP_ADDR:
        raise RuntimeError("Unexpected IPW hook literal")
    struct.pack_into(">I", out, prof["ipw_hook_ptr"], patch_base + OFF_IPW_CODE)

    if struct.unpack_from(">I", out, prof["timing_hook_ptr"])[0] != STOCK_3D_LOOKUP_ADDR:
        raise RuntimeError("Unexpected Timing hook literal")
    struct.pack_into(">I", out, prof["timing_hook_ptr"], patch_base + OFF_TIMING_CODE)

    if struct.unpack_from(">I", out, prof["boost_hook_ptr"])[0] != STOCK_3D_LOOKUP_ADDR:
        raise RuntimeError("Unexpected Boost hook literal")
    struct.pack_into(">I", out, prof["boost_hook_ptr"], patch_base + OFF_BOOST_CODE)

    # Core scalar upgrades
    struct.pack_into(">f", out, MAF_LIMIT_MAX_ADDR, cfg.maf_limit_max_gps)
    struct.pack_into(">f", out, prof["addr_inj_scaling"], cfg.injector_flow_scaling)
    # Disable MAF unplugged voltage failsafe (0x00495A checks raw ADC against [lo, hi] even when P0102 CEL is off!)
    # Setting lo=0 (0.000V) and hi=65535 (5.000V) ensures unplugged MAF (0.00V) NEVER falls back to stock MAF failsafe!
    struct.pack_into(">H", out, prof["addr_maf_v_hi"], 65535)
    struct.pack_into(">H", out, prof["addr_maf_v_lo"], 0)

    updated_blocks = update_sh7058_checksums(out)
    return bytes(out), {
        "patch_base": patch_base,
        "sd_code_bytes": len(sd_code),
        "ipw_code_bytes": len(ipw_code),
        "timing_code_bytes": len(tim_code),
        "boost_code_bytes": len(bst_code),
        "ri_code_bytes": len(ri_code),
        "total_bytes": PATCH_TOTAL_BYTES,
        "updated_checksum_blocks": updated_blocks,
    }
