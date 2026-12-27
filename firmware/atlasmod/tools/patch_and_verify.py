#!/usr/bin/env python3
"""
AtlasMod v2.1 SH7058 ROM Patcher, Layout Exporter & Full-OEM-Path Adversarial SH-2E Verifier.

Safety invariants (all enforced unconditionally — ZERO assert statements for safety checks):
  - Verifies stock ROM SHA-256 hashes before patching.
  - Verifies contiguous 0xFF flash caves & original hook literal values.
  - Exports exact target-compiled RAM/Flash layout JSON from ELF export header (ZERO drift!).
  - Executes full adversarial SH-2E emulation on BOTH AE5R100V and AE5R200V covering:
      C1: OEM callback queue (0xFFFF4968..0xFFFF5B60) & ring buffer (0xFFFFAE90..0xFFFFB124) untouched
      C2: Lights + Wipers NEVER trigger DBW throttle
      C3: Shared-literal boost hook passes baro comp (1.000) and sub-baro (535 mmHg) untouched
      C4: AE5R200V WGDC/timing/AVCS descriptors strictly match & enforce safety caps
      C5: Verified E39 FBKC / E41 FLKC trigger severe knock protection on both ROMs
      H1/H9: Live SH-2E execution of am_hook_can_b8 (stock len=4 pass, OOB reject, NaN reject, CRC32 commit, disarm)
      H3: Tip-in flex applies ONCE (1.20x, NOT 1.44x) across OEM 0x424C0/0x4267C
      H6: Genuine OEM Knock Sum Cyl 4 (E168) retards ONLY timingCylD
  - Writes patched 1 MiB ROM images ONLY AFTER every check passes on BOTH revisions!
"""

import hashlib
import json
import os
import struct
import sys
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPO_ROOT = ROOT.parents[1]
BUILD_DIR = ROOT / "build"

def _resolve_existing_dir(env_key: str, candidates: list[Path]) -> Path:
    override = os.environ.get(env_key, "").strip()
    if override:
        return Path(override)
    for cand in candidates:
        if cand.exists():
            return cand
    return candidates[0]

EMU_DIR = _resolve_existing_dir("STI_EMU_DIR", [
    REPO_ROOT / "tools" / "sti",
    Path(r"C:\Users\shred\Documents\Codex\2026-12-22\i-wan\outputs\2015-STI-ECU-check"),
    Path("/mnt/c/Users/shred/Documents/Codex/2026-12-22/i-wan/outputs/2015-STI-ECU-check"),
])
if str(EMU_DIR) not in sys.path:
    sys.path.insert(0, str(EMU_DIR))

from sh2e_emu import Sh2eEmulator

ROM_DIR = _resolve_existing_dir("STI_ROM_DIR", [
    Path(r"C:\Users\shred\Documents\Codex\2026-12-22\i-wan\outputs\STI references\ROMs"),
    Path("/mnt/c/Users/shred/Documents/Codex/2026-12-22/i-wan/outputs/STI references/ROMs"),
])

CHECKSUM_TABLE_ADDR = 0x0FFB80
CHECKSUM_TARGET = 0x5AA5A55A

AM_RTT_CMD_COMMIT = 0x434D4954
AM_RTT_CMD_DISARM = 0x44495341
AM_RTT_CMD_READ = 0x52454144
AM_RTT_VE_ENABLE = 1 << 0
AM_RTT_FLEX_SPK_ENABLE = 1 << 1
AM_RTT_TRIMS_ENABLE = 1 << 2
AM_RTT_AUTOVE_ARMED = 1 << 3

PROFILES = {
    "AE5R100V": {
        "rom_file": ROM_DIR / "AE5R100V.hex",
        "stock_sha256": "cbee72892fb4cec243f6ec200bfa43b011ec2b7a84b7a32ed2f2af4b68489fbd",
        "cal_id_addr": 0x002004,
        "code_base": 0x0B6348,
        "code_max": 20664,
        "cfg_base": 0x0F079C,
        "cfg_max": 33124,
        "maf_limit_max_addr": 0x0C4AC8,
        "map_fault_hi_addr": 0x0DF886,
        "map_fault_lo_addr": 0x0DF888,
        "ring_buf_start": 0xFFFFAE90,
        "ring_buf_writer_pc": 0x09C916,
        "boost_baro_pc": 0x0139AC,
        "tipin_fn_pc": 0x0424C0,
        "tipin_base_ram": 0xFFFF7FD8,
        "tipin_comp_ram": 0xFFFF7FDC,
        "tipin_flag_ram": 0xFFFF87DB,
        "tipin_dtps_ram": 0xFFFF6590,
        "tipin_ect_ram": 0xFFFF65FC,
        "can_b8_rx_buf": 0xFFFFBAE4,
        "can_b8_sid_slot": 0xFFFFBD6F,
        "can_b8_orig": 0x000A92B0,
        "can_b8_nrc_fn": 0x000A7302,
        "can_b8_tx_send_fn": 0x000A9496,
        "can_b8_tx_copy_fn": 0x000A99C6,
        "fcut_arb_pc": 0x00044E44,
        "fcut_mask_ram": 0xFFFF8100,
        "fcut_post_cyl1_ram": 0xFFFF8023,
        "final_ipw_fn_pc": 0x00037664,
        "ipw_ram_shift": 0x00,
        "hooks": {
            "boot_init":       (0x00DFA0, 0x0000ADC4),
            "maf":             (0x004994, 0x000BE964),
            "ipw_clamp":       (0x037834, 0x000BE6A0),
            "final_ipw_clamp": (0x0377F0, 0x000BE6A0),
            "timing":          (0x047EE4, 0x000BEA18),
            "boost":      (0x013B78, 0x000BEA18),
            "wgdc":       (0x013E88, 0x000BEA18),
            "rev_cut":    (0x0431EC, 0x000D1DB0),
            "rev_resume": (0x0431F4, 0x000D1DB4),
            "pol_fuel":   (0x03D9BC, 0x000BEA18),
            "crank":      (0x037154, 0x000BE964),
            "tipin":      (0x04256C, 0x000BE964),
            "dbw":        (0x0BC790, 0x000BEA18),
            "avcs_in":    (0x06C414, 0x000BEA18),
            "avcs_ex":    (0x06DDEC, 0x000BEA18),
            "cyl_timing": (0x04BDD8, 0x000BEA18),
            "can_b8_a":   (0x0EE95C, 0x000A92B0),
            "can_b8_b":   (0x0EEA04, 0x000A92B0),
            "can_tx_140": (0x01468C, 0x0001911E),
            "can_tx_144": (0x014B58, 0x0001911E),
            "can_tx_360": (0x014DCC, 0x0001911E),
            "can_tx_361": (0x015044, 0x0001911E),
            "fcut_c1":    (0x044FA8, 0x000321D4),
            "fcut_c2":    (0x044FAC, 0x000321E0),
            "fcut_c3":    (0x044FB0, 0x000321EC),
            "fcut_c4":    (0x044FB4, 0x000321F8),
        },
        "ram": {
            "rpm": 0xFFFF696C, "map_mmhg": 0xFFFF64B8, "baro": 0xFFFF6BE4,
            "iat": 0xFFFF4128, "vbatt": 0xFFFF4130, "ect": 0xFFFF4144, "vss": 0xFFFF6948,
            "tps_deg": 0xFFFF6580, "pedal": 0xFFFF6788, "load": 0xFFFF66A4,
            "fbkc": 0xFFFF853C, "flkc": 0xFFFF85D8, "iam": 0xFFFF32F8,
            "knock_c1": 0xFFFF84F9, "knock_c2": 0xFFFF84FA,
            "knock_c3": 0xFFFF84FB, "knock_c4": 0xFFFF84FC,
            "tgv_l": 0xFFFF4046, "tgv_r": 0xFFFF403A, "gear": 0xFFFF6B52,
            "sw_clutch": 0xFFFF691A, "sw_brake": 0xFFFF6200, "sw_neutral": 0xFFFF68F6,
            "sw_defog": 0xFFFF6912, "sw_set": 0xFFFF61FE, "sw_res": 0xFFFF61FF,
            "sw_lights": 0xFFFF6910, "sw_wiper": 0xFFFF6913, "si_drive": 0xFFFF5E61,
            "fuel_cut_flag": 0xFFFF8068,
        },
        "descs": {
            "maf": 0x0E8D8C, "timing_pwr": 0x0E7AF8, "boost": 0x0E3654,
            "boost_baro": 0x0E3600, "wg_start": 0x0E3638, "wg_max": 0x0E361C,
            "pol1": 0x0E6DE8, "crank": 0x0E6044, "crank_d": 0x0E6080, "tipin_a": 0x0E6970, "tipin_comp": 0x0E6998,
            "dbw_pwr": 0x0E8A8C, "avcs_in_pwr": 0x0E9300, "avcs_in_warmup": 0x0E931C,
            "avcs_ex_pwr": 0x0E93C4, "avcs_ex_warmup": 0x0E93E0,
            "cyl_a": 0x0E7D98, "cyl_b": 0x0E7DB4, "cyl_c": 0x0E7DD0, "cyl_d": 0x0E7DEC,
        },
    },
    "AE5R200V": {
        "rom_file": ROM_DIR / "AE5R200V.hex",
        "stock_sha256": "8ca6ddedcee0dff730f9b9efdd47eb183c1155d62b66af5638d8850792030225",
        "cal_id_addr": 0x002004,
        "code_base": 0x0B6504,
        "code_max": 20220,
        "cfg_base": 0x0F0938,
        "cfg_max": 32712,
        "maf_limit_max_addr": 0x0C4AC8,
        "map_fault_hi_addr": 0x0DFA22,
        "map_fault_lo_addr": 0x0DFA24,
        "ring_buf_start": 0xFFFFAEA4,
        "ring_buf_writer_pc": 0x09CAD2,
        "boost_baro_pc": 0x0139AC,
        "tipin_fn_pc": 0x04267C,
        "tipin_base_ram": 0xFFFF7FEC,
        "tipin_comp_ram": 0xFFFF7FF0,
        "tipin_flag_ram": 0xFFFF87EF,
        "tipin_dtps_ram": 0xFFFF6590,
        "tipin_ect_ram": 0xFFFF65FC,
        "can_b8_rx_buf": 0xFFFFBAF8,
        "can_b8_sid_slot": 0xFFFFBD83,
        "can_b8_orig": 0x000A946C,
        "can_b8_nrc_fn": 0x000A74BE,
        "can_b8_tx_send_fn": 0x000A9652,
        "can_b8_tx_copy_fn": 0x000A9B82,
        "fcut_arb_pc": 0x00045000,
        "fcut_mask_ram": 0xFFFF8114,
        "fcut_post_cyl1_ram": 0xFFFF8037,
        "final_ipw_fn_pc": 0x00037820,
        "ipw_ram_shift": 0x14,
        "hooks": {
            "boot_init":       (0x00DFA0, 0x0000ADC4),
            "maf":             (0x004994, 0x000BE964),
            "ipw_clamp":       (0x0379F0, 0x000BE6A0),
            "final_ipw_clamp": (0x0379AC, 0x000BE6A0),
            "timing":          (0x0480A0, 0x000BEA18),
            "boost":      (0x013B78, 0x000BEA18),
            "wgdc":       (0x013E88, 0x000BEA18),
            "rev_cut":    (0x0433A8, 0x000D1DC0),
            "rev_resume": (0x0433B0, 0x000D1DC4),
            "pol_fuel":   (0x03DB78, 0x000BEA18),
            "crank":      (0x037310, 0x000BE964),
            "tipin":      (0x042728, 0x000BE964),
            "dbw":        (0x0BC790, 0x000BEA18),
            "avcs_in":    (0x06C5D0, 0x000BEA18),
            "avcs_ex":    (0x06DFA8, 0x000BEA18),
            "cyl_timing": (0x04BF94, 0x000BEA18),
            "can_b8_a":   (0x0EEAF8, 0x000A946C),
            "can_b8_b":   (0x0EEBA0, 0x000A946C),
            "can_tx_140": (0x01468C, 0x0001911E),
            "can_tx_144": (0x014B58, 0x0001911E),
            "can_tx_360": (0x014DCC, 0x0001911E),
            "can_tx_361": (0x015044, 0x0001911E),
            "fcut_c1":    (0x045164, 0x00032390),
            "fcut_c2":    (0x045168, 0x0003239C),
            "fcut_c3":    (0x04516C, 0x000323A8),
            "fcut_c4":    (0x045170, 0x000323B4),
        },
        "ram": {
            "rpm": 0xFFFF6980, "map_mmhg": 0xFFFF64B8, "baro": 0xFFFF6BF8,
            "iat": 0xFFFF4128, "vbatt": 0xFFFF4130, "ect": 0xFFFF4144, "vss": 0xFFFF695C,
            "tps_deg": 0xFFFF6580, "pedal": 0xFFFF679C, "load": 0xFFFF66B8,
            "fbkc": 0xFFFF8550, "flkc": 0xFFFF85EC, "iam": 0xFFFF32F8,
            "knock_c1": 0xFFFF850D, "knock_c2": 0xFFFF850E,
            "knock_c3": 0xFFFF850F, "knock_c4": 0xFFFF8510,
            "tgv_l": 0xFFFF4046, "tgv_r": 0xFFFF403A, "gear": 0xFFFF6B66,
            "sw_clutch": 0xFFFF692E, "sw_brake": 0xFFFF6200, "sw_neutral": 0xFFFF690A,
            "sw_defog": 0xFFFF6926, "sw_set": 0xFFFF61FE, "sw_res": 0xFFFF61FF,
            "sw_lights": 0xFFFF6924, "sw_wiper": 0xFFFF6927, "si_drive": 0xFFFF5E61,
            "fuel_cut_flag": 0xFFFF807C,
        },
        "descs": {
            "maf": 0x0E8F28, "timing_pwr": 0x0E7C94, "boost": 0x0E37F0,
            "boost_baro": 0x0E379C, "wg_start": 0x0E37D4, "wg_max": 0x0E37B8,
            "pol1": 0x0E6F84, "crank": 0x0E61E0, "crank_d": 0x0E621C, "tipin_a": 0x0E6B0C, "tipin_comp": 0x0E6B34,
            "dbw_pwr": 0x0E8C28, "avcs_in_pwr": 0x0E949C, "avcs_in_warmup": 0x0E94B8,
            "avcs_ex_pwr": 0x0E9560, "avcs_ex_warmup": 0x0E957C,
            "cyl_a": 0x0E7F34, "cyl_b": 0x0E7F50, "cyl_c": 0x0E7F6C, "cyl_d": 0x0E7F88,
        },
    },
}


def check(cond: bool, msg: str) -> None:
    if not cond:
        raise RuntimeError(f"SAFETY CHECK FAILED: {msg}")


def update_sti_checksums(buf: bytearray) -> int:
    fixed = 0
    for i in range(12):
        ent = CHECKSUM_TABLE_ADDR + i * 12
        start, end, stored = struct.unpack_from(">III", buf, ent)
        if start == 0xFFFFFFFF:
            continue
        check(end > start and end < len(buf) and (start & 3) == 0 and ((end + 1) & 3) == 0,
              f"Malformed checksum block #{i}: {hex(start)}..{hex(end)}")
        s = 0
        for a in range(start, end + 1, 4):
            s = (s + struct.unpack_from(">I", buf, a)[0]) & 0xFFFFFFFF
        comp = (CHECKSUM_TARGET - s) & 0xFFFFFFFF
        if comp != stored:
            struct.pack_into(">I", buf, ent + 8, comp)
            fixed += 1
    return fixed


