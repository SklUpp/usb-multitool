# Архитектура

Приложение — один Android-модуль `:app` без DI-контейнера и без отдельного
backend. Вся работа с накопителем идёт через USB BOT/SCSI и собственные
JNI-движки; UI не имеет доступа к устройствам напрямую.

## Слои

| Слой | Пакет | Ответственность |
|---|---|---|
| UI | `usb.ui` | Compose-экраны, `AppUiState`, интенты, чистый reducer, переходы |
| Shell | `usb.multitool` | `MainActivity`, `MainViewModel`, USB attach/permission, probe, эффекты |
| Операции | `usb.operation`, `usb.service` | `DiskOperation`, очередь, токены, прогресс, отмена, foreground service |
| USB | `usb.device` | discovery BOT, bulk-канал, CBW/CSW, SCSI, capacity, claim |
| Файлы | `usb.files` | монтирование тома, list/read/write/delete/rename/copy, потоковая выгрузка в SAF |
| ФС | `usb.fs` + `cpp` | FAT/exFAT, NTFS, ext4, форматирование, fsck, label |
| Разделы | `usb.partition` | MBR/GPT parse, редактор, запись, backup, выравнивание |
| Образы | `usb.image` | source detect, измерение, staging, raw write + отключаемый readback |
| Ventoy | `usb.ventoy` | layout, install/update, control keys/autounattend, release |
| Rescue | `usb.diagnostics` | scan/wipe/self-test, SectorForge, backup/restore |
| SAF | `usb.saf` | документы телефона: папки, backup, checkpoint, экспорт |

`AppUiState` — основной источник UI-истины; исключения — высокочастотный
`progressFlow: StateFlow<OperationProgress?>` (тикер прогресса) и единый журнал
(`journal`): добавление строки лога не публикует новый корневой state.
Файловый экран держит свои поля в `AppUiState.filesScreen: FilesUiState`. Экраны получают `state` и `onIntent`, не создают сервисы и не
читают USB. Composition root — `viewModelFactory` в `MainActivity`; `MainViewModel`
исполняет `UiEffect` и держит `DiskWorkAccess`-порт (`DiskController.get()`).
Тяжёлая работа вынесена из VM в координаторы (`usb.multitool`, без
DI-контейнера): `FilesCoordinator` (файловые операции, parked batch upload),
`DestructiveOperationCoordinator` (format/raw/F3/Ventoy destructive-пути),
`SafBackupCoordinator`+`BackupActionCoordinator` (SAF-папка, гранты),
`SafPickerCoordinator`+`SafPickerHost` (SAF-пикеры, preview-чтение),
`FilesystemUsageCoordinator`, `RawSourceMeasurementCoordinator`;
`DiagnosticsCoordinator.kt` — extension-функции на `MainViewModel`
(host-эффекты диагностики, включая GPT/rescue capture в SAF-папку).
Большинство координаторов создаётся лениво и получает scope, state-лямбды
и интенты от VM; исключения: `safPicker` создаётся сразу, а
`SafPickerCoordinator`/`BackupActionCoordinator` работают без scope, и
`FilesystemUsageCoordinator` пишет state напрямую через `updateState`.
Reducer (`usb.ui.UiReducer.reduce`) чистый: он меняет состояние и возвращает
эффекты, но не выполняет I/O.

## Запуск

- `MainActivity` — launcher и обработчик `USB_DEVICE_ATTACHED`
  (`AndroidManifest.xml:24-46`); `DiskService` — foreground service типа
  `connectedDevice`, не экспортируется.
- `MainViewModel.init` восстанавливает вкладку, язык/тему, SAF-папку и
  вызывает `DiskService.initialize`; устаревшие `raw-*` в app-private staging
  старше 12 часов удаляются при старте и перед проверкой свободного места, а
  активные session-owned файлы не трогаются.
- `DiskController.get()` — process-wide singleton: `usbClaim`, очередь операций
  и `Dispatchers.IO.limitedParallelism(1)`. Один процесс — один владелец USB.
- `AppShell` рисует `Scaffold` и Navigation 3 `NavDisplay`; вкладки Files, Ventoy,
  Partitions, Diagnostics — work-вкладки в `AppUiState.tab`. Settings — только маршрут
  back stack: его открывает единственный `openSettings`, Back просто снимает маршрут,
  видимая вкладка выводится как `settingsOpen ? Settings : state.tab`. Второй копии
  «где я был» нет.

## USB-сессия

1. `MassStorageDiscovery` ищет interface class `0x08`, subclass `0x06`,
   protocol `0x50`, затем первый bulk IN/OUT.
2. `UsbExclusiveClaim` выдаёт неблокирующий процессный lease; второй владелец
   получает `BusyException`. Все открытия идут через `UsbOpenBoundary`.
