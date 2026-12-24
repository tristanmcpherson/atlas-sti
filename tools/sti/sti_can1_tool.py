#!/usr/bin/env python3
"""
Read-only 2015 USDM STI SocketCAN diagnostic & SSM2 logger CLI for Raspberry Pi (can1 @ 500 kbps).

Uses Python standard library only (AF_CAN / CAN_RAW + built-in ISO 15765-2 ISO-TP framing),
requiring no third-party Python packages, no J2534 drivers, and no OBDX Pro VX.

Strictly read-only at the transport boundary:
  - Allowed: Mode 09 04 (Cal ID), Mode 03/07 (read DTCs), Mode 01 (read PIDs),
             and whitelisted SSM2 0xA8 reads (standard + verified 2015 STI float RAM).
  - Blocked: Mode 04 (clear DTCs), 0x10/0x27/0x34/0x36/0x37/0xB0/0xB8/0x2E/0x3D writes.

Usage on Raspberry Pi (stop haldash-backend first if active on can1):
  sudo ip link set can1 up type can bitrate 500000
  python3 sti_can1_tool.py --iface can1 id
  python3 sti_can1_tool.py --iface can1 pressures --samples 5 --baro-kpa 100.5
  python3 sti_can1_tool.py --iface can1 tgv --samples 5 --csv tgv.csv
  python3 sti_can1_tool.py --iface can1 log --csv sti_log.csv --hz 20

Offline demo (works on Windows/Linux without CAN hardware):
  python3 sti_can1_tool.py --demo id
  python3 sti_can1_tool.py --demo pressures --samples 3 --baro-kpa 99.0
  python3 sti_can1_tool.py --demo tgv --samples 3
"""

from __future__ import annotations

import argparse
import csv
import math
import select
import socket
import struct
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Dict, Iterable, List, Optional, Sequence, Tuple

ECU_TX_ID = 0x7E0
ECU_RX_ID = 0x7E8
CAN_FRAME_FMT = "=IB3x8s"
CAN_FRAME_SIZE = struct.calcsize(CAN_FRAME_FMT)

KNOWN_CIDS: Dict[str, str] = {
    "AE5L500V": "2013 USDM STI (supported offline in Atlas-STI)",
    "AE5L700V": "2013 USDM STI (supported offline in Atlas-STI)",
    "AE5R100V": "2015 USDM STI (supported offline in Atlas-STI)",
    "AE5R101V": "2015 USDM STI (ID recognized; verify ROM dump before editing)",
    "AE5R200V": "2015 USDM STI (supported offline in Atlas-STI)",
    "AE5R300V": "2015 USDM STI (ID recognized; verify ROM dump before editing)",
    "AE5T110V": "2016 USDM STI",
    "AE5T200V": "2016 USDM STI",
    "AE5T300V": "2016 USDM STI",
    "AE5W200V": "2017 USDM STI",
    "AE5Z120V": "2018 USDM STI",
    "AE5Z120W": "2018 USDM STI Type RA",
    "AE5Z330V": "2019 USDM STI",
    "AE5Z510V00G": "2020 USDM STI",
    "AE5Z800A00G": "2021 USDM STI",
}

STI_2015_CIDS = {"AE5R100V", "AE5R101V", "AE5R200V", "AE5R300V"}

# Allowed OBD-II Mode 01 PIDs (read-only)
ALLOWED_MODE01_PIDS = {0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11}

# Allowed single-byte SSM2 standard parameter addresses (from RomRaider logger_STD_EN_v290.xml)
ALLOWED_SSM2_STANDARD_ADDRS = {
    0x000007,  # P1  Engine Load (Relative)
    0x000008,  # P2  Coolant Temp
    0x000009,  # P3  AF Correction #1
    0x00000A,  # P4  AF Learning #1
    0x00000D,  # P7  Manifold Absolute Pressure (1 kPa/count, caps at 255 kPa)
    0x00000E,  # P8  Engine Speed hi
    0x00000F,  # P8  Engine Speed lo
    0x000010,  # P9  Vehicle Speed
    0x000011,  # P10 Ignition Total Timing
    0x000012,  # P11 Intake Air Temp
    0x000013,  # P12 Mass Airflow hi
    0x000014,  # P12 Mass Airflow lo
    0x000015,  # P13 Throttle Opening Angle
    0x00001C,  # P17 Battery Voltage
    0x000022,  # P23 Knock Correction
    0x000023,  # P24 Atmospheric Pressure (1 kPa/count)
    0x000024,  # P25 Manifold Relative Pressure
    0x000030,  # P36 Primary Wastegate Duty Cycle
    0x000033,  # P39 TGV Position Sensor Right (D11)
    0x000034,  # P40 TGV Position Sensor Left  (D10)
    0x00003B,  # P47 Fuel Pump Duty Cycle
    0x000046,  # P58 A/F Sensor #1
    0x0000D0,  # P89 A/F Correction #3 (Rear O2)
    0x0000D1,  # P66 A/F Learning #3 (Rear O2)
    0x000108,  # P244 Secondary Air Piping Pressure (1 kPa/count, D9)
}

