#!/usr/bin/env python3
"""Verify the isolated v2.1 recorder on the Atlas SH-2E emulator. No vehicle ROM or I/O."""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import struct
import subprocess
import sys
import tempfile
import textwrap
from dataclasses import dataclass
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
REPO = ROOT.parents[1]
PAYLOAD = REPO / "java/src/main/resources/sti/recorder/v21.hex.txt"
sys.dont_write_bytecode = True
sys.path.insert(0, str(REPO / "tools/sti"))
from sh2e_emu import Sh2eEmulator

ENTRY = 0x10000
INPUT, BOX, STATE = 0x1000, 0x2000, 0x3000  # offsets in the emulator's private 64 KiB RAM
HEADER = struct.Struct(">4s5I")
FRAME = struct.Struct(">I6fHBB")
COMMAND = struct.Struct(">I6fIfBB2x")
MASK = 0xffffffff
COLUMNS = ["tick", "rpm", "map_kpa", "lambda", "timing_delta_deg", "diff_fp_kpa",
           "fbkc_deg", "faults", "active_mode", "slip_pct"]


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def check(ok, message):
    if not ok:
        raise ValueError(message)


def build(out):
    """Link exactly the adapter, recorder, math support and compiler helpers, with no startup code."""
    compiler = "sh-elf-gcc"
    print(subprocess.check_output([compiler, "--version"], text=True).splitlines()[0])
    with tempfile.TemporaryDirectory() as temp:
        elf, data = Path(temp) / "test.elf", Path(temp) / "test.raw"
        subprocess.run([
            compiler, "-m2e", "-mb", "-Os", "-std=c99", "-ffreestanding", "-fno-builtin",
            "-fno-common", "-ffunction-sections", "-fdata-sections", "-Wall", "-Wextra", "-Werror",
            "-I", ROOT / "include", HERE / "recorder.c", ROOT / "src/atlasmod_math.c",
            ROOT / "src/atlasmod_nextgen.c", "-nostdlib", "-lgcc", "-T", HERE / "recorder.ld",
            "-Wl,--gc-sections", "-o", elf
        ], check=True)
        subprocess.run(["sh-elf-objcopy", "-O", "binary", "-j", ".text", elf, data], check=True)
        code = data.read_bytes()
    (out / PAYLOAD.name).write_text("\n".join(textwrap.wrap(code.hex(), 96)) + "\n", encoding="ascii")
    return code


@dataclass(frozen=True)
class Tick:
    tick: int
    rpm: float = 4100
    map_kpa: float = 240
    lam: float = 0.8125
    timing: float = 0
    diff: float = 400
    fbkc: float = 0
    faults: int = 0
    mode: int = 0
    slip: float = 0
    clear: int = 0

    def values(self):
        return self.rpm, self.map_kpa, self.lam, self.timing, self.diff, self.fbkc

    def frame(self):
        return FRAME.pack(self.tick, *self.values(), self.faults, self.mode,
                          int(max(0, min(255, self.slip * 2))))


class Machine:
    def __init__(self, code):
        rom = bytearray(0x100000)
        rom[ENTRY:ENTRY + len(code)] = code
        self.cpu = Sh2eEmulator(rom)
        self.count = 0
        self.max_stack = 0

    def step(self, t):
        cpu = self.cpu
        COMMAND.pack_into(cpu.ram, INPUT, t.tick, *t.values(), t.faults, t.slip, t.mode, t.clear)
        call = cpu.call(ENTRY, {4: 0xffff0000 + INPUT, 5: 0xffff0000 + BOX,
                                6: 0xffff0000 + STATE, 7: int(self.count == 0)},
                        max_steps=20000, check_abi=True, record_writes=True)
        check(not call.clobbered_regs, f"ABI failure: {call.clobbered_regs}")
        self.max_stack = max(self.max_stack, call.max_stack_depth)
        for pc, addr, size in call.writes:
            off = addr - 0xffff0000
            check((BOX <= off and off + size <= BOX + 536) or
                  (STATE <= off and off + size <= STATE + 2048) or
                  (0xbfa0 - call.max_stack_depth <= off and off + size <= 0xbfa0),
                  f"Unexpected write from {pc:#x} to {addr:#x}")
        self.count += 1
        check(call.r0 in (0, 1) and call.r0 == cpu.read_u32(0xffff0000 + BOX + 4),
              f"Bad recorder result on tick {t.tick}")
        return call.r0 == 1

    def dump(self):
        return bytes(self.cpu.ram[BOX:BOX + 536])

    def evidence(self):
        data = self.dump()
        magic, frozen, reason, trigger, index, remaining = HEADER.unpack_from(data)
        check(magic == b"BBOX" and frozen == 1 and remaining == 0, "No frozen capture")
        return {"bytes": len(data), "sha256": sha(data), "trigger_reason": reason, "trigger_tick": trigger,
                "next_slot": index, "ticks_executed": self.count, "instructions": self.cpu.steps,
                "max_stack_bytes": self.max_stack}


