# USB Multitool — rootless USB drive manager for Android (OTG)

[Русский](README.md) | **English**

[![License: GPL-3.0-or-later](https://img.shields.io/badge/license-GPL--3.0--or--later-blue.svg)](https://www.gnu.org/licenses/gpl-3.0.html)
![Android 9+](https://img.shields.io/badge/Android-9%2B-3DDC84)
![ABI: arm64-v8a](https://img.shields.io/badge/ABI-arm64--v8a-lightgrey)
![Status: alpha](https://img.shields.io/badge/status-alpha-orange)

USB Multitool turns an Android phone or tablet into a USB OTG drive workstation: format and repair **FAT32, exFAT, NTFS and ext4**, edit **MBR/GPT** partitions, write **ISO/IMG/XZ/GZ** images, install **Ventoy** with Windows 11 autounattend and persistence `.dat`, run an **F3 capacity/counterfeit probe**, check and repair exFAT with **exfatprogs**, build **SectorForge** rescue images and read **SMART** data — all **without root**, FUSE or Android system mounting.

USB Multitool speaks USB BOT/SCSI directly through the Android USB Host API. That makes it useful for USB OTG repair, bootable USB creation, Ventoy setup on Android, counterfeit flash drive testing, exFAT recovery and internal/external storage preparation.

> **Development status: alpha.** Test on an empty drive first. Write operations are irreversible.

## Quick links

- [Features and comparison matrix](#features-and-comparison-matrix)
- [USB OTG troubleshooting FAQ](#usb-otg-troubleshooting-faq)
- [Supported filesystems and limits](docs/filesystems.md)
- [Build and release](docs/build-test-release.md)

## Features and comparison matrix

| Capability | USB Multitool | Root required | Notes |
|---|---:|---:|---|
| Browse/copy files | FAT32, exFAT, NTFS, ext4 | No | ISO9660/Joliet images are read-only |
| Edit partitions | MBR and GPT | No | Create/delete, type, boot flag, GPT backup restore |
| Format | FAT32, exFAT, NTFS, ext4 | No | ext4 is journal-less |
| Write images | `.iso`, `.img`, `.xz`, `.gz` | No | Boundary checks and verify-after-write |
| Ventoy for Android | Install/update on GPT | No | Existing images kept on update |
| Windows 11 media | autounattend.xml, bypass, local account | No | Previous settings backed up |
| Persistence `.dat` | Ubuntu, Debian/Kali, MX, Custom | No | Non-sparse ext4; FAT32 4 GiB guard |
| exFAT check/repair | exfatprogs check + guarded repair | No | Read-only check first |
| Counterfeit/capacity check | F3-style probe with sector restore | No | Real vs announced size and verdict |
| Rescue imaging | SectorForge map + verified restore | No | Unreadable-sector map |
| SMART health | Read-only where the bridge supports it | No | No invented attributes |

### Files and filesystems

Browse each partition, create folders, rename, delete and copy files between the drive and the phone. Supported native engines: FAT/FAT32, exFAT, NTFS (read-only by default, RW only on clean volumes) and ext2/3/4. ISO9660/Joliet images — including whole-disk images without a partition table — are readable without mounting.

### Partitions and formatting

Inspect and edit MBR or GPT layouts; create and delete partitions; set EFI/data type, boot flag and labels; format FAT32, exFAT, NTFS or ext4. If the primary GPT is damaged, the app falls back to the backup copy and can restore it. Write ordering keeps an intact table copy even after an interrupted operation.

### Images and rescue

Write ISO and IMG files, including XZ/GZ compressed images, with size/boundary validation, on-the-fly decompression, cancellation and optional verification. SectorForge creates a rescue image with a map of unreadable sectors; restore is verified. Also available: GPT critical-sector backup, zero-fill wipe and SMART reads.

### Ventoy, Windows 11 and persistence

Install Ventoy on GPT drives and update it while keeping images. Ventoy 1.1.18 is bundled, with optional update from `/sdcard/ventoy` or the latest GitHub release; checksums are always verified. Windows 11 options include hardware-check bypass, local account and generated `autounattend.xml` with backups.

Create a persistence `.dat` on the Ventoy data partition for Ubuntu (writable or casper-rw), Debian/Kali (adds `/persistence.conf`), MX Linux or a custom preset. The file is a real non-sparse ext4 filesystem, so its full size is allocated; keep it under 4096 MiB on FAT32.

### Diagnostics and counterfeit detection

- app self-test and connected-drive check;
- read scan that locates errors;
- F3-style capacity probe: writes test blocks, restores every saved sector, reports announced vs real size and a fake-type verdict (GOOD/BAD/LIMBO/WRAPAROUND/CHAIN);
- exFAT read-only check with an explicitly confirmed repair;
- rescue image with unreadable-sector map and verified restore;
- GPT backup, zero-fill wipe, SMART data (read-only).

## USB OTG troubleshooting FAQ

**The drive is not detected.**
Use a data-capable USB OTG adapter or cable, not a charge-only one. Confirm the phone supports USB Host/OTG. Bus-powered hard drives may need a powered hub. Reconnect the drive and allow the Android USB permission prompt for USB Multitool.

**Android asks for USB permission again.**
USB permission is per app and per attachment. Unplug and reconnect, then accept the prompt. Do not revoke the permission while an operation runs.

**Why is the drive reported as unsupported?**
The app uses USB BOT (Bulk-Only Transport). UAS-only bridges are not supported. Drives that expose only UAS cannot be used for raw block access.

**Why can’t Ventoy install?**
Ventoy installation requires GPT and does not support drives with native 4096-byte sectors (4K native). Check the drive’s logical sector size first.

**Why is a 5 GB image refused on FAT32?**
FAT32 cannot store a single file of 4 GiB or more. Use exFAT/NTFS/ext4, split the file, or keep persistence `.dat` below 4096 MiB.

**Is the F3 probe safe?**
It writes test blocks across the medium and restores saved sectors before releasing the drive. Keep the drive connected until it finishes; a failed restore is reported explicitly, and the capacity is not reported as trusted.

**Does exFAT repair delete files?**
Repair rewrites filesystem metadata and can change directory/allocation state. Back up important data and run the read-only check first.

## Requirements

- Android 9 (API 28) or later.
- arm64-v8a.
- USB Host (OTG) support and a suitable adapter.
- USB mass-storage drive using Bulk-Only Transport. UAS is not supported.

Sector size is detected automatically from the drive.

## Installation

Signed builds are published in [Releases](../../releases) with a SHA-256 checksum. The app is not distributed through Google Play or F-Droid.

CI publishes debug builds to [Releases](https://github.com/SklUpp/usb-multitool/releases) (prerelease `debug-latest`); the same APK is the `app-debug-apk` artifact of the [`android-debug` workflow](https://github.com/SklUpp/usb-multitool/actions/workflows/android-debug.yml). It is signed with the fixed debug key `ci/debug.keystore`, so each new debug build installs over the previous one (builds published before the key was pinned need one uninstall).

Installing the APK requires allowing installation from unknown sources.

## Usage

1. Connect the drive through an OTG adapter and grant USB access.
2. Choose Files, Ventoy, Partitions or Diagnostics.
3. Every data-changing operation shows the drive model, serial number and capacity first. Check them carefully: a wrong drive is overwritten irreversibly.

The interface language (Russian or English) is selected in app settings.

## Data safety and privacy

Every destructive operation requires confirmation and checks write boundaries before starting. If an operation is interrupted after writing begins, the app reports a partial result instead of success or cancellation.

No telemetry is collected or transmitted. Network access is used only to check and download Ventoy releases from GitHub. Notifications and background work are used only while long operations run.

## Known limitations

- Moving and resizing partitions that contain data is not supported.
- Ventoy installation requires GPT; 4K-native (4096-byte sector) drives are not supported by Ventoy.
- Formatting cannot be interrupted once started.
- An interrupted operation does not resume automatically after reconnecting the drive.
- UAS, root mode, FUSE, loop devices, write-speed benchmarks and HTTP(S) image sources are not supported.
- exFAT repair can change filesystem metadata; back up important data first.
- The F3 probe writes and restores blocks and must not be interrupted; a failed restore is reported as failure.
- Persistence `.dat` is non-sparse and is limited to 4095 MiB on FAT32.
- Automated tests do not cover real USB drives, booting created media, or OS installation.

## Compatibility and feedback

Compatibility with specific drive models, adapters and phones is not yet established. Report results in [Issues](../../issues) with phone, drive and adapter models and the operations that succeeded or failed.

## Building

The verified build environment is GitHub Actions. See [docs/build-test-release.md](docs/build-test-release.md) for toolchain, host tests (FAT, exFAT, F3, NTFS, EXT, usb_block), CI and release steps.

## Keywords and GitHub topics

`android` · `usb-otg` · `usb-drive` · `rootless` · `fat32` · `exfat` · `ntfs` · `ext4` · `mbr` · `gpt` · `ventoy` · `windows-11` · `persistence` · `f3` · `counterfeit-usb` · `exfatprogs` · `sectorforge` · `smart` · `bootable-usb` · `usb-host-api`

Search terms covered naturally: USB OTG manager for Android, rootless USB format tool, Ventoy installer for Android, F3 capacity test app, exFAT repair on Android, bootable USB creator without root.

## License

**GPL-3.0-or-later**. License text: <https://www.gnu.org/licenses/gpl-3.0.html>. When distributing the APK, GPL source-code obligations apply.

Third-party components are used under their own licenses; versions and details are in [third_party/README.md](third_party/README.md).

| Component | License |
| --- | --- |
| [FatFs](https://elm-chan.org/fsw/ff/) | BSD-style |
| [ntfs-3g](https://github.com/tuxera/ntfs-3g) | GPL-2.0-or-later |
| [lwext4](https://github.com/gkostka/lwext4) | GPL-2.0-or-later |
| [exfatprogs](https://github.com/exfatprogs/exfatprogs) | GPL-2.0-or-later |
| [Ventoy](https://github.com/ventoy/Ventoy) | GPL-3.0-or-later |
| [SectorForge](https://github.com/terraseraph/sectorforge) | MIT |
| [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/), [XZ for Java](https://tukaani.org/xz/java.html) | Apache-2.0 / public domain |

The project is not affiliated with Ventoy, Tuxera, EtchDroid or the other projects mentioned.

## Related projects

- [EtchDroid](https://github.com/EtchDroid/EtchDroid): writing images to USB drives without root.
- [Ventoid](https://github.com/GPLaider/Ventoid): a Ventoy installer for Android.
- [Android USB Host API](https://developer.android.com/develop/connectivity/usb/host): official documentation.
