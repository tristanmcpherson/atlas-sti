#!/usr/bin/env python3
"""
FastECU-Exact Pure-Python SocketCAN SH7058s CAN Flasher (test-write & real-write)
for 2015 USDM WRX STI (AE5R100V / AE5R200V) on sti-pi (`can1` @ 500 kbps).

Implements the exact byte-for-byte protocol from FastECU `flash_ecu_subaru_denso_sh7058_can.cpp`
using the official `ssmk_can_tp_sh7058.bin` ISO-15765 RAM kernel @ 0xFFFF3000.

HARD SAFETY INTERLOCKS:
  1. Requires a verified 1,048,576-byte stock backup (--require-backup) before ANY flash operation.
  2. Requires target ROM == 1,048,576 bytes, 12/12 valid SH7058 checksums, matching Calibration ID,
     and 0 bytes changed in SH7058 bootloader Blocks 0..1 (0x000000..0x001FFF).
  3. Live KOEO precondition gate before unlocking ECU: RPM == 0 and Battery Voltage >= --min-vbatt (12.2 V).
  4. Defaults to `--mode test-write` (SUB_KERNEL_FLASH_DISABLE 0x21 + SUB_KERNEL_VALIDATE_FLASH_BUFFER 0x23 —
     exercises full upload + buffer + CRC32 with ZERO flash erase/write!).
  5. Real write requires BOTH `--mode write` AND `--confirm-flash`, only erases/writes blocks whose
     ECU hardware CRC32 differs from the target image, and post-verifies ALL 16 blocks via hardware CRC32.
"""

from __future__ import annotations

import argparse
import hashlib
import struct
import sys
import time
from pathlib import Path
from typing import Callable, List, Optional, Tuple

import sti_sh7058_backup as bak

# Exact FastECU `fblocks_SH7058` 16-block flash layout (1,048,576 bytes)
SH7058_FBLOCKS: List[Tuple[int, int]] = [
    (0x000000, 0x001000),  # FB00: Bootloader (IMMUTABLE GUARDED)
    (0x001000, 0x001000),  # FB01: Bootloader (IMMUTABLE GUARDED)
    (0x002000, 0x001000),  # FB02: Cal ID / Code
    (0x003000, 0x001000),  # FB03
    (0x004000, 0x001000),  # FB04 (contains Hook #1 MAF literal 0x004994)
    (0x005000, 0x001000),  # FB05
    (0x006000, 0x001000),  # FB06
    (0x007000, 0x001000),  # FB07
    (0x008000, 0x018000),  # FB08 (96 KiB, contains Hook #4 Boost literal 0x013B78)
    (0x020000, 0x020000),  # FB09 (128 KiB, contains Hook #2 IPW literal)
    (0x040000, 0x020000),  # FB10 (128 KiB, contains Hook #3 Timing literal + FPC)
    (0x060000, 0x020000),  # FB11 (128 KiB)
    (0x080000, 0x020000),  # FB12 (128 KiB)
    (0x0A0000, 0x020000),  # FB13 (128 KiB, free flash patch @ 0x0B6348/0x0B6504)
    (0x0C0000, 0x020000),  # FB14 (128 KiB, calibration tables)
    (0x0E0000, 0x020000),  # FB15 (128 KiB, calibration tables + DTCs + checksums)
]

SUB_KERNEL_PROG_VOLT = 0x04
SUB_KERNEL_GET_MAX_MSG_SIZE = 0x05
SUB_KERNEL_GET_MAX_BLK_SIZE = 0x06
SUB_KERNEL_FLASH_ENABLE = 0x20
SUB_KERNEL_FLASH_DISABLE = 0x21
SUB_KERNEL_WRITE_FLASH_BUFFER = 0x22
SUB_KERNEL_VALIDATE_FLASH_BUFFER = 0x23
SUB_KERNEL_COMMIT_FLASH_BUFFER = 0x24
SUB_KERNEL_BLANK_PAGE = 0x25


class FlashIsoTpLink(bak.IsoTpLink):
    """ISO-TP link authorized to send FastECU SH7058 kernel flash commands."""

    def transact(self, payload: bytes, timeout_s: float = 2.0, allow_no_resp: bool = False) -> Optional[bytes]:
        self._drain()
        self._send_isotp(payload)
        deadline = time.monotonic() + max(timeout_s, 6.0)
        while True:
            resp = self._recv_isotp(timeout_s)
            if resp is None:
                if allow_no_resp:
                    return None
                raise TimeoutError(f"No ISO-TP response for cmd 0x{payload[0]:02X}")
            if len(resp) >= 3 and resp[0] == 0x7F and resp[2] == 0x78:
                if time.monotonic() > deadline:
                    raise TimeoutError("Timed out waiting past NRC 0x78 ResponsePending")
                continue
            return resp


