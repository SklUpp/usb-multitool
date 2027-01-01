# Файловые системы

Все движки работают поверх `BlockDevice` (USB BOT/SCSI) и не требуют FUSE/root.
Один том монтируется эксклюзивно; UI видит `ReadOnly`, `ReadWrite` или
`Unknown` в зависимости от движка и таблицы разделов.

## FAT / exFAT

- FatFs R0.16 с патчами; `FF_VOLUMES=4`, сектор 512..4096, exFAT включён,
  `FF_LFN_UNICODE=2` (UTF-8), `FF_MAX_LFN=255`, `FF_LFN_BUF=768`.
- `FF_USE_EXPAND=0`: `f_expand` присутствует в исходниках, но вырезан
  препроцессором; JNI-API для persistence нет.
- 255 UTF-16 units в худшем случае — 765 UTF-8 байт; буфер 768 вмещает имя и NUL.
  JNI/struct буферы (`FatDirEnt`, `FatStat`) имеют тот же предел.
- Native volume pool переиспользует первый свободный logical drive; закрытие
  освобождает слот, поэтому повторные mount не исчерпывают `FF_VOLUMES`.
- `FatBlockCallback` получает переиспользуемый JNI scratch `byte[]` и точную
  длину; per-sector `NewByteArray` больше не создаётся.
- Операции: probe, label, space, list, stat, mkdir, delete, rename, read, write,
  sync. Write одним вызовом ≤8 MiB; planned size проверяется до open.
- Последовательные write-чанки держат один `FIL` открытым до sync/umount/смены
  файла, read/stat/list/usage того же тома или смены create-mode; `f_lseek` не
  повторяется на каждом чанке.
- `create=true` у FAT — CREATE_ALWAYS и **truncate даже при offset != 0**;
  exclusive create при существующем файле не меняет его. Запрос create при
  активной сессии сначала закрывает её, поэтому recreate не аппендит.
- Короткая запись/failed close возвращает ошибку; created-only файл удаляется,
  если cleanup возможен.
- Failed `f_close` сохраняет `FIL` и `poisoned`, а не теряет handle; следующий
  sync/delete/close повторяет close. Если exclusive-unlink не удался, intent
  сохраняется (`unlink_pending`) и повторяется на следующем sync/new write,
  причём новый write сначала убирает pending на старом томе. `FR_NO_FILE`
  считается завершённым cleanup, unmount повторяет unlink до `f_mount(NULL)`.
- Read/stat/list/usage закрывают writer того же тома до чтения, поэтому
  immediate read-after-write возвращает новые размер/байты, а не `FR_LOCKED`.
- Путь ограничен 1024 байтами; слишком длинный путь отвергается до FatFs, чтобы
  не задеть короткого соседа.
- Sync сначала flush dirty FatFs window, затем transport barrier; failed final
  sync оставляет sticky `barrier_pending` и повторяется следующим sync/close.
- FAT не сообщает RO-флаг драйвера: `FatFs` возвращает `Unknown`; read-only
  обеспечивается уровнем сессии/UI, но не драйвером.

## NTFS

- Read-only mount по умолчанию. RW mount запрещён для dirty volume; native mount
  также fail-closed `EBUSY`.
- Один mount на `BlockDevice`; registry/reservation не даёт открыть дважды.
- Имена: 1..255 UTF-16 units, буфер 768 байт для UTF-8. Слишком длинное имя —
  `-EINVAL`, а не обрезка.
- Parent path ограничен 511 байтами; `split_path` возвращает ошибку, а не
  молча укорачивает путь. Проверка выполняется до lookup.
- Read запрещает metadata (`MFT_no < FILE_first_user`) с `EPERM`.
- Write:
  - create только в разрешённом parent (системные metadata запрещены, root
    разрешён);
  - exclusive create при существующем — `-EEXIST`, без изменений;
  - `create=true` truncate только при offset 0; при offset != 0 truncate нет;
  - ошибка после create удаляет созданный файл;
  - failed close после create: reopen by path → delete; если удалить не удалось,
    `-EUCLEAN` с явным сообщением «файл может остаться»;
  - для существующего файла rollback не выполняется, частичные байты возможны.