# Verified 2015 STI (AE5R100V / AE5R200V) read-only 4-byte float RAM addresses
# (SSM2 0xA8 reads 1 byte per 3-byte address, using 24-bit 0xFFxxxx RAM addressing!)
VERIFIED_FLOAT_RAM_BY_CID: Dict[str, Dict[str, int]] = {
    "AE5R100V": {
        "map_mmhg_f32": 0xFF64B8,   # 0xFFFF64B8: P7 MAP float (mmHg abs, uncapped >255 kPa!)
        "p24_mmhg_f32": 0xFF6BE8,   # 0xFFFF6BE8: P24 Atmospheric Pressure float (mmHg)
        "baro_eng_mmhg_f32": 0xFF6BE4,  # 0xFFFF6BE4: Internal engine-control baro float (mmHg)
        "p244_mmhg_f32": 0xFF4108,  # 0xFFFF4108: P244 Secondary Air Piping Pressure float (mmHg)
    },
    "AE5R200V": {
        "map_mmhg_f32": 0xFF64B8,   # 0xFFFF64B8: P7 MAP float (mmHg abs, uncapped >255 kPa!)
        "p24_mmhg_f32": 0xFF6BFC,   # 0xFFFF6BFC: P24 Atmospheric Pressure float (mmHg)
        "baro_eng_mmhg_f32": 0xFF6BF8,  # 0xFFFF6BF8: Internal engine-control baro float (mmHg)
        "p244_mmhg_f32": 0xFF4108,  # 0xFFFF4108: P244 Secondary Air Piping Pressure float (mmHg)
    },
}

MMHG_PER_KPA = 7.5006168
KPA_PER_PSI = 6.894757


class TransportError(RuntimeError):
    """Raised on CAN/ISO-TP framing, timeout, or read-only policy violation."""


class RawCanBus:
    """Abstract 11-bit CAN frame bus (implemented by Linux SocketCanBus and MockCanBus)."""

    def send_frame(self, can_id: int, data: bytes) -> None:
        raise NotImplementedError

    def recv_frame(self, timeout_s: float) -> Optional[Tuple[int, bytes]]:
        raise NotImplementedError

    def close(self) -> None:
        pass

    def __enter__(self) -> "RawCanBus":
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        self.close()


class SocketCanBus(RawCanBus):
    """Pure-stdlib Linux SocketCAN (AF_CAN / CAN_RAW) transport filtered strictly to ECU_RX_ID."""

    def __init__(self, iface: str, rx_id: int = ECU_RX_ID) -> None:
        if not hasattr(socket, "AF_CAN"):
            raise TransportError("Linux AF_CAN is unavailable on this OS (use --demo on Windows).")
        self.iface = iface
        self.sock = socket.socket(socket.AF_CAN, socket.SOCK_RAW, socket.CAN_RAW)
        # Filter kernel RX strictly to ECU response ID (0x7E8) so background Subaru vehicle traffic
        # on can1 never floods our ISO-TP receive loop.
        can_filter = struct.pack("=II", rx_id, 0x7FF)
        self.sock.setsockopt(socket.SOL_CAN_RAW, socket.CAN_RAW_FILTER, can_filter)
        self.sock.bind((iface,))

    def send_frame(self, can_id: int, data: bytes) -> None:
        if len(data) > 8:
            raise TransportError(f"CAN classic frame exceeds 8 bytes: {len(data)}")
        padded = data.ljust(8, b"\x00")
        frame = struct.pack(CAN_FRAME_FMT, can_id, 8, padded)
        self.sock.send(frame)

    def recv_frame(self, timeout_s: float) -> Optional[Tuple[int, bytes]]:
        if timeout_s <= 0:
            return None
        r, _, _ = select.select([self.sock], [], [], timeout_s)
        if not r:
            return None
        raw = self.sock.recv(CAN_FRAME_SIZE)
        if len(raw) != CAN_FRAME_SIZE:
            return None
        can_id, dlc, data = struct.unpack(CAN_FRAME_FMT, raw)
        can_id &= 0x1FFFFFFF
        return can_id, data[: min(dlc, 8)]

    def close(self) -> None:
        try:
            self.sock.close()
        except OSError:
            pass


