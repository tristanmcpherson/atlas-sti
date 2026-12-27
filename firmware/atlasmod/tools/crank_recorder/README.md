# 30° crank recorder bench

[`CrankRing`](../../../../java/src/main/java/com/github/manevolent/atlas/logic/subaru/flight/CrankRing.java) runs the [C recorder](crank.c) as a 320-byte big-endian SH-2E routine in an otherwise blank emulator. It retains **48 complete four-stroke cycles** of 24 intervals each. At 4,800 rpm that's 1.2 seconds of crank motion.

The experiment starts with a synchronized, phase-indexed recording. The caller supplies the cycle and #1 firing TDC. No RPM-to-edge reconstruction, cam synchronization, stock ROM, ECU connection, flash operation or control action is involved. The state and stack occupy 2,348 bytes *in this isolated experiment*. This is a separate layout from AtlasMod. We have not established that it can coexist with the other features or fit safely in a running ECU.

## Reproduce

From `firmware/atlasmod` with Python 3.10+, GNU `sh-elf-gcc` 13.2.0 and matching binutils on the path, run

```sh
python3 -B tools/crank_recorder/bench.py
```

This rebuilds the isolated routine, verifies the [packaged hex](../../../../java/src/main/resources/sti/crank-recorder/v1.hex.txt) byte for byte, walks the disassembly to bound instruction count, then exercises the Python SH-2E emulator. The optional `--candidate path.txt` writes a new scratch file for review. The script never updates the resource. GCC versions or flags can change the code. Review the program hash, branches, bounds and test results together when rebuilding.

From `java/`, with JDK 21, run

```sh
./gradlew test --tests '*CrankRingTest'
```

The Java tests exercise real emulator calls, both wheel grids, a wrapping 4 MHz clock, 16-bit interval limits, file integrity, and the healthy control plus all four synthetic attenuations. Each comparison uses **both** reference and run after compression. With the supplied fixtures there are 47 comparable interior cycles per run. Only the synthetic attenuated cylinder is flagged. That is a validation of the signal pipeline on known inputs. It establishes neither a cylinder power estimate nor the accuracy of on-car attribution.

## Input and timing contract

- A native cycle contains 60 teeth on the 36-2-2-2 fixture. The absent positions are 120°, 130°, 150°, 160°, 300° and 310° modulo 360°. A complete 72-edge grid at 10° is also accepted. No missing edge is filled in.
- A 710° anchor must precede at least 48 complete cycles. The final edge must be at 710°. The adapter validates every tooth, including those outside the final retained window, then calls the recorder only at 20°, 50°, …, 710°. It requests freeze at the 20° boundary of the last cycle. The routine waits until 710° to freeze.
- Every interval must be an exact multiple of 250 ns. The absolute origin may fall between ticks. The adapter tests all native intervals normalized to 30°. The kernel checks every selected 30° interval. The accepted range is 1,600–65,535 ticks and the permitted step from the prior interval is ±25%. These are screening choices, not engine limits. A gap or sequence error rejects the run. There is no partial result or interpolation.
- Unsigned subtraction handles 32-bit timer wrap. An entire invisible wrap between captures cannot be detected by a 32-bit timer alone. The Java adapter checks unwrapped source intervals first. A hardware implementation would need independent loss and synchronization detection.
- The upper bound from the emitted control flow is **125 instructions per selected edge** including branch delay slots. This was reached on the same-edge freeze at ring wrap. Across 3,726 emulated calls the maximum stack was 20 bytes. The shortest accepted boundary interval is **400 µs**. If a processor has an established upper cost of `C` cycles per instruction including stalls and clock `F` Hz, a conservative kernel bound is `125 × C / F` seconds plus entry, dispatch and preemption time. The bound covers only this routine. It excludes sensor acquisition, index validation by the host, the existing ISR and other ECU work. There is no measured hardware deadline guarantee.

## C interface

The caller starts with zeroed, aligned state. `r4` points to the ring. `r5` supplies the unsigned 4 MHz timer and `r6` the contiguous 30° ordinal starting at zero. In `r7`, the low five bits give the phase slot (0–23), bit 6 indicates valid sync and bit 7 requests freeze. The anchor uses slot 23, ordinal 0 and no freeze request. The first interval ends at slot 0 of the next cycle.

Return values are 0 for collecting, 1 for frozen and 2–7 for sticky errors (sync, anchor, sequence/state, interval range, discontinuity and premature freeze). Start a new recording after an error. Frozen bytes stay unchanged on subsequent calls.

## File layout

`.cring` is **2,816 bytes**, big-endian, containing RAM plus a host trailer. Offset and length are decimal.

| Offset | Bytes | Contents |
| --- | --- | --- |
| 0 | 16 | `CRNG`, final ordinal, final timer and final period as four 32-bit words |
| 16 | 4 | Next cycle slot and filled cycle count as two unsigned 16-bit words |
| 20 | 4 | Next phase slot, pending request, frozen and error, one byte each |
| 24 | 2304 | 48 × 24 unsigned 16-bit tick differences, physical RAM order, oldest cycle at next slot |
| 2328 | 8 | Host marker `CRF1`, synthetic flag, native edges per cycle, UTF-8 name length |
| 2336 | 16 | First retained cycle number and preceding 710° timestamp in nanoseconds, two nonnegative 64-bit values |
| 2352 | 64 | SHA-256 of the source edge sequence and SHA-256 of the recorder code |
| 2416 | 368 | UTF-8 source name followed by zero padding |
| 2784 | 32 | SHA-256 of preceding 2,784 bytes |

The source digest covers one synthetic flag byte followed by big-endian 64-bit nanoseconds, 64-bit cycle and one unsigned 10° slot byte per original edge. It is independent of CSV formatting and filename. The checksums detect damage and support matching to the source. They cannot independently establish how those source signals were collected.

The decoded capture has 1,153 exact timestamped edges, including the one leading anchor needed for 1,152 intervals. It preserves the original name and declared source type. Instruction counts are reported only for a fresh emulation.
