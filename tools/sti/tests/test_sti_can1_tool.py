#!/usr/bin/env python3
import math
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import sti_can1_tool as sti


class StiCan1ToolTests(unittest.TestCase):
    def test_read_cal_id_and_dtcs_with_response_pending(self) -> None:
        bus = sti.SimulatedStiCanBus(
            cid="AE5R200V",
            confirmed_dtcs=(0x2008, 0x2257),
            pending_dtcs=(0x0413,),
            inject_response_pending=True,
        )
        client = sti.IsoTpClient(bus)
        cid = sti.read_calibration_id(client)
        self.assertEqual(cid, "AE5R200V")
        self.assertEqual(sti.read_dtcs(client, pending=False), ["P2008", "P2257"])
        self.assertEqual(sti.read_dtcs(client, pending=True), ["P0413"])

    def test_engine_off_pressures_and_nonzero_rpm_rejection(self) -> None:
        bus = sti.SimulatedStiCanBus(
            cid="AE5R100V",
            rpm=0.0,
            map_kpa=99.4,
            baro_kpa=99.0,
            sec_air_kpa=98.8,
            baro_eng_kpa=99.1,
        )
        client = sti.IsoTpClient(bus)
        cid = sti.read_calibration_id(client)
        sample = sti.read_engine_off_pressures(client, cid)
        self.assertEqual(sample.rpm, 0.0)
        self.assertEqual(sample.map_kpa, 99.0)
        self.assertEqual(sample.baro_kpa, 99.0)
        self.assertEqual(sample.sec_air_kpa, 99.0)
        self.assertAlmostEqual(sample.map_float_kpa, 99.4, places=1)
        self.assertAlmostEqual(sample.baro_eng_kpa, 99.1, places=1)

        bus.rpm = 750.0
        with self.assertRaisesRegex(sti.TransportError, "requires 0 RPM"):
            sti.read_engine_off_pressures(client, cid)

    def test_tgv_inputs_and_out_of_range_nan(self) -> None:
        bus = sti.SimulatedStiCanBus(cid="AE5R200V", tgv_l_v=3.46, tgv_r_v=2.82)
        client = sti.IsoTpClient(bus)
        cid = sti.read_calibration_id(client)
        s = sti.read_tgv_inputs(client, cid)
        self.assertAlmostEqual(s.left_d10_v, 3.46, places=2)
        self.assertAlmostEqual(s.right_d11_v, 2.82, places=2)
        self.assertAlmostEqual(s.s3_ethanol_pct, 74.0, places=1)
        self.assertAlmostEqual(s.s3_rail_kpa_abs, 501.3, places=1)

        bus.tgv_l_v = 0.20  # below 0.50 V valid span
        bus.tgv_r_v = 4.80  # above 4.50 V valid span
        s2 = sti.read_tgv_inputs(client, cid)
        self.assertTrue(math.isnan(s2.s3_ethanol_pct))
        self.assertTrue(math.isnan(s2.s3_rail_kpa_abs))

    def test_high_boost_uncapped_float_map_exceeds_255_kpa(self) -> None:
        bus = sti.SimulatedStiCanBus(cid="AE5R200V", rpm=6200.0, map_kpa=315.5, baro_kpa=99.0)
        client = sti.IsoTpClient(bus)
        cid = sti.read_calibration_id(client)
        row = sti.sample_log_row(client, cid, t0=0.0)
        self.assertEqual(row["rpm"], 6200.0)
        self.assertEqual(row["map_kpa_p7"], 255.0)  # 1-byte P7 saturates at 255
        self.assertAlmostEqual(row["map_kpa_uncapped"], 315.5, places=1)  # float 0xFFFF64B8 uncapped!
        self.assertAlmostEqual(row["boost_psi_rel"], (315.5 - 99.0) / sti.KPA_PER_PSI, places=1)

    def test_strict_readonly_policy_blocks_writes_and_clear_dtcs(self) -> None:
        bus = sti.SimulatedStiCanBus(cid="AE5R200V")
        client = sti.IsoTpClient(bus)
        sti.read_calibration_id(client)

        forbidden = [
            bytes([0x04]),                               # Mode 04 Clear DTCs
            bytes([0x10, 0x02]),                         # UDS Programming Session
            bytes([0x27, 0x01]),                         # Security Access
            bytes([0x34, 0x00, 0x44]),                   # Request Download
            bytes([0x36, 0x01, 0xAA]),                   # Transfer Data
            bytes([0xB8, 0x00, 0xFF, 0x64, 0xB8, 0x00]), # SSM2 Write Address
            bytes([0xA8, 0x00, 0xFF, 0x99, 0x99]),       # Unwhitelisted RAM read
            bytes([0xA8, 0x01, 0x00, 0x00, 0x0D]),       # Non-zero SSM2 pad byte
        ]
        for payload in forbidden:
            with self.assertRaises(sti.TransportError, msg=f"Should block {payload.hex()}"):
                client.transact(payload)

    def test_cli_demo_commands_and_csv_export(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tgv_csv = Path(td) / "tgv.csv"
            log_csv = Path(td) / "log.csv"
            self.assertEqual(sti.main(["--demo", "id"]), 0)
            self.assertEqual(sti.main(["--demo", "pressures", "--samples", "2", "--baro-kpa", "99.0"]), 0)
            self.assertEqual(sti.main(["--demo", "tgv", "--samples", "2", "--csv", str(tgv_csv)]), 0)
            self.assertEqual(sti.main(["--demo", "log", "--csv", str(log_csv), "--hz", "20", "--seconds", "0.15"]), 0)
            self.assertTrue(tgv_csv.exists() and len(tgv_csv.read_text().splitlines()) == 3)
            self.assertTrue(log_csv.exists() and len(log_csv.read_text().splitlines()) >= 2)


if __name__ == "__main__":
    unittest.main(verbosity=2)