def pressure(i):
    # Synthetic post-arbitration signals. Trigger is explicit, not derived from a pressure threshold.
    sag = max(0, min(35, i - 183, 263 - i))
    alert = 213 <= i < 233
    return Tick(i, 2550 + 11 * i, 130 + 0.5 * min(245, i), 0.796875 + sag / 256,
                -4.5 if alert else 0, 400 - 4 * sag, 0,
                0x0c if alert else 0x08 if i >= 233 else 0, 2 if alert else 0, 1.75)


def knock(i):
    return Tick(i, 2950 + 9 * i, 140 + 0.5 * min(180, i), 0.8125, -2 if i >= 171 else 0,
                394 + i % 7, -3 if 171 <= i < 196 else 0, 0x20 if 171 <= i < 196 else 0)


def partial(i):
    # An early overboost pulse, shorter than the sampling period.
    return Tick(i, faults=0x10 if i == 2 else 0)


def rollover(i):
    # Nonzero RPM distinguishes a real tick-zero frame from a zero-filled unused slot.
    return Tick((i - 211) & MASK, faults=0x80 if i == 187 else 0)


CASES = {
    "pressure": (pressure, 2, 213, 260),
    "knock": (knock, 1, 171, 220),
    "partial": (partial, 4, 2, 50),
    "rollover": (rollover, 3, MASK - 23, 231)
}


def run_case(code, name, case):
    func, reason, trigger, freeze_at = case
    machine = Machine(code)
    sampled = []
    for i in range(1, freeze_at + 1):
        t = func(i)
        if t.tick % 10 == 0:
            sampled.append(t)
        check(machine.step(t) == (i == freeze_at), f"{name}: unexpected freeze state at input {i}")
    index = len(sampled) % 16
    # Build expected wire bytes from the known stimulus, independently of emulated memory.
    expected = bytearray(HEADER.pack(b"BBOX", 1, reason, trigger, index, 0) + bytes(512))
    for j, t in enumerate(sampled):
        offset = 24 + (j % 16) * 32
        expected[offset:offset + 32] = t.frame()
    data = machine.dump()
    check(data == expected, f"{name}: wire mismatch at byte " +
          str(next((j for j, (a, b) in enumerate(zip(data, expected)) if a != b), -1)))
    evidence = machine.evidence()
    evidence.update(first_tick=sampled[-16:][0].tick, last_tick=sampled[-1].tick,
                    samples=min(16, len(sampled)))
    machine.step(Tick((sampled[-1].tick + 10) & MASK, faults=0x1000))
    check(machine.dump() == data, f"{name}: capture mutated after freeze")
    return data, evidence


