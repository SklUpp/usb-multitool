# UI и взаимодействие

Один Compose-shell, Material 3, тёмная/светлая тема, строки в `values` и
`values-ru` с обязательной parity-проверкой.

## Каркас

- `AppShell.kt` — состояние оболочки, `Scaffold`, маршрутизация, `NavigationBar`,
  единственный `DecisionHost`, `StatusDialog`/`RunningExitAlertDialog`,
  `LogScreen` и журнал; вкладки Files, Ventoy, Partitions, Diagnostics.
  Settings открывается отдельным маршрутом из заголовка.
- `ShellComponents.kt` — общие элементы оболочки и секций: `SectionCard`,
  `CompactChoice`, `InfoRow`, `SwitchRow`, `UsbEmptyState`,
  `DetachedUsbScaffold`, `InfoHelpButton`, `Badge`, `Glyph`, `GlyphIcon`, а
  также helper `filesystemSpace` (state extension) и `rawSourceName`
  (top-level string helper). Новые общие элементы добавляются сюда, а не в
  `AppShell.kt`.
- `AppDialogs.kt` — оболочки диалогов (`AppAlertDialog`, `AppFormDialog`,
  `AppListDialog`, `TextInputDialog`, `DialogChrome`/`DialogFooter`).
  `Md3Components.kt` — общие примитивы (`ValueChoiceChip`,
  `ExposedChoiceDropdown`, `Md3SectionCard`, `AppDialogTitle` и др.).
  `VentoyPickerState.kt` — чистое состояние выбора ключей Ventoy.
- `AppUiState` — единственный state holder; экраны stateless:
  `(state, onIntent, modifier)`.
- Каркас следует edge-to-edge контракту Android 15/16: `safeDrawing` insets
  ограничивают оболочку, `WindowInsets.imePadding()` — формы, sheet и
  status dialog; ни шапка, ни вкладки, ни активная полоса, ни журнал не
  заходят под системные панели и клавиатуру.
- Постоянной status-карточки под заголовком нет. Краткие сообщения и итоги
  операций — bottom snackbar (`AppSnackbarHost`, `surfaceContainerHigh`) с
  переходом в журнал; во время Queued/Running над нижней навигацией
  показывается компактная active-operation bar с названием, фактами и
  тонким progress track (без live region, чтобы TalkBack не срабатывал на
  каждый тик). Тап по полосе или пункт заголовка открывает компактный
  `StatusDialog` с деталями и отменой; полный журнал — отдельный маршрут
  `LogScreen`, а не дублирование строк в диалоге.
- Отмена — через `OperationAction`/`operationState`: кнопка видна только при
  Queued/Running и `cancelable`, отменяет точный `OperationToken`. ISO-import в
  Ventoy сохраняет свой progress cancel; native mkfs/mount не прерывается.
- Переключение рабочих вкладок блокируется, пока операция Queued/Running;
  Settings и Diagnostics можно открыть read-only. Возврат разрешён только на
  вкладку-источник операции; свайп вкладок на это время отключён.
- Неподтверждённое закрытие/синхронизация тома (`VolumeSyncUnconfirmed`)
  блокирует запись до новой сессии приложения; карточка показывает инструкцию
  полностью закрыть и открыть приложение, без кнопки «Переподключить USB».
  На время reconnect в состоянии есть `reconnectInFlight` (кнопка/действия
  заблокированы). USB receiver снимается в `onStop` только без активного
  picker/operation; после фонового снятия `onStart` делает detach/probe, чтобы
  same-key replug и UAS-замена не переиспользовали старое geometry/mount.
- Settings остаётся читаемым, но тема, язык, performance-слайдеры и выбор
  backup-папки disabled, пока операция Queued/Running.
- Diagnostics имеет Back: без операции — на последнюю рабочую вкладку; если
  операция началась в Diagnostics — Back поглощается и не уводит под неё.
- Переход между рабочими вкладками — мгновенная замена без слайда: вкладки
  держат тяжёлые деревья, и анимация оставляла бы уходящую вкладку в композиции.
  Состояние вкладки (прокрутка, позиции списков) сохраняется через
  `SaveableStateProvider` и восстанавливается при возврате.

## Диагностика и отчёты

- Экспорт отчёта доступен без SMART; формат выбирается в диалоге: TXT (факты и
  журнал), JSON/CSV (факты сериализованы, журнал не включён).
- Отчёт перечисляет проверяемые факты с их статусом: F3-проба, exFAT fsck,
  схема разделов, состояние хранилища и установки Ventoy.

## Отмена длинных операций

