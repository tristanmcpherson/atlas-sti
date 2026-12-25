# Open-Hardware OBD-II Dongle Specification (`Atlas-Link` / Option 2)

## Goal
Design an open-source, JLCPCB turnkey-PCBA-ready **OBD-II wireless + USB-C adapter** for **Atlas-STI** (`F:\Git\atlas-sti`, `tristanmcpherson/atlas-sti`) that supports:
1. **Zero-brick-risk store-and-forward ECU flashing** (Subaru SH7058s CAN ISO-15765 using our verified `ssmk_can_tp_sh7058.bin` protocol in `tools/sti/sti_sh7058_flash.py` and `tools/sti/sti_sh7058_backup.py`).
2. **High-rate live telemetry & onboard logging** (`20–50 Hz` SSM2 / OBD-II / custom `SDF3` `0xFFFFB000` telemetry over BLE 5.0, Wi-Fi, or USB-C).
3. **Dual-role operation:** Works as both a high-speed **USB-C desktop interface** for `Atlas-STI` AND a **BLE 5.0 / Wi-Fi wireless dongle** for iOS/Android apps.

## Target Hardware Architecture (~$15–$18 BOM in small JLCPCB PCBA runs)
1. **MCU & Onboard Storage:**
   - **ESP32-S3-WROOM-1-N16R8** (`16 MB` QSPI Flash + `8 MB` PSRAM, BLE 5.0, Wi-Fi 4, native USB-C OTG/CDC, native **TWAI CAN 2.0B** peripheral).
   - 16 MB Flash stores stock 1 MiB ROM backups, staged flash images (verified by SHA-256 + 12/12 SH7058 checksums + immutable bootloader `FB00..FB01` guard before erasing), and hours of local CSV datalogs.
2. **CAN Bus Interface (OBD-II Pins 6 = CANH, 14 = CANL):**
   - **TI `TCAN1042HV` (or NXP `TJA1051T/3`)**: Automotive-grade, 3.3 V logic I/O, ±58 V bus-fault protected, standby/silent mode, ESD protection (`PESD2CAN` / `NUP2105L`), split-termination footprint (unpopulated by default / solder jumper since OBD-II drop stub must NOT double-terminate a 60 Ω vehicle bus!).
3. **Optional K-Line Interface (OBD-II Pin 7 = K-Line, for 2004–2007 GD STI SSM2-K):**
   - **ST `L9637D`** (or `MC33660`) with `510 Ω` pull-up to `VBAT_PROT` + ESD diode, routed to ESP32-S3 UART1.
4. **Automotive Power Supply (OBD-II Pin 16 = +12 V Unswitched, Pins 4/5 = Chassis/Signal GND):**
   - Reverse-polarity P-MOSFET (or ideal diode) + **automotive TVS (`SMBJ18CA` / `SM6T22CA`)** + resettable polyfuse (`500 mA`–`1 A`).
   - Wide-input automotive buck regulator (**`TPS54302` / `LMQ61460` / `MP4560`**, `4.5–40 V` → `3.3 V`, >= `1 A`) surviving cold cranking dips down to `6 V` and automotive load dumps.
   - **USB-C 5 V OR-ing** (Schottky/ideal diode OR into 3.3 V rail or separate 3.3 V LDO from `VBUS`) so the dongle can be programmed/configured on a desk over USB-C without 12 V OBD power — **never back-feeding `VBUS` into vehicle pin 16 or vice versa!**
   - **Ultra-low-power sleep (`< 200 µA`)**: GPIO-controlled CAN transceiver standby (`STB`) + ESP32-S3 deep sleep wake on CAN RX / ignition voltage rise so it can stay plugged in 24/7 without draining the battery.
5. **Hardware Battery Voltage Interlock (`VBAT_SENSE`):**
   - Precision resistor divider (`100 kΩ` / `15 kΩ` + `100 nF` filter + 3.3 V Schottky clamp) from protected `VBAT` to an ESP32-S3 ADC1 pin so firmware enforces a live battery-voltage floor before erasing SH7058 flash.
6. **Mechanical & Indicators:**
   - Compact **4-layer PCB** (`~42 × 28 mm`, JLCPCB JLC04161H-7628 impedance/stackup) fitting a standard snap-together 16-pin J1962 male OBD-II housing, with rear-edge **USB-C receptacle**, BOOT/RESET micro-buttons (or pads), and 2 status LEDs (Power/BLE + CAN TX/RX activity).
   - Keep ESP32-S3 PCB antenna keep-out zone completely clear of copper/ground pours on all layers!

## Deliverables Requested from Astra
Working inside `F:\Git\atlas-sti\hardware\open-obd2-dongle\`:
1. **Architecture & Component Selection (`DESIGN.md` + `bom-jlcpcb.csv`):**
   - Exact JLCPCB/LCSC part numbers (preferring JLCPCB Basic / Extended in-stock parts), full pinout table (ESP32-S3 GPIO map, strapping pin safety check!), power budget (active vs deep sleep), and automotive protection analysis.
2. **KiCad 8/9 Project (`kicad/`):**
   - Complete KiCad schematic (`.kicad_sch`), PCB layout (`.kicad_pcb` with proper 4-layer stackup, differential CAN pair routing, antenna keep-out, OBD-II 16-pin edge/header footprint, USB-C ESD + `5.1 kΩ` CC resistors), DRC/ERC-clean, ready for JLCPCB Gerbers + CPL + BOM export.
3. **Store-and-Forward ESP-IDF Firmware Skeleton (`firmware/`):**
   - Clean ESP-IDF CMake project targeting `esp32s3` implementing:
     - TWAI `500 kbps` CAN + ISO-15765 (`0x7E0`/`0x7E8`) transport matching `tools/sti/sti_sh7058_backup.py` & `tools/sti/sti_sh7058_flash.py`
     - BLE GATT + USB-CDC command protocol (`GET_STATUS` with live `VBAT_ADC`, `READ_CAL_ID_DTCS`, `STREAM_LIVE_TELEMETRY`, `BACKUP_ROM_TO_FLASH`, `STAGE_ROM_CHUNK`, `VERIFY_STAGED_ROM`, `FLASH_TEST_WRITE`, `FLASH_REAL_WRITE`)
     - Local SHA-256 + 12/12 SH7058 checksum (`0x0FFB80`) + immutable bootloader (`0x0000..0x1FFF`) verification before any erase!
4. **Verification:**
   - Run KiCad ERC/DRC checks (if `kicad-cli` is available) and verify BOM/pinout/strapping pins + firmware host unit tests (checksum/ISO-TP framing/bootloader guard) cleanly.
