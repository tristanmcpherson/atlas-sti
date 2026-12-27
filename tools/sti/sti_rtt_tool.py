#!/usr/bin/env python3
"""
AtlasMod v2.1 Transactional Real-Time RAM Tuning (RTT) CLI (Experimental / Bench-Pending).

Loads exact SH-2E target addresses & offsets directly from firmware/atlasmod/build/atlasmod_layout.json.
Uses bounded ECU-side CAN 0xB8 extended writes (payload len >= 5) with IEEE CRC-32 commits,
revision conflict detection, strict NaN/Inf rejection, and confirmed readback.
Keeps tools/sti/sti_can1_tool.py 100% read-only and unmodified.
"""

import argparse
import json
import math
import struct
import sys
import time
import zlib
from pathlib import Path
from typing import Optional, Sequence

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sti_can1_tool import ECU_TX_ID, ECU_RX_ID, SocketCanBus

REPO_ROOT = Path(__file__).resolve().parents[2]
LAYOUT_PATH = REPO_ROOT / "firmware" / "atlasmod" / "build" / "atlasmod_layout.json"

RTT_MAGIC = 0x52545432  # 'RTT2'
CMD_COMMIT = 0x434D4954 # 'CMIT'
CMD_DISARM = 0x44495341 # 'DISA'
CMD_READ = 0x52454144   # 'READ' (bounded ECU-side 0xB8 readback; stock 0xA8 blocks addr >= 0x350!)


def load_layout(profile: str = "AE5R100V") -> dict:
    if not LAYOUT_PATH.exists():
        raise FileNotFoundError(f"Missing target-generated layout file: {LAYOUT_PATH}")
    data = json.loads(LAYOUT_PATH.read_text(encoding="utf-8"))
    if profile not in data.get("profiles", {}):
        raise ValueError(f"Unknown AtlasMod profile: {profile}")
    return data["profiles"][profile]


def require_finite_clamped(name: str, val: float, lo: float, hi: float) -> float:
    if not math.isfinite(val):
        raise ValueError(f"Refusing non-finite value for {name}: {val}")
    return max(lo, min(hi, val))


def validate_rtt_range(layout: dict, addr: int, length: int) -> None:
    base = int(layout["rtt_addr"], 16)
    size = int(layout["rtt_size"])
    if length <= 0 or addr < base or (addr + length) > (base + size):
        raise ValueError(
            f"Refusing RTT RAM access outside 0x{base:08X}..0x{base + size - 1:08X} "
            f"(got 0x{addr:08X} len={length})"
        )


def count_isotp_frames(total_bytes: int) -> int:
    if total_bytes <= 7:
        return 1
    rem = total_bytes - 6
    return 1 + (rem + 6) // 7


