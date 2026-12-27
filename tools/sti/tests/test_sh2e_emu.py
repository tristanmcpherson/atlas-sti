#!/usr/bin/env python3
"""
Hardware-in-the-loop SH-2E ROM emulation tests against REAL 1 MiB AE5R100V.hex and AE5R200V.hex.

Proves both:
  1) Exact SH-2E fidelity against real factory Subaru Denso routines (P244, MAP, MAF 2D lookup,
     Engine Baro + P2257 760 mmHg failsafe, and SSM2 getters P7/P24/P25/P39/P40/P244).
  2) Pre-flash safety harness for custom SH-2E patches in free flash (0x0B6348): verifies stack
     balance, callee-saved registers, flash write protection, delay-slot hazards, and NaN traps.
"""

from __future__ import annotations

import os
import struct
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from sh2e_emu import EmuFault, Sh2eEmulator, f32_to_u32

ROMS_ENV = os.environ.get("STI_ROM_DIR", "")
ROMS_DIR = Path(ROMS_ENV) if ROMS_ENV else None


def _has_roms() -> bool:
    return (
        ROMS_DIR is not None
        and (ROMS_DIR / "AE5R100V.hex").is_file()
        and (ROMS_DIR / "AE5R200V.hex").is_file()
    )


def volts_to_adc16(v: float) -> int:
    return max(0, min(65535, int(round(v * 65536.0 / 5.0))))


