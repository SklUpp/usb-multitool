# Third-party engines

Upstream trees are **not** stored in this commit. Exact URLs and revisions are
pinned below. CI runs `scripts/fetch-third-party.sh` before enabling
`USB_WITH_*` and `-DUSB_REQUIRE_ENGINES=ON`. CMake also defaults engines ON:
a local configure without fetched trees fails at configure time by design —
run the fetch script first, or pass `-DUSB_REQUIRE_ENGINES=OFF` for a reduced
build that must not claim filesystem/Ventoy/F3/ddrescue success. `exfatprogs` is the one
exception: it is vendored under `third_party/exfatprogs/` with its upstream tag and
commit recorded in `UPSTREAM.md`.

The native build compiles FatFs, ntfs-3g, lwext4, and exfatprogs in separate
CMake static-library targets. Project-owned filesystem adapters and JNI bridges
remain in `app/src/main/cpp/` and link those targets into `usb_native`. Upstream
patches remain separate from the adapter code and are applied by the fetch script.

## FatFs (FAT12/16/32 + exFAT)

- URL: https://elm-chan.org/fsw/ff/arc/ff16.zip
- Revision: **R0.16** (2025-07-22)
- Patches (apply in order after unpack):
  1. https://elm-chan.org/fsw/ff/patches.html — patch-1 (Unicode tables / small-volume; 2025-08-03 / 2025-09-13 notes)
  2. Same page — patch-2 for CVE-2026-6682/6687/6683 (apply to `ff.c` with patch-1)
  3. `third_party/fatfs/patches/ff16p3-sync-volume.diff` — project patch exposing `f_sync_volume()` for explicit volume teardown flush
  4. `third_party/fatfs/patches/ff16p4-sync-fs-errors.diff` — project patch propagating FSInfo/PercInUse write failures from `sync_fs()`
- Unpack into: `third_party/fatfs/`
- License: FatFs license (BSD-style; see archive `LICENSE.txt`)
- Bridge: `disk_read` / `disk_write` / `disk_ioctl` → `usb_block_*` in `third_party/fatfs/source/diskio.c` and `fat_engine.c`

## ntfs-3g

- URL: https://github.com/tuxera/ntfs-3g/archive/refs/tags/2026.9.28.tar.gz
- Alternate: https://www.tuxera.com/opensource/ntfs-3g_ntfsprogs-2026.9.28.tgz
- Revision / tag: **2026.9.28**
- Commit: `7f0f841fc52cf719106c5c93bafe465004e36816`
- Unpack into: `third_party/ntfs-3g/`
- License: GPL-2.0-or-later
- Bridge: custom device backend via `pread`/`pwrite` on the partition IO object; no FUSE

## lwext4

