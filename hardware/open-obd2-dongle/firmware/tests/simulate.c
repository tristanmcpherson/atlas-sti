/* Host-only transaction model against the repository's in-memory test ECU.
 * No CAN backend. The target build excludes this file and its transport
 * independently rejects every programming command, including FLASH_DISABLE. */
#ifdef ESP_PLATFORM
#error The test exchange must never be included in the device build
#endif

#include "atlas.h"
#include <string.h>

typedef int (*mock_exchange)(const uint8_t *, size_t, uint8_t *, size_t);
typedef uint32_t (*read_adc)(void);

static void put(uint8_t *p, uint32_t v)
{
    for (unsigned i = 0; i < 4; ++i) p[i] = (uint8_t)(v >> (24 - 8*i));
}

static bool kernel(mock_exchange exchange, uint8_t cmd, const uint8_t *args,
                   size_t n, size_t reply_bytes, uint32_t *value)
{
    uint8_t q[521] = {0xbe, 0xef, (uint8_t)((n+1) >> 8), (uint8_t)(n+1), cmd};
    uint8_t r[9];
    if (n > sizeof q - 5 || reply_bytes > 4) return false;
    if (n) memcpy(q+5, args, n);
    int len = exchange(q, n+5, r, sizeof r);
    if (len != (int)reply_bytes + 5 || r[0] != 0xbe || r[1] != 0xef ||
        r[2] || r[3] != reply_bytes+1 || r[4] != (cmd | 0x40)) return false;
    if (value) {
        *value = 0;
        for (size_t i = 0; i < reply_bytes; ++i) *value = (*value << 8) | r[5+i];
    }
    return true;
}

static bool scan(mock_exchange exchange, uint32_t result[16])
{
    for (unsigned i = 0; i < 16; ++i) {
        uint8_t args[8];
        put(args, atlas_blocks[i]);
        put(args+4, atlas_blocks[i+1] - atlas_blocks[i]);
        if (!kernel(exchange, 2, args, sizeof args, 4, result+i)) return false;
    }
    return true;
}

bool simulate(atlas_link_t *diagnostics, mock_exchange exchange, read_adc adc,
              const uint8_t *backup, const uint8_t *backup_sha,
              const uint8_t *target, const uint8_t *target_sha, atlas_sha_fn sha,
              bool real, bool confirm)
{
    if ((real && !confirm) ||
        !atlas_verify(backup, ATLAS_ROM_SIZE, backup_sha, target, ATLAS_ROM_SIZE, target_sha, sha) ||
        !atlas_koeo(diagnostics, target, ATLAS_ROM_SIZE, adc())) return false;

    uint32_t before[16], after[16];
    atlas_plan_t plan;
    if (!scan(exchange, before) || !atlas_plan(target, ATLAS_ROM_SIZE, before, &plan))
        return false;
    if (!plan.changed) return true;
    uint32_t limit;
    if (!kernel(exchange, 5, NULL, 0, 4, &limit) || limit < 0x200 ||
        !kernel(exchange, 6, NULL, 0, 4, &limit) || limit < 0x1000 ||
        !kernel(exchange, real ? 0x20 : 0x21, NULL, 0, 0, NULL)) return false;

    for (unsigned i = 2; i < 16; ++i) {
        if (!(plan.changed & (1u << i))) continue;
        uint8_t args[4 + 0x200];
        uint32_t prog;
        if (!kernel(exchange, 4, NULL, 0, 2, &prog) ||
            prog * 20 < ATLAS_MIN_MV || prog * 20 > 18000) return false;
        uint32_t mv = adc();
        if (mv < ATLAS_MIN_MV || mv > 18000) return false;
        put(args, atlas_blocks[i]);
        /* The reference sends this even in test mode. Its mock must no-op
         * while disabled. Never infer that an unknown physical kernel does. */
        if (!kernel(exchange, 0x25, args, 4, 0, NULL)) return false;
        for (uint32_t page = atlas_blocks[i]; page < atlas_blocks[i+1]; page += 0x1000) {
            for (uint32_t off = page; off < page + 0x1000; off += 0x200) {
                put(args, off);
                memcpy(args+4, target+off, 0x200);
                if (!kernel(exchange, 0x22, args, sizeof args, 0, NULL)) return false;
            }
            put(args, page);
            args[4] = 0x10;
            args[5] = 0;
            put(args+6, atlas_crc32(target+page, 0x1000));
            if (!kernel(exchange, real ? 0x24 : 0x23, args, 10, 0, NULL)) return false;
        }
    }
    return scan(exchange, after) && atlas_postverify(&plan, real, after);
}
