package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CloudCatalogTest {
    private val library = MediaLibraryStore(computation = Dispatchers.Unconfined)

    @Test fun `refresh with only metadata changes preserves the timeline and updates only the changed file`() = runTest {
        val first = mediaItem(1, 10)
        val second = mediaItem(2, 10)
        fun snapshot(item: MediaItem) = timelineSnapshot(
            listOf(TimelineDay(10, 2)),
            mapOf(10 to listOf(first, item)),
            setOf(10),
        )
        library.refreshTimeline(snapshot(second))
        val before = library.state.value
        library.refreshTimeline(snapshot(second.copy(etag = "updated")))
        val after = library.state.value
        assertSame(before.timeline, after.timeline)
        assertSame(before.library.structure, after.library.structure)
        assertSame(first, after.library.findByRemoteFileId(1L))
        assertEquals(second, before.library.findByRemoteFileId(2L))
        assertEquals("updated", after.library.findByRemoteFileId(2L)?.etag)
    }

    @Test fun `late cache fills gaps without overwriting network photos or moving them back to a cached day`() = runTest {
        val cached = mediaItem(1, 10).copy(takenAtEpochSeconds = 864_003)
        val network = cached.copy(displayName = "live.jpg", etag = "live", isFavorite = true)
        val other = mediaItem(2, 10).copy(takenAtEpochSeconds = 864_002)
        val moved = mediaItem(3, 10).copy(takenAtEpochSeconds = 864_001)
        val source = Source()
        source.cached = timelineSnapshot(
            listOf(TimelineDay(10, 3)),
            mapOf(10 to listOf(cached, other, moved)),
            setOf(10),
        )
        source.cacheGate = CompletableDeferred()
        source.initialFailure = true
        workflow(source)
        runCurrent()
        val latest = moved.copy(dayId = 11, takenAtEpochSeconds = 950_401)
        library.observeAlbum(listOf(network, latest))
        source.cacheGate!!.complete(Unit)
        runCurrent()
        assertEquals(network, library.findByRemoteFileId(1))
        assertEquals(other, library.findByRemoteFileId(2))
        assertEquals(latest, library.findByRemoteFileId(3))
        assertEquals(listOf(11, 10), library.state.value.timeline!!.days.map { it.dayId })
        assertEquals(listOf(latest, network, other), library.current.timelineItems())
    }

    @Test fun `confirmed album addition retains only existing ids without replacing their metadata`() = runTest {
        val source = Source()
        val catalog = workflow(source)
        runCurrent()
        val original = requireNotNull(library.findByRemoteFileId(1L))
        assertEquals(setOf(1L), library.retainAlbumFiles(setOf(1L, 2L)))
        source.details = emptyList()
        catalog.refresh()
        runCurrent()
        assertSame(original, library.current.byId.values.single())
        assertEquals(setOf(1L), library.current.byFileId.keys)
    }

    @Test fun `album and upload references retain one authoritative file after its slot leaves`() = runTest {
        val source = Source()
        val catalog = workflow(source)
        runCurrent()
        val original = requireNotNull(library.findByRemoteFileId(1L))
        val album = mediaItem(2L, 10)
        library.observeAlbum(listOf(original.copy(displayName = "stale"), album))
        library.recordUpload("content://phone", 1L)
        val observed = library.state.value
        assertSame(original, observed.library.findByRemoteFileId(1L))
        assertEquals(listOf(1L), observed.timeline!!.fileIds)
        assertEquals(album, observed.library.findByRemoteFileId(2L))

        source.details = listOf(mediaItem(3L, 10))
        catalog.refresh()
        runCurrent()
        assertSame(original, library.current.findByRemoteFileId(1L))
        assertEquals(listOf(3L), library.state.value.timeline!!.fileIds)
        source.details = emptyList()
        catalog.refresh()
        runCurrent()
        assertEquals(setOf(1L, 2L), library.current.byFileId.keys)
        catalog.removeFiles(setOf(1L, 2L))
        assertTrue(library.current.byFileId.isEmpty())
    }

    @Test fun `upload leaves the server observation intact when the slot already exists`() = runTest {
        workflow(Source())
        runCurrent()
        val before = library.state.value
        val server = before.library.findByRemoteFileId(1L)!!
        val phone = server.copy(
            mediaId = MediaId("phone"),
            displayName = "local.jpg",
            etag = null,
            assetRef = MediaAssetRef.LocalContent("content://phone", null, 1),
        )
        library.replaceLocal(listOf(phone))
        library.recordUpload("content://phone", 1L)
        val after = library.state.value
        assertSame(before.timeline, after.timeline)
        assertSame(server, after.library.findByRemoteFileId(1L))
    }

    @Test fun `uploaded file stops being retained once Memories indexes it and can leave on external deletion`() = runTest {
        val phone = mediaItem(42L, 10).copy(
            mediaId = MediaId("phone"),
            etag = null,
            assetRef = MediaAssetRef.LocalContent("content://phone", 1, 1),
        )
        val indexed = mediaItem(42L, 10).copy(mediaId = MediaId("phone"), etag = "from-server")
        val source = Source()
        source.details = emptyList()
        val catalog = workflow(source)
        runCurrent()
        library.replaceLocal(listOf(phone))
        library.recordUpload("content://phone", 42L)
        assertEquals(42L, library.current.byId[MediaId("phone")]?.remoteFileId)

        // Before Memories indexes the file, a refresh keeps the pending upload copy.
        catalog.refresh()
        runCurrent()
        assertEquals(42L, library.current.byId[MediaId("phone")]?.remoteFileId)

        // Once Memories indexes the file, the server metadata replaces it and pending retention ends.
        source.details = listOf(indexed)
        catalog.refresh()
        runCurrent()
        assertEquals("from-server", library.findByRemoteFileId(42L)?.etag)

        // If the copy is later deleted outside the app, refresh drops the ghost cloud reference.
        source.details = emptyList()
        catalog.refresh()
        runCurrent()
        assertNull(library.findByRemoteFileId(42L))
        assertTrue(library.current.byId[MediaId("phone")]?.assetRef is MediaAssetRef.LocalContent)
    }

    @Test fun `refresh keeps the visible day while loading and on error until details replace it`() = runTest {
        val source = Source()
        val workflow = workflow(source)
        runCurrent()
        val original = library.current.timelineItems().single()
        source.blocked = CompletableDeferred()
        source.fail = true
        workflow.refresh()
        runCurrent()
        val pending = library.state.value
        assertEquals(setOf(10), pending.loadingDayIds)
        assertTrue(pending.timeline!!.loadedDayIds.isEmpty())
        assertSame(original, pending.library.timelineItems().single())
        source.blocked!!.complete(Unit)
        runCurrent()
        assertEquals(setOf(10), library.state.value.failedDayIds)
        assertSame(original, library.current.timelineItems().single())

        source.fail = false
        source.details = listOf(mediaItem(20, 10))
        workflow.refresh()
        runCurrent()
        assertEquals(listOf(20L), library.state.value.timeline!!.fileIds)
        source.details = emptyList()
        workflow.refresh()
        runCurrent()
        assertTrue(library.current.timelineItems().isEmpty())
    }

    @Test fun `day details take precedence as a whole over a concurrent album response`() = runTest {
        val original = mediaItem(1, 10).copy(etag = "v0")
        library.observeAlbum(listOf(original))
        val source = Source()
        source.blocked = CompletableDeferred()
        workflow(source)
        runCurrent()
        assertEquals(setOf(10), library.state.value.loadingDayIds)

        val album = original.copy(etag = "v1", isFavorite = true)
        library.observeAlbum(listOf(album))
        val day = original.copy(displayName = "new.jpg", etag = "v2")
        source.details = listOf(day)
        source.blocked!!.complete(Unit)
        runCurrent()
        assertEquals(day, library.findByRemoteFileId(1))
        assertEquals(listOf(day), library.current.timelineItems())
        library.observeAlbum(listOf(album))
        assertEquals(day, library.findByRemoteFileId(1))
    }

    @Test fun `partial index keeps older details only for incomplete days without duplicating moved files`() = runTest {
        val source = Source()
        val days = (10..13).map { TimelineDay(it, 2) }
        source.initialAnswers += {
            timelineSnapshot(days, days.associate { it.dayId to listOf(
                mediaItem(it.dayId.toLong(), it.dayId), mediaItem(it.dayId + 100L, it.dayId),
            ) }, (10..13).toSet())
        }
        val workflow = workflow(source)
        runCurrent()
        source.initialAnswers += {
            timelineSnapshot(
                listOf(TimelineDay(10, 1), TimelineDay(11, 3), TimelineDay(12, 1)),
                mapOf(10 to listOf(mediaItem(11, 10)), 11 to listOf(mediaItem(42, 11))),
                setOf(10),
            )
        }
        source.blocked = CompletableDeferred()
        workflow.refresh()
        runCurrent()
        val shown = library.state.value.timeline!!
        assertEquals(listOf(11L, 42L, 111L, 12L, 112L), shown.fileIds)
        assertEquals(setOf(10), shown.loadedDayIds)
        source.details = listOf(mediaItem(112, 11), mediaItem(12, 12))
        source.blocked!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(11L, 112L, 12L), library.state.value.timeline!!.fileIds)
    }

    @Test fun `failed day is retried by refresh and actual projection is published`() = runTest {
        val source = Source()
        source.fail = true
        val workflow = workflow(source)
        runCurrent()
        assertEquals(setOf(10), library.state.value.failedDayIds)
        source.fail = false
        workflow.refresh()
        runCurrent()
        assertEquals(2, source.requests.size)
        assertEquals(setOf(10), library.state.value.timeline!!.loadedDayIds)
        assertEquals(listOf(1L), library.state.value.timeline!!.fileIds)
        assertTrue(library.state.value.failedDayIds.isEmpty())
    }

    @Test fun `refresh cancels obsolete hydration before publishing new generation`() = runTest {
        val source = Source()
        val blocked = CompletableDeferred<Unit>()
        source.blocked = blocked
        val workflow = workflow(source)
        runCurrent()
        assertEquals(1, source.requests.size)
        source.blocked = null
        workflow.refresh()
        runCurrent()
        blocked.complete(Unit)
        runCurrent()
        assertEquals(setOf(10), library.state.value.timeline!!.loadedDayIds)
        assertEquals(1, library.current.timelineItems().size)
    }

    @Test fun `debounced viewport uses latest observation and continues across batches`() = runTest {
        val source = Source(days = (10..100).map { TimelineDay(it, 1) })
        val workflow = CloudCatalog(credentials(), source, backgroundScope, library, debounceMillis = DEBOUNCE)
        runCurrent()
        val initial = library.state.value.timeline!!.loadedDayIds
        // Lazy loading: the first screen is hydrated, the rest of the archive waits.
        assertTrue(initial.none { it in 76..100 })
        workflow.requestDays((78..100).toList(), debounced = true)
        advanceTimeBy(DEBOUNCE / 2)
        val before = source.requests.size
        workflow.requestDays((76..100).toList(), debounced = true)
        advanceTimeBy(DEBOUNCE - 1)
        runCurrent()
        assertEquals(before, source.requests.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(initial + (76..100).toSet(), library.state.value.timeline!!.loadedDayIds)
    }

    @Test fun `immediate viewport preempts pending debounced request for the same days`() = runTest {
        val source = Source(days = (10..40).map { TimelineDay(it, 1) })
        val workflow = CloudCatalog(credentials(), source, backgroundScope, library, debounceMillis = DEBOUNCE)
        runCurrent()

        workflow.requestDays(listOf(38), debounced = true)
        advanceTimeBy(DEBOUNCE / 2)
        runCurrent()
        assertFalse(38 in library.state.value.timeline!!.loadedDayIds)

        workflow.requestDays(listOf(38), debounced = false)
        runCurrent()
        assertTrue(38 in library.state.value.timeline!!.loadedDayIds)
    }

    @Test fun `new immediate viewport cancels obsolete hydration`() = runTest {
        val source = Source(days = (10..40).map { TimelineDay(it, 1) })
        val obsolete = CompletableDeferred<Unit>()
        source.blocked = obsolete
        val workflow = workflow(source)
        runCurrent()
        assertEquals(listOf((10..13).toList()), source.requests)

        source.blocked = null
        workflow.requestDays(listOf(20))
        runCurrent()

        assertEquals(listOf((10..13).toList(), listOf(20)), source.requests)
        assertEquals(setOf(20), library.state.value.timeline!!.loadedDayIds)
        obsolete.complete(Unit)
    }

    @Test fun `late response from obsolete hydration is ignored`() = runTest {
        val source = Source(days = (10..40).map { TimelineDay(it, 1) })
        val obsolete = CompletableDeferred<Unit>()
        source.blocked = obsolete
        source.ignoreCancellation = true
        val workflow = workflow(source)
        runCurrent()
        assertEquals(listOf((10..13).toList()), source.requests)

        source.blocked = null
        workflow.requestDays(listOf(20))
        runCurrent()
        assertEquals(listOf((10..13).toList(), listOf(20)), source.requests)
        assertEquals(setOf(20), library.state.value.timeline!!.loadedDayIds)

        obsolete.complete(Unit)
        runCurrent()
        assertEquals(setOf(20), library.state.value.timeline!!.loadedDayIds)
        assertEquals(listOf(11L), library.state.value.timeline!!.fileIds)
    }

    @Test fun `initial hydration expands viewport and excludes failed days on subsequent observations`() = runTest {
        val source = Source(days = (10..100).map { TimelineDay(it, 1) })
        source.fail = true
        val workflow = workflow(source)
        runCurrent()
        // The first screen of the timeline is requested in several smaller batches.
        val failed = library.state.value.failedDayIds
        assertEquals((10 until 10 + failed.size).toSet(), failed)
        assertTrue(failed.size > 1 && source.requests.all { it.size < failed.size })
        assertTrue(failed.size < source.days.size)
        val count = source.requests.size
        workflow.requestDays(failed.toList())
        runCurrent()
        assertEquals(count, source.requests.size)
    }

    @Test fun `immediate dispatcher does not leave refresh marked active before hydration`() = runTest {
        val source = Source()
        val immediate = UnconfinedTestDispatcher(testScheduler)
        val scope = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + immediate)
        val workflow = CloudCatalog(credentials(), source, scope, library)
        runCurrent()
        assertEquals(setOf(10), library.state.value.timeline!!.loadedDayIds)
    }

    @Test fun `ending session scope cancels pending hydration without publishing errors`() = runTest {
        val source = Source()
        val gate = CompletableDeferred<Unit>()
        source.blocked = gate
        val job = kotlinx.coroutines.Job(backgroundScope.coroutineContext[kotlinx.coroutines.Job])
        val scope = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + job)
        val workflow = CloudCatalog(credentials(), source, scope, library)
        runCurrent()
        assertEquals(setOf(10), library.state.value.loadingDayIds)
        val before = library.state.value
        job.cancel()
        gate.complete(Unit)
        runCurrent()
        assertEquals(before, library.state.value)
    }

    @Test fun `offline start shows the cached timeline and the server replaces it once reachable`() = runTest {
        val source = Source()
        source.cached = timelineSnapshot(
            listOf(TimelineDay(10, 1)),
            itemsByDay = mapOf(10 to listOf(mediaItem(7, 10))),
            loadedDayIds = setOf(10),
        )
        source.initialFailure = true
        val workflow = workflow(source)
        runCurrent()

        assertEquals(listOf(7L), library.state.value.timeline!!.fileIds)
        assertEquals(source.cached!!.items, library.current.timelineItems())
        // Days the cache already holds are not requested again.
        workflow.requestDays(listOf(10))
        runCurrent()
        assertEquals(emptyList<List<Int>>(), source.requests)

        source.initialFailure = false
        workflow.refresh()
        runCurrent()

        assertEquals(listOf(1L), library.state.value.timeline!!.fileIds)
    }

    @Test fun `failed refresh keeps the timeline already shown`() = runTest {
        val source = Source()
        val workflow = workflow(source)
        runCurrent()
        val shown = library.state.value.timeline!!
        assertEquals(listOf(1L), shown.fileIds)

        source.initialFailure = true
        workflow.refresh()
        runCurrent()

        assertEquals(shown, library.state.value.timeline)
        assertEquals("the cache is read only for an empty screen", 1, source.cacheReads)
    }

    @Test fun `an older load that answers late does not replace a newer one`() = runTest {
        val source = Source(days = listOf(TimelineDay(20, 1)))
        val late = CompletableDeferred<Unit>()
        // The first load ignores cancellation, as a request already on the wire may.
        source.initialAnswers += {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { late.await() }
            timelineSnapshot(listOf(TimelineDay(10, 1)))
        }
        val workflow = workflow(source)
        runCurrent()

        workflow.refresh()
        runCurrent()
        late.complete(Unit)
        runCurrent()

        assertEquals(listOf(20), library.state.value.timeline!!.days.map { it.dayId })
        assertEquals(listOf(listOf(20)), source.requests)
    }

    @Test fun `deleting an album photo during startup cannot restore it from an old cache`() = runTest {
        val photo = mediaItem(1, 10).copy(takenAtEpochSeconds = 864_001)
        val source = Source()
        source.cacheGate = CompletableDeferred()
        source.cached = timelineSnapshot(listOf(TimelineDay(10, 1)), mapOf(10 to listOf(photo)), setOf(10))
        source.initialFailure = true
        val catalog = workflow(source)
        runCurrent()
        library.observeAlbum(listOf(photo))
        catalog.removeFiles(setOf(1L))
        source.cacheGate!!.complete(Unit)
        runCurrent()
        assertNull(library.findByRemoteFileId(1))
        assertTrue(library.current.timeline.isEmpty())
    }

    @Test fun `deletion invalidates an older response even when the next refresh fails`() = runTest {
        val source = Source()
        val original = timelineSnapshot(
            listOf(TimelineDay(10, 2), TimelineDay(9, 3)),
            mapOf(10 to listOf(mediaItem(1, 10), mediaItem(2, 10))),
            setOf(10),
        )
        val late = CompletableDeferred<Unit>()
        source.initialAnswers += { original }
        source.initialAnswers += {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { late.await() }
            original
        }
        source.fail = true
        val workflow = workflow(source)
        runCurrent()
        workflow.refresh()
        runCurrent()
        source.initialFailure = true
        workflow.removeFiles(setOf(1L, 999L))
        late.complete(Unit)
        runCurrent()
        val after = requireNotNull(library.state.value.timeline)
        assertEquals(listOf(2L), after.fileIds)
        assertEquals(listOf(TimelineDay(10, 1), TimelineDay(9, 3)), after.days)
        assertEquals(4, after.days.sumOf { it.count })
        assertEquals(setOf(2L), library.current.byFileId.keys)
    }

    @Test fun `init and commands from background threads stay confined to the catalog scope dispatcher`() {
        val ownerThread = Executors.newSingleThreadExecutor()
        val callerThread = Executors.newSingleThreadExecutor()
        try {
            val dispatcher = ownerThread.asCoroutineDispatcher()
            val ownerThreadId = ownerThread.submit<Long> { Thread.currentThread().id }.get()
            val observedThreads = CopyOnWriteArrayList<Long>()
            val catalogScope = CoroutineScope(SupervisorJob() + dispatcher)
            val source = object : RemoteTimelineSource {
                override suspend fun loadCachedTimeline(credentials: AccountCredentials): TimelineSnapshot? {
                    observedThreads += Thread.currentThread().id
                    return null
                }
                override suspend fun loadInitialTimeline(credentials: AccountCredentials): TimelineSnapshot {
                    observedThreads += Thread.currentThread().id
                    return timelineSnapshot(listOf(TimelineDay(10, 1)))
                }
                override suspend fun loadTimelineDays(credentials: AccountCredentials, dayIds: List<Int>): List<MediaItem> {
                    observedThreads += Thread.currentThread().id
                    return dayIds.map { mediaItem(1L, it) }
                }
            }
            try {
                // Construct and drive CloudCatalog from a different thread than catalogScope's dispatcher.
                val catalog = callerThread.submit<CloudCatalog> {
                    CloudCatalog(credentials(), source, catalogScope, library)
                }.get()
                runBlocking {
                    withTimeout(5_000) {
                        while (library.state.value.timeline?.loadedDayIds != setOf(10)) {
                            delay(10)
                        }
                    }
                    withContext(Dispatchers.Default) {
                        catalog.refresh()
                        catalog.requestDays(listOf(10))
                        catalog.removeFiles(setOf(1L))
                    }
                    withTimeout(5_000) {
                        while (observedThreads.size < 4) delay(10)
                    }
                }
                assertTrue(observedThreads.isNotEmpty())
                assertTrue("All catalog work must stay on scope thread", observedThreads.all { it == ownerThreadId })
            } finally {
                runBlocking {
                    catalogScope.coroutineContext[Job]!!.cancelAndJoin()
                }
            }
        } finally {
            ownerThread.shutdownNow()
            callerThread.shutdownNow()
        }
    }

    private fun TestScope.workflow(source: Source) =
        CloudCatalog(credentials(), source, backgroundScope, library)

    private inner class Source(val days: List<TimelineDay> = listOf(TimelineDay(10, 1))) : RemoteTimelineSource {
        var initialFailure = false
        var fail = false
        var blocked: CompletableDeferred<Unit>? = null
        var ignoreCancellation = false
        var cached: TimelineSnapshot? = null
        var cacheReads = 0
        var cacheGate: CompletableDeferred<Unit>? = null

        /** Answers of the timeline structure, one per load; [days] once they run out. */
        val initialAnswers = ArrayDeque<suspend () -> TimelineSnapshot>()
        var details: List<MediaItem>? = null
        val requests = mutableListOf<List<Int>>()
        override suspend fun loadCachedTimeline(credentials: AccountCredentials): TimelineSnapshot? {
            cacheReads++
            cacheGate?.await()
            return cached
        }
        override suspend fun loadInitialTimeline(credentials: AccountCredentials): TimelineSnapshot {
            if (initialFailure) error("offline")
            return initialAnswers.removeFirstOrNull()?.invoke() ?: timelineSnapshot(days)
        }
        override suspend fun loadTimelineDays(credentials: AccountCredentials, dayIds: List<Int>): List<MediaItem> {
            requests += dayIds
            val gate = blocked
            if (ignoreCancellation) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    gate?.await()
                }
            } else {
                gate?.await()
            }
            if (fail) error("transient")
            return details ?: dayIds.map { mediaItem((it - 9).toLong(), it) }
        }
    }
    private fun timelineSnapshot(
        days: List<TimelineDay>,
        itemsByDay: Map<Int, List<MediaItem>> = emptyMap(),
        loadedDayIds: Set<Int> = emptySet(),
    ): TimelineSnapshot {
        val mediaItems = itemsByDay.values.flatten()
        return TimelineSnapshotAssembler.assemble(
            config = MemoriesConfig(
                version = "11.1.4",
                timelinePath = "/Photos",
                albumsEnabled = false,
                recognizeEnabled = false,
                faceRecognitionEnabled = false,
                previewGeneratorEnabled = false,
                stackRawFiles = false,
                dedupIdentical = false,
            ),
            days = days,
            mediaItems = mediaItems,
            loadedDayIds = loadedDayIds,
        )
    }

    private fun mediaItem(fileId: Long, dayId: Int): MediaItem {
        return MediaItem(
            mediaId = MediaId("remote-$fileId"),
            dayId = dayId,
            displayName = "file-$fileId",
            mimeType = "image/jpeg",
            width = 512,
            height = 512,
            etag = "etag-$fileId",
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = null,
            isVideo = false,
            videoDurationSeconds = null,
            isFavorite = false,
            isHidden = false,
            assetRef = MediaAssetRef.MemoriesFile(photoFileId = fileId),
        )
    }

    private fun credentials(): AccountCredentials {
        return AccountCredentials(
            serverUrl = "https://cloud.example.com",
            loginName = "user",
            appPassword = "secret",
            userId = "user",
        )
    }

    private companion object {
        const val DEBOUNCE = 1_000L
    }
}
