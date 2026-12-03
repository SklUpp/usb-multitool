#!/usr/bin/env bash
# Host-only f3 bridge test over simulated good/limbo/wraparound flash.
# Requires third_party/f3 (CI fetches it); set F3_DIR to test another tree.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/app/src/main/cpp"
F3_DIR="${F3_DIR:-$ROOT/third_party/f3}"
BUILD="$ROOT/build/f3-host"
CC="${CC:-cc}"
mkdir -p "$BUILD"

if [[ ! -f "$F3_DIR/src/libprobe.c" ]]; then
  echo "f3 sources missing at $F3_DIR/src — run scripts/fetch-third-party.sh" >&2
  exit 1
fi

# f3's cache-search bound is intentionally not scaled: the lazy bridge must
# handle normal-capacity media with the upstream constant.
PROBE_SRC="$F3_DIR/src/libprobe.c"

COMMON=(
  -std=gnu11 -O1 -g -Wall -Wextra -pthread
  -D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -include errno.h
  -include "$SRC/f3_compat/aligned_alloc.h"
  -I"$SRC" -I"$SRC/f3_compat" -I"$F3_DIR/src"
)

"$CC" "${COMMON[@]}" \
  -o "$BUILD/f3_host_test" \
  "$SRC/host/f3_host_test.c" \
  "$SRC/f3_bridge.c" \
  "$SRC/usb_block.c" \
  "$SRC/f3_compat/libudev_stub.c" \
  "$PROBE_SRC" \
  "$F3_DIR/src/libflow.c" \
  "$F3_DIR/src/libutils.c" \
  "$F3_DIR/src/libdevs.c" \
  -lm
"$BUILD/f3_host_test"
