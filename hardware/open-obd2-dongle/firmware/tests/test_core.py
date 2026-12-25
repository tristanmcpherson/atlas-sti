"""Build the portable C sources, then exercise them with the repository's Python ECU."""
import ast
import ctypes as c
import hashlib
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
from collections import deque

HERE = Path(__file__).resolve().parent
STI = HERE.parents[3] / "tools" / "sti"
CORE = HERE.parent / "core"
sys.dont_write_bytecode = True
sys.path[:0] = [str(STI), str(STI / "tests")]
import sti_sh7058_backup as bak
from test_sti_sh7058_flash import MockFlashableSh7058Ecu


def build(work):
    dll = work / ("core.dll" if os.name == "nt" else "core.so")
    sources = [str(CORE / name) for name in ("atlas.c", "isotp.c")] + [str(HERE / "simulate.c")]
    if os.name == "nt" and not os.getenv("CC"):
        vc = os.getenv("VCVARS64")
        if not shutil.which("cl") and not vc:
            for drive in {HERE.drive, os.getenv("SystemDrive", "C:")}:
                base = Path(drive + "/Program Files/Microsoft Visual Studio")
                found = sorted(base.glob("*/*/VC/Auxiliary/Build/vcvars64.bat"))
                if found:
                    vc = str(found[-1])
                    break
        if vc or shutil.which("cl"):
            exports = ["atlas_checksums", "atlas_verify", "atlas_crc32", "atlas_backup",
                       "atlas_transact", "atlas_koeo", "atlas_preview", "simulate"]
            cmd = ["cl", "/nologo", "/std:c11", "/O2", "/W4", "/WX", "/LD",
                   "/I" + str(CORE), *sources, "/link", "/OUT:" + str(dll),
                   *["/EXPORT:" + f for f in exports]]
            setup = f'call "{vc}" >nul && ' if vc else ""
            subprocess.run(setup + subprocess.list2cmdline(cmd), shell=True, check=True, cwd=work)
            harness = ["cl", "/nologo", "/std:c11", "/W4", "/WX", "/I" + str(CORE),
                       str(HERE.parent / "host/test_commands.c"), "/Fe:commands.exe"]
            subprocess.run(setup + subprocess.list2cmdline(harness), shell=True, check=True, cwd=work)
            subprocess.run([work / "commands.exe"], check=True, cwd=work)
            return dll
    harness = work / ("commands.exe" if os.name == "nt" else "commands")
    subprocess.run([os.getenv("CC", "gcc" if os.name == "nt" else "cc"),
                    "-std=c11", "-Wall", "-Wextra", "-Werror", "-I", str(CORE),
                    str(HERE.parent / "host/test_commands.c"), "-o", str(harness)], cwd=work, check=True)
    subprocess.run([harness], cwd=work, check=True)
    subprocess.run([os.getenv("CC", "gcc" if os.name == "nt" else "cc"),
                    "-std=c11", "-Wall", "-Wextra", "-Werror", "-O2", "-fPIC", "-shared",
                    "-I", str(CORE), *sources, "-o", str(dll)], cwd=work, check=True)
    return dll


U8, U32, U64 = c.c_uint8, c.c_uint32, c.c_uint64
PTR, BUF, SIZE, BOOL = c.c_void_p, c.POINTER(U8), c.c_size_t, c.c_bool
SHA = c.CFUNCTYPE(BOOL, BUF, SIZE, BUF)
TX = c.CFUNCTYPE(BOOL, PTR, U32, BUF)
RX = c.CFUNCTYPE(c.c_int, PTR, c.POINTER(U32), BUF, U32)
CLOCK = c.CFUNCTYPE(U64, PTR)
DELAY = c.CFUNCTYPE(None, PTR, U32)
MOCK = c.CFUNCTYPE(c.c_int, BUF, SIZE, BUF, SIZE)
ADC = c.CFUNCTYPE(U32)


class Link(c.Structure):
    _fields_ = [("ctx", PTR), ("send", TX), ("recv", RX), ("now_us", CLOCK), ("delay_us", DELAY)]


