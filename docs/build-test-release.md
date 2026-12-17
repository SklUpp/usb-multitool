# Сборка, тесты, CI и APK

Тяжёлая сборка и полный тестовый прогон выполняются в GitHub Actions.
Локальные Gradle/NDK-сборки не документируются; CI — единственный проверенный
путь сборки APK.

## Toolchain

| Компонент | Версия |
|---|---|
| Gradle wrapper | 8.13 |
| Android Gradle Plugin | 8.13.2 |
| Kotlin / Compose compiler | 2.2.10 |
| Compose BOM | 2025.12.01 |
| Java source/target | 17 (CI JDK 21) |
| compileSdk / targetSdk | 36 / 36 |
| minSdk | 28 |
| ABI | `arm64-v8a` |
| NDK | 29.0.14206865 |
| CMake | 3.22.1 |
| App | `usb.multitool 0.1.0` (`versionCode 1`) |

Native: `libusb_native.so`; статические upstream-архивы `fatfs_upstream`,
`ntfs3g_upstream`, `lwext4_upstream`, `exfatprogs_fsck`, `libsf_bridge.a`
(SectorForge). Link flag `-Wl,-z,max-page-size=16384`; Gradle передаёт
`-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`.

## Подготовка движков

`scripts/fetch-third-party.sh` — только для CI/Linux. Скрипт
скачивает pinned-версии, проверяет commit/digest и идемпотентно применяет патчи:
FatFs `ff16p1..p4`, ntfs-3g mkntfs-library, lwext4 teardown/O_EXCL, SectorForge
progress map. exfatprogs vendored 1.4.3. F3 скачивается pinned-версией и
прогоняется host-тестом `app/src/main/cpp/host/f3_host_test.c`; ddrescue
скачивается, но в `libusb_native.so` не компилируется.

SectorForge bridge собирается Gradle-задачей `buildSfBridge`:
`cargo +1.99.1 build --locked --release --target aarch64-linux-android`.
Результат — `app/build/rust/aarch64-linux-android/release/libsf_bridge.a`.
`scripts/build-sf-bridge.sh` делает то же вручную; CI полагается на Gradle.

## Зависимости

Dependency locking объявлен (`subprojects { dependencyLocking { lockAllConfigurations() } }`),
но `gradle.lockfile`, `app/gradle.lockfile` и `gradle/verification-metadata.xml` в
репозитории отсутствуют, поэтому сейчас lock не enforced. Чтобы включить его
(нужна сеть), сгенерировать и закоммитить:

```bash
./gradlew :app:dependencies --write-locks
./gradlew --write-verification-metadata sha256 help
```

После коммита `gradle.lockfile` / `app/gradle.lockfile` /
`gradle/verification-metadata.xml` mismatch падает на CI.

Host-тесты:

```bash
make -C native-tests/fatfs test
./scripts/run-exfat-fsck-host-test.sh
./scripts/run-f3-host-test.sh
./scripts/run-ntfs-host-test.sh
./scripts/run-ext-host-test.sh
./scripts/run-usb-block-host-test.sh
cargo +1.99.1 test --locked --manifest-path app/src/main/rust/sf-bridge/Cargo.toml
```

Host-тесты используют file-backed образы и fake block callbacks; реальный USB,
FUSE и root не нужны. F3 host test собирает
`app/src/main/cpp/host/f3_host_test.c` против pinned `third_party/f3`.

## CI

Workflow `.github/workflows/android-debug.yml`, ветка
`feature/android-usb-multitool` и `workflow_dispatch`, без pull_request.

- `unit-tests` (без NDK/Rust/third_party): JDK 21, `setup-gradle`, кэш
  `platforms;android-36` + `build-tools;36.0.0`, затем
  `:app:testDebugUnitTest`. Отчёты загружаются только при failure.
- `verify` (параллельно с `unit-tests` и `emulator-tests`):
  1. кэш `third_party` по `fetch-third-party.sh`/`scripts/patches` + fetch;
  2. Rust cache (`Cargo.lock`) + Rust 1.99.1 + `cargo test` для sf-bridge;
  3. JDK 21, `setup-gradle`, кэш NDK/CMake/SDK по `libs.versions.toml`,
     условный SDK install только при отсутствии пакетов;
  4. USB bulk URB, F3, exFAT fsck, NTFS, EXT, FAT streaming, usb_block и FatFs host
     (`make test` в `native-tests/fatfs`, без отдельного job);
  5. один Gradle-вызов `:app:assembleDebug :app:lintDebug` (lint и сборка не
     перезапускают Gradle отдельно; `compileDebugKotlin` покрыт `assembleDebug`);
  6. `check-16kb-alignment.sh` и проверка debug-подписи.

