package com.syrok0010.nextgallery.feature.timeline

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TimelineWorkflowTest {
    @Test fun `refresh keeps the visible day while loading and on error until details replace it`() = runTest {
        val source = Source()
        val workflow = workflow(source)
        runCurrent()
        val original = workflow.state.value.snapshot!!.items.single()
        source.blocked = CompletableDeferred()
        source.fail = true
        workflow.refresh()
        runCurrent()
        val pending = workflow.state.value
        assertEquals(setOf(10), pending.loadingDayIds)
        assertTrue(pending.snapshot!!.loadedDayIds.isEmpty())
        assertSame(original, pending.snapshot.items.single())
        source.blocked!!.complete(Unit)
        runCurrent()
        assertEquals(setOf(10), workflow.state.value.failedDayIds)
        assertSame(original, workflow.state.value.snapshot!!.items.single())

        source.fail = false
        source.details = listOf(mediaItem(20, 10))
        workflow.refresh()
        runCurrent()
        assertEquals(listOf(20L), workflow.state.value.snapshot!!.items.map { it.remoteFileId })
        source.details = emptyList()
        workflow.refresh()
        runCurrent()
        assertTrue(workflow.state.value.snapshot!!.items.isEmpty())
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
        val shown = workflow.state.value.snapshot!!
        assertEquals(listOf(11L, 42L, 111L, 12L, 112L), shown.items.map { it.remoteFileId })
        assertEquals(setOf(10), shown.loadedDayIds)
        source.details = listOf(mediaItem(112, 11), mediaItem(12, 12))
        source.blocked!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(11L, 112L, 12L), workflow.state.value.snapshot!!.items.map { it.remoteFileId })
    }

    @Test fun `failed day is retried by refresh and actual projection is published`() = runTest {
        val source = Source()
        source.fail = true
        val workflow = workflow(source)
        runCurrent()
        assertEquals(setOf(10), workflow.state.value.failedDayIds)
        source.fail = false
        workflow.refresh()
        runCurrent()
        assertEquals(2, source.requests.size)
        assertEquals(setOf(10), workflow.state.value.snapshot!!.loadedDayIds)
        assertEquals(listOf(1L), workflow.state.value.snapshot!!.items.map { it.remoteFileId })
        assertTrue(workflow.state.value.failedDayIds.isEmpty())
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
        assertEquals(setOf(10), workflow.state.value.snapshot!!.loadedDayIds)
        assertEquals(1, workflow.state.value.snapshot!!.items.size)
    }

    @Test fun `debounced viewport uses latest observation and continues across batches`() = runTest {
        val source = Source(days = (10..100).map { TimelineDay(it, 1) })
        val workflow = TimelineWorkflow(credentials(), source, backgroundScope, debounceMillis = DEBOUNCE)
        runCurrent()
        val initial = workflow.state.value.snapshot!!.loadedDayIds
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
        assertEquals(initial + (76..100).toSet(), workflow.state.value.snapshot!!.loadedDayIds)
    }

    @Test fun `immediate viewport preempts pending debounced request for the same days`() = runTest {
        val source = Source(days = (10..40).map { TimelineDay(it, 1) })
        val workflow = TimelineWorkflow(credentials(), source, backgroundScope, debounceMillis = DEBOUNCE)
        runCurrent()

        workflow.requestDays(listOf(38), debounced = true)
        advanceTimeBy(DEBOUNCE / 2)
        runCurrent()
        assertFalse(38 in workflow.state.value.snapshot!!.loadedDayIds)

        workflow.requestDays(listOf(38), debounced = false)
        runCurrent()
        assertTrue(38 in workflow.state.value.snapshot!!.loadedDayIds)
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
        assertEquals(setOf(20), workflow.state.value.snapshot!!.loadedDayIds)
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
        assertEquals(setOf(20), workflow.state.value.snapshot!!.loadedDayIds)

        obsolete.complete(Unit)
        runCurrent()
        assertEquals(setOf(20), workflow.state.value.snapshot!!.loadedDayIds)
        assertEquals(listOf(11L), workflow.state.value.snapshot!!.items.map { it.remoteFileId })
    }

    @Test fun `initial hydration expands viewport and excludes failed days on subsequent observations`() = runTest {
        val source = Source(days = (10..100).map { TimelineDay(it, 1) })
        source.fail = true
        val workflow = workflow(source)
        runCurrent()
        // The first screen of the timeline is requested in several smaller batches.
        val failed = workflow.state.value.failedDayIds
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
        val workflow = TimelineWorkflow(credentials(), source, scope)
        runCurrent()
        assertEquals(setOf(10), workflow.state.value.snapshot!!.loadedDayIds)
    }

    @Test fun `ending session scope cancels pending hydration without publishing errors`() = runTest {
        val source = Source()
        val gate = CompletableDeferred<Unit>()
        source.blocked = gate
        val job = kotlinx.coroutines.Job(backgroundScope.coroutineContext[kotlinx.coroutines.Job])
        val scope = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + job)
        val workflow = TimelineWorkflow(credentials(), source, scope)
        runCurrent()
        assertEquals(setOf(10), workflow.state.value.loadingDayIds)
        val before = workflow.state.value
        job.cancel()
        gate.complete(Unit)
        runCurrent()
        assertEquals(before, workflow.state.value)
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

        assertEquals(source.cached, workflow.state.value.snapshot)
        // Days the cache already holds are not requested again.
        workflow.requestDays(listOf(10))
        runCurrent()
        assertEquals(emptyList<List<Int>>(), source.requests)

        source.initialFailure = false
        workflow.refresh()
        runCurrent()

        assertEquals(listOf(1L), workflow.state.value.snapshot!!.items.map { it.remoteFileId })
    }

    @Test fun `failed refresh keeps the timeline already shown`() = runTest {
        val source = Source()
        val workflow = workflow(source)
        runCurrent()
        val shown = workflow.state.value.snapshot!!
        assertEquals(listOf(1L), shown.items.map { it.remoteFileId })

        source.initialFailure = true
        workflow.refresh()
        runCurrent()

        assertEquals(shown, workflow.state.value.snapshot)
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

        assertEquals(listOf(20), workflow.state.value.snapshot!!.days.map { it.dayId })
        assertEquals(listOf(listOf(20)), source.requests)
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
        val after = requireNotNull(workflow.state.value.snapshot)
        assertEquals(listOf(2L), after.items.map { it.remoteFileId })
        assertEquals(listOf(TimelineDay(10, 1), TimelineDay(9, 3)), after.days)
        assertEquals(4, after.totalMediaCountHint)
        assertEquals(3, after.slots.count { it.mediaItem == null })
    }

    @Test fun `a late refresh cannot undo a confirmed favorite`() = runTest {
        val source = Source()
        val late = CompletableDeferred<Unit>()
        val original = timelineSnapshot(source.days, mapOf(10 to listOf(mediaItem(1, 10))), setOf(10))
        source.initialAnswers += { original }
        source.initialAnswers += {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { late.await() }
            original
        }
        val workflow = workflow(source)
        runCurrent()
        workflow.refresh()
        runCurrent()
        source.initialFailure = true
        workflow.updateFavorites(setOf(1L), true)
        late.complete(Unit)
        runCurrent()
        assertEquals(true, workflow.state.value.snapshot?.items?.single()?.isFavorite)
    }

    private fun TestScope.workflow(source: Source) =
        TimelineWorkflow(credentials(), source, backgroundScope)

    private inner class Source(val days: List<TimelineDay> = listOf(TimelineDay(10, 1))) : RemoteTimelineSource {
        var initialFailure = false
        var fail = false
        var blocked: CompletableDeferred<Unit>? = null
        var ignoreCancellation = false
        var cached: TimelineSnapshot? = null
        var cacheReads = 0

        /** Answers of the timeline structure, one per load; [days] once they run out. */
        val initialAnswers = ArrayDeque<suspend () -> TimelineSnapshot>()
        var details: List<MediaItem>? = null
        val requests = mutableListOf<List<Int>>()
        override suspend fun loadCachedTimeline(credentials: AccountCredentials): TimelineSnapshot? {
            cacheReads++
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