- URL: https://github.com/gkostka/lwext4/archive/b2d8fe025940cf4091fc40334aedd64d56034cdc.tar.gz
- Revision: commit **b2d8fe025940cf4091fc40334aedd64d56034cdc** (master, 2026-11-21)
- Fallback: none. The fetch fails closed if the pinned commit cannot be fetched; the old `v1.0.0` tag predates the security fixes below and is never used.
- Security fixes included upstream: superblock geometry validation at mount (PR #111, `b9c842f`), block-bitmap bounds in `ext4_fs_init_block_bitmap` (`ext4_fs_bitmap_mark_block` range check + `bit_max > bitmap_bits` guard + `ext4_fs_mark_bitmap_end`), `lb_size == 0` refusal in `ext4_block_set_lb_size`, and `ext4_fwrite` refusal when `fpos` is past EOF (#115, `add39bb`)
- Unpack into: `third_party/lwext4/`
- License: GPL-2.0-or-later
- Local patches (via `scripts/fetch-third-party.sh`): `scripts/patches/lwext4-umount-teardown-on-fini-fail.patch` — `ext4_umount` always tears down in-memory mountpoint/bcache when `ext4_fs_fini` fails so free of the blockdev cannot UAF on remount.
- `scripts/patches/lwext4-o-excl-existing.patch` — preserve upstream's nullable `parent_inode` guard and make `O_CREAT|O_EXCL` return `EEXIST` for an existing entry.
- `scripts/patches/lwext4-dir-entry-size.patch` — expose `ext4_dir_entry_get_size` so directory listings read sizes by inode number instead of reopening every path.

## SectorForge (`sf-core` rescue engine)

- URL: https://github.com/terraseraph/sectorforge
- Revision: commit `b292a299c18013706e81d670657ced6c43f200ca`
- Unpack into: `third_party/sectorforge/`
- Local patch: `scripts/patches/sectorforge-progress-map.patch`
- Patch SHA-256: `0c3dccd3d62551605bb7dbbb333f8482f63033de3f3bc31b2b1fd335f739c203` (byte-verified against reviewed intended patch; trailing blank lines are significant)
- Lockfile SHA-256: `6ce05fc79e2a4dd501c7cd87fea99796e05ef149566d81e9bfdf889b1b4e6364` (Cargo 1.99.1, offline registry cache)
- `Cargo.lock` generated with `cargo generate-lockfile --offline`; `cargo metadata --locked --offline` passed in temporary pinned-source checkout.

## exfatprogs (exFAT fsck only)

- Vendored in-tree: `third_party/exfatprogs/` (tag `1.4.3`, commit `a37d3273`)
- URL: https://github.com/exfatprogs/exfatprogs/archive/refs/tags/1.4.3.tar.gz
- License: GPL-2.0-or-later (compatible with this app's GPL-3.0-or-later)
- Bridge: `fsck/exfat_fsck.c` driven through `exfat_fsck_jni.cpp`; mkfs comes from FatFs

## Fetch checklist

`scripts/fetch-third-party.sh` is the only supported way to populate
`third_party/`. It verifies every artifact before use:

- FatFs: `ff16.zip`, both official diffs, and both project patches (`ff16p3`, `ff16p4`)
  are checked against the SHA-256 pins in `third_party/fatfs/NOTICE` (same values live at the top of the script).
- ntfs-3g, lwext4, F3: fetched through git and the checkout must satisfy
  `git rev-parse HEAD` == the pinned commit below, so a moved tag or branch is
  refused. lwext4 has no tag fallback: if the pinned commit is not fetchable
  the fetch fails closed rather than using the vulnerable `v1.0.0` tag.
- ddrescue: upstream publishes only a GPG signature, so there is no digest to
  pin; the script skips the unpack unless a verified digest is supplied with
  `DDRESCUE_SHA256=<64 hex> scripts/fetch-third-party.sh`.

```bash
# From usb-multitool/
./scripts/fetch-third-party.sh
```

The local patches under `scripts/patches/` and `third_party/fatfs/patches/` are applied idempotently: the script
tries `patch --dry-run --reverse` first and only applies (then re-verifies with
the same reverse check) when the patch is genuinely absent.

Then enable `-DUSB_WITH_FATFS=ON -DUSB_WITH_NTFS=ON -DUSB_WITH_LWEXT4=ON` in the
app `externalNativeBuild` CMake arguments.

## Ventoy

- Ventoy 1.1.18 boot payloads are bundled in `app/src/main/assets/ventoy/`;
  their SHA-256 values are pinned in `VentoyAssets.kt`. Upstream: GPL-3.0-or-later,
  source https://github.com/ventoy/Ventoy/tree/v1.1.18.
- Download-and-install resolves the latest GitHub release and checks the archive
  SHA-256 against GitHub release metadata over HTTPS. New releases do not have an
  independently pinned digest; bundled 1.1.18 retains pinned member hashes.
- URL: https://github.com/ventoy/Ventoy/releases

## F3

- See `f3/README.md`. The tree is fetched by `scripts/fetch-third-party.sh` and
  the probe bridge (`app/src/main/cpp/f3_bridge.c`) is compiled when
  `USB_WITH_F3` is enabled; capacity probing writes test patterns under the
  destructive-operation confirmation flow.

## GNU ddrescue

- See `ddrescue/README.md`
- URL: https://ftp.gnu.org/gnu/ddrescue/ddrescue-1.30.tar.lz
- Revision: **1.30**
- No pinned SHA-256: GNU publishes a GPG signature (`.sig`) for this tarball,
  not a digest. `scripts/fetch-third-party.sh` does not fetch GNU ddrescue
  today and implements no digest gate for it.
- Rescue implementation: native Rust `sf-core` (via `sf_bridge_jni.cpp`) and `RescueOperations.kt`
