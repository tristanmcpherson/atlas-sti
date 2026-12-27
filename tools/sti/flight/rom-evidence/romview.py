"""Read-only SH-2E disassembly and xrefs for the two 2015 STI reference images.

Usage: python romview.py <dir> 100 dis 7290:72ac
       python romview.py <dir> 200 words ea3ec:ea400
       python romview.py <dir> 100 refs ffff696c
       python romview.py <dir> 100 calls 65ffe
All addresses and ranges are hexadecimal. Range ends are exclusive.
"""
import argparse
import hashlib
import pathlib
import struct
from functools import cached_property


ROM_HASHES = {
    "100": "cbee72892fb4cec243f6ec200bfa43b011ec2b7a84b7a32ed2f2af4b68489fbd",
    "200": "8ca6ddedcee0dff730f9b9efdd47eb183c1155d62b66af5638d8850792030225",
}


def signed(x, bits):
    mask = 1 << (bits - 1)
    return (x ^ mask) - mask


class Rom:
    def __init__(self, root, revision):
        self.name = "AE5R" + revision + "V"
        self.revision = revision
        self.path = pathlib.Path(root) / (self.name + ".hex")
        self.data = self.path.read_bytes()
        self.sha = hashlib.sha256(self.data).hexdigest()
        if self.sha != ROM_HASHES[revision]:
            raise ValueError(f"{self.name} is not the stock reference ({self.sha})")

    def u16(self, addr):
        return struct.unpack_from(">H", self.data, addr)[0]

    def u32(self, addr):
        return struct.unpack_from(">I", self.data, addr)[0]

    def f32(self, addr):
        return struct.unpack_from(">f", self.data, addr)[0]

    def literal(self, pc):
        """Return literal address and loaded 32-bit value or None."""
        w = self.u16(pc)
        if w >> 12 == 13:
            addr = (pc & ~3) + 4 + (w & 255) * 4
            return addr, self.u32(addr)
        if w >> 12 == 9:
            addr = pc + 4 + (w & 255) * 2
            return addr, signed(self.u16(addr), 16) & 0xffffffff

    @cached_property
    def disassembler(self):
        import capstone
        return capstone.Cs(capstone.CS_ARCH_SH, capstone.CS_MODE_SH2 |
                           capstone.CS_MODE_SHFPU | capstone.CS_MODE_BIG_ENDIAN)

    def instruction(self, pc):
        data = self.data[pc:pc + 2]
        result = next(self.disassembler.disasm_lite(data, pc), None)
        decoded = f"{result[2]:9s}{result[3]}" if result else "?"
        lit = self.literal(pc)
        suffix = ""
        if lit:
            addr, val = lit
            suffix = f" [{addr:06x}]={val:08x}"
            if 0x36000000 <= (val & 0x7fffffff) < 0x50000000:
                suffix += f" ({self.f32(addr):.8g})"
        return f"{pc:06x}  {data.hex()}  {decoded:26s}{suffix}".rstrip()

    def dis(self, start, stop):
        for pc in range(start, stop, 2):
            print(self.instruction(pc))

    @cached_property
    def references(self):
        result = {}
        for pc in range(0, 0xc0000, 2):
            lit = self.literal(pc)
            if lit:
                result.setdefault(lit[1], []).append(pc)
        return result

    def refs(self, start, stop):
        for val in sorted(self.references.keys()):
            if start <= val < stop:
                locations = " ".join(f"{p:06x}" for p in self.references[val])
                print(f"{val:08x}  {locations}")

    def calls(self, start, stop):
        for pc in range(max(0, start - 0x1004), min(0xc0000, stop + 0x1000), 2):
            w = self.u16(pc)
            if w >> 12 in (0xa, 0xb) and start <= pc + 4 + 2 * signed(w & 4095, 12) < stop:
                print(self.instruction(pc))
        for ptr in range(0, len(self.data), 4):
            if start <= self.u32(ptr) < stop:
                print(f"[{ptr:06x}]={self.u32(ptr):06x}")
        self.refs(start, stop)

    def words(self, start, stop):
        for n in range(start, stop, 16):
            print(f"{n:06x}  " + " ".join(f"{self.u32(i):08x}" for i in range(n, min(n+16, stop), 4)))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("rom_directory")
    parser.add_argument("revision", choices=ROM_HASHES)
    parser.add_argument("operation", choices=["dis", "words", "refs", "calls"])
    parser.add_argument("ranges", nargs="+")
    options = parser.parse_args()
    rom = Rom(options.rom_directory, options.revision)
    for region in options.ranges:
        a, _, b = region.partition(":")
        getattr(rom, options.operation)(int(a, 16), int(b, 16) if b else int(a, 16) + 1)
