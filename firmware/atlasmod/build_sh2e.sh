#!/usr/bin/env bash
set -euo pipefail
SRC="$(cd "$(dirname "$0")" && pwd)"
OUT="$SRC/build"
mkdir -p "$OUT"

for PROF in AE5R100V AE5R200V; do
  LOW="${PROF,,}"
  LD="$SRC/linker/sh7058_${LOW}.ld"
  ELF="$OUT/atlasmod_${LOW}.elf"
  sh-elf-gcc -m2e -mb -Os -std=c99 -ffreestanding -fno-builtin -fno-common \
    -ffunction-sections -fdata-sections -Wall -Wextra -Werror \
    -DATLASMOD_PROFILE_${PROF} \
    -I"$SRC/include" -I"$SRC/profiles" \
    "$SRC/src/atlasmod_math.c" \
    "$SRC/src/atlasmod_core.c" \
    "$SRC/src/atlasmod_defaults.c" \
    "$SRC/src/atlasmod_mapswitch.c" \
    "$SRC/src/atlasmod_motorsport.c" \
    "$SRC/src/atlasmod_rtt.c" \
    "$SRC/src/atlasmod_nextgen.c" \
    "$SRC/src/atlasmod_physics.c" \
    "$SRC/src/atlasmod_hud.c" \
    "$SRC/src/atlasmod_sh2e_hooks.c" \
    -nostdlib -lgcc -T "$LD" -Wl,--gc-sections -Wl,-Map="$OUT/atlasmod_${LOW}.map" \
    -o "$ELF"
  sh-elf-objcopy -O binary -j .text "$ELF" "$OUT/atlasmod_${LOW}_code.bin"
  sh-elf-objcopy -O binary -j .atlasmod_config "$ELF" "$OUT/atlasmod_${LOW}_config.bin"
  echo "=== ${PROF} SH-2E v2.1 BUILD OK ==="
  sh-elf-size "$ELF"
done