`OperationAction` — общий компонент (`AppShell.kt`). Он виден только при
Queued/Running и `cancelable`, отменяет точный `OperationToken`.

Размещён:
- в `StatusDialog` и в активной operation bar (доступны на всех вкладках);
- рядом с установкой/обновлением Ventoy;
- рядом с проверками Diagnostics и raw write;
- рядом с partition list и Files actions.

ISO-import в Ventoy сохраняет свой progress cancel. Native mkfs/mount не
прерывается: кнопка не показывается, если операция объявила себя
non-cancelable.

## Partitions: сводка, полоса и список

- Сводка разметки — одна карточка: заголовок `Разметка`, строка количества
  разделов, справа компактная кнопка смены схемы (`GPT → MBR` / `MBR → GPT`) и
  info. Ёмкость/схема диска уже в app bar, поэтому внутри карточки они не
  повторяются. Смена схемы остаётся в видимой сводке (не в свёрнутом
  `Дополнительно`), показывает предупреждение о стирании и открывает прежнее
  подтверждение `RequestInitializePartitionTable`.
- `PartitionSelectStrip` — полоса разделов по всей ширине: минимальная ширина
  сегмента `PARTITION_MIN_SEGMENT_WIDTH_DP = 36 dp`, чтобы крошечные разделы
  оставались видимыми и подписанными; выбранный сегмент — primary outline;
  свободные области и границы не рисуются как отдельные тёмные поля.
- Ниже — единый список разделов и свободных областей; выбранный раздел не
  дублируется второй большой карточкой. Сводка выбранного раздела, факты
  (`FactRow`) и действия (`Открыть в Файлах`, `Действия`) показываются в
  одном месте; в bottom sheet действия — левосторонние строки меню с
  причиной блокировки под недоступным пунктом.
- Raw write: полоса/карта планшета использует тот же
  `PARTITION_MIN_SEGMENT_WIDTH_DP` (36 dp), отдельные маркеры старта/конца и
  piecewise mapping visual ↔ LBA; служебный путь временной копии не показывается
  в карточке источника.
- Ширина полосы — полная; подписи не накладываются; высота интерактивной зоны
  ≥48 dp. Легенда и список — доступная замена полосе.

## Создание раздела

Диалог намеренно короткий:

1. free region (если их несколько);
2. RangeSlider;
3. поля `Начало, МиБ` и `Конец, МиБ`;
4. одна строка `Размер: N МиБ`;
5. подтверждение.

Старый preview-bar с повторяющимися `free/new/free`, caption `start/end/size`
и дублирующие подписи удалены. Ошибки alignment/range остаются supporting text
только у соответствующего поля.

Правила:

- границы — целые MiB; create пишет целые МиБ, sub-MiB хвост остаётся свободным;
- slider и поля обновляются из одной exact-геометрии
  (`startOffsetSectors/alignSectors`, `endOffsetSectors/alignSectors`), а не из
  округлённого Float;
- двигается только тот thumb, который изменил пользователь; второй сохраняет
  точную границу;
- магниты: обе границы free region, 25/50/75%, стандартные размеры, все
  выровненные GiB-границы и размеры существующих разделов относительно
  противоположной границы; haptic — только при входе в магнит, не на каждом
  округлении до MiB;
- dialog учитывает IME (`imePadding`), список/поля не уходят под клавиатуру;
- поле, не совпадающее с отправляемой геометрией, блокирует create;
- нулевая длина, `end ≤ start`, выход за free region и end > available
  блокируются; slider скрывается при невалидном end;
- подтверждение отправляет LBA/start/count из полей, а reducer повторно
  проверяет alignment/free-space/table validity.

## Files

- `PartitionDropdown` — выбор тома в Files (в Partitions используется полоса и список).
- Папка: path, Refresh, Create folder; один lazy list; selection row:
  Download/Rename/Delete/Clear; row bottom sheet.
- Сортировка детерминированная: папки первыми, затем имя без учёта регистра,
  затем точное имя как tie-breaker.
- Back на вложенной папке возвращает на уровень выше, но не во время
  Queued/Running операции.
- Копирование показывает progress и cancel; ошибки/прогресс также в shell status.
- SAF upload сверяет фактически прочитанный размер с `OpenableColumns.SIZE`
  до sync; короткий/лишний поток считается ошибкой, созданный файл удаляется.
- Read-only badge основан на measured policy: EFI guard или driver mount facts;
  неизвестное состояние не рисует badge.
- SAF picker используется для телефона; USB-файлы — через встроенный Files picker
  (SAF не видит FAT/exFAT USB).
