# Atlas-Link • Rev B.1

**Build this as a bench prototype first.** The board runs the ESP32-S3 from the car, USB-C or both. Only the car powers the CAN driver. A verified local image removes the phone or laptop from the transfer timing path. Losing ECU power during an erase can still leave the ECU unable to boot. The device firmware keeps destructive ECU commands disabled.

## Assembly and fit

Rev B.1 puts a **41.5 × 44.5 × 1.6 mm four-layer PCB** inside a **48.0 × 23.8 × 58.4 mm** clamshell. The male nose extends 16.5 mm, bringing total length to 74.9 mm. The USB-C port and antenna face away from the vehicle. [Assembled view](enclosure/atlas_link_revb_assembled.png) · [Exploded view](enclosure/atlas_link_revb_exploded.png) · [Print and assembly guide](enclosure/README.md)

The [assembly BOM](bom-jlcpcb.csv) retains 53 fitted parts across 32 ordering codes. They total **$11.02 per board** at one-piece [catalog prices](catalog.json), excluding PCB, assembly, feeder charges, minimums, plug, shell, hardware, freight and tax. The [December 24 stock snapshot](kicad/review/jlc-stock.csv) includes the retired C492425 header for historical reference. All retained MPNs were in stock then. U3 had the lowest stock at 174. U1 requires **Standard** assembly. Recheck pricing and availability before ordering.

| Function | Selected manufacturer part | JLCPCB | Reason |
|---|---|---|---|
| U1 | Espressif ESP32-S3-WROOM-1-N16R8 | C2913202 | 16 MiB quad flash, 8 MiB octal PSRAM, PCB antenna |
| U2 | TI TCAN1042HVDRQ1 | C485807 | 5 V bus driver, 3.3 V VIO, standby wake receiver |
| U3 | TI LMR36520ADDAR | C2879422 | 4.2–65 V input, 2 A, PFM at light load |
| U4 | TI TLV62569DBVR | C141836 | 2 A synchronous buck from either 5 V supply |
| D3, D4 | TI LM66100QDCKRQ1 | C5219211 | One reverse-blocking switch per source |
| J1 | J1962M dual-face solder interface | PCB feature | Select and install the insert separately |
| J2 | GCT USB4105-GF-A-120 | C5184243 | USB 2.0 Type-C receptacle with shell anchors |

**Coordinate system.** Set the board component side up, with J1 nearest you. The drill origin is the front-left corner. X increases to the right and Y increases toward the rear, matching the CAD and placement files. KiCad editor Y is 44.5 minus assembly Y. Two Ø3.0 mm non-plated holes at (3.25, 22.00) and (38.25, 9.00) take recessed M2.5 fasteners without external ears. D8 and D9 are at (13, 42.5) and (16.5, 42.5). The upper shell locates Ø1.75 mm filament light pipes in Ø1.95 mm bores. Blind dimples over TP3, TP1 and TP2 retain 0.40 mm membranes for poke-through recovery.