class RttIsoTpClient:
    """Dedicated ISO-TP client for bounded CAN 0xA8 reads & 0xB8 extended RTT writes (keeps sti_can1_tool.py read-only!)."""

    def __init__(self, bus: SocketCanBus, timeout_s: float = 1.5) -> None:
        self.bus = bus
        self.timeout_s = timeout_s

    def transact(self, payload: bytes) -> bytes:
        n = len(payload)
        if n <= 7:
            self.bus.send_frame(ECU_TX_ID, bytes([n]) + payload + bytes(7 - n))
        else:
            ff = bytes([0x10 | ((n >> 8) & 0x0F), n & 0xFF]) + payload[:6]
            self.bus.send_frame(ECU_TX_ID, ff)
            bs, st_min_ms = self._wait_flow_control()
            off, seq, sent_in_block = 6, 1, 0
            while off < n:
                if bs > 0 and sent_in_block >= bs:
                    bs, st_min_ms = self._wait_flow_control()
                    sent_in_block = 0
                chunk = payload[off : off + 7]
                cf = bytes([0x20 | (seq & 0x0F)]) + chunk + bytes(7 - len(chunk))
                self.bus.send_frame(ECU_TX_ID, cf)
                off += 7
                seq = (seq + 1) & 0x0F
                sent_in_block += 1
                if st_min_ms:
                    time.sleep(st_min_ms / 1000.0)

        # Receive ISO-TP response (strictly validating CF sequence numbers!)
        first = self._recv_id(ECU_RX_ID, self.timeout_s)
        if not first:
            raise TimeoutError("ECU ISO-TP response timeout")
        pci = first[0] >> 4
        if pci == 0:
            ln = first[0] & 0x0F
            return bytes(first[1 : 1 + ln])
        if pci == 1:
            total = ((first[0] & 0x0F) << 8) | first[1]
            out = bytearray(first[2:8])
            self.bus.send_frame(ECU_TX_ID, bytes([0x30, 0x00, 0x00, 0, 0, 0, 0, 0]))
            expected_seq = 1
            while len(out) < total:
                cf = self._recv_id(ECU_RX_ID, self.timeout_s)
                if not cf or (cf[0] >> 4) != 2:
                    raise RuntimeError("Interrupted ISO-TP response")
                if (cf[0] & 0x0F) != expected_seq:
                    raise RuntimeError(f"ISO-TP CF sequence mismatch: expected {expected_seq}, got {cf[0] & 0x0F}")
                expected_seq = (expected_seq + 1) & 0x0F
                out.extend(cf[1:8])
            return bytes(out[:total])
        raise RuntimeError(f"Unexpected ISO-TP PCI byte 0x{first[0]:02X}")

    def _wait_flow_control(self) -> tuple[int, int]:
        for _ in range(8):
            fc = self._recv_id(ECU_RX_ID, self.timeout_s)
            if not fc or (fc[0] & 0xF0) != 0x30:
                raise RuntimeError(f"Expected ISO-TP Flow Control, got {fc.hex() if fc else 'timeout'}")
            fs = fc[0] & 0x0F
            if fs == 0x00:  # CTS
                return fc[1], (fc[2] if fc[2] <= 0x7F else 1)
            if fs == 0x01:  # WAIT
                continue
            raise RuntimeError(f"ECU ISO-TP Flow Control rejected/overflow (FS=0x{fs:X})")
        raise TimeoutError("ECU ISO-TP Flow Control WAIT limit exceeded")

    def _recv_id(self, arb_id: int, timeout_s: float) -> Optional[bytes]:
        deadline = time.monotonic() + timeout_s
        while time.monotonic() < deadline:
            frame = self.bus.recv_frame(max(0.01, deadline - time.monotonic()))
            if frame and frame[0] == arb_id:
                return frame[1]
        return None


def ssm2_read_bytes(client, layout: dict, addr: int, length: int) -> bytes:
    """H-01 fix: Reads RTT RAM via bounded ECU-side CAN 0xB8 CMD_READ (stock 0xA8 rejects >= 0x350!)."""
    validate_rtt_range(layout, addr, length)
    base = int(layout["rtt_addr"], 16)
    cmd_addr = base + layout["rtt_offsets"]["commit_cmd"]
    out = bytearray()
    off = 0
    while off < length:
        chunk = min(64, length - off)
        rel_off = (addr - base) + off
        resp = ssm2_write_ext_b8(client, layout, cmd_addr, struct.pack(">IHH", CMD_READ, rel_off, chunk))
        if len(resp) < 2 + chunk:
            raise RuntimeError(f"Truncated CAN 0xB8 CMD_READ reply at +0x{rel_off:X}: got {len(resp)} B")
        out.extend(resp[2 : 2 + chunk])
        off += chunk
    return bytes(out)


def ssm2_write_ext_b8(client, layout: dict, addr: int, data: bytes) -> bytes:
    """Bounded extended CAN 0xB8 write (payload len >= 5 -> handled by am_hook_can_b8)."""
    validate_rtt_range(layout, addr, len(data))
    if len(data) < 2 or len(data) > 125:
        raise ValueError(f"Extended 0xB8 data must be 2..125 bytes (got {len(data)})")
    a24 = addr & 0xFFFFFF
    req = bytes([0xB8, (a24 >> 16) & 0xFF, (a24 >> 8) & 0xFF, a24 & 0xFF]) + data
    resp = client.transact(req)
    if not resp or len(resp) < 2 or resp[0] != 0xF8 or resp[1] != 0x00:
        raise RuntimeError(f"ECU declined CAN 0xB8 RTT write at 0x{addr:08X}: {resp.hex() if resp else 'empty'}")
    return resp


