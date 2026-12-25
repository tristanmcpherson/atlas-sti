**Atlas-Link Rev A is implemented in [hardware/open-obd2-dongle](F:/Git/atlas-sti/hardware/open-obd2-dongle/).** The four-layer PCB is fully routed, KiCad ERC and DRC pass, all 33 fitted part numbers were verified against live JLCPCB inventory, and all 12 firmware host tests pass.

I'd build a small bench prototype before ordering a batch. There are still mechanical, electrical and ECU programming validations to complete.

Nothing was committed or pushed.

## 1. Hardware design

![Atlas-Link Rev A PCB render](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/review/Atlas-Link.png)

| Deliverable | File |
|---|---|
| Architecture, GPIO assignments, power budget and protection analysis | [DESIGN.md](F:/Git/atlas-sti/hardware/open-obd2-dongle/DESIGN.md) |
| JLCPCB assembly BOM | [bom-jlcpcb.csv](F:/Git/atlas-sti/hardware/open-obd2-dongle/bom-jlcpcb.csv) |
| Live inventory and pricing verification | [jlc-stock.csv](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/review/jlc-stock.csv) |
| Component specifications and catalog snapshot | [catalog.json](F:/Git/atlas-sti/hardware/open-obd2-dongle/catalog.json) |
| Editable KiCad project | [Atlas-Link.kicad_pro](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/Atlas-Link.kicad_pro) |
| Schematic PDF | [Atlas-Link.pdf](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/review/Atlas-Link.pdf) |
| Routed PCB | [Atlas-Link.kicad_pcb](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/Atlas-Link.kicad_pcb) |
| Gerbers and drill files | [Atlas-Link-gerbers.zip](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/review/Atlas-Link-gerbers.zip) |
| Component placement file | [cpl-jlcpcb.csv](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/review/cpl-jlcpcb.csv) |

### Component selection

| Function | Selected part | LCSC |
|---|---|---|
| MCU, Wi-Fi, BLE, flash and PSRAM | ESP32-S3-WROOM-1-N16R8 | C2913202 |
| CAN transceiver | TCAN1042HVDRQ1 | C485807 |
| Automotive input buck | LMR36520ADDAR | C2879422 |
| 3.3 V buck | TLV62569DBVR | C141836 |
| Dual-source ideal diode switches | LM66100QDCKRQ1 × 2 | C5219211 |
| Reverse-polarity MOSFET | LP2309LT1G | C383253 |
| Battery TVS | SMBJ18CA | C78413 |
| CAN protection | NUP2105LT1G | C14486 |
| USB protection | USBLC6-2SC6 | C7519 |
| USB-C receptacle | USB4105-GF-A-120 | C5184243 |

**Estimated component cost is $11.12 per board**, based on the live one-piece prices checked today. That's 54 fitted components across 33 ordering codes. Every fitted MPN matched its JLCPCB listing and showed available stock.

The ESP32-S3 module requires JLCPCB Standard assembly. PCB fabrication, assembly fees, minimum quantities, housing, mating connector and shipping are additional.

### Design decisions

- **Four layers.** Front signals and components, continuous inner ground, inner 3.3 V distribution, rear signals. The stackup targets JLC04161H-7628.
- **65 V primary buck.** I selected the LMR36520 to provide additional input-voltage headroom. It generates the CAN transceiver's 5 V supply, followed by a separate 3.3 V converter.
- **USB and vehicle power isolation.** Two reverse-blocking ideal diode switches feed the common logic supply. USB can power the MCU independently while the vehicle-side CAN supply remains off.
- **CAN termination.** The split termination is DNP by default. I also removed its stencil apertures from the production paste layer.
- **Battery sensing.** A 330 kΩ / 49.9 kΩ precision divider with filtering and Schottky clamps reduces continuous battery drain.
- **Sleep.** Estimated battery-side sleep consumption is **137–178 µA** under the documented assumptions. That needs measurement on assembled hardware.
- **Strapping pins.** GPIO0 is reserved for boot selection. GPIO3, GPIO45 and GPIO46 have no external loads. GPIO35–37 remain reserved for octal PSRAM.

## 2. KiCad verification

I found KiCad CLI 10.0.3 installed outside PATH and used it to check the project. The source files target KiCad 8 formats.

| Check | Result |
|---|---:|
| ERC errors | **0** |
| ERC warnings | **0** |
| DRC violations | **0** |
| Unconnected pads | **0** |
| Schematic-to-PCB parity issues | **0** |
| DRC after fresh copper refill | **Pass** |
| Schematic terminals audited | 222 |
| Fitted BOM and CPL designators matched | 54/54 |
| Live JLCPCB MPN matches | 33/33 |
| Gerber layers exported and inspected | 10 |
| Plated and non-plated drill files | 2 |

Saved reports are available in [erc.rpt](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/review/erc.rpt), [drc.rpt](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/review/drc.rpt) and [refill.rpt](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/review/refill.rpt).

