# 2015 USDM WRX STI Python SH-2E & SocketCAN Tools

Standalone Python 3 utilities for reverse-engineering, emulating, backing up, and (with explicit safety interlocks) flashing Subaru Denso SH7058s ECUs (`AE5R100V` / `AE5R200V`).

> **Safety notice:** These scripts are separate from the Atlas Java application (which remains strictly read-only on the vehicle bus). Never run an untested flash write against a vehicle's only paired ECU without a verified 1 MiB stock backup, stable battery voltage (`>= 12.2 V`), engine off (`0 RPM`), and prior validation.

## Contents

| File | Purpose |
|---|---|
| `sh2e_emu.py` | Deterministic big-endian Renesas SH-2E CPU + FPU emulator with flash-write, bounds, delay-slot, and ABI safety checks. |
| `sh2e_sd_flex_patch.py` | v3 quad-hook SH-2E patch builder (Speed Density, D10 Flex Fuel, D11 differential fuel pressure safety, boost target blending). |
| `sti_can1_tool.py` | Pure-stdlib strictly read-only SocketCAN diagnostic & SSM2 logger CLI (`--demo` works offline without CAN hardware). |
| `sti_sh7058_backup.py` | Pure-stdlib read-only SocketCAN 1 MiB stock ROM dumper (requires FastECU's external `ssmk_can_sh7058.bin` RAM kernel; contains no write/erase commands). |
| `sti_sh7058_flash.py` | SocketCAN SH7058s flasher implementing FastECU's `ssmk_can_tp_sh7058.bin` protocol. Defaults to `--mode test-write`; real writes require `--mode write --confirm-flash`, a verified `--require-backup`, `0 RPM`, `>= 12.2 V`, valid 12/12 checksums, and untouched bootloader blocks `0..1`. |
| `2015-STI-ROM-Architecture.md` | Disassembly-verified `AE5R100V` / `AE5R200V` free flash, ADC/RAM addresses, hook points, and DTC switch table. |
| `tests/` | Unit tests; self-contained tests always run, while ROM/kernel fixture tests skip unless env vars are set. |

Stock Subaru ROMs, vehicle backups, and FastECU kernels are **not** included in this repository.

## Running Tests

Run from the repository root (Python 3.10+, standard library only):

```powershell
python -m unittest discover -s tools/sti/tests -v
```

Optional environment variables to enable ROM / kernel fixture tests:

| Variable | Contents |
|---|---|
| `STI_ROM_DIR` | Directory containing `AE5R100V.hex` and `AE5R200V.hex`. |
| `FASTECU_KERNELS_DIR` | Directory containing `ssmk_can_sh7058.bin` and `ssmk_can_tp_sh7058.bin`. |
| `STI_STOCK_BACKUP_BIN` | Verified 1 MiB stock backup `.bin` for flash mock tests. |
| `STI_TARGET_BIN` | Checksum-valid 1 MiB target `.bin` for flash mock tests. |