class DemoRttClient:
    """Offline in-memory simulator matching am_hook_can_b8 semantics (bounds, NaN reject, CRC32 commit)."""

    def __init__(self, layout: dict) -> None:
        self.layout = layout
        self.base = int(layout["rtt_addr"], 16)
        self.size = int(layout["rtt_size"])
        self.offs = layout["rtt_offsets"]
        self.mem = bytearray(self.size)
        struct.pack_into(">IIIIIffff", self.mem, 0, RTT_MAGIC, 0, 0, 0, 0, 0.0, 0.0, 0.0, 1.0)
        ve_off = self.offs["ve_table_pct"]
        spk_off = self.offs["flex_spark_delta_deg"]
        for r in range(16):
            for c in range(16):
                struct.pack_into(">f", self.mem, ve_off + (r * 16 + c) * 4, 58.0 + c * 2.8 + (6.0 if 5 <= r <= 11 else 0.0))
                struct.pack_into(">f", self.mem, spk_off + (r * 16 + c) * 4, 4.5 if (c >= 6 and r >= 4) else 0.0)
        crc = zlib.crc32(self.mem[self.offs["live_boost_trim_kpa"] :]) & 0xFFFFFFFF
        struct.pack_into(">I", self.mem, self.offs["payload_crc32"], crc)

    def transact(self, payload: bytes) -> bytes:
        svc = payload[0]
        if svc == 0xA8:
            out = bytearray([0xE8])
            i = 2
            while i + 3 <= len(payload):
                addr = 0xFF000000 | (payload[i] << 16) | (payload[i + 1] << 8) | payload[i + 2]
                validate_rtt_range(self.layout, addr, 1)
                out.append(self.mem[addr - self.base])
                i += 3
            return bytes(out)
        if svc == 0xB8:
            addr = 0xFF000000 | (payload[1] << 16) | (payload[2] << 8) | payload[3]
            data = payload[4:]
            validate_rtt_range(self.layout, addr, len(data))
            off = addr - self.base
            if off == self.offs["commit_cmd"]:
                cmd = struct.unpack_from(">I", data, 0)[0]
                if cmd == CMD_READ and len(data) == 8:
                    _, r_off, r_len = struct.unpack(">IHH", data)
                    if r_len == 0 or r_len > 64 or r_off + r_len > self.size:
                        return bytes([0x7F, 0xB8, 0x31])
                    return bytes([0xF8, 0x00]) + bytes(self.mem[r_off : r_off + r_len])
                if cmd == CMD_DISARM and len(data) == 4:
                    rev = struct.unpack_from(">I", self.mem, self.offs["revision_counter"])[0] + 1
                    struct.pack_into(">II", self.mem, self.offs["active_mask"], 0, rev)
                    return struct.pack(">BBII", 0xF8, 0x00, 0, rev)
                if cmd == CMD_COMMIT and len(data) == 16:
                    _, exp_rev, new_mask, exp_crc = struct.unpack(">IIII", data)
                    cur_rev = struct.unpack_from(">I", self.mem, self.offs["revision_counter"])[0]
                    calc_crc = zlib.crc32(self.mem[self.offs["live_boost_trim_kpa"] :]) & 0xFFFFFFFF
                    if exp_rev != cur_rev or exp_crc != calc_crc:
                        return bytes([0x7F, 0xB8, 0x72])
                    struct.pack_into(">III", self.mem, self.offs["active_mask"], new_mask & 0x0F, cur_rev + 1, calc_crc)
                    return struct.pack(">BBII", 0xF8, 0x00, new_mask & 0x0F, cur_rev + 1)
                return bytes([0x7F, 0xB8, 0x31])
            for i in range(0, len(data), 4):
                if not math.isfinite(struct.unpack_from(">f", data, i)[0]):
                    return bytes([0x7F, 0xB8, 0x31])
            self.mem[off : off + len(data)] = data
            rev = struct.unpack_from(">I", self.mem, self.offs["revision_counter"])[0]
            return struct.pack(">BBI", 0xF8, 0x00, rev)
        return bytes([0x7F, svc, 0x11])