def check_live_koeo_preconditions(link: FlashIsoTpLink, expected_cal_id: str, min_vbatt: float) -> Tuple[float, float, str]:
    """Read RPM, Battery V, and Calibration ID before entering programming session."""
    r_cid = link.transact(b"\x09\x04", timeout_s=1.5)
    if not r_cid or len(r_cid) < 4 or r_cid[0:2] != b"\x49\x04":
        raise RuntimeError(f"Failed to read live Calibration ID: {r_cid!r}")
    live_cid = r_cid[3:].decode("ascii", errors="replace").strip("\x00 ")
    if live_cid != expected_cal_id:
        raise RuntimeError(f"Calibration ID mismatch: live ECU is {live_cid!r}, target ROM is {expected_cal_id!r}!")

    # Read RPM (P8: 0x00000E..0F) and Battery Voltage (P17: 0x00001C) via SSM2 0xA8
    req = bytes([0xA8, 0x00, 0x00, 0x00, 0x0E, 0x00, 0x00, 0x0F, 0x00, 0x00, 0x1C])
    r_ssm = link.transact(req, timeout_s=1.5)
    if not r_ssm or len(r_ssm) < 4 or r_ssm[0] != 0xE8:
        raise RuntimeError(f"Failed KOEO SSM2 check: {r_ssm!r}")
    rpm = ((r_ssm[1] << 8) | r_ssm[2]) / 4.0
    vbatt = r_ssm[3] * 0.08
    if rpm != 0.0:
        raise RuntimeError(f"ABORT: Engine is running ({rpm:.0f} RPM)! Engine MUST be stopped (0 RPM) to flash.")
    if vbatt < min_vbatt:
        raise RuntimeError(
            f"ABORT: Battery voltage {vbatt:.2f} V is below safety floor {min_vbatt:.2f} V! "
            "Connect a >= 12.5 V battery charger before flashing."
        )
    return rpm, vbatt, live_cid


def ensure_kernel_running(link: FlashIsoTpLink, kernel_bytes: bytes) -> str:
    kid_req = struct.pack(">HHBBBB", bak.SUB_KERNEL_START_COMM, 1, bak.SUB_KERNEL_ID, 0, 0, 0)
    resp = link.transact(kid_req, timeout_s=0.6, allow_no_resp=True)
    if resp and len(resp) >= 5 and resp[0:2] == b"\xBE\xEF" and resp[4] == (bak.SUB_KERNEL_ID | 0x40):
        return resp[5:].decode("ascii", errors="replace").strip("\x00 ")

    # Extended session -> Security Access -> Programming session -> RAM upload
    req_10_03 = False
    req_10_43 = False
    r1 = link.transact(b"\x10\x03", timeout_s=1.5, allow_no_resp=True)
    if r1 and r1[:2] == b"\x50\x03":
        req_10_03 = True
    r2 = link.transact(b"\x10\x43", timeout_s=1.5, allow_no_resp=True)
    if r2 and r2[:2] == b"\x50\x43":
        req_10_43 = True
    if not (req_10_03 or req_10_43):
        raise RuntimeError(f"ECU rejected diagnostic session: r1={r1!r}, r2={r2!r}")

    r_seed = link.transact(b"\x27\x01", timeout_s=2.0)
    if not r_seed or len(r_seed) < 6 or r_seed[:2] != b"\x67\x01":
        raise RuntimeError(f"Seed request failed: {r_seed!r}")
    key = bak.calculate_seed_key(r_seed[2:6])
    r_key = link.transact(b"\x27\x02" + key, timeout_s=2.0)
    if not r_key or r_key[:2] != b"\x67\x02":
        raise RuntimeError(f"Seed key rejected: {r_key!r}")

    prog_sub = 0x42 if req_10_43 else 0x02
    r_prog = link.transact(bytes([0x10, prog_sub]), timeout_s=2.0)
    if not r_prog or r_prog[0] != 0x50 or r_prog[1] not in (0x02, 0x42):
        raise RuntimeError(f"Programming session rejected: {r_prog!r}")

    enc_kernel, data_len = bak.encrypt_kernel_payload(kernel_bytes)
    req_dl = bytes([
        0x34, 0x04, 0x33,
        (bak.KERNEL_START_ADDR >> 16) & 0xFF, (bak.KERNEL_START_ADDR >> 8) & 0xFF, bak.KERNEL_START_ADDR & 0xFF,
        (data_len >> 16) & 0xFF, (data_len >> 8) & 0xFF, data_len & 0xFF,
    ])
    r_34 = link.transact(req_dl, timeout_s=2.0)
    if not r_34 or r_34[:2] != b"\x74\x20":
        raise RuntimeError(f"RequestDownload 0x34 rejected: {r_34!r}")

    maxblocks = data_len // 128
    for blk in range(maxblocks + 1):
        baddr = bak.KERNEL_START_ADDR + blk * 128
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

    resp = link.transact(kid_req, timeout_s=2.0)
    if not resp or len(resp) < 5 or resp[:2] != b"\xBE\xEF" or resp[4] != (bak.SUB_KERNEL_ID | 0x40):
        raise RuntimeError(f"RAM kernel did not answer Kernel ID: {resp!r}")
    return resp[5:].decode("ascii", errors="replace").strip("\x00 ")


