#include "device.h"
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include "esp_event.h"
#include "esp_netif.h"
#include "esp_random.h"
#include "esp_wifi.h"
#include "lwip/sockets.h"

// Optional, USB-initiated, one client. No IP command listener.
static int sock = -1;

const char *wifi_start(void)
{
    static char key[17];
    static bool attempted;
    if (sock >= 0) return key;
    if (attempted) return NULL;
    attempted = true;
    if (esp_netif_init() != ESP_OK || esp_event_loop_create_default() != ESP_OK ||
        !esp_netif_create_default_wifi_ap()) return NULL;
    wifi_init_config_t cfg = WIFI_INIT_CONFIG_DEFAULT();
    if (esp_wifi_init(&cfg) != ESP_OK || esp_wifi_set_storage(WIFI_STORAGE_RAM) != ESP_OK ||
        esp_wifi_set_mode(WIFI_MODE_AP) != ESP_OK) return NULL;
    wifi_config_t ap = {.ap = {
        .ssid = "Atlas-Link", .channel = 6, .max_connection = 1,
        .authmode = WIFI_AUTH_WPA2_PSK
    }};
    snprintf(key, sizeof key, "%08x%08x", (unsigned)esp_random(), (unsigned)esp_random());
    memcpy(ap.ap.password, key, sizeof key);
    if (esp_wifi_set_config(WIFI_IF_AP, &ap) != ESP_OK || esp_wifi_start() != ESP_OK)
        return NULL;
    int fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    int yes = 1;
    if (fd < 0 || setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &yes, sizeof yes)) {
        if (fd >= 0) close(fd);
        esp_wifi_stop();
        return NULL;
    }
    sock = fd;
    return key;
}

void wifi_send(const uint8_t *data, size_t n)
{
    if (sock < 0) return;
    struct sockaddr_in addr = {
        .sin_family = AF_INET, .sin_port = htons(7058), .sin_addr.s_addr = INADDR_BROADCAST
    };
    sendto(sock, data, n, MSG_DONTWAIT, (struct sockaddr *)&addr, sizeof addr);
}
