#include "atlas.h"

#include <string.h>

enum { TX = 0x7e0, RX = 0x7e8, MAX_PDU = 4095 };

static bool read_only(const uint8_t *q, size_t n)
{
    switch (q[0]) {
    case 0x01: return n == 2;
    case 0x03: case 0x07: case 0x0a: case 0xaa: return n == 1;
    case 0x09: return n == 2 && (q[1] == 2 || q[1] == 4 || q[1] == 6);
    case 0xa8: return n >= 5 && q[1] == 0 && (n - 2) % 3 == 0;
    case 0xbe:
        if (n < 5 || q[1] != 0xef || q[2] != 0) return false;
        if (q[4] == 1)
            return n == 8 && q[3] == 1 && !(q[5] | q[6] | q[7]);
        return (q[4] == 2 && n == 13 && q[3] == 9) ||
               (q[4] == 3 && n == 11 && q[3] == 7);
    default: return false;
    }
}

static uint64_t deadline(atlas_link_t *l, uint32_t ms)
{
    return l->now_us(l->ctx) + (uint64_t)ms * 1000;
}

static int next_frame(atlas_link_t *l, uint8_t f[8], uint64_t end)
{
    for (;;) {
        uint64_t now = l->now_us(l->ctx);
        if (now >= end) return -1;
        uint32_t id;
        int dlc = l->recv(l->ctx, &id, f, (uint32_t)((end - now + 999) / 1000));
        if (dlc < 1 || dlc > 8) return -1;
        if (id == RX) return dlc;
    }
}

static bool transmit(atlas_link_t *l, const uint8_t *p, size_t n)
{
    uint8_t f[8] = {0};
    if (n <= 7) {
        f[0] = (uint8_t)n;
        memcpy(f + 1, p, n);
        return l->send(l->ctx, TX, f);
    }
    f[0] = (uint8_t)(0x10 | (n >> 8));
    f[1] = (uint8_t)n;
    memcpy(f + 2, p, 6);
    if (!l->send(l->ctx, TX, f)) return false;
    size_t pos = 6;
    unsigned seq = 1;
    while (pos < n) {
        unsigned waits = 0;
        do {
            int dlc = next_frame(l, f, deadline(l, 1500));
            if (dlc < 3 || (f[0] != 0x30 && f[0] != 0x31)) return false;
            if (f[0] == 0x31 && ++waits > 3) return false;
        } while (f[0] == 0x31);
        unsigned bs = f[1];
        uint32_t st = f[2];
        if (st <= 0x7f) st *= 1000;
        else if (st >= 0xf1 && st <= 0xf9) st = (st - 0xf0) * 100;
        else return false;
        for (unsigned i = 0; pos < n && (!bs || i < bs); ++i) {
            size_t chunk = n - pos < 7 ? n - pos : 7;
            memset(f, 0, sizeof f);
            f[0] = (uint8_t)(0x20 | (seq++ & 15));
            memcpy(f + 1, p + pos, chunk);
            if (!l->send(l->ctx, TX, f)) return false;
            pos += chunk;
            if (st) l->delay_us(l->ctx, st);
        }
    }
    return true;
}

static int receive(atlas_link_t *l, uint8_t *out, size_t cap,
                   uint32_t timeout_ms, uint64_t overall)
{
    uint8_t f[8];
    uint64_t end = deadline(l, timeout_ms);
    int dlc = next_frame(l, f, end < overall ? end : overall);
    if (dlc < 2) return -1;
    if (f[0] <= 7) {
        if (!f[0] || f[0] >= dlc || f[0] > cap) return -1;
        memcpy(out, f + 1, f[0]);
        return f[0];
    }
    if (dlc != 8 || (f[0] & 0xf0) != 0x10) return -1;
    size_t n = ((size_t)(f[0] & 15) << 8) | f[1];
    if (n < 8 || n > cap) return -1;
    memcpy(out, f + 2, 6);
    const uint8_t cts[8] = {0x30};
    if (!l->send(l->ctx, TX, cts)) return -1;
    end = deadline(l, timeout_ms < 3000 ? 3000 : timeout_ms);
    unsigned seq = 1;
    for (size_t pos = 6; pos < n;) {
        size_t chunk = n - pos < 7 ? n - pos : 7;
        dlc = next_frame(l, f, end < overall ? end : overall);
        if (dlc < (int)chunk + 1 || f[0] != (0x20 | (seq++ & 15))) return -1;
        memcpy(out + pos, f + 1, chunk);
        pos += chunk;
    }
    return (int)n;
}

int atlas_transact(atlas_link_t *l, const uint8_t *q, size_t n,
                   uint8_t *out, size_t cap, uint32_t ms)
{
    if (!l || !l->send || !l->recv || !l->now_us || !l->delay_us ||
        !q || !n || n > MAX_PDU || !out || !cap || !ms || !read_only(q, n))
        return -1;
    /* Require a quiet receive queue, but never drain indefinitely. */
    for (unsigned stale = 0; ; ++stale) {
        uint32_t id;
        uint8_t f[8];
        int dlc = l->recv(l->ctx, &id, f, 2);
        if (!dlc) break;
        if (dlc < 0 || dlc > 8 || stale >= 63) return -1;
    }
    uint8_t sid = q[0];
    if (!transmit(l, q, n)) return -1;
    uint64_t overall = deadline(l, ms < 5000 ? 5000 : ms);
    for (;;) {
        int len = receive(l, out, cap, ms, overall);
        if (len < 1 || out[0] != 0x7f) return len;
        if (len != 3 || out[1] != sid || out[2] != 0x78) return -1;
    }
}
