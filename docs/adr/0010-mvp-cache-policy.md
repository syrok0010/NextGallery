# ADR 0010: Warm-start cache policy

## Статус

Принято.

## Контекст

Приложение должно быстро показать доступную часть медиатеки до завершения сети и MediaStore reconciliation, но пока не обещает полный offline archive или sync engine.

## Критерии выбора

- Cached local и remote projections публикуются независимо.
- MediaStore и Nextcloud/Memories остаются sources of truth.
- Cache loss не уничтожает пользовательские оригиналы.
- Credentials хранятся отдельно.
- Выход удаляет все данные приложения; данные двух аккаунтов не сосуществуют.
- Thumbnail bytes не индексируются в Room: локальные и облачные миниатюры используют общий класс `ThumbnailDiskCache` поверх disposable LRU `coil3.disk.DiskCache` в `cacheDir`, но два раздельных экземпляра с независимыми бюджетами.
- Room schema можно разрушительно сбрасывать на текущем dev-этапе.

## Альтернативы

### Memory-only

Не даёт warm start после перезапуска.

### JSON snapshot

Прост для одного состояния, но неудобен для day details, local batches, identity joins и thumbnail index.

### Room + отдельные thumbnail files

Даёт запросы и lifecycle по типам данных, не помещая binary bytes в database.

## Решение

Использовать одну `NextGalleryDatabase` с отдельными DAO/lifecycle для:

- Memories timeline index и materialized day metadata;
- MediaStore projection;
- persistent media identity и conflicts.

Журнал ручных загрузок (`upload-journal.db`, ADR 0019) вынесен в отдельную Room DB и не входит в эту disposable cache policy: сброс схемы `NextGalleryDatabase` не должен уничтожать активные задания загрузки, а `core/database` не владеет моделью `feature/upload`.

Миниатюры обоих источников хранятся через один класс `ThumbnailDiskCache` поверх `coil3.disk.DiskCache` в `cacheDir` (без Room-таблицы), но в двух независимых LRU-экземплярах:
- **remote** (`cacheDir/remote-thumbnail-cache`, 200 МБ LRU) — канонические `1024×1024` превью от Memories (бакет `1024`) по ключу `fileId + size + etag + indexed_at`; один и тот же файл на диске обслуживает все уровни сетки (декодируясь в RAM под размер плитки) и подложку вьювера;
- **local** (`cacheDir/local-thumbnail-cache`, 150 МБ LRU) — канонические миниатюры размера `Days3` от ширины экрана по ключу `canonicalSizePx + contentUri + DATE_MODIFIED`.

Раздельные LRU-бюджеты гарантируют, что локальный скролл и разовый преворм никогда не вытеснят скачанные по сети облачные миниатюры, при этом код хранения и eviction — единый.

При запуске приложение показывает сохранённые локальные и облачные данные до завершения обновления. Сверка MediaStore и обновление Memories выполняются независимо. `MediaLibraryStore` объединяет их результаты в общем снимке медиатеки (ADR 0002). Если за время чтения Room альбом уже вернул сетевые данные файла, они сохраняют приоритет, в том числе при изменении дня съёмки. После удаления облачной копии каталог отменяет незавершённое восстановление и больше не читает стартовый снимок в этой сессии.

Offline remote timeline включает только materialized objects с достаточными metadata. Index-only slots скрываются; отсутствие cached thumbnail оставляет объект в timeline как placeholder.

Не кешируются как отдельная продуктовая гарантия:

- detail previews и originals;
- video transcodes и live-photo streams;
- albums, people, tags и places;
- полный remote archive.

Выход через `ActivityManager.clearApplicationUserData()` завершает процесс и очищает все данные приложения: credentials, Memories metadata, remote thumbnails, identity bindings, MediaStore projection и local `MediaId`. После выхода приложение в состоянии свежей установки. Частичная очистка с сохранением local index отвергнута: сохранять его ради следующего входа незачем, а частичная очистка оставляет гонки с поздними записями.

Версия облачной миниатюры включает ETag файла и `indexed_at` Memories: переиндексация
может пересоздать превью без изменения исходного файла. Эта версия входит в ключ кэша памяти и `ThumbnailDiskCache`, а устаревшие записи автоматически вытесняются по LRU.

Single-account граница описана в product vision: cache обслуживает одно подключение, привязывать его записи к аккаунту не нужно.

## Последствия

- Повторный запуск быстро показывает последнюю материализованную часть медиатеки.
- Offline timeline может быть неполным и не является обещанием offline mode.
- Room служит durable projection, но migrations пока не гарантируются.
- Обе очереди миниатюр (remote и local) ограничены по размеру через LRU `coil3.disk.DiskCache`.
- Возврат media permission в той же сессии позволяет повторно связать local copies с прежними `MediaId`.
- После выхода local `MediaId` создаются заново.

## Открытые вопросы

- Когда ввести Room migrations вместо destructive reset.
- Какие данные должны получить явную offline pin/download policy.