I also included [check_export.py](F:/Git/atlas-sti/hardware/open-obd2-dongle/kicad/check_export.py) so the checks and manufacturing exports can be reproduced after design changes.

## 3. ESP-IDF firmware

The project is under [firmware/](F:/Git/atlas-sti/hardware/open-obd2-dongle/firmware/), with the build instructions, binary command protocol, partition layout and safety behavior documented in [firmware/README.md](F:/Git/atlas-sti/hardware/open-obd2-dongle/firmware/README.md).

Implemented functionality includes:

- ESP32-S3 TWAI at 500 kbit/s using standard CAN IDs `0x7E0` and `0x7E8`.
- ISO-15765-2 single-frame and multi-frame transport, flow control, sequence rollover, STmin, timeouts and response-pending handling.
- Authenticated BLE GATT, native USB CDC and optional Wi-Fi telemetry.
- SSM2, OBD-II and SDF3 telemetry requests.
- Local CSV logging.
- Separate 1 MiB stock and staged ROM partitions.
- Local SHA-256 verification and persistent-image readback.
- Battery ADC measurement, CAN standby and deep-sleep wake.

### SH7058 safety invariants

I checked both of your reference scripts and the repository's checksum-range definitions.

| Invariant | Implementation |
|---|---|
| Exact ROM length | 1,048,576 bytes |
| Checksum table | `0x0FFB80` |
| Checksum target | `0x5AA5A55A` |
| Active checksum slots | Exactly 12, with the expected address ranges |
| Denso kernel CRC | Reflected `0x5AA5A55A`, initial/final XOR `0xFFFFFFFF` |
| Immutable bootloader | Byte-for-byte comparison of `0x000000–0x001FFF` |
| Calibration ID | Stock, target and live ECU comparison |
| KOEO | Zero RPM |
| Minimum voltage | 12.2 V, checked against ADC and ECU readings |
| Backup verification | 1,024 reads of 1,024 bytes plus four 256 KiB CRC comparisons |
| Flash geometry | All 16 SH7058 blocks, including the 96 KiB FB08 |
| Transfer geometry | 512-byte chunks and 4 KiB validate/commit boundaries |
| Post-operation verification | All 16 block CRCs in the simulated exchange |

Two findings from the reference implementation are worth calling out.

**The Python checksum helper accepts fewer than 12 active slots** when every remaining active slot validates. The firmware enforces all 12 expected ranges.

**The Python test-write path sends `BLANK_PAGE` even with flash disabled.** Its safety depends on the RAM kernel honoring `FLASH_DISABLE`. I kept that exact sequence in the host ECU simulation and excluded destructive commands from the physical device transport.

The device's `FLASH_TEST_WRITE` command performs a read-only preflight and reports the local changed-block mask and page count. `FLASH_REAL_WRITE` returns write-locked. Backup requires an already-running compatible RAM kernel.

The skeleton doesn't include ECU security unlock or RAM-kernel loading. Physical ECU programming remains unfinished, and I wouldn't describe this as a zero-brick-risk flasher.

## 4. Firmware verification

**12/12 host tests passed**, plus the command and telemetry integration harness. The C sources compiled under MSVC C11 with `/W4 /WX`.

The tests cover corrupted ROMs, altered checksum coverage, SHA mismatches, calibration mismatches, changes to either bootloader block, insufficient voltage, nonzero RPM, ISO-TP framing and transport faults, full-ROM backup, changed-block planning, simulated test-write, confirmed simulated real-write and failed post-write CRC verification.

Run the complete host suite from the repository root with:

```powershell
python -B hardware/open-obd2-dongle/firmware/tests/test_core.py
```

The ESP-IDF SDK and Xtensa compiler weren't available locally, so the actual ESP32-S3 target build remains unverified. No physical ECU was accessed.

## 5. What still needs validation before ordering

There are four meaningful hardware gaps against the original spec.

| Item | Rev A status |
|---|---|
| Mechanical fit | **46 × 36 mm**, plus approximately 5.9 mm antenna overhang. Larger than the requested 42 × 28 mm target. J1 is a wired J1962 breakout header. Housing fit is unverified. |
| Optional K-line | UART1, protected battery, ground and K-line are routed to expansion pads. The L9637D transceiver would require a daughtercard. |
| Automotive qualification | Reverse battery, crank recovery, load dump, simultaneous USB/vehicle power, thermal limits and parked current require bench testing. |
| Manufacturing approval | JLC component rotations, exposed-pad via processing, impedance and final assembly preview require confirmation before production. |

The architecture review skill's GPT-6 Astra Pro review was unavailable because the browser access host was unavailable. I completed the local review and documented the decision in DESIGN.md.

**My recommendation is to treat this as the Rev A bench prototype.** The immediate hardware priority is locking down the actual J1962 housing and insert geometry. The immediate firmware priority is compiling against ESP-IDF and comparing a read-only bench backup against a known-good ROM before considering physical programming.

All files remain local and uncommitted.