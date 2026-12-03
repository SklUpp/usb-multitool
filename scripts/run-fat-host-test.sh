#!/usr/bin/env bash
# Host-only FAT streaming regression. Runs on ubuntu-latest in CI.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="$ROOT/build/fat-host"
SRC="$ROOT/app/src/main/cpp"
FATFS="$ROOT/third_party/fatfs/source"
mkdir -p "$BUILD"
${CC:-gcc} -std=gnu11 -O2 -g \
  -D_GNU_SOURCE -D_FILE_OFFSET_BITS=64 \
  -pthread \
  -Wall -Wextra -Wno-unused-parameter -Wno-unused-function -Wno-null-character \
  -I"$SRC" -I"$FATFS" \
  -o "$BUILD/fat_stream_host_test" \
  "$SRC/host/fat_stream_host_test.c" \
  "$SRC/fat_engine.c" \
  "$SRC/usb_block.c" \
  "$FATFS/ff.c" \
  "$FATFS/ffsystem.c" \
  "$FATFS/ffunicode.c" \
  "$FATFS/diskio.c"
"$BUILD/fat_stream_host_test"

# Verify the file-backed ext4 image path when lwext4 is fetched. CI's verify
# job fetches engines first; the fatfs-host job skips this block.
LWE="$ROOT/third_party/lwext4"
if [[ -f "$LWE/include/ext4.h" ]]; then
  ${CC:-gcc} -std=gnu11 -O2 -g \
    -D_GNU_SOURCE -D_FILE_OFFSET_BITS=64 -DUSB_WITH_LWEXT4=1 \
    -DCONFIG_USE_DEFAULT_CFG=1 -DCONFIG_DEBUG_ASSERT=0 \
    -DCONFIG_EXT4_MOUNTPOINTS_COUNT=8 \
    -pthread \
    -Wall -Wextra -Wno-unused-parameter -Wno-unused-function -Wno-null-character \
    -I"$SRC" -I"$FATFS" -I"$LWE/include" \
    -o "$BUILD/fat_ext4_host_test" \
    "$SRC/host/fat_stream_host_test.c" \
    "$SRC/fat_engine.c" \
    "$SRC/ext_engine.c" \
    "$SRC/usb_block.c" \
    "$FATFS/ff.c" \
    "$FATFS/ffsystem.c" \
    "$FATFS/ffunicode.c" \
    "$FATFS/diskio.c" \
    "$LWE"/src/*.c \
    -lm
  "$BUILD/fat_ext4_host_test"
else
  echo "skip ext4 host test: third_party/lwext4 missing"
fi