- Rename: directory cross-directory запрещён (`-EXDEV`); иначе link+unlink с
  rollback destination, если source ещё резолвится.
- List ограничен 65536 entries; overflow/ошибка имени — ошибка, не короткий
  список. Synced close делает `ntfs_umount(vol,0)`; sync failure → `-EIO`.
- Label set/get с UTF-16→UTF-8 проверкой; rename label только NTFS/FAT/exFAT.

## ext2/3/4

- Mount отказывает dirty (`FINCOM_RECOVER`), on-disk `ERROR_FS/ORPHAN`,
  неподдерживаемым incompat и ro_compat — и для RO, и для RW.
- RW mount запускает journal при `HAS_JOURNAL`; ошибка старта journal
  разбирает mount и не отдаёт writable handle.
- `mkfs` создаёт ext4 **без journal**: lwext4 не replay-ит journal.
- Label >15 UTF-8 байт отвергается, не обрезается. Rename label для EXT не
  поддерживается.
- Close всегда делает teardown lwext4 до освобождения engine, даже при ошибке
  flush; ошибка возвращается.
- List ограничен 65536; overflow `-EOVERFLOW`, unreadable directory block `-EIO`,
  без короткого списка. Имена обрезаются до 767 байт, размер каталога 0.
- Write: RO → `-EROFS`; exclusive create с `O_EXCL` и удалением created-файла при
  seek/write/close failure; не-exclusive failure **без rollback** — возможны
  частичные байты.
- Access RO/RW сообщается из mount flag; close сериализован с native ops.

## ISO9660/Joliet (только чтение)

- `IsoVolume` читает PVD/SVD напрямую с `BlockDevice`: сигнатура `CD001` в
  логическом секторе 16, предпочтение Joliet (`%/@`, `%/C`, `%/E`), иначе
  primary ISO9660.
- Имена, размеры и данные читаются без native engine и без mount. Поддержаны
  вложенные каталоги, регистронезависимый поиск и multi-extent файлы
  (несколько extent-записей с флагом `0x80`).
- Имена Joliet декодируются UTF-16BE (только для Joliet-дескриптора и чётной
  длины, иначе ISO-8859-1); идентификатор нормализуется как
  `substringBefore(';').trimEnd(' ', '.')`, версия — суффикс после `;`.
  Записи `.`/`..` (идентификаторы 0x00/0x01) пропускаются, а не показываются.
- Любая мутация (`mkdir`/`delete`/`rename`/`write`) возвращает `EROFS`.
  `FormatCatalog` не предлагает ISO как формат, label только читается.
- Образ без таблицы разделов (Rufus DD, raw sector write) публикуется как
  синтетический Files-том `whole`: он читается с LBA 0, всегда read-only и не
  является partition-table слотом. Partition-редактор его не видит и не может
  изменить.

### UDF (только чтение)

- `UdfVolume` — чистый Kotlin-ридер поверх `BlockDevice` без native engine и
  mount: anchor AVDP → основная VDS → partition/logical-volume дескрипторы →
  file set → дерево file entry. `Filesystem.openIsoOrUdf` сначала пробует
  `IsoVolume.probe` (hybrid-образы сохраняют Joliet-имена), иначе `UdfVolume`;
  чистые UDF-образы без `CD001` (например, Windows ISO) открываются только так.
- Probe fail-closed: одного recognition `NSR02`/`NSR03` мало, если anchor
  присутствует. Anchor в блоке 256 проверяется по ECMA-167: tag checksum
  (байт 4 = сумма mod 256 байт тега 0..3 и 5..15) и `TagLocation == 256`.
  Те же проверки повторяются в `readVolumeDescriptor` до доверия main VDS
  location/length; расхождение — отказ пробы/`IOException`, даже когда
  recognition совпала.
- Partition map тип 2 (`*UDF Metadata Partition`, UDF 2.50+) отклоняется
  явной `IOException`: его номера блоков адресуют metadata-файл, а не
  физический раздел, и прямое отображение читало бы не те блоки. Тип 1
  отображается как раньше. Обрезанная/невалидная запись map-таблицы
  обрывает разбор карты; при отсутствии валидных map действует fallback на
  единственный partition descriptor (fail-closed для ссылок без map), а не
  явное сообщение о metadata partition.