- Загрузка списка всегда идёт через `OperationReducer.filesStart` с
  канонизированным `selectedPartitionId`; `OpenDirectory`, `NavigateUp` и откат
  в корень используют тот же путь. Отмена picker'а или потеря pin сбрасывают
  `FilesListingState.Loading` (перезагрузка на Files, иначе `Stale`), поэтому
  следующий вход не показывает бесконечный spinner. Закрытие picker-вкладки
  также не оставляет `Loading`.
- Редактор ключей Ventoy: поиск — по иконке-лупе в заголовке; строка ключа
  раскрывает inline-редактор значения; чекбокс поддерживает множественный
  выбор и пакетное добавление с валидацией; ключи визуально разделены
  карточками.

## Восстановление (Diagnostics)

Один нормализованный сценарий для rescue-образа и GPT-бэкапа:

1. `Выбрать папку` / `Выбрать файл` — только выбор источника, без destructive
   диалога.
2. Проверка: пара `.img` + `<stem>.map[.N]`, bounded map decode, GPT
   header/CRC/geometry. Ошибка/неизвестный sector size блокируют restore.
3. Явная кнопка `Восстановить образ` / `Восстановить GPT`; reducer повторно
   проверяет kind/partial COPY/fit/geometry.
4. Confirmation фиксирует identity, capacity, attach generation, URI и
   inspection; для map/GPT дополнительно SHA-256, для образа — size и
   last-modified метаданные SAF.
5. Execution заново проверяет generation/capacity, digest map/GPT и метаданные
   образа, затем пишет. Partial resume: checkpoint публикуется в выбранную
   SAF-папку как `<stem>.map.<generation>` и подставляется в state как новый map.
6. Без USB serial restore разрешён, но прежний прогресс отбрасывается и все
   сектора перезаписываются; с serial — resume по map.

Отмена доступна через status dialog; restore не запускается автоматически после
выбора файла.

## Ventoy / Windows

- Ventoy: install/update, ISO library, control keys, autounattend, release
  download; destructive actions подтверждаются.
- Windows: раскладка установочного носителя, импорт ISO/файлов, autounattend;
  длительные действия используют общий operation/status/cancel.
- Raw XML editor: monospace, проверка destructive-markers с debounce 300 мс
  вне main thread; финальная проверка перед commit остаётся синхронной.
- Никаких dot-separated meta-строк (`·`, `•`) в заголовках, подзаголовках,
  подсказках и карточках. Несколько фактов разделяются запятой, отдельными
  Text-строками или заголовками. Технические моноширинные диапазоны
  (`LBA start–end`) допустимы только там, где каждое поле уже имеет явную
  подпись.
- Пользовательские заглушки не рисуются символами-суррогатами: пустое
  значение — `polish6_not_selected` («Не выбран» / «Not selected»),
  неизвестное — `ui_polish7_unknown` («Неизвестно» / «Unknown»), неизвестный
  размер — `ui_polish7_size_unknown` («Размер неизвестен» / «Size unknown»).
  `n/a`, `—`-заглушки и `•` как текст не используются; для списков-чеклистов
  применяется тематическая иконка (`Glyph.Check`), а не текстовая пуля.
- Форматные шаблоны для пользовательских строк (пары locale, нумерованные
  пункты, a11y-пары label/value, прогресс операций) также лежат в `R.string`
  (`ui_polish7_locale_pair`, `ui_polish7_numbered_item`,
  `ui_polish7_key_field_a11y`, `op_progress_title_state`,
  `op_progress_amount`, `op_progress_percent`, `settings_perf_value_a11y`),
  а не собираются конкатенацией в Compose.
- Показатели SMART-таблицы отдают в UI структурированные `current`/`worst`/
  `threshold`/`note`, чтобы подписи «худшее» и «порог» локализовались; готовый
  `value` остаётся для TXT/JSON/CSV-экспорта.

## Кнопки, иконки и диалоги

- Очевидные действия — icon-only `IconButton` ≥48 dp с `contentDescription` и
  `semantics`: обновить, копировать, сбросить к default, поиск, закрыть,
  удалить, редактировать. Сброс слайдера — компактная иконка в строке
  заголовка, а не широкая текстовая кнопка под слайдером.
- Текстовые кнопки остаются там, где глагол несёт смысл (`Выбрать`,
  `Изменить`, `Открыть редактор настроек`). Главная кнопка может содержать
  иконку + подпись до 2 строк; подпись не обрезается в одну строку.