def check_edges(code):
    # Simultaneous triggers exercise the firmware's actual priority. Held clear is consumed once.
    m = Machine(code)
    for i in range(1, 51):
        m.step(Tick(i, faults=0xffff, fbkc=-6, mode=2, slip=140))
    check(m.evidence()["trigger_reason"] == 2, "FP should precede simultaneous triggers")
    check(m.dump()[55] == 255, "slip encoding should saturate")
    for i in range(51, 101):
        m.step(Tick(i, faults=0x1000 if i == 54 else 0, clear=1))
    check(m.evidence()["trigger_tick"] == 54 and m.evidence()["trigger_reason"] == 7,
          "Held clear must not disarm a later trigger")
    check(FRAME.unpack_from(m.dump(), 24)[0] == 10, "Rearm should retain pre-clear history")
    for fault, reason in ((0x4000, 5), (0x0200, 6)):
        m = Machine(code)
        m.step(Tick(10, faults=fault))
        check(HEADER.unpack_from(m.dump())[2] == reason, f"Missing trigger {reason}")
    m = Machine(code)
    for i in range(1, 171):
        m.step(Tick(i, faults=0x08, fbkc=-2.99))
    check(HEADER.unpack_from(m.dump())[1:3] == (0, 0), "latched-only fault or small FBKC triggered")


def from_csv(code, source):
    """Consume normalized recorder inputs. No interpolation or implicit fault detection."""
    m = Machine(code)
    previous = None
    with source.open(encoding="utf-8-sig", newline="") as fh:
        reader = csv.reader(fh, strict=True)
        check(next(reader, None) == COLUMNS, "Expected exactly: " + ",".join(COLUMNS))
        for line, row in enumerate(reader, 2):
            check(len(row) == len(COLUMNS), f"Bad width at line {line}")
            t = Tick(int(row[0]), *map(float, row[1:7]), int(row[7], 0), int(row[8]), float(row[9]))
            check(0 <= t.tick <= MASK and (previous is None or t.tick == ((previous + 1) & MASK)),
                  f"Missing or duplicate tick at line {line}")
            check(0 <= t.rpm <= 12000 and 0 <= t.faults <= 65535 and 0 <= t.mode <= 10 and
                  all(math.isfinite(x) and abs(x) < 1e20 for x in (*t.values(), t.slip)),
                  f"Invalid input at line {line}")
            previous = t.tick
            if m.step(t):
                return m.dump(), m.evidence()
    raise ValueError("Input ended without freezing. Check trigger flags and post-trigger coverage.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path, help="Local test output directory")
    parser.add_argument("--build", action="store_true", help="Rebuild isolated recorder and compare to resource")
    parser.add_argument("--csv", type=Path, help="Optional normalized tick stream")
    args = parser.parse_args()
    if args.csv:
        names = [*(name + ".bbox" for name in CASES), "external.bbox", "verification.json", PAYLOAD.name]
        if any(args.csv.resolve() == (args.out / name).resolve() for name in names):
            parser.error("The input file must be separate from the generated outputs")
    if (args.out / PAYLOAD.name).resolve() == PAYLOAD.resolve():
        parser.error("Choose a scratch directory outside the packaged resource folder")
    args.out.mkdir(exist_ok=True, parents=True)
    code = bytes.fromhex(PAYLOAD.read_text(encoding="ascii"))
    if args.build:
        rebuilt = build(args.out)
        check(rebuilt == code, f"Rebuild differs ({sha(rebuilt)}). Review the compiler and sources.")
    output = {"provenance": "SH-2E simulation of the AtlasMod v2.1 recorder with synthetic test inputs",
              "nominal_hz": 100, "code_bytes": len(code), "code_sha256": sha(code),
              "cases": {}}
    external = from_csv(code, args.csv) if args.csv else None
    check_edges(code)
    for name, case in CASES.items():
        data, evidence = run_case(code, name, case)
        (args.out / (name + ".bbox")).write_bytes(data)
        output["cases"][name] = evidence
    if external:
        data, evidence = external
        evidence["provenance"] = "SH-2E simulation from externally supplied normalized tick inputs"
        (args.out / "external.bbox").write_bytes(data)
        output["external"] = evidence
    report = json.dumps(output, indent=2)
    (args.out / "verification.json").write_text(report + "\n", encoding="utf-8")
    print(report)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, csv.Error, subprocess.CalledProcessError) as e:
        sys.exit(f"Recorder bench failed: {e}")