Кэши без `restore-keys` и без секретов. Action SHA pinned. GitHub уже
аннотирует Node.js 20 deprecation: текущие v4 actions принудительно работают на
Node 24; обновление majors/SHA отслеживается в `modernization.md`.

Artifacts:
- `app-debug-apk` — debug APK (`verify`, always);
- `unit-test-reports` — JVM test reports/results (`unit-tests`, on failure);
- `android-instrumentation-reports` — отчёты emulator-тестов (`emulator-tests`, on failure).

## Release

Workflow `.github/workflows/android-release.yml`.

Триггеры:
- push тега `v*` — собрать подписанный APK и опубликовать GitHub Release;
- `workflow_dispatch` с существующим тегом — пересобрать/перезалить assets;
- `workflow_dispatch` без тега — только artifact, без Release.

Секреты репозитория:
- `ANDROID_KEYSTORE_BASE64` — keystore в base64;
- `ANDROID_KEYSTORE_PASSWORD`;
- `ANDROID_KEY_ALIAS`;
- `ANDROID_KEY_PASSWORD`.

Workflow собирает `:app:assembleRelease` и `:app:lintRelease`, проверяет
16 KiB alignment и подпись, кладёт `usb-multitool-<version>-<versionCode>.apk`
и `.sha256` в artifact, затем создаёт/обновляет Release. `versionName` берётся
из тега без `v`; `versionCode = 1000 + github.run_number`. Локальный release
без этих секретов не подписывается и для распространения не годится.

Fallback версии — `defaultConfig` в `app/build.gradle.kts` (`versionCode = 1`,
`versionName = "0.1.0"`); release workflow переопределяет обе через
`-PreleaseVersionCode`/`-PreleaseVersionName`. Тег обязан иметь вид
`vMAJOR.MINOR.PATCH`; workflow создаёт Release и загружает APK + SHA-256.

## Что покрыто тестами

- JVM (JUnit 4, MockK, coroutines-test, Robolectric): BOT/SCSI/USB session,
  claim/permission/fencing, GPT/MBR parse/edit/write/backup, partition math,
  raw source/writer/staging, FatFs/NTFS/EXT/exFAT contracts, files operations,
  SAF ownership, Ventoy layout/settings/autounattend, diagnostics/rescue,
  reducer/transitions/string parity.
- FatFs host: >256 entries, short write, sequential streaming with one open
  `FIL`, failed-chunk cleanup, format over content, 765-byte UTF-8 LFN, path
  overflow preserves neighbor, teardown/sync barriers.
- NTFS host: mount, usage bounds, dirty flag, write/read/truncate/append,
  exclusive create, sync/close, long name/parent guards.
- EXT host: mkfs → mount → CRUD, dirty refuse, failed-umount teardown, UTF-8
  names, usage bounds.
- exFAT host: corrupted image check, repair, re-check, zero writes on read-only.
- F3 host: `app/src/main/cpp/host/f3_host_test.c` compiles against
  `third_party/f3` and checks fake/capacity geometry on a file-backed image;
  probe writes test blocks, restore returns every saved sector, and a failed
  restore is reported as failure rather than a trusted capacity. It does not
  touch real USB and uses fake block callbacks.
- usb_block host: slot ownership `-EBUSY`, dispatch/range checks, unregister with
  concurrent reader.

- `emulator-tests` (без `needs`, параллельно `verify`; публикация ждёт все три
  job): Android 34 `google_apis` x86_64 AVD,
  `./gradlew :app:connectedDebugAndroidTest -PemulatorX86Only=true`; проверяет
  Compose-предупреждение о перезапуске и запуск/пересоздание `MainActivity`.
  `-PemulatorX86Only=true` собирает только x86_64 ABI (без arm64 Rust/CMake),
  поэтому emulator job не тратит время на лишний ABI; публикуемый debug APK
  остаётся arm64-v8a.

## Не покрыто

- Не проверяются реальные USB attach/permission/RO-RW, физический BOT,
  SAF-провайдеры, Ventoy boot, Windows install.
- Нет визуального/скриншот-теста Compose, TalkBack, IME, fontScale/RTL.
- 16 KiB проверяется статически по APK/ELF, не на устройстве.
- Native mkfs не имеет cancellation callback.
- APK artifact собирается на каждый verify-run даже при падении более раннего
  шага (`if: always()`); использовать только зелёный run.
