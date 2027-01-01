#!/usr/bin/env bash
# Host-only usbfs bulk URB fast-path test. Runs on ubuntu-latest in CI and in Termux.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="$ROOT/build/usb-urb-host"
SRC="$ROOT/app/src/main/cpp"
mkdir -p "$BUILD"
${CC:-cc} -std=gnu11 -O1 -g \
  -Wall -Wextra -pthread \
  -DUSB_URB_HOST_TEST \
  -I"$SRC" \
  -o "$BUILD/usb_urb_host_test" \
  "$SRC/host/usb_urb_host_test.c" \
  "$SRC/usb_urb.c"
"$BUILD/usb_urb_host_test"
