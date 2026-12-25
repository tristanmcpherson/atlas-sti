// Host integration test. Exercise the actual command dispatcher against a
// synthetic read-only ECU and capture its telemetry and storage requests.
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
static int64_t esp_timer_get_time(void) { return 1234000; }
#include "../main/main.c"

atlas_link_t can_link;
static unsigned transactions, log_count, wifi_count;
static bool allow, wrong_magic;
static packet_t last;
static uint32_t next;

bool have_stock(void) { return false; }
bool have_target(void) { return false; }
uint32_t staged_bytes(void) { return next; }
uint32_t log_size(void) { return 0; }
int battery_mv(void) { return 12345; }
bool preflight(uint16_t *mask, uint16_t *pages)
{
    *mask = 0x8010;
    *pages = 33;
    return allow;
}
bool can_enable(void) { return true; }
void can_standby(void) {}
bool backup_stock(uint8_t digest[32]) { memset(digest, 7, 32); return true; }
bool stage_chunk(uint32_t session, uint32_t offset, const uint8_t *data, size_t n)
{
    assert(!session && data[0] == 0x42 && n == 1);
    if (offset != next) return false;
    next += (uint32_t)n;
    return true;
}
bool verify_target(uint32_t session, const uint8_t digest[32])
{
    return session == USB && digest[31] == 0x42;
}
bool read_stock(uint32_t offset, uint8_t *out, size_t len)
{
    memset(out, (uint8_t)offset, len);
    return true;
}
bool log_read(uint32_t offset, uint8_t *out, size_t len) { return read_stock(offset, out, len); }
bool log_append(uint32_t ms, uint8_t mode, const uint8_t *data, size_t n)
{
    assert(ms == 1234 && mode == SDF3 && !memcmp(data, "SDF3", 4) && n == 56);
    log_count++;
    return true;
}
bool log_flush(void) { return true; }
uint32_t io_passkey(void) { return 234567; }
bool io_send(const packet_t *p) { last = *p; return true; }
bool io_valid(uint32_t session) { return session <= 1; }
const char *wifi_start(void) { return "0123456789abcdef"; }
void wifi_send(const uint8_t *data, size_t n)
{
    assert(data[0] == SAMPLE && (n == 63 || data[1] == BUS_ERROR));
    wifi_count++;
}

int atlas_transact(atlas_link_t *link, const uint8_t *q, size_t n, uint8_t *r,
                   size_t cap, uint32_t ms)
{
    assert(link == &can_link && ms > 0 && cap >= 4);
    transactions++;
    if (q[0] == 9 && n == 2 && q[1] == 4) {
        memcpy(r, "\x49\x04\x01" "AE5R200V", 11);
        return 11;
    }
    if (q[0] == 3 && n == 1) { r[0] = 0x43; return 1; }
    assert(q[0] == 0xa8 && q[1] == 0 && (n == 74 || n == 26));
    r[0] = 0xe8;
    size_t count = (n - 2) / 3;
    assert(count < cap);
    for (size_t i = 0; i < count; i++) {
        assert(q[2 + i*3] == 0xff && q[3 + i*3] == 0xb0);
        unsigned a = q[4 + i*3];
        assert(a < 56);
        r[1 + i] = (!wrong_magic && a < 4) ? (uint8_t)"SDF3"[a] : (uint8_t)a;
    }
    return (int)count + 1;
}

static packet_t command(uint32_t session, const uint8_t *q, size_t n, enum result expected)
{
    packet_t req = {.session = session, .len = (uint16_t)n};
    memcpy(req.bytes, q, n);
    packet_t result = {.session = session, .len = 2};
    assert(execute(&req, &result) == expected);
    assert(result.len <= PACKET_MAX);
    return result;
}

#define CMD(s, code, ...) command(s, (uint8_t[]){__VA_ARGS__}, sizeof((uint8_t[]){__VA_ARGS__}), code)
int main(void)
{
    packet_t status = CMD(USB, OK, GET_STATUS);
    assert(status.len == 19 && get32(status.bytes + 2) == 12345 && get32(status.bytes + 15) == 234567);
    status = CMD(1, OK, GET_STATUS);
    assert(get32(status.bytes + 15) == 0);
    CMD(1, BAD_REQUEST, ENABLE_WIFI);
    CMD(USB, WRITE_LOCKED, FLASH_REAL_WRITE, 1);
    CMD(USB, PREFLIGHT_FAILED, FLASH_TEST_WRITE);
    allow = true;
    packet_t preview = CMD(USB, WRITE_LOCKED, FLASH_TEST_WRITE);
    assert(preview.len == 6 && get32(preview.bytes + 2) == 0x80100021);
    assert(transactions == 0);
    CMD(USB, BAD_REQUEST, STAGE_ROM_CHUNK, 0, 0, 0, 0);
    CMD(USB, STORAGE_ERROR, STAGE_ROM_CHUNK, 0, 0, 0, 1, 0x42);
    CMD(USB, OK, STAGE_ROM_CHUNK, 0, 0, 0, 0, 0x42);
    assert(next == 1);
    uint8_t verify[33] = {VERIFY_STAGED_ROM};
    command(USB, verify, 32, BAD_REQUEST);
    command(USB, verify, 33, VERIFY_FAILED);
    verify[32] = 0x42;
    command(USB, verify, 33, OK);
    CMD(USB, BAD_REQUEST, READ_STOCK, 0, 0, 0, 0, 159);
    assert(CMD(USB, OK, READ_STOCK, 0, 0, 0, 0, 158).len == PACKET_MAX);
    assert(CMD(USB, OK, READ_CAL_ID_DTCS).len == 15);
    CMD(USB, BAD_REQUEST, STREAM_LIVE_TELEMETRY, 51, SSM, 0);
    CMD(USB, BAD_REQUEST, STREAM_LIVE_TELEMETRY, 20, SDF3, 3);
    CMD(USB, OK, ENABLE_WIFI);
    CMD(USB, OK, STREAM_LIVE_TELEMETRY, 20, SDF3, 3);
    CMD(USB, BUSY, BACKUP_ROM_TO_FLASH);
    send_sample();
    assert(last.len == 63 && last.bytes[62] == 55 && log_count == 1 && wifi_count == 1);
    wrong_magic = true;
    send_sample();
    assert(last.bytes[1] == BUS_ERROR && stream.interval == 0 && log_count == 1);
    puts("Command and telemetry checks passed");
}