def run_cmd(client, layout: dict, args) -> None:
    base = int(layout["rtt_addr"], 16)
    size = int(layout["rtt_size"])
    offs = layout["rtt_offsets"]

    hdr = ssm2_read_bytes(client, layout, base, 36)
    magic, mask, rev, crc, _, bst, wg, spk, fuel = struct.unpack(">IIIIIffff", hdr)
    if magic != RTT_MAGIC:
        raise RuntimeError(f"AtlasMod v2.1 RTT magic mismatch at 0x{base:08X}: got 0x{magic:08X}, expected 0x{RTT_MAGIC:08X}")

    if args.cmd == "status":
        print(
            f"AtlasMod v2.1 RTT OK | addr=0x{base:08X} ({size} B) magic=0x{magic:08X} "
            f"active_mask=0x{mask:X} rev={rev} crc=0x{crc:08X} | "
            f"boost={bst:+.1f} kPa ({bst*0.1450377:+.2f} psi) wgdc={wg:+.1f}% timing={spk:+.2f} deg fuel={fuel:.3f}x"
        )
    elif args.cmd == "disarm":
        ssm2_write_ext_b8(client, layout, base + offs["commit_cmd"], struct.pack(">I", CMD_DISARM))
        hdr2 = ssm2_read_bytes(client, layout, base, 12)
        _, mask2, rev2 = struct.unpack(">III", hdr2)
        if mask2 != 0:
            raise RuntimeError(f"Disarm readback verification FAILED: active_mask=0x{mask2:X}")
        print(f"DISARM CONFIRMED BY READBACK: active_mask=0 rev={rev2}")
    elif args.cmd == "trim":
        bst_c = require_finite_clamped("boost_kpa", args.boost_kpa, -100.0, 55.0)
        wg_c = require_finite_clamped("wgdc_pct", args.wgdc_pct, -50.0, 30.0)
        spk_c = require_finite_clamped("timing_deg", args.timing_deg, -15.0, 10.0)
        fuel_c = require_finite_clamped("fuel_mult", args.fuel_mult, 0.70, 1.30)

        # C-04: Disarm first if currently active before writing new trims!
        if mask != 0:
            ssm2_write_ext_b8(client, layout, base + offs["commit_cmd"], struct.pack(">I", CMD_DISARM))
            rev += 1

        # Read full payload to compute exact IEEE CRC-32 with new trims
        full = bytearray(ssm2_read_bytes(client, layout, base, size))
        trim_bytes = struct.pack(">ffff", bst_c, wg_c, spk_c, fuel_c)
        full[offs["live_boost_trim_kpa"] : offs["live_boost_trim_kpa"] + 16] = trim_bytes
        new_crc = zlib.crc32(full[offs["live_boost_trim_kpa"] :]) & 0xFFFFFFFF

        ssm2_write_ext_b8(client, layout, base + offs["live_boost_trim_kpa"], trim_bytes)
        commit_pkt = struct.pack(">IIII", CMD_COMMIT, rev, args.mask & 0x0F, new_crc)
        commit_resp = ssm2_write_ext_b8(client, layout, base + offs["commit_cmd"], commit_pkt)
        if len(commit_resp) < 10:
            raise RuntimeError(f"Truncated commit confirmation: {commit_resp.hex()}")

        hdr2 = ssm2_read_bytes(client, layout, base, 36)
        _, mk2, r2, crc2, _, b2, w2, s2, f2 = struct.unpack(">IIIIIffff", hdr2)
        if r2 != rev + 1 or mk2 != (args.mask & 0x0F):
            raise RuntimeError(f"Commit readback mismatch: expected rev={rev+1} mask=0x{args.mask & 0x0F:X}, got rev={r2} mask=0x{mk2:X}")
        print(
            f"COMMITTED Rev #{r2} (CRC32=0x{crc2:08X}) | active_mask=0x{mk2:X} | "
            f"boost={b2:+.1f} kPa wgdc={w2:+.1f}% timing={s2:+.2f} deg fuel={f2:.3f}x"
        )


def main(argv: Optional[Sequence[str]] = None) -> int:
    p = argparse.ArgumentParser(description="AtlasMod v2.1 Transactional RTT CLI (Experimental / Bench-Pending)")
    p.add_argument("--profile", default="AE5R100V", choices=["AE5R100V", "AE5R200V"])
    p.add_argument("--iface", default="can1", help="SocketCAN interface (default: can1)")
    p.add_argument("--demo", action="store_true", help="Run against in-memory v2.1 RTT simulator")
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("status", help="Read AtlasMod v2.1 RTT header")
    sub.add_parser("disarm", help="Transactional disarm with readback verification")
    pt = sub.add_parser("trim", help="Push trims with IEEE CRC-32 transactional commit")
    pt.add_argument("--boost-kpa", type=float, default=0.0)
    pt.add_argument("--wgdc-pct", type=float, default=0.0)
    pt.add_argument("--timing-deg", type=float, default=0.0)
    pt.add_argument("--fuel-mult", type=float, default=1.0)
    pt.add_argument("--mask", type=lambda x: int(x, 0), default=0x04)

    args = p.parse_args(argv)
    layout = load_layout(args.profile)

    if args.demo:
        run_cmd(DemoRttClient(layout), layout, args)
        return 0

    with SocketCanBus(args.iface) as bus:
        run_cmd(RttIsoTpClient(bus, timeout_s=1.5), layout, args)
    return 0


if __name__ == "__main__":
    sys.exit(main())