3. `AndroidUsbBulkChannel` открывает `UsbDeviceConnection`, делает
   `claimInterface(force=true)` и обслуживает transfer не более 16 KiB за
   вызов.
4. `BotSessionImpl` формирует 31-байтный CBW, data phase и 13-байтный CSW;
   transfer сериализован.
5. `UsbDiskSession` проверяет TEST UNIT READY и capacity; `UsbDisk` выполняет
   READ/WRITE(10/16), `SYNCHRONIZE CACHE(10)`, retry и close.
6. `UsbOpenBoundary` проверяет `AttachmentPin` до claim, после открытия и после
   чтения таблицы. Несовпадение поколения/устройства закрывает диск.
7. `FilesVolumeSession` держит один `MountedFilesVolume`, epoch и точный pin;
   stale close не может закрыть более новый mount.

Ошибки close fail-closed: неудачное закрытие тома/диска не освобождает lease и
блокирует повторный mount до подтверждённого закрытия.

## Точки расширения для смонтированных томов

Форматтеры и fsck принимают `MountedVolumeGate` (`usb/fs/Formatter.kt`,
`FatFs.kt`, `ExfatFsck.kt`). Сейчас в приложение передаётся `{}` — заглушка:
Android-приложение без root не может размонтировать чужой том, поэтому
принудительной проверки монтирования нет. Интерфейс оставлен, чтобы подключить
реальный гейт, когда появится поддерживаемый способ завершения тома.

## Состояние UI

`MainViewModel` публикует `uiState: StateFlow<AppUiState>`; `state` — обычный getter для
колбэков и тестов. Все три UI-потока собираются lifecycle-осознанно через
`collectAsStateWithLifecycle` (`lifecycle-runtime-compose`): `uiState` — в
`MainActivity.setContent`, `progressFlow` — в `rememberLiveOperation`
(`OperationStatusHost`), `journalFlow` — в `AppShell`. Сбор останавливается в
STOPPED; обычного `collectAsState` в приложении не осталось. `MutableStateFlow`
отбрасывает равные значения, поэтому редьюсер обязан возвращать новый экземпляр
`AppUiState`, а не мутировать коллекции на месте. `onIntent` — единственный
писатель: вызовы не с Main переадресуются на Main.

## Операции и отмена

- `OperationExecutor` выдаёт `OperationToken`, держит очередь под `Mutex` и
  выполняет одну операцию за раз. `DiskOperation` хранит состояние, прогресс,
  скорость и `cancelable`.
- Отмена кооперативная: `OperationHandle.cancel()` помечает операцию inactive;
  raw write и rescue restore проверяют это между чанками, а native mkfs
  прервать нельзя. `onInactive` — best-effort cleanup (закрыть входной поток).
- `OperationState`: Queued, Running, Completed, Cancelled, Failed, Partial.
  `Partial` — терминальное состояние, если mutation уже началась, но commit,
  close или readback не подтверждены.
- Прогресс публикуется UI с шагом 120 мс, журнал — 1 с. Поздние события
  отсекаются по attach generation и token.
- При detach: cancel очереди и active handles, mount fence, закрытие томов,
  `DiskController.onDisconnected`, presence `Disconnected`.

## Файловый стек

```
UI -> FilesOperationRunner -> FilesOperations -> MountedFilesVolume
   -> UsbFsVolume (FatFs/NtfsFs/ExtFs/IsoVolume) -> BlockDevice -> UsbDisk -> BOT/SCSI
```

`FilesVolumeSession` сериализует mount/close/usage/files bodies. Кэш
переиспользуется только при точном pin+partition+writable. SAF используется
только для документов телефона; USB-накопитель в SAF не экспортируется.

## Безопасность состояний

- Любая мутация таблицы требует live geometry (sector size/count) и
  confirmation hash; несовпадение — отказ до записи.
- Hybrid/ambiguous/damaged layouts не изменяются; GPT, восстановленный из
  backup, доступен только для чтения/writer relocate по явному сценарию.
- EFI/ESP и `VTOYEFI` защищены от записи; override требует точного
  start+count.
- Raw write обязан пройти readback; failed write request не может быть
  `Verified`.
- UI не открывает USB и не обходит permission; все эффекты выполняет VM.

## Native-границы

`libusb_native.so` содержит адаптеры JNI и статические upstream-библиотеки:
FatFs R0.16 с патчами, ntfs-3g, lwext4, exfatprogs fsck, SectorForge bridge.
Все пять JNI-фасадов используют общий `usb_jni::env_for` из
`jni_thread_env.{h,cpp}`: attach текущего native thread и detach в
thread-local destructor, без пяти копий `AttachCurrentThread`.
При отсутствии движка выбрасывается `EngineMissingException` с именем движка;
rescue не подменяется фиктивным результатом.

Подробности записи и ФС — в [storage.md](storage.md) и
[filesystems.md](filesystems.md).