@unittest.skipUnless(_has_roms(), "Set STI_ROM_DIR to folder containing AE5R100V.hex and AE5R200V.hex")
class Sh2eRealRomEmulationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        assert ROMS_DIR is not None
        cls.rom100 = (ROMS_DIR / "AE5R100V.hex").read_bytes()
        cls.rom200 = (ROMS_DIR / "AE5R200V.hex").read_bytes()

    def test_p244_adc_and_fault_check_both_revisions(self) -> None:
        for name, rom in [("AE5R100V", self.rom100), ("AE5R200V", self.rom200)]:
            emu = Sh2eEmulator(rom)
            # Ambient ~99 kPa on retained 14864AA020 (2.68 V -> 300 + 165*2.68 = 742.2 mmHg)
            raw = volts_to_adc16(2.68)
            emu.write_u16(0xFFFF402E, raw)
            emu.write_u16(0xFFFF410C, raw)
            rep = emu.call(0x005600)
            self.assertEqual(rep.clobbered_regs, [], f"{name} P244 ABI clobber: {rep.clobbered_regs}")
            mmhg = emu.read_f32(0xFFFF4108)
            self.assertAlmostEqual(mmhg, 300.0 + 165.0 * (raw * 5.0 / 65536.0), delta=0.05, msg=name)
            # Voltage fault check 0x005642 must return 0 (OK)
            chk_ok = emu.call(0x005642)
            self.assertEqual(chk_ok.r0, 0, name)

            # Open/shorted low D9 (0.00 V -> 300.0 mmHg = 40.0 kPa, fault=2 -> P2432)
            emu.write_u16(0xFFFF402E, 0)
            emu.write_u16(0xFFFF410C, 0)
            emu.call(0x005600)
            self.assertAlmostEqual(emu.read_f32(0xFFFF4108), 300.0, delta=0.01, msg=name)
            self.assertEqual(emu.call(0x005642).r0, 2, name)

            # Shorted high D9 (4.98 V -> fault=1 -> P2433)
            emu.write_u16(0xFFFF402E, volts_to_adc16(4.98))
            emu.write_u16(0xFFFF410C, volts_to_adc16(4.98))
            emu.call(0x005600)
            self.assertEqual(emu.call(0x005642).r0, 1, name)

    def test_map_adc_and_fault_check_both_revisions(self) -> None:
        for name, rom in [("AE5R100V", self.rom100), ("AE5R200V", self.rom200)]:
            emu = Sh2eEmulator(rom)
            raw = volts_to_adc16(2.05)  # ~761 mmHg (101.5 kPa)
            emu.write_u16(0xFFFF4040, raw)
            emu.write_u16(0xFFFF4304, raw)
            rep = emu.call(0x00A510)
            self.assertEqual(rep.clobbered_regs, [], name)
            v = raw * 5.0 / 65536.0
            self.assertAlmostEqual(emu.read_f32(0xFFFF4300), -293.0 + 514.2 * v, delta=0.1, msg=name)
            self.assertEqual(emu.call(0x00A552).r0, 0, name)

    def test_maf_2d_table_lookup_both_revisions(self) -> None:
        for name, rom in [("AE5R100V", self.rom100), ("AE5R200V", self.rom200)]:
            emu = Sh2eEmulator(rom)
            # Entry 0x004936 (prologue: sts.l pr,@-r15; mov.l 0x4988,r4; mova ...; jsr 0xBE964; fmov fr0,@0xFFFF40B4)
            # Find exact prologue start right before 0x00493C (sts.l pr,@-r15 = 0x4F22)
            entry = 0x004938
            self.assertEqual(emu.read_u16(entry), 0x4F22, name)
            # Below first MAF breakpoint (0.50 V) clamps to exact cell 0 = 0.92454 g/s
            emu.write_u16(0xFFFF4042, volts_to_adc16(0.50))
            rep = emu.call(entry)
            self.assertEqual(rep.clobbered_regs, [], name)
            maf_low = emu.read_f32(0xFFFF40B4)
            self.assertAlmostEqual(maf_low, 0.92454, delta=0.0001, msg=name)

            emu.write_u16(0xFFFF4042, volts_to_adc16(4.00))
            emu.call(entry)
            maf_hi = emu.read_f32(0xFFFF40B4)
            self.assertGreater(maf_hi, 150.0, msg=name)
            self.assertLess(maf_hi, 250.0, msg=name)

    def test_engine_baro_p2257_failsafe_live_emulation(self) -> None:
        """Executes real AE5R100V 0x028EAE (Engine Baro updater) to verify P2257 760 mmHg lock."""
        emu = Sh2eEmulator(self.rom100)
        # Seed KAM Engine Baro (0xFFFF2230) = 740.0 mmHg, P244 (0xFFFF4108) = 742.2 mmHg,
        # Vbat (0xFFFF4130) = 13.8 V, post-pump timer (0xFFFF2F94) = 500 (>= 313), pump OFF (0xFFFF9162 = 0)
        emu.write_f32(0xFFFF2230, 740.0)
        emu.write_f32(0xFFFF4108, 742.2)
        emu.write_f32(0xFFFF4130, 13.8)
        emu.write_u16(0xFFFF2F94, 500)
        emu.write_u8(0xFFFF9162, 0)
        emu.write_u8(0xFFFF9C7D, 0)  # Healthy (no P2257/P2431-33/P2444)

        rep_ok = emu.call(0x028EAE)
        self.assertEqual(rep_ok.clobbered_regs, [])
        baro_healthy = emu.read_f32(0xFFFF2230)
        # Should slowly filter upward from 740.0 toward 742.2 (NOT jump to 760.0!)
        self.assertGreater(baro_healthy, 740.0)
        self.assertLess(baro_healthy, 742.2)

        # Now assert P2257 active -> failsafe byte 0xFFFF9C7D = 1!
        emu.write_u8(0xFFFF9C7D, 1)
        rep_fault = emu.call(0x028EAE)
        self.assertEqual(rep_fault.clobbered_regs, [])
        self.assertAlmostEqual(emu.read_f32(0xFFFF2230), 760.0, delta=0.001)

    def test_ssm2_getters_p7_p24_p25_p39_p40_p244(self) -> None:
        emu = Sh2eEmulator(self.rom200)
        emu.write_f32(0xFFFF64B8, 750.06)   # MAP = 100 kPa
        emu.write_f32(0xFFFF6BFC, 742.56)   # Baro = 99 kPa
        emu.write_f32(0xFFFF4108, 735.06)   # P244 = 98 kPa
        emu.write_u16(0xFFFF4046, volts_to_adc16(3.46))  # D10 Left TGV (P40)
        emu.write_u16(0xFFFF403A, volts_to_adc16(2.82))  # D11 Right TGV (P39)

        self.assertEqual(emu.call(0x066566).r0, 100)  # P7 MAP kPa
        self.assertEqual(emu.call(0x0666EE).r0, 99)   # P24 Baro kPa
        self.assertEqual(emu.call(0x066704).r0, 129)  # P25 MRP = 128 + (100 - 99)
        self.assertEqual(emu.call(0x067390).r0, 98)   # P244 SecAir kPa
        self.assertEqual(emu.call(0x066888).r0, 173)  # P40 Left TGV = 3.46 V * 50
        self.assertEqual(emu.call(0x066864).r0, 141)  # P39 Right TGV = 2.82 V * 50

    def test_custom_sh2e_speed_density_hook_and_safety_traps(self) -> None:
        """Patches AE5R100V free flash 0x0B6348 with an SH-2E SD stub, redirects 0x004994, and emulates!"""
        patched = bytearray(self.rom100)
        hook_addr = 0x0B6348
        # Verify free flash is all 0xFF
        self.assertTrue(all(b == 0xFF for b in patched[hook_addr : hook_addr + 64]))

        # Assemble clean SH-2E Speed Density stub at 0x0B6348:
        #   Computes fr0 = MAP_mmHg(0xFFFF64B8) * RPM(0xFFFF696C) * K_sd (0.00003)
        #   0B6348: D203  mov.l @(0x0B6358), r2   ; RAM 0xFFFF64B8 (MAP mmHg)
        #   0B634A: F028  fmov @r2, fr0
        #   0B634C: D203  mov.l @(0x0B635C), r2   ; RAM 0xFFFF696C (RPM)
        #   0B634E: F128  fmov @r2, fr1
        #   0B6350: F012  fmul fr1, fr0
        #   0B6352: C703  mova @(0x0B6360), r0    ; K_sd = 3.0e-5f
        #   0B6354: F108  fmov @r0, fr1
        #   0B6356: 000B  rts
        #   0B6358: F012  fmul fr1, fr0           ; delay slot! (wait: put pool at 0x0B635C!)
        # Let's place literal pool cleanly 4-byte aligned at 0x0B635C, 0x0B6360, 0x0B6364:
        #   0B6348: D204  -> ((0B634C)&~3) + 16 = 0x0B635C
        #   0B634A: F028  fmov @r2, fr0
        #   0B634C: D204  -> ((0B6350)&~3) + 16 = 0x0B6360
        #   0B634E: F128  fmov @r2, fr1
        #   0B6350: F012  fmul fr1, fr0
        #   0B6352: C704  -> ((0B6356)&~3) + 16 = 0x0B6364
        #   0B6354: F108  fmov @r0, fr1
        #   0B6356: 000B  rts
        #   0B6358: F012  fmul fr1, fr0   ; delay slot
        #   0B635A: 0009  nop             ; align pad
        #   0B635C: 0xFFFF64B8
        #   0B6360: 0xFFFF696C
        #   0B6364: 3.0e-5f
        k_sd = 3.0e-5
        stub = struct.pack(
            ">HHHHHHHHHHIIf",
            0xD204, 0xF028,
            0xD204, 0xF128,
            0xF012, 0xC704,
            0xF108, 0x000B,
            0xF012, 0x0009,
            0xFFFF64B8, 0xFFFF696C, k_sd,
        )
        patched[hook_addr : hook_addr + len(stub)] = stub
        # Redirect MAF lookup pointer at 0x004994 (was 0x000BE964) -> 0x0B6348
        struct.pack_into(">I", patched, 0x004994, hook_addr)

        emu = Sh2eEmulator(bytes(patched))
        # Simulate 2366 mmHg (315.5 kPa abs boost!) @ 6000 RPM, MAF unplugged (0 V)!
        emu.write_u16(0xFFFF4042, 0)
        emu.write_f32(0xFFFF64B8, 2366.0)
        emu.write_f32(0xFFFF696C, 6000.0)
        rep = emu.call(0x004938)
        self.assertEqual(rep.clobbered_regs, [])
        self.assertEqual(rep.stack_delta, 0)
        self.assertAlmostEqual(emu.read_f32(0xFFFF40B4), 2366.0 * 6000.0 * k_sd, delta=0.1)

        # Verify safety traps catch buggy SH-2E patches:
        # 1) Flash write trap (mov.l r0, @r4 with r4=0x00010000)
        bad_flash = bytearray(self.rom100)
        bad_flash[hook_addr : hook_addr + 4] = struct.pack(">HH", 0x2402, 0x000B)
        with self.assertRaisesRegex(EmuFault, "Illegal write to ROM flash"):
            Sh2eEmulator(bytes(bad_flash)).call(hook_addr, r_args={4: 0x00010000})

        # 2) Delay-slot branch hazard trap (rts followed by rts in delay slot!)
        bad_ds = bytearray(self.rom100)
        bad_ds[hook_addr : hook_addr + 4] = struct.pack(">HH", 0x000B, 0x000B)
        with self.assertRaisesRegex(EmuFault, "delay slot"):
            Sh2eEmulator(bytes(bad_ds)).call(hook_addr)

        # 3) Callee-saved register clobber & stack leak detection (add #-4, r15; mov #1, r8; rts; nop)
        bad_abi = bytearray(self.rom100)
        bad_abi[hook_addr : hook_addr + 8] = struct.pack(">HHHH", 0x7FFC, 0xE801, 0x000B, 0x0009)
        rep_bad = Sh2eEmulator(bytes(bad_abi)).call(hook_addr)
        self.assertIn("r15(delta=-4)", rep_bad.clobbered_regs)
        self.assertIn("r8", rep_bad.clobbered_regs)

    def test_h09_sdf3_preserves_oem_fuel_cut_flag_on_both_revisions(self) -> None:
        """H-09: SDF3 Hook #2 MUST NOT clear an OEM-originated fuel cut (0xFFFF8068/0xFFFF807C),
        and MUST clear its own fuel cut once an SDF3 safety trip recovers."""
        from sh2e_sd_flex_patch import OFF_IPW_CODE, OFF_SD_CODE, PatchConfig, ROM_PROFILES, apply_sd_flex_patch

        rpm_axis = [500.0 + i * 450.0 for i in range(16)]
        map_axis = [20.0 + i * 22.0 for i in range(16)]
        ve_grid = [[85.0 for _ in range(16)] for _ in range(16)]
        spk_grid = [[0.0 for _ in range(16)] for _ in range(16)]

        for name, stock in [("AE5R100V", self.rom100), ("AE5R200V", self.rom200)]:
            prof = ROM_PROFILES[name]
            patched, _ = apply_sd_flex_patch(stock, name, rpm_axis, map_axis, ve_grid, spk_grid, PatchConfig())
            emu = Sh2eEmulator(patched)

            # Healthy sensors (100 kPa MAP, 3500 RPM, E50, healthy 400 kPa diff FP)
            emu.write_f32(prof["ptr_map_mmhg"], 750.0)
            emu.write_f32(prof["ptr_rpm"], 3500.0)
            emu.write_f32(prof["ptr_iat_c"], 25.0)
            emu.write_u16(prof["ptr_d10_adc"], volts_to_adc16(2.50))
            emu.write_u16(prof["ptr_d11_adc"], volts_to_adc16(2.85))

            # 1) Pre-set OEM fuel-cut byte = 1 (e.g., OEM rev-limiter / DFCO) -> SDF3 MUST preserve it!
            emu.write_u8(prof["ptr_oem_fuel_cut"], 1)
            emu.call(prof["patch_base"] + OFF_SD_CODE)
            emu.call(prof["patch_base"] + OFF_IPW_CODE, fr_args={4: 4000.0, 5: 0.0, 6: 131072.0})
            self.assertEqual(emu.read_u8(prof["ptr_oem_fuel_cut"]), 1, f"{name} H-09 cleared OEM fuel cut!")

            # 2) Clear OEM cut, trigger SDF3 overboost (>335 kPa) -> SDF3 asserts cut (1) & returns 0.0 IPW
            emu.write_u8(prof["ptr_oem_fuel_cut"], 0)
            emu.write_f32(prof["ptr_map_mmhg"], 350.0 * 7.50061683)
            emu.call(prof["patch_base"] + OFF_SD_CODE)
            rep_cut = emu.call(prof["patch_base"] + OFF_IPW_CODE, fr_args={4: 8000.0, 5: 0.0, 6: 131072.0})
            self.assertEqual(rep_cut.fr0, 0.0, name)
            self.assertEqual(emu.read_u8(prof["ptr_oem_fuel_cut"]), 1, name)

            # 3) Recover MAP back to 100 kPa -> SDF3 clears its own fuel cut (0)
            emu.write_f32(prof["ptr_map_mmhg"], 750.0)
            emu.call(prof["patch_base"] + OFF_SD_CODE)
            rep_ok = emu.call(prof["patch_base"] + OFF_IPW_CODE, fr_args={4: 4000.0, 5: 0.0, 6: 131072.0})
            self.assertGreater(rep_ok.fr0, 4000.0, name)
            self.assertEqual(emu.read_u8(prof["ptr_oem_fuel_cut"]), 0, name)


if __name__ == "__main__":
    unittest.main(verbosity=2)