- Имена: compression type 16 — UTF-16BE, 8 — ISO-8859-1; длина D-string
  берётся из завершающего байта поля. `Icb` — data class (block+partitionRef),
  ключ кэша file entry. Мутации всегда `IOException` (read-only).

## Ventoy persistence `.dat` (non-sparse ext4)

- Файл persistence — настоящая ext4-ФС внутри одного файла на data-разделе
  Ventoy, а не sparse-образ. FatFs собран с `FF_USE_EXPAND=0`; разреженная
  запись не поддерживается, поэтому `.dat` сразу занимает заявленный размер
  блоками на носителе. Свободное место проверяется до создания.
- Пресеты: Ubuntu (writable), Ubuntu (casper-rw), Debian/Kali, MX Linux и
  Custom. Debian/Kali дополнительно требует `/persistence.conf`; UI показывает
  отдельный чекбокс, без которого запрос отклоняется.
- Метка и размер задаются до создания; `sizeMiB` обязан быть в диапазоне
  1..4095, потому что FAT32 на разделе Ventoy не хранит файл 4 GiB и больше.
  Custom-пресет использует те же проверки.
- Создание идёт как операция `CreateVentoyPersistence(datPath)`: экран Ventoy
  не блокируется, прогресс и отмена — общий operation banner. Частично
  созданный файл не выдаётся за готовый persistence.
- Для уже записанных ISO доступна SHA-256-проверка чтением; дайджест
  кэшируется по пути в `ventoyIsoSha256`, а параллельный хеш того же файла не
  запускается повторно.

## Форматирование и labels

| ФС | Формат | Label |
|---|---|---|
| FAT/FAT32 | FAT32 от 64 MiB для 512-байтных секторов; для 4K порог `max(64 MiB, 66000 × sectorSize)` | 11 символов, CP437/uppercase |
| exFAT | exFAT | 11 UTF-16 units |
| NTFS | NTFS | 128 UTF-16 units |
| ext4 | journal-less ext4 | 15 UTF-8 байт, rename запрещён |

Format — блокирующий native mkfs, без cancellation callback. Перед format
закрываются все монтирования устройства; UI обязан показать подтверждение.

## exFAT fsck

- `check` — read-only, `repair_yes=0`.
- `repair` требует токен `CONFIRM_EXFAT_REPAIR`, закрывает все volumes, затем
  запускает fsck `repair_yes=1`.
- Результаты upstream: `0` NoErrors, `1` Corrected, `4` ErrorsLeft,
  `8` OperationError.
- UI: карточка «Проверка и исправление exFAT» на вкладке «Диагностика» работает
  только с выбранным разделом exFAT. «Проверить exFAT» — read-only check без
  подтверждения; «Исправить exFAT» открывает destructive-подтверждение с
  предупреждением о перезаписи метаданных и идентичностью накопителя. Результат
  приходит как `ExfatCheckOutcome` (`partitionId`, `clean`, `repaired`,
  `summary`), а не как сырой вывод exfatprogs; текст провайдера нормализуется.
- Repair запрещён, если выбранный раздел не exFAT, не выбран или операция уже
  идёт; после repair карточка показывает итог, а не «успех» вслепую.
- Host test проверяет, что read-only check не пишет сектора, repair исправляет и
  повторный check чист.

## Ошибки и границы

- `FR_NO_FILE`/`FR_NO_PATH` — отсутствие; прочие FatFs ошибки не маскируются.
- NTFS negative errno: `-ENOENT`, `-EINVAL`, `-EEXIST`, `-EIO`,
  `-EUCLEAN` (cleanup/rollback failed), `-EROFS`.
- EXT `-EROFS` для write на RO; `-EOVERFLOW` для слишком большого листинга.
- `EngineMissingException` означает, что native engine не слинкован; это не
  «пустой диск» и не повод создавать фиктивный результат.