**Plug fit is conditional.** The [model](enclosure/atlas_link_revb_assembly.step) captures a 44.5 × 20.5 × 1.5 mm flange between two shoulders. Caliper-check the purchased J1962M flange before final batch printing. Verify pin numbering, solder cup depth and retention before soldering. [SparkFun](https://www.sparkfun.com/obd-ii-connector.html) lists DEV-09911. Its listing doesn't confirm these dimensions. A compatible straddle insert must accept 1.6 mm FR4 and reach the lands. For cups, use six short 5–8 mm compliant links and take up flange play before loading the joints. The front edge is bare FR4 with ENIG lands set back 0.35 mm. No edge plating or castellation process is needed.

**J1 pin map.** With the wide row up, the male plug's mating face has pin 1 at the right. In the same assembly frame, pins 1–8 on F.Cu and 9–16 on B.Cu run from X = 34.75 to 6.75 mm. Each row spans 28 mm on 4.00 mm pitch. All 16 lands are 2.2 × 4.5 mm at Y = 2.60. Six Ø0.80 mm plated wire eyes sit at Y = 5.80. CANH and CANL share a land centerline on opposite faces, so their eyes split to X = 15.63 and 13.87 respectively. J1 is marked DNP on the schematic to keep hand assembly off the pick list. The pads and holes are present in fabrication. Check end-to-end continuity before power.

| J1 contact | Signal | Destination |
|---|---|---|
| 4, 5 | Chassis, signal ground | Common ground, also connected to USB shield and return |
| 6, 14 | CAN high, CAN low | D5, U2 pins 7 and 6 |
| 7 | K-line | J3 pad 1 only |
| 16 | Unswitched battery | F1 input |
| 1–3, 8–13, 15 | Unused | No board connection |

J3 exposes, in order, K_LINE, VBAT_PROT, ground, 3V3, K_TX and K_RX. It is a **daughtercard option**. Leave it bare for CAN builds. A K-line build needs an automotive transceiver, 3.3 V logic compatibility, connector-side ESD protection and a switched 510 Ω pull-up. A held-low line at 14.4 V dissipates 0.41 W in that resistor. Size and derate it accordingly and disconnect the interface in sleep. Never bridge J1.7 to a GPIO.

## U1 pin audit

Pad numbers refer to the [module datasheet, tables 3-1 and 4-1 through 4-5](https://documentation.espressif.com/esp32-s3-wroom-1_wroom-1u_datasheet_en.pdf), not bare-chip pads. The mapping in [board.c](firmware/main/board.c) uses the GPIO numbers.

| U1 pad | GPIO or function | Board connection and reset behavior |
|---|---|---|
| 1, 40, 41 | GND, exposed pad | Ground |
| 2 | 3V3 | C9 10 µF and C10 100 nF |
| 3 | EN | TP1 reset to ground, R14 10 kΩ up and C11 1 µF, nominal 10 ms RC |
| 4 | 4 / ADC1_CH3 | VBAT_SENSE input |
| 5 | 5 | CAN_TX to U2.1, R13 10 kΩ up for recessive |
| 6 | 6 / RTC_GPIO6 | CAN_RX from U2.4, active-low wake |
| 7 | 7 | U2.8 STB, R12 10 kΩ up for standby until TWAI starts |
| 8, 9 | 15, 16 | Unused |
| 10, 11 | 17, 18 | UART1 TX, RX reserved on J3 |
| 12 | 8 | D8 green link/power indicator via R16, active high |
| 13, 14 | 19, 20 | USB D−, D+ via R10, R11 |
| 15 | **3** | Strap, left open. Factory JTAG selection ignores GPIO3. Requires EFUSE_STRAP_JTAG_SEL = 0 |
| 16 | **46** | Strap, internal weak pull-down, no external load |
| 17 | 9 | D9 blue CAN indicator via R17, active high |
| 18–25 | 10–14, 21, 47, 48 | Unused |
| 26 | **45** | Strap, no external drive. Internal weak pull-down. Module eFuse sets PSRAM supply |
| 27 | **0** | Strap, R15 10 kΩ up for SPI boot, TP2 to ground for download |
| 28–30 | 35–37 | Reserved by octal PSRAM, no external connections |
| 31–35 | 38–42 | Unused |
| 36, 37 | 44, 43 | UART0 RX, TX unused |
| 38, 39 | 2, 1 | Unused |

For ROM download, ground TP2 to TP3, pulse TP1 low and keep TP2 grounded for at least 3 ms after EN rises. GPIO46 must stay low. Check eFuses before using preprogrammed modules. A unit configured to sample GPIO3 for JTAG needs a defined strap there. Both LEDs use 330 Ω. Verify visibility at 3.3 V since blue and green forward voltage varies with lot and temperature.

## Power path and its limits

1. **Vehicle input.** J1.16 → F1 → FUSED → Q1 → VBAT_PROT. F1 is a 750 mA hold, 1.5 A trip, 33 V PPTC. D1 shunts FUSED to ground. The bidirectional [SMBJ18CA](https://www.lcsc.com/product-detail/C78413.html) has 18 V standoff and a 29.2 V clamp at 20.6 A for the specified 10/1000 µs pulse. Its reverse standoff lets Q1 block a reversed 12 V supply without forward-biasing D1.
2. **Reverse battery.** [LP2309LT1G](https://uploadcdn.oneyac.com/attachments/files/brand_pdf/lrc/1E/C4/LP2309LT1G.pdf) pin 3 drain faces FUSED, pin 2 source faces the load. Its body diode starts forward power flow. R5 pulls gate pin 1 down through 470 kΩ. D2 cathode at the source limits negative gate bias to roughly 15 V against a ±20 V rating. Verify the actual low-current Zener knee, hot leakage and turn-off on fast negative transients. The conducting channel is bidirectional.
3. **Car rail.** [LMR36520](https://www.ti.com/lit/ds/symlink/lmr36520.pdf) uses 1.0 × (1 + 402/100) = **5.02 V** on CAR5. U2 VCC connects here. C3 decouples the internal regulator only. C4 goes from BOOT to SW5. L1 is 15 µH, 3 A rated, 4 A saturation. Nominal peak-to-peak ripple at 14.4 V and 400 kHz is 0.55 A. Check C1 + C17 against TI's 4.7 µF minimum effective input capacitance under bias. C5 + C18 provide 44 µF nominal output. The larger feedback resistance saves about 30 µA on CAR5 versus TI's 100 kΩ / 24.9 kΩ example. Test loop response and assess feed-forward compensation per §8.2.1.2.8.
4. **Source selection.** D3 takes CAR5 and D4 takes VBUS. Each [LM66100-Q1](https://www.ti.com/lit/ds/symlink/lm66100-q1.pdf) uses CE connected to its output, SYS5, for reverse blocking per §8.3.2. USB alone leaves U2 VCC unpowered. Its VIO stays up and TX stays disabled. Car power reaches SYS5 without a direct connection to VBUS. These switches have finite turn-off time and off leakage. TI gives a 35 mV typical reverse threshold and 0.5 A typical activation current. Scope both source currents while sweeping through equal voltages, inserting and removing each cable, and powering down either source. Verify no sustained backfeed at either connector before simultaneous use.
5. **Logic rail.** [TLV62569](https://www.ti.com/lit/ds/symlink/tlv62569.pdf) runs from SYS5, with 0.6 × (1 + 453/100) = **3.318 V**. L2 is 1 µH with 6.6 A catalog saturation current. C7 is 22 µF plus local module bypass. Verify effective X5R capacitance, rail ripple, load steps and startup at both source extremes. At 1% resistor limits and datasheet reference limits, ideal DC setpoints span about 4.87–5.18 V and 3.20–3.44 V respectively, before ripple and distribution losses.

**Protection boundary.** The wide input rating belongs to U3 alone. F1 is rated for 33 V, input ceramics for 50 V and Q1 for 60 V. A 600 W short-pulse rating cannot establish survival of a long [automotive load dump](https://www.ti.com/lit/an/snva681a/snva681a.pdf). Even a hypothetical 5 A through a 25 V clamp for 100 ms deposits 12.5 J. Check waveform, source impedance, wire inductance, fuse voltage and TVS pulse derating together. Do not assume protection on 24 V jump-start, unsuppressed load dump or sustained overvoltage. Qualify on a transient generator or revise the input with a rated surge disconnect. This is a 12 V prototype. U3 is an industrial part and the selected module's standard ambient limit is +65 °C. Neither a Q1-rated transceiver nor the board stack qualifies the assembly for a parked cabin.

### Current budget

Use 0.50 A on 3V3 for a radio burst plus logic, following [Espressif's supply guidance](https://docs.espressif.com/projects/esp-hardware-design-guidelines/en/latest/esp32s3/schematic-checklist.html), and 70 mA on CAR5 for U2 dominant into 60 Ω. With 90% U4 and 88% U3 efficiency, U3 needs about 2.49 W in. Model F1 plus Q1 as 0.71 Ω using catalog values of 450 mΩ and 260 mΩ. These are estimates, without harness losses or hot derating.

| Supply | Estimated source current | Implication |
|---|---|---|
| 12.2 V OBD, 0.50 A logic | 207 mA | About 0.15 V loss to the sense point |
| 6 V crank, 0.50 A logic | 438 mA | About 5.69 V left at U3. Check dropout, hot PPTC and recovery under real crank waveforms |
| 12.2 V OBD, 1 A logic | 385 mA | Load-test both converters and thermal rise |
| 6 V crank, 1 A logic | 850 mA | Exceeds F1 hold. Full output during crank is outside the continuous budget |
| 5 V USB, 0.50 A logic | 369 mA | CAN driver off. Limit radio load until host current allowance is established |

**Deep sleep at 12.2 V.** Assume USB unplugged, no daughtercard, LEDs off, TXD and STB high, RTC peripherals on, radios and ULP off. Typical values below refer to the named rail. Converter quiescent currents are non-switching figures.

| Rail | Contributors | Estimated current |
|---|---|---|
| Battery | R5 26 µA, R6/R7 32.1 µA, U3 26 µA, D1 allowance 1 µA | 85.1 µA |
| 5 V | R1/R2 10 µA, U2 VCC 0.5 µA, U4 35 µA, 2 µA allowance for source switches | 47.5 µA |
| 3V3 | U1 8 µA, U2 VIO 12 µA, R3/R4 6 µA | 26 µA |

Reflecting downstream power through each converter at an assumed 60% incremental efficiency gives **137 µA at the battery**. At 40% it rises to **178 µA**. Actual PFM bursts, flash leakage, temperature, CAN wakes and retained peripherals can consume the remaining margin. Measure average battery current over several minutes and overnight with representative parked traffic. At 200 µA continuously the drain is 144 mAh in 30 days. One second awake at 200 mA every minute adds another 3.33 mA on average.

## Battery interlock

R6/R7 use 330 kΩ and 49.9 kΩ, both 0.1%, to save about 74 µA at 12.2 V versus 100 kΩ and 15 kΩ. Multiply ADC millivolts by **3799/499** to recover VBAT_PROT. Expect 1.602 V at 12.2 V and 1.891 V at 14.4 V. Thevenin resistance is 43.35 kΩ. C12 gives 4.33 ms time constant and about 22 ms to settle to within 1%. D7 [BAS70-04](https://assets.nexperia.com/documents/data-sheet/BAS70-04.pdf) clamps to ground and 3V3. Check unpowered injection through D7 during startup. Each 100 nA of net leakage shifts the inferred battery reading by 33 mV.

The divider feeds a **software interlock**. It cannot independently inhibit CAN traffic. Compare a calibrated meter at VBAT_PROT against the board across voltage, temperature and radio activity. Include worst-case positive measurement error in the eventual enable threshold. The firmware averages 16 calibrated ADC1 readings and rejects an unavailable or saturated reading. The 12.2 V floor applies to the protected rail and the ECU's own reading. The SSM2 voltage byte advances in 80 mV steps, so 153 counts (12.24 V) is the first passing value. A stopped engine and matching live calibration ID are also required. USB power can hide an OBD supply failure from the MCU power rail, which is why the sense point stays upstream of D3.

## CAN, USB and routing

- **CAN.** [TCAN1042HV-Q1](https://www.ti.com/lit/ds/symlink/tcan1042hv-q1.pdf) operates in classic CAN mode with ESP32-S3 TWAI at 500 kbit/s. [NUP2105L](https://www.onsemi.com/pdf/datasheet/nup2105l-d.pdf) protects the pair. Its 24 V working rating limits sustained bus faults independently of U2. Leave **R18, R19 and C15 unpopulated** in the vehicle. Only populate the two 60.4 Ω resistors and 4.7 nF center capacitor if this board terminates a bench bus. A third 120 Ω termination on a 60 Ω vehicle bus would drop the load to 40 Ω.
- **Wake.** Raise STB before stopping TWAI and hold it high through deep sleep. TI's low-power receiver looks for a filtered dominant–recessive–dominant pattern. GPIO6 must see RXD low long enough for RTC wake. Test wake latency and missed first frames with a traffic generator. This design uses CAN wake, with no independent ignition comparator.
- **USB.** A5 and B5 each have their own 5.1 kΩ Rd. A6/B6 share D+, A7/B7 share D−. The [USBLC6-2SC6](https://www.st.com/resource/en/datasheet/usblc6-2.pdf) steering rail uses SYS5 with C16, avoiding a direct path from the powered data pull-up to an unplugged VBUS. C19 bypasses raw VBUS. R10/R11 are 22 Ω series parts. USB is a full-speed device with native Serial/JTAG CDC, no PD or host sourcing. The board lacks independent VBUS-valid sensing. Check attach, unplug, inrush, suspend current and car-only D+ behavior. [Espressif's self-powered USB guidance](https://docs.espressif.com/projects/esp-usb/en/latest/esp32s3/usb_device.html#self-powered-device) calls for VBUS monitoring before claiming compliance. The two power inputs share a ground. Use an isolated bench setup where ground potentials may differ.
- **Stack.** Order [JLC04161H-7628](https://jlcpcb.com/impedance), nominal 1.6 mm. From the top, JLC specifies 35 µm signal copper, 210.4 µm 7628 prepreg, 15.2 µm GND, 1.065 mm core, 15.2 µm 3V3, 210.4 µm prepreg and 35 µm bottom copper. KiCad models the core as 1.0588 mm to close the nominal 1.6 mm total including two 10 µm mask layers. Use the fab's buildup for impedance. Keep USB over continuous L2 ground. Avoid plane cutouts below data pairs. L4 references L3, so verify return paths at transitions. Confirm 90 Ω differential USB and the 120 Ω CAN target with the fabricator's actual etch and mask model. Clearance checks alone cannot certify impedance.
- **RF.** U1 sits at (31.25, 37.65), with its 18 mm antenna section spanning X = 22.25–40.25 and extending 5.90 mm beyond the board to Y = 50.40. J2 is rotated 180° at (5.75, 40.825). The 7.35 mm shell ends flush at Y = 44.50. Its 8.94 mm STEP width gives **12.03 mm horizontal metal clearance** from the antenna, calculated as 22.25 − (5.75 + 4.47). Even the outer edge of the J2 anchor land at X = 10.57 leaves 11.68 mm. The port sits 8.9 mm inside the outer rear face. The [model checks](enclosure/clearances.json) give 0.576 mm minimum clearance for a 13.0 × 7.2 mm R1.0 boot in the flared 14.2 × 8.6 mm tunnel. U1 clears the rear pocket by 1.20 mm and the ceiling by 5.60 mm.
- **Antenna rule.** A four-layer keepout blocks tracks, vias, pads and pours across X = 11.5–51 and Y = 44.4–65.5. The local U1 courtyard reserves 10.75 mm of lateral space on the USB side beyond the antenna, with the full 15 mm on the other side. This uses the off-board antenna placement in [Espressif's guidelines](https://docs.espressif.com/projects/esp-hardware-design-guidelines/en/latest/esp32s3/pcb-layout-design.html). It does not provide 15 mm to the USB shell. Use unfilled ASA/ABS around the antenna and test RF with USB connected and disconnected.

## First article checks

1. In the placement preview compare physical pin 1 with board pads, especially Q1, U2–U4, D3–D7, J1 and J2. The C383253 catalog footprint starts with gate at lower right, 180° from the standard unrotated KiCad SOT-23. Check connector offsets, module overhang, through-hole assembly, exposed-pad paste and polarity. Keep the split termination and J3 off the CPL.
2. Before connecting a vehicle, check harness continuity, absence of shorts, and that the unpowered CAN pair has no 120 Ω shunt. Power from a current-limited supply and verify both rails, standby defaults and startup waveforms. Exercise USB-only, car-only and combined hot plug with reverse current probes.
3. Validate voltage error, 6 V crank recovery, thermal rise, transients, dark current and wake behavior. Capture USB enumeration in both orientations and CAN frame timing on a terminated bench fixture. Record measured results before unattended use.
4. Compare backup bytes and CRC results against a known bench image. Interrupt staging at each persistence step. Confirm a partial image, wrong CAL ID, changed boot byte, bad checksum, nonzero RPM or low voltage leaves the write path closed. Keep any erase/commit testing on a simulator until recovery and power-fault behavior are independently established.

## Review package

Open [Atlas-Link.kicad_pro](kicad/Atlas-Link.kicad_pro) with the local symbol and footprint tables in place. The Rev B.1 checks and exports used KiCad CLI 10.0.9. For a nonstandard library path, set `KICAD8_3DMODEL_DIR` to the installed KiCad 3D library for the inherited model paths.

| File | Scope |
|---|---|
| [Sheet](kicad/review/Atlas-Link.pdf) and [top view](kicad/review/Atlas-Link.png) | Layout review. The fuse model uses an 1812 body proxy. Use actual component drawings for mechanical fit. |
| [Gerbers and drills](kicad/review/Atlas-Link-gerbers.zip) | Four copper layers, two masks, two silkscreens, front paste, outline and separate PTH/NPTH Excellon files. All share the bottom-left origin. |
| [CPL](kicad/review/cpl-jlcpcb.csv) | KiCad native angles, top only, mm from bottom left. Match all 53 parts against JLC's placement preview before release. Check module and connector offsets and polarity. Hand-fit J1 after assembly. |
| [ERC](kicad/review/erc.rpt), [DRC](kicad/review/drc.rpt), [refill](kicad/review/refill.rpt) | No reported errors or warnings under the project rules. Both DRC runs included schematic parity. The reports list KiCad's ignored checks. |

Run `python kicad/check_export.py` from this directory with KiCad CLI 10 in PATH or set `KICAD_CLI` to its full path. The script checks both saved and refilled planes, tests connector and strap assignments, compares schematic fields with the BOM and catalog, and matches the CPL before exporting. The script rebuilds the [fabrication package](kicad/fab/), populated STEP and GLB, and board render. The stock observation is a separate snapshot. The local footprint library includes patterns adapted from the [KiCad footprint libraries](https://gitlab.com/kicad/libraries/kicad-footprints) under the [KiCad library license](https://www.kicad.org/libraries/license/).

The Gerber audit checks both J1 copper rows, six plated eyes, the mounting drills and outline. J1 and the three optional termination lands have no stencil apertures. U1 uses 0.20 mm thermal drills and U3 has 0.30 mm vias in the exposed pad. Specify filled and capped via-in-pad processing or agree on a qualified alternative with assembly engineering before release. Ordinary open drills can wick paste. USB data stays on F.Cu over the L2 ground plane. CANH runs on top and CANL comes through the J1.14 eye from B.Cu to the top. The optional termination branches and USB breakouts interrupt uniform spacing. Impedance and signal quality still need bench verification.

Run `python -B kicad/check_geometry.py` with sexpdata and Shapely 2 after the enclosure build. It compares all 61 footprint locations and rotations with the enclosure input, checks the two mounts, verifies the four-layer keepout, checks the saved plane polygons and tests ground coverage under the USB tracks. The [enclosure checks](enclosure/README.md) use component envelopes and separate mesh comparisons against the populated KiCad model.

## Firmware boundary and review decision

[Firmware setup and commands](firmware/README.md) cover the ESP-IDF project, storage and tests. Run `python -B firmware/tests/test_core.py` here. The MSVC C11 build with warnings treated as errors passed the command and telemetry harness and 12 core tests. The IDF toolchain was unavailable. No ECU, powered PCB, enclosure or radio was tested.

The decision was whether a wireless test request may send the exact Python test-write sequence to a physical ECU. The [reference flasher](../../tools/sti/sti_sh7058_flash.py) sends blank-page even during test-write. It relies on the kernel honoring flash-disable. The [backup helper](../../tools/sti/sti_sh7058_backup.py) also accepts fewer than twelve active checksum entries. The firmware requires the exact twelve known ranges and rejects any changed boot byte. Backup needs an already running compatible RAM kernel. The device has no security unlock or kernel loader. It performs a read-only preflight and local stock comparison for test-write and rejects real-write. The host mock exercises both complete block sequences, confirmation, per-block voltage checks and all sixteen post-operation CRCs. A local change mask cannot establish which blocks differ on a live ECU.

**Rev A firmware review history.** The browser host was unavailable. Local review of both scripts and the mock tests supported keeping the physical CAN path read-only. Defer programming until a bench fixture verifies kernel behavior, supply interruption, explicit authorization and recovery. First compare a read-only backup against known bytes and a captured diagnostic trace.
