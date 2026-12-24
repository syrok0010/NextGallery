# ADR 0007: Lazy loading timeline через virtual slots

## Статус

Принято.

## Контекст

Memories разделяет timeline index (`/days`) и metadata выбранных дней (`/days/{ids}`). Grid должен быстро получить форму большого архива, а details и thumbnails — загружаться по viewport.

## Критерии выбора

- Index появляется без загрузки всех day details.
- Уже загруженные дни не запрашиваются повторно без причины.
- Ошибка hydration не сбрасывает показанный timeline.
- Metadata loading не управляет lifecycle thumbnail requests.
- Решение сохраняет scroll anchor и работает с unified local/remote projection.

## Альтернативы

### Append-only список

Проще, но не представляет размер архива и хуже поддерживает быстрое перемещение по timeline.

### Paging 3

Даёт готовую paging infrastructure, но Memories использует day index/details, а не page token; adapter добавил бы больше состояния, чем убрал.

## Решение

- `CloudTimeline` хранит счётчики дней и упорядоченные `fileId` известных фотографий. `TimelineProjectionStore` строит для экрана последовательность слотов с учётом локальных копий (ADR 0002). У незагруженного слота `MediaId` отсутствует. После загрузки этот ID служит стабильным ключом фотографии.
- Слот сохраняет дату и позицию в ленте. Если облачная копия известна только из альбома, локальная фотография остаётся на месте до загрузки её дня из Memories.
- `daysForSlots()` расширяет видимый диапазон слотов для предзагрузки и возвращает уникальные `dayId`. `PhotosScreen` передаёт их в `MediaLibraryCoordinator.requestDays()`, который делегирует загрузку отсутствующих дней в `CloudCatalog`. `MediaLibraryStore` публикует состав загруженных дней вместе с метаданными фотографий.
- `CloudCatalog` при ручном refresh начинает новое поколение, отменяет прежнюю hydration и явно сбрасывает список failed days.
- Thumbnail lifecycle принадлежит Coil и композиции видимых tiles. Общий fetcher независимо объединяет cache misses в multipreview batches (ADR 0005).
- Warm-start metadata и правила offline materialization определены ADR 0010.

## Последствия

- Grid может показать структуру remote archive сразу после получения index.
- Placeholder имеет позиционный ключ, материализованный тайл — identity key (`MediaId`).
- Ошибка загрузки дня отображается отдельно от уже доступной медиатеки.
- Большой день по-прежнему загружается одним server response.
- Scrollbar navigation и viewer prefetch (`ViewerMediaIndex`, ADR 0001) используют ту же slot coordinate system.

## Открытые вопросы

- Нужна ли отдельная стратегия для дней с тысячами элементов.