def validate_readonly_payload(payload: bytes, calibration_id: Optional[str] = None) -> None:
    """Enforces strict read-only OBD-II / SSM2 allowlist before ANY byte hits the CAN bus."""
    if not payload:
        raise TransportError("Blocked empty ISO-TP payload.")
    sid = payload[0]
    if sid == 0x09:
        if len(payload) == 2 and payload[1] == 0x04:
            return
        raise TransportError(f"Blocked unsupported Mode 09 request: {payload.hex()}")
    if sid in (0x03, 0x07):
        if len(payload) == 1:
            return
        raise TransportError(f"Blocked malformed DTC read request: {payload.hex()}")
    if sid == 0x01:
        if len(payload) == 2 and payload[1] in ALLOWED_MODE01_PIDS:
            return
        raise TransportError(f"Blocked unsupported Mode 01 request: {payload.hex()}")
    if sid == 0xA8:
        if len(payload) < 5 or payload[1] != 0x00 or ((len(payload) - 2) % 3) != 0:
            raise TransportError(f"Blocked invalid SSM2 0xA8 payload: {payload.hex()}")
        if (len(payload) - 2) // 3 > 24:
            raise TransportError("Blocked oversized SSM2 0xA8 address list (>24 bytes).")
        allowed = set(ALLOWED_SSM2_STANDARD_ADDRS)
        if calibration_id and calibration_id in VERIFIED_FLOAT_RAM_BY_CID:
            for base in VERIFIED_FLOAT_RAM_BY_CID[calibration_id].values():
                for off in range(4):
                    allowed.add(base + off)
        for i in range(2, len(payload), 3):
            addr = (payload[i] << 16) | (payload[i + 1] << 8) | payload[i + 2]
            if addr not in allowed:
                raise TransportError(f"Blocked unwhitelisted SSM2 address 0x{addr:06X}.")
        return
    raise TransportError(
        f"Blocked non-read-only or unsupported service 0x{sid:02X} (strict read-only transport)."
    )


class IsoTpClient:
    """ISO 15765-2 (ISO-TP) single-frame + multi-frame client over RawCanBus."""

    def __init__(
        self,
        bus: RawCanBus,
        tx_id: int = ECU_TX_ID,
        rx_id: int = ECU_RX_ID,
        timeout_s: float = 1.5,
    ) -> None:
        self.bus = bus
        self.tx_id = tx_id
        self.rx_id = rx_id
        self.timeout_s = timeout_s
        self.bound_cid: Optional[str] = None

    def bind_calibration_id(self, cid: Optional[str]) -> None:
        self.bound_cid = cid

    def _drain_rx(self) -> None:
        while self.bus.recv_frame(0.0) is not None:
            pass

    def _send_isotp(self, payload: bytes) -> None:
        n = len(payload)
        if n <= 7:
            self.bus.send_frame(self.tx_id, bytes([n]) + payload)
            return
        if n > 4095:
            raise TransportError(f"ISO-TP payload too large: {n}")
        ff = bytes([0x10 | ((n >> 8) & 0x0F), n & 0xFF]) + payload[:6]
        self.bus.send_frame(self.tx_id, ff)
        pos = 6
        sn = 1
        while pos < n:
            bs, st_min_s = self._wait_flow_control()
            sent_in_block = 0
            while pos < n and (bs == 0 or sent_in_block < bs):
                chunk = payload[pos : pos + 7]
                self.bus.send_frame(self.tx_id, bytes([0x20 | (sn & 0x0F)]) + chunk)
                pos += len(chunk)
                sn = (sn + 1) & 0x0F
                sent_in_block += 1
                if st_min_s > 0 and pos < n:
                    time.sleep(st_min_s)

    def _wait_flow_control(self) -> Tuple[int, float]:
        deadline = time.monotonic() + self.timeout_s
        while True:
            rem = deadline - time.monotonic()
            if rem <= 0:
                raise TransportError("Timeout waiting for ISO-TP Flow Control from ECU.")
            frm = self.bus.recv_frame(rem)
            if frm is None:
                continue
            can_id, data = frm
            if can_id != self.rx_id or len(data) < 3:
                continue
            if (data[0] & 0xF0) != 0x30:
                continue
            fs = data[0] & 0x0F
            if fs == 1:  # WAIT
                continue
            if fs == 2:  # OVERFLOW
                raise TransportError("ECU returned ISO-TP Flow Control Overflow.")
            if fs != 0:
                raise TransportError(f"Unknown ISO-TP Flow Status 0x{fs:X}.")
            bs = data[1]
            st_raw = data[2]
            if st_raw <= 0x7F:
                st_min_s = st_raw / 1000.0
            elif 0xF1 <= st_raw <= 0xF9:
                st_min_s = (st_raw - 0xF0) / 10000.0
            else:
                st_min_s = 0.0
            return bs, st_min_s

    def _recv_isotp(self, deadline: float) -> bytes:
        while True:
            rem = deadline - time.monotonic()
            if rem <= 0:
                raise TransportError("Timeout waiting for ISO-TP response from ECU.")
            frm = self.bus.recv_frame(rem)
            if frm is None:
                continue
            can_id, data = frm
            if can_id != self.rx_id or not data:
                continue
            pci = data[0] & 0xF0
            if pci == 0x00:
                ln = data[0] & 0x0F
                if ln == 0 or ln > 7 or len(data) < 1 + ln:
                    raise TransportError(f"Malformed ISO-TP single frame: {data.hex()}")
                return data[1 : 1 + ln]
            if pci == 0x10:
                if len(data) < 2:
                    raise TransportError("Truncated ISO-TP first frame.")
                total = ((data[0] & 0x0F) << 8) | data[1]
                buf = bytearray(data[2:])
                # Send Flow Control: CTS, BS=0 (unlimited), STmin=0
                self.bus.send_frame(self.tx_id, bytes([0x30, 0x00, 0x00]))
                expected_sn = 1
                while len(buf) < total:
                    rem2 = deadline - time.monotonic()
                    if rem2 <= 0:
                        raise TransportError(
                            f"Timeout mid-multiframe ISO-TP RX ({len(buf)}/{total} bytes)."
                        )
                    cf = self.bus.recv_frame(rem2)
                    if cf is None:
                        continue
                    cid2, d2 = cf
                    if cid2 != self.rx_id or not d2:
                        continue
                    if (d2[0] & 0xF0) != 0x20:
                        continue
                    sn = d2[0] & 0x0F
                    if sn != (expected_sn & 0x0F):
                        raise TransportError(
                            f"ISO-TP CF sequence error: expected {expected_sn & 0x0F}, got {sn}."
                        )
                    buf.extend(d2[1:])
                    expected_sn = (expected_sn + 1) & 0x0F
                return bytes(buf[:total])

    def transact(self, payload: bytes, timeout_s: Optional[float] = None) -> bytes:
        validate_readonly_payload(payload, self.bound_cid)
        self._drain_rx()
        self._send_isotp(payload)
        req_sid = payload[0]
        deadline = time.monotonic() + (timeout_s if timeout_s is not None else self.timeout_s)
        while True:
            resp = self._recv_isotp(deadline)
            # Handle NRC 0x78 (Response Pending)
            if len(resp) >= 3 and resp[0] == 0x7F and resp[1] == req_sid and resp[2] == 0x78:
                deadline = max(deadline, time.monotonic() + 2.0)
                continue
            return resp