- Каждый `IconButton`/иконочное действие имеет `contentDescription` на
  кнопке; `GlyphIcon` внутри декоративен (`contentDescription = null`) и не
  дублирует подпись. Интерактивные строки ≥48 dp; чекбоксы и switch
  используют `Role.Checkbox`/`Role.Switch`; раскрывающиеся строки сообщают
  `stateDescription` (`section_expanded`/`section_collapsed`) и `onClickLabel`.
- Заголовки секций и диалогов помечаются `semantics { heading() }`, чтобы
  TalkBack мог переходить по разделам. `liveRegion` ставится только на
  асинхронный прогресс/статус или ошибку валидации, не на весь экран и не на
  обычные обновления списка.
- Нейтральная подсказка (например, «Выберите исходный образ») не красится в
  `error`: error — только для реальной ошибки/валидации. Если над блоком уже
  показано пустое состояние, дублирующая подсказка не выводится.
- Короткое подтверждение/предупреждение — `AppAlertDialog` + `AppDialogTitle`,
  `AppDialogScrollBody`, `AppDialogActionButton`, `AppDialogAckRow`. Длинная
  форма из многих полей и списков — `AppFormDialog`: высота ограничена
  окном, заголовок и кнопки закреплены, тело прокручивается, учитывается IME;
  форма не должна обрезаться на малом экране или при fontScale 2.0.
- Длинный каталог/список выбора — `AppListDialog`: закреплённые заголовок,
  шапка и кнопки, ленивое тело (`LazyListScope`) забирает остаток высоты;
  не вкладывать `LazyColumn` в прокручиваемую форму. Оболочки диалогов
  (`AppAlertDialog`, `AppFormDialog`, `AppListDialog`, `TextInputDialog`)
  живут в `AppDialogs.kt`, примитивы слотов — в `Md3Components.kt`.
- Snackbar — `AppSnackbarHost` на тематической поверхности (`surfaceContainerHigh`),
  не на стандартной светлой inverse-плашке.

## Strings и форматирование

- Все пользовательские строки — `R.string`; `StringResourceParityTest` проверяет
  одинаковый набор ключей в `values` и `values-ru`.
- MiB — двоичные (1024²); отдельного MB/MiB toggle нет.
- LBA/сектора подписываются явно; единицы не смешиваются в одном числе.
- Длинные значения используют monospace/tnum только там, где сравниваются
  колонки, без декоративных разделителей.

## Доступность

- Интерактивные зоны ≥48 dp; dropdown имеет content description и раскрывается
  кликом/TalkBack.
- Полоса разделов имеет текстовую легенду/список как fallback.
- Status использует live region только для running/standalone; journal не
  превращается в live region.
- Проверка TalkBack, IME, fontScale 2.0, RTL и переходов pin-селектора требует
  устройства.

## Инварианты поверхностей (2026-12-11)

- Журнал один: status dialog фильтрует текущую операцию по токену, отдельного
  operation-log нет; экспорт и экран Logs читают тот же список.
- Любой открытый consent (confirmation, EFI write, unlink, ISO overwrite, disk
  layout) блокирует смену вкладки до ответа: диалог живёт в своей вкладке и не
  должен размонтироваться вместе с payload.
- Overwrite-решение link XML — одна подтверждалка `DestructiveConfirmation`
  (candidate-dialog удалён); destructive-template opt-in переживает повтор.
- exFAT-проверка выбирает том в своей карточке, не меняя глобальный Files-выбор.

## Инварианты навигации и решений (2026-12-12)

- Одно решение на экран: `AppUiState.pendingDecision` (`Destructive`, `EfiWrite`,
  `WindowsUnlink`, `IsoOverwrite`, `VentoyApply`, `DiskLayout`, `BatchConflict`) и
  единственный `DecisionHost` в `AppShell`. Экраны не держат собственных диалогов
  согласия; confirm несёт `decisionGeneration`, поэтому устаревший ответ инертен, а
  dismiss — единственный путь отмены (batch conflict освобождает park эффектом).
  `VentoyApply` хранит ровно тот план записи, который был заморожен при открытии
  review: правки staging во время диалога не меняют подтверждаемую запись.
- Память навигации — один `ShellNavigationMemory`: стек маршрутов, последняя
  рабочая вкладка и origin операции; Settings остаётся производным маршрутом и
  не пишется ни в стек как вкладка, ни в persisted work tab.
- Выбор файлов один: browse-выбор, pick-строка и паркованный конфликт живут в
  `FilesSelection`; pick-поверхность рендерится внутри Files, отдельного экрана
  нет. Delete подтверждает типы/размеры, снятые при открытии диалога.
- Прогресс Ventoy-загрузки идёт через общий `OperationProgress`; смена
  подключения не сбрасывает загрузку и не мешает повторному probe.
