#pragma once

#include "atlas.h"
#ifdef ESP_PLATFORM
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"
QueueHandle_t io_init(void);
#endif

enum { PACKET_MAX = 160, USB = 0, LOG_SECTOR = 4096 };
typedef struct {
    uint32_t session;   // zero for USB, a fresh number per BLE connection
    uint16_t len;
    uint8_t bytes[PACKET_MAX];
} packet_t;

void board_init(void);
int battery_mv(void);
extern atlas_link_t can_link;
bool can_enable(void);
void can_standby(void);
void board_sleep(void);

bool io_send(const packet_t *packet);
bool io_valid(uint32_t session);
bool usb_attached(void);
uint32_t io_passkey(void);
const char *wifi_start(void);
void wifi_send(const uint8_t *data, size_t n);

void storage_init(void);
bool have_stock(void);
bool have_target(void);
uint32_t staged_bytes(void);
bool backup_stock(uint8_t digest[32]);
bool stage_chunk(uint32_t session, uint32_t offset, const uint8_t *src, size_t n);
bool verify_target(uint32_t session, const uint8_t digest[32]);
bool preflight(uint16_t *mask, uint16_t *pages);
bool read_stock(uint32_t offset, uint8_t *out, size_t len);
uint32_t log_size(void);
bool log_append(uint32_t ms, uint8_t mode, const uint8_t *data, size_t n);
bool log_read(uint32_t offset, uint8_t *out, size_t len);
bool log_flush(void);
