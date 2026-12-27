# Atlas-STI

**Website:** [openflat4.com](https://openflat4.com/) · **License:** GNU AGPL-3.0

Open-source desktop ECU calibration, **AtlasMod v2.1** custom firmware, Real-Time RAM Tuning (RTT), offline emulation, and SocketCAN diagnostic/flashing toolkit built specifically for **2013–2021 USDM Subaru WRX STI (EJ257)** ECUs.

Forked from [kylehulscher/atlas](https://github.com/kylehulscher/atlas) (`9149928`) and focused exclusively on the GR/GV and VA WRX STI platform — legacy VB WRX flash/connection paths are disabled in the desktop app, and all STI definitions, checksum logic, AtlasMod C99 firmware, SH-2E emulation, and SocketCAN tools live cleanly alongside it.

## Supported Vehicles & Revisions (USDM WRX STI)

| Model Year | Calibration IDs | Offline Editing & Custom Firmware | Diagnostics / Emulation / Flashing |
|---|---|---|---|
| **2015 STI** (VA) | `AE5R100V`, `AE5R200V` | **Full (160 stock tables / 9,624 cells)** + **95 native AtlasMod v2.1 tables** (*emulated / bench-pending*), reversible SDF3 v3 custom tables, conversion presets & 12-block checksums | 27-ch SSM2 (22 std + 5 ext RAM), Engine-off pressures, TGV `D10`/`D11` check, Flight Recorder & Crank Balance, virtual car simulator, live-verified SocketCAN backup & flash, CAN `0xB8` RTT (*bench-pending*) |
| **2013 STI** (GR/GV) | `AE5L500V`, `AE5L700V` | **Full (160 stock tables / 9,624 cells)** + conversion presets & 12-block checksums | 27-ch SSM2 (22 std + 5 ext RAM), offline rotational-idle simulator |
| **2014, 2016, 2021 STI** | `AE5Q100V`, `AE5Q200V`, `AE5T110V`, `AE5T200V`, `AE5Z800A00G` | Core offline map definitions (31–33 tables) | 22-ch standard SSM2 logging |
| **2016–2020 STI (Reference)** | `AE5T300V`, `AE5W200V`, `AE5Z120V`, `AE5Z120W`, `AE5Z330V`, `AE5Z510V00G` | SHA-256-verified reference comparison layouts (23–33 tables) | 22-ch standard SSM2 logging |
| **2015–2021 STI (ID-only)** | 14 additional USDM revisions (`AE5R101V`, `AE5R300V`, `AE5T201V`, etc.) | Calibration ID identification only | 22-ch standard SSM2 logging |

See [STI-2013.md](STI-2013.md) and [java/src/main/resources/sti/SOURCES.md](java/src/main/resources/sti/SOURCES.md) for catalog provenance, address verification, and revision boundaries.

## Key Features

### Tuner-First Desktop Calibration Suite (`java/`)
- **160 Stock STI Tables + 95 Native AtlasMod v2.1 Tables:** Logical tuning-workflow Project Tree with 2-level sub-folders, distinct 3D/2D/scalar icons and live value badges, live `Modified` diff filter, native engineering units out of the box, 1-click STI toolbar shortcuts, and interactive `AtlasMod v2.1` Core & Physics checkbox toggles in **Patch & Feature Manager**.
- **Immutable Provenance & Checksums:** Import 1 MiB `.bin`/`.hex` ROMs as read-only stock references or editable modified copies, run previewable conversion presets (*MAF-less Speed Density Setup*, *Full-Time Open Loop*, *Single-Pump 20 psi Spring Safe Mode*), recalculate all 12 active SH7058 checksum blocks automatically, and export SHA-256 verified binaries.
- **[Flight Recorder & Crank Balance](tools/sti/flight/README.md):** Automatic 2015 roughness clips, Haltech and SSM2 review, SH-2E A/B replay, and self-contained HTML reports (**Diagnostics → Flight Recorder & Crank Balance**, or `--flight-recorder`).
- **Offline SH-2E CPU/FPU Emulator & Virtual Car Simulator:** Executes big-endian SH-2E machine code from 1 MiB `AE5R100V`/`AE5R200V` ROMs with flash-write, bounds, delay-slot, and ABI safety traps (**Simulation → 2015 STI Car Simulator**, or `--car-sim`), plus offline 1-3-2-4 rotational-idle modeling (`docs/sti-rotational-idle/`, `experimental/rotational-idle/`).
- **Read-Only OBDX Pro VX USB Diagnostics:** Native OBDX Pro binary DVI and legacy ELM327 ASCII transports, 22–27 ch SSM2 CSV logging, engine-off MAP/baro/P244 pressure checks, TGV `D10`/`D11` input checks, offline `2015 STI demo`, and experimental read-only ROM dump.

### AtlasMod v2.1 Full SH-2E Firmware Suite (`firmware/atlasmod/` — *Emulated / Bench-Pending*)
Clean-room C99 → big-endian SH-2E firmware verified in host C99 and SH-2E emulation across both `AE5R100V` and `AE5R200V` (26 surgical literal-pool hooks, `19,080 B` code + `3,916 B` core calibration + `808 B` Next-Gen/Physics calibration, `3,264 B` provably unreferenced SRAM `0xFFFF1300..0xFFFF1FBF`, 100% unified SI units `kPa`/`°C`/`km/h`/`λ`). All advanced interventions default **OFF** and preserve OEM `6,700 / 6,600 RPM` rev limits until explicitly enabled and bench-verified:
- **Core Calibration & Motorsport Suite:** 16×16 Speed Density, 8×8 Hybrid MAF-to-SD Blend, Full Flex Fuel (IPW, 16×16 Spark, Boost, WGDC, Cranking, Tip-In, 8×8 Intake & Exhaust AVCS Flex Adders), 4-Slot Live Multi-Map Switching + Anti-Theft Immobilizer PIN, Boost/WGDC/Rev-Limit by Gear (1st–6th), 2-Step Launch Control, Flat-Foot Shifting, Rolling Launch, DBW Auto-Blip Rev-Match, Overrun Burble, Rally Anti-Lag, 1-3-2-4 Crank-Synced Rotational Idle, Differential Fuel Pressure `sqrt(P_ref / P_diff)` IPW compensation, and Multi-Sensor Failsafes (Diff FP, Wideband Lean Cut, Oil Pressure/Temp, Per-Cyl EGT, Overboost, Coolant/IAT Overheat).
- **Transactional Real-Time RAM Tuning (RTT) Over CAN `0xB8` (`StiRttSession`, `StiRttWindow`, `tools/sti/sti_rtt_tool.py`):** Live no-flash editing of the 16×16 VE table, 16×16 Flex Spark table, and global boost/WGDC/timing/fuel trims in SRAM (`0xFFFF1300`, `'RTT2'`) using IEEE CRC-32 + monotonic revision counters + NaN/bounds rejection, auto-synced with the open calibration in Atlas with 1-click ROM baking.
- **Next-Gen On-ECU Capabilities (`atlasmod_nextgen.c`, `atlasmod_hud.c`):**
  - **Zero-Wire CAN Virtual Sensor Bus (`0xFFFF1B24`):** Wideband lambda, ethanol %, fuel/oil pressure & temp, 4× EGT, 4-wheel speeds, and steering angle over CAN with a 200 ms hardware watchdog.
  - **Closed-Loop WOT Wideband Lambda PID (8×8 target λ) + Opt-In Auto-VE Cell Learning** with a 40 ms exhaust-transport delay buffer.
  - **4-Wheel Ackermann Slip Spark-Retard Traction Control** and **Crank-Synced Per-Cylinder Knock Attribution**.
  - **On-ECU 16-Frame Auto-Freeze Black-Box Flight Recorder & Crank-Tooth Cylinder Balance Scope**.
  - **Stealth Factory Cluster & Center-Dash MFD "Ghost HUD":** Multiplexes 6 live digital gauge pages (Stock Boost, Ethanol %, Wideband Lambda, Total Knock Retard, Diff Fuel Pressure, IAM) onto the factory 2015+ STI center-dash MFD boost screen via CAN `0x360`, stationary tachometer parameter readout via `0x140` (`< 0.5 km/h` safety-interlocked), and cluster upshift light via `0x361` — zero aftermarket gauges required.
- **Optional First-Principles Tier-1 Physics Suite (`atlasmod_physics.c` — each independently toggleable, default OFF):**
  - **Porsche 992 Cold Air-Pump Dynamic Boost Preload:** Overrun open-butterfly + closed-wastegate air-pump mass-flow preload strictly coupled to 100% fuel cut (`0` exhaust combustion, safe for street catalysts/turbos).
  - **Injector Dynamics 2D-Deadtime / Ballistic Short-Pulse Width Adder (SPWA) + C.F. Aquino Ethanol/Coolant X-Tau Wall-Film Puddle Observer.**
  - **EJ257 Cylinder #4 Thermal-Soak Integrator + Low-RPM Residence-Time LSPI Boost Shield** (selectively trims only Cylinder #4 under sustained heat soak while Cylinders #1–#3 hold full MBT).
  - **Optional Virtual Turbocharger Compressor-Map Digital Twin** (surge margin & shaft-speed ceiling; defaults OFF for turbos without published compressor maps).

### SocketCAN Toolkit & Open Hardware
- **Standalone Python SocketCAN & SH-2E Toolkit (`tools/sti/`):** Pure-stdlib Linux SocketCAN diagnostics (`sti_can1_tool.py`, strictly read-only), live-verified 1 MiB stock ROM backup (`sti_sh7058_backup.py`), safety-interlocked SH7058s CAN flasher (`sti_sh7058_flash.py`), experimental RTT CLI (`sti_rtt_tool.py`), SH-2E emulator (`sh2e_emu.py`), v3 SD/Flex patch builder (`sh2e_sd_flex_patch.py`), and [2015 STI ROM Architecture notes](tools/sti/2015-STI-ROM-Architecture.md).
- **Atlas-Link Open-Hardware OBD-II Dongle (`hardware/open-obd2-dongle/`):** KiCad 10 ESP32-S3 CAN/BLE/Wi-Fi/USB-C PCB and 3D-printable ASA shell (pre-prototype).

## Repository Layout & Safety Boundaries

| Path | Contents | Vehicle Bus Access |
|---|---|---|
| `java/` | Atlas-STI desktop app (JDK 21 / Gradle). Detailed workflow in [STI-2013.md](STI-2013.md). | **Read-only** diagnostics (RTT UI runs in simulation mode until bench-verified ECU transport is enabled; ROM edits are offline *file export* only). |
| `firmware/atlasmod/` | **AtlasMod v2.1** C99 → SH-2E firmware suite, Ghost HUD, Tier-1 physics, and host/SH-2E verification harness (*bench-pending*). | Offline build & SH-2E emulation only. |
| `docs/sti-rotational-idle/` | Rotational-idle walkthrough, sample trace, and preview. | Offline only. |
| `experimental/rotational-idle/` | Standalone C99 rotational-idle scheduler and SH-2/SH-2E simulator tests. | Offline only. |
| `hardware/open-obd2-dongle/` | Open-hardware **Atlas-Link** ESP32-S3 CAN/BLE/Wi-Fi/USB-C OBD-II dongle. | Hardware design & firmware (pre-prototype). |
| `tools/sti/` | Standalone Python 3 [SH-2E & SocketCAN utilities](tools/sti/README.md). | `sti_can1_tool.py` & `sti_sh7058_backup.py` are strictly read-only; `sti_sh7058_flash.py` is safety-interlocked; `sti_rtt_tool.py` is experimental/bench-pending. |

Stock Subaru ROM binaries, vehicle backups, personal calibration exports, and third-party FastECU kernels are intentionally excluded from this repository.

## Building & Running Tests

### Java Desktop App (JDK 21)

Set `STI_ROM_DIR` to a local folder containing reference `.hex` files to include ROM-backed tests (when unset, ROM-dependent tests skip cleanly):

```powershell
cd java
.\gradlew.bat test --tests '*Sti*Test' --tests '*Vx*Test' --tests '*Ssm2*Test' --tests '*Obdx*Test' --tests '*Sh7058*Test' --tests '*RotationalIdleTest' --tests '*Sh2eEmulatorTest' --tests '*TableEditorRegressionTest' --tests '*OfflineManagerTest' --tests '*ArithmeticOperationTest'
```

Run the desktop app:

```powershell
.\gradlew.bat installDist
.\build\install\atlas\bin\atlas.bat
```

Optional CLI flags: `--open-rom <path-to-rom>`, `--car-sim`, and `--flight-recorder`.

### Python SH-2E & SocketCAN Tools (Python 3.10+, stdlib only)

From the repository root:

```powershell
python -m unittest discover -s tools/sti/tests -v
```

### AtlasMod v2.1 C99 → SH-2E Firmware (WSL Ubuntu / Linux)

See [firmware/atlasmod/README.md](firmware/atlasmod/README.md) for host C99 safety suites, `sh-elf-gcc` cross-compilation (`bash build_sh2e.sh`), and full adversarial SH-2E emulation (`python3 -O tools/patch_and_verify.py`).

## Warnings & Disclaimers

- **ECU & engine risk:** Modifying ECU calibrations or flashing experimental firmware can brick an ECU or damage an engine. Always keep a verified 1 MiB stock backup, validate changes in the SH-2E emulator and bench ECU environment first, and use these tools entirely at your own risk.
- **Compliance:** Use this software strictly in accordance with all applicable local, state, and federal laws and emissions regulations.

## Upstream & License

Atlas-STI is an independent fork of [kylehulscher/atlas](https://github.com/kylehulscher/atlas) and remains licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)** — see [LICENSE](LICENSE).
