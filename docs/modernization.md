# Модернизация и совместимость

Аудит: 2026-11-25. Базовая линия: Kotlin 2.2.10, AGP 8.13.2, Gradle 8.13,
Compose BOM 2025.12.01, `compileSdk`/`targetSdk` 36, `minSdk` 28.

Документ фиксирует **некритичный** технический долг и миграции. Ошибки, которые
могут привести к падению, потере данных или неработоспособности на актуальных
версиях Android, исправляются сразу, а не откладываются сюда.

## Очередь правок

Приоритеты: **P1** — сделать до следующего крупного релиза; **P2** — при
следующем обновлении toolchain; **P3** — гигиена/размер APK.

| # | Приоритет | Область | Пути | Проблема | Официальная замена |
|---|---|---|---|---|---|
| 1 | ✅ P1 | Windows-import SAF | `MainActivity.kt:5329-5335, 5463-5468, 5506-5511`; `WindowsImportLaunchQueue.kt:20-24, 56-85`; `WindowsImportPickerCoordinator.kt:105-115` | Последний путь на `startActivityForResult`/`onActivityResult` с собственным аллокатором request code. Диапазон `0x5700..0xFFFE` исчерпывается навсегда, а его непересечение с AndroidX опирается на приватную реализацию `ActivityResultRegistry` | `registerForActivityResult(ActivityResultContracts.OpenDocument())` + один pending-slot. Удалить `requestCode`, `WindowsImportRequestCodes`, `take(requestCode)`, saved `STATE_REQUEST`; тесты перевести на `ActivityResultRegistry` | Выполнено: единый `SafLaunchRequest`-владелец в `MainActivity`, `startActivityForResult` в коде отсутствует |
| 2 | ✅ P1 | Persisted URI grants | `MainActivity.kt:5087-5136, 5188-5194, 5369-5372, 5533-5560`; `SafBackupCoordinator.kt:60-69, 607-611` | Каждый выбор/смена папки делает `takePersistableUriPermission`, но `releasePersistableUriPermission` нигде нет. Старые grant'ы копятся; при лимите системы новые `take` могут отклоняться, а `runCatching` это скрывает | Освобождать заменённые grant'ы после завершения операций, которые ещё держат URI; проверять `getPersistedUriPermissions()` и показывать ошибку `take` | Выполнено: `releasePersistableUriPermission` присутствует в `SafBackupCoordinator` |
| 3 | P1 | SAF на main thread | `MainActivity.kt:1398-1403, 5141-5157`; `SafBackupCoordinator.kt:60-69` | `contentInfo()`, `documentDisplayName()` и `DocumentsContract`-запросы выполняются из callback picker'а на UI-потоке. Медленный/облачный provider даёт jank или ANR | Метаданные и grant-bookkeeping — в `Dispatchers.IO`, результат — отдельным `UiIntent` на Main |
| 4 | ✅ P1 | Ventoy download | `usb/service/VentoyDownloadService.kt`; сервис в `AndroidManifest.xml` | Долгий HTTPS-download (до 512 MiB) жил в Activity-scope без foreground service. На Android 15 фоновая сеть вне lifecycle может быть оборвана; задача не переживала смерть процесса | Выполнено: владелец загрузки — `dataSync` foreground service (не ViewModel-scope; переживает пересоздание Activity). `onTimeout(startId, fgsType)` синхронно отменяет job, шлёт `Failed` и делает `stopForeground(REMOVE)`+`stopSelf()`, не дожидаясь async-cleanup. `ForegroundServiceStartNotAllowedException` (background start, API 31+) перехватывается в `start()`/`cancel()` и при промоушне в foreground: запросчик получает `Failed`/`Cancelled`, сервис останавливается, краша нет; проверка SDK-ограничена (`isForegroundServiceStartNotAllowed`) |
| 5 | ✅ P1 | System bars | `MainActivity.kt` (`configureSystemBars`/`applySystemBarIconAppearance`) | `statusBarColor`/`navigationBarColor` deprecated в API 35 и не работают в enforced edge-to-edge | Выполнено: `enableEdgeToEdge` с `SystemBarStyle.auto(TRANSPARENT, TRANSPARENT) { _: Resources -> darkTheme }` (передаётся локальный лямбда-предикат, не `detectDark`) для status/navigation bar; appearance иконок обновляется `WindowInsetsControllerCompat` по текущей теме (`SideEffect` на смену темы). Старого API в коде не осталось |
| 7 | P2 | Version lookup | `app/src/main/kotlin/usb/ventoy/VentoyUpstreamCache.kt:14`; `AppShell.kt:783` | `getPackageInfo(String, Int)` deprecated на API 33+ | `PackageInfoFlags.of(0)` с legacy fallback ниже 33 |
| 8 | P3 | Build hygiene | `build.gradle.kts:7-10`; `gradle/libs.versions.toml:4-6, 37-38` | `dependencyLocking` без lockfile ничего не блокирует; SDK-алиасы не используются; `tukaani-xz` дублирует `xz` | Либо `--write-locks` и commit lockfile, либо убрать блок; удалить неиспользуемые aliases |
| 10 | P3 | Receiver lifecycle | `MainActivity.kt`, `UsbAttachController.kt` | Исправлено: receiver снимается в `onStop` только без активного picker/operation, после фонового снятия `onStart` делает detach/probe; UAS-only probe сбрасывает старое состояние; покрыто Robolectric/JVM-тестами и emulator smoke | Проверять на физическом USB-устройстве при наличии |
| 12 | P3 | CI actions | `.github/workflows/android-debug.yml` | `actions/setup-java@v4` больше не обновляется; `checkout/cache/setup-java/upload-artifact` работают на принудительном Node 24 из-за Node 20 deprecation | Обновить majors actions и проверить, что pinned SHAs обновлены осознанно |