def verify_sti_checksums(buf: bytes) -> bool:
    verified = 0
    for i in range(12):
        ent = CHECKSUM_TABLE_ADDR + i * 12
        start, end, stored = struct.unpack_from(">III", buf, ent)
        if start == 0xFFFFFFFF:
            continue
        if end <= start or end >= len(buf):
            return False
        s = 0
        for a in range(start, end + 1, 4):
            s = (s + struct.unpack_from(">I", buf, a)[0]) & 0xFFFFFFFF
        if ((s + stored) & 0xFFFFFFFF) != CHECKSUM_TARGET:
            return False
        verified += 1
    return verified >= 10


def parse_export_header(code_bin: bytes) -> dict:
    fields = struct.unpack_from(">44I", code_bin, 0)
    names = [
        "magic", "abi_version", "cfg_addr", "telemetry_addr", "rtt_addr",
        "rev_cut_rpm_addr", "rev_resume_rpm_addr",
        "fn_maf", "fn_ipw_clamp", "fn_timing", "fn_boost", "fn_wgdc",
        "fn_pol_fuel", "fn_crank", "fn_tipin", "fn_dbw", "fn_avcs_in", "fn_avcs_ex",
        "ng_cfg_addr", "can_mailbox_addr", "nextgen_state_addr", "blackbox_addr",
        "fn_cyl_timing", "fn_can_b8", "ram_start", "ram_end",
        "cfg_size", "ng_cfg_size", "rtt_size", "can_mb_size",
        "ng_state_size", "telemetry_size", "blackbox_size",
        "hud_state_addr", "fn_can_tx", "hud_state_size",
        "physics_state_addr", "physics_state_size", "fn_boot_init",
        "fn_fcut_c1", "fn_fcut_c2", "fn_fcut_c3", "fn_fcut_c4",
        "fn_final_ipw_clamp",
    ]
    hdr = dict(zip(names, fields))
    check(hdr["magic"] == 0x414D4F44, f"Bad export header magic: {hex(hdr['magic'])}")
    check(hdr["abi_version"] == 0x00020100, f"Unexpected ABI version: {hex(hdr['abi_version'])}")
    check(hdr["ram_start"] == 0xFFFF1300 and hdr["ram_end"] > hdr["ram_start"] and hdr["ram_end"] <= 0xFFFF1FC0,
          f"RAM bounds {hex(hdr['ram_start'])}..{hex(hdr['ram_end'])} outside verified FREE_RAM 0xFFFF1300..0xFFFF1FC0!")
    # M6 fix: validate ordered non-overlapping RAM object intervals, exact sizes, and rev-limit pointer offsets!
    check(hdr["rtt_addr"] == hdr["ram_start"] and hdr["rtt_size"] == 2084, "Bad RTT header layout")
    check(hdr["can_mailbox_addr"] == hdr["rtt_addr"] + hdr["rtt_size"] and hdr["can_mb_size"] == 80, "Bad CAN mailbox layout")
    check(hdr["nextgen_state_addr"] == hdr["can_mailbox_addr"] + hdr["can_mb_size"] and hdr["ng_state_size"] == 168, "Bad NextGen state layout")
    check(hdr["telemetry_addr"] > hdr["nextgen_state_addr"] and hdr["telemetry_size"] == 132, "Bad Telemetry layout")
    check(hdr["rev_cut_rpm_addr"] == hdr["telemetry_addr"] + 68 and hdr["rev_resume_rpm_addr"] == hdr["telemetry_addr"] + 72,
          "Rev-limit pointers do not point inside AtlasModTelemetry!")
    check(hdr["blackbox_addr"] == hdr["telemetry_addr"] + hdr["telemetry_size"] and hdr["blackbox_size"] == 536, "Bad BlackBox layout")
    check(hdr["hud_state_addr"] == hdr["blackbox_addr"] + hdr["blackbox_size"] and hdr["hud_state_size"] == 32, "Bad Ghost HUD layout")
    check(hdr["physics_state_addr"] == hdr["hud_state_addr"] + hdr["hud_state_size"] and hdr["physics_state_size"] == 120,
          "Bad Physics Suite state layout")
    check(hdr["ram_end"] == hdr["physics_state_addr"] + hdr["physics_state_size"], "ram_end mismatch")
    check(hdr["cfg_size"] == 3916 and hdr["ng_cfg_size"] == 808, f"Unexpected cfg/ng_cfg sizes: {hdr['cfg_size']}, {hdr['ng_cfg_size']}")
    return hdr


def patch_default_tables(cfg_bytes: bytearray) -> None:
    """Populate exact same default tables as am_config_defaults() (M3 host==flash parity!)."""
    # Exact verified offsets in AtlasModConfig:
    # 5*u32 (20) + 6*f32 (24) + 16*f32 rpm (64) + 16*f32 map (64) = 172 -> ve_table_pct (1024 B)
    ve_off = 172
    for r in range(16):
        for c in range(16):
            ve = 58.0 + c * 2.8 + (6.0 if 5 <= r <= 11 else 0.0)
            struct.pack_into(">f", cfg_bytes, ve_off + (r * 16 + c) * 4, ve)

    # ve_table(1024) + hybrid(32+32+256=320) + in_router(8) + flex_scalars(52) = 1576 -> flex_rpm_axis
    flex_spk_off = 1576 + 64 + 64  # = 1704
    for r in range(16):
        for c in range(16):
            spk = 4.5 if (c >= 6 and r >= 4) else 0.0
            struct.pack_into(">f", cfg_bytes, flex_spk_off + (r * 16 + c) * 4, spk)

    # flex_spark(1024) + avcs_axes(32+32=64) = 2792 -> flex_avcs_in_delta_deg (256 B)
    avcs_in_off = 2792
    avcs_ex_off = 3048
    for r in range(8):
        for c in range(8):
            d_in = 3.0 if (2 <= r <= 5 and c >= 3) else 0.0
            d_ex = 1.5 if (3 <= r <= 5 and c >= 4) else 0.0
            struct.pack_into(">f", cfg_bytes, avcs_in_off + (r * 8 + c) * 4, d_in)
            struct.pack_into(">f", cfg_bytes, avcs_ex_off + (r * 8 + c) * 4, d_ex)


def build_rom_in_memory(profile_name: str) -> tuple[bytearray, dict]:
    prof = PROFILES[profile_name]
    low = profile_name.lower()
    stock = prof["rom_file"].read_bytes()
    check(len(stock) == 1048576, f"{profile_name} ROM must be 1 MiB")
    got_sha = hashlib.sha256(stock).hexdigest()
    check(got_sha == prof["stock_sha256"], f"{profile_name} stock SHA-256 mismatch: {got_sha}")

    code_bin = (BUILD_DIR / f"atlasmod_{low}_code.bin").read_bytes()
    cfg_bin = bytearray((BUILD_DIR / f"atlasmod_{low}_config.bin").read_bytes())
    patch_default_tables(cfg_bin)
    hdr = parse_export_header(code_bin)

    check(len(code_bin) <= prof["code_max"], f"Code {len(code_bin)} exceeds cave {prof['code_max']}")
    check(len(cfg_bin) <= prof["cfg_max"], f"Cfg {len(cfg_bin)} exceeds cave {prof['cfg_max']}")
    check(hdr["cfg_addr"] == prof["cfg_base"], f"cfg_addr {hex(hdr['cfg_addr'])} != {hex(prof['cfg_base'])}")

    rom = bytearray(stock)
    check(all(b == 0xFF for b in rom[prof["code_base"]:prof["code_base"] + len(code_bin)]),
          f"{profile_name} CODE_CAVE not contiguous 0xFF")
    check(all(b == 0xFF for b in rom[prof["cfg_base"]:prof["cfg_base"] + len(cfg_bin)]),
          f"{profile_name} CAL_CAVE not contiguous 0xFF")

    rom[prof["code_base"]:prof["code_base"] + len(code_bin)] = code_bin
    rom[prof["cfg_base"]:prof["cfg_base"] + len(cfg_bin)] = cfg_bin

    # Raise stock MAF Limit Max 300 -> 650 g/s and widen MAP voltage faults on BOTH 100V & 200V
    old_maf_max = struct.unpack_from(">f", rom, prof["maf_limit_max_addr"])[0]
    check(abs(old_maf_max - 300.0) < 0.1, f"{profile_name} unexpected MAF max: {old_maf_max}")
    struct.pack_into(">f", rom, prof["maf_limit_max_addr"], 650.0)
    struct.pack_into(">HH", rom, prof["map_fault_hi_addr"], 64800, 1200)

    hook_targets = {
        "boot_init": hdr["fn_boot_init"],
        "maf": hdr["fn_maf"], "ipw_clamp": hdr["fn_ipw_clamp"],
        "final_ipw_clamp": hdr["fn_final_ipw_clamp"],
        "timing": hdr["fn_timing"], "boost": hdr["fn_boost"],
        "wgdc": hdr["fn_wgdc"], "rev_cut": hdr["rev_cut_rpm_addr"],
        "rev_resume": hdr["rev_resume_rpm_addr"], "pol_fuel": hdr["fn_pol_fuel"],
        "crank": hdr["fn_crank"], "tipin": hdr["fn_tipin"],
        "dbw": hdr["fn_dbw"], "avcs_in": hdr["fn_avcs_in"],
        "avcs_ex": hdr["fn_avcs_ex"], "cyl_timing": hdr["fn_cyl_timing"],
        "can_b8_a": hdr["fn_can_b8"], "can_b8_b": hdr["fn_can_b8"],
        "can_tx_140": hdr["fn_can_tx"], "can_tx_144": hdr["fn_can_tx"],
        "can_tx_360": hdr["fn_can_tx"], "can_tx_361": hdr["fn_can_tx"],
        "fcut_c1": hdr["fn_fcut_c1"], "fcut_c2": hdr["fn_fcut_c2"],
        "fcut_c3": hdr["fn_fcut_c3"], "fcut_c4": hdr["fn_fcut_c4"],
    }
    for name, (lit_addr, orig_val) in prof["hooks"].items():
        cur = struct.unpack_from(">I", rom, lit_addr)[0]
        check(cur == orig_val, f"{profile_name} hook '{name}' @{hex(lit_addr)}: expected {hex(orig_val)}, got {hex(cur)}")
        struct.pack_into(">I", rom, lit_addr, hook_targets[name])

    update_sti_checksums(rom)
    check(verify_sti_checksums(rom), f"{profile_name} checksum verification failed!")
    return rom, hdr


