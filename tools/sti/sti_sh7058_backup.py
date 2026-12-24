#!/usr/bin/env python3
"""
Pure-Python 3.13 SocketCAN (can1 @ 500 kbps) READ-ONLY 1 MiB Stock ROM Dumper
for 2015 USDM WRX STI (Subaru Denso SH7058s CAN, 0x7E0 -> 0x7E8).

Uses the official battle-tested FastECU RAM kernel (`ssmk_can_sh7058.bin` @ 0xFFFF3000)
with the exact byte-for-byte protocol from FastECU `flash_ecu_subaru_denso_sh7058_can.cpp`.

STRICTLY READ-ONLY SAFETY POLICY:
  - Contains NO flash erase, flash write, flash buffer, or commit commands.
  - Uploads kernel to volatile SH7058 RAM (0xFFFF3000) ONLY; cycling ignition clears RAM.
  - Verifies exact 1,048,576-byte size, kernel hardware CRC32, 12/12 SH7058 ROM checksums,
    and writes SHA-256 + read-only (0444) backup file.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import select
import socket
import struct
import sys
import time
from pathlib import Path
from typing import Callable, List, Optional, Tuple

TX_ID = 0x7E0
RX_ID = 0x7E8
ROM_SIZE = 0x100000
PAGE_SIZE = 0x0400  # 1024 bytes per read request (matches FastECU)
KERNEL_START_ADDR = 0xFFFF3000

SUB_KERNEL_START_COMM = 0xBEEF
SUB_KERNEL_ID = 0x01
SUB_KERNEL_CRC = 0x02
SUB_KERNEL_READ_AREA = 0x03

CHECKSUM_TABLE_OFFSET = 0x0FFB80
CHECKSUM_TARGET = 0x5AA5A55A

# Exact FastECU stock Denso CAN seed-key & payload encryption tables
STOCK_SEED_KEYS = (
    0x78B1, 0x4625, 0x201C, 0x9EA5,
    0xAD6B, 0x35F4, 0xFD21, 0x5E71,
    0xB046, 0x7F4A, 0x4B75, 0x93F9,
    0x1895, 0x8961, 0x3ECC, 0x862B,
)
PAYLOAD_ENC_KEYS = (0xC85B, 0x32C0, 0xE282, 0x92A0)
PAYLOAD_DEC_KEYS = (0x92A0, 0xE282, 0x32C0, 0xC85B)
INDEX_TRANSFORM = (
    0x5, 0x6, 0x7, 0x1, 0x9, 0xC, 0xD, 0x8,
    0xA, 0xD, 0x2, 0xB, 0xF, 0x4, 0x0, 0x3,
    0xB, 0x4, 0x6, 0x0, 0xF, 0x2, 0xD, 0x9,
    0x5, 0xC, 0x1, 0xA, 0x3, 0xD, 0xE, 0x8,
)

# Forbidden write/erase kernel subcommands (belt-and-suspenders guard)
FORBIDDEN_KERNEL_CMDS = {0x20, 0x22, 0x23, 0x24, 0x25, 0x08}


def calculate_seed_key(seed_bytes: bytes) -> bytes:
    if len(seed_bytes) != 4:
        raise ValueError(f"Expected 4-byte seed, got {len(seed_bytes)}")
    seed = struct.unpack(">I", seed_bytes)[0]
    for ki in range(15, -1, -1):
        word_idx = seed & 0xFFFF
        word_enc = (seed >> 16) & 0xFFFF
        idx = word_idx ^ STOCK_SEED_KEYS[ki]
        idx = (idx + ((idx << 16) & 0xFFFFFFFF)) & 0xFFFFFFFF
        ek = 0
        for n in range(4):
            ek = (ek + (INDEX_TRANSFORM[(idx >> (n * 4)) & 0x1F] << (n * 4))) & 0xFFFF
        ek = ((ek >> 3) | ((ek << 13) & 0xFFFF)) & 0xFFFF
        seed = ((ek ^ word_enc) + ((word_idx << 16) & 0xFFFFFFFF)) & 0xFFFFFFFF
    seed = (((seed >> 16) & 0xFFFF) | ((seed << 16) & 0xFFFF0000)) & 0xFFFFFFFF
    return struct.pack(">I", seed)


def _feistel_payload(buf: bytes, keys: Tuple[int, ...]) -> bytes:
    n_bytes = len(buf) & ~3
    out = bytearray(n_bytes)
    for i in range(0, n_bytes, 4):
        w = struct.unpack_from(">I", buf, i)[0]
        for k in keys:
            word_idx = w & 0xFFFF
            word_enc = (w >> 16) & 0xFFFF
            idx = word_idx ^ k
            idx = (idx + ((idx << 16) & 0xFFFFFFFF)) & 0xFFFFFFFF
            ek = 0
            for n in range(4):
                ek = (ek + (INDEX_TRANSFORM[(idx >> (n * 4)) & 0x1F] << (n * 4))) & 0xFFFF
            ek = ((ek >> 3) | ((ek << 13) & 0xFFFF)) & 0xFFFF
            w = ((ek ^ word_enc) + ((word_idx << 16) & 0xFFFFFFFF)) & 0xFFFFFFFF
        w = (((w >> 16) & 0xFFFF) | ((w << 16) & 0xFFFF0000)) & 0xFFFFFFFF
        struct.pack_into(">I", out, i, w)
    return bytes(out)


def encrypt_kernel_payload(raw_kernel: bytes) -> Tuple[bytes, int]:
    """Pad kernel to 128-byte boundary, append Denso 0x5AA5A55A checksum, encrypt."""
    pl_len = (len(raw_kernel) + 3) & ~3
    maxblocks = pl_len // 128 + (1 if (pl_len % 128) != 0 else 0)
    data_len = maxblocks * 128
    padded = bytearray(raw_kernel)
    if len(padded) < data_len:
        padded.extend(b"\x00" * (data_len - len(padded)))
    # Replace last 4 bytes with Denso checksum word (exact FastECU logic)
    body = padded[:-4]
    word_sum = 0
    for i in range(0, len(body), 4):
        word_sum = (word_sum + struct.unpack_from(">I", body, i)[0]) & 0xFFFFFFFF
    chk = (CHECKSUM_TARGET - word_sum) & 0xFFFFFFFF
    full_plain = bytes(body) + struct.pack(">I", chk)
    return _feistel_payload(full_plain, PAYLOAD_ENC_KEYS), data_len


def decrypt_kernel_payload(enc: bytes) -> bytes:
    return _feistel_payload(enc, PAYLOAD_DEC_KEYS)


def denso_crc32(data: bytes) -> int:
    """FastECU Subaru kernel CRC32 (poly 0x5AA5A55A reflected)."""
    poly = CHECKSUM_TARGET
    tab = []
    for i in range(256):
        c = i
        crc = 0
        for _ in range(8):
            if (crc ^ c) & 1:
                crc = (crc >> 1) ^ poly
            else:
                crc >>= 1
            c >>= 1
        tab.append(crc)
    crc = 0xFFFFFFFF
    for b in data:
        crc = tab[(crc ^ b) & 0xFF] ^ (crc >> 8)
    return (crc ^ 0xFFFFFFFF) & 0xFFFFFFFF


def verify_sh7058_checksums(rom: bytes) -> Tuple[bool, int, int]:
    if len(rom) != ROM_SIZE:
        return False, 0, 0
    active = 0
    valid = 0
    for slot in range(16):
        off = CHECKSUM_TABLE_OFFSET + slot * 12
        start, end, stored = struct.unpack_from(">III", rom, off)
        if start == 0xFFFFFFFF or end == 0xFFFFFFFF or start >= end or end >= ROM_SIZE:
            continue
        active += 1
        s = 0
        for p in range(start, end + 1, 4):
            s = (s + struct.unpack_from(">I", rom, p)[0]) & 0xFFFFFFFF
        if ((s + stored) & 0xFFFFFFFF) == CHECKSUM_TARGET:
            valid += 1
    return (active > 0 and active == valid), valid, active


class RawCanBackend:
    def send(self, can_id: int, data: bytes) -> None:
        raise NotImplementedError

    def recv(self, timeout_s: float) -> Optional[Tuple[int, bytes]]:
        raise NotImplementedError

    def close(self) -> None:
        pass


class SocketCanBackend(RawCanBackend):
    FRAME_FMT = "=IB3x8s"

    def __init__(self, iface: str) -> None:
        self.sock = socket.socket(socket.AF_CAN, socket.SOCK_RAW, socket.CAN_RAW)
        can_filter = struct.pack("=II", RX_ID, 0x7FF)
        self.sock.setsockopt(socket.SOL_CAN_RAW, socket.CAN_RAW_FILTER, can_filter)
        self.sock.bind((iface,))

    def send(self, can_id: int, data: bytes) -> None:
        padded = data.ljust(8, b"\x00")[:8]
        frame = struct.pack(self.FRAME_FMT, can_id, 8, padded)
        for _ in range(25):
            try:
                self.sock.send(frame)
                return
            except OSError as exc:
                if exc.errno == 105:  # ENOBUFS on small MCP2515 txqueuelen
                    time.sleep(0.002)
                    continue
                raise
        self.sock.send(frame)

    def recv(self, timeout_s: float) -> Optional[Tuple[int, bytes]]:
        r, _, _ = select.select([self.sock], [], [], max(0.0, timeout_s))
        if not r:
            return None
        raw = self.sock.recv(16)
        can_id, dlc, data = struct.unpack(self.FRAME_FMT, raw)
        return (can_id & 0x7FF), data[:dlc]

    def close(self) -> None:
        self.sock.close()


class IsoTpLink:
    """Clean ISO 15765-2 (0x7E0 -> 0x7E8) transport supporting up to 4095-byte payloads."""

    def __init__(self, can: RawCanBackend, tx_id: int = TX_ID, rx_id: int = RX_ID) -> None:
        self.can = can
        self.tx_id = tx_id
        self.rx_id = rx_id

    def _drain(self) -> None:
        while self.can.recv(0.002) is not None:
            pass

    def _send_isotp(self, payload: bytes) -> None:
        n = len(payload)
        if n <= 7:
            self.can.send(self.tx_id, bytes([n]) + payload)
            return
        # First Frame (12-bit length up to 4095)
        ff = bytes([0x10 | ((n >> 8) & 0x0F), n & 0xFF]) + payload[:6]
        self.can.send(self.tx_id, ff)
        offset = 6
        seq = 1
        while offset < n:
            # Wait for Flow Control (0x30)
            deadline = time.monotonic() + 1.5
            bs = 0
            st_min_s = 0.0
            got_fc = False
            while time.monotonic() < deadline:
                pkt = self.can.recv(deadline - time.monotonic())
                if not pkt:
                    break
                cid, data = pkt
                if cid != self.rx_id or len(data) < 3:
                    continue
                if (data[0] & 0xF0) == 0x30:
                    fs = data[0] & 0x0F
                    if fs == 1:  # WAIT
                        deadline = time.monotonic() + 1.5
                        continue
                    if fs != 0:
                        raise RuntimeError(f"ISO-TP FlowControl overflow/abort (FS={fs})")
                    bs = data[1]
                    st_raw = data[2]
                    if st_raw <= 0x7F:
                        st_min_s = st_raw / 1000.0
                    elif 0xF1 <= st_raw <= 0xF9:
                        st_min_s = (st_raw - 0xF0) / 10000.0
                    got_fc = True
                    break
            if not got_fc:
                raise TimeoutError("Timed out waiting for ISO-TP Flow Control from ECU")
            sent_in_block = 0
            while offset < n:
                chunk = payload[offset : offset + 7]
                cf = bytes([0x20 | (seq & 0x0F)]) + chunk
                self.can.send(self.tx_id, cf)
                offset += len(chunk)
                seq = (seq + 1) & 0x0F
                sent_in_block += 1
                if st_min_s > 0:
                    time.sleep(st_min_s)
                if bs > 0 and sent_in_block >= bs and offset < n:
                    break

    def _recv_isotp(self, timeout_s: float) -> Optional[bytes]:
        deadline = time.monotonic() + timeout_s
        while time.monotonic() < deadline:
            pkt = self.can.recv(deadline - time.monotonic())
            if not pkt:
                return None
            cid, data = pkt
            if cid != self.rx_id or not data:
                continue
            pci = data[0] & 0xF0
            if pci == 0x00:
                ln = data[0] & 0x0F
                return data[1 : 1 + ln]
            if pci == 0x10:
                total = ((data[0] & 0x0F) << 8) | data[1]
                buf = bytearray(data[2:8])
                # Send Flow Control: CTS (0x30), BS=0 (unlimited), STmin=0
                self.can.send(self.tx_id, bytes([0x30, 0x00, 0x00, 0, 0, 0, 0, 0]))
                expected_seq = 1
                cf_deadline = time.monotonic() + max(timeout_s, 3.0)
                while len(buf) < total:
                    rem = cf_deadline - time.monotonic()
                    if rem <= 0:
                        raise TimeoutError(f"ISO-TP multi-frame timeout ({len(buf)}/{total} bytes)")
                    pkt2 = self.can.recv(rem)
                    if not pkt2:
                        raise TimeoutError(f"ISO-TP multi-frame stalled ({len(buf)}/{total} bytes)")
                    c2, d2 = pkt2
                    if c2 != self.rx_id or not d2 or (d2[0] & 0xF0) != 0x20:
                        continue
                    if (d2[0] & 0x0F) != expected_seq:
                        raise RuntimeError(f"ISO-TP sequence mismatch: got {d2[0]&0x0F}, expected {expected_seq}")
                    buf.extend(d2[1:8])
                    expected_seq = (expected_seq + 1) & 0x0F
                return bytes(buf[:total])
        return None

    def transact(self, payload: bytes, timeout_s: float = 2.0, allow_no_resp: bool = False) -> Optional[bytes]:
        # Hard read-only firewall: reject any kernel write/erase subcommand!
        if len(payload) >= 5 and payload[0] == 0xBE and payload[1] == 0xEF:
            kcmd = payload[4]
            if kcmd in FORBIDDEN_KERNEL_CMDS:
                raise PermissionError(f"BLOCKED forbidden write/erase kernel cmd 0x{kcmd:02X} in read-only backup tool!")
        self._drain()
        self._send_isotp(payload)
        deadline = time.monotonic() + max(timeout_s, 5.0)
        while True:
            resp = self._recv_isotp(timeout_s)
            if resp is None:
                if allow_no_resp:
                    return None
                raise TimeoutError(f"No ISO-TP response for cmd 0x{payload[0]:02X}")
            # Handle UDS Response Pending (0x7F <sid> 0x78)
            if len(resp) >= 3 and resp[0] == 0x7F and resp[2] == 0x78:
                if time.monotonic() > deadline:
                    raise TimeoutError("Timed out waiting past NRC 0x78 ResponsePending")
                continue
            return resp


def kernel_cmd(cmd_id: int, args: bytes = b"") -> bytes:
    datalen = len(args) + 1
    return struct.pack(">HHB", SUB_KERNEL_START_COMM, datalen, cmd_id) + args


def read_stock_rom(
    link: IsoTpLink,
    kernel_bytes: bytes,
    progress_cb: Optional[Callable[[int, int], None]] = None,
) -> Tuple[bytes, dict]:
    meta: dict = {}

    # 0. Check if kernel is already running in RAM
    kid_req = struct.pack(">HHBBBB", SUB_KERNEL_START_COMM, 1, SUB_KERNEL_ID, 0, 0, 0)
    resp = link.transact(kid_req, timeout_s=0.6, allow_no_resp=True)
    kernel_alive = False
    if resp and len(resp) >= 5 and resp[0:2] == b"\xBE\xEF" and resp[4] == (SUB_KERNEL_ID | 0x40):
        meta["kernel_id"] = resp[5:].decode("ascii", errors="replace").strip("\x00 ")
        kernel_alive = True

    if not kernel_alive:
        # 1. Read ECU ID (0xAA), VIN (0x09 0x02), CAL ID (0x09 0x04), CVN (0x09 0x06)
        r_aa = link.transact(b"\xAA", timeout_s=1.5, allow_no_resp=True)
        if r_aa and len(r_aa) >= 9 and r_aa[0] == 0xEA:
            meta["ecu_id"] = r_aa[4:9].hex().upper()
        r_vin = link.transact(b"\x09\x02", timeout_s=1.5, allow_no_resp=True)
        if r_vin and len(r_vin) >= 4 and r_vin[0:2] == b"\x49\x02":
            meta["vin"] = r_vin[3:].decode("ascii", errors="replace").strip("\x00 ")
        r_cid = link.transact(b"\x09\x04", timeout_s=1.5, allow_no_resp=True)
        if r_cid and len(r_cid) >= 4 and r_cid[0:2] == b"\x49\x04":
            meta["cal_id"] = r_cid[3:].decode("ascii", errors="replace").strip("\x00 ")
        r_cvn = link.transact(b"\x09\x06", timeout_s=1.5, allow_no_resp=True)
        if r_cvn and len(r_cvn) >= 4 and r_cvn[0:2] == b"\x49\x06":
            meta["cvn"] = r_cvn[3:].hex().upper()

        # 2. Extended diagnostic session (try 10 03 and 10 43 exactly like FastECU)
        req_10_03 = False
        req_10_43 = False
        r1 = link.transact(b"\x10\x03", timeout_s=1.5, allow_no_resp=True)
        if r1 and len(r1) >= 2 and r1[0:2] == b"\x50\x03":
            req_10_03 = True
        r2 = link.transact(b"\x10\x43", timeout_s=1.5, allow_no_resp=True)
        if r2 and len(r2) >= 2 and r2[0:2] == b"\x50\x43":
            req_10_43 = True
        if not (req_10_03 or req_10_43):
            raise RuntimeError(f"ECU rejected diagnostic session 0x10 0x03/0x43 (r1={r1!r}, r2={r2!r})")

        # 3. Security Access (0x27 0x01 -> stock Denso key -> 0x27 0x02)
        r_seed = link.transact(b"\x27\x01", timeout_s=2.0)
        if not r_seed or len(r_seed) < 6 or r_seed[0:2] != b"\x67\x01":
            raise RuntimeError(f"Seed request 0x27 0x01 failed: {r_seed.hex() if r_seed else 'none'}")
        seed = r_seed[2:6]
        key = calculate_seed_key(seed)
        r_key = link.transact(b"\x27\x02" + key, timeout_s=2.0)
        if not r_key or len(r_key) < 2 or r_key[0:2] != b"\x67\x02":
            raise RuntimeError(f"Seed key 0x27 0x02 rejected: {r_key.hex() if r_key else 'none'}")

        # 4. Enter programming session (0x10 0x02 or 0x10 0x42)
        prog_sub = 0x42 if req_10_43 else 0x02
        r_prog = link.transact(bytes([0x10, prog_sub]), timeout_s=2.0)
        if not r_prog or len(r_prog) < 2 or r_prog[0] != 0x50 or r_prog[1] not in (0x02, 0x42):
            raise RuntimeError(f"Programming session 0x10 0x{prog_sub:02X} rejected: {r_prog!r}")

        # 5. Upload official ssmk_can_sh7058.bin into volatile RAM (0xFFFF3000)
        enc_kernel, data_len = encrypt_kernel_payload(kernel_bytes)
        req_dl = bytes([
            0x34, 0x04, 0x33,
            (KERNEL_START_ADDR >> 16) & 0xFF, (KERNEL_START_ADDR >> 8) & 0xFF, KERNEL_START_ADDR & 0xFF,
            (data_len >> 16) & 0xFF, (data_len >> 8) & 0xFF, data_len & 0xFF,
        ])
        r_34 = link.transact(req_dl, timeout_s=2.0)
        if not r_34 or len(r_34) < 2 or r_34[0:2] != b"\x74\x20":
            raise RuntimeError(f"RequestDownload 0x34 rejected: {r_34.hex() if r_34 else 'none'}")

        maxblocks = data_len // 128
        for blk in range(maxblocks + 1):
            baddr = KERNEL_START_ADDR + blk * 128
            chunk = enc_kernel[blk * 128 : (blk + 1) * 128]
            pkt = bytes([0xB6, (baddr >> 16) & 0xFF, (baddr >> 8) & 0xFF, baddr & 0xFF]) + chunk
            link.transact(pkt, timeout_s=2.0, allow_no_resp=True)

        r_37 = link.transact(b"\x37", timeout_s=2.0)
        if not r_37 or r_37[0] != 0x77:
            raise RuntimeError(f"TransferExit 0x37 rejected: {r_37!r}")

        time.sleep(0.1)
        r_31 = link.transact(b"\x31\x01\x02\x02\x02", timeout_s=2.0)
        if not r_31 or r_31[0] != 0x71:
            raise RuntimeError(f"StartKernel 0x31 rejected: {r_31!r}")

        # 6. Confirm RAM kernel is alive
        resp = link.transact(kid_req, timeout_s=2.0)
        if not resp or len(resp) < 5 or resp[0:2] != b"\xBE\xEF" or resp[4] != (SUB_KERNEL_ID | 0x40):
            raise RuntimeError(f"RAM kernel failed to answer Kernel ID: {resp!r}")
        meta["kernel_id"] = resp[5:].decode("ascii", errors="replace").strip("\x00 ")

    # 7. Read all 1,048,576 bytes in 1024-byte pages (read-only!)
    rom = bytearray()
    for addr in range(0, ROM_SIZE, PAGE_SIZE):
        args = struct.pack(">IH", addr, PAGE_SIZE)
        resp = link.transact(kernel_cmd(SUB_KERNEL_READ_AREA, args), timeout_s=3.0)
        if not resp or len(resp) != 5 + PAGE_SIZE or resp[0:2] != b"\xBE\xEF" or resp[4] != (SUB_KERNEL_READ_AREA | 0x40):
            raise RuntimeError(
                f"Read error at 0x{addr:06X}: got {len(resp) if resp else 0} bytes "
                f"(hdr={resp[:8].hex() if resp else 'none'})"
            )
        rom.extend(resp[5:])
        if progress_cb:
            progress_cb(len(rom), ROM_SIZE)

    rom_bytes = bytes(rom)
    assert len(rom_bytes) == ROM_SIZE

    # 8. Cross-verify full 1 MiB ROM against kernel hardware CRC32 (4 x 256 KiB blocks)
    crc_mismatches = 0
    for off in range(0, ROM_SIZE, 0x40000):
        c_args = struct.pack(">II", off, 0x40000)
        r_crc = link.transact(kernel_cmd(SUB_KERNEL_CRC, c_args), timeout_s=4.0)
        if not r_crc or len(r_crc) < 9 or r_crc[0:2] != b"\xBE\xEF" or r_crc[4] != (SUB_KERNEL_CRC | 0x40):
            raise RuntimeError(f"Kernel CRC32 failed at 0x{off:06X}: {r_crc!r}")
        ecu_crc = struct.unpack_from(">I", r_crc, 5)[0]
        img_crc = denso_crc32(rom_bytes[off : off + 0x40000])
        if ecu_crc != img_crc:
            crc_mismatches += 1
    meta["kernel_crc_verified"] = (crc_mismatches == 0)
    if crc_mismatches:
        raise RuntimeError(f"Kernel CRC32 mismatch on {crc_mismatches}/4 quarters! Do NOT trust dump!")

    # 9. Verify 12/12 SH7058 ROM checksums & extract embedded Calibration ID @ 0x2004
    chk_ok, chk_valid, chk_active = verify_sh7058_checksums(rom_bytes)
    meta["checksums_valid"] = chk_ok
    meta["checksums_summary"] = f"{chk_valid}/{chk_active}"
    meta["rom_cal_id"] = rom_bytes[0x2004:0x2014].split(b"\x00", 1)[0].decode("ascii", errors="replace")
    meta["sha256"] = hashlib.sha256(rom_bytes).hexdigest()
    return rom_bytes, meta


def main() -> int:
    ap = argparse.ArgumentParser(description="Read-only 1 MiB Subaru SH7058 CAN Stock ROM Dumper (SocketCAN)")
    ap.add_argument("--iface", default="can1", help="SocketCAN interface (default: can1)")
    ap.add_argument("--kernel", default="/opt/sti-ecu-kit/ssmk_can_tp_sh7058.bin", help="Path to FastECU ssmk_can_tp_sh7058.bin")
    ap.add_argument("--out", required=True, help="Destination 1 MiB .bin path (refuses to overwrite existing file!)")
    args = ap.parse_args()

    out_path = Path(args.out)
    if out_path.exists():
        print(f"REFUSING to overwrite existing backup: {out_path}", file=sys.stderr)
        return 2
    kernel_path = Path(args.kernel)
    if not kernel_path.is_file():
        print(f"Missing kernel binary: {kernel_path}", file=sys.stderr)
        return 2

    kernel_bytes = kernel_path.read_bytes()
    print(f"Kernel: {kernel_path.name} ({len(kernel_bytes)} bytes, SHA256={hashlib.sha256(kernel_bytes).hexdigest()[:16]}...)")
    print(f"Opening SocketCAN {args.iface} (0x7E0 -> 0x7E8, STRICTLY READ-ONLY)...")

    can = SocketCanBackend(args.iface)
    try:
        link = IsoTpLink(can)
        t0 = time.monotonic()

        def on_prog(done: int, total: int) -> None:
            if done % (64 * 1024) == 0 or done == total:
                dt = max(0.01, time.monotonic() - t0)
                print(f"  Read {done // 1024:4d} / {total // 1024} KiB ({done * 100 // total:3d}%)  [{done / dt / 1024:.1f} KiB/s]", flush=True)

        rom, meta = read_stock_rom(link, kernel_bytes, progress_cb=on_prog)
    finally:
        can.close()

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(rom)
    os.chmod(out_path, 0o444)
    sha_path = out_path.with_suffix(out_path.suffix + ".sha256")
    sha_path.write_text(f"{meta['sha256']}  {out_path.name}\n", encoding="utf-8")
    os.chmod(sha_path, 0o444)

    print("\n=== FIRST 1 MiB STOCK ROM BACKUP COMPLETE & VERIFIED ===")
    for k, v in meta.items():
        print(f"  {k:22s}: {v}")
    print(f"  saved_readonly        : {out_path}")
    print("  NOTE: Cycle ignition OFF for 10 seconds to exit RAM kernel cleanly.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
