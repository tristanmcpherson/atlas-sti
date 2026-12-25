# Atlas-Link firmware

This ESP32-S3 bench skeleton supports read-only diagnostics, a backup from an **already running** compatible RAM kernel, local staging, integrity checks and live preflight. It has no ECU unlock, RAM loader or physical erase or commit path. Neither flash opcode can report a successful write. The complete test and real block exchanges run against a mock ECU in [tests/simulate.c](tests/simulate.c), excluded from the device build.

## Build and test

Run this from the firmware directory in the full atlas-sti checkout. The runner compiles the command and telemetry harness, then exercises the portable C library against the repository's Python ECU mock. Use Python 3.10+ and a C11 compiler. On Windows it looks for MSVC, with `VCVARS64` available to specify the setup script. On Unix use `CC` to override `cc`.

```sh
python -B tests/test_core.py
```

For the target, use an exported ESP-IDF v5.4.2 environment. The project selects `esp32s3` and expects 16 MiB quad flash and 8 MiB octal PSRAM. Start with a fresh build directory and the supplied defaults.

```sh
idf.py build
idf.py size
```

The host tests exercise portable C, the dispatcher, synthetic ECU responses, simulated ADC values and mocked storage. They don't compile the ESP-IDF drivers or prove CAN timing, radio security, flash retention, ADC accuracy, current draw or on-car behavior. The target build and hardware bring-up remain unverified.

## Connections

