#include "device.h"
#include <string.h>
#include "driver/gpio.h"
#include "driver/rtc_io.h"
#include "driver/twai.h"
#include "esp_adc/adc_cali.h"
#include "esp_adc/adc_cali_scheme.h"
#include "esp_adc/adc_oneshot.h"
#include "esp_rom_sys.h"
#include "esp_sleep.h"
#include "esp_timer.h"

enum {
    CAN_TX = GPIO_NUM_5, CAN_RX = GPIO_NUM_6, STB = GPIO_NUM_7,
    POWER_LED = GPIO_NUM_8, CAN_LED = GPIO_NUM_9,
    // GPIO17/18 reserved for an external K-line transceiver.
    VBAT = ADC_CHANNEL_3, // ADC1, GPIO4
};
static adc_oneshot_unit_handle_t adc;
static adc_cali_handle_t cal;
static bool running;

static uint64_t now_us(void *ctx) { return esp_timer_get_time(); }

static void delay_us(void *ctx, uint32_t us)
{
    if (us >= 2000) {
        uint64_t end = now_us(ctx) + us;
        vTaskDelay(pdMS_TO_TICKS(us / 1000));
        uint64_t now = now_us(ctx);
        us = now < end ? (uint32_t)(end - now) : 0;
    }
    esp_rom_delay_us(us);
}

static bool send_frame(void *ctx, uint32_t id, const uint8_t data[8])
{
    if (!running || id != 0x7e0) return false;
    twai_message_t frame = {.identifier = id, .data_length_code = 8, .ss = 1};
    memcpy(frame.data, data, 8);
    gpio_set_level(CAN_LED, 1);
    uint32_t alerts = 0;
    // Wait for actual transmission before starting ISO-TP separation time.
    if (twai_transmit(&frame, pdMS_TO_TICKS(50)) != ESP_OK ||
        twai_read_alerts(&alerts, pdMS_TO_TICKS(50)) != ESP_OK)
        return false;
    return alerts == TWAI_ALERT_TX_SUCCESS;
}

static int recv_frame(void *ctx, uint32_t *id, uint8_t data[8], uint32_t ms)
{
    uint64_t end = now_us(ctx) + (uint64_t)ms * 1000;
    for (;;) {
        uint64_t now = now_us(ctx);
        if (now >= end) return 0;
        twai_message_t frame;
        TickType_t wait = pdMS_TO_TICKS((end - now + 999) / 1000) + 1;
        esp_err_t err = twai_receive(&frame, wait);
        if (err == ESP_ERR_TIMEOUT) return 0;
        if (err != ESP_OK) return -1;
        if (frame.extd || frame.rtr || frame.identifier != 0x7e8) continue;
        if (!frame.data_length_code || frame.data_length_code > 8) return -1;
        gpio_set_level(CAN_LED, 0);
        *id = frame.identifier;
        memcpy(data, frame.data, frame.data_length_code);
        return frame.data_length_code;
    }
}

atlas_link_t can_link = {
    .send = send_frame, .recv = recv_frame, .now_us = now_us, .delay_us = delay_us
};

int battery_mv(void)
{
    int raw, mv, sum = 0;
    if (!cal) return -1;
    for (int i = 0; i < 16; i++) {
        if (adc_oneshot_read(adc, VBAT, &raw) != ESP_OK || raw >= 4095 ||
            adc_cali_raw_to_voltage(cal, raw, &mv) != ESP_OK || mv < 0 || mv > 3050)
            return -1;
        sum += mv;
    }
    return sum * (3300 + 499) / (499 * 16); // 330k / 49.9k protected-rail divider
}

void board_init(void)
{
    gpio_config_t pins = {
        .pin_bit_mask = (1ULL << STB) | (1ULL << POWER_LED) | (1ULL << CAN_LED),
        .mode = GPIO_MODE_OUTPUT
    };
    ESP_ERROR_CHECK(gpio_set_level(STB, 1));
    ESP_ERROR_CHECK(gpio_config(&pins));
    gpio_deep_sleep_hold_dis();
    gpio_hold_dis(STB);
    rtc_gpio_deinit(CAN_RX);
    ESP_ERROR_CHECK(gpio_set_level(POWER_LED, 1));
    adc_oneshot_unit_init_cfg_t unit = {.unit_id = ADC_UNIT_1};
    adc_oneshot_chan_cfg_t ch = {.atten = ADC_ATTEN_DB_12, .bitwidth = ADC_BITWIDTH_DEFAULT};
    ESP_ERROR_CHECK(adc_oneshot_new_unit(&unit, &adc));
    ESP_ERROR_CHECK(adc_oneshot_config_channel(adc, VBAT, &ch));
    adc_cali_curve_fitting_config_t cfg = {
        .unit_id = ADC_UNIT_1, .chan = VBAT, .atten = ch.atten, .bitwidth = ch.bitwidth
    };
    if (adc_cali_create_scheme_curve_fitting(&cfg, &cal) != ESP_OK) cal = NULL;

    twai_general_config_t gen = TWAI_GENERAL_CONFIG_DEFAULT(CAN_TX, CAN_RX, TWAI_MODE_NORMAL);
    gen.rx_queue_len = 192;
    gen.tx_queue_len = 0;
    gen.alerts_enabled = TWAI_ALERT_TX_SUCCESS | TWAI_ALERT_TX_FAILED | TWAI_ALERT_BUS_OFF |
                         TWAI_ALERT_RX_QUEUE_FULL;
    twai_timing_config_t timing = TWAI_TIMING_CONFIG_500KBITS();
    twai_filter_config_t filter = {
        .acceptance_code = 0x7e8u << 21, .acceptance_mask = ~(0x7ffu << 21), .single_filter = true
    };
    ESP_ERROR_CHECK(twai_driver_install(&gen, &timing, &filter));
}

bool can_enable(void)
{
    if (battery_mv() < 6000) return false;
    if (!running) {
        if (twai_start() != ESP_OK) return false;
        gpio_set_level(STB, 0);
        esp_rom_delay_us(500);
        running = true;
    }
    return true;
}

void can_standby(void)
{
    gpio_set_level(STB, 1);
    gpio_set_level(CAN_LED, 0);
    if (running) twai_stop();
    running = false;
}

void board_sleep(void)
{
    can_standby();
    gpio_set_level(POWER_LED, 0);
    ESP_ERROR_CHECK(gpio_hold_en(STB));
    gpio_deep_sleep_hold_en();
    ESP_ERROR_CHECK(esp_sleep_enable_ext0_wakeup(CAN_RX, 0));
    esp_deep_sleep_start();
}