def bind(lib):
    for name, result, args in [
        ("atlas_checksums", BOOL, [PTR, SIZE]),
        ("atlas_crc32", U32, [PTR, SIZE]),
        ("atlas_verify", BOOL, [PTR, SIZE, PTR, PTR, SIZE, PTR, SHA]),
        ("atlas_koeo", BOOL, [PTR, PTR, SIZE, U32]),
        ("atlas_preview", BOOL, [PTR, PTR, SIZE, PTR, PTR]),
        ("atlas_transact", c.c_int, [PTR, PTR, SIZE, PTR, SIZE, U32]),
        ("atlas_backup", BOOL, [PTR, PTR, SIZE, PTR, SHA]),
        ("simulate", BOOL, [PTR, MOCK, ADC, PTR, PTR, PTR, PTR, SHA, BOOL, BOOL]),
    ]:
        fn = getattr(lib, name)
        fn.restype, fn.argtypes = result, args


def digest(data):
    return hashlib.sha256(data).digest()


@SHA
def sha(data, n, out):
    c.memmove(out, digest(c.string_at(data, n)), 32)
    return True


def rom(cal=b"AE5R200V", patch=False):
    buf = bytearray(bak.ROM_SIZE)
    buf[0x2004:0x2004+len(cal)] = cal
    if patch:
        buf[0x4000] = 0x89
    tree = ast.parse((STI / "sh2e_sd_flex_patch.py").read_text(encoding="utf-8"))
    ranges = next(ast.literal_eval(node.value) for node in tree.body if isinstance(node, ast.Assign)
                  and getattr(node.targets[0], "id", None) == "CHECKSUM_RANGES")
    for i, (start, end) in enumerate(ranges):
        total = sum(word for word, in struct.iter_unpack(">I", buf[start:end+1]))
        struct.pack_into(">III", buf, bak.CHECKSUM_TABLE_OFFSET + 12*i, start, end,
                         (bak.CHECKSUM_TARGET - total) & 0xffffffff)
    return bytes(buf)


class Bus:
    def __init__(self, ecu=None):
        self.ecu = ecu
        self.queue = deque()
        self.frames, self.delays = [], []
        self.time = 0
        self.on_send = lambda _: None
        self.error = None
        self.link = Link(None, TX(self.send), RX(self.recv), CLOCK(lambda _: self.time), DELAY(self.delay))

    def send(self, _, ident, data):
        frame = bytes(data[:8])
        self.frames.append((ident, frame))
        try:
            if self.ecu:
                self.ecu.send(ident, frame)
            self.on_send(frame)
            return True
        except Exception as exc:
            self.error = exc
            return False

    def recv(self, _, ident, data, ms):
        pkt = self.ecu.recv(ms / 1000) if self.ecu else self.queue.popleft() if self.queue else None
        if not pkt:
            self.time += ms * 1000
            return 0
        ident[0], frame = pkt
        c.memmove(data, frame, len(frame))
        self.time += 100
        return len(frame)

    def delay(self, _, us):
        self.delays.append(us)
        self.time += us

    def request(self, q, cap=4095):
        out = c.create_string_buffer(cap)
        n = lib.atlas_transact(c.byref(self.link), q, len(q), out, cap, 1500)
        if self.error:
            raise self.error
        return out.raw[:n] if n > 0 else None