def run_adversarial_emulation(profile_name: str, rom: bytearray, hdr: dict) -> dict:
    """Execute full-OEM-path adversarial tests in SH-2E emulator on BOTH 100V and 200V."""
    prof = PROFILES[profile_name]
    ram = prof["ram"]
    d = prof["descs"]
    emu = Sh2eEmulator(bytes(rom))
    emu.r[15] = 0xFFFF1180  # Realistic OEM RTOS stack pointer (< 0xFFFF11C8)

    def wr_f32(a, v): emu.write_f32(a, v)
    def rd_f32(a): return emu.read_f32(a)
    def wr_u32(a, v): emu.write_u32(a, v)
    def rd_u32(a): return emu.read_u32(a)
    def wr_u16(a, v): emu.write_u16(a, v)
    def wr_u8(a, v): emu.write_u8(a, v)
    def rd_u8(a): return emu.read_u8(a)

    def set_scene(rpm=3500.0, map_kpa=100.0, baro_kpa=101.325, iat=25.0, ect=85.0,
                  vss=60.0, tps_deg=25.2, pedal=30.0, load=1.5, fbkc=0.0, flkc=0.0, iam=1.0,
                  v_eth=0.90, v_fp=2.813, gear=3, si_drive=2, vbatt=14.0):
        wr_f32(ram["rpm"], rpm)
        wr_f32(ram["map_mmhg"], map_kpa * 7.50061683)
        wr_f32(ram["baro"], baro_kpa * 7.50061683)
        wr_f32(ram["iat"], iat)
        wr_f32(ram["vbatt"], vbatt)
        wr_f32(ram["ect"], ect)
        wr_f32(ram["vss"], vss)
        wr_f32(ram["tps_deg"], tps_deg)
        wr_f32(ram["pedal"], pedal)
        wr_f32(ram["load"], load)
        wr_f32(ram["fbkc"], fbkc)
        wr_f32(ram["flkc"], flkc)
        wr_f32(ram["iam"], iam)
        wr_u16(ram["tgv_l"], int(v_eth / 5.0 * 65535))
        wr_u16(ram["tgv_r"], int(v_fp / 5.0 * 65535))
        wr_u8(ram["gear"], gear)
        wr_u8(ram["si_drive"], si_drive)
        for sw in ("sw_clutch", "sw_brake", "sw_neutral", "sw_defog", "sw_set", "sw_res", "sw_lights", "sw_wiper"):
            wr_u8(ram[sw], 0)
        wr_u16(prof["fcut_mask_ram"], 0)
        for ci in range(4):
            wr_u8(prof["fcut_post_cyl1_ram"] + ci, 0)

    def call_2d(fn, desc, x):
        rep = emu.call(fn, r_args={4: desc}, fr_args={4: x})
        check(not rep.clobbered_regs, f"{profile_name} ABI clobber in {hex(fn)}: {rep.clobbered_regs}")
        return rep.fr0

    def call_3d(fn, desc, x, y):
        rep = emu.call(fn, r_args={4: desc}, fr_args={4: x, 5: y})
        check(not rep.clobbered_regs, f"{profile_name} ABI clobber in {hex(fn)}: {rep.clobbered_regs}")
        return rep.fr0

    # --- TEST C1: Seed OEM callback queue (0xFFFF4968..0xFFFF5B60) & ring buffer (0xFFFFAE90..0xFFFFB124) ---
    sentinel = 0xDEADBEEF
    for a in range(0xFFFF4968, 0xFFFF5B60, 4):
        wr_u32(a, sentinel)
    for a in range(prof["ring_buf_start"], prof["ring_buf_start"] + 640, 4):
        wr_u32(a, sentinel)

    set_scene(rpm=0.0, map_kpa=101.325)
    maf_koeo = call_2d(hdr["fn_maf"], d["maf"], 0.8)
    check(abs(maf_koeo - 0.50) < 0.02, f"{profile_name} KOEO SD floor failed: {maf_koeo}")

    for a in range(0xFFFF4968, 0xFFFF5B60, 4):
        check(rd_u32(a) == sentinel, f"{profile_name} C1 FAIL: callback queue corrupted at {hex(a)}")
    for a in range(prof["ring_buf_start"], prof["ring_buf_start"] + 640, 4):
        check(rd_u32(a) == sentinel, f"{profile_name} C1 FAIL: OEM ring buffer corrupted at {hex(a)}")

    # --- TEST C2: Lights + Wipers at 60 km/h, 3500 RPM, pedal=0 -> DBW MUST stay 0.0! ---
    set_scene(rpm=3500.0, vss=60.0, tps_deg=0.0, pedal=0.0)
    wr_u8(ram["sw_lights"], 1)
    wr_u8(ram["sw_wiper"], 1)
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    dbw_out = call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 3500.0)
    check(dbw_out < 1.0, f"{profile_name} C2 FAIL: lights+wipers commanded DBW={dbw_out}!")

    # --- TEST C3: Shared-literal Boost Baro Comp (0xE3600 / 0xE379C) MUST return 1.000, NOT 750.062! ---
    baro_mult = call_3d(hdr["fn_boost"], d["boost_baro"], 760.0, 4000.0)
    check(0.8 <= baro_mult <= 1.2, f"{profile_name} C3 FAIL: baro comp corrupted to {baro_mult}!")
    sub_baro = call_3d(hdr["fn_boost"], d["boost"], 0.0, 1200.0)
    check(sub_baro < 700.0, f"{profile_name} C3 FAIL: sub-baro boost target floored to {sub_baro}!")

    # --- TEST C-01 & ASTRA H1: Non-Colliding OEM Fuel-Cut Arbitrator (0x044E44 / 0x045000 -> 0xFFFF8100 / 0xFFFF8114)! ---
    # AtlasMod NEVER writes OEM_RAM_FUEL_CUT_FLAG (0xFFFF8068/0xFFFF807C) at all!
    def run_oem_fcut_arb() -> int:
        rep = emu.call(prof["fcut_arb_pc"])
        check(not rep.clobbered_regs, f"{profile_name} ABI clobber in fcut_arb: {rep.clobbered_regs}")
        return emu.read_u16(prof["fcut_mask_ram"])

    set_scene(rpm=4500.0, map_kpa=150.0)
    wr_u8(ram["fuel_cut_flag"], 0)
    call_2d(hdr["fn_maf"], d["maf"], 2.0)
    check(run_oem_fcut_arb() == 0x0000, f"{profile_name} H1 FAIL: unexpected normal fuel-cut mask")

    # AtlasMod Overboost (>280 kPa) -> 4-cylinder cut mask 0x000F in 0xFFFF8100/8114 while 0xFFFF8068/807C stays 0!
    set_scene(rpm=5000.0, map_kpa=295.0)
    call_2d(hdr["fn_maf"], d["maf"], 3.5)
    ipw_cut = emu.call(hdr["fn_ipw_clamp"], fr_args={4: 8000.0, 5: 0.0, 6: 131072.0}).fr0
    mask_cut = run_oem_fcut_arb()
    check(ipw_cut == 0.0 and mask_cut == 0x000F and rd_u8(ram["fuel_cut_flag"]) == 0,
          f"{profile_name} H1 FAIL: AtlasMod cut ipw={ipw_cut} mask={hex(mask_cut)} oem_flag={rd_u8(ram['fuel_cut_flag'])}")

    # Mid-cut OEM boost cut asserts 0xFFFF8068/807C = 1 -> clearing AtlasMod overboost MUST leave OEM cut 0xFFFF intact!
    wr_u8(ram["fuel_cut_flag"], 1)
    check(run_oem_fcut_arb() == 0xFFFF, f"{profile_name} H1 FAIL: OEM global cut did not produce 0xFFFF")
    set_scene(rpm=3500.0, map_kpa=100.0)
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    emu.call(hdr["fn_ipw_clamp"], fr_args={4: 3000.0, 5: 0.0, 6: 131072.0})
    check(rd_u8(ram["fuel_cut_flag"]) == 1 and run_oem_fcut_arb() == 0xFFFF,
          f"{profile_name} H1 FAIL: local cut recovery disturbed OEM fuel cut!")
    wr_u8(ram["fuel_cut_flag"], 0)
    check(run_oem_fcut_arb() == 0x0000, f"{profile_name} H1 FAIL: fuel-cut mask did not clear after OEM release")

    # --- TEST C-02: Disconnected MAF (0.0V -> 0.925 g/s stock) + invalid MAP -> baro limp SD (>50 g/s)! ---
    set_scene(rpm=4000.0, map_kpa=0.0)
    maf_limp = call_2d(hdr["fn_maf"], d["maf"], 0.0)
    check(maf_limp > 50.0, f"{profile_name} C-02 FAIL: Disconnected MAF + MAP dropout collapsed to {maf_limp} g/s!")

    # --- TEST M-Crank: 6th OEM cranking descriptor (0xE6080 / 0xE621C) gets E85 crank enrichment ---
    set_scene(rpm=250.0, map_kpa=100.0, ect=10.0, v_eth=3.90, v_fp=3.20)
    call_2d(hdr["fn_maf"], d["maf"], 0.8)
    crk_stk = call_2d(0x000BE964, d["crank_d"], 10.0)
    crk_pat = call_2d(hdr["fn_crank"], d["crank_d"], 10.0)
    check(abs(crk_pat / crk_stk - 1.50) < 0.02, f"{profile_name} M-Crank FAIL: 6th crank desc ratio={crk_pat/crk_stk}")

    # --- TEST C4 & C5: FBKC = -5.0 deg at verified address triggers WGDC cap = 0% on BOTH 100V and 200V! ---
    set_scene(rpm=5000.0, map_kpa=220.0, fbkc=-5.0, iam=1.0)
    call_2d(hdr["fn_maf"], d["maf"], 3.5)
    faults = rd_u32(hdr["telemetry_addr"] + 16)
    check((faults & (1 << 6)) != 0, f"{profile_name} C5 FAIL: FBKC -5.0 did not set AM_FAULT_KNOCK_SEVERE (faults={hex(faults)})")
    wg_init = call_3d(hdr["fn_wgdc"], d["wg_start"], 100.0, 4500.0)
    wg_max = call_3d(hdr["fn_wgdc"], d["wg_max"], 100.0, 4500.0)
    check(wg_init == 0.0 and wg_max == 0.0, f"{profile_name} C4 FAIL: WGDC cap bypassed! init={wg_init}, max={wg_max}")

    # --- TEST H3: Tip-In on E85 -> base gets 1.20x, comp stays 1.000x (ZERO double-application!) ---
    set_scene(rpm=3500.0, map_kpa=120.0, v_eth=3.90, v_fp=3.20)
    call_2d(hdr["fn_maf"], d["maf"], 2.0)
    base_stock = call_2d(0x000BE964, d["tipin_a"], 20.0)
    base_patched = call_2d(hdr["fn_tipin"], d["tipin_a"], 20.0)
    comp_stock = call_2d(0x000BE964, d["tipin_comp"], 85.0)
    comp_patched = call_2d(hdr["fn_tipin"], d["tipin_comp"], 85.0)
    check(abs(base_patched / base_stock - 1.20) < 0.02, f"{profile_name} H3 FAIL: tip-in base ratio={base_patched/base_stock}")
    check(abs(comp_patched - comp_stock) < 1e-5, f"{profile_name} H3 FAIL: tip-in comp modified! {comp_stock} -> {comp_patched}")

    # --- TEST H6: Genuine OEM Knock Sum Cylinder 4 (E168) retards ONLY timingCylD! ---
    # Temporarily enable AM_NG_PER_CYL_KNOCK in ROM copy inside emulator to verify the compiled SH-2E path
    ng_mask_addr = hdr["ng_cfg_addr"] + 8
    old_ng_mask = struct.unpack_from(">I", emu.rom, ng_mask_addr)[0]
    emu.rom = bytearray(emu.rom)
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 4))
    set_scene(rpm=4500.0, map_kpa=200.0)
    wr_u8(ram["knock_c4"], 0)
    call_2d(hdr["fn_maf"], d["maf"], 2.5)  # init baseline
    wr_u8(ram["knock_c4"], 1)              # genuine OEM Cyl #4 knock counter increment!
    call_2d(hdr["fn_maf"], d["maf"], 2.5)
    cyl_a = call_3d(hdr["fn_cyl_timing"], d["cyl_a"], 2.0, 4500.0)
    cyl_d = call_3d(hdr["fn_cyl_timing"], d["cyl_d"], 2.0, 4500.0)
    cyl_d_stock = call_3d(0x000BEA18, d["cyl_d"], 2.0, 4500.0)
    cyl_a_stock = call_3d(0x000BEA18, d["cyl_a"], 2.0, 4500.0)
    check(abs((cyl_d - cyl_d_stock) - (-1.4)) < 0.05 and abs(cyl_a - cyl_a_stock) < 0.01,
          f"{profile_name} H6 FAIL: cyl_d delta={cyl_d-cyl_d_stock}, cyl_a delta={cyl_a-cyl_a_stock}")
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask)

    # --- TEST H1 & H9: Live SH-2E execution of am_hook_can_b8 (bounds, NaN, CRC32 commit, disarm)! ---
    def run_can_b8(payload: bytes):
        rx_base = prof["can_b8_rx_buf"]
        wr_u8(prof["can_b8_sid_slot"], 0xB8)
        wr_u16(rx_base + 2, 0)              # read_idx = 0
        wr_u16(rx_base + 4, len(payload))   # write_idx = len
        for idx, b in enumerate(payload):
            wr_u8(rx_base + 6 + idx, b)
        captured = {"nrc": None, "tx_pos": False, "tx_bytes": bytearray()}
        emu.r[15] = 0xFFFF1180
        emu.r[4] = len(payload)
        emu.pr = 0xFFFFFFFC
        emu.pc = hdr["fn_can_b8"]
        for _ in range(120000):
            if emu.pc == 0xFFFFFFFC:
                break
            if emu.pc == prof["can_b8_nrc_fn"]:
                captured["nrc"] = emu.r[5] & 0xFF
                emu.pc = emu.pr
                continue
            if emu.pc == prof["can_b8_tx_send_fn"]:
                captured["tx_pos"] = True
                emu.pc = emu.pr
                continue
            if emu.pc == prof["can_b8_tx_copy_fn"]:
                src, ln = emu.r[5], emu.r[6] & 0xFFFF
                if not captured["tx_bytes"] and ln <= 72:
                    for bi in range(ln):
                        captured["tx_bytes"].append(rd_u8(src + bi))
                emu.pc = emu.pr
                continue
            pc = emu.pc
            op = emu.read_u16(pc)
            res = emu._exec_insn(op, pc, in_delay_slot=False)
            if res is None:
                emu.pc = (pc + 2) & 0xFFFFFFFF
            else:
                target, delayed = res
                if delayed:
                    ds_pc = (pc + 2) & 0xFFFFFFFF
                    emu._exec_insn(emu.read_u16(ds_pc), ds_pc, in_delay_slot=True)
                emu.pc = target & 0xFFFFFFFF
        return captured

    # 1. Out-of-range write into OEM callback queue 0xFFFF4968 -> MUST reject NRC 0x31 & leave untouched!
    res_oob = run_can_b8(bytes([0xFF, 0x49, 0x68]) + struct.pack(">I", 0x12345678))
    check(res_oob["nrc"] == 0x31 and rd_u32(0xFFFF4968) == sentinel,
          f"{profile_name} H1 FAIL: OOB CAN 0xB8 write not rejected: {res_oob}")

    # 2. NaN float write into RTT live_boost_trim_kpa (offset 20) -> MUST reject NRC 0x31!
    boost_trim_addr = hdr["rtt_addr"] + 20
    res_nan = run_can_b8(struct.pack(">I", boost_trim_addr)[1:] + struct.pack(">I", 0x7FC00000))
    check(res_nan["nrc"] == 0x31 and rd_f32(boost_trim_addr) == 0.0,
          f"{profile_name} H9 FAIL: NaN CAN 0xB8 write not rejected: {res_nan}")

    # 3. Valid float write +15.0 kPa into live_boost_trim_kpa -> positive response!
    res_wr = run_can_b8(struct.pack(">I", boost_trim_addr)[1:] + struct.pack(">f", 15.0))
    check(res_wr["tx_pos"] and abs(rd_f32(boost_trim_addr) - 15.0) < 1e-4,
          f"{profile_name} H1 FAIL: valid RTT float write failed: {res_wr}")

    # 4. COMMIT with bad CRC32 -> NRC 0x72 & active_mask stays 0!
    cmd_addr = hdr["rtt_addr"] + 16
    res_badcrc = run_can_b8(struct.pack(">I", cmd_addr)[1:] + struct.pack(">IIII", AM_RTT_CMD_COMMIT, 0, AM_RTT_TRIMS_ENABLE, 0xBAD00BAD))
    check(res_badcrc["nrc"] == 0x72 and rd_u32(hdr["rtt_addr"] + 4) == 0,
          f"{profile_name} H9 FAIL: bad CRC commit was not rejected: {res_badcrc}")

    # 5. COMMIT with exact IEEE CRC32 -> positive response, active_mask == TRIMS_ENABLE, rev == 1!
    payload_bytes = bytes(rd_u8(a) for a in range(hdr["rtt_addr"] + 20, hdr["rtt_addr"] + hdr["rtt_size"]))
    good_crc = zlib.crc32(payload_bytes) & 0xFFFFFFFF
    res_commit = run_can_b8(struct.pack(">I", cmd_addr)[1:] + struct.pack(">IIII", AM_RTT_CMD_COMMIT, 0, AM_RTT_TRIMS_ENABLE, good_crc))
    check(res_commit["tx_pos"] and rd_u32(hdr["rtt_addr"] + 4) == AM_RTT_TRIMS_ENABLE and rd_u32(hdr["rtt_addr"] + 8) == 1,
          f"{profile_name} H9 FAIL: valid CRC32 commit failed: {res_commit}, mask={rd_u32(hdr['rtt_addr']+4)}")

    # 5b. C-04: Single-cell 4-byte write into ACTIVE trims MUST be rejected with NRC 0x22!
    res_active_wr = run_can_b8(struct.pack(">I", boost_trim_addr)[1:] + struct.pack(">f", 999.0))
    check(res_active_wr["nrc"] == 0x22 and abs(rd_f32(boost_trim_addr) - 15.0) < 1e-4,
          f"{profile_name} C-04 FAIL: active trim write was not rejected! {res_active_wr}")

    # 5c. H-01: Bounded AM_RTT_CMD_READ over 0xB8 returns exact RTT header bytes!
    res_read = run_can_b8(struct.pack(">I", cmd_addr)[1:] + struct.pack(">IHH", AM_RTT_CMD_READ, 0, 24))
    check(res_read["tx_pos"] and len(res_read["tx_bytes"]) == 26 and res_read["tx_bytes"][:2] == b"\xF8\x00"
          and struct.unpack_from(">I", res_read["tx_bytes"], 2)[0] == 0x52545432,
          f"{profile_name} H-01 FAIL: AM_RTT_CMD_READ failed: {res_read}")

    # 5d. H-05: Unaligned partial write into CAN mailbox float region MUST be rejected with NRC 0x31!
    res_mb_unaligned = run_can_b8(struct.pack(">I", hdr["can_mailbox_addr"] + 13)[1:] + b"\x7F\xC0")
    check(res_mb_unaligned["nrc"] == 0x31, f"{profile_name} H-05 FAIL: unaligned mailbox float write not rejected: {res_mb_unaligned}")

    # 6. DISARM -> positive response, active_mask == 0, rev == 2!
    res_disarm = run_can_b8(struct.pack(">I", cmd_addr)[1:] + struct.pack(">I", AM_RTT_CMD_DISARM))
    check(res_disarm["tx_pos"] and rd_u32(hdr["rtt_addr"] + 4) == 0 and rd_u32(hdr["rtt_addr"] + 8) == 2,
          f"{profile_name} H9 FAIL: disarm failed: {res_disarm}")

    # --- TEST GHOST HUD: Full-OEM-path SH-2E execution of 0x014246 (0x140), 0x01475C (0x144),
    #     0x014B5C (0x360), 0x014D18 (0x361) -> am_hook_can_tx -> 0x0001911E -> 0x00005EE4! ---
    def run_oem_can_packer(entry_pc: int, buf_addr: int, exp_can_id: int) -> bytes:
        tx_sent = {}
        emu.r[15] = 0xFFFF1180
        emu.pr = 0xFFFFFFFC
        emu.pc = entry_pc
        for _ in range(80000):
            if emu.pc == 0xFFFFFFFC:
                break
            # Intercept low-level HCAN-II hardware mailbox writer 0x00005EE4 (hcan_tx_frame)
            if emu.pc == 0x00005EE4:
                desc_addr = emu.r[4]
                tx_sent["desc"] = desc_addr
                tx_sent["can_id"] = emu.read_u16(desc_addr + 2) & 0x7FF
                tx_sent["dlc"] = rd_u8(desc_addr + 6)
                tx_sent["buf_ptr"] = rd_u32(desc_addr + 8)
                emu.r[0] = 0
                emu.pc = emu.pr
                continue
            pc = emu.pc
            op = emu.read_u16(pc)
            res = emu._exec_insn(op, pc, in_delay_slot=False)
            if res is None:
                emu.pc = (pc + 2) & 0xFFFFFFFF
            else:
                target, delayed = res
                if delayed:
                    ds_pc = (pc + 2) & 0xFFFFFFFF
                    emu._exec_insn(emu.read_u16(ds_pc), ds_pc, in_delay_slot=True)
                emu.pc = target & 0xFFFFFFFF
        # L1 fix: verify actual descriptor CAN ID, DLC=8, and buffer pointer!
        check(tx_sent.get("can_id") == exp_can_id and tx_sent.get("dlc") == 8 and tx_sent.get("buf_ptr") == buf_addr,
              f"{profile_name} Ghost HUD L1 FAIL: bad descriptor at 0x5EE4: {tx_sent}")
        return bytes(rd_u8(buf_addr + bi) for bi in range(8))

    def has_odd_parity_64(frame: bytes) -> bool:
        return (sum(bin(b).count("1") for b in frame) & 1) == 1

    set_scene(rpm=2450.0, map_kpa=180.0, baro_kpa=101.325, vss=0.0, pedal=0.0, v_eth=3.90, v_fp=3.20, gear=3)
    wr_u8(ram["sw_clutch"], 1)
    for _ in range(21):  # Settle 20 ms switch debounce at verified 1.000 kHz Task #7 rate!
        call_2d(hdr["fn_maf"], d["maf"], 2.0)

    # 7a. Default AM_NG_GHOST_HUD OFF -> 0x360[4] MUST emit 100% unmodified stock boost byte!
    f360_stock = run_oem_can_packer(0x014B5C, 0xFFFF5D52, 0x360)
    f140_stock = run_oem_can_packer(0x014246, 0xFFFF5D32, 0x140)
    f144_stock = run_oem_can_packer(0x01475C, 0xFFFF5D4A, 0x144)
    f361_stock = run_oem_can_packer(0x014D18, 0xFFFF5D5A, 0x361)
    exp_stock_360_b4 = int(round((180.0 * 7.50061683) / 15.0))
    check(abs(f360_stock[4] - exp_stock_360_b4) <= 1,
          f"{profile_name} Ghost HUD FAIL: default OFF altered 0x360[4]={f360_stock[4]} vs {exp_stock_360_b4}")
    check(has_odd_parity_64(f140_stock) and has_odd_parity_64(f144_stock) and has_odd_parity_64(f361_stock),
          f"{profile_name} OEM parity check sanity failed")

    # 7b. M3 test: Clean zero-magic CAN mailbox -> FIRST CAN 0xB8 hud_cmd write MUST select Page 1 immediately!
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 6))
    wr_u32(hdr["can_mailbox_addr"], 0)  # Zero SRAM magic (no external CAN sensor bridge!)
    wr_u8(hdr["can_mailbox_addr"] + 76, 1)  # bb_clear_cmd at offset 76 MUST stay untouched by HUD writes at 78..79!
    res_hud_p1 = run_can_b8(struct.pack(">I", hdr["can_mailbox_addr"] + 78)[1:] + bytes([0x00, 0x81]))
    check(res_hud_p1["tx_pos"] and rd_u8(hdr["can_mailbox_addr"] + 76) == 1,
          f"{profile_name} Ghost HUD M3 FAIL: CAN 0xB8 hud_cmd write failed or touched bb_clear_cmd: {res_hud_p1}")
    call_2d(hdr["fn_maf"], d["maf"], 2.0)

    f361_p1 = run_oem_can_packer(0x014D18, 0xFFFF5D5A, 0x361)
    f360_p1 = run_oem_can_packer(0x014B5C, 0xFFFF5D52, 0x360)
    f140_p1 = run_oem_can_packer(0x014246, 0xFFFF5D32, 0x140)
    baro_mfd_mmhg = 100.0 + 3.0 * f361_p1[3]
    mfd_psi_p1 = (15.0 * f360_p1[4] - baro_mfd_mmhg) / 51.71493
    tach_rpm_p1 = f140_p1[2] | ((f140_p1[3] & 0x3F) << 8)
    check(abs(mfd_psi_p1 - 8.5) <= 0.30,
          f"{profile_name} Ghost HUD FAIL: E85 MFD readout={mfd_psi_p1:.2f} psi (expected +8.5)")
    check(tach_rpm_p1 == 8000 and has_odd_parity_64(f140_p1),
          f"{profile_name} Ghost HUD FAIL: stationary E85 tach sweep={tach_rpm_p1} (clamped 8000) or bad parity!")
    check((f361_p1[0] & 0x07) == 1 and has_odd_parity_64(f361_p1),
          f"{profile_name} Ghost HUD FAIL: Page 1 gear flash={(f361_p1[0] & 0x07)} or bad parity!")

    # 7c. CRITICAL VDC/DCCD SAFETY GATES (Moving, NaN VSS, AND M1 NaN RPM with Neutral=1!)
    wr_f32(ram["vss"], 20.0)
    f140_moving = run_oem_can_packer(0x014246, 0xFFFF5D32, 0x140)
    check((f140_moving[2] | ((f140_moving[3] & 0x3F) << 8)) != 8000 and has_odd_parity_64(f140_moving),
          f"{profile_name} Ghost HUD CRITICAL FAIL: 0x140 overrode RPM while moving!")

    wr_u32(ram["vss"], 0x7FC00000)
    f140_nan = run_oem_can_packer(0x014246, 0xFFFF5D32, 0x140)
    check((f140_nan[2] | ((f140_nan[3] & 0x3F) << 8)) != 8000 and has_odd_parity_64(f140_nan),
          f"{profile_name} Ghost HUD CRITICAL FAIL: NaN VSS did not fail-closed on 0x140!")

    # M1 test: VSS=0, Pedal=0, Neutral=1, but RPM = NaN -> MUST fail-closed (no 8000 RPM override!)
    wr_f32(ram["vss"], 0.0)
    wr_u8(ram["sw_neutral"], 1)
    wr_u32(ram["rpm"], 0x7FC00000)
    f140_rpm_nan = run_oem_can_packer(0x014246, 0xFFFF5D32, 0x140)
    check((f140_rpm_nan[2] | ((f140_rpm_nan[3] & 0x3F) << 8)) != 8000 and has_odd_parity_64(f140_rpm_nan),
          f"{profile_name} Ghost HUD M1 FAIL: NaN RPM with Neutral=1 allowed 0x140 override!")

    # M2 test: 70 consecutive 0x140 TX calls without any MAF tick -> freshness budget expires to stock RPM!
    wr_f32(ram["rpm"], 2450.0)
    for _ in range(65):
        run_oem_can_packer(0x014246, 0xFFFF5D32, 0x140)
    f140_expired = run_oem_can_packer(0x014246, 0xFFFF5D32, 0x140)
    check((f140_expired[2] | ((f140_expired[3] & 0x3F) << 8)) != 8000,
          f"{profile_name} Ghost HUD M2 FAIL: stalled MAF producer did not expire HUD tach override!")

    # 7d. H3 & H2 Full 1 kHz Scheduler Replay (250 ticks of MAF + real OEM 0x0141B8 CAN scheduler!):
    #     Verifies zero blink aliasing on 50 Hz 0x144 (both ON & OFF transmitted) AND OEM warning dominance!
    set_scene(rpm=4500.0, map_kpa=200.0, baro_kpa=101.325, vss=80.0, pedal=80.0, fbkc=-2.8, flkc=0.0, v_eth=3.90, v_fp=3.20)
    wr_u8(0xFFFF5FD0, 0)  # OEM CAN scheduler enable (0 = enabled at 0x0141D4)
    wr_u16(0xFFFF5D86, 0)
    wr_u32(0xFFFF5D88, 0)
    sched_144_bits = []

    def step_1khz_maf_and_can_sched():
        call_2d(hdr["fn_maf"], d["maf"], 3.0)
        emu.r[15] = 0xFFFF1180
        emu.pr = 0xFFFFFFFC
        emu.pc = 0x0141B8
        for _ in range(120000):
            if emu.pc == 0xFFFFFFFC:
                break
            if emu.pc == 0x00005EE4:
                desc_addr = emu.r[4]
                cid = emu.read_u16(desc_addr + 2) & 0x7FF
                bptr = rd_u32(desc_addr + 8)
                frame = bytes(rd_u8(bptr + bi) for bi in range(8))
                if cid in (0x140, 0x141, 0x144, 0x361):
                    check(has_odd_parity_64(frame), f"{profile_name} parity broken on scheduled {hex(cid)}")
                if cid == 0x144:
                    sched_144_bits.append(1 if (frame[6] & 0x10) != 0 else 0)
                emu.r[0] = 0
                emu.pc = emu.pr
                continue
            pc = emu.pc
            op = emu.read_u16(pc)
            res = emu._exec_insn(op, pc, in_delay_slot=False)
            if res is None:
                emu.pc = (pc + 2) & 0xFFFFFFFF
            else:
                target, delayed = res
                if delayed:
                    ds_pc = (pc + 2) & 0xFFFFFFFF
                    emu._exec_insn(emu.read_u16(ds_pc), ds_pc, in_delay_slot=True)
                emu.pc = target & 0xFFFFFFFF

    for _ in range(240):
        step_1khz_maf_and_can_sched()
    check(1 in sched_144_bits and 0 in sched_144_bits,
          f"{profile_name} Ghost HUD H3 FAIL: 1 kHz scheduler aliased 0x144 blink: {sched_144_bits}")

    f361_knk = run_oem_can_packer(0x014D18, 0xFFFF5D5A, 0x361)
    f360_knk = run_oem_can_packer(0x014B5C, 0xFFFF5D52, 0x360)
    mfd_psi_knk = (15.0 * f360_knk[4] - (100.0 + 3.0 * f361_knk[3])) / 51.71493
    check(abs(mfd_psi_knk - (-2.8)) <= 0.30,
          f"{profile_name} Ghost HUD FAIL: knock MFD={mfd_psi_knk:.2f} psi")

    # --- TEST ASTRA C1, H1..H7, M1..M3 & ALL 4 TIER-1 PHYSICS UPGRADES ON COMPILED SH-2E BINARY! ---
    # 8a. Astra C1 + M1 Once-Per-Reset Pre-RTOS Startup Hook ([0x00DFA0] -> fn_boot_init, NOT repeating [0x00E25C]!):
    check(struct.unpack_from(">I", emu.rom, 0x00E25C)[0] == 0x00004BD6,
          f"{profile_name} C1 FAIL: repeating cyclic task literal [0x00E25C] was patched!")
    check(struct.unpack_from(">I", emu.rom, 0x00DFA0)[0] == hdr["fn_boot_init"],
          f"{profile_name} C1 FAIL: once-per-reset startup literal [0x00DFA0] not bound to fn_boot_init!")
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask)
    wr_u32(hdr["rtt_addr"] + 4, AM_RTT_TRIMS_ENABLE)
    wr_u32(hdr["can_mailbox_addr"], 0x43414E4D)
    wr_u8(hdr["can_mailbox_addr"] + 76, 1)       # Stale pre-reset bb_clear_cmd = 1!
    wr_u32(hdr["blackbox_addr"], 0x42424F58)     # AM_BLACKBOX_MAGIC
    wr_u32(hdr["blackbox_addr"] + 4, 1)          # frozen = 1
    wr_u32(hdr["blackbox_addr"] + 8, 4)          # trigger_reason = OVERBOOST
    # Seed stale open DBW in g_am_tel and verify fn_boot_init invalidates magic/dbw BEFORE clearing status_flags!
    wr_u32(hdr["telemetry_addr"], 0x414D4F44)
    wr_u32(hdr["telemetry_addr"] + 12, 1 << 14)  # AM_STAT_FUEL_CUT_REQ
    wr_f32(hdr["telemetry_addr"] + 104, 28.0)    # stale dbw_override_pct
    orig_wr32_boot = emu.write_u32
    boot_torn = [False]
    def watch_boot_order(a, val):
        orig_wr32_boot(a, val)
        if hdr["telemetry_addr"] <= a < hdr["telemetry_addr"] + hdr["telemetry_size"]:
            mg = emu.read_u32(hdr["telemetry_addr"])
            st = emu.read_u32(hdr["telemetry_addr"] + 12)
            dbw_ov = emu.read_f32(hdr["telemetry_addr"] + 104)
            if mg == 0x414D4F44 and dbw_ov > 0.5 and (st & (1 << 14)) == 0:
                boot_torn[0] = True
    emu.write_u32 = watch_boot_order
    rep_boot = emu.call(hdr["fn_boot_init"])
    emu.write_u32 = orig_wr32_boot
    check(not rep_boot.clobbered_regs and not boot_torn[0],
          f"{profile_name} C1/M1 FAIL: boot_init clobber={rep_boot.clobbered_regs} torn={boot_torn[0]}")
    check(abs(rd_f32(hdr["rev_cut_rpm_addr"]) - 6700.0) < 0.1,
          f"{profile_name} C1 FAIL: pre-tick rev_cut_rpm not seeded to 6700.0 on boot!")
    set_scene(rpm=3000.0, map_kpa=100.0)
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check(rd_u32(hdr["rtt_addr"] + 4) == 0 and rd_u32(hdr["blackbox_addr"] + 4) == 1 and rd_u32(hdr["blackbox_addr"] + 8) == 4,
          f"{profile_name} C1 FAIL: startup boot hook did not disarm RTT or stale bb_clear_cmd wiped frozen BlackBox!")
    # Calling repeating task target 0x00004BD6 MUST NEVER wipe armed RTT!
    wr_u32(hdr["rtt_addr"] + 4, AM_RTT_TRIMS_ENABLE)
    emu.call(0x00004BD6)
    check(rd_u32(hdr["rtt_addr"] + 4) == AM_RTT_TRIMS_ENABLE,
          f"{profile_name} C1 FAIL: repeating cyclic stub 0x00004BD6 wiped armed RTT!")
    wr_u32(hdr["rtt_addr"] + 4, 0)

    # 8b. Astra H-03 Committed-Generation CAN 0xB8 Snapshot + H-04 Per-Sensor CAN Loss in SH-2E:
    mb_addr = hdr["can_mailbox_addr"]
    phys_addr = hdr["physics_state_addr"]
    emu.call(hdr["fn_boot_init"])
    set_scene(rpm=3500.0, map_kpa=120.0, v_eth=0.90)
    # Commit generation 1 baseline via real 0xB8 handler
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">IIIff", 0x43414E4D, 1, 1 << 1, 0.85, 20.0))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    # Commit generation 2 (E22) via real 0xB8 handler -> MAF latches 22%
    run_can_b8(struct.pack(">I", mb_addr + 16)[1:] + struct.pack(">f", 22.0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 2))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check(abs(rd_f32(hdr["telemetry_addr"] + 44) - 22.0) < 0.1, f"{profile_name} H-03 latch seq=2 failed")
    # H-03 reproduction: commit generation 3 (E25), then write partial uncommitted E85 BEFORE MAF runs!
    run_can_b8(struct.pack(">I", mb_addr + 16)[1:] + struct.pack(">f", 25.0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 3))
    run_can_b8(struct.pack(">I", mb_addr + 16)[1:] + struct.pack(">f", 85.0))  # Uncommitted staging write!
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check(abs(rd_f32(hdr["telemetry_addr"] + 44) - 25.0) < 0.1,
          f"{profile_name} H-03 FAIL: uncommitted 85% contaminated committed seq=3 ({rd_f32(hdr['telemetry_addr']+44)})!")
    # Committing seq=4 now cleanly promotes staged 85%!
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 4))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check(abs(rd_f32(hdr["telemetry_addr"] + 44) - 85.0) < 0.1, f"{profile_name} H-03 commit seq=4 failed")

    # H-03.1 Duplicate Heartbeat Attack: stage E15 & resend unchanged seq=4 -> MUST NOT alter accepted E85!
    run_can_b8(struct.pack(">I", mb_addr + 16)[1:] + struct.pack(">f", 15.0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 4))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check(abs(rd_f32(hdr["telemetry_addr"] + 44) - 85.0) < 0.1,
          f"{profile_name} H-03.1 FAIL: duplicate heartbeat seq=4 replaced accepted E85 with {rd_f32(hdr['telemetry_addr']+44)}!")

    # H-03.2 Interrupted Mid-Commit Ping-Pong Bank Test: even if inactive bank is partially mutated while can_write_seq is odd,
    # active published bank MUST remain 100% coherent (E85)!
    act_bank = rd_u8(phys_addr + 116) & 1
    inact_bank = act_bank ^ 1
    wr_u32(phys_addr + 100, 1)  # can_write_seq = 1 (odd: writer mid-commit)
    wr_u16(phys_addr + 4 + inact_bank * 28 + 6, 1200)  # write E12.00% into inactive bank mid-commit
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    wr_u32(phys_addr + 100, 2)
    check(abs(rd_f32(hdr["telemetry_addr"] + 44) - 85.0) < 0.1,
          f"{profile_name} H-03.2 FAIL: interrupted mid-commit write leaked inactive bank!")

    # H-03.3 Invalid-Magic + Restore-Magic Attack + Forward Recovery + 32-Bit Wraparound:
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">II", 0, 5))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">I", 0x43414E4D))
    run_can_b8(struct.pack(">I", mb_addr + 16)[1:] + struct.pack(">f", 35.0))
    # Resending seq=5 OR backward seq=4 after magic repair MUST still stay rejected!
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 5))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 4))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check(abs(rd_f32(hdr["telemetry_addr"] + 44) - 35.0) > 5.0,
          f"{profile_name} H-03.3 FAIL: magic repair without strictly newer seq exposed staged E35!")
    # Forward post-invalid recovery: seq=6 MUST be seed-only (not live yet!), then seq=7 promotes E35 cleanly!
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 6))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check((rd_u32(hdr["nextgen_state_addr"] + 8) & (1 << 1)) == 0 and abs(rd_f32(hdr["telemetry_addr"] + 44) - 35.0) > 5.0,
          f"{profile_name} H-03.3 Seed FAIL: seq=6 went live immediately without requiring a 2nd advancing commit!")
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 7))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check((rd_u32(hdr["nextgen_state_addr"] + 8) & (1 << 1)) != 0 and abs(rd_f32(hdr["telemetry_addr"] + 44) - 35.0) < 0.1,
          f"{profile_name} H-03.3 Recovery FAIL: seq=6->7 did not recover live CAN after invalid magic!")
    # 32-bit RFC-1982 wraparound: explicit bridge reset [0,0] -> 0xFFFFFFFE (seed) -> 0xFFFFFFFF -> 1!
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">II", 0, 0))
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">IIIf", 0x43414E4D, 0xFFFFFFFE, 1 << 1, 0.85))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    run_can_b8(struct.pack(">I", mb_addr + 16)[1:] + struct.pack(">f", 62.0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 0xFFFFFFFF))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check(abs(rd_f32(hdr["telemetry_addr"] + 44) - 62.0) < 0.1, f"{profile_name} H-03A wraparound 0xFFFFFFFF failed!")
    run_can_b8(struct.pack(">I", mb_addr + 16)[1:] + struct.pack(">f", 74.0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 1))
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    check(abs(rd_f32(hdr["telemetry_addr"] + 44) - 74.0) < 0.1, f"{profile_name} H-03A wraparound -> 1 failed!")

    # M-07 Stopped 0.0 km/h CAN Wheel Speeds: MUST keep AM_CAN_VALID_WHEELS (0x20) active with ZERO CAN_TIMEOUT!
    emu.call(hdr["fn_boot_init"])
    set_scene(rpm=850.0, map_kpa=45.0, vss=0.0, v_eth=0.90)
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">III", 0x43414E4D, 1, 1 << 5))
    call_2d(hdr["fn_maf"], d["maf"], 1.0)
    run_can_b8(struct.pack(">I", mb_addr + 52)[1:] + struct.pack(">ffff", 15.0, 15.0, 15.0, 15.0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 2))
    call_2d(hdr["fn_maf"], d["maf"], 1.0)
    run_can_b8(struct.pack(">I", mb_addr + 52)[1:] + struct.pack(">ffff", 0.0, 0.0, 0.0, 0.0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 3))
    call_2d(hdr["fn_maf"], d["maf"], 1.0)
    check((rd_u32(hdr["nextgen_state_addr"] + 8) & (1 << 5)) != 0 and (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 13)) == 0,
          f"{profile_name} M-07 FAIL: 0.0 km/h wheel speeds triggered AM_FAULT_CAN_TIMEOUT!")

    # H-04 Per-Sensor Loss across Wideband & Oil Pressure (with analog oil configured at 500 kPa!):
    set_scene(rpm=3500.0, map_kpa=120.0, v_eth=0.90)
    in_oil_addr = hdr["cfg_addr"] + 1502  # cfg.in_oil_pressure
    old_in_oil = rd_u8(in_oil_addr)
    emu.rom[in_oil_addr] = 4              # AM_IN_SEC_AIR (analog oil configured!)
    wr_u16(0xFFFF402E, int(2.50 / 5.0 * 65535))  # 500 kPa analog oil!
    # Establish active CAN low-oil-pressure cut (70 kPa at correct mailbox offset +28, oil_temp at +32!) + WB + E85
    run_can_b8(struct.pack(">I", mb_addr + 8)[1:] + struct.pack(">Iffffff",
               (1 << 0) | (1 << 1) | (1 << 3), 0.80, 85.0, 25.0, 450.0, 70.0, 95.0))
    for seq_o in range(5, 165):
        run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", seq_o))
        call_2d(hdr["fn_maf"], d["maf"], 1.8)
    check((rd_u32(hdr["telemetry_addr"] + 16) & (1 << 9)) != 0 and rd_u8(hdr["telemetry_addr"] + 113) == 2,
          f"{profile_name} H-04 setup failed to establish CAN low-oil failsafe cut")
    # H-03.1 + H-03A.1 Combined-Packet Stale-Sequence Contamination Test:
    # Snapshot established seq=164 low-oil cut (70 kPa, OEM cut mask 0x000F). For EACH rejected sequence (0, 164, 163, 5),
    # submit a COMBINED 'CANM' packet carrying 420.0 kPa + stale_seq, verify all 80 mailbox bytes stay unchanged,
    # and THEN submit a heartbeat-only seq=165 WITHOUT supplying another oil pressure! Verify active bank advances to 165,
    # published pressure stays 70.0 kPa, and OEM cut mask stays 0x000F!
    check(run_oem_fcut_arb() == 0x000F, f"{profile_name} H-03A.1 baseline OEM 0x000F cut failed")
    ram_span_h03 = hdr["ram_end"] - hdr["ram_start"]
    snap164_all = bytes(rd_u8(hdr["ram_start"] + bi) for bi in range(ram_span_h03))
    snap164_mb_only = bytes(rd_u8(mb_addr + bi) for bi in range(hdr["can_mb_size"]))
    for stale_seq in (0, 164, 163, 5):
        for bi, bv in enumerate(snap164_all):
            wr_u8(hdr["ram_start"] + bi, bv)
        wr_u16(prof["fcut_mask_ram"], 0)
        run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">IIIffffff",
                   0x43414E4D, stale_seq, (1 << 0) | (1 << 1) | (1 << 3),
                   0.80, 85.0, 25.0, 450.0, 420.0, 95.0))
        mb_after_reject = bytes(rd_u8(mb_addr + bi) for bi in range(hdr["can_mb_size"]))
        call_2d(hdr["fn_maf"], d["maf"], 1.8)
        check(mb_after_reject == snap164_mb_only and
              (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 9)) != 0 and
              rd_u8(hdr["telemetry_addr"] + 113) == 2 and
              run_oem_fcut_arb() == 0x000F,
              f"{profile_name} H-03A Oil FAIL: rejected combined seq={stale_seq} modified mailbox or released low-oil cut!")
        # Now advance with legitimate heartbeat-only seq=165 WITHOUT sending a new oil pressure word!
        wr_u16(prof["fcut_mask_ram"], 0)
        run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 165))
        call_2d(hdr["fn_maf"], d["maf"], 1.8)
        pub_seq_after_165 = rd_u32(phys_addr + 4 + (rd_u8(phys_addr + 116) & 1) * 28)
        check(pub_seq_after_165 == 165 and
              abs(rd_f32(hdr["telemetry_addr"] + 60) - 70.0) < 0.2 and
              (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 9)) != 0 and
              rd_u8(hdr["telemetry_addr"] + 113) == 2 and
              run_oem_fcut_arb() == 0x000F,
              f"{profile_name} H-03A.1 FAIL: seq={stale_seq} -> 165 pub_seq={pub_seq_after_165} oil={rd_f32(hdr['telemetry_addr']+60)}!")
    for bi, bv in enumerate(snap164_all):
        wr_u8(hdr["ram_start"] + bi, bv)

    # H-03B Two-Publication ABA Mid-Copy Preemption Test (exact Astra reproduction: 179.4 kPa=0x0702 + 70.0 kPa=0x02BC -> torn 0x07BC=198.0 kPa!):
    # 1. Advance seq=165 with 179.4 kPa (< 180.0 kPa threshold, keeping low-oil cut active and packing 0x0702 into active bank!)
    run_can_b8(struct.pack(">I", mb_addr + 28)[1:] + struct.pack(">f", 179.4))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 165))
    call_2d(hdr["fn_maf"], d["maf"], 1.8)
    check((rd_u32(hdr["telemetry_addr"] + 16) & (1 << 9)) != 0 and rd_u8(hdr["telemetry_addr"] + 113) == 2,
          f"{profile_name} H-03B setup at 179.4 kPa failed")
    act_b_aba = rd_u8(phys_addr + 116) & 1
    oil_lo_byte_addr = phys_addr + 4 + act_b_aba * 28 + 11
    check(emu.read_u16(phys_addr + 4 + act_b_aba * 28 + 10) == 0x0702,
          f"{profile_name} H-03B expected 0x0702 packed oil, got {hex(emu.read_u16(phys_addr + 4 + act_b_aba * 28 + 10))}")
    snap165_phys = bytes(rd_u8(phys_addr + bi) for bi in range(hdr["physics_state_size"]))
    snap165_mb = bytes(rd_u8(mb_addr + bi) for bi in range(hdr["can_mb_size"]))
    # Capture real 2-publication ABA state (seq=166 -> bank^1, seq=167 -> back to act_b_aba with 70.0 kPa = 0x02BC!)
    run_can_b8(struct.pack(">I", mb_addr + 28)[1:] + struct.pack(">f", 70.0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 166))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 167))
    check((rd_u8(phys_addr + 116) & 1) == act_b_aba and emu.read_u16(phys_addr + 4 + act_b_aba * 28 + 10) == 0x02BC,
          f"{profile_name} H-03B capture failed to wrap back to same bank with 0x02BC")
    snap167_phys = bytes(rd_u8(phys_addr + bi) for bi in range(hdr["physics_state_size"]))
    snap167_mb = bytes(rd_u8(mb_addr + bi) for bi in range(hdr["can_mb_size"]))
    # Restore seq=165 and inject the 2-publication ABA swap right before byte 11 of oil_p_x10 is read!
    for bi, bv in enumerate(snap165_phys):
        wr_u8(phys_addr + bi, bv)
    for bi, bv in enumerate(snap165_mb):
        wr_u8(mb_addr + bi, bv)
    orig_rd8_aba = emu.read_u8
    aba_injected = [0]
    def inject_two_pub_aba(a):
        if a == oil_lo_byte_addr and aba_injected[0] == 0:
            aba_injected[0] = 1
            for bi, bv in enumerate(snap167_phys):
                wr_u8(phys_addr + bi, bv)
            for bi, bv in enumerate(snap167_mb):
                wr_u8(mb_addr + bi, bv)
        return orig_rd8_aba(a)
    emu.read_u8 = inject_two_pub_aba
    call_2d(hdr["fn_maf"], d["maf"], 1.8)
    emu.read_u8 = orig_rd8_aba
    check(aba_injected[0] == 1 and
          abs(rd_f32(hdr["telemetry_addr"] + 60) - 70.0) < 0.2 and
          (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 9)) != 0 and
          rd_u8(hdr["telemetry_addr"] + 113) == 2,
          f"{profile_name} H-03B FAIL: 2-publication ABA accepted torn 198.0 kPa ({rd_f32(hdr['telemetry_addr']+60)}) or cleared cut!")

    # H-03B Double-Contention Fail-Closed Test: preempt BOTH attempt 0 AND attempt 1 -> MUST fail closed & keep cut!
    snap167_ng = bytes(rd_u8(hdr["nextgen_state_addr"] + bi) for bi in range(hdr["ng_state_size"]))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 168))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 169))
    snap169_phys = bytes(rd_u8(phys_addr + bi) for bi in range(hdr["physics_state_size"]))
    for bi, bv in enumerate(snap165_phys):
        wr_u8(phys_addr + bi, bv)
    for bi, bv in enumerate(snap165_mb):
        wr_u8(mb_addr + bi, bv)
    aba2_hits = [0]
    def inject_double_aba(a):
        if a == oil_lo_byte_addr and aba2_hits[0] < 2:
            aba2_hits[0] += 1
            src_p = snap167_phys if aba2_hits[0] == 1 else snap169_phys
            for bi, bv in enumerate(src_p):
                wr_u8(phys_addr + bi, bv)
        return orig_rd8_aba(a)
    emu.read_u8 = inject_double_aba
    call_2d(hdr["fn_maf"], d["maf"], 1.8)
    emu.read_u8 = orig_rd8_aba
    check(aba2_hits[0] == 2 and
          (rd_u32(hdr["telemetry_addr"] + 16) & ((1 << 9) | (1 << 13))) == ((1 << 9) | (1 << 13)) and
          rd_u8(hdr["telemetry_addr"] + 113) == 2,
          f"{profile_name} H-03B Fail-Closed FAIL: persistent contention released low-oil failsafe cut!")
    # Restore clean seq=167 state for subsequent H-04 checks
    for bi, bv in enumerate(snap167_phys):
        wr_u8(phys_addr + bi, bv)
    for bi, bv in enumerate(snap167_mb):
        wr_u8(mb_addr + bi, bv)
    for bi, bv in enumerate(snap167_ng):
        wr_u8(hdr["nextgen_state_addr"] + bi, bv)
    call_2d(hdr["fn_maf"], d["maf"], 1.8)

    # Drop CAN OIL & ETHANOL validity while WIDEBAND stays valid -> analog 500 kPa MUST NOT release cut!
    run_can_b8(struct.pack(">I", mb_addr + 8)[1:] + struct.pack(">I", 1 << 0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 170))
    call_2d(hdr["fn_maf"], d["maf"], 1.8)
    flts_h04 = rd_u32(hdr["telemetry_addr"] + 16)
    check(rd_f32(hdr["telemetry_addr"] + 44) >= 84.0 and
          (flts_h04 & ((1 << 0) | (1 << 9) | (1 << 13))) == ((1 << 0) | (1 << 9) | (1 << 13)) and
          rd_u8(hdr["telemetry_addr"] + 113) == 2,
          f"{profile_name} H-04 FAIL: analog oil released low-oil cut or missed faults: {hex(flts_h04)}")
    # Explicit bridge-restart handshake [0, 0] + back-to-back ['CANM', seq=1] with 420 kPa BEFORE MAF tick:
    # MUST keep low-oil cut + OEM 0x000F mask latched on tick 1 (seed only) and clear BOTH fault & 0x000F mask on seq=2!
    wr_u16(prof["fcut_mask_ram"], 0)
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">II", 0, 0))
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">IIIffffff",
               0x43414E4D, 1, (1 << 1) | (1 << 3), 0.80, 85.0, 25.0, 450.0, 420.0, 95.0))
    call_2d(hdr["fn_maf"], d["maf"], 1.8)
    check((rd_u32(hdr["telemetry_addr"] + 16) & (1 << 9)) != 0 and
          rd_u8(hdr["telemetry_addr"] + 113) == 2 and
          run_oem_fcut_arb() == 0x000F,
          f"{profile_name} H-03A Bridge-Restart FAIL: single post-reset seq=1 packet released low-oil cut without 2nd advancing commit!")
    # Second advancing post-reset commit seq=2 with wideband still omitted -> clears oil fault & OEM cut mask (0x0000), while missing WIDEBAND keeps CAN_TIMEOUT!
    wr_u16(prof["fcut_mask_ram"], 0)
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 2))
    call_2d(hdr["fn_maf"], d["maf"], 1.8)
    check(rd_f32(hdr["telemetry_addr"] + 64) == 0.0 and
          abs(rd_f32(hdr["telemetry_addr"] + 60) - 420.0) < 0.2 and
          (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 9)) == 0 and
          run_oem_fcut_arb() == 0x0000 and
          (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 13)) != 0,
          f"{profile_name} H-04 FAIL: post-restart seq=2 did not clear OEM oil cut or partial Wideband loss dropped CAN_TIMEOUT!")
    emu.rom[in_oil_addr] = old_in_oil
    wr_u32(mb_addr, 0)
    emu.call(hdr["fn_boot_init"])

    # M-10 SH-2E Single Mid-Tick Publication Between Ingestion and 4-Wheel TC:
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 0) | (1 << 3))  # CAN_SENSORS | TC_4WHEEL_SPARK
    emu.call(hdr["fn_boot_init"])
    set_scene(rpm=4200.0, map_kpa=180.0, vss=60.0, tps_deg=65.0, pedal=80.0, gear=3, v_eth=0.90)
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">III", 0x43414E4D, 1, (1 << 5) | (1 << 6)))
    run_can_b8(struct.pack(">I", mb_addr + 52)[1:] + struct.pack(">fffff", 60.0, 60.0, 60.0, 60.0, 0.0))
    call_2d(hdr["fn_maf"], d["maf"], 2.8)
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 2))
    m10_seq2_phys = bytes(rd_u8(phys_addr + bi) for bi in range(hdr["physics_state_size"]))
    m10_seq2_mb = bytes(rd_u8(mb_addr + bi) for bi in range(hdr["can_mb_size"]))
    run_can_b8(struct.pack(">I", mb_addr + 52)[1:] + struct.pack(">fffff", 60.0, 60.0, 60.0, 80.0, 0.0))
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 3))
    m10_seq3_phys = bytes(rd_u8(phys_addr + bi) for bi in range(hdr["physics_state_size"]))
    m10_seq3_mb = bytes(rd_u8(mb_addr + bi) for bi in range(hdr["can_mb_size"]))
    for bi, bv in enumerate(m10_seq2_phys):
        wr_u8(phys_addr + bi, bv)
    for bi, bv in enumerate(m10_seq2_mb):
        wr_u8(mb_addr + bi, bv)
    orig_wr32_m10 = emu.write_u32
    m10_fired = [False]
    def inject_mid_tick_tc_pub(a, val):
        orig_wr32_m10(a, val)
        if a == hdr["nextgen_state_addr"] + 8 and not m10_fired[0]:  # right after ng->can_active_mask store!
            m10_fired[0] = True
            for bi, bv in enumerate(m10_seq3_phys):
                wr_u8(phys_addr + bi, bv)
            for bi, bv in enumerate(m10_seq3_mb):
                wr_u8(mb_addr + bi, bv)
    emu.write_u32 = inject_mid_tick_tc_pub
    call_2d(hdr["fn_maf"], d["maf"], 2.8)
    emu.write_u32 = orig_wr32_m10
    tc_on_seq2 = rd_u8(hdr["nextgen_state_addr"] + 102)
    seq_on_tick1 = rd_u32(hdr["nextgen_state_addr"] + 16)
    call_2d(hdr["fn_maf"], d["maf"], 2.8)
    tc_on_seq3 = rd_u8(hdr["nextgen_state_addr"] + 102)
    seq_on_tick2 = rd_u32(hdr["nextgen_state_addr"] + 16)
    check(m10_fired[0] and seq_on_tick1 == 2 and tc_on_seq2 == 0 and seq_on_tick2 == 3 and tc_on_seq3 == 1,
          f"{profile_name} M-10 FAIL: mid-tick publication mixed generations (seq1={seq_on_tick1} tc1={tc_on_seq2} seq2={seq_on_tick2} tc2={tc_on_seq3})!")
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask)
    wr_u32(mb_addr, 0)
    emu.call(hdr["fn_boot_init"])

    # 8c. Feature 1 (AM_NG_P992_PRELOAD H-01 Ack + Fault Drain + H-02 Plausibility) + Feature 4A (Cyl #4) in SH-2E:
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 7) | (1 << 10))
    set_scene(rpm=5800.0, map_kpa=260.0, iat=48.0, vss=115.0, tps_deg=80.0, pedal=95.0, si_drive=2, v_eth=0.90, v_fp=3.74)
    for _ in range(1600):  # 1.6 s sustained WOT @ 1 kHz crosses Cyl #4 thermal-soak onset & arms P992 preload
        call_2d(hdr["fn_maf"], d["maf"], 4.2)
    cyl_d_soak = call_3d(hdr["fn_cyl_timing"], d["cyl_d"], 2.2, 4800.0) - call_3d(0x000BEA18, d["cyl_d"], 2.2, 4800.0)
    cyl_a_soak = call_3d(hdr["fn_cyl_timing"], d["cyl_a"], 2.2, 4800.0) - call_3d(0x000BEA18, d["cyl_a"], 2.2, 4800.0)
    check(cyl_d_soak < -0.5 and abs(cyl_a_soak) < 0.01,
          f"{profile_name} Cyl4 Soak FAIL: cyl_d={cyl_d_soak:.2f} cyl_a={cyl_a_soak:.2f}")

    # H-01 Delayed Arbitration Test: run TWO MAF ticks after lift-off BEFORE OEM arbitration -> DBW MUST stay 0.00 deg!
    set_scene(rpm=4700.0, map_kpa=95.0, vss=88.0, tps_deg=2.0, pedal=0.0, si_drive=2)
    call_2d(hdr["fn_maf"], d["maf"], 1.4)  # MAF tick 1 (CUT_LEAD)
    call_2d(hdr["fn_maf"], d["maf"], 1.4)  # MAF tick 2 (OEM fcut_arb has NOT run yet!)
    dbw_unacked_deg = call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4700.0)
    mask_lead = run_oem_fcut_arb()         # Now OEM fcut_arb consumes request & acknowledges 0x000F!
    check(dbw_unacked_deg < 1.0 and mask_lead == 0x000F,
          f"{profile_name} P992 H-01 Delayed-Arb FAIL: dbw_unacked={dbw_unacked_deg:.2f} mask={hex(mask_lead)}")

    # Next MAF tick observes acknowledged 0x000F cut and transitions to OPEN_DBW!
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    dbw_preload_deg = call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4700.0)
    wg_preload = call_3d(hdr["fn_wgdc"], d["wg_start"], 0.0, 4700.0)
    ipw_preload = emu.call(hdr["fn_ipw_clamp"], fr_args={4: 3500.0, 5: 0.0, 6: 131072.0}).fr0
    fipw_preload = emu.call(hdr["fn_final_ipw_clamp"], fr_args={4: 3500.0, 5: 0.0, 6: 131072.0}).fr0
    mask_preload = run_oem_fcut_arb()
    check(dbw_preload_deg > 12.0 and wg_preload >= 67.5 and ipw_preload == 0.0 and fipw_preload == 0.0 and mask_preload == 0x000F,
          f"{profile_name} P992 Preload FAIL: dbw_deg={dbw_preload_deg:.2f} wg={wg_preload:.1f} ipw={ipw_preload} mask={hex(mask_preload)}")

    # Watchpoint preemption test: verify g_am_tel NEVER exposes open DBW without AM_STAT_FUEL_CUT_REQ mid-tick!
    orig_wr32 = emu.write_u32
    torn_preload = [False]
    def watch_tel_preempt(a, val):
        orig_wr32(a, val)
        if hdr["telemetry_addr"] <= a < hdr["telemetry_addr"] + hdr["telemetry_size"]:
            mg = emu.read_u32(hdr["telemetry_addr"])
            st = emu.read_u32(hdr["telemetry_addr"] + 12)
            dbw_ov = emu.read_f32(hdr["telemetry_addr"] + 104)
            if mg == 0x414D4F44 and dbw_ov > 0.5 and (st & (1 << 14)) == 0:
                torn_preload[0] = True
    emu.write_u32 = watch_tel_preempt
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    # 3% pedal touch -> Tick 1 zeroes DBW (<1.0 deg) while holding 1-tick fuel-cut drain (0x000F); Tick 2 clears cut!
    wr_f32(ram["pedal"], 3.0)
    wr_u16(prof["fcut_mask_ram"], 0)
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    emu.write_u32 = orig_wr32
    dbw_cancel_deg = call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4700.0)
    mask_drain = run_oem_fcut_arb()
    wr_u16(prof["fcut_mask_ram"], 0)
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    mask_resumed = run_oem_fcut_arb()
    check(not torn_preload[0] and dbw_cancel_deg < 1.0 and mask_drain == 0x000F and mask_resumed == 0x0000,
          f"{profile_name} P992 Cancel/Preempt FAIL: torn={torn_preload[0]} dbw={dbw_cancel_deg:.2f} drain={hex(mask_drain)} res={hex(mask_resumed)}")

    # H-01A + H-01B Knock-Warning Interrupted Publication & Simultaneous ALS Takeover Tests!
    set_scene(rpm=4800.0, map_kpa=200.0, vss=90.0, tps_deg=60.0, pedal=50.0, si_drive=2, v_fp=3.74)
    call_2d(hdr["fn_maf"], d["maf"], 3.0)
    wr_f32(ram["pedal"], 0.0)
    wr_f32(ram["map_mmhg"], 95.0 * 7.50061683)
    call_2d(hdr["fn_maf"], d["maf"], 1.4)  # CUT_LEAD
    run_oem_fcut_arb()                     # Acknowledge 0x000F
    call_2d(hdr["fn_maf"], d["maf"], 1.4)  # OPEN_DBW
    check(call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4800.0) > 10.0, f"{profile_name} knock-drain setup failed")
    # Capture EVERY intermediate telemetry word store during FBKC = -3.0 cancellation and run REAL fn_dbw against each snapshot!
    tel_snapshots = []
    orig_wr32_k = emu.write_u32
    def capture_tel_snaps(a, val):
        orig_wr32_k(a, val)
        if hdr["telemetry_addr"] <= a < hdr["telemetry_addr"] + hdr["telemetry_size"]:
            tel_snapshots.append((
                bytes(emu.read_u8(hdr["telemetry_addr"] + bi) for bi in range(hdr["telemetry_size"])),
                bytes(emu.read_u8(phys_addr + bi) for bi in range(hdr["physics_state_size"])),
                emu.read_u16(prof["fcut_mask_ram"]),
            ))
    wr_f32(ram["fbkc"], -3.0)              # Warning-level knock!
    wr_u16(prof["fcut_mask_ram"], 0)
    emu.write_u32 = capture_tel_snaps
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    emu.write_u32 = orig_wr32_k
    final_tel = bytes(rd_u8(hdr["telemetry_addr"] + bi) for bi in range(hdr["telemetry_size"]))
    final_phys = bytes(rd_u8(phys_addr + bi) for bi in range(hdr["physics_state_size"]))
    for snap_tel, snap_phys, snap_mask in tel_snapshots:
        for bi, bval in enumerate(snap_tel):
            wr_u8(hdr["telemetry_addr"] + bi, bval)
        for bi, bval in enumerate(snap_phys):
            wr_u8(phys_addr + bi, bval)
        wr_u16(prof["fcut_mask_ram"], snap_mask)
        snap_dbw = call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4800.0)
        check(snap_dbw < 1.0, f"{profile_name} H-01A FAIL: live fn_dbw exposed {snap_dbw:.2f} deg mid-publication!")
    for bi, bval in enumerate(final_tel):
        wr_u8(hdr["telemetry_addr"] + bi, bval)
    for bi, bval in enumerate(final_phys):
        wr_u8(phys_addr + bi, bval)
    wr_u16(prof["fcut_mask_ram"], 0)
    check(call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4800.0) < 1.0 and run_oem_fcut_arb() == 0x000F,
          f"{profile_name} H-01 FAIL: FBKC -3.0 exit from preload dropped 1-tick fuel-cut drain!")

    # H-01B: Enable ALS alongside Preload; activating ALS during open preload MUST yield 0.00 deg on the drain tick!
    feat_addr = hdr["cfg_addr"] + 8
    old_feat_p = struct.unpack_from(">I", emu.rom, feat_addr)[0]
    struct.pack_into(">I", emu.rom, feat_addr, old_feat_p | (1 << 14))
    emu.call(hdr["fn_boot_init"])
    set_scene(rpm=4800.0, map_kpa=200.0, vss=90.0, tps_deg=60.0, pedal=50.0, si_drive=2, v_fp=3.74)
    call_2d(hdr["fn_maf"], d["maf"], 3.0)
    wr_f32(ram["pedal"], 0.0)
    wr_f32(ram["map_mmhg"], 95.0 * 7.50061683)
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    run_oem_fcut_arb()
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    check(call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4800.0) > 10.0, f"{profile_name} H-01B setup failed")
    wr_u8(ram["sw_defog"], 1)
    for _ in range(21):  # Debounce defogger -> ALS activates on tick 20, forcing preload exit drain!
        wr_u16(prof["fcut_mask_ram"], 0)
        call_2d(hdr["fn_maf"], d["maf"], 1.4)
        if rd_u8(phys_addr + 119) == 1:  # preload_drain_active == 1
            dbw_als_drain = call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4800.0)
            check(dbw_als_drain < 1.0 and run_oem_fcut_arb() == 0x000F,
                  f"{profile_name} H-01B FAIL: ALS overrode preload drain tick DBW={dbw_als_drain:.2f} deg!")
            break
    else:
        raise RuntimeError(f"{profile_name} H-01B FAIL: preload_drain_active never triggered on ALS takeover!")
    struct.pack_into(">I", emu.rom, feat_addr, old_feat_p)
    emu.call(hdr["fn_boot_init"])

    # H-02: Raw clutch 0-tick cancel + Baro=0 / TPS=150 deg / NaN-Pedal / ALS invalid-sensor rejections!
    set_scene(rpm=4800.0, map_kpa=200.0, vss=90.0, tps_deg=60.0, pedal=50.0, si_drive=2, v_fp=3.74)
    call_2d(hdr["fn_maf"], d["maf"], 3.0)
    wr_f32(ram["pedal"], 0.0)
    wr_f32(ram["map_mmhg"], 95.0 * 7.50061683)
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    run_oem_fcut_arb()
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    check(call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4800.0) > 10.0, f"{profile_name} raw-clutch setup failed")
    wr_u8(ram["sw_clutch"], 1)
    call_2d(hdr["fn_maf"], d["maf"], 1.4)
    check(call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4800.0) < 1.0,
          f"{profile_name} H-02 FAIL: raw clutch did not cancel P992 open DBW in 0 ticks!")

    for bad_field, bad_val in (("baro", 0.0), ("tps_deg", 150.0), ("pedal", float("nan"))):
        set_scene(rpm=4800.0, map_kpa=200.0, vss=90.0, tps_deg=60.0, pedal=50.0, si_drive=2, v_fp=3.74)
        call_2d(hdr["fn_maf"], d["maf"], 3.0)
        wr_f32(ram["pedal"], 0.0)
        wr_f32(ram["map_mmhg"], 95.0 * 7.50061683)
        if bad_field == "pedal":
            wr_u32(ram["pedal"], 0x7FC00000)
        else:
            wr_f32(ram[bad_field], bad_val)
        call_2d(hdr["fn_maf"], d["maf"], 1.4)
        run_oem_fcut_arb()
        call_2d(hdr["fn_maf"], d["maf"], 1.4)
        check(call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4800.0) < 1.0,
              f"{profile_name} H-02 FAIL: invalid {bad_field}={bad_val} authorized preload DBW!")

    # H-02 + H-07 ALS Motorsport Plausibility (IAT=NaN, Baro=NaN, VSS=510 rejected) & Lean Protection Active!
    feat_addr = hdr["cfg_addr"] + 8
    old_feat = struct.unpack_from(">I", emu.rom, feat_addr)[0]
    struct.pack_into(">I", emu.rom, feat_addr, old_feat | (1 << 14))  # AM_FEAT_ANTI_LAG
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 0) | (1 << 1))
    emu.call(hdr["fn_boot_init"])
    set_scene(rpm=4500.0, map_kpa=210.0, vss=60.0, tps_deg=5.0, pedal=0.0, si_drive=2, v_fp=3.74)
    wr_u8(ram["sw_defog"], 1)
    for _ in range(25):
        call_2d(hdr["fn_maf"], d["maf"], 3.0)
    check(call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4500.0) > 15.0, f"{profile_name} ALS baseline setup failed")
    for als_bad, als_bits in (("iat", 0x7FC00000), ("baro", 0x7FC00000), ("vss", struct.unpack(">I", struct.pack(">f", 510.0))[0])):
        set_scene(rpm=4500.0, map_kpa=210.0, vss=60.0, tps_deg=5.0, pedal=0.0, si_drive=2, v_fp=3.74)
        wr_u8(ram["sw_defog"], 1)
        wr_u32(ram[als_bad], als_bits)
        call_2d(hdr["fn_maf"], d["maf"], 3.0)
        check(call_3d(hdr["fn_dbw"], d["dbw_pwr"], 0.0, 4500.0) < 1.0,
              f"{profile_name} H-02 FAIL: ALS kept open DBW with invalid {als_bad}!")
    # H-07: Sustained lean lambda 1.09 at 210 kPa during active ALS MUST raise AM_FAULT_WB_LEAN!
    set_scene(rpm=4500.0, map_kpa=210.0, vss=60.0, tps_deg=5.0, pedal=0.0, si_drive=2, v_fp=3.74)
    wr_u8(ram["sw_defog"], 1)
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">IIIf", 0x43414E4D, 1, 1 << 0, 1.09))
    for seq_als in range(2, 130):
        run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", seq_als))
        call_2d(hdr["fn_maf"], d["maf"], 3.0)
    check((rd_u32(hdr["telemetry_addr"] + 16) & (1 << 7)) != 0,
          f"{profile_name} H-07 FAIL: ALS timing-retard suppressed genuine sustained WB_LEAN protection!")
    struct.pack_into(">I", emu.rom, feat_addr, old_feat)

    # H-06 + L-01: Positive Pre-Cut Auto-VE Learning + >150 ms Post-Cut Lockout (with non-faulting 0.83 lambda!) + Post-Flush Recovery!
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 0) | (1 << 1) | (1 << 2) | (1 << 7))
    emu.call(hdr["fn_boot_init"])
    pb = bytes(rd_u8(a) for a in range(hdr["rtt_addr"] + 20, hdr["rtt_addr"] + hdr["rtt_size"]))
    run_can_b8(struct.pack(">I", cmd_addr)[1:] + struct.pack(">IIII", AM_RTT_CMD_COMMIT, 0,
               AM_RTT_VE_ENABLE | AM_RTT_AUTOVE_ARMED, zlib.crc32(pb) & 0xFFFFFFFF))
    # Use moderate 0.83 lambda (target ~0.79 -> +0.04 err < 0.08 lean_cut_err, so WB_LEAN is ZERO and Auto-VE CAN learn!)
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">IIIf", 0x43414E4D, 1, 1 << 0, 0.83))
    set_scene(rpm=4800.0, map_kpa=210.0, vss=95.0, tps_deg=70.0, pedal=85.0, load=2.2, si_drive=2, v_fp=3.74)
    call_2d(hdr["fn_maf"], d["maf"], 3.4)
    seq_av = 2
    for t_pre in range(160):  # 160 ticks > 150 ms settle -> positive Auto-VE control MUST record >= 1 update!
        if (t_pre % 25) == 0:
            run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", seq_av))
            seq_av += 1
        call_2d(hdr["fn_maf"], d["maf"], 3.4)
    updates_pre_cut = rd_u32(hdr["nextgen_state_addr"] + 40)
    check(updates_pre_cut >= 1 and (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 7)) == 0,
          f"{profile_name} L-01 Positive Auto-VE control failed: updates_pre_cut={updates_pre_cut}")
    # Lift-off into P992 preload while CAN wideband sees 0.83 (non-faulting!) at cut-era seq_cut
    wr_f32(ram["pedal"], 0.0)
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", seq_av))
    seq_av += 1
    call_2d(hdr["fn_maf"], d["maf"], 3.0)
    run_oem_fcut_arb()
    for _ in range(10):
        run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", seq_av))
        seq_av += 1
        call_2d(hdr["fn_maf"], d["maf"], 3.0)
    # Re-apply WOT, complete the 100-tick exhaust flush FIRST (advancing seq on the final flush tick!),
    # and THEN hold that flush-era 0.83 sample frozen for 170 FULL POST-FLUSH ticks (> 150 ms settle & < 200 ms CAN timeout)!
    wr_f32(ram["pedal"], 85.0)
    while True:
        wr_u16(prof["fcut_mask_ram"], 0)
        run_oem_fcut_arb()
        rem_before = rd_u8(hdr["nextgen_state_addr"] + 165)
        if rem_before <= 1:
            # Advance heartbeat on the final flush tick so CAN stays fresh (< 200 ms) throughout 170 post-flush ticks!
            run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", seq_av))
            seq_av += 1
        call_2d(hdr["fn_maf"], d["maf"], 3.4)
        if rd_u8(hdr["nextgen_state_addr"] + 165) == 0:
            break
    for _ in range(170):  # 170 full post-flush ticks with post_cut_lockout_ticks == 0!
        call_2d(hdr["fn_maf"], d["maf"], 3.4)
    updates_during_stale = rd_u32(hdr["nextgen_state_addr"] + 40)
    check((rd_u32(hdr["nextgen_state_addr"] + 8) & (1 << 0)) != 0 and
          rd_u8(hdr["nextgen_state_addr"] + 50) == 0 and
          abs(rd_f32(hdr["nextgen_state_addr"] + 36) - 1.0) < 0.002 and
          updates_during_stale == updates_pre_cut and
          (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 7)) == 0,
          f"{profile_name} H-06/L-01 FAIL: flush-era 0.83 sample drove CL-WOT/Auto-VE ({updates_pre_cut}->{updates_during_stale}) across 170 post-flush ticks!")
    # Recovery control: deliver fresh post-flush CAN wideband heartbeats across 160 steady WOT ticks -> Auto-VE MUST learn again!
    for t_rec in range(160):
        if (t_rec % 25) == 0:
            run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", seq_av))
            seq_av += 1
        call_2d(hdr["fn_maf"], d["maf"], 3.4)
    updates_recovered = rd_u32(hdr["nextgen_state_addr"] + 40)
    check(rd_u8(hdr["nextgen_state_addr"] + 50) == 1 and updates_recovered > updates_during_stale,
          f"{profile_name} L-01 Recovery FAIL: Auto-VE did not resume after fresh post-flush seq ({updates_during_stale}->{updates_recovered})!")

    # H-03A.2 Mid-Tick Bridge Restart During Final Wideband Flush Tick:
    # Establish old-epoch seq=164 during exhaust flush, inject explicit [magic=0, seq=0] restart BETWEEN ingestion and
    # control on the final flush tick (post_cut_lockout_ticks: 1 -> 0), then deliver new-epoch seq=1 (seed) and
    # seq=2 with severe lean lambda=1.09 at 4,800 RPM / 210 kPa -> MUST unlock CL-WOT & enforce immediate 138 kPa / 0% WGDC!
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 164))
    wr_f32(ram["pedal"], 0.0)
    call_2d(hdr["fn_maf"], d["maf"], 3.0)
    run_oem_fcut_arb()
    call_2d(hdr["fn_maf"], d["maf"], 3.0)
    wr_f32(ram["pedal"], 85.0)
    while rd_u8(hdr["nextgen_state_addr"] + 165) > 1:
        wr_u16(prof["fcut_mask_ram"], 0)
        run_oem_fcut_arb()
        call_2d(hdr["fn_maf"], d["maf"], 3.4)
    wr_u16(prof["fcut_mask_ram"], 0)
    run_oem_fcut_arb()
    check(rd_u8(hdr["nextgen_state_addr"] + 165) == 1, f"{profile_name} H-03A.2 failed to reach final flush tick == 1")
    # Capture real [magic=0, seq=0] restart RAM state from am_hook_can_b8, then restore pre-restart state for mid-tick injection!
    pre_rst_phys = bytes(rd_u8(phys_addr + bi) for bi in range(hdr["physics_state_size"]))
    pre_rst_mb = bytes(rd_u8(mb_addr + bi) for bi in range(hdr["can_mb_size"]))
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">II", 0, 0))
    post_rst_phys = bytes(rd_u8(phys_addr + bi) for bi in range(hdr["physics_state_size"]))
    post_rst_mb = bytes(rd_u8(mb_addr + bi) for bi in range(hdr["can_mb_size"]))
    for bi, bv in enumerate(pre_rst_phys):
        wr_u8(phys_addr + bi, bv)
    for bi, bv in enumerate(pre_rst_mb):
        wr_u8(mb_addr + bi, bv)
    orig_wr32_h03a2 = emu.write_u32
    rst_injected = [False]
    def inject_mid_flush_restart(a, val):
        orig_wr32_h03a2(a, val)
        if a == hdr["nextgen_state_addr"] + 8 and not rst_injected[0]:  # between ingestion & control!
            rst_injected[0] = True
            for bi, bv in enumerate(post_rst_phys):
                wr_u8(phys_addr + bi, bv)
            for bi, bv in enumerate(post_rst_mb):
                wr_u8(mb_addr + bi, bv)
    emu.write_u32 = inject_mid_flush_restart
    call_2d(hdr["fn_maf"], d["maf"], 3.4)  # Final flush tick decrements post_cut_lockout_ticks 1 -> 0!
    emu.write_u32 = orig_wr32_h03a2
    check(rst_injected[0] and rd_u8(hdr["nextgen_state_addr"] + 165) == 0,
          f"{profile_name} H-03A.2 mid-flush injection did not execute cleanly")
    # Deliver new-epoch seq=1 (seed) then seq=2 (live) with severe lean lambda=1.09 -> MUST trigger immediate protection on seq=2!
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">IIIf", 0x43414E4D, 1, 1 << 0, 1.09))
    call_2d(hdr["fn_maf"], d["maf"], 3.4)
    run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", 2))
    call_2d(hdr["fn_maf"], d["maf"], 3.4)
    check(rd_u8(phys_addr + 114) == 0 and
          rd_u8(hdr["nextgen_state_addr"] + 50) == 1 and
          (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 7)) != 0 and
          rd_f32(hdr["telemetry_addr"] + 96) <= 138.5 and
          rd_f32(hdr["telemetry_addr"] + 100) <= 0.1,
          f"{profile_name} H-03A.2 FAIL: mid-flush restart left wb_need_fresh_seq={rd_u8(phys_addr+114)} cl_wot={rd_u8(hdr['nextgen_state_addr']+50)} boost_cap={rd_f32(hdr['telemetry_addr']+96):.1f} wgdc_cap={rd_f32(hdr['telemetry_addr']+100):.1f}!")
    wr_u32(mb_addr, 0)
    run_can_b8(struct.pack(">I", cmd_addr)[1:] + struct.pack(">I", AM_RTT_CMD_DISARM))

    # 8d. Feature 2 (AM_NG_ID_XTAU_FUEL): Full OEM 8-Call 0x037664/0x037820 M-01 Verification + H-05 Low-Nibble Cut!
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 0) | (1 << 1) | (1 << 8))
    emu.call(hdr["fn_boot_init"])
    set_scene(rpm=2500.0, map_kpa=65.0, ect=10.0, v_eth=3.90, v_fp=3.30, vbatt=14.5)
    call_2d(hdr["fn_maf"], d["maf"], 1.2)
    ipw_14v = emu.call(hdr["fn_final_ipw_clamp"], fr_args={4: 750.0, 5: 0.0, 6: 131072.0}).fr0
    wr_f32(ram["vbatt"], 11.0)
    ipw_11v = emu.call(hdr["fn_final_ipw_clamp"], fr_args={4: 750.0, 5: 0.0, 6: 131072.0}).fr0
    tip_suppressed = call_2d(hdr["fn_tipin"], d["tipin_a"], 25.0)
    base_steady = emu.call(hdr["fn_ipw_clamp"], fr_args={4: 1400.0, 5: 0.0, 6: 131072.0}).fr0
    wr_f32(ram["map_mmhg"], 185.0 * 7.50061683)
    call_2d(hdr["fn_maf"], d["maf"], 2.4)
    base_tipin = emu.call(hdr["fn_ipw_clamp"], fr_args={4: 1400.0, 5: 0.0, 6: 131072.0}).fr0
    check(ipw_11v > ipw_14v + 10.0 and base_tipin > base_steady * 1.20 and tip_suppressed == 0.0,
          f"{profile_name} ID+X-Tau FAIL: 14v={ipw_14v:.1f} 11v={ipw_11v:.1f} base_tip={base_tipin:.1f} oem_tip={tip_suppressed}")

    # M-01 Full-OEM-Path 8-Call Test: execute real 0x037664 (100V) / 0x037820 (200V) with 1050.0 us base & dP==400 kPa!
    # Intermediate outputs (0xFFFF771C, 0xFFFF7720, 0xFFFF7734 + shift) MUST stay exact 1050.00 us,
    # while final 4 per-cylinder outputs (0xFFFF7724..0xFFFF7730 + shift) receive +15.2 us SPWA (~1065.19 us)!
    set_scene(rpm=2500.0, map_kpa=65.0, ect=85.0, v_eth=0.90, v_fp=2.6093, vbatt=14.0)
    call_2d(hdr["fn_maf"], d["maf"], 1.2)
    sh = prof["ipw_ram_shift"]
    for a_one in (0xFFFF7744, 0xFFFF77A0, 0xFFFF7AA8, 0xFFFF7C30, 0xFFFF7D8C, 0xFFFF7E60, 0xFFFF7F3C):
        wr_f32(a_one + sh, 1.0)
    for a_zero in (0xFFFF7708, 0xFFFF770C, 0xFFFF7710, 0xFFFF7714, 0xFFFF7718, 0xFFFF7E30,
                   0xFFFF7EE8, 0xFFFF7EEC, 0xFFFF7EF0, 0xFFFF7EF4):
        wr_f32(a_zero + sh, 0.0)
    wr_f32(0xFFFF7738 + sh, 1050.0)
    rep_oem_ipw = emu.call(prof["final_ipw_fn_pc"])
    check(not rep_oem_ipw.clobbered_regs, f"{profile_name} ABI clobber in OEM final IPW fn: {rep_oem_ipw.clobbered_regs}")
    interm_vals = [rd_f32(a + sh) for a in (0xFFFF771C, 0xFFFF7720, 0xFFFF7734, 0xFFFF7740)]
    final_cyl_vals = [rd_f32(a + sh) for a in (0xFFFF7724, 0xFFFF7728, 0xFFFF772C, 0xFFFF7730)]
    check(all(abs(v - 1050.0) < 0.05 for v in interm_vals) and all(v > 1064.0 for v in final_cyl_vals),
          f"{profile_name} M-01 FAIL: interm={interm_vals} final_cyl={final_cyl_vals}")

    # H-05 Post-Callback OEM Low-Nibble Cut (0x000F with oem_cyl_cut_seen == 0x00): MUST dry X-Tau & inhibit CL-WOT/WB_LEAN!
    set_scene(rpm=4000.0, map_kpa=185.0, ect=85.0, v_eth=0.90, v_fp=3.20, vbatt=14.0)
    run_can_b8(struct.pack(">I", mb_addr)[1:] + struct.pack(">IIIf", 0x43414E4D, 1, 1 << 0, 1.32))
    for seq_h5 in range(2, 20):
        run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", seq_h5))
        call_2d(hdr["fn_maf"], d["maf"], 2.5)
    film_before_lownib = rd_f32(phys_addr + 68)
    for ci in range(4):
        wr_u8(prof["fcut_post_cyl1_ram"] + ci, 1)
    check(run_oem_fcut_arb() == 0x000F and rd_u8(phys_addr + 111) == 0,
          f"{profile_name} H-05 setup failed to produce post-callback 0x000F")
    for seq_h5 in range(20, 55):
        run_can_b8(struct.pack(">I", mb_addr + 4)[1:] + struct.pack(">I", seq_h5))
        call_2d(hdr["fn_maf"], d["maf"], 2.5)
    film_after_lownib = rd_f32(phys_addr + 68)
    check(film_before_lownib > 20.0 and film_after_lownib < film_before_lownib * 0.80 and
          rd_u8(hdr["nextgen_state_addr"] + 50) == 0 and (rd_u32(hdr["telemetry_addr"] + 16) & (1 << 7)) == 0,
          f"{profile_name} H-05 FAIL: OEM low-nibble 0x000F cut escaped X-Tau ({film_before_lownib:.2f}->{film_after_lownib:.2f}) or CL-WOT/WB_LEAN!")
    for ci in range(4):
        wr_u8(prof["fcut_post_cyl1_ram"] + ci, 0)
    wr_u16(prof["fcut_mask_ram"], 0)

    # H-05/H-06 Retained AtlasMod Overboost Cut Across Delayed OEM Arbitration:
    # Establish 295 kPa overboost cut (OEM_RAM_FCUT_MASK == 0x000F), lower MAP to 185 kPa, and run 3 MAF ticks
    # BEFORE calling run_oem_fcut_arb() -> X-Tau MUST keep drying and post_cut_lockout_ticks MUST stay at 100!
    set_scene(rpm=4500.0, map_kpa=185.0, ect=85.0, v_eth=0.90, v_fp=3.20, vbatt=14.0)
    for _ in range(25):
        call_2d(hdr["fn_maf"], d["maf"], 2.5)
    wr_f32(ram["map_mmhg"], 295.0 * 7.50061683)
    call_2d(hdr["fn_maf"], d["maf"], 3.4)
    check(run_oem_fcut_arb() == 0x000F, f"{profile_name} H-05/H-06 overboost latch setup failed")
    film_at_cut = rd_f32(phys_addr + 68)
    wr_f32(ram["map_mmhg"], 185.0 * 7.50061683)  # Clear AtlasMod overboost BEFORE OEM fcut_arb runs!
    for _ in range(3):
        call_2d(hdr["fn_maf"], d["maf"], 2.5)
    film_after_3 = rd_f32(phys_addr + 68)
    lockout_after_3 = rd_u8(hdr["nextgen_state_addr"] + 165)
    check(film_after_3 < film_at_cut and lockout_after_3 == 100,
          f"{profile_name} H-05/H-06 FAIL: retained 0x000F cut replenished film ({film_at_cut:.3f}->{film_after_3:.3f}) or consumed lockout ({lockout_after_3})!")
    wr_u16(prof["fcut_mask_ram"], 0)
    wr_u32(mb_addr, 0)

    # H-05 Residual SH-2E Test: Rotational Idle omitting Cyl 3 (0x04) + OEM partial 0x0A (= 0x0E partial)
    # MUST NOT dry X-Tau as a complete 0x0F cut, whereas OEM 0x0B + RI 0x04 (= 0x0F complete) MUST dry X-Tau!
    feat_ri_addr = hdr["cfg_addr"] + 8
    old_feat_ri = struct.unpack_from(">I", emu.rom, feat_ri_addr)[0]
    struct.pack_into(">I", emu.rom, feat_ri_addr, old_feat_ri | (1 << 13))  # AM_FEAT_ROTATIONAL_IDLE
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 8))   # AM_NG_ID_XTAU_FUEL
    emu.call(hdr["fn_boot_init"])
    set_scene(rpm=1020.0, map_kpa=65.0, ect=85.0, vss=0.0, tps_deg=2.0, pedal=0.0, v_eth=0.90, v_fp=2.6093)
    wr_u8(ram["sw_neutral"], 1)
    wr_u8(ram["sw_brake"], 1)
    wr_u8(ram["sw_defog"], 0)
    for _ in range(780):  # Qualify stationary RI (750 ms ri_qualify_ms + 20 ms switch debounce)
        call_2d(hdr["fn_maf"], d["maf"], 1.0)
    wr_u8(ram["sw_defog"], 1)
    found_ri_cyl1 = False
    for _ in range(80):
        call_2d(hdr["fn_maf"], d["maf"], 1.0)
        if rd_u8(hdr["telemetry_addr"] + 117) == 1:  # tel.ri_omit_active == 1
            mask_ri = run_oem_fcut_arb()
            wr_u16(prof["fcut_mask_ram"], 0)
            if mask_ri == 0x0001:  # Cyl 1 omission just fired; 5th tick from now is Cyl 3 (0x0004) in 1-3-2-4!
                found_ri_cyl1 = True
                break
    check(found_ri_cyl1, f"{profile_name} H-05 residual setup failed to reach RI Cylinder 1 omission (0x0001)")
    for _ in range(4):  # Advance 4 intermediate fueled ticks so the NEXT tick omits Cylinder 3 (0x04) live!
        call_2d(hdr["fn_maf"], d["maf"], 1.0)
    # Snapshot full AtlasMod FREE_RAM right before the live Cylinder 3 omission tick + MAP step (65 -> 110 kPa)!
    ram_span = hdr["ram_end"] - hdr["ram_start"]
    snap_ri_ram = bytes(rd_u8(hdr["ram_start"] + bi) for bi in range(ram_span))
    wr_f32(ram["map_mmhg"], 110.0 * 7.50061683)
    # Case A: Genuine OEM post-callback flags cut Cyl 2 & 4 (0x0A) + live RI cuts Cyl 3 (0x04) => 0x000E partial!
    for ci, bit_on in enumerate((0, 1, 0, 1)):
        wr_u8(prof["fcut_post_cyl1_ram"] + ci, bit_on)
    wr_u16(prof["fcut_mask_ram"], 0x000A)
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    arb_0e = run_oem_fcut_arb()
    mult_0e = rd_f32(phys_addr + 72)
    film_0e = rd_f32(phys_addr + 68)
    # Case B: Restore identical pre-step FREE_RAM, OEM cuts Cyl 1,2,4 (0x0B) + live RI cuts Cyl 3 (0x04) => 0x000F complete!
    for bi, bv in enumerate(snap_ri_ram):
        wr_u8(hdr["ram_start"] + bi, bv)
    for ci, bit_on in enumerate((1, 1, 0, 1)):
        wr_u8(prof["fcut_post_cyl1_ram"] + ci, bit_on)
    wr_u16(prof["fcut_mask_ram"], 0x000B)
    call_2d(hdr["fn_maf"], d["maf"], 1.5)
    arb_0f = run_oem_fcut_arb()
    mult_0f = rd_f32(phys_addr + 72)
    film_0f = rd_f32(phys_addr + 68)
    for ci in range(4):
        wr_u8(prof["fcut_post_cyl1_ram"] + ci, 0)
    check(arb_0e == 0x000E and arb_0f == 0x000F and mult_0e > 1.05 and abs(mult_0f - 1.0) < 1e-4 and film_0e > film_0f,
          f"{profile_name} H-05 residual FAIL: arb=({hex(arb_0e)},{hex(arb_0f)}) mult=({mult_0e:.4f},{mult_0f:.4f}) film=({film_0e:.3f},{film_0f:.3f})")
    wr_u16(prof["fcut_mask_ram"], 0)
    struct.pack_into(">I", emu.rom, feat_ri_addr, old_feat_ri)

    # 8e. Feature 3 (OPTIONAL AM_NG_TURBO_TWIN): OFF leaves 70 kPa high-altitude boost uncapped; ON tapers safely (even on NaN TPS)!
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask)  # Turbo Twin OFF (default!)
    emu.call(hdr["fn_boot_init"])
    set_scene(rpm=5800.0, map_kpa=250.0, baro_kpa=70.0, tps_deg=80.0, pedal=100.0, v_eth=3.90, v_fp=3.74)
    call_2d(hdr["fn_maf"], d["maf"], 3.8)
    run_can_b8(struct.pack(">I", boost_trim_addr)[1:] + struct.pack(">f", 45.0))
    pb = bytes(rd_u8(a) for a in range(hdr["rtt_addr"] + 20, hdr["rtt_addr"] + hdr["rtt_size"]))
    run_can_b8(struct.pack(">I", cmd_addr)[1:] + struct.pack(">IIII", AM_RTT_CMD_COMMIT, 0, AM_RTT_TRIMS_ENABLE, zlib.crc32(pb) & 0xFFFFFFFF))
    call_2d(hdr["fn_maf"], d["maf"], 3.8)
    bst_twin_off_kpa = call_3d(hdr["fn_boost"], d["boost"], 420.0, 5800.0) / 7.50061683
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 9))  # Opt-in Turbo Twin ON
    call_2d(hdr["fn_maf"], d["maf"], 3.8)
    bst_twin_on_kpa = call_3d(hdr["fn_boost"], d["boost"], 420.0, 5800.0) / 7.50061683
    wr_u32(ram["tps_deg"], 0x7FC00000)  # H2: NaN TPS feedback with pedal=0 MUST fail-safe & still cap boost!
    wr_f32(ram["pedal"], 0.0)
    call_2d(hdr["fn_maf"], d["maf"], 3.8)
    bst_twin_nan_tps_kpa = call_3d(hdr["fn_boost"], d["boost"], 420.0, 5800.0) / 7.50061683
    check(bst_twin_off_kpa > 235.0 and bst_twin_on_kpa < bst_twin_off_kpa - 15.0 and bst_twin_nan_tps_kpa < bst_twin_off_kpa - 15.0,
          f"{profile_name} Optional Turbo Twin FAIL: off={bst_twin_off_kpa:.1f} on={bst_twin_on_kpa:.1f} nan_tps={bst_twin_nan_tps_kpa:.1f}")
    run_can_b8(struct.pack(">I", cmd_addr)[1:] + struct.pack(">I", AM_RTT_CMD_DISARM))

    # 8f. Feature 4B (AM_NG_CYL4_LSPI_SHIELD): 2200 RPM 6th-gear lugging boost cap in SH-2E!
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask | (1 << 10))
    set_scene(rpm=2200.0, map_kpa=190.0, vss=95.0, tps_deg=80.0, pedal=100.0, gear=6, v_eth=0.90, v_fp=3.50)
    call_2d(hdr["fn_maf"], d["maf"], 2.0)
    bst_lspi_kpa = call_3d(hdr["fn_boost"], d["boost"], 420.0, 2200.0) / 7.50061683
    check(bst_lspi_kpa < 160.0, f"{profile_name} LSPI Shield FAIL: 2200 RPM 6th gear boost={bst_lspi_kpa:.1f} kPa")

    # Restore conservative default mask in ROM before export!
    struct.pack_into(">I", emu.rom, ng_mask_addr, old_ng_mask)

    return {
        "profile": profile_name,
        "code_base": hex(prof["code_base"]),
        "cfg_base": hex(prof["cfg_base"]),
        "cfg_size": hdr["cfg_size"],
        "ng_cfg_addr": hex(hdr["ng_cfg_addr"]),
        "ng_cfg_size": hdr["ng_cfg_size"],
        "ram_start": hex(hdr["ram_start"]),
        "ram_end": hex(hdr["ram_end"]),
        "rtt_addr": hex(hdr["rtt_addr"]),
        "rtt_size": hdr["rtt_size"],
        "rtt_offsets": {
            "magic": 0, "active_mask": 4, "revision_counter": 8,
            "payload_crc32": 12, "commit_cmd": 16,
            "live_boost_trim_kpa": 20, "live_wgdc_trim_pct": 24,
            "live_timing_trim_deg": 28, "live_fuel_trim_mult": 32,
            "ve_table_pct": 36, "flex_spark_delta_deg": 1060,
        },
        "cfg_offsets": {
            "ve_table_pct": 172,
            "flex_spark_delta_deg": 1704,
            "flex_avcs_in_delta_deg": 2792,
            "flex_avcs_ex_delta_deg": 3048,
        },
        "can_mailbox_addr": hex(hdr["can_mailbox_addr"]),
        "can_mb_size": hdr["can_mb_size"],
        "nextgen_state_addr": hex(hdr["nextgen_state_addr"]),
        "ng_state_size": hdr["ng_state_size"],
        "telemetry_addr": hex(hdr["telemetry_addr"]),
        "telemetry_size": hdr["telemetry_size"],
        "blackbox_addr": hex(hdr["blackbox_addr"]),
        "blackbox_size": hdr["blackbox_size"],
        "hud_state_addr": hex(hdr["hud_state_addr"]),
        "hud_state_size": hdr["hud_state_size"],
        "physics_state_addr": hex(hdr["physics_state_addr"]),
        "physics_state_size": hdr["physics_state_size"],
        "fn_can_b8": hex(hdr["fn_can_b8"]),
        "fn_can_tx": hex(hdr["fn_can_tx"]),
        "fn_boot_init": hex(hdr["fn_boot_init"]),
        "fn_final_ipw_clamp": hex(hdr["fn_final_ipw_clamp"]),
        "hooks_patched": len(prof["hooks"]),
        "adversarial_emulation": "PASS",
    }


