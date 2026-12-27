/*
 * Bench-only synchronized 30-degree event recorder. No vehicle or ROM hooks.
 * One call for each indexed 20, 50, ..., 710-degree boundary. The first
 * boundary (710 of the preceding cycle) is the timer anchor, ordinal zero.
 */
#include <stdint.h>
#include <stddef.h>

#define CR_MAGIC 0x43524e47u /* CRNG */
#define CR_SYNC 0x40u
#define CR_STOP 0x80u
#define CR_SLOTS 24u
#define CR_CYCLES 48u

typedef struct {
    uint32_t magic, ordinal, timer, period;
    uint16_t next_cycle, count;
    uint8_t next_slot, pending, frozen, error;
    uint16_t ticks[CR_CYCLES][CR_SLOTS];
} CrankRing;

typedef char ring_layout[(sizeof(CrankRing) == 2328 && offsetof(CrankRing, ticks) == 24) ? 1 : -1];

/* RAM starts zeroed. Any loss of sync or data poisons this recording. */
uint32_t crank_edge(CrankRing *r, uint32_t timer, uint32_t ordinal, uint32_t flags) {
    uint32_t slot = flags & 31u;
    uint32_t dt, prev;
    if (r->error) return r->error;
    if (r->frozen) return 1;
    if ((flags & ~(CR_STOP | 31u)) != CR_SYNC) return r->error = 2;
    if (!r->magic) {
        if (ordinal || slot != CR_SLOTS - 1u || (flags & CR_STOP)) return r->error = 3;
        r->magic = CR_MAGIC;
        r->timer = timer;
        return 0;
    }
    if (r->magic != CR_MAGIC || ordinal != r->ordinal + 1u || slot != r->next_slot ||
        slot >= CR_SLOTS || r->next_cycle >= CR_CYCLES || r->count > CR_CYCLES)
        return r->error = 4;
    dt = timer - r->timer; /* The hardware counter is unsigned, modulo 2^32. */
    if (dt < 1600u || dt > 65535u) return r->error = 5;
    prev = r->period;
    if (prev && (dt * 4u < prev * 3u || dt * 4u > prev * 5u)) return r->error = 6;
    r->ticks[r->next_cycle][slot] = (uint16_t)dt;
    r->period = dt;
    r->timer = timer;
    r->ordinal = ordinal;
    if (flags & CR_STOP) r->pending = 1;
    if (++r->next_slot == CR_SLOTS) {
        r->next_slot = 0;
        if (++r->next_cycle == CR_CYCLES) r->next_cycle = 0;
        if (r->count < CR_CYCLES) ++r->count;
        if (r->pending) {
            if (r->count != CR_CYCLES) return r->error = 7;
            r->pending = 0;
            r->frozen = 1;
            return 1;
        }
    }
    return 0;
}
