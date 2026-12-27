"""Independent read-only probes for the stock 2015 STI crank and roughness paths.

python -B verify.py <directory-with-AE5R100V.hex-and-AE5R200V.hex> <trusted-atlas-checkout>

The only executed SH instructions run in the Atlas Python emulator. No target,
adapter, firmware patches, log uploads or emulator modifications are involved.
"""

import argparse
import hashlib
import json
from pathlib import Path
import struct
import sys

from romview import Rom, signed


def check(condition, message):
    if not condition:
        raise ValueError(message)


def single(value):
    return struct.unpack(">f", struct.pack(">f", value))[0]


def call(cpu, pc, *args):
    report = cpu.call(pc, r_args={4 + n: arg for n, arg in enumerate(args)}, max_steps=2_000)
    check(not report.clobbered_regs and report.stack_delta == 0, f"ABI fault at 0x{pc:06x}")
    return report.r0


def inspect(rom, emulator):
    later = rom.revision == "200"
    code = 0x1bc if later else 0
    data = 0x14 if later else 0
    table = 0xea3b8 if later else 0xea21c

    def literal(pc, expected):
        result = rom.literal(pc)
        check(result is not None and result[1] == expected, f"literal at 0x{pc:06x}")

    def bsr(pc, target):
        op = rom.u16(pc)
        check(op >> 12 == 0xb and pc + 4 + 2 * signed(op & 0xfff, 12) == target,
              f"branch at 0x{pc:06x}")

    # VBR -> vector -> interrupt entry -> channel 10 event -> gated crank subroutine.
    literal(0xf9b2, 0xffc50)
    check(rom.u16(0xf9b4) == 0x422e, "ldc r2,vbr")
    check(rom.u32(0xffc50 + 4 * 178) == 0x282c, "CMI10B vector 178")
    literal(0x2836, 0xf294)
    literal(0xf29c, 0x701c)
    bsr(0x7030, 0x7290)
    literal(0x7294, 0xffff4184)
    literal(0x7296, 0xfffff434)
    literal(0x72a4, 0xfffff6d0)
    bsr(0x72a8, 0x731a)
    literal(0x72dc, 0x118c9)
    marks = [n for n in range(36) if rom.data[0x118c9 + 2 * n] & 128]
    check(marks == list(range(0, 36, 3)), "30-degree selection table")
    bsr(0x7784, 0x7a72)
    literal(0x7794, 0x11918)
    check(list(rom.data[0x11918:0x11930]) == [
        i // 6 if i % 6 == 0 else 255 for i in range(24)
    ], "180-degree event ordinals")
    literal(0xe43c, 0x52980 + code)
    literal(0x52994 + code, 0x29a4a + code)
    literal(0x810f2 + code, 0xc66f7 if later else 0xc66e7)
    literal(0x810ee + code, 0xc66f9 if later else 0xc66e9)
    setup = 0xc66f7 if later else 0xc66e7
    check((rom.data[setup], rom.data[setup + 2]) == (11, 9), "primary speed window")
    check(rom.f32(0x7b70) == 120_000_000 and rom.f32(0xbdb8) == 6_666_666,
          "speed gains")
    literal(0x6894e + code, table)

    def new_cpu():
        return emulator(rom.data)

    # Verify the 360° decoder with synthetic captures beginning on every retained tooth.
    # Set mode 2 only to isolate the crank state machine from the asynchronous cam path.
    missing = {13, 14, 16, 17, 31, 32}
    first_locks = []
    post_lock = 0
    for start in range(36):
        if start in missing:
            continue
        cpu = new_cpu()
        cpu.write_u8(0xffff4170, 2)
        call(cpu, 0x71ca)
        lock = None
        previous = start
        for n in range(start + 1, start + 110):
            slot = n % 36
            if slot in missing:
                continue
            time = (0xffff0000 + n * 2_000) & 0xffffffff
            period = (n - previous) * 2_000
            previous = n
            cpu.write_u32(0xfffff434, time)
            cpu.write_u32(0xfffff6d0, period)
            call(cpu, 0x7290)
            if lock is None:
                if not cpu.read_u8(0xffff418c):
                    continue
                lock = n
                first_locks.append(n - start)
            check(cpu.read_u8(0xffff418c) == 1 and cpu.read_u8(0xffff4165) == slot,
                  f"wheel slot {slot} at tooth {n} from start {start}")
            check(cpu.read_u32(0xffff4184) == time and cpu.read_u32(0xffff417c) == period,
                  "capture/period copy")
            if n > lock and slot in marks:
                check(cpu.read_u32(0xffff4174) == 6_000, "30-degree capture difference")
            post_lock += 1
        check(lock is not None, f"no lock from start {start}")

    cpu = new_cpu()
    cpu.write_u8(0xffff4170, 2)
    call(cpu, 0x71ca)
    for n in range(140):
        cpu.write_u32(0xfffff434, n * 2_000)
        cpu.write_u32(0xfffff6d0, 2_000)
        call(cpu, 0x7290)
        check(cpu.read_u8(0xffff418c) == 0, "unexpected lock without the gaps")

    # Exercise direct event ordinals. This does not synthesize the cam sync signal.
    cpu = new_cpu()
    cylinder = []
    for event in range(4):
        call(cpu, 0x29a4a + code, event)
        cylinder.append(cpu.read_u8(0xffff693b + data))
    check(cylinder == [1, 3, 2, 4], "factory stroke mapping")

    # Sector history, warmup, wrapped ring writes and saturated validity counter.
    cpu = new_cpu()
    for n in range(300):
        stamp = (0xffff0000 + n * 5_000) & 0xffffffff
        cpu.write_u32(0xffff4174, 5_000)
        cpu.write_u32(0xffff4184, stamp)
        call(cpu, 0x7a72, n % 24)
        check(cpu.read_u8(0xffff41bd) == (n + 1) % 6, "ring pointer")
        check(cpu.read_u8(0xffff41bc) == min(255, n + 1), "validity counter")
        check(cpu.read_u32(0xffff416c) == stamp, "timestamp copy")
        check(cpu.read_f32(0xffff4168) == (n * 30 - 10) % 720, "phase angle")
        if n < 5:
            check(cpu.read_f32(0xffff4150) == 0, "published speed before sixth sample")
        else:
            check(cpu.read_u32(0xffff4158) == 30_000 and cpu.read_f32(0xffff4150) == 4_000,
                  "hot speed")
    # Supply the two preceding 180° durations in microseconds for this constant-speed probe.
    for previous in (0xffff6b10, 0xffff6b14):
        cpu.write_f32(previous + data, 7_500)
    call(cpu, 0x29eba + code)
    check(cpu.read_f32(0xffff696c + data) == 4_000, "P8 speed copy")
    rpm_bytes = [call(cpu, rom.u32(table + 4 * address)) & 255 for address in (14, 15)]
    check(rpm_bytes == [0x3e, 0x80], "P8 byte pair")

    cpu = new_cpu()
    cpu.write_u8(0xffff4166, 1)
    cpu.write_u8(0xffff436e, rom.data[setup])
    cpu.write_u8(0xffff436f, rom.data[setup + 2])
    raw = []
    # Seven hundred and twenty degrees span 72 nominal slots. The last measurement wraps.
    for n, ticks in enumerate((15_750, 19_350, 18_450, 17_550, 19_900, 18_200)):
        ordinal = n % 4
        start = 11 + 18 * ordinal
        base = 0xffff4000 + 36_000 * n
        for slot, stamp in ((start, base), ((start + 9) % 72, base + ticks)):
            cpu.write_u8(0xffff457c, 1)  # An event is already pending, no scheduler handoff.
            cpu.write_u8(0xffff4165, slot % 36)
            cpu.write_u8(0xffff4167, slot // 3)
            cpu.write_u32(0xfffff434, stamp & 0xffffffff)
            call(cpu, 0xbc00, 0)
        value = cpu.read_f32(0xffff4334)
        check(cpu.read_u32(0xffff4364) == ticks and cpu.read_u8(0xffff4370) == ordinal,
              "90-degree measurement")
        check(value == single(single(9 * 6_666_666) / ticks), "90-degree speed scaling")
        raw.insert(0, value)
    # Run the OEM history transfer as an independent check of Java's six memory copies.
    # Model a repeated pending state to take the return at 0x8115e / 0x8131a before
    # the unrelated downstream tasks. Verify all destinations, including two newer slots.
    cpu.write_u8(0xffff4371, 1)
    cpu.write_u8(0xffffa66c + data, 1)
    call(cpu, 0x81088 + code)
    for i, value in enumerate(raw):
        check(cpu.read_f32(0xffff4334 + i * 4) == value, "speed history order")
        check(cpu.read_f32(0xffffa614 + data + i * 4) == value, "history transfer")
    call(cpu, 0x81b6c + code)
    rises = [cpu.read_f32(base + data) for base in (0xffff9f40, 0xffff9f44)]
    check(rises == [max(single(raw[i] - raw[i + 1]), 0) for i in (2, 4)],
          "positive speed differences")
    for branch, offset, speeds in [(0, 0xffffa61c, [4020, 3980, 3990, 4000]),
                                   (1, 0xffffa634, [4030, 3940, 4060, 4040])]:
        cpu.write_u8(0xffffa5b7 + data, branch)
        for i, value in enumerate(speeds):
            cpu.write_f32(offset + data + i * 4, value)
        call(cpu, 0x81b6c + code)
        check([cpu.read_f32(base + data) for base in (0xffff9f40, 0xffff9f44)] ==
              ([40, 0] if branch == 0 else [90, 20]), "speed bank selection")

    # Counter behavior in a separate virtual machine with explicit qualifying flags.
    # This checks byte semantics, not the conditions that set these flags in a vehicle.
    cpu = new_cpu()
    addresses = [0xce, 0xcf, 0xd8, 0xd9]
    getters = [rom.u32(table + 4 * address) for address in addresses]
    base = 0xffffa11e + data
    for i, pc in enumerate(getters):
        literal(pc, base + i)
        check(rom.u32(pc + 2) == 0x000b6020, "byte getter with load in return delay slot")
        cpu.write_u8(base + i, 1 + 63 * i)
    check([call(cpu, pc) & 0xff for pc in getters] == [1, 64, 127, 190], "getter routing")
    for index, target in enumerate((1, 3, 0, 2)):
        cpu.write_u8(0xffffa112 + data, index)
        cpu.write_u8(0xffffa5c6 + data, 15)
        cpu.write_u8(0xffffa5df + data, 0)
        for before in (0, 1, 127, 254, 255):
            cpu.write_u8(base + target, before)
            expected = [cpu.read_u8(base + n) for n in range(4)]
            expected[target] = min(255, before + 1)
            call(cpu, 0x84a8c + code)
            check([call(cpu, pc) & 0xff for pc in getters] == expected, "counter saturation")
    cpu.write_u8(0xffffa5c4 + data, 1)
    cpu.write_u8(0xffffa11a + data, 1)
    cpu.write_u16(0xffffa0ca + data, 400)
    call(cpu, 0x85216 + code)
    check([call(cpu, pc) & 0xff for pc in getters] == [0] * 4, "group reset")
    return {
        "id": rom.name, "sha256": rom.sha,
        "wheel_start_positions": len(first_locks), "max_slots_to_lock_in_fixture": max(first_locks),
        "post_lock_checked_edges": post_lock, "equal_period_control_locked": False,
        "event_map": cylinder, "sector_calls": 300, "rpm": 4000, "P8_bytes": rpm_bytes,
        "history_newest_first": raw, "positive_differences": rises,
        "roughness_byte_getters": [f"0x{pc:06X}" for pc in getters],
        "roughness_byte_ram": [f"0x{base + i:08X}" for i in range(4)],
        "counter_checks": "four channels, saturating increment and conditional group reset verified",
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("rom_directory", type=Path)
    parser.add_argument("atlas_checkout", type=Path)
    args = parser.parse_args()
    # Identify both stock references before loading the offline emulator from the supplied checkout.
    images = [Rom(args.rom_directory, revision) for revision in ("100", "200")]
    source = (args.atlas_checkout / "tools" / "sti" / "sh2e_emu.py").resolve(strict=True)
    sys.path.insert(0, str(source.parent))
    import sh2e_emu
    check(Path(sh2e_emu.__file__).resolve() == source, "wrong Atlas emulator")
    print(json.dumps({
        "emulator_sha256": hashlib.sha256(source.read_bytes()).hexdigest(),
        "scope": "Isolated stock code in a Python emulator. Synthetic inputs only.",
        "results": [inspect(rom, sh2e_emu.Sh2eEmulator) for rom in images],
    }, indent=2))


if __name__ == "__main__":
    main()
