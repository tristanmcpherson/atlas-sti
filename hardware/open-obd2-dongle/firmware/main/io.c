#include "device.h"
#include <stdatomic.h>
#include <stdlib.h>
#include "driver/usb_serial_jtag.h"
#include "esp_random.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"

void ble_store_config_init(void);

static QueueHandle_t requests;
static uint16_t notify_handle;
static atomic_uint current, peer, passkey;
static uint32_t generation;
static uint8_t addr_type;
static const char hex[] = "0123456789abcdef";

static int digit(uint8_t x)
{
    if (x >= '0' && x <= '9') return x - '0';
    if (x >= 'a' && x <= 'f') return x - 'a' + 10;
    if (x >= 'A' && x <= 'F') return x - 'A' + 10;
    return -1;
}

static void usb_rx(void *arg)
{
    uint8_t buf[256];
    packet_t p = {.session = USB};
    bool bad = false;
    int high = -1;
    for (;;) {
        int n = usb_serial_jtag_read_bytes(buf, sizeof buf, pdMS_TO_TICKS(100));
        for (int i = 0; i < n; i++) {
            uint8_t b = buf[i];
            if (b == '\n') {
                if (!bad && high < 0 && p.len) xQueueSend(requests, &p, portMAX_DELAY);
                p.len = 0;
                high = -1;
                bad = false;
            } else if (!bad && b != '\r') {
                int d = digit(b);
                if (d < 0 || p.len >= PACKET_MAX) bad = true;
                else if (high < 0) high = d;
                else {
                    p.bytes[p.len++] = (high << 4) | d;
                    high = -1;
                }
            }
        }
    }
}

static bool authenticated(uint16_t id)
{
    struct ble_gap_conn_desc desc;
    return ble_gap_conn_find(id, &desc) == 0 && desc.sec_state.encrypted &&
           desc.sec_state.authenticated && ble_att_mtu(id) >= PACKET_MAX + 3;
}

uint32_t io_passkey(void) { return passkey; }
bool io_valid(uint32_t session) { return session == USB || session == current; }
bool usb_attached(void) { return usb_serial_jtag_is_connected(); }

bool io_send(const packet_t *p)
{
    if (p->session == USB) {
        char line[PACKET_MAX * 2 + 1];
        for (size_t i = 0; i < p->len; i++) {
            line[2*i] = hex[p->bytes[i] >> 4];
            line[2*i + 1] = hex[p->bytes[i] & 15];
        }
        int n = p->len * 2;
        line[n++] = '\n';
        return usb_serial_jtag_write_bytes(line, n, pdMS_TO_TICKS(50)) == n;
    }
    uint16_t id = peer;
    if (!authenticated(id) || !io_valid(p->session)) return false;
    struct os_mbuf *mb = ble_hs_mbuf_from_flat(p->bytes, p->len);
    return mb && ble_gatts_notify_custom(id, notify_handle, mb) == 0;
}

static int write_cmd(uint16_t id, uint16_t handle, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    if (ctxt->op != BLE_GATT_ACCESS_OP_WRITE_CHR || !authenticated(id))
        return BLE_ATT_ERR_INSUFFICIENT_AUTHEN;
    packet_t p = {.session = current};
    if (!p.session || peer != id) return BLE_ATT_ERR_UNLIKELY;
    if (ble_hs_mbuf_to_flat(ctxt->om, p.bytes, sizeof p.bytes, &p.len) || !p.len)
        return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
    return xQueueSend(requests, &p, 0) ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
}

// bce3a50x-ef93-4718-b44b-14d45290b078, least significant byte first.
#define ATLAS_UUID(x) BLE_UUID128_DECLARE(0x78,0xb0,0x90,0x52,0xd4,0x14,0x4b,0xb4, \
                                        0x18,0x47,0x93,0xef,x,0xa5,0xe3,0xbc)
static const struct ble_gatt_svc_def services[] = {
    {
        .type = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid = ATLAS_UUID(0),
        .characteristics = (struct ble_gatt_chr_def[]) {
            {.uuid = ATLAS_UUID(1), .access_cb = write_cmd, .val_handle = &notify_handle,
             .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_ENC |
                      BLE_GATT_CHR_F_WRITE_AUTHEN | BLE_GATT_CHR_F_NOTIFY},
            {0}
        }
    },
    {0}
};

static void advertise(void);
static int gap_event(struct ble_gap_event *event, void *arg)
{
    switch (event->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (event->connect.status) advertise();
        else {
            peer = event->connect.conn_handle;
            ble_gap_security_initiate(peer);
        }
        break;
    case BLE_GAP_EVENT_PASSKEY_ACTION: {
        if (event->passkey.params.action != BLE_SM_IOACT_DISP) return BLE_HS_ENOTSUP;
        struct ble_sm_io io = {.action = BLE_SM_IOACT_DISP, .passkey = passkey};
        return ble_sm_inject_io(event->passkey.conn_handle, &io);
    }
    case BLE_GAP_EVENT_SUBSCRIBE:
        if (event->subscribe.attr_handle == notify_handle)
            current = event->subscribe.cur_notify ? ++generation : 0;
        break;
    case BLE_GAP_EVENT_DISCONNECT:
        current = 0;
        advertise();
        break;
    case BLE_GAP_EVENT_ADV_COMPLETE:
        advertise();
        break;
    }
    return 0;
}

static void advertise(void)
{
    struct ble_hs_adv_fields fields = {
        .flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP,
        .name = (uint8_t *)"Atlas-Link", .name_len = 10, .name_is_complete = 1
    };
    struct ble_gap_adv_params params = {
        .conn_mode = BLE_GAP_CONN_MODE_UND, .disc_mode = BLE_GAP_DISC_MODE_GEN
    };
    passkey = esp_random() % 900000 + 100000;
    if (ble_gap_adv_set_fields(&fields) == 0)
        ble_gap_adv_start(addr_type, NULL, BLE_HS_FOREVER, &params, gap_event, NULL);
}

static void sync_ble(void)
{
    if (!ble_hs_util_ensure_addr(0) && !ble_hs_id_infer_auto(0, &addr_type)) advertise();
}

static void host(void *arg)
{
    nimble_port_run();
    nimble_port_freertos_deinit();
}

QueueHandle_t io_init(void)
{
    requests = xQueueCreate(4, sizeof(packet_t));
    if (!requests) abort();
    usb_serial_jtag_driver_config_t conf = {.rx_buffer_size = 1024, .tx_buffer_size = 1024};
    ESP_ERROR_CHECK(usb_serial_jtag_driver_install(&conf));
    if (xTaskCreate(usb_rx, "atlas_usb", 4096, NULL, 5, NULL) != pdPASS) abort();
    ESP_ERROR_CHECK(nimble_port_init());
    ble_hs_cfg.sync_cb = sync_ble;
    ble_hs_cfg.store_status_cb = ble_store_util_status_rr;
    ble_hs_cfg.sm_bonding = 1;
    ble_hs_cfg.sm_our_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    ble_hs_cfg.sm_their_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    ble_hs_cfg.sm_sc = 1;
    ble_hs_cfg.sm_mitm = 1;
    ble_hs_cfg.sm_io_cap = BLE_HS_IO_DISPLAY_ONLY;
    ble_svc_gap_init();
    ble_svc_gatt_init();
    if (ble_svc_gap_device_name_set("Atlas-Link") || ble_gatts_count_cfg(services) ||
        ble_gatts_add_svcs(services)) abort();
    ble_store_config_init();
    nimble_port_freertos_init(host);
    return requests;
}
