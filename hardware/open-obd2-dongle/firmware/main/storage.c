#include "device.h"
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "esp_heap_caps.h"
#include "esp_partition.h"
#include "mbedtls/sha256.h"
#include "nvs.h"

static const esp_partition_t *stock, *stage, *logs;
static nvs_handle_t meta;
static uint8_t *original, *image;
static uint8_t stock_hash[32], image_hash[32];
static bool stock_ok, stage_ok, stock_locked;
static uint32_t owner, next_byte;
static uint8_t sector[LOG_SECTOR], page[LOG_SECTOR];
static uint32_t used, filled;

static bool sha(const uint8_t *p, size_t n, uint8_t hash[32])
{
    return mbedtls_sha256(p, n, hash, 0) == 0;
}

static bool load(const esp_partition_t *p, uint8_t *dst, uint8_t hash[32])
{
    size_t size = 32;
    return nvs_get_blob(meta, p->label, hash, &size) == ESP_OK && size == 32 &&
           esp_partition_read(p, 0, dst, ATLAS_ROM_SIZE) == ESP_OK;
}

// Only publish a digest after the entire SPI flash copy has passed readback.
static bool store(const esp_partition_t *p, uint8_t *src, const uint8_t hash[32])
{
    uint8_t readback[32];
    for (size_t pos = 0; pos < ATLAS_ROM_SIZE; pos += sizeof page) {
        memcpy(page, src + pos, sizeof page);
        if (esp_partition_erase_range(p, pos, sizeof page) != ESP_OK ||
            esp_partition_write(p, pos, page, sizeof page) != ESP_OK) return false;
        vTaskDelay(1); // let the idle task run during long multi-sector erases
    }
    return esp_partition_read(p, 0, src, ATLAS_ROM_SIZE) == ESP_OK &&
           sha(src, ATLAS_ROM_SIZE, readback) && !memcmp(hash, readback, 32) &&
           nvs_set_blob(meta, p->label, hash, 32) == ESP_OK && nvs_commit(meta) == ESP_OK;
}

static bool match(const uint8_t digest[32])
{
    return stock_ok && atlas_verify(original, ATLAS_ROM_SIZE, stock_hash,
                                    image, ATLAS_ROM_SIZE, digest, sha);
}

void storage_init(void)
{
    ESP_ERROR_CHECK(nvs_open("atlas", NVS_READWRITE, &meta));
    stock = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, 0x40, "stock");
    stage = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, 0x41, "stage");
    logs = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, 0x42, "logs");
    original = heap_caps_malloc(ATLAS_ROM_SIZE, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    image = heap_caps_malloc(ATLAS_ROM_SIZE, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!original || !image || !stock || !stage || !logs ||
        stock->size != ATLAS_ROM_SIZE || stage->size != ATLAS_ROM_SIZE) abort();

    size_t len = 0;
    stock_locked = nvs_get_blob(meta, "stock", NULL, &len) != ESP_ERR_NVS_NOT_FOUND;
    // Lost metadata or a power cut must not silently permit replacing the first dump.
    if (!stock_locked) {
        if (esp_partition_read(stock, 0, original, ATLAS_ROM_SIZE) != ESP_OK) stock_locked = true;
        for (size_t i = 0; !stock_locked && i < ATLAS_ROM_SIZE; i++)
            if (original[i] != 0xff) stock_locked = true;
    }
    uint8_t hash[32];
    stock_ok = stock_locked && load(stock, original, stock_hash) &&
               sha(original, ATLAS_ROM_SIZE, hash) && !memcmp(hash, stock_hash, 32) &&
               atlas_checksums(original, ATLAS_ROM_SIZE);
    stage_ok = stock_ok && load(stage, image, image_hash) && match(image_hash);
    if (stage_ok) next_byte = ATLAS_ROM_SIZE;

    // Append-only, no automatic format, erase or overwrite on reboot.
    for (used = 0; used < logs->size; used += LOG_SECTOR) {
        if (esp_partition_read(logs, used, sector, sizeof sector) != ESP_OK) {
            used = logs->size;
            break;
        }
        size_t i = 0;
        while (i < sizeof sector && sector[i] == 0xff) i++;
        if (i == sizeof sector) break;
    }
}

