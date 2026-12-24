import os
import struct
import sys
import unittest
from pathlib import Path

TESTS_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(TESTS_DIR.parent))
sys.path.insert(0, str(TESTS_DIR))

import sti_sh7058_backup as bak
import sti_sh7058_flash as fl
from test_sti_sh7058_backup import MockSh7058EcuCan


class MockFlashableSh7058Ecu(MockSh7058EcuCan):
    """Extends MockSh7058EcuCan with exact FastECU ssmk_can_tp_sh7058 flash erase/buffer/commit semantics."""

    def __init__(self, rom_bytes: bytes, expected_kernel: bytes, vbatt: float = 13.2, rpm: float = 0.0) -> None:
        super().__init__(rom_bytes, expected_kernel)
        self.flash = bytearray(rom_bytes)
        self.vbatt = vbatt
        self.rpm = rpm
        self.flash_enabled = False
        self.ram_buf = bytearray(0x1000)
        self.ram_buf_base = 0

    def _handle_uds(self, p: bytes) -> None:
        if p[0] == 0x09 and len(p) >= 2 and p[1] == 0x04:
            self._enqueue_isotp(b"\x49\x04\x01" + self.rom[0x2004:0x200C])
            return
        if p[0] == 0xA8 and p[1] == 0x00:
            rpm_raw = int(round(self.rpm * 4.0))
            v_raw = int(round(self.vbatt / 0.08))
            self._enqueue_isotp(bytes([0xE8, (rpm_raw >> 8) & 0xFF, rpm_raw & 0xFF, v_raw & 0xFF]))
            return
        if p[0:2] == b"\xBE\xEF" and self.kernel_running:
            cmd = p[4]
            if cmd == bak.SUB_KERNEL_CRC:
                addr, length = struct.unpack_from(">II", p, 5)
                crc = bak.denso_crc32(bytes(self.flash[addr : addr + length]))
                self._enqueue_isotp(struct.pack(">HHBI", 0xBEEF, 5, cmd | 0x40, crc))
                return
            if cmd == fl.SUB_KERNEL_GET_MAX_MSG_SIZE:
                self._enqueue_isotp(struct.pack(">HHBI", 0xBEEF, 5, cmd | 0x40, 0x200))
                return
            if cmd == fl.SUB_KERNEL_GET_MAX_BLK_SIZE:
                self._enqueue_isotp(struct.pack(">HHBI", 0xBEEF, 5, cmd | 0x40, 0x1000))
                return
            if cmd == fl.SUB_KERNEL_FLASH_ENABLE:
                self.flash_enabled = True
                self._enqueue_isotp(struct.pack(">HHB", 0xBEEF, 1, cmd | 0x40))
                return
            if cmd == fl.SUB_KERNEL_FLASH_DISABLE:
                self.flash_enabled = False
                self._enqueue_isotp(struct.pack(">HHB", 0xBEEF, 1, cmd | 0x40))
                return
            if cmd == fl.SUB_KERNEL_PROG_VOLT:
                self._enqueue_isotp(struct.pack(">HHBH", 0xBEEF, 3, cmd | 0x40, int(round(self.vbatt * 50.0))))
                return
            if cmd == fl.SUB_KERNEL_BLANK_PAGE:
                bstart = struct.unpack_from(">I", p, 5)[0]
                if self.flash_enabled:
                    for s, ln in fl.SH7058_FBLOCKS:
                        if s == bstart:
                            self.flash[s : s + ln] = b"\xFF" * ln
                            break
                self._enqueue_isotp(struct.pack(">HHB", 0xBEEF, 1, cmd | 0x40))
                return
            if cmd == fl.SUB_KERNEL_WRITE_FLASH_BUFFER:
                addr = struct.unpack_from(">I", p, 5)[0]
                data = p[9:]
                page_base = addr & ~0xFFF
                if page_base != self.ram_buf_base:
                    self.ram_buf = bytearray(0x1000)
                    self.ram_buf_base = page_base
                off = addr - page_base
                self.ram_buf[off : off + len(data)] = data
                self._enqueue_isotp(struct.pack(">HHB", 0xBEEF, 1, cmd | 0x40))
                return
            if cmd in (fl.SUB_KERNEL_VALIDATE_FLASH_BUFFER, fl.SUB_KERNEL_COMMIT_FLASH_BUFFER):
                page_start, page_len, expected_crc = struct.unpack_from(">IHI", p, 5)
                assert page_start == self.ram_buf_base and page_len == 0x1000
                actual_crc = bak.denso_crc32(bytes(self.ram_buf))
                assert actual_crc == expected_crc, f"Buffer CRC mismatch: 0x{actual_crc:08X} != 0x{expected_crc:08X}"
                if cmd == fl.SUB_KERNEL_COMMIT_FLASH_BUFFER:
                    assert self.flash_enabled
                    self.flash[page_start : page_start + page_len] = self.ram_buf
                self._enqueue_isotp(struct.pack(">HHB", 0xBEEF, 1, (cmd + 0x40) & 0xFF))
                return
        super()._handle_uds(p)


