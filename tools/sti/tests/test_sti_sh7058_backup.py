import hashlib
import os
import struct
import sys
import unittest
from collections import deque
from pathlib import Path
from typing import Optional, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import sti_sh7058_backup as bak


class MockSh7058EcuCan(bak.RawCanBackend):
    """Full ISO-TP mock Subaru SH7058s CAN bootloader + ssmk_can_sh7058 RAM kernel."""

    def __init__(self, rom_bytes: bytes, expected_kernel: bytes) -> None:
        self.rom = rom_bytes
        self.expected_kernel = expected_kernel
        self.rx_q: deque[Tuple[int, bytes]] = deque()
        self.tx_buf = bytearray()
        self.tx_expected = 0
        self.session = 0x01
        self.unlocked = False
        self.seed = b"\x12\x34\x56\x78"
        self.kernel_buf = bytearray()
        self.kernel_len = 0
        self.kernel_running = False

    def _enqueue_isotp(self, payload: bytes) -> None:
        n = len(payload)
        if n <= 7:
            self.rx_q.append((bak.RX_ID, bytes([n]) + payload))
            return
        self.rx_q.append((bak.RX_ID, bytes([0x10 | ((n >> 8) & 0x0F), n & 0xFF]) + payload[:6]))
        self._pending_cf = payload[6:]
        self._pending_seq = 1

    def send(self, can_id: int, data: bytes) -> None:
        assert can_id == bak.TX_ID
        pci = data[0] & 0xF0
        if pci == 0x30:  # Flow Control from host -> emit all pending CFs
            off = 0
            seq = self._pending_seq
            while off < len(self._pending_cf):
                chunk = self._pending_cf[off : off + 7]
                self.rx_q.append((bak.RX_ID, bytes([0x20 | (seq & 0x0F)]) + chunk))
                off += 7
                seq = (seq + 1) & 0x0F
            self._pending_cf = b""
            return
        if pci == 0x00:
            ln = data[0] & 0x0F
            self._handle_uds(data[1 : 1 + ln])
        elif pci == 0x10:
            self.tx_expected = ((data[0] & 0x0F) << 8) | data[1]
            self.tx_buf = bytearray(data[2:8])
            self.rx_q.append((bak.RX_ID, bytes([0x30, 0x00, 0x00, 0, 0, 0, 0, 0])))
        elif pci == 0x20:
            self.tx_buf.extend(data[1:8])
            if len(self.tx_buf) >= self.tx_expected:
                msg = bytes(self.tx_buf[: self.tx_expected])
                self.tx_buf.clear()
                self.tx_expected = 0
                self._handle_uds(msg)

    def recv(self, timeout_s: float) -> Optional[Tuple[int, bytes]]:
        if self.rx_q:
            return self.rx_q.popleft()
        return None

    def _handle_uds(self, p: bytes) -> None:
        if p[0:2] == b"\xBE\xEF":
            if not self.kernel_running:
                return  # Silent until kernel started!
            cmd = p[4]
            if cmd == bak.SUB_KERNEL_ID:
                self._enqueue_isotp(b"\xBE\xEF\x00\x09\x41SH7058CN")
            elif cmd == bak.SUB_KERNEL_READ_AREA:
                addr, length = struct.unpack_from(">IH", p, 5)
                self._enqueue_isotp(struct.pack(">HHB", 0xBEEF, length + 1, cmd | 0x40) + self.rom[addr : addr + length])
            elif cmd == bak.SUB_KERNEL_CRC:
                addr, length = struct.unpack_from(">II", p, 5)
                crc = bak.denso_crc32(self.rom[addr : addr + length])
                self._enqueue_isotp(struct.pack(">HHBI", 0xBEEF, 5, cmd | 0x40, crc))
            return

        sid = p[0]
        if sid == 0xAA:
            self._enqueue_isotp(b"\xEA\x00\x00\x00\x8B\x12\x78\x71\x07")
        elif sid == 0x09 and p[1] == 0x02:
            self._enqueue_isotp(b"\x49\x02\x01JF1VA2M69F9800001")
        elif sid == 0x09 and p[1] == 0x04:
            self._enqueue_isotp(b"\x49\x04\x01AE5R200V")
        elif sid == 0x09 and p[1] == 0x06:
            self._enqueue_isotp(b"\x49\x06\x01DEADBEEF")
        elif sid == 0x10:
            self.session = p[1]
            self._enqueue_isotp(bytes([0x50, p[1]]))
        elif sid == 0x27 and p[1] == 0x01:
            self._enqueue_isotp(b"\x67\x01" + self.seed)
        elif sid == 0x27 and p[1] == 0x02:
            assert p[2:6] == bak.calculate_seed_key(self.seed)
            self.unlocked = True
            self._enqueue_isotp(b"\x67\x02")
        elif sid == 0x34:
            assert self.unlocked and self.session in (0x02, 0x42)
            self.kernel_len = (p[6] << 16) | (p[7] << 8) | p[8]
            self.kernel_buf = bytearray()
            self._enqueue_isotp(b"\x74\x20")
        elif sid == 0xB6:
            self.kernel_buf.extend(p[4:])
            self._enqueue_isotp(b"\xF6")
        elif sid == 0x37:
            assert len(self.kernel_buf) == self.kernel_len
            dec = bak.decrypt_kernel_payload(bytes(self.kernel_buf))
            # Verify Denso 0x5AA5A55A kernel checksum!
            s = sum(struct.unpack(f">{len(dec)//4}I", dec)) & 0xFFFFFFFF
            assert s == bak.CHECKSUM_TARGET, f"Kernel checksum failed: 0x{s:08X}"
            assert dec[: len(self.expected_kernel)] == self.expected_kernel
            self._enqueue_isotp(b"\x77")
        elif sid == 0x31:
            self.kernel_running = True
            self._enqueue_isotp(b"\x71\x01\x02\x02\x02")


