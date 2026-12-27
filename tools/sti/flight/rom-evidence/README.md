# What the two 2015 STI ROMs actually measure

Both reference images can decode the synthetic missing-tooth pattern, measure crank speed over 180°, and compare consecutive 90° speed windows. Atlas runs those factory instructions offline. The recording supplies the 720° phase. Neither factory code nor the replay turns a normal logged RPM channel into individual firing events.

## Reproduce it

Use the two unmodified 1 MiB binary reference images named `AE5R100V.hex` and `AE5R200V.hex` in one directory. The [reference source](https://github.com/MattPerser/SubaruRoms/tree/256cba711959ea705ec6639fbe2b71e8bebf10df/USDM/STI) is a community archive. The digests identify exact files, without establishing which software is in any particular car. No ROM is included here.

| Image | SHA-256 |
|---|---|
| AE5R100V | `cbee72892fb4cec243f6ec200bfa43b011ec2b7a84b7a32ed2f2af4b68489fbd` |
| AE5R200V | `8ca6ddedcee0dff730f9b9efdd47eb183c1155d62b66af5638d8850792030225` |

With `STI_ROM_DIR` set and `$atlas` pointing to the trusted Atlas-STI checkout, use a Python 3 interpreter in this directory. The verifier loads `tools/sti/sh2e_emu.py` from that checkout. It needs only the standard library.

```powershell
python -B verify.py $env:STI_ROM_DIR $atlas
```

The script stops on the first unexpected result. A pass prints a JSON summary for both images. The tested Python emulator's SHA-256 was `8d1ef416118fd24a69b88b2f7b8127654533b979f5b257bf1c9488c893491b59`. These checks exercise a second implementation of SH-2E emulation. They do not establish electrical timing or hardware behavior.

To inspect the machine code, `romview.py` uses Capstone 5.0.7 for SH-2E big-endian disassembly. Its word and reference modes use only the standard library. The ranges below are hexadecimal, with exclusive ends.

```powershell
python -B romview.py $env:STI_ROM_DIR 100 dis 7290:731a 7a72:7b10
python -B romview.py $env:STI_ROM_DIR 200 dis bc00:bd90 81d28:81d96
python -B romview.py $env:STI_ROM_DIR 100 words 118c8:11948
python -B romview.py $env:STI_ROM_DIR 200 refs fffff434 ffff4174
```

An apparent PC-relative reference in code or a literal pool is only a candidate. `verify.py` checks the selected branches, pointer targets and observable results. The evidence below comes from local disassembly and emulation. No REA evidence IDs were generated. The REA MCP server was unavailable and no native REA engine was configured.

To test the application implementation, use JDK 21 and the Gradle wrapper from the checkout.

```powershell
Push-Location "$atlas\java"
try {
    .\gradlew.bat test --tests '*CrankCpuTest'
} finally {
    Pop-Location
}
```

The integration tests require `STI_ROM_DIR`. Without it, only the untrusted-image test runs. `RunReplay.java` is a second entry point for the same Java implementation. With the compiled application's runtime classpath in `$atlasClasspath`, it prints capture totals, the first RPM point and the last speed window.

```powershell
java --enable-preview --source 21 -classpath $atlasClasspath RunReplay.java $env:STI_ROM_DIR
```

## Results on the supplied synthetic traces

Each release produced identical speed curves and window values. The maximum difference compares the factory float to elapsed-time arithmetic over the same 180°. It measures numerical agreement in a simulated replay. It does not measure the accuracy of a real crank sensor.

| Capture | Input edges | SH instructions per image | RPM points | Mature windows | Max absolute difference |
|---|---:|---:|---:|---:|---:|
| Reference | 11,160 | 2,524,257 | 4,453 | 737 | 0.000244104 RPM |
| Reduced #4 pulse | 11,160 | 2,523,956 | 4,453 | 737 | 0.000243137 RPM |

On each image the Python verifier tried all 30 possible first teeth on a constant-speed wheel. It checked 2,398 synchronized edges in total. The longest initial wait in that fixture was 25 nominal 10° slots. A control sequence with every elapsed time equal stayed unsynchronized. The Java tests also check timer wrap, varying periods, rejection of missing edges, incompatible timestamp resolution, mismatched IDs and a one-bit change in the ROM.

## Trace through the factory code

Addresses are hexadecimal byte offsets. Single addresses refer to both images. In a pair, the first is AE5R100V and the second is AE5R200V.

| Stage | Evidence and interpretation |
|---|---|
| Interrupt source | The vector-base load at `00F9B2` selects `0FFC50`. Interrupt 178 points to `00282C`, then `00F294` calls `00701C`. A gated branch at `007030` calls `007290`. The [Renesas SH7058 manual, Table 7.3](https://www.renesas.com/en/document/mah/sh-2e-sh7058-f-ztat-tm-hardware-manual#page=155) identifies 178 as CMI10B. |
| Capture inputs | `007290` copies the 32-bit capture at `FFFFF434` (ICR0A) to `FFFF4184`. It moves the old period to `FFFF4180` and the new one from `FFFFF6D0` (ICR10A) to `FFFF417C`. See the [channel 0 register list](https://www.renesas.com/en/document/mah/sh-2e-sh7058-f-ztat-tm-hardware-manual#page=251), [channel 10 register list](https://www.renesas.com/en/document/mah/sh-2e-sh7058-f-ztat-tm-hardware-manual#page=259) and [inter-edge measurement description](https://www.renesas.com/en/document/mah/sh-2e-sh7058-f-ztat-tm-hardware-manual#page=407). |
| Wheel | `0071CA` initializes the slot to 36. `00731A` uses the table at `0118C8` and period comparisons to track the 360° slot in `FFFF4165`. In the model, slots 13, 14, 16, 17, 31 and 32 are absent. The observed synchronization flag is `FFFF418C`. The high bit of the second table byte selects slots 0, 3, …, 33. `0072F2..007302` subtracts successive selected captures modulo 2³² and stores the 30° period at `FFFF4174`. |
| Phase | `007670` maintains a 24-position counter at `FFFF4167`. `007A72` computes `(phase × 30 − 10) mod 720` in `FFFF4168`. The table at `011918` produces event ordinals 0, 1, 2, 3 at phases 0, 6, 12, 18. `029A4A / 029C06` maps those input ordinals to 1, 3, 2, 4. Treating zero degrees as #1 firing TDC is a capture convention. Actual sign, cam phasing, wiring and tooth orientation on a car were not measured. |
| Rolling RPM | `007A72` advances a six-element ring at `FFFF41A4` with index `FFFF41BD` and a count at `FFFF41BC` that saturates at 255. Six 30° periods sum at `FFFF4158`. The float at `FFFF4150` is `120,000,000 / sum`. This implies 4,000,000 ticks per second and 250 ns per tick. The application compares it with the original 180° timestamp difference. |
| P8 cross-check | In the separate Python probe, `029EBA / 02A076` copies speed into `FFFF696C / FFFF6980`. Given six 5,000-tick intervals, factory P8 getters return `3E 80` or 16,000 quarter-RPM units, exactly 4,000 RPM. The 30° replay curve is the internal rolling speed. Ordinary diagnostic polling cannot reproduce that curve at every sector. |
| Primary speed windows | The setup at `0810EA / 0812A6` uses start 11 and width 9. Routine `00BC00` captures slots 11→20, 29→38, 47→56, 65→2, repeating every 720°. These are 90° spans starting at 100°, 280°, 460°, 640° in the chosen convention. It stores elapsed ticks at `FFFF4364`, a recent-first float speed history at `FFFF4334` and an ordinal at `FFFF4370`. The ROM uses float `6,666,666 × 9 / ticks`. |
| Lagged differences | `081088 / 081244` copies six recent values to `FFFFA614 / FFFFA628`. `081B6C / 081D28` reads entries 2–5 from this sequence when the primary bank is selected. With the current speed at index 0, the terms are `max(v[2] − v[3], 0)` and `max(v[4] − v[5], 0)`. The outputs are `FFFF9F40 / FFFF9F54` and `FFFF9F44 / FFFF9F58`. These terms lag the current window by two and four combustion intervals. A window ordinal alone does not name a faulty cylinder. |

### What the replay supplies

The capture must supply strictly increasing, unwrapped time, a cycle index and angle relative to #1 firing TDC. All time differences must be whole multiples of 250 ns. Either supply the 60 physical edges per 720° in this convention, or all 72 nominal 10° positions. For the latter, Atlas drops 120°, 130°, 150°, 160°, 300° and 310° in each revolution. It never fills missing timestamps. The capture flag records whether an input was generated.

The emulator presents capture values in its memory model. It sets `FFFF4170` to 2 to isolate the wheel calculation, supplies the phase instead of executing the asynchronous cam path, and models a pending event at `FFFF457C` so the speed routine can enqueue without transferring control to the scheduler. Java explicitly copies the six speed values. The Python probe separately exercises the actual factory copy with a modeled pending state. Both exercise the primary difference routine. Neither executes an entire engine-control cycle.

## SSM roughness counts are a separate signal

The [RomRaider logger definitions](https://github.com/Merp/SubaruDefs/blob/89a03499398d9492c8ffa01dc8d28fdb0350bf24/RomRaider/logger/logger_STD_EN_v290.xml#L438-L484) identify these bytes as misfire counts. The dispatcher uses a pointer table at `0EA21C / 0EA3B8`. Each selected getter loads one byte.

| Cylinder | Parameter | Address | Getter, 100V / 200V | RAM, 100V / 200V |
|---|---|---|---|---|
| 1 | P63 | CE | `066D56 / 066F12` | `FFFFA11E / FFFFA132` |
| 2 | P64 | CF | `066D5C / 066F18` | `FFFFA11F / FFFFA133` |
| 3 | P69 | D8 | `066F00 / 0670BC` | `FFFFA120 / FFFFA134` |
| 4 | P70 | D9 | `066F06 / 0670C2` | `FFFFA121 / FFFFA135` |

The separate counter probe supplies qualifying flag values and calls `084A8C / 084C48`. Each route increments one byte with saturation at 255. Under a different supplied state, `085216 / 0853D2` clears all four bytes together. A decrease is compatible with a reset. A flat reading can reflect saturation or a disabled or inactive monitoring condition. The tests establish this byte behavior under supplied inputs. They do not show when a specific engine would meet the complete diagnostic criteria.

No test here establishes a live read rate, in-car phase, sensor noise, torque, compression, engine condition or safe calibration. The work involved no ECU connection, writes or control changes.