# ---------------------------------------------------------------------------
# High-level 2015 STI Read-Only Operations
# ---------------------------------------------------------------------------

def read_calibration_id(client: IsoTpClient) -> str:
    resp = client.transact(bytes([0x09, 0x04]))
    if len(resp) < 4 or resp[0] != 0x49 or resp[1] != 0x04:
        raise TransportError(f"Unexpected Mode 09 04 response: {resp.hex()}")
    # Format: 49 04 <num_cids> <16-byte ASCII padded with NUL/space> ...
    raw_ascii = resp[3:]
    # Take first NUL/space-trimmed printable ASCII token
    chars = []
    for b in raw_ascii:
        if b == 0:
            if chars:
                break
            continue
        if 0x20 <= b <= 0x7E:
            chars.append(chr(b))
    cid = "".join(chars).strip()
    if not cid:
        raise TransportError(f"Empty calibration ID in Mode 09 04 response: {resp.hex()}")
    client.bind_calibration_id(cid)
    return cid


def decode_obd_dtcs(raw_pairs: bytes) -> List[str]:
    prefixes = ("P", "C", "B", "U")
    out: List[str] = []
    for i in range(0, len(raw_pairs) - 1, 2):
        b0, b1 = raw_pairs[i], raw_pairs[i + 1]
        if b0 == 0 and b1 == 0:
            continue
        pref = prefixes[(b0 >> 6) & 0x03]
        d1 = (b0 >> 4) & 0x03
        d2 = b0 & 0x0F
        d3 = (b1 >> 4) & 0x0F
        d4 = b1 & 0x0F
        out.append(f"{pref}{d1}{d2:X}{d3:X}{d4:X}")
    return out


def read_dtcs(client: IsoTpClient, pending: bool = False) -> List[str]:
    sid = 0x07 if pending else 0x03
    resp = client.transact(bytes([sid]))
    expected = sid + 0x40
    if not resp or resp[0] != expected:
        raise TransportError(f"Unexpected Mode 0{sid} response: {resp.hex()}")
    # ISO 15765 CAN Mode 03/07 response: <43/47> <count> <2-byte DTCs...>
    if len(resp) < 2:
        return []
    count = resp[1]
    return decode_obd_dtcs(resp[2 : 2 + count * 2])


def ssm2_read_bytes(client: IsoTpClient, addrs: Sequence[int]) -> bytes:
    req = bytearray([0xA8, 0x00])
    for a in addrs:
        req.extend([(a >> 16) & 0xFF, (a >> 8) & 0xFF, a & 0xFF])
    resp = client.transact(bytes(req))
    if not resp or resp[0] != 0xE8:
        raise TransportError(f"Unexpected SSM2 0xA8 response: {resp.hex()}")
    data = resp[1:]
    if len(data) != len(addrs):
        raise TransportError(
            f"Truncated SSM2 0xA8 reply: got {len(data)} bytes, expected {len(addrs)}."
        )
    return data


def read_float_ram(client: IsoTpClient, base_24bit: int) -> float:
    raw = ssm2_read_bytes(client, [base_24bit, base_24bit + 1, base_24bit + 2, base_24bit + 3])
    return struct.unpack(">f", raw)[0]


@dataclass
class PressureSample:
    ts: float
    rpm: float
    map_kpa: float
    baro_kpa: float
    sec_air_kpa: float
    map_float_kpa: Optional[float] = None
    baro_eng_kpa: Optional[float] = None


