#include "atlas.h"

#include <string.h>

#define DENSO_TARGET UINT32_C(0x5aa5a55a)

static uint32_t be32(const uint8_t *p)
{
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) |
           ((uint32_t)p[2] << 8) | p[3];
}

static void put32(uint8_t *p, uint32_t x)
{
    p[0] = (uint8_t)(x >> 24);
    p[1] = (uint8_t)(x >> 16);
    p[2] = (uint8_t)(x >> 8);
    p[3] = (uint8_t)x;
}

uint32_t atlas_crc32(const uint8_t *data, size_t n)
{
    /* Reflected Denso polynomial. This is not the IEEE CRC-32 in zlib. */
    uint32_t c = UINT32_MAX;
    for (size_t i = 0; i < n; ++i) {
        c ^= data[i];
        for (unsigned bit = 0; bit < 8; ++bit)
            c = (c >> 1) ^ ((c & 1) ? DENSO_TARGET : 0);
    }
    return ~c;
}

bool atlas_checksums(const uint8_t *rom, size_t n)
{
    /* AE5R100V / AE5R200V, from sh2e_sd_flex_patch.py CHECKSUM_RANGES.
     * Pin coverage as well as the count so a shorter replacement range with
     * a recomputed correction word cannot silently remove coverage. */
    static const uint32_t ranges[12][2] = {
        {0x002000, 0x0ffaf7}, {0x0bb400, 0x0bbeff}, {0x0bbf00, 0x0bc9ff},
        {0x0bca00, 0x0bd4ff}, {0x0bd500, 0x0bdfff}, {0x0be000, 0x0beaff},
        {0x0beb00, 0x0bf5ff}, {0x0f8900, 0x0f93ff}, {0x0f9400, 0x0f9eff},
        {0x0f9f00, 0x0fa9ff}, {0x0faa00, 0x0fb4ff}, {0x0fb500, 0x0fbfff}
    };
    if (!rom || n != ATLAS_ROM_SIZE) return false;
    for (unsigned i = 0; i < 16; ++i) {
        const uint8_t *slot = rom + 0xffb80 + 12 * i;
        uint32_t start = be32(slot), end = be32(slot + 4);
        if (i >= 12) {
            if (start < end && end < n) return false;
            continue;
        }
        if (start != ranges[i][0] || end != ranges[i][1]) return false;
        uint32_t sum = be32(slot + 8);
        for (uint32_t off = start; off <= end; off += 4) sum += be32(rom + off);
        if (sum != DENSO_TARGET) return false;
    }
    return true;
}

static size_t cal_length(const uint8_t *rom)
{
    const uint8_t *p = rom + 0x2004;
    size_t n = 0;
    while (n < 16 && p[n]) {
        if (p[n] < 0x21 || p[n] > 0x7e) return 0;
        ++n;
    }
    return n;
}

bool atlas_verify(const uint8_t *backup, size_t nb, const uint8_t backup_sha[32],
                  const uint8_t *target, size_t nt, const uint8_t target_sha[32],
                  atlas_sha_fn sha)
{
    uint8_t hash[32];
    if (!sha || !backup_sha || !target_sha ||
        !atlas_checksums(backup, nb) || !atlas_checksums(target, nt) ||
        memcmp(backup, target, 0x2000)) return false;
    size_t id = cal_length(backup);
    return id && id == cal_length(target) &&
           !memcmp(backup + 0x2004, target + 0x2004, id) &&
           sha(backup, nb, hash) && !memcmp(hash, backup_sha, 32) &&
           sha(target, nt, hash) && !memcmp(hash, target_sha, 32);
}

bool atlas_koeo(atlas_link_t *link, const uint8_t *target, size_t size, uint32_t adc_mv)
{
    if (!target || size != ATLAS_ROM_SIZE || adc_mv < ATLAS_MIN_MV || adc_mv > 18000)
        return false;
    const uint8_t cal[] = {0x09, 0x04};
    const uint8_t ssm[] = {0xa8, 0, 0, 0, 0x0e, 0, 0, 0x0f, 0, 0, 0x1c};
    uint8_t r[32];
    int n = atlas_transact(link, cal, sizeof cal, r, sizeof r, 1500);
    if (n < 4 || r[0] != 0x49 || r[1] != 4) return false;
    while (n > 3 && (!r[n - 1] || r[n - 1] == ' ')) --n;
    int start = 3;
    while (start < n && (!r[start] || r[start] == ' ')) ++start;
    size_t id = cal_length(target);
    if (!id || (size_t)(n - start) != id || memcmp(r + start, target + 0x2004, id))
        return false;
    n = atlas_transact(link, ssm, sizeof ssm, r, sizeof r, 1500);
    return n == 4 && r[0] == 0xe8 && !r[1] && !r[2] &&
           r[3] * 80u >= ATLAS_MIN_MV && r[3] * 80u <= 18000;
}