## Перенос в native: решение

| Кандидат | Решение | Причина |
|---|---|---|
| XZ | **Не переносить сейчас** | Java `XZCompressorInputStream` уже ограничен 64 MiB (`ImageSource.kt`, вызов `(raw, true, 65_536)`). liblzma не уменьшит общий RSS: словарь всё равно нужен, только окажется вне ART heap. JNI-декодер усложнит SAF/`ContentResolver`, отмену и подсчёт байт; liblzma — новая поверхность памяти для недоверенных образов. Вернуться только если профиль покажет, что decode > I/O и нужна поддержка словарей >64 MiB |
| GZIP | **Не переносить** | `java.util.zip.GZIPInputStream` на Android уже использует native zlib через `Inflater` |
| exFAT buffers | **Уже сделано** | `exfat_fsck_jni.cpp` держит один persistent direct `ByteBuffer` на handle (`kScratchBytes`, `HandleRec.scratch_bb`), большие запросы режет на чанки; `allocateDirect` вызывается только при open |
| Wipe | **Не переносить** | `Diagnostics.wipe()` пишет батчами `TransferTuning.scsiChunkBytes` (sector-aligned, кап `WIPE_MAX_BATCH_BYTES` = 1 MiB) одним переиспользуемым буфером; `readScan()` читает по 1 MiB с бисекцией чанка до одиночных секторов при medium error. Узкое место — USB/флеш-контроллер, а не `memset`; native-цикл всё равно должен вернуться в Java USB stack за записью |

### План портирования, если понадобится

Порядок работ и границы, чтобы перенос не обошёл подтверждения, отмену и учёт прогресса.

#### 1. XZ: единственный кандидат с реальным выигрышем по CPU

- Точка входа: `ImageSource.wrap()`/`openRaw()`, формат `ImageFormat.XZ`.
- Реализация: C API `liblzma` (`lzma_stream_decoder`, `lzma_code`, `lzma_end`) в существующем CMake-таргете `usb_native`; Rust `xz2` не даёт выигрыша, потому что всё равно связывает liblzma и добавляет второй мост.
- JNI-контракт: `nativeOpenXz(source, memLimitKb) -> handle`, `nativeReadXz(handle, directBuffer) -> int`, `nativeCloseXz(handle)`. Один persistent direct buffer 64 KiB на handle; без аллокаций на чтение.
- Источник: для `File`/`ParcelFileDescriptor` передавать fd; для `ContentResolver`/HTTP без fd — Java read-callback либо оставить Java-путь. Нельзя требовать seekable fd от SAF.
- Лимит: `lzma_stream_decoder(..., memlimit, ...)`; `LZMA_MEM_ERROR` маппить в `IOException`, а не в native abort. Это не отменяет общий RSS: словарь всё равно занимает память, просто вне ART heap.
- Отмена/закрытие: `close()` из другого потока вызывает `lzma_end`; `nativeReadXz` проверяет cancel-флаг, иначе отмена повиснет до конца блока.
- Совместимость: сохранить текущий контракт `InputStream`/`CountedInputStream`, `decodedSize`, `snapshot`, `skip` и подсчёт SHA-256 на стороне Kotlin.
- Приёмка: benchmark на реальном ARM64-телефоне (decode time, wall time, PSS/native heap), корпус битых XZ, словарь >64 MiB, concatenated/truncated streams. Переключать default только если decode > I/O и лимит памяти доказан.

