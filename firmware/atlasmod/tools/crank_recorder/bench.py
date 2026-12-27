#!/usr/bin/env python3
"""Rebuild and bound the isolated 30-degree SH-2E monitor. No vehicle inputs or ROM required."""

import argparse
import hashlib
import json
import re
import struct
import subprocess
import sys
import tempfile
from functools import lru_cache
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
RESOURCE = ROOT / "java/src/main/resources/sti/crank-recorder/v1.hex.txt"
sys.dont_write_bytecode = True
sys.path.insert(0, str(ROOT / "tools/sti"))
from sh2e_emu import Sh2eEmulator

PC, STATE, SIZE = 0x10000, 0xffff2000, 2328


def check(ok, message):
    if not ok:
        raise ValueError(message)


def longest_path(listing):
    """Count both paths of each conditional branch, including every SH delay slot."""
    instructions = {}
    for line in listing.splitlines():
        m = re.match(r"^\s*([\da-f]+):\s+[\da-f]{2} [\da-f]{2}\s+(\S+)\s*(.*)$", line)
        if m:
            instructions[int(m[1], 16)] = m[2], m[3]

    linear = {"mov.l", "mov.b", "mov.w", "mov", "add", "extu.b", "extu.w", "tst", "and",
              "or", "cmp/hi", "cmp/eq", "cmp/hs", "sub", "shll2", "mul.l", "sts", "nop"}
    visiting = set()

    @lru_cache(maxsize=None)
    def count(pc):
        check(pc not in visiting and pc in instructions, f"Unbounded or unresolved path at {pc:#x}")
        visiting.add(pc)
        op, args = instructions[pc]
        if op in ("rts", "bra", "bt.s", "bf.s"):
            check(instructions[pc + 2][0] in linear, f"Unsupported delay slot at {pc + 2:#x}")
        if op == "rts":
            n = 2
        elif op == "bra":
            n = 2 + count(int(args.split()[0], 16))
        elif op in ("bt", "bf", "bt.s", "bf.s"):
            cost = 2 if op.endswith(".s") else 1
            n = cost + max(count(pc + cost * 2), count(int(args.split()[0], 16)))
        else:
            check(op in linear, f"Unexpected instruction {op} at {pc:#x}")
            n = 1 + count(pc + 2)
        visiting.remove(pc)
        return n

    return count(PC)


def build(out):
    with tempfile.TemporaryDirectory() as d:
        elf, raw = Path(d) / "crank.elf", Path(d) / "crank.raw"
        subprocess.run(["sh-elf-gcc", "-m2e", "-mb", "-Os", "-std=c99", "-ffreestanding",
                        "-fno-builtin", "-fno-common", "-Wall", "-Wextra", "-Werror", HERE / "crank.c",
                        "-nostdlib", "-Wl,-Ttext=0x10000,-e,_crank_edge", "-o", elf], check=True)
        subprocess.run(["sh-elf-objcopy", "-O", "binary", "-j", ".text", elf, raw], check=True)
        listing = subprocess.check_output(["sh-elf-objdump", "-d", elf], text=True)
        check("00010000 <_crank_edge>:" in listing, "Unexpected monitor entry point")
        code = raw.read_bytes()
    if out:
        check(out.resolve() != RESOURCE.resolve(), "Use a scratch file for the candidate payload")
        with out.open("x", encoding="ascii") as f:
            for i in range(0, len(code), 48):
                f.write(code[i:i + 48].hex() + "\n")
    check(code == bytes.fromhex(RESOURCE.read_text(encoding="ascii")), "Rebuild differs from packaged program")
    return code, longest_path(listing)


def verify(code, limit):
    image = bytearray(1 << 20)
    image[PC:PC + len(code)] = code
    stats = {"max_steps": 0, "max_stack": 0, "calls": 0}

    def call(cpu, timer, ordinal, flags, expected):
        r = cpu.call(PC, {4: STATE, 5: timer, 6: ordinal, 7: flags}, max_steps=160, record_writes=True)
        check(r.r0 == expected and not r.clobbered_regs and r.steps <= limit, f"Unexpected call {r}")
        stats["max_steps"] = max(stats["max_steps"], r.steps)
        stats["max_stack"] = max(stats["max_stack"], r.max_stack_depth)
        stats["calls"] += 1
        for pc, addr, width in r.writes:
            check(STATE <= addr and addr + width <= STATE + SIZE or
                  0xffffbfa0 - 20 <= addr and addr + width <= 0xffffbfa0,
                  f"Out-of-bounds write at {pc:#x}")

    for cycles in (48, 105):
        cpu = Sh2eEmulator(image)
        timer = 0xfffff000
        call(cpu, timer, 0, 0x57, 0)
        slots = [0] * (48 * 24)
        for i in range(cycles * 24):
            dt = 4500 + i % 101
            slots[i % len(slots)] = dt
            timer = (timer + dt) & 0xffffffff
            # Cover same-edge freeze on ring wrap, and request persistence across a full candidate cycle.
            stop_at = cycles * 24 - (1 if cycles == 48 else 24)
            flags = 0x40 | (i % 24) | (0x80 if i == stop_at else 0)
            call(cpu, timer, i + 1, flags, int(i + 1 == cycles * 24))
        expected = struct.pack(">4I2H4B1152H", 0x43524e47, cycles * 24, timer, dt,
                               cycles % 48, 48, 0, 0, 1, 0, *slots)
        call(cpu, timer + 4500, cycles * 24 + 1, 0x40, 1)
        check(cpu.ram[0x2000:0x2000 + SIZE] == expected, "Frozen ring byte mismatch")

    for timer, ordinal, flags, status in [(9000, 2, 0x01, 2), (9000, 3, 0x41, 4),
                                          (9000, 2, 0x42, 4), (4500, 2, 0x41, 5),
                                          (70036, 2, 0x41, 5), (13500, 2, 0x41, 6)]:
        cpu = Sh2eEmulator(image)
        call(cpu, 0, 0, 0x57, 0)
        call(cpu, 4500, 1, 0x40, 0)
        call(cpu, timer, ordinal, flags, status)
        call(cpu, 9000, 2, 0x41, status)
        check(cpu.read_u32(STATE + 4) == 1, "Lost sequence accepted")
    cpu = Sh2eEmulator(image)
    call(cpu, 0, 0, 0x40, 3)
    cpu = Sh2eEmulator(image)
    call(cpu, 0, 0, 0x57, 0)
    for i in range(24):
        call(cpu, 4500 * (i + 1), i + 1, 0x40 | i | (0x80 if i == 0 else 0), 7 if i == 23 else 0)
    return stats


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, help="Optional fresh scratch .txt path for rebuilt hex")
    args = parser.parse_args()
    code, limit = build(args.candidate)
    stats = verify(code, limit)
    print(json.dumps({"code_sha256": hashlib.sha256(code).hexdigest(), "code_bytes": len(code),
                      "state_bytes": SIZE, "path_upper_bound_instructions": limit, **stats}, indent=2))


if __name__ == "__main__":
    main()
