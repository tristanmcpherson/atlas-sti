#include "device.h"
#include <string.h>
#ifdef ESP_PLATFORM
#include "esp_timer.h"
#include "nvs_flash.h"
#endif

enum command {
    GET_STATUS = 1, READ_CAL_ID_DTCS, STREAM_LIVE_TELEMETRY, BACKUP_ROM_TO_FLASH,
    STAGE_ROM_CHUNK, VERIFY_STAGED_ROM, FLASH_TEST_WRITE, FLASH_REAL_WRITE,
    READ_STOCK, READ_LOG, ENABLE_WIFI, SLEEP, SAMPLE = 0x83
};
enum result { OK, BAD_REQUEST, BUS_ERROR, STORAGE_ERROR, VERIFY_FAILED,
              PREFLIGHT_FAILED, WRITE_LOCKED, BUSY, NO_ADC };
enum source { SSM = 1, OBD, SDF3 };

static struct {
    uint32_t session, interval;
    int64_t due;
    uint8_t mode;
    bool log, wifi;
} stream;
static bool ap_ready;

static uint32_t get32(const uint8_t *p)
{
    return (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3];
}

static void put32(uint8_t *p, uint32_t x)
{
    p[0] = (uint8_t)(x >> 24);
    p[1] = (uint8_t)(x >> 16);
    p[2] = (uint8_t)(x >> 8);
    p[3] = (uint8_t)x;
}

static int read_diagnostics(uint8_t *out)
{
    const uint8_t cal[] = {9, 4}, dtc[] = {3};
    int n = atlas_transact(&can_link, cal, sizeof cal, out + 1, 32, 1500);
    if (n < 4 || out[1] != 0x49 || out[2] != 4) return -1;
    out[0] = (uint8_t)n;
    int m = atlas_transact(&can_link, dtc, sizeof dtc, out + 1 + n, 120, 1500);
    if (m < 1 || out[1 + n] != 0x43) return -1;
    return n + m + 1;
}

static int sample(uint8_t *out)
{
    uint8_t res[25];
    const uint8_t rpm[] = {1, 0x0c};
    const uint8_t ssm[] = {0xa8, 0, 0,0,0x0e, 0,0,0x0f, 0,0,0x1c};
    int n;
    if (stream.mode == OBD) {
        n = atlas_transact(&can_link, rpm, sizeof rpm, res, sizeof res, 150);
        if (n != 4 || res[0] != 0x41 || res[1] != 0x0c) return -1;
        memcpy(out, res + 2, 2);
        return 2;
    }
    if (stream.mode == SSM) {
        n = atlas_transact(&can_link, ssm, sizeof ssm, res, sizeof res, 150);
        if (n != 4 || res[0] != 0xe8) return -1;
        memcpy(out, res + 1, 3);
        return 3;
    }
    // 24-bit SSM addressing. Separate reads need not represent the same engine cycle.
    for (int off = 0; off < 56; off += 24) {
        uint8_t req[2 + 3*24] = {0xa8, 0};
        int count = off == 48 ? 8 : 24;
        for (int i = 0; i < count; i++) {
            req[2 + 3*i] = 0xff;
            req[3 + 3*i] = 0xb0;
            req[4 + 3*i] = (uint8_t)(off + i);
        }
        n = atlas_transact(&can_link, req, 2 + 3*count, res, sizeof res, 150);
        if (n != count + 1 || res[0] != 0xe8) return -1;
        memcpy(out + off, res + 1, count);
        if (!off && memcmp(out, "SDF3", 4)) return -1;
    }
    return 56;
}

static bool stop_stream(void)
{
    stream.interval = 0;
    can_standby();
    return log_flush();
}

static void send_sample(void)
{
    if (!io_valid(stream.session)) {
        stop_stream();
        return;
    }
    packet_t p = {.session = stream.session, .len = 7, .bytes = {SAMPLE, OK}};
    uint32_t ms = (uint32_t)(esp_timer_get_time() / 1000);
    put32(p.bytes + 2, ms);
    p.bytes[6] = stream.mode;
    int n = sample(p.bytes + 7);
    if (n <= 0) p.bytes[1] = BUS_ERROR;
    else {
        p.len += (uint16_t)n;
        if (stream.log && !log_append(ms, stream.mode, p.bytes + 7, n))
            p.bytes[1] = STORAGE_ERROR;
    }
    if (stream.wifi) wifi_send(p.bytes, p.len);
    if (!io_send(&p) || p.bytes[1] != OK) stop_stream();
    else {
        stream.due += stream.interval;
        int64_t now = esp_timer_get_time();
        if (stream.due < now) stream.due = now + 1000; // never replay missed samples
    }
}