def read_engine_off_pressures(client: IsoTpClient, cid: str) -> PressureSample:
    """Engine-off check matching Atlas StiInputCheck: rejects RPM != 0, reads P7, P24, P244."""
    if cid not in STI_2015_CIDS:
        raise TransportError(f"Engine-off pressure check expects a 2015 USDM STI ID, got '{cid}'.")
    # 1) RPM check first (P8 = 0x00000E..0F, raw/4 RPM)
    rpm_raw = ssm2_read_bytes(client, [0x00000E, 0x00000F])
    rpm = ((rpm_raw[0] << 8) | rpm_raw[1]) / 4.0
    if rpm != 0.0:
        raise TransportError(f"Engine-off pressure check requires 0 RPM; ECU reported {rpm:.1f} RPM.")
    # 2) P7 MAP + P24 Baro
    mb = ssm2_read_bytes(client, [0x00000D, 0x000023])
    # 3) P244 Secondary Air Piping Pressure (14864AA020 on D9)
    air = ssm2_read_bytes(client, [0x000108])

    map_f_kpa: Optional[float] = None
    baro_eng_kpa: Optional[float] = None
    if cid in VERIFIED_FLOAT_RAM_BY_CID:
        ram = VERIFIED_FLOAT_RAM_BY_CID[cid]
        map_f_kpa = read_float_ram(client, ram["map_mmhg_f32"]) / MMHG_PER_KPA
        baro_eng_kpa = read_float_ram(client, ram["baro_eng_mmhg_f32"]) / MMHG_PER_KPA

    return PressureSample(
        ts=time.time(),
        rpm=rpm,
        map_kpa=float(mb[0]),
        baro_kpa=float(mb[1]),
        sec_air_kpa=float(air[0]),
        map_float_kpa=map_f_kpa,
        baro_eng_kpa=baro_eng_kpa,
    )


@dataclass
class TgvSample:
    ts: float
    left_d10_v: float
    right_d11_v: float
    s3_ethanol_pct: float
    s3_rail_kpa_abs: float


def read_tgv_inputs(client: IsoTpClient, cid: str) -> TgvSample:
    """Reads P40 (D10 Left) and P39 (D11 Right) atomically in one SSM2 A8 frame."""
    if cid not in STI_2015_CIDS:
        raise TransportError(f"TGV input check expects a 2015 USDM STI ID, got '{cid}'.")
    raw = ssm2_read_bytes(client, [0x000034, 0x000033])
    left_v = raw[0] / 50.0
    right_v = raw[1] / 50.0
    eth = (left_v - 0.5) * 25.0 if 0.5 <= left_v <= 4.5 else float("nan")
    rail = (
        101.3 + (right_v - 0.5) * (791.0 - 101.3) / 4.0
        if 0.5 <= right_v <= 4.5
        else float("nan")
    )
    return TgvSample(
        ts=time.time(),
        left_d10_v=left_v,
        right_d11_v=right_v,
        s3_ethanol_pct=eth,
        s3_rail_kpa_abs=rail,
    )


def sample_log_row(client: IsoTpClient, cid: str, t0: float) -> Dict[str, float]:
    """High-speed SSM2 sample including uncapped 4-byte float MAP (0xFFFF64B8) when supported."""
    std_addrs = [
        0x00000E, 0x00000F,  # RPM
        0x00000D,            # P7 MAP (1-byte, caps 255 kPa)
        0x000023,            # P24 Baro
        0x000108,            # P244 Sec Air Pressure
        0x000008,            # P2 ECT
        0x000012,            # P11 IAT
        0x000015,            # P13 TPS
        0x000011,            # P10 Timing
        0x000022,            # P23 Knock Corr
        0x000030,            # P36 WGDC
        0x000034,            # P40 TGV-L (D10)
        0x000033,            # P39 TGV-R (D11)
        0x00003B,            # P47 Fuel Pump Duty
        0x000046,            # P58 Front A/F Lambda
        0x000009,            # P3 AF Corr #1
        0x00000A,            # P4 AF Learn #1
    ]
    float_base = VERIFIED_FLOAT_RAM_BY_CID.get(cid, {}).get("map_mmhg_f32")
    req_addrs = list(std_addrs)
    if float_base is not None:
        req_addrs.extend([float_base, float_base + 1, float_base + 2, float_base + 3])
    b = ssm2_read_bytes(client, req_addrs)
    rpm = ((b[0] << 8) | b[1]) / 4.0
    map_1b_kpa = float(b[2])
    baro_kpa = float(b[3])
    sec_air_kpa = float(b[4])
    ect_c = float(b[5] - 40)
    iat_c = float(b[6] - 40)
    tps_pct = b[7] * 100.0 / 255.0
    timing_deg = (b[8] - 128) / 2.0
    knock_deg = (b[9] - 128) / 2.0
    wgdc_pct = b[10] * 100.0 / 255.0
    tgv_l_v = b[11] / 50.0
    tgv_r_v = b[12] / 50.0
    fp_duty_pct = b[13] * 100.0 / 255.0
    af_lambda = b[14] / 128.0
    af_corr1_pct = (b[15] - 128) * 100.0 / 128.0
    af_learn1_pct = (b[16] - 128) * 100.0 / 128.0

    map_uncapped_kpa = map_1b_kpa
    if float_base is not None:
        mmhg = struct.unpack(">f", b[17:21])[0]
        map_uncapped_kpa = mmhg / MMHG_PER_KPA

    return {
        "t_s": round(time.monotonic() - t0, 4),
        "rpm": round(rpm, 2),
        "map_kpa_uncapped": round(map_uncapped_kpa, 2),
        "map_kpa_p7": round(map_1b_kpa, 1),
        "baro_kpa_p24": round(baro_kpa, 1),
        "sec_air_kpa_p244": round(sec_air_kpa, 1),
        "boost_psi_rel": round((map_uncapped_kpa - baro_kpa) / KPA_PER_PSI, 2),
        "ect_c": ect_c,
        "iat_c": iat_c,
        "tps_pct": round(tps_pct, 2),
        "timing_deg": round(timing_deg, 2),
        "knock_corr_deg": round(knock_deg, 2),
        "wgdc_pct": round(wgdc_pct, 2),
        "tgv_l_d10_v": round(tgv_l_v, 2),
        "tgv_r_d11_v": round(tgv_r_v, 2),
        "fp_duty_pct": round(fp_duty_pct, 2),
        "af1_lambda": round(af_lambda, 4),
        "af1_corr_pct": round(af_corr1_pct, 2),
        "af1_learn_pct": round(af_learn1_pct, 2),
    }