- USB uses the S3's fixed-function [Serial/JTAG CDC-ACM driver](https://github.com/espressif/esp-idf/blob/v5.4.2/components/esp_driver_usb_serial_jtag/include/driver/usb_serial_jtag.h). Logs stay on UART0. Send ASCII hex, two characters per byte, no spaces, one request per LF-terminated line. Read one response the same way. The decoder discards bad, odd-length and oversized lines. For a desk check send `01` and a newline. Unpowered CAN is expected on USB alone.
- BLE advertises **Atlas-Link**. Pair using the six decimal digits returned over USB in GET_STATUS once advertising starts. Each new advertising session gets a new passkey. [NimBLE](https://github.com/espressif/esp-idf/blob/v5.4.2/examples/bluetooth/nimble/bleprph/main/main.c) uses encrypted authenticated writes and NVS bonding. Negotiate ATT MTU ≥163, subscribe to notifications, then write one **binary** packet with response to characteristic `bce3a501-ef93-4718-b44b-14d45290b078` on service `bce3a500-ef93-4718-b44b-14d45290b078`. The result arrives by notification on that characteristic. Treat the USB port and bonded devices as trusted.
- Wi-Fi is optional. USB command `0b` starts a one-client WPA2 AP named **Atlas-Link** and returns a temporary 16-character key. Set telemetry flags bit 1 to mirror binary sample packets to UDP broadcast port 7058. No IP command listener. The AP lasts until reset or sleep.
- [TWAI](https://docs.espressif.com/projects/esp-idf/en/v5.4.2/esp32s3/api-reference/peripherals/twai.html) uses classic 500 kbit/s, standard TX 0x7E0 and RX 0x7E8. GPIO5/6 are TX/RX, 7 is active-high standby, 8 is the awake LED and 9 is CAN activity. GPIO17/18 are unconfigured K-line expansion pins. USB is GPIO19/20. GPIO4 uses ADC1 channel 3 with [curve fitting](https://docs.espressif.com/projects/esp-idf/en/v5.4.2/esp32s3/api-reference/peripherals/adc_calibration.html) and a 16-sample average. The 330 kΩ / 49.9 kΩ divider measures the protected rail. Bench-calibrate divider and clamp errors before relying on readings.
- A two-minute idle command timeout without a USB host, or explicit SLEEP, holds STB high and enters deep sleep. Low RXD wakes the chip, beginning a fresh boot. Active streams suppress the timeout. Verify standby wake pulses and idle behavior on the bench. Reset wakes a sleeping desk unit.

## Binary command protocol

All opcodes below are hexadecimal. Use big-endian integers, 160 bytes maximum including the opcode. Send one request at a time. Each reply starts with the echoed opcode and a one-byte result. Unsolicited samples use opcode 83. A single task owns the CAN bus, both images and log writes. Stop a stream before other operations except status.

| Opcode | Command | Arguments | Result payload |
|---|---|---|---|
| 01 | GET_STATUS | none | VBAT_ADC mV u32, flags u8, staged bytes u32, committed log bytes u32, BLE passkey u32 (USB only) |
| 02 | READ_CAL_ID_DTCS | none | CAL response length u8, raw 49 04 response including length-count byte from ECU, raw 43 response |
| 03 | STREAM_LIVE_TELEMETRY | Hz u8 (20–50 or 0 stop), mode u8, flags u8 | none |
| 04 | BACKUP_ROM_TO_FLASH | none | 32-byte SHA-256 of verified first backup |
| 05 | STAGE_ROM_CHUNK | offset u32, 1–155 bytes | next required offset u32 |
| 06 | VERIFY_STAGED_ROM | 32-byte independently computed target SHA-256 | none |
| 07 | FLASH_TEST_WRITE | none | 05 on failed preflight. On pass, 06 (write locked), local changed-block mask u16 and page count u16 |
| 08 | FLASH_REAL_WRITE | always denied | returns 06 without CAN activity |
| 09 | READ_STOCK | offset u32, length u8 (1–158) | bytes |
| 0A | READ_LOG | offset u32, length u8 (1–158) | raw log bytes |
| 0B | ENABLE_WIFI | USB only | temporary key |
| 0C | SLEEP | none | acknowledges before sleep |
| 83 | sample event | device to client only | uptime ms u32, mode u8, data |

Results are 00 success, 01 bad request, 02 bus or peripheral failure, 03 storage error or locked backup, 04 verification failed, 05 failed preflight, 06 write locked, 07 busy and 08 invalid ADC. Status flags bits 0–3 indicate verified stock, verified target, streaming and Wi-Fi enabled. Invalid voltage returns 0xFFFFFFFF with the remaining status fields still populated. A busy stream returns 07 even for a denied command.

For example, `07 06 80 10 00 21` means the checked local target differs from the verified stock copy in FB04 and FB15, totaling 33 pages. Bit i corresponds to FBi. The live CAL, RPM and voltage gates passed. This response makes no claim about the current ECU flash contents. No buffer, validate, blank-page or commit command reached the bus.

Send `03140101` over USB to request 20 Hz SSM with local logging, then `03000000` to stop and flush. Flags bit 0 enables CSV storage and bit 1 mirrors over Wi-Fi. The rates are requested cadences. Bus time, flash and radio delays can lower throughput and missed samples aren't replayed. An ECU timeout, bad signature, log-full condition or failed response delivery stops the stream.

| Mode | Read | Sample data |
|---|---|---|
| 1 | SSM2 A8 00, addresses 0E, 0F and 1C | RPM ×4 u16, battery in 80 mV units u8 |
| 2 | OBD-II 01 0C | RPM ×4 u16 |
| 3 | Patched SDF3 RAM 0xFFFFB000–0xFFFFB037 | 56 bytes, requires SDF3 magic. Three 24-bit SSM reads of 24, 24 and 8 bytes can span multiple engine cycles |

## Persistence and safety

[partitions.csv](partitions.csv) reserves a 3 MiB application, two independent 1 MiB images and 10.9375 MiB of logs. CSV rows contain uptime in milliseconds, decimal mode and hex data. Discard FF padding at each 4 KiB boundary and reject incomplete lines after power loss. At 20 Hz, 20-byte rows consume approximately 1.44 MB per hour. At 50 Hz, 125-byte SDF3 rows fill the partition in about 30 minutes. Logs are append-only. There is no automatic erase, circular wear leveling or recovery of the final RAM buffer.

1. BACKUP expects a compatible resident kernel responding to the padded BE EF ID request. It reads 1,024 pages of 1,024 bytes, checks four 256 KiB kernel CRCs and validates the checksum table. Save the returned digest and export the backup independently with READ_STOCK. NVS marks the first verified stock copy locked after successful flash readback. Lost metadata or a torn write leaves a nonempty stock partition locked for bench recovery. This is a firmware policy. Erasing the whole module destroys the backup.
2. STAGE offset zero invalidates the old marker and starts a new upload in PSRAM. Chunks must be contiguous and belong to the initiating session. Restart from zero on disconnect. VERIFY requires exactly 1,048,576 bytes and valid stock, independently rehashes both copies and compares calibration IDs at 0x2004 and every byte in 0x0000–0x1FFF. Only a verified target is copied to local SPI flash, read back and marked valid. Boot revalidates both images. A digest checks integrity and provides no signer authentication.
3. [core/atlas.c](core/atlas.c) pins the 12 ranges used by [the patch builder](../../../tools/sti/sh2e_sd_flex_patch.py) for AE5R100V and AE5R200V. The table at 0x0FFB80 has 16 big-endian triples. Each active range uses inclusive 32-bit word sums plus its correction modulo 2³², targeting 0x5AA5A55A. The standalone Python helper accepts fewer than 12 active slots. This implementation rejects that case. Reflected kernel CRC uses polynomial 0x5AA5A55A, initial and final XOR 0xFFFFFFFF.
4. Device preflight rechecks persistent images, live CAL, zero RPM and both ADC and ECU readings at 12.2–18 V. No skip for a running kernel. The [reference flasher](../../../tools/sti/sti_sh7058_flash.py) sends blank-page even in test mode, relying on FLASH_DISABLE. The physical ISO-TP request allowlist excludes both operations. The simulator alone exercises mode plus confirmation, all 16 block CRCs, immutable live FB00/01, changed-block selection, kernel voltage and ADC gates, 512-byte transfers, 4 KiB validation/commit and final verification.

Bench-test incorrect hashes, interrupted staging and power loss around each NVS commit. Capture real kernel replies to confirm lengths and timing against the [backup tool](../../../tools/sti/sti_sh7058_backup.py). Characterize power, reset and recovery independently before considering a physical programming implementation.