static enum result execute(const packet_t *req, packet_t *reply)
{
    const uint8_t *arg = req->bytes + 1;
    size_t len = req->len - 1;
    uint8_t *out = reply->bytes + 2;
    uint8_t op = req->bytes[0];
    if (stream.interval && op != GET_STATUS && op != STREAM_LIVE_TELEMETRY) return BUSY;
    switch (op) {
    case GET_STATUS: {
        if (len) break;
        int mv = battery_mv();
        put32(out, mv < 0 ? UINT32_MAX : (uint32_t)mv);
        out[4] = have_stock() | have_target() << 1 | !!stream.interval << 2 | ap_ready << 3;
        put32(out + 5, staged_bytes());
        put32(out + 9, log_size());
        put32(out + 13, req->session == USB ? io_passkey() : 0);
        reply->len += 17;
        return mv < 0 ? NO_ADC : OK;
    }
    case READ_CAL_ID_DTCS: {
        if (len) break;
        if (!can_enable()) return BUS_ERROR;
        int n = read_diagnostics(out);
        if (n < 0) return BUS_ERROR;
        reply->len += (uint16_t)n;
        return OK;
    }
    case STREAM_LIVE_TELEMETRY:
        if (len != 3) break;
        if (!arg[0]) return stop_stream() ? OK : STORAGE_ERROR;
        if (stream.interval) return BUSY;
        if (arg[0] < 20 || arg[0] > 50 || arg[1] < SSM || arg[1] > SDF3 ||
            arg[2] > 3 || ((arg[2] & 2) && !ap_ready)) break;
        if (!can_enable()) return BUS_ERROR;
        stream.session = req->session;
        stream.interval = 1000000 / arg[0];
        stream.mode = arg[1];
        stream.log = arg[2] & 1;
        stream.wifi = arg[2] & 2;
        stream.due = esp_timer_get_time();
        return OK;
    case BACKUP_ROM_TO_FLASH:
        if (len) break;
        if (have_stock()) return STORAGE_ERROR;
        if (!can_enable() || !backup_stock(out)) return BUS_ERROR;
        reply->len += 32;
        return OK;
    case STAGE_ROM_CHUNK:
        if (len < 5) break;
        if (!stage_chunk(req->session, get32(arg), arg + 4, len - 4)) return STORAGE_ERROR;
        put32(out, staged_bytes());
        reply->len += 4;
        return OK;
    case VERIFY_STAGED_ROM:
        if (len != 32) break;
        return verify_target(req->session, arg) ? OK : VERIFY_FAILED;
    case FLASH_TEST_WRITE: {
        if (len) break;
        // The Python test sends BLANK_PAGE. Only report a local comparison
        // and live KOEO result here. Never advertise a kernel validation.
        uint16_t mask, pages;
        if (!preflight(&mask, &pages)) return PREFLIGHT_FAILED;
        put32(out, (uint32_t)mask << 16 | pages);
        reply->len += 4;
        return WRITE_LOCKED;
    }
    case FLASH_REAL_WRITE:
        return WRITE_LOCKED;
    case READ_LOG:
    case READ_STOCK:
        if (len != 5 || !arg[4] || arg[4] > PACKET_MAX - 2) break;
        if (!(op == READ_STOCK ? read_stock : log_read)(get32(arg), out, arg[4]))
            return STORAGE_ERROR;
        reply->len += arg[4];
        return OK;
    case ENABLE_WIFI: {
        if (len || req->session != USB) break;
        const char *key = wifi_start();
        if (!key) return BUS_ERROR;
        ap_ready = true;
        memcpy(out, key, 16);
        reply->len += 16;
        return OK;
    }
    case SLEEP:
        if (!len) return log_flush() ? OK : STORAGE_ERROR;
        break;
    }
    return BAD_REQUEST;
}

#ifdef ESP_PLATFORM
void app_main(void)
{
    board_init();
    ESP_ERROR_CHECK(nvs_flash_init()); // never auto-erase stock metadata on init failure
    storage_init();
    QueueHandle_t commands = io_init();
    // Single owner of the bus and both ROMs, including during client disconnect.
    for (;;) {
        TickType_t wait = pdMS_TO_TICKS(120000);
        if (stream.interval) {
            int64_t remaining = stream.due - esp_timer_get_time();
            if (remaining <= 0) {
                send_sample();
                continue;
            }
            wait = pdMS_TO_TICKS((remaining + 999) / 1000);
        }
        packet_t req;
        if (!xQueueReceive(commands, &req, wait)) {
            if (!stream.interval && !usb_attached()) board_sleep();
            continue;
        }
        if (!io_valid(req.session)) continue;
        packet_t reply = {.session = req.session, .len = 2, .bytes = {req.bytes[0]}};
        reply.bytes[1] = execute(&req, &reply);
        if (!stream.interval) can_standby();
        if (!io_send(&reply) && stream.interval && req.session == stream.session) stop_stream();
        if (req.bytes[0] == SLEEP && reply.bytes[1] == OK) {
            vTaskDelay(pdMS_TO_TICKS(100));
            board_sleep();
        }
    }
}
#endif