class Sh7058FlashTests(unittest.TestCase):
    def setUp(self) -> None:
        stock_env = os.environ.get("STI_STOCK_BACKUP_BIN", "")
        target_env = os.environ.get("STI_TARGET_BIN", "")
        kernels_env = os.environ.get("FASTECU_KERNELS_DIR", "")
        if not stock_env or not target_env or not kernels_env:
            self.skipTest(
                "Set STI_STOCK_BACKUP_BIN, STI_TARGET_BIN, and FASTECU_KERNELS_DIR to run flash tests"
            )
        stock_path = Path(stock_env)
        target_path = Path(target_env)
        kernel_path = Path(kernels_env) / "ssmk_can_tp_sh7058.bin"
        if not (stock_path.is_file() and target_path.is_file() and kernel_path.is_file()):
            self.skipTest("Missing flash test fixture(s)")
        self.stock = stock_path.read_bytes()
        self.target = target_path.read_bytes()
        self.kernel = kernel_path.read_bytes()

    def test_test_write_touches_zero_flash_and_real_write_matches_100pct(self) -> None:
        ecu = MockFlashableSh7058Ecu(self.stock, self.kernel, vbatt=13.2, rpm=0.0)
        link = fl.FlashIsoTpLink(ecu)

        # 1. Dry-run test-write must NOT alter a single flash byte!
        r_test = fl.flash_rom(link, self.kernel, self.target, self.stock, test_write=True, log_cb=lambda s: None)
        self.assertTrue(r_test["verified_ok"])
        self.assertGreater(len(r_test["changed_blocks"]), 0)
        self.assertNotIn(0, r_test["changed_blocks"])
        self.assertNotIn(1, r_test["changed_blocks"])
        self.assertEqual(bytes(ecu.flash), self.stock)

        # 2. Real flash write must produce bit-for-bit identical 1 MiB image with 0 diff blocks!
        r_real = fl.flash_rom(link, self.kernel, self.target, self.stock, test_write=False, log_cb=lambda s: None)
        self.assertTrue(r_real["verified_ok"])
        self.assertEqual(r_real["post_diff_blocks"], 0)
        self.assertEqual(bytes(ecu.flash), self.target)

    def test_safety_interlocks_block_low_battery_running_engine_and_bootloader_edit(self) -> None:
        # Low battery (<12.2 V) blocked
        ecu_low = MockFlashableSh7058Ecu(self.stock, self.kernel, vbatt=11.84, rpm=0.0)
        with self.assertRaises(RuntimeError):
            fl.flash_rom(fl.FlashIsoTpLink(ecu_low), self.kernel, self.target, self.stock, test_write=True, log_cb=lambda s: None)

        # Running engine blocked
        ecu_run = MockFlashableSh7058Ecu(self.stock, self.kernel, vbatt=13.8, rpm=950.0)
        with self.assertRaises(RuntimeError):
            fl.flash_rom(fl.FlashIsoTpLink(ecu_run), self.kernel, self.target, self.stock, test_write=True, log_cb=lambda s: None)

        # Bootloader modification blocked (0x0000..0x1FFF)
        bad_boot = bytearray(self.target)
        bad_boot[0x100] ^= 0xFF
        ecu_ok = MockFlashableSh7058Ecu(self.stock, self.kernel, vbatt=13.2, rpm=0.0)
        with self.assertRaises(PermissionError):
            fl.flash_rom(fl.FlashIsoTpLink(ecu_ok), self.kernel, bytes(bad_boot), self.stock, test_write=True, log_cb=lambda s: None)


if __name__ == "__main__":
    unittest.main()