class Sh7058BackupTests(unittest.TestCase):
    def test_full_1mib_readonly_dump_with_real_kernel_and_ae5r200v(self) -> None:
        roms_env = os.environ.get("STI_ROM_DIR", "")
        kernels_env = os.environ.get("FASTECU_KERNELS_DIR", "")
        if not roms_env or not kernels_env:
            self.skipTest("Set STI_ROM_DIR and FASTECU_KERNELS_DIR to run full ROM dump test")
        rom_path = Path(roms_env) / "AE5R200V.hex"
        kern_path = Path(kernels_env) / "ssmk_can_sh7058.bin"
        if not rom_path.is_file() or not kern_path.is_file():
            self.skipTest(f"Missing fixture(s): {rom_path} or {kern_path}")
        stock_rom = rom_path.read_bytes()
        kernel = kern_path.read_bytes()

        mock = MockSh7058EcuCan(stock_rom, kernel)
        link = bak.IsoTpLink(mock)
        dumped, meta = bak.read_stock_rom(link, kernel)

        self.assertEqual(len(dumped), 0x100000)
        self.assertEqual(dumped, stock_rom)
        self.assertTrue(meta["kernel_crc_verified"])
        self.assertTrue(meta["checksums_valid"])
        self.assertEqual(meta["checksums_summary"], "12/12")
        self.assertEqual(meta["rom_cal_id"], "AE5R200V")
        self.assertEqual(meta["sha256"], hashlib.sha256(stock_rom).hexdigest())

    def test_readonly_firewall_blocks_flash_write_cmds(self) -> None:
        mock = MockSh7058EcuCan(bytes(0x100000), b"\x00" * 16)
        link = bak.IsoTpLink(mock)
        for bad_cmd in bak.FORBIDDEN_KERNEL_CMDS:
            with self.assertRaises(PermissionError):
                link.transact(bak.kernel_cmd(bad_cmd, b"\x00\x00"))


if __name__ == "__main__":
    unittest.main()