bool have_stock(void) { return stock_ok; }
bool have_target(void) { return stage_ok; }
uint32_t staged_bytes(void) { return next_byte; }

bool backup_stock(uint8_t digest[32])
{
    if (stock_locked || !atlas_backup(&can_link, original, ATLAS_ROM_SIZE, digest, sha))
        return false;
    stock_locked = true;
    if (!store(stock, original, digest)) return false;
    memcpy(stock_hash, digest, 32);
    stock_ok = true;
    return true;
}

bool read_stock(uint32_t offset, uint8_t *out, size_t len)
{
    if (!stock_ok || offset >= ATLAS_ROM_SIZE || len > ATLAS_ROM_SIZE - offset) return false;
    memcpy(out, original + offset, len);
    return true;
}

bool stage_chunk(uint32_t session, uint32_t offset, const uint8_t *src, size_t n)
{
    if (!n || offset >= ATLAS_ROM_SIZE || n > ATLAS_ROM_SIZE - offset) return false;
    if (offset == 0) {
        esp_err_t err = nvs_erase_key(meta, "stage");
        if ((err != ESP_OK && err != ESP_ERR_NVS_NOT_FOUND) || nvs_commit(meta) != ESP_OK)
            return false;
        owner = session;
        next_byte = 0;
        stage_ok = false;
    }
    if (owner != session || offset != next_byte) return false;
    memcpy(image + offset, src, n);
    next_byte += n;
    return true;
}

bool verify_target(uint32_t session, const uint8_t digest[32])
{
    if (next_byte != ATLAS_ROM_SIZE || (!stage_ok && session != owner) || !match(digest))
        return false;
    if (!stage_ok) {
        if (!store(stage, image, digest)) return false;
        memcpy(image_hash, digest, 32);
        stage_ok = true;
    }
    return !memcmp(image_hash, digest, 32);
}

bool preflight(uint16_t *mask, uint16_t *pages)
{
    if (!stage_ok) return false;
    uint8_t hash[32];
    stock_ok = load(stock, original, hash) && !memcmp(hash, stock_hash, 32) &&
               sha(original, ATLAS_ROM_SIZE, hash) && !memcmp(hash, stock_hash, 32);
    stage_ok = stock_ok && load(stage, image, hash) && !memcmp(hash, image_hash, 32) &&
               match(image_hash);
    if (!stage_ok || !atlas_preview(original, image, ATLAS_ROM_SIZE, mask, pages) ||
        !can_enable()) return false;
    int mv = battery_mv();
    return mv >= (int)ATLAS_MIN_MV && atlas_koeo(&can_link, image, ATLAS_ROM_SIZE, mv);
}

uint32_t log_size(void) { return used; }

bool log_flush(void)
{
    if (!filled) return true;
    if (used >= logs->size) return false;
    memset(sector + filled, 0xff, LOG_SECTOR - filled);
    esp_err_t result = esp_partition_write(logs, used, sector, sizeof sector);
    used += LOG_SECTOR; // also skip torn sectors
    filled = 0;
    return result == ESP_OK;
}

bool log_append(uint32_t ms, uint8_t mode, const uint8_t *data, size_t n)
{
    static const char hex[] = "0123456789abcdef";
    char line[144];
    if (n > 56) return false;
    int size = snprintf(line, sizeof line, "%" PRIu32 ",%u,", ms, (unsigned)mode);
    if (size < 0 || (size_t)size + n * 2 + 1 > sizeof line) return false;
    for (size_t i = 0; i < n; i++) {
        line[size++] = hex[data[i] >> 4];
        line[size++] = hex[data[i] & 15];
    }
    line[size++] = '\n';
    if (filled + size > LOG_SECTOR && !log_flush()) return false;
    if (used >= logs->size) return false;
    memcpy(sector + filled, line, size);
    filled += size;
    return true;
}

bool log_read(uint32_t offset, uint8_t *out, size_t len)
{
    return offset < used && len <= used - offset &&
           esp_partition_read(logs, offset, out, len) == ESP_OK;
}