static bool reply(const uint8_t *r, int len, uint8_t cmd)
{
    return len >= 5 && r[0] == 0xbe && r[1] == 0xef &&
           (r[2] * 256 + r[3]) == len - 4 && r[4] == (cmd | 0x40);
}

/* SH7058_FBLOCKS with an exclusive end sentinel. FB08 is only 96 KiB. */
const uint32_t atlas_blocks[17] = {
    0, 0x1000, 0x2000, 0x3000, 0x4000, 0x5000, 0x6000, 0x7000,
    0x8000, 0x20000, 0x40000, 0x60000, 0x80000, 0xa0000, 0xc0000, 0xe0000,
    ATLAS_ROM_SIZE
};

bool atlas_plan(const uint8_t *target, size_t n, const uint32_t live[16], atlas_plan_t *plan)
{
    if (!plan) return false;
    plan->changed = 0;
    if (!live || !atlas_checksums(target, n)) return false;
    for (unsigned i = 0; i < 16; ++i) {
        uint32_t start = atlas_blocks[i];
        plan->before[i] = live[i];
        plan->wanted[i] = atlas_crc32(target + start, atlas_blocks[i+1] - start);
        if (plan->wanted[i] != live[i]) {
            if (i < 2) return false;
            plan->changed |= (uint16_t)(1u << i);
        }
    }
    return true;
}

bool atlas_postverify(const atlas_plan_t *plan, bool real, const uint32_t after[16])
{
    return plan && after &&
           !memcmp(real ? plan->wanted : plan->before, after, sizeof plan->before);
}

bool atlas_preview(const uint8_t *stock, const uint8_t *target, size_t n,
                   uint16_t *mask, uint16_t *pages)
{
    if (!mask || !pages) return false;
    *mask = *pages = 0;
    if (!stock || !target || n != ATLAS_ROM_SIZE ||
        memcmp(stock, target, 0x2000) || !atlas_checksums(stock, n)) return false;
    uint32_t snapshot[16];
    for (unsigned i = 0; i < 16; ++i)
        snapshot[i] = atlas_crc32(stock + atlas_blocks[i], atlas_blocks[i+1] - atlas_blocks[i]);
    atlas_plan_t plan;
    if (!atlas_plan(target, n, snapshot, &plan)) return false;
    uint16_t count = 0;
    for (unsigned i = 2; i < 16; ++i)
        if (plan.changed & (1u << i))
            count += (uint16_t)((atlas_blocks[i+1] - atlas_blocks[i]) / 0x1000);
    *mask = plan.changed;
    *pages = count;
    return true;
}

bool atlas_backup(atlas_link_t *link, uint8_t *rom, size_t size,
                  uint8_t digest[32], atlas_sha_fn sha)
{
    if (!rom || size != ATLAS_ROM_SIZE || !digest || !sha) return false;
    uint8_t response[5 + 0x400];
    const uint8_t id[] = {0xbe, 0xef, 0, 1, 1, 0, 0, 0};
    int len = atlas_transact(link, id, sizeof id, response, sizeof response, 600);
    if (len <= 5 || !reply(response, len, 1)) return false;
    uint8_t read[] = {0xbe, 0xef, 0, 7, 3, 0, 0, 0, 0, 4, 0};
    for (uint32_t off = 0; off < size; off += 0x400) {
        put32(read + 5, off);
        len = atlas_transact(link, read, sizeof read, response, sizeof response, 3000);
        if (len != 0x405 || !reply(response, len, 3)) return false;
        memcpy(rom + off, response + 5, 0x400);
    }
    uint8_t crc[] = {0xbe, 0xef, 0, 9, 2, 0, 0, 0, 0, 0, 4, 0, 0};
    for (uint32_t off = 0; off < size; off += 0x40000) {
        put32(crc + 5, off);
        len = atlas_transact(link, crc, sizeof crc, response, sizeof response, 4000);
        if (len != 9 || !reply(response, len, 2) ||
            be32(response + 5) != atlas_crc32(rom + off, 0x40000)) return false;
    }
    return atlas_checksums(rom, size) && cal_length(rom) && sha(rom, size, digest);
}
