#ifndef ATLAS_H
#define ATLAS_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define ATLAS_ROM_SIZE 0x100000u
#define ATLAS_MIN_MV 12200u

typedef bool (*atlas_sha_fn)(const uint8_t *, size_t, uint8_t out[32]);

/* One owner per bus. All callbacks are synchronous. recv returns classic
 * standard-frame DLC, zero on timeout or a negative value on driver failure. */
typedef struct {
    void *ctx;
    bool (*send)(void *, uint32_t id, const uint8_t data[8]);
    int (*recv)(void *, uint32_t *id, uint8_t data[8], uint32_t timeout_ms);
    uint64_t (*now_us)(void *);
    void (*delay_us)(void *, uint32_t);
} atlas_link_t;

/* Read-only request allowlist. Positive response size, negative on failure.
 * The caller must also validate the response SID, length and application data. */
int atlas_transact(atlas_link_t *link, const uint8_t *request, size_t n,
                   uint8_t *response, size_t cap, uint32_t timeout_ms);

uint32_t atlas_crc32(const uint8_t *data, size_t n);
bool atlas_checksums(const uint8_t *rom, size_t n);
bool atlas_verify(const uint8_t *backup, size_t nb, const uint8_t backup_sha[32],
                  const uint8_t *target, size_t nt, const uint8_t target_sha[32],
                  atlas_sha_fn sha);
/* Read live 09 04 and SSM2 before entering a programming session. */
bool atlas_koeo(atlas_link_t *link, const uint8_t *target, size_t size, uint32_t adc_mv);

/* Read-only planning. Caller must first authenticate the backup and image
 * with atlas_verify, then collect a fresh complete ECU CRC vector. */
extern const uint32_t atlas_blocks[17];
typedef struct {
    uint32_t before[16], wanted[16];
    uint16_t changed;
} atlas_plan_t;
bool atlas_plan(const uint8_t *target, size_t n, const uint32_t live[16], atlas_plan_t *plan);
bool atlas_postverify(const atlas_plan_t *plan, bool real, const uint32_t after[16]);
/* Local rehearsal only. The stock snapshot cannot substitute for fresh ECU
 * block CRCs. Both inputs must already have passed atlas_verify. */
bool atlas_preview(const uint8_t *stock, const uint8_t *target, size_t n,
                   uint16_t *mask, uint16_t *pages);

/* Read into discardable scratch. Publish only on true and verify the stored
 * copy against digest before marking it valid. Requires resident RAM kernel. */
bool atlas_backup(atlas_link_t *link, uint8_t *rom, size_t size,
                  uint8_t digest[32], atlas_sha_fn sha);

#endif
