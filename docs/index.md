---
carousels:
  - images:
    - image: /assets/atlas.png
    - image: /assets/atlas2.png
    - image: /assets/atlas3.png
    - image: /assets/atlas4.png
    - image: /assets/atlas5.png
    - image: /assets/atlas6.png
    - image: /assets/atlas7.png
---

# Atlas-STI — Open-Source Tuning & ECU Platform for 2013–2021 USDM WRX STI

**Official site:** [openflat4.com](https://openflat4.com/) · **Source:** [github.com/tristanmcpherson/atlas-sti](https://github.com/tristanmcpherson/atlas-sti)

**Atlas-STI** is a free, open-source (AGPL-3.0) desktop calibration suite, **AtlasMod v2.1** custom firmware platform, offline ECU emulator, and SocketCAN diagnostic/flashing toolkit built for **2013–2021 USDM Subaru WRX STI (EJ257)** ECUs. No proprietary handhelds, no cloud lock-in, and no closed-source binary ROM patches.

{% include carousel.html height="50" unit="%" duration="7" number="1" %}

---

## Verified Today vs. Active Research / Bench-Pending

| Area | Current Status |
| :--- | :--- |
| **Offline 160-Table STI ROM Editor & 12-Block Checksums** (2015 `AE5R100V`/`200V`, 2013 `AE5L500V`/`700V`) | **Verified** |
| **SocketCAN (`sti-pi`) 1 MiB Stock Backup, 16-Block CRC32 Flash & SSM2 Diagnostics** | **Live-ECU Verified** (`AE5R100V`) |
| **OBDX Pro VX USB Read-Only SSM2 Logging & Diagnostics** | **Verified** |
| **Offline ECU Emulator, Virtual Car Simulator & Flight Recorder / Crank Balance** | **Verified (Offline Emulation)** |
| **AtlasMod v2.1 Firmware Suite, CAN `0xB8` Real-Time RAM Tuning (RTT), Ghost HUD & Tier-1 Physics** | **Emulated / Bench-Pending** *(C99 + SH-2E emulated on `AE5R100V`/`200V`; requires bench ECU validation before live-vehicle use)* |
| **Atlas-Link Open-Hardware ESP32-S3 OBD-II Dongle** (`hardware/open-obd2-dongle/`) | **Pre-Prototype Hardware Design** |

---

## AtlasMod v2.1 Full Firmware Suite (*2015 USDM STI `AE5R100V`/`AE5R200V` — Emulated / Bench-Pending*)

Written in auditable **C99** (`firmware/atlasmod/`), compiled to big-endian SH-2E machine code (`sh-elf-gcc`), and verified in both host C99 safety suites and full SH-2E ROM emulation: **26 surgical literal-pool hooks** in blank flash (`19,080 B` code + `3,916 B` core calibration + `808 B` Next-Gen/Physics calibration), **`3,264 B` provably unreferenced SRAM (`0xFFFF1300..0xFFFF1FBF`)**, and 100% unified SI units (`kPa`, `°C`, `km/h`, `λ`). All advanced interventions default **OFF** and preserve OEM `6,700 / 6,600 RPM` rev limits until explicitly enabled and bench-verified.

* **Core Calibration & Motorsport Suite:** 16×16 Speed Density, 8×8 Hybrid MAF-to-SD Blend, Full Flex Fuel (IPW, 16×16 Spark, Boost, WGDC, Cranking, Tip-In, 8×8 Intake & Exhaust AVCS Flex Adders), 4-Slot Live Multi-Map Switching + Anti-Theft Immobilizer PIN, Boost/WGDC/Rev-Limit by Gear (1st–6th), 2-Step Launch Control, Flat-Foot Shifting, Rolling Launch, DBW Auto-Blip Rev-Match, Overrun Burble, Rally Anti-Lag, 1-3-2-4 Crank-Synced Rotational Idle, Differential Fuel Pressure `sqrt(P_ref / P_diff)` IPW compensation, and Multi-Sensor Failsafes (Diff FP, Wideband Lean Cut, Oil Pressure/Temp, Per-Cyl EGT, Overboost, Coolant/IAT Overheat).
* **Transactional Real-Time RAM Tuning (RTT) Over CAN `0xB8` (`StiRttSession`, `StiRttWindow`, `tools/sti/sti_rtt_tool.py`):** Live no-flash editing of the 16×16 VE table, 16×16 Flex Spark table, and global boost/WGDC/timing/fuel trims in SRAM (`0xFFFF1300`, `'RTT2'`) using IEEE CRC-32, monotonic revision counters, and NaN/bounds rejection — auto-synced with the open calibration in Atlas with 1-click ROM baking. (`tools/sti/sti_can1_tool.py` remains strictly read-only.)
* **Next-Gen On-ECU Capabilities (`atlasmod_nextgen.c`, `atlasmod_hud.c`, `FlightRecorder`):**
  1. **Zero-Wire CAN Virtual Sensor Bus (`0xFFFF1B24`):** Wideband lambda, ethanol %, fuel/oil pressure & temp, 4× EGT, 4-wheel speeds, and steering angle over CAN with a 200 ms hardware watchdog.
  2. **Closed-Loop WOT Wideband Lambda PID (8×8 target λ) + Opt-In Auto-VE Cell Learning** with a 40 ms exhaust-transport delay buffer.
  3. **4-Wheel Ackermann Slip Spark-Retard Traction Control** + **Crank-Synced Per-Cylinder Knock Attribution**.
  4. **On-ECU 16-Frame Auto-Freeze Black-Box Flight Recorder & Crank-Tooth Cylinder Balance Scope**.
  5. **Stealth Factory Cluster & Center-Dash MFD "Ghost HUD":** Multiplexes 6 live digital gauge pages (Stock Boost, Ethanol %, Wideband Lambda, Total Knock Retard, Diff Fuel Pressure, IAM) onto the factory 2015+ STI center-dash MFD boost screen via CAN `0x360`, stationary tachometer parameter readout via `0x140` (`< 0.5 km/h` safety-interlocked), and cluster upshift light via `0x361` — zero aftermarket gauges required.
* **Optional First-Principles Tier-1 Physics Suite (`atlasmod_physics.c` — each independently toggleable, default OFF):**
  * **Porsche 992 Cold Air-Pump Dynamic Boost Preload:** Overrun open-butterfly + closed-wastegate air-pump mass-flow preload strictly coupled to 100% fuel cut (`0` exhaust combustion, safe for street catalysts/turbos).
  * **Injector Dynamics 2D-Deadtime / Ballistic Short-Pulse Width Adder (SPWA) + C.F. Aquino Ethanol/Coolant X-Tau Wall-Film Puddle Observer.**
  * **EJ257 Cylinder #4 Thermal-Soak Integrator + Low-RPM Residence-Time LSPI Boost Shield** (selectively trims only Cylinder #4 under sustained heat soak while Cylinders #1–#3 keep full MBT).
  * **Optional Virtual Turbocharger Compressor-Map Digital Twin** (surge margin & shaft-speed ceiling; defaults OFF for turbos without published compressor maps).

---

## Tuner-First Desktop UI & Hardware Connectivity

* **Project Tree & Workspace Overhaul (`ProjectTreeTab`, `StiPatchManagerWindow`, `StiRttWindow`, `EditorToolbar`):** Logical tuning-workflow Project Tree with 2-level sub-folders, **95 native `AtlasMod v2.1` tables** exposed automatically on load alongside 160 stock STI tables, distinct 3D/2D/scalar icons & live value badges, live `Modified` diff filter, native engineering units out of the box, 1-click STI toolbar shortcuts, and interactive `AtlasMod v2.1` Core & Physics checkbox toggles in **Patch & Feature Manager**.
* **Hardware Connectivity:** Works with **SocketCAN (`sti-pi`)** (live-verified backup/flash/SSM2), **OBDX Pro VX** (read-only USB SSM2 logging & diagnostics), **Tactrix OpenPort 2.0**, and our open-hardware **Atlas-Link** ESP32-S3 adapter design (`hardware/open-obd2-dongle/`).

---

## Supported USDM WRX STI Model Years

For full interface and map coverage, see [openflat4.com/roms](https://openflat4.com/roms) or the [support page](./support.html).

| Model Year | Calibration IDs | Coverage | Status |
| :--- | :--- | :--- | :--- |
| **2015 USDM WRX STI** | `AE5R100V`, `AE5R200V` | 160 stock tables + 95 native AtlasMod v2.1 tables | ![Supported](https://badgen.net/badge/color/Supported/green?label=) Live backup/flash/SSM2; AtlasMod v2.1 & RTT *bench-pending* |
| **2013 USDM WRX STI** | `AE5L500V`, `AE5L700V` | 160 stock tables, presets, 12-block checksums | ![Supported](https://badgen.net/badge/color/Supported/green?label=) Offline editing, 27-ch SSM2, rotational-idle sim |
| **2014, 2016, 2021 USDM STI** | `AE5Q100V`, `AE5Q200V`, `AE5T110V`, `AE5T200V`, `AE5Z800A00G` | 31–33 core editable tables | ![Supported](https://badgen.net/badge/color/Supported/green?label=) Core editing + 22-ch SSM2 logging |
| **2016–2020 USDM STI** | `AE5T300V`, `AE5W200V`, `AE5Z120V`, `AE5Z120W`, `AE5Z330V`, `AE5Z510V00G` | 23–33 reference layouts + 14 ID-only entries | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) Reference comparison + 22-ch SSM2 logging |

---

## Safety & License

* Modifying ECU calibrations or flashing experimental firmware carries inherent risk to your engine and ECU. Never flash bench-pending prototypes onto a live vehicle without independent bench verification.
* Atlas-STI is licensed under the [GNU Affero General Public License v3.0 (AGPL-3.0)](https://www.gnu.org/licenses/agpl-3.0.en.html). Source code and AtlasMod v2.1 C99 firmware live on [GitHub](https://github.com/tristanmcpherson/atlas-sti).
