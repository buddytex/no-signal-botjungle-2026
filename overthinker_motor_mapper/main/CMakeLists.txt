idf_component_register(
    SRCS "main.c"
    INCLUDE_DIRS "."
    REQUIRES esp_wifi esp_event esp_netif esp_http_server nvs_flash driver esp_timer app_update spi_flash mbedtls esp_hw_support
)