#### 2. exFAT: перенос уже не нужен

- Сейчас `HandleRec` хранит `scratch_bb` (global ref) и `scratch_ptr`; `java_transfer` режет запрос на `scratch_bytes` и вызывает Java read/write без `allocateDirect` на сектор.
- Замена direct ByteBuffer на `malloc` не даёт выигрыша: обе области вне Java heap; меняется только владелец и lifetime.
- Если трогать, то только для устранения конкретного профиля (например, JNI GlobalRef pressure), с тестом на close/GC и без изменения FS-контракта.

#### 3. Wipe: native-цикл не оправдан

- `Diagnostics.wipe()` читает `TransferTuning.scsiChunkBytes` один раз на старте
  и пишет батчами `min(tuned, WIPE_MAX_BATCH_BYTES=1 MiB)` секторов одним
  предвыделенным zero-`ByteBuffer`; смена настройки не меняет летящий wipe.
  Старая формулировка документа про `TransferPlan.MAX_CHUNK` (64 KiB) устарела:
  дефолт тюнинга — 64 KiB, диапазон 16..512 KiB, жёсткий потолок батча — 1 MiB.
  `readScan()` аналогично идёт чанками 1 MiB и при medium error делит чанк
  пополам явным стеком сегментов до одиночных секторов: помечаются failed
  только они, остальные ошибки (disconnect/closed) прерывают скан.
  Накладные — USB Bulk-Only/SCSI и FTL, не `memset`.
- Native wipe должен был бы вызывать тот же `usb_block_write`, но при этом сохранить `DestructiveConfirmation`, `DiskOperation` token/progress/cancel и телеметрию. Иначе появляется второй путь записи в обход защиты — это не optimization, а security regression.
- Допустимая локальная оптимизация без native: переиспользуемый direct zero-buffer и/или chunk size, подтверждённый SCSI/USB стеком.

#### 4. RawWriter verify и USB URB: уже сделано (не переносить второй раз)

- **RawWriter (hash-based verify).** Write-pass считает SHA-256 по блокам
  `HASH_BLOCK_BYTES` = 1 MiB (+ окна Quick: первые 16 MiB и последние 4 MiB;
  zero-pad финального частичного сектора входит в хеш). Full-verify
  пересчитывает хеши только с диска — источник не переоткрывается и не
  распаковывается повторно; побайтовое сравнение с источником идёт
  fallback'ом только по расходящимся блокам (Quick — по расходящемуся окну;
  образ ≤20 MiB в Quick проверяется всеми блоками и даёт `VerifiedSampled`
  при совпадении). Если сохранённые хеши непригодны (размер/число блоков не
  совпали с записанным), Full-режим сравнивает с источником весь диапазон, а
  Quick — только head/tail окна.
- **USB URB heap JNI-путь.** Синхронизация URB-контекста — `pthread_mutex_t`.
  Для heap-буферов Kotlin передаёт в JNI backing array + offset
  (`nativeBulkTransferHeap(Pooled)`); bounce-copy между heap-массивом и
  слот-буфером выполняется внутри URB-ядра (`Get/SetByteArrayRegion`,
  `heap_bounce_copy`), ядро видит только bounce-память, а Kotlin не держит
  отдельный 64 KiB scratch и не копирует данные второй раз. Direct-`ByteBuffer`
  API `NativeUsbUrb.bulkTransfer` сохранён, но канал его не вызывает: heap
  идёт через `bulkTransferHeap`, direct/read-only — через legacy-цикл; это
  зарезервированный API, не живой путь канала.

#### Условия запуска портирования

1. Профиль показывает, что декодирование/нуление — узкое место, а не USB I/O.
2. Для XZ есть требование поддерживать словари >64 MiB либо decode заметно быстрее Java.
3. Реализация идёт за feature flag с Java fallback; default не меняется до benchmark + fuzz + release-проверки.
4. Любой native-путь записи обязан проходить через существующие confirmation/operation guards, а не дублировать их.

## Источники

- Activity Result: https://developer.android.com/training/basics/intents/result
- SAF permissions: https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions
- Edge-to-edge: https://developer.android.com/develop/ui/views/layout/edge-to-edge
- Android 15 background network: https://developer.android.com/about/versions/15/behavior-changes-all#background-network-access-restrictions
- Kotlin compiler options: https://kotlinlang.org/docs/gradle-compiler-options.html
- Kotlin/AGP compatibility: https://kotlinlang.org/docs/gradle-configure-project.html
- Dependency locking: https://docs.gradle.org/8.13/userguide/dependency_locking.html
