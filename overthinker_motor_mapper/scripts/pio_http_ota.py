#!/usr/bin/env python3
"""PlatformIO custom uploader for OVERTHINKER's authenticated ESP-IDF HTTP OTA endpoint.

The OTA token is read from main/wifi_config.h so it is not passed as a command-line
argument or stored in platformio.ini. Uses only Python's standard library.
"""

from __future__ import annotations

import argparse
import http.client
import re
import sys
from pathlib import Path

CHUNK_SIZE = 4096


def read_token(config_path: Path) -> str:
    try:
        text = config_path.read_text(encoding="utf-8")
    except OSError as exc:
        raise RuntimeError(f"Cannot read OTA config {config_path}: {exc}") from exc

    match = re.search(r'^\s*#define\s+OTA_AUTH_TOKEN\s+"([^"\\]*)"', text, re.MULTILINE)
    if not match:
        raise RuntimeError(f'Could not find #define OTA_AUTH_TOKEN "..." in {config_path}')
    token = match.group(1).strip()
    if not token:
        raise RuntimeError("OTA_AUTH_TOKEN is empty")
    return token


def upload(host: str, firmware_path: Path, config_path: Path, port: int, timeout: int) -> int:
    if not host or host.lower() in {"none", "null"}:
        raise RuntimeError("No target IP supplied. Use --upload-port <ESP32-IP>.")
    if not firmware_path.is_file():
        raise RuntimeError(f"Firmware image not found: {firmware_path}")

    image_size = firmware_path.stat().st_size
    if image_size <= 0:
        raise RuntimeError("Firmware image is empty")

    token = read_token(config_path)
    print("OVERTHINKER PlatformIO OTA uploader")
    print(f"Target:   http://{host}:{port}/api/ota")
    print(f"Firmware: {firmware_path} ({image_size:,} bytes)")
    print("Preparing OTA transfer; the ESP32 will stop motor outputs during flashing.")

    connection = http.client.HTTPConnection(host, port, timeout=timeout)
    try:
        connection.putrequest("POST", "/api/ota")
        connection.putheader("Host", host)
        connection.putheader("Content-Type", "application/octet-stream")
        connection.putheader("Content-Length", str(image_size))
        connection.putheader("X-OTA-Token", token)
        connection.putheader("Connection", "close")
        connection.endheaders()

        sent = 0
        with firmware_path.open("rb") as firmware:
            while True:
                chunk = firmware.read(CHUNK_SIZE)
                if not chunk:
                    break
                connection.send(chunk)
                sent += len(chunk)
                percent = sent * 100 // image_size
                print(f"\rUploading: {percent:3d}% ({sent:,}/{image_size:,} bytes)", end="", flush=True)

        response = connection.getresponse()
        body = response.read().decode("utf-8", errors="replace").strip()
        print()
        print(f"ESP32 response: HTTP {response.status} {response.reason}")
        if body:
            print(body)

        if response.status != 200:
            raise RuntimeError("OTA server rejected the image; the running firmware should remain selected.")

        print("OTA transfer accepted. The ESP32 should verify the image and restart.")
        return 0
    except (OSError, http.client.HTTPException) as exc:
        raise RuntimeError(
            f"Could not complete OTA transfer to {host}:{port}: {exc}. "
            "Check that the computer and ESP32 are on the same hotspot and that the IP is current."
        ) from exc
    finally:
        connection.close()


def main() -> int:
    parser = argparse.ArgumentParser(description="Upload PlatformIO firmware to OVERTHINKER over Wi-Fi")
    parser.add_argument("--host", required=True, help="ESP32 IP address, supplied by PlatformIO upload port")
    parser.add_argument("--firmware", required=True, type=Path, help="Built firmware .bin path")
    parser.add_argument("--config", default="main/wifi_config.h", type=Path, help="Header containing OTA_AUTH_TOKEN")
    parser.add_argument("--port", type=int, default=80, help="HTTP OTA port (default: 80)")
    parser.add_argument("--timeout", type=int, default=20, help="Socket timeout in seconds (default: 20)")
    args = parser.parse_args()

    try:
        return upload(args.host, args.firmware, args.config, args.port, args.timeout)
    except RuntimeError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