class Core(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        global lib
        work = tempfile.TemporaryDirectory()
        cls.addClassCleanup(work.cleanup)
        lib = c.CDLL(str(build(Path(work.name))))
        if os.name == "nt":
            # Windows holds an open DLL locked until unload.
            import _ctypes
            cls.addClassCleanup(_ctypes.FreeLibrary, lib._handle)
        bind(lib)
        cls.stock, cls.target = rom(), rom(patch=True)

    def setUp(self):
        self.ecu = MockFlashableSh7058Ecu(self.stock, b"")
        self.ecu.kernel_running = True
        self.bus = Bus(self.ecu)

    def test_rom_matches_python(self):
        for data in self.stock, self.target:
            self.assertEqual(bak.verify_sh7058_checksums(data), (True, 12, 12))
            self.assertTrue(lib.atlas_checksums(data, len(data)))
            self.assertEqual(lib.atlas_crc32(data, len(data)), bak.denso_crc32(data))
        self.assertEqual(lib.atlas_crc32(b"123456789", 9), 0x80c032ab)
        self.assertFalse(lib.atlas_checksums(self.stock, len(self.stock) - 1))
        for slot in range(12):
            broken = bytearray(self.stock)
            broken[bak.CHECKSUM_TABLE_OFFSET + 12*slot + 8] ^= 1
            self.assertFalse(lib.atlas_checksums(bytes(broken), len(broken)))

    def test_table_coverage(self):
        for slot, value in [(0, bytes(12)), (12, struct.pack(">III", 0, 3, bak.CHECKSUM_TARGET)),
                            (1, struct.pack(">III", 0, 3, bak.CHECKSUM_TARGET))]:
            off = bak.CHECKSUM_TABLE_OFFSET + 12 * slot
            data = self.stock[:off] + value + self.stock[off+12:]
            self.assertTrue(bak.verify_sh7058_checksums(data)[0])
            self.assertFalse(lib.atlas_checksums(data, len(data)))

    def test_sha_cal_and_both_boot_blocks(self):
        def check(t, b_hash=None, t_hash=None):
            return lib.atlas_verify(self.stock, len(self.stock), b_hash or digest(self.stock),
                                    t, len(t), t_hash or digest(t), sha)
        self.assertTrue(check(self.target))
        self.assertFalse(check(self.target, b_hash=bytes(32)))
        self.assertFalse(check(self.target, t_hash=bytes(32)))
        self.assertFalse(check(rom(b"AE5R100V")))
        for pos in (0, 0xfff, 0x1000, 0x1fff):
            data = bytearray(self.target)
            data[pos] ^= 1
            self.assertFalse(check(bytes(data)))

    def test_backup_reads_all_pages_and_checks_quarters(self):
        out, h = c.create_string_buffer(bak.ROM_SIZE), c.create_string_buffer(32)
        self.assertTrue(lib.atlas_backup(c.byref(self.bus.link), out, len(out), h, sha))
        self.assertEqual((out.raw, h.raw), (self.stock, digest(self.stock)))
        # Mock read pages come from rom, kernel CRCs from flash.
        self.ecu.flash[-1] ^= 1
        self.assertFalse(lib.atlas_backup(c.byref(self.bus.link), out, len(out), h, sha))
        self.ecu.kernel_running = False
        self.assertFalse(lib.atlas_backup(c.byref(self.bus.link), out, len(out), h, sha))

    def test_koeo(self):
        def gate(mv=12200):
            return lib.atlas_koeo(c.byref(self.bus.link), self.target, len(self.target), mv)
        self.assertTrue(gate())
        self.assertFalse(gate(12199))
        self.ecu.rpm = 0.25
        self.assertFalse(gate())
        self.ecu.rpm, self.ecu.vbatt = 0, 12.16
        self.assertFalse(gate())
        self.ecu.vbatt, self.ecu.rom = 12.24, rom(b"AE5R100V")
        self.assertFalse(gate())

    def test_local_preview(self):
        mask, pages = c.c_uint16(), c.c_uint16()
        def preview(target):
            ok = lib.atlas_preview(self.stock, target, len(target), c.byref(mask), c.byref(pages))
            return ok, mask.value, pages.value
        self.assertEqual(preview(self.target), (True, 0x8010, 33))
        self.assertEqual(preview(self.stock), (True, 0, 0))
        self.assertEqual(preview(b"X" + self.target[1:]), (False, 0, 0))

    def test_allowlist(self):
        for cmd in (*bak.FORBIDDEN_KERNEL_CMDS, 0x21, 0x7f):
            self.assertIsNone(self.bus.request(bak.kernel_cmd(cmd)))
        for request in (b"", b"\x27\x01", b"\x34", b"\x10\x03", bytes(4096)):
            self.assertIsNone(self.bus.request(request))
        self.assertFalse(self.bus.frames)

    def test_isotp_flow_control_pending_and_sequence_rollover(self):
        b = Bus()
        q = bytes.fromhex("a8 00") + bytes(range(150))
        cfs = (len(q) - 6 + 6) // 7
        def handle(frame):
            count = len(b.frames) - 1
            if count == 0:
                b.queue.extend([(0x777, b"\x01\x00"), (bak.RX_ID, b"\x31\0\0"),
                                (bak.RX_ID, b"\x30\x02\xf3")])
            elif count == 2:
                b.queue.append((bak.RX_ID, b"\x30\0\x01"))
            elif count == cfs:
                b.queue.extend([(bak.RX_ID, b"\x03\x7f\xa8\x78"), (bak.RX_ID, b"\x01\xe8")])
        b.on_send = handle
        self.assertEqual(b.request(q), b"\xe8")
        self.assertEqual(b.delays, [300, 300] + [1000] * (cfs - 2))
        self.assertEqual(b.frames[0], (bak.TX_ID, bytes([0x10, len(q)]) + q[:6]))
        for seq, (ident, frame) in enumerate(b.frames[1:], 1):
            start = 6 + 7*(seq - 1)
            expected = bytes([0x20 | (seq & 15)]) + q[start:start+7].ljust(7, b"\0")
            self.assertEqual((ident, frame), (bak.TX_ID, expected))

    def test_isotp_rejects_bad_frames_and_timeouts(self):
        for packets in ([], [b"\x07\x41"], [b"\x03\x7f\x01\x11"],
                        [b"\x10\x08abcdef", b"\x22gh"], [b"\x10\x08abcdef", b"\x21g"],
                        [b"\x10\x08abcdef"], [b"\x10\x09abcdef"]):
            b = Bus()
            b.on_send = lambda f: b.queue.extend((bak.RX_ID, p) for p in packets) if f[0] == 2 else None
            self.assertIsNone(b.request(b"\x01\x0c", cap=8))
            self.assertEqual(b.frames[0], (bak.TX_ID, b"\x02\x01\x0c" + bytes(5)))
        for fc in (b"\x32\0\0", b"\x30\0\xff", b"\x31\0\0"):
            b = Bus()
            b.on_send = lambda _: b.queue.extend([(bak.RX_ID, fc)] * 4)
            self.assertIsNone(b.request(b"\xa8\0" + bytes(6)))

    def test_max_response_and_cts(self):
        b = Bus()
        payload = bytes(range(256))*15 + bytes(range(255))
        def respond(frame):
            if frame[0] == 1:
                b.queue.append((bak.RX_ID, b"\x1f\xff" + payload[:6]))
            else:
                self.assertEqual(frame, b"\x30" + bytes(7))
                for i, off in enumerate(range(6, len(payload), 7), 1):
                    cf = bytes([0x20 | (i & 15)]) + payload[off:off+7]
                    b.queue.append((bak.RX_ID, cf.ljust(8, b"\xee")))
        b.on_send = respond
        self.assertEqual(b.request(b"\x03"), payload)

    def run_flash(self, real=False, confirm=False, readings=(13200,), fault=None):
        self.cmds = []
        self.failure = None
        adc = iter(readings)
        @MOCK
        def exchange(q, size, out, cap):
            try:
                p = c.string_at(q, size)
                self.assertEqual(int.from_bytes(p[2:4], "big"), size - 4)
                self.cmds.append(p[4])
                self.ecu._handle_uds(p)
                r = bak.IsoTpLink(self.ecu)._recv_isotp(2)
                if fault:
                    r = fault(p, r)
                self.assertLessEqual(len(r), cap)
                c.memmove(out, r, len(r))
                return len(r)
            except Exception as exc:
                self.failure = exc
                return -1
        result = lib.simulate(c.byref(self.bus.link), exchange, ADC(lambda: next(adc, readings[-1])),
                              self.stock, digest(self.stock), self.target, digest(self.target),
                              sha, real, confirm)
        if self.failure:
            raise self.failure
        return result

    def test_mock_test_then_confirmed_write(self):
        self.assertFalse(self.run_flash(real=True))
        self.assertEqual(self.cmds, [])
        self.assertTrue(self.run_flash())
        self.assertEqual(bytes(self.ecu.flash), self.stock)
        self.assertEqual(self.cmds.count(2), 32)
        self.assertEqual(self.cmds.count(0x25), 2)  # data block plus correction table
        self.assertIn(0x21, self.cmds)
        self.assertNotIn(0x24, self.cmds)
        self.assertTrue(self.run_flash(real=True, confirm=True))
        self.assertEqual(bytes(self.ecu.flash), self.target)
        self.assertEqual(self.cmds.count(0x24), 33)
        self.assertTrue(self.run_flash())
        self.assertEqual(self.cmds, [2]*16)

    def test_mock_safety_stops(self):
        self.ecu.flash[0x1fff] ^= 1
        self.assertFalse(self.run_flash())
        self.assertNotIn(0x25, self.cmds)
        self.ecu.flash[0x1fff] ^= 1
        self.assertFalse(self.run_flash(readings=(13000, 12199)))
        self.assertNotIn(0x25, self.cmds)
        self.assertFalse(self.run_flash(fault=lambda q, r: r[:5] + b"\x02\x61" if q[4] == 4 else r))
        self.assertNotIn(0x25, self.cmds)
        self.assertFalse(self.run_flash(fault=lambda q, r: r[:-1] if q[4] == 0x21 else r))
        self.assertNotIn(0x25, self.cmds)
        def corrupt_post(_, r):
            if self.cmds.count(2) == 32:
                return r[:-1] + bytes([r[-1] ^ 1])
            return r
        self.assertFalse(self.run_flash(fault=corrupt_post))
        self.assertFalse(self.run_flash(True, True, fault=corrupt_post))


if __name__ == "__main__":
    unittest.main(verbosity=2)
