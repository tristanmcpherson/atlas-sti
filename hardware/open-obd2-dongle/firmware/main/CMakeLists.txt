idf_component_register(
    SRCS "main.c" "io.c" "storage.c" "board.c" "wifi.c" "../core/atlas.c" "../core/isotp.c"
    INCLUDE_DIRS "." "../core"
    PRIV_REQUIRES bt nvs_flash esp_partition esp_adc esp_timer esp_driver_gpio
                  esp_driver_usb_serial_jtag driver esp_wifi esp_event esp_netif lwip mbedtls)
