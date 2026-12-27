# AtlasMod flight recorder bench

The desktop recorder runs the existing [`am_nextgen_blackbox`](../../src/atlasmod_nextgen.c) C function, compiled for big-endian SH-2E. [`recorder.c`](recorder.c) translates each test input into the arguments that function receives **after** the engine controller has evaluated its signals and faults. This is a recorder test. It does not establish which fault a vehicle would set, the actual rate of a vehicle callback, or what an engine would do.

The test program occupies 1,812 bytes in an otherwise blank emulator image. It includes the adapter, initialization routines, the recorder, math helpers and unsigned division. It has no Subaru code, interrupt vectors, hardware hooks, calibration, ECU connection or flash operations. The addresses in the adapter are private emulator addresses.

## Reproduce the captures

From `firmware/atlasmod`, with Python 3.10 or later, run the following in a local scratch directory of your choice.

```sh
python3 -B tools/recorder/bench.py --out build/recorder-check
```

The command uses the same [hex resource](../../../../java/src/main/resources/sti/recorder/v21.hex.txt) as [RecorderCpu](../../../../java/src/main/java/com/github/manevolent/atlas/logic/subaru/flight/RecorderCpu.java). It runs the repository's Python SH-2E emulator, checks ABI preservation and RAM writes, compares each full capture against independently packed expected bytes and writes the four synthetic fixtures and `verification.json` under the supplied output directory. Tests cover first-trigger priority, a held clear request, history retained across rearm, slip saturation, every trigger reason, proper sample spacing, post-freeze immutability and tick rollover.

For a fresh build, use GNU `sh-elf-gcc` and `sh-elf-objcopy` on the path. The checked resource was generated with GCC 13.2.0 (Ubuntu 13.2.0-3ubuntu1 Debian 8ubuntu1) and the SH-2E big-endian multilib. Other compilers can produce different bytes.

```sh
python3 -B tools/recorder/bench.py --build --out build/recorder-rebuild
```

The build runs in a temporary directory, saves the rebuilt hex text under `--out`, and fails on any difference from the packaged code. It never updates the desktop resource. The Java driver verifies SHA-256 before execution. On intentional changes, inspect the generated instructions, review the resource and digest together, and regenerate the evidence before updating the cross-emulator regression tests.

From `java/`, run the desktop checks with JDK 21.

```sh
./gradlew test --tests '*RecorderCpuTest'
```

| Fixture | Synthetic input | Trigger tick | Retained sample ticks |
| --- | --- | --- | --- |
| `pressure.bbox` | Active differential fuel pressure fault, then latched flag only | 213 | 110–260 |
| `knock.bbox` | FBKC reaches −3° between samples | 171 | 70–220 |
| `partial.bbox` | A single overboost flag before the first sample | 2 | 10–50, only 5 frames |
| `rollover.bbox` | Lean flag shortly before unsigned tick wrap | 4,294,967,272 | 4,294,967,170 through 0 to 20 |

Every example uses explicit synthetic inputs. A normal Haltech knock signal cannot substitute for Subaru feedback knock correction. A drop in recorded differential pressure alone does not establish that `AM_FAULT_FP_LOW_ACTIVE` was set.

## Supply a normalized tick stream

Add `--csv input.csv` for a separate `external.bbox`. Supply the exact column names below and one row per nominal 100 Hz tick, in order. The bench computes no fault flags and fills no gaps. It stops reading on freeze. Missing trigger or insufficient post-trigger coverage fails the run. Use a separate output directory for each input.

```csv
tick,rpm,map_kpa,lambda,timing_delta_deg,diff_fp_kpa,fbkc_deg,faults,active_mode,slip_pct
1,3850,229.4,0.82,0,400,0,0,0,0
2,3860,231.2,0.82,0,399,0,0,0,0
```

MAP is absolute. Timing delta is the AtlasMod adjustment. Faults are the low 16 bits from [`atlasmod_types.h`](../../include/atlasmod_types.h), in decimal or prefixed hex. Active mode is the enumerated value 0–10. Slip is a percentage, quantized to half-percentage-point units by the recorder. The normalized stream can carry scenario assumptions. Preserve its provenance separately.

## Decoding the 536 bytes

All words are big-endian and all floats are IEEE 754 binary32. The header contains six unsigned 32-bit words. In order, they are magic `BBOX`, frozen, reason, trigger tick, next write index and remaining post frames. Sixteen 32-byte slots follow in RAM order. Each contains an unsigned tick, six floats (rpm, MAP, lambda, timing delta, differential fuel pressure, FBKC), a 16-bit fault mask and one byte each for active mode and twice slip. See [the target header](../../include/atlasmod_nextgen.h) and the compile-time offset checks in the adapter.

- A full ring starts at the next write index. At first startup unwritten slots are zero. A real frame can have tick zero during wrap. The header has no fill count and the bytes alone cannot distinguish a totally zero tick-zero sample from an empty slot in all cases.
- The default trigger is evaluated every tick. The first trigger sticks, in priority order of active low fuel pressure (2), MAP sensor (7), wideband lean (3), overboost (4), EGT (5), oil pressure (6), then FBKC at or below −3° (1). A latched-only pressure flag does not retrigger.
- A frame is stored at ticks divisible by 10. The first frame at or after the trigger is followed by four more samples before freeze. A brief event can be absent from every sampled fault word. With the nominal 100 Hz assumption the usual 16 samples span 1.5 seconds. Across the 32-bit tick rollover, 4,294,967,290 to 0 takes six ticks.
- No sample rate, wall clock, ROM identity, session marker, checksum, origin label or crank-tooth data is embedded. Tick rate is a model assumption. A rearm retains slot history. Treat exports without their external context as unverified.
