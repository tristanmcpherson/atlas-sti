# Atlas-STI

Open-source ECU calibration, SH-2E emulation, and diagnostic toolkit built specifically for **2013–2021 USDM Subaru WRX STI (EJ257 / Renesas SH7058)** ECUs.

Forked from [kylehulscher/atlas](https://github.com/kylehulscher/atlas) (`9149928`) and focused exclusively on the GR/GV and VA WRX STI platform — legacy VB WRX flash/connection paths are disabled in the desktop app, and all STI definitions, checksum logic, SH-2E emulation, and SocketCAN tools live cleanly alongside it.

## Supported Vehicles & Revisions (USDM WRX STI)

| Model Year | Calibration IDs | Offline Editing | Diagnostics / Emulation |
|---|---|---|---|
| **2015** | `AE5R100V`, `AE5R200V` | **Full (160 tables / 9,624 cells)** + reversible SDF3 custom tables, conversion presets, & SH7058 12-block checksums | 27-ch SSM2 (22 std + 5 ext RAM), Engine-off pressures, TGV `D10`/`D11` check, SH-2E emulator & virtual car simulator, SocketCAN backup/flash tools |
| **2013** | `AE5L500V`, `AE5L700V` | **Full (160 tables / 9,624 cells)** + conversion presets & SH7058 12-block checksums | 27-ch SSM2 (22 std + 5 ext RAM), offline rotational-idle simulator |
| **2014, 2016, 2021** | `AE5Q100V`, `AE5Q200V`, `AE5T110V`, `AE5T200V`, `AE5Z800A00G` | Core offline map definitions (31–33 tables) | 22-ch standard SSM2 logging |
| **2016–2020 (Reference)** | `AE5T300V`, `AE5W200V`, `AE5Z120V`, `AE5Z120W`, `AE5Z330V`, `AE5Z510V00G` | SHA-256-verified reference comparison layouts (23–33 tables) | 22-ch standard SSM2 logging |
| **2015–2021 (ID-only)** | 14 additional USDM revisions (`AE5R101V`, `AE5R300V`, `AE5T201V`, etc.) | Calibration ID identification only | 22-ch standard SSM2 logging |

See [STI-2013.md](STI-2013.md) and [java/src/main/resources/sti/SOURCES.md](java/src/main/resources/sti/SOURCES.md) for catalog provenance, address verification, and revision boundaries.

## Key Features

- **Offline STI ROM Editor (`java/`):** Import 1 MiB `.bin`/`.hex` STI ROMs as immutable stock references, create editable tuning copies, edit 160 cataloged 1D/2D/3D tables (9,624 cells) across fuel, MAF, injector flow/latency, MAP/IAT scaling, ignition timing, knock, boost/WGDC, dual AVCS, DBW, fuel pump duty, AF #1/#3 limits, rev limits, idle targets, and verified DTC switches, with automatic 12-block SH7058 checksum recalculation and SHA-256 verified `.bin` export.
- **Custom Features, Reversible SDF3 Patch & Conversion Presets (`java/`):** Manage binary SDF3 v3 quad-hook patch install/revert with dynamic custom tables and previewable multi-table presets (**Calibration → STI Custom Features, Patches (SDF3) & Presets...**): *MAF-less Speed Density Setup*, *Full-Time Open Loop (No Front O2)*, and *Single-Pump 20 psi Spring Safe Mode*.
- **SH-2E CPU/FPU Emulator & 2015 STI Virtual Car Simulator (`java/` & `tools/sti/`):** Executes actual big-endian Renesas SH-2E machine code from 1 MiB `AE5R100V`/`AE5R200V` ROMs with flash-write, bounds, delay-slot, and ABI safety traps. Includes an interactive desktop simulator (**Calibration → 2015 STI SH-2E Car Simulator & SD/Flex Patch...**, or launch with `--car-sim`) exercising v3 quad-hook Speed Density, `D10` Flex Fuel, `D11` differential fuel-pressure safety cuts, overboost protection, and rotational idle.
- **Offline Rotational Idle Modeling (`java/`, `docs/sti-rotational-idle/`, `experimental/rotational-idle/`):** Deterministic 1-3-2-4 firing-order scheduler with Swing UI, trace export, and a standalone C99 + SH-2/SH-2E cross-validation harness.
- **Read-Only OBDX Pro VX USB Diagnostics (`java/`):** Native OBDX Pro binary DVI and legacy ELM327 ASCII transports, 22–27 ch SSM2 CSV logging, engine-off MAP/baro/P244 pressure checks, TGV `D10`/`D11` input checks, offline `2015 STI demo` mode, and experimental read-only ROM dump.
- **Standalone Python SH-2E & SocketCAN Toolkit (`tools/sti/`):** Pure-stdlib Linux SocketCAN diagnostics (`sti_can1_tool.py`), read-only 1 MiB stock ROM backup (`sti_sh7058_backup.py`), safety-interlocked SH7058s CAN flasher (`sti_sh7058_flash.py`), SH-2E emulator (`sh2e_emu.py`), v3 SD/Flex patch builder (`sh2e_sd_flex_patch.py`), and [2015 STI SH7058 ROM Architecture notes](tools/sti/2015-STI-ROM-Architecture.md).

## Repository Layout & Safety Boundaries

| Path | Contents | Vehicle Bus Access |
|---|---|---|
| `java/` | Atlas-STI desktop app (JDK 21 / Gradle). Detailed workflow in [STI-2013.md](STI-2013.md). | **Strictly read-only** (no ECU write/flash path; optional patched-ROM *file export* only). |
| `docs/sti-rotational-idle/` | Rotational-idle walkthrough, sample trace, and preview. | Offline only. |
| `experimental/rotational-idle/` | Standalone C99 rotational-idle scheduler and SH-2/SH-2E simulator tests. | Offline only. |
| `tools/sti/` | Standalone Python 3 [SH-2E & SocketCAN utilities](tools/sti/README.md). | Read-only except `sti_sh7058_flash.py` (defaults to `--mode test-write`; real flash requires `--mode write --confirm-flash`, verified 1 MiB backup, `0 RPM`, `>= 12.2 V`, valid 12/12 checksums, untouched bootloader, and external FastECU RAM kernel). |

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

Optional CLI flags: `--open-rom <path-to-rom>` and `--car-sim`.

### Python SH-2E & SocketCAN Tools (Python 3.10+, stdlib only)

From the repository root:

```powershell
python -m unittest discover -s tools/sti/tests -v
```

See [tools/sti/README.md](tools/sti/README.md) for optional environment variables (`STI_ROM_DIR`, `FASTECU_KERNELS_DIR`, `STI_STOCK_BACKUP_BIN`, `STI_TARGET_BIN`) that enable full ROM and kernel fixture tests.

## Warnings & Disclaimers

- **ECU & engine risk:** Modifying ECU calibrations or flashing firmware can brick an ECU or damage an engine. Always keep a verified 1 MiB stock backup, validate changes in the SH-2E emulator/bench environment first, and use these tools entirely at your own risk.
- **Compliance:** Use this software strictly in accordance with all applicable local, state, and federal laws and emissions regulations.

## Upstream & License

Atlas-STI is an independent fork of [kylehulscher/atlas](https://github.com/kylehulscher/atlas) and remains licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)** — see [LICENSE](LICENSE).