def get_changed_blocks(link: FlashIsoTpLink, target_rom: bytes) -> List[Tuple[int, int, int, int, int, bool]]:
    rows = []
    for idx, (start, length) in enumerate(SH7058_FBLOCKS):
        r = link.transact(bak.kernel_cmd(bak.SUB_KERNEL_CRC, struct.pack(">II", start, length)), timeout_s=4.0)
        if not r or len(r) < 9 or r[:2] != b"\xBE\xEF" or r[4] != (bak.SUB_KERNEL_CRC | 0x40):
            raise RuntimeError(f"CRC check failed on FB{idx:02d} (0x{start:06X}): {r!r}")
        ecu_crc = struct.unpack_from(">I", r, 5)[0]
        img_crc = bak.denso_crc32(target_rom[start : start + length])
        rows.append((idx, start, length, ecu_crc, img_crc, ecu_crc != img_crc))
    return rows


def flash_rom(
    link: FlashIsoTpLink,
    kernel_bytes: bytes,
    target_rom: bytes,
    stock_backup: bytes,
    test_write: bool = True,
    min_vbatt: float = 12.2,
    skip_koeo_if_kernel_alive: bool = False,
    log_cb: Optional[Callable[[str], None]] = None,
) -> dict:
    log = log_cb or (lambda s: print(s, flush=True))

    # 1. Static offline safety validation
    if len(target_rom) != bak.ROM_SIZE:
        raise ValueError(f"Target ROM must be exact 1 MiB, got {len(target_rom)}")
    if len(stock_backup) != bak.ROM_SIZE:
        raise ValueError(f"Stock backup must be exact 1 MiB, got {len(stock_backup)}")
    chk_ok, chk_valid, chk_active = bak.verify_sh7058_checksums(target_rom)
    if not chk_ok:
        raise ValueError(f"Target ROM SH7058 checksums INVALID ({chk_valid}/{chk_active})! Refusing to flash.")
    bak_ok, _, _ = bak.verify_sh7058_checksums(stock_backup)
    if not bak_ok:
        raise ValueError("Stock backup SH7058 checksums invalid!")

    # Hard immutable bootloader guard: Blocks 0 & 1 (0x000000..0x001FFF) MUST be 0 diff!
    if target_rom[:0x2000] != stock_backup[:0x2000]:
        raise PermissionError("BLOCKED: Target ROM modifies SH7058 bootloader (0x000000..0x001FFF)! Refusing to flash.")

    target_cid = target_rom[0x2004:0x2014].split(b"\x00", 1)[0].decode("ascii", errors="replace")
    backup_cid = stock_backup[0x2004:0x2014].split(b"\x00", 1)[0].decode("ascii", errors="replace")
    if target_cid != backup_cid:
        raise ValueError(f"Target Cal ID ({target_cid}) does not match stock backup Cal ID ({backup_cid})!")

    # 2. Check if kernel already running; otherwise enforce live KOEO preconditions first!
    kid_req = struct.pack(">HHBBBB", bak.SUB_KERNEL_START_COMM, 1, bak.SUB_KERNEL_ID, 0, 0, 0)
    r_alive = link.transact(kid_req, timeout_s=0.4, allow_no_resp=True)
    already_in_kernel = bool(r_alive and len(r_alive) >= 5 and r_alive[:2] == b"\xBE\xEF" and r_alive[4] == (bak.SUB_KERNEL_ID | 0x40))

    live_vbatt = None
    if not already_in_kernel:
        rpm, live_vbatt, live_cid = check_live_koeo_preconditions(link, target_cid, min_vbatt)
        log(f"KOEO Precheck OK: CAL_ID={live_cid} | RPM={rpm:.0f} | Battery={live_vbatt:.2f} V (>= {min_vbatt:.2f} V)")
    elif not skip_koeo_if_kernel_alive:
        log("RAM kernel already running; verifying programming voltage directly from kernel...")

    kernel_id = ensure_kernel_running(link, kernel_bytes)
    log(f"RAM Kernel Active: {kernel_id}")

    # 3. Compare all 16 SH7058 flash blocks via hardware CRC32
    log("--- Comparing 16 SH7058 Flash Blocks (ECU CRC32 vs Target Image CRC32) ---")
    blocks = get_changed_blocks(link, target_rom)
    changed = []
    for idx, start, length, ecrc, icrc, diff in blocks:
        status = "DIFF -> WRITE" if diff else "SAME (skip)"
        log(f"  FB{idx:02d}  0x{start:06X}  len=0x{length:06X}  ecu=0x{ecrc:08X}  img=0x{icrc:08X}  {status}")
        if diff:
            if idx in (0, 1):
                raise PermissionError(f"BLOCKED: Live ECU bootloader block FB{idx:02d} differs! Refusing to erase bootloader.")
            changed.append((idx, start, length))

    if not changed:
        log("All 16/16 flash blocks already match target ROM — 0 blocks to flash!")
        return {"mode": "test-write" if test_write else "write", "changed_blocks": [], "post_diff_blocks": 0, "kernel_id": kernel_id}

    # 4. Initialize flash write (query max msg/block size + set FLASH_DISABLE or FLASH_ENABLE)
    r_msg = link.transact(bak.kernel_cmd(SUB_KERNEL_GET_MAX_MSG_SIZE), timeout_s=2.0)
    if not r_msg or len(r_msg) < 9 or r_msg[4] != (SUB_KERNEL_GET_MAX_MSG_SIZE | 0x40):
        raise RuntimeError(f"GET_MAX_MSG_SIZE failed: {r_msg!r}")
    max_msg_size = struct.unpack_from(">I", r_msg, 5)[0]

    r_blk = link.transact(bak.kernel_cmd(SUB_KERNEL_GET_MAX_BLK_SIZE), timeout_s=2.0)
    if not r_blk or len(r_blk) < 9 or r_blk[4] != (SUB_KERNEL_GET_MAX_BLK_SIZE | 0x40):
        raise RuntimeError(f"GET_MAX_BLK_SIZE failed: {r_blk!r}")
    flash_buf_size = struct.unpack_from(">I", r_blk, 5)[0]
    log(f"Kernel buffer params: max_msg=0x{max_msg_size:X}, commit_chunk=0x{flash_buf_size:X}")

    mode_cmd = SUB_KERNEL_FLASH_DISABLE if test_write else SUB_KERNEL_FLASH_ENABLE
    r_mode = link.transact(bak.kernel_cmd(mode_cmd), timeout_s=2.0)
    if not r_mode or r_mode[4] != (mode_cmd | 0x40):
        raise RuntimeError(f"Failed to set flash mode 0x{mode_cmd:02X}: {r_mode!r}")
    log(f"Flash mode set: {'TEST-WRITE (NO ERASE/WRITE)' if test_write else 'REAL FLASH WRITE ENABLED'}")

    # 5. Reflash only modified blocks (exact FastECU chunking: 0x200 write buffer -> 0x1000 validate/commit!)
    chunk_size = 0x200
    commit_size = 0x1000
    for idx, bstart, blen in changed:
        # Check kernel programming voltage before EVERY block!
        r_v = link.transact(bak.kernel_cmd(SUB_KERNEL_PROG_VOLT), timeout_s=2.0)
        if not r_v or len(r_v) < 7 or r_v[4] != (SUB_KERNEL_PROG_VOLT | 0x40):
            raise RuntimeError(f"PROG_VOLT query failed before FB{idx:02d}: {r_v!r}")
        prog_v = struct.unpack_from(">H", r_v, 5)[0] / 50.0
        log(f"\nFB{idx:02d} (0x{bstart:06X}, {blen // 1024} KiB) | Kernel Vprog = {prog_v:.2f} V")
        if prog_v < min_vbatt:
            raise RuntimeError(f"ABORT before erasing FB{idx:02d}: Vprog={prog_v:.2f} V < {min_vbatt:.2f} V!")

        # Erase block (in test-write mode, kernel safely no-ops erase!)
        r_er = link.transact(bak.kernel_cmd(SUB_KERNEL_BLANK_PAGE, struct.pack(">I", bstart)), timeout_s=6.0)
        if not r_er or r_er[4] != (SUB_KERNEL_BLANK_PAGE | 0x40):
            raise RuntimeError(f"Erase FB{idx:02d} (0x{bstart:06X}) failed: {r_er!r}")

        # Stream 0x200-byte chunks into RAM flash buffer, validate/commit every 0x1000 bytes
        t0 = time.monotonic()
        commit_cmd = SUB_KERNEL_VALIDATE_FLASH_BUFFER if test_write else SUB_KERNEL_COMMIT_FLASH_BUFFER
        for page_start in range(bstart, bstart + blen, commit_size):
            for off in range(page_start, page_start + commit_size, chunk_size):
                payload = struct.pack(">I", off) + target_rom[off : off + chunk_size]
                r_w = link.transact(bak.kernel_cmd(SUB_KERNEL_WRITE_FLASH_BUFFER, payload), timeout_s=3.0)
                if not r_w or r_w[4] != (SUB_KERNEL_WRITE_FLASH_BUFFER | 0x40):
                    raise RuntimeError(f"WRITE_FLASH_BUFFER failed at 0x{off:06X}: {r_w!r}")
            page_crc = bak.denso_crc32(target_rom[page_start : page_start + commit_size])
            c_args = struct.pack(">IHI", page_start, commit_size, page_crc)
            r_c = link.transact(bak.kernel_cmd(commit_cmd, c_args), timeout_s=6.0)
            if not r_c or r_c[4] != ((commit_cmd + 0x40) & 0xFF):
                raise RuntimeError(f"{'VALIDATE' if test_write else 'COMMIT'} failed at 0x{page_start:06X}: {r_c!r}")
        dt = max(0.01, time.monotonic() - t0)
        log(f"  FB{idx:02d} {'TEST-WRITE PASS' if test_write else 'FLASHED OK'} ({blen / dt / 1024:.1f} KiB/s)")

    # 6. Post-flash 16/16 hardware CRC32 verification!
    log("\n--- Post-Operation 16-Block Hardware CRC32 Verification ---")
    post_blocks = get_changed_blocks(link, target_rom)
    post_diff = [idx for idx, _, _, _, _, diff in post_blocks if diff]
    if not test_write and post_diff:
        raise RuntimeError(f"POST-FLASH CRC MISMATCH ON BLOCKS {post_diff}! DO NOT KEY OFF — RETRY FLASH!")

    result = {
        "mode": "test-write" if test_write else "write",
        "cal_id": target_cid,
        "target_sha256": hashlib.sha256(target_rom).hexdigest(),
        "kernel_id": kernel_id,
        "changed_blocks": [idx for idx, _, _ in changed],
        "post_diff_blocks": len(post_diff),
        "verified_ok": True if test_write else (len(post_diff) == 0),
    }
    if test_write:
        log(f"=== TEST-WRITE PASS ({len(changed)} blocks validated, 0 flash bytes altered!) ===")
    else:
        log(f"=== REAL FLASH COMPLETE & 16/16 HARDWARE CRC32 VERIFIED (0 diff blocks)! ===")
        log("Cycle ignition OFF for 10 seconds to boot the new calibration.")
    return result


