# AtlasMod v2.1+ — Experimental Open-Source C99 → SH-2E Firmware for 2015 USDM WRX STI

> **Status: Emulated / Bench-Pending — Do NOT flash onto a live vehicle without bench ECU validation.**

Clean-room open-source C99 firmware compiled directly to big-endian **Renesas SH7058 (SH-2E FPU)** machine code via GNU `sh-elf-gcc` targeting `AE5R100V` and `AE5R200V`.

## Memory Map (Exported Directly from Compiled SH-2E ELF → `build/atlasmod_layout.json`)

- **Code Cave (`.text`):** `19,080 B` (`~18.63 KiB`) at `0x0B6348` (`AE5R100V`, max `20,664 B`) / `0x0B6504` (`AE5R200V`, max `20,220 B`)
- **Calibration Cave (`.atlasmod_config` + `.atlasmod_ng_config` + overflow `.text`/`.rodata`):** `17,912 B` (`~17.49 KiB` total: `4,724 B` config structures = `3,916 B` `AtlasModConfig` + `808 B` `AtlasModNextGenConfig`, plus `13,188 B` overflow code/rodata) at `0x0F079C` (`AE5R100V`, max `33,124 B`) / `0x0F0938` (`AE5R200V`, max `32,712 B`)
- **RAM (`.bss.atlasmod_free_ram`):** `3,264 B` at **`0xFFFF1300..0xFFFF1FC0`** (`<= 0xFFFF1FC0`, no conflicting OEM runtime owner identified; startup RAM test `0x101F0` saves/tests/restores `0xFFFF0020..0xFFFF1FFF`; mutually exclusive with standalone `SDF3` builds):
  - `AtlasModRttRam`: `0xFFFF1300` (`2,084 B`)
  - `AtlasModCanMailbox`: `0xFFFF1B24` (`80 B`)
  - `AtlasModNextGenState`: `0xFFFF1B74` (`168 B`)
  - `AtlasModRuntime`: `0xFFFF1C1C` (`112 B`)
  - `AtlasModTelemetry`: `0xFFFF1C8C` (`132 B`)
  - `AtlasModBlackBox`: `0xFFFF1D10` (`536 B`)
  - `AtlasModHudState`: `0xFFFF1F28` (`32 B`)
  - `AtlasModPhysicsState`: `0xFFFF1F48` (`120 B`)
- **26 Patched Literal Hooks:** Once-per-reset pre-RTOS startup hook (`[0x00DFA0]`), strictly descriptor-whitelisted 2D/3D lookups, Base IPW + Final Per-Cylinder IPW clamps (`[0x037834]`/`[0x0377F0]` on `100V`, `[0x0379F0]`/`[0x0379AC]` on `200V`), Ghost HUD CAN TX (`0x140/0x144/0x360/0x361`), bounded transactional CAN `0xB8` RTT/mailbox handler (`am_hook_can_b8`), and non-colliding OEM per-cylinder fuel-cut query hooks (`c1..c4`).
- **Conservative Defaults:** Auto-Blip, Launch, FFS, Rolling Launch, Burble, ALS, Rotational Idle, Map-Switch, CL WOT, Auto-VE, 4-Wheel TC, Per-Cylinder Knock, Ghost HUD, Porsche 992 Preload, ID+Aquino X-Tau, Optional Virtual Turbo Digital Twin (`AM_NG_TURBO_TWIN`), and EJ257 Cyl #4 + LSPI Shield all default **OFF** and preserve OEM `6,700 / 6,600 RPM` rev limits until explicitly enabled and bench-verified.

## Build & Adversarial Verification

Prerequisites:
- **WSL Ubuntu / Linux:** `gcc` (C99 host verification) and big-endian SuperH cross-toolchain `sh-elf-gcc` / `sh-elf-ld` / `sh-elf-objcopy` on `PATH` (e.g. `$HOME/opt/sh-elf/bin`).
- **Python 3.10+ (WSL or Windows):** `tools/patch_and_verify.py` auto-resolves `sh2e_emu.py` from `../../tools/sti` (or `STI_EMU_DIR`) and stock `AE5R100V.bin` / `AE5R200V.bin` images from `STI_ROM_DIR` (with automatic Windows `C:\...` and WSL `/mnt/c/...` path resolution).

```bash
# 1. Host C99 adversarial safety suites (WSL Ubuntu — 9 portable sources, excluding SH-2E target hook unit)
export PATH="$HOME/opt/sh-elf/bin:$PATH"
cd firmware/atlasmod
mkdir -p build
PORTABLE_SRCS="src/atlasmod_math.c src/atlasmod_defaults.c src/atlasmod_core.c src/atlasmod_mapswitch.c src/atlasmod_motorsport.c src/atlasmod_rtt.c src/atlasmod_nextgen.c src/atlasmod_hud.c src/atlasmod_physics.c"
gcc -O2 -std=c99 -Wall -Wextra -Werror -Iinclude $PORTABLE_SRCS tests/test_atlasmod.c -lm -o build/test_atlasmod && ./build/test_atlasmod
gcc -O2 -std=c99 -Wall -Wextra -Werror -Iinclude $PORTABLE_SRCS tests/test_nextgen.c -lm -o build/test_nextgen && ./build/test_nextgen

# 2. Cross-compile big-endian SH-2E ELFs for AE5R100V & AE5R200V
bash build_sh2e.sh

# 3. Verify stock SHA-256, run full adversarial SH-2E emulation on BOTH ROMs, and export atlasmod_layout.json
#    (Run via WSL `python3` or Windows `python`; set STI_ROM_DIR=/path/to/stock/roms if outside default location)
python3 -O tools/patch_and_verify.py
```