# ---------------------------------------------------------------------------
# Offline Simulated 2015 STI ECU (for --demo and unit tests)
# ---------------------------------------------------------------------------

class SimulatedStiCanBus(RawCanBus):
    """Simulates a 2015 USDM STI SH7058 ECU over ISO-TP on 0x7E0 -> 0x7E8."""

    def __init__(
        self,
        cid: str = "AE5R200V",
        rpm: float = 0.0,
        map_kpa: float = 99.4,
        baro_kpa: float = 99.0,
        sec_air_kpa: float = 98.8,
        baro_eng_kpa: float = 99.0,
        tgv_l_v: float = 3.46,
        tgv_r_v: float = 2.82,
        confirmed_dtcs: Sequence[int] = (0x2008, 0x2257),
        pending_dtcs: Sequence[int] = (0x0413,),
        inject_response_pending: bool = False,
    ) -> None:
        self.cid = cid
        self.rpm = rpm
        self.map_kpa = map_kpa
        self.baro_kpa = baro_kpa
        self.sec_air_kpa = sec_air_kpa
        self.baro_eng_kpa = baro_eng_kpa
        self.tgv_l_v = tgv_l_v
        self.tgv_r_v = tgv_r_v
        self.confirmed_dtcs = list(confirmed_dtcs)
        self.pending_dtcs = list(pending_dtcs)
        self.inject_response_pending = inject_response_pending
        self._rx_queue: List[Tuple[int, bytes]] = []
        self._rx_isotp_buf = bytearray()
        self._rx_isotp_total = 0
        self._rx_isotp_sn = 1
        self._tx_pending_cfs: List[bytes] = []

    def _enqueue_isotp(self, payload: bytes) -> None:
        if len(payload) <= 7:
            self._rx_queue.append((ECU_RX_ID, (bytes([len(payload)]) + payload).ljust(8, b"\x00")))
            return
        n = len(payload)
        ff = bytes([0x10 | ((n >> 8) & 0x0F), n & 0xFF]) + payload[:6]
        self._rx_queue.append((ECU_RX_ID, ff))
        pos = 6
        sn = 1
        self._tx_pending_cfs.clear()
        while pos < n:
            chunk = payload[pos : pos + 7]
            self._tx_pending_cfs.append((bytes([0x20 | (sn & 0x0F)]) + chunk).ljust(8, b"\x00"))
            pos += len(chunk)
            sn = (sn + 1) & 0x0F

    def _build_memory_map(self) -> Dict[int, int]:
        rpm_raw = int(round(self.rpm * 4.0))
        m: Dict[int, int] = {
            0x00000E: (rpm_raw >> 8) & 0xFF,
            0x00000F: rpm_raw & 0xFF,
            0x00000D: min(255, int(round(self.map_kpa))),
            0x000023: min(255, int(round(self.baro_kpa))),
            0x000108: min(255, int(round(self.sec_air_kpa))),
            0x000008: 88 + 40,   # 88 C ECT
            0x000012: 24 + 40,   # 24 C IAT
            0x000015: 0,         # 0% TPS
            0x000011: 128 + 30,  # +15 deg timing
            0x000022: 128,       # 0 deg knock corr
            0x000030: 0,         # 0% WGDC
            0x000034: int(round(self.tgv_l_v * 50.0)),
            0x000033: int(round(self.tgv_r_v * 50.0)),
            0x00003B: 85,        # ~33.3% FP duty
            0x000046: 128,       # lambda 1.000
            0x000009: 128,       # 0% STFT
            0x00000A: 128,       # 0% LTFT
        }
        ram = VERIFIED_FLOAT_RAM_BY_CID.get(self.cid)
        if ram:
            for key, kpa in [
                ("map_mmhg_f32", self.map_kpa),
                ("p24_mmhg_f32", self.baro_kpa),
                ("baro_eng_mmhg_f32", self.baro_eng_kpa),
                ("p244_mmhg_f32", self.sec_air_kpa),
            ]:
                fb = struct.pack(">f", kpa * MMHG_PER_KPA)
                for i, bv in enumerate(fb):
                    m[ram[key] + i] = bv
        return m

    def _handle_isotp_request(self, req: bytes) -> None:
        if self.inject_response_pending:
            self._enqueue_isotp(bytes([0x7F, req[0], 0x78]))
        sid = req[0]
        if sid == 0x09 and req[1] == 0x04:
            cid_bytes = self.cid.encode("ascii").ljust(16, b"\x00")
            self._enqueue_isotp(bytes([0x49, 0x04, 0x01]) + cid_bytes)
        elif sid in (0x03, 0x07):
            dtcs = self.pending_dtcs if sid == 0x07 else self.confirmed_dtcs
            out = bytearray([sid + 0x40, len(dtcs)])
            for code in dtcs:
                out.extend([(code >> 8) & 0xFF, code & 0xFF])
            self._enqueue_isotp(bytes(out))
        elif sid == 0xA8 and len(req) >= 5 and req[1] == 0x00:
            mem = self._build_memory_map()
            out = bytearray([0xE8])
            for i in range(2, len(req), 3):
                addr = (req[i] << 16) | (req[i + 1] << 8) | req[i + 2]
                out.append(mem.get(addr, 0))
            self._enqueue_isotp(bytes(out))
        else:
            self._enqueue_isotp(bytes([0x7F, sid, 0x11]))

    def send_frame(self, can_id: int, data: bytes) -> None:
        if can_id != ECU_TX_ID:
            return
        pci = data[0] & 0xF0
        if pci == 0x30:  # Flow control from tester -> release queued CFs
            for cf in self._tx_pending_cfs:
                self._rx_queue.append((ECU_RX_ID, cf))
            self._tx_pending_cfs.clear()
            return
        if pci == 0x00:
            ln = data[0] & 0x0F
            self._handle_isotp_request(data[1 : 1 + ln])
        elif pci == 0x10:
            self._rx_isotp_total = ((data[0] & 0x0F) << 8) | data[1]
            self._rx_isotp_buf = bytearray(data[2:])
            self._rx_isotp_sn = 1
            # Reply Flow Control CTS
            self._rx_queue.append((ECU_RX_ID, bytes([0x30, 0x00, 0x00]).ljust(8, b"\x00")))
        elif pci == 0x20:
            self._rx_isotp_buf.extend(data[1:])
            if len(self._rx_isotp_buf) >= self._rx_isotp_total:
                req = bytes(self._rx_isotp_buf[: self._rx_isotp_total])
                self._rx_isotp_buf.clear()
                self._rx_isotp_total = 0
                self._handle_isotp_request(req)

    def recv_frame(self, timeout_s: float) -> Optional[Tuple[int, bytes]]:
        if self._rx_queue:
            return self._rx_queue.pop(0)
        return None


