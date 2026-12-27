# Detailed Support Information — Atlas-STI

**Live catalog:** [openflat4.com/roms](https://openflat4.com/roms)

## Supported Hardware Interfaces

| Device | Windows | Linux / Raspberry Pi | macOS | Capabilities |
| :--- | :--- | :--- | :--- | :--- |
| **SocketCAN (`sti-pi` / MCP2515 / CANable)** | — | ![Supported](https://badgen.net/badge/color/Supported/green?label=) | — | Live-verified 1 MiB backup, 16-block CRC32 flashing & read-only SSM2 *(CAN `0xB8` RTT bench-pending)* |
| **OBDX Pro VX** | ![Supported](https://badgen.net/badge/color/Supported/green?label=) | ![Supported](https://badgen.net/badge/color/Supported/green?label=) | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) | USB CAN ISO-TP read-only diagnostics & 22–27 ch SSM2 logging |
| [Tactrix OpenPort 2.0](https://www.tactrix.com/) | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) | Upstream J2534 transport (STI RTT bench-pending) |
| **Atlas-Link (Open-Hardware ESP32-S3)** | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) | Open KiCad 10 PCB + 3D-printable ASA shell (`hardware/open-obd2-dongle/`, pre-prototype) |

## Supported USDM WRX STI Model Years (29 Recognized Calibration IDs)

| Model Year | Market | ROM IDs | Status |
| :--- | :--- | :--- | :--- |
| **2015 WRX STI** | USDM | `AE5R100V`, `AE5R200V` | ![Supported](https://badgen.net/badge/color/Supported/green?label=) 160 stock tables + 95 native AtlasMod v2.1 tables, live backup/flash/SSM2; AtlasMod v2.1, Ghost HUD, Tier-1 Physics & RTT *bench-pending* |
| **2013 WRX STI** | USDM | `AE5L500V`, `AE5L700V` | ![Supported](https://badgen.net/badge/color/Supported/green?label=) 160 stock tables, conversion presets, 12-block checksums, 27-ch SSM2, rotational-idle sim |
| **2014, 2016, 2021 WRX STI** | USDM | `AE5Q100V`, `AE5Q200V`, `AE5T110V`, `AE5T200V`, `AE5Z800A00G` | ![Supported](https://badgen.net/badge/color/Supported/green?label=) 31–33 core editable tables + 22-ch SSM2 logging |
| **2016–2020 WRX STI** | USDM | `AE5T300V`, `AE5W200V`, `AE5Z120V`, `AE5Z120W`, `AE5Z330V`, `AE5Z510V00G` | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) 23–33 reference layouts + 22-ch SSM2 logging |
| **2015–2021 WRX STI** | USDM | 14 additional ID-only entries (`AE5R101V`, `AE5R300V`, etc.) | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) Calibration ID recognition + 22-ch SSM2 logging |

## Feature & Map Coverage

| Platform | Stock Maps | Speed Density & Flex | Real-Time RAM Tuning (`0xB8`) | Stealth MFD Ghost HUD | Tier-1 Physics Suite | Flight Recorder & Crank Balance |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **2015 USDM STI (`AE5R100V`/`200V`)** | ![Supported](https://badgen.net/badge/color/Supported/green?label=) 160 tables | ![In Progress](https://badgen.net/badge/color/Emulated/blue?label=) AtlasMod v2.1 + SDF3 v3 | ![In Progress](https://badgen.net/badge/color/Emulated/blue?label=) Bench-Pending | ![In Progress](https://badgen.net/badge/color/Emulated/blue?label=) CAN `0x360`/`0x140`/`0x361` | ![In Progress](https://badgen.net/badge/color/Optional/blue?label=) All toggleable, default OFF | ![Supported](https://badgen.net/badge/color/Supported/green?label=) Offline & ECU black-box |
| **2013 USDM STI (`AE5L500V`/`700V`)** | ![Supported](https://badgen.net/badge/color/Supported/green?label=) 160 tables | ![Planned](https://badgen.net/badge/color/Planned/purple?label=) | ![Planned](https://badgen.net/badge/color/Planned/purple?label=) | ![Planned](https://badgen.net/badge/color/Planned/purple?label=) | ![Planned](https://badgen.net/badge/color/Planned/purple?label=) | ![In Progress](https://badgen.net/badge/color/In%20Progress/blue?label=) Rotational-idle sim |

[Back](./index.html)