def main() -> int:
    ap = argparse.ArgumentParser(description="FastECU-Exact Subaru SH7058 CAN Flasher (SocketCAN)")
    ap.add_argument("--iface", default="can1")
    ap.add_argument("--kernel", default="/opt/sti-ecu-kit/ssmk_can_tp_sh7058.bin")
    ap.add_argument("--rom", required=True, help="Target 1 MiB checksummed .bin to flash")
    ap.add_argument("--require-backup", required=True, help="Verified first 1 MiB stock ROM backup")
    ap.add_argument("--mode", choices=["test-write", "write"], default="test-write")
    ap.add_argument("--confirm-flash", action="store_true", help="Required alongside --mode write")
    ap.add_argument("--min-vbatt", type=float, default=12.2, help="Minimum battery voltage (default 12.2 V)")
    args = ap.parse_args()

    if args.mode == "write" and not args.confirm_flash:
        print("REFUSING real flash without explicit --confirm-flash flag (use --mode test-write first!).", file=sys.stderr)
        return 2

    target_rom = Path(args.rom).read_bytes()
    stock_backup = Path(args.require_backup).read_bytes()
    kernel_bytes = Path(args.kernel).read_bytes()

    can = bak.SocketCanBackend(args.iface)
    try:
        link = FlashIsoTpLink(can)
        flash_rom(
            link, kernel_bytes, target_rom, stock_backup,
            test_write=(args.mode == "test-write"),
            min_vbatt=args.min_vbatt,
        )
    finally:
        can.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