# ---------------------------------------------------------------------------
# CLI Entrypoint
# ---------------------------------------------------------------------------

def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(
        description="Read-only 2015 USDM STI SocketCAN diagnostic & SSM2 logger (RPi can1 @ 500 kbps)."
    )
    parser.add_argument("--iface", default="can1", help="SocketCAN interface (default: can1)")
    parser.add_argument("--demo", action="store_true", help="Run against simulated AE5R200V ECU (no CAN hardware)")
    parser.add_argument("--timeout", type=float, default=1.5, help="ISO-TP timeout in seconds (default: 1.5)")

    sub = parser.add_subparsers(dest="cmd", required=True)
    sub.add_parser("id", help="Read calibration ID (Mode 09 04) and stored/pending DTCs (read-only)")

    p_pres = sub.add_parser("pressures", help="Engine-off pressure check (RPM=0, P7 MAP, P24 Baro, P244 Sec-Air)")
    p_pres.add_argument("--samples", type=int, default=5, help="Number of samples (default: 5)")
    p_pres.add_argument("--baro-kpa", type=float, default=None, help="Independent local barometer (kPa abs) for comparison")

    p_tgv = sub.add_parser("tgv", help="Atomic TGV voltage check (P40 D10 Left / P39 D11 Right + S3 C109 comparison)")
    p_tgv.add_argument("--samples", type=int, default=5, help="Number of samples (default: 5)")
    p_tgv.add_argument("--csv", type=Path, default=None, help="Optional CSV output path")

    p_log = sub.add_parser("log", help="High-speed SSM2 CAN logger (includes uncapped >255 kPa float MAP)")
    p_log.add_argument("--csv", type=Path, required=True, help="CSV output path")
    p_log.add_argument("--hz", type=float, default=15.0, help="Target sample rate Hz (default: 15)")
    p_log.add_argument("--seconds", type=float, default=0.0, help="Stop after N seconds (0 = until Ctrl+C)")

    args = parser.parse_args(argv)
    bus: RawCanBus = SimulatedStiCanBus() if args.demo else SocketCanBus(args.iface)

    with bus:
        client = IsoTpClient(bus, timeout_s=args.timeout)
        cid = read_calibration_id(client)
        desc = KNOWN_CIDS.get(cid, "Unknown calibration ID")
        print(f"ECU Calibration ID : {cid}  ({desc})")

        if args.cmd == "id":
            confirmed = read_dtcs(client, pending=False)
            pending = read_dtcs(client, pending=True)
            print(f"Confirmed DTCs (03): {', '.join(confirmed) if confirmed else 'None'}")
            print(f"Pending DTCs   (07): {', '.join(pending) if pending else 'None'}")
            if "P2257" in confirmed or "P2257" in pending:
                print("  NOTE: P2257 active -> stock ROM locks internal engine baro to 760 mmHg (101.3 kPa).")
            return 0

        if args.cmd == "pressures":
            print("\nEngine-Off Pressures (RPM must be 0):")
            for i in range(args.samples):
                s = read_engine_off_pressures(client, cid)
                extra = ""
                if s.map_float_kpa is not None and s.baro_eng_kpa is not None:
                    extra = f" | float MAP={s.map_float_kpa:6.2f}  eng_baro={s.baro_eng_kpa:6.2f}"
                ref = ""
                if args.baro_kpa is not None:
                    ref = f" | d(P244-ref)={s.sec_air_kpa - args.baro_kpa:+.2f}"
                print(
                    f"  [{i+1}/{args.samples}] RPM={s.rpm:4.0f} | "
                    f"P7 MAP={s.map_kpa:5.1f} kPa | P24 Baro={s.baro_kpa:5.1f} kPa | "
                    f"P244 SecAir(D9)={s.sec_air_kpa:5.1f} kPa{extra}{ref}"
                )
                if i + 1 < args.samples:
                    time.sleep(0.2)
            return 0

        if args.cmd == "tgv":
            rows = []
            print("\nTGV Inputs (D10 Left / D11 Right — S3 C109 comparison is display-only):")
            for i in range(args.samples):
                s = read_tgv_inputs(client, cid)
                eth_s = f"{s.s3_ethanol_pct:5.1f}%" if not math.isnan(s.s3_ethanol_pct) else "OOR  "
                rail_s = f"{s.s3_rail_kpa_abs:6.1f} kPa" if not math.isnan(s.s3_rail_kpa_abs) else "OOR       "
                print(
                    f"  [{i+1}/{args.samples}] D10(P40)={s.left_d10_v:4.2f} V (S3 eth {eth_s}) | "
                    f"D11(P39)={s.right_d11_v:4.2f} V (S3 rail {rail_s})"
                )
                rows.append({
                    "timestamp": f"{s.ts:.3f}",
                    "tgv_l_d10_v": f"{s.left_d10_v:.2f}",
                    "tgv_r_d11_v": f"{s.right_d11_v:.2f}",
                    "s3_ethanol_pct": "" if math.isnan(s.s3_ethanol_pct) else f"{s.s3_ethanol_pct:.2f}",
                    "s3_rail_kpa_abs": "" if math.isnan(s.s3_rail_kpa_abs) else f"{s.s3_rail_kpa_abs:.2f}",
                })
                if i + 1 < args.samples:
                    time.sleep(0.2)
            if args.csv:
                with args.csv.open("w", newline="", encoding="utf-8") as f:
                    w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
                    w.writeheader()
                    w.writerows(rows)
                print(f"Saved {len(rows)} rows to {args.csv}")
            return 0

        if args.cmd == "log":
            period = 1.0 / max(1.0, args.hz)
            t0 = time.monotonic()
            count = 0
            first = sample_log_row(client, cid, t0)
            with args.csv.open("w", newline="", encoding="utf-8") as f:
                w = csv.DictWriter(f, fieldnames=list(first.keys()))
                w.writeheader()
                w.writerow(first)
                count += 1
                print(f"Logging {cid} to {args.csv} at {args.hz:.1f} Hz (Ctrl+C to stop)...")
                try:
                    while True:
                        if args.seconds > 0 and (time.monotonic() - t0) >= args.seconds:
                            break
                        t_next = time.monotonic() + period
                        row = sample_log_row(client, cid, t0)
                        w.writerow(row)
                        count += 1
                        if count % max(1, int(args.hz)) == 0:
                            f.flush()
                            print(
                                f"  t={row['t_s']:6.2f}s RPM={row['rpm']:6.0f} "
                                f"MAP={row['map_kpa_uncapped']:6.2f} kPa "
                                f"Baro={row['baro_kpa_p24']:5.1f} "
                                f"D10={row['tgv_l_d10_v']:4.2f}V D11={row['tgv_r_d11_v']:4.2f}V"
                            )
                        sleep_s = t_next - time.monotonic()
                        if sleep_s > 0:
                            time.sleep(sleep_s)
                except KeyboardInterrupt:
                    pass
            print(f"Stopped. Wrote {count} rows to {args.csv}")
            return 0

    return 0


if __name__ == "__main__":
    sys.exit(main())