def main() -> int:
    built = {}
    layout = {"schema": "atlasmod.layout.v2.1", "abi_version": "0x00020100", "profiles": {}}

    # Stage 1: Build & adversarially emulate BOTH profiles in memory BEFORE writing ANY .bin file (M6!)
    for prof_name in ("AE5R100V", "AE5R200V"):
        rom, hdr = build_rom_in_memory(prof_name)
        info = run_adversarial_emulation(prof_name, rom, hdr)
        built[prof_name] = rom
        layout["profiles"][prof_name] = info
        print(f"[PASS] {prof_name} v2.1: RAM={info['ram_start']}..{info['ram_end']} "
              f"RTT={info['rtt_addr']} ({info['rtt_size']} B) CAN={info['can_mailbox_addr']} ({info['can_mb_size']} B) "
              f"ALL C1/C2/C3/C4/C5/H1/H3/H6/H9 SH-2E checks PASSED!")

    # Stage 2: Write target-generated layout JSON to BOTH firmware/build AND Java resources (H11!)
    layout_json = json.dumps(layout, indent=2) + "\n"
    (BUILD_DIR / "atlasmod_layout.json").write_text(layout_json, encoding="utf-8")
    java_res = REPO_ROOT / "java" / "src" / "main" / "resources" / "sti" / "atlasmod_layout.json"
    java_res.parent.mkdir(parents=True, exist_ok=True)
    java_res.write_text(layout_json, encoding="utf-8")

    # Stage 3: Write verified patched binaries ONLY AFTER every check passed!
    for prof_name, rom in built.items():
        out_bin = BUILD_DIR / f"{prof_name}_AtlasMod_v2.1_emulated.bin"
        out_bin.write_bytes(rom)
        print(f"Wrote verified emulated image: {out_bin} (SHA256={hashlib.sha256(rom).hexdigest()[:16]}...)")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
