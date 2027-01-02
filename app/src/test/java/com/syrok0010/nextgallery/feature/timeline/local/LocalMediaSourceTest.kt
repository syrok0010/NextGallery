package com.syrok0010.nextgallery.feature.library.local

import app.cash.turbine.test
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaIdentityResolution
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.feature.library.projectMediaLibrary
import com.syrok0010.nextgallery.feature.timeline.remote.InMemoryMediaIdentityRegistry
import java.time.Instant
import java.time.LocalDate
import java.util.TimeZone
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMediaSourceTest {
    @Test
    fun `all timestamp origins keep their instant and local day before and after cloud merge`() = runBlocking {
        val previous = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Moscow"))
        try {
            val epoch = Instant.parse("2026-11-07T22:02:00Z").epochSecond
            val rows = listOf(
                metadata("content://images/taken", taken = epoch * 1_000),
                metadata("content://images/modified", modified = epoch),
                metadata("content://images/added", added = epoch),
                metadata("content://video/modified", modified = epoch, video = true),
            )
            val source = LocalMediaSource(
                reader = LocalMediaReader { flowOf(LocalMediaBatch(rows, LocalMediaIndexProgress(4, 4))) },
                projectionStore = InMemoryLocalMediaProjectionStore(),
                identityRegistry = InMemoryMediaIdentityRegistry(),
                changeObserver = LocalMediaChangeObserver { emptyFlow() },
            )
            val items = source.updates().take(2).toList().last().items
            assertEquals(4, items.size)
            items.forEach { item ->
                assertEquals(epoch, item.takenAtEpochSeconds)
                assertEquals(LocalDate.parse("2026-11-08"), item.day)
            }
            val local = items.single { it.displayName == "taken" }
            val cloud = local.copy(assetRef = MediaAssetRef.MemoriesFile(42))
            val merged = projectMediaLibrary(listOf(local), listOf(cloud)).timelineItems().single()
            assertEquals(local.mediaId, merged.mediaId)
            assertEquals(local.day, merged.day)
            assertEquals(epoch, merged.takenAtEpochSeconds)
            assertTrue(merged.assetRef is MediaAssetRef.LocalFirst)
        } finally {
            TimeZone.setDefault(previous)
        }
    }

    @Test
    fun `cached projection is published before fresh MediaStore batches`() = runBlocking {
        val cached = localItem("content://images/cached", 100)
        val store = InMemoryLocalMediaProjectionStore(listOf(cached))
        val source = LocalMediaSource(
            reader = LocalMediaReader { batchSize ->
                assertEquals(2, batchSize)
                flowOf(
                    LocalMediaBatch(
                        metadata = listOf(
                            metadata("content://images/3", taken = 300_000),
                            metadata("content://video/2", modified = 250, video = true),
                        ),
                        progress = LocalMediaIndexProgress(indexedCount = 2, totalCount = 3),
                    ),
                    LocalMediaBatch(
                        metadata = listOf(metadata("content://images/1", added = 175)),
                        progress = LocalMediaIndexProgress(indexedCount = 3, totalCount = 3),
                    ),
                )
            },
            projectionStore = store,
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
            batchSize = 2,
            publicationInterval = Duration.INFINITE,
        )

        val states = source.updates(emptyFlow()).take(3).toList()

        assertEquals(listOf(cached), states[0].items)
        assertNull(states[0].progress)
        assertEquals(
            listOf("content://images/cached"),
            states[1].items.map(MediaItem::localContentUri),
        )
        assertEquals(LocalMediaIndexProgress(indexedCount = 2, totalCount = 3), states[1].progress)
        assertEquals(
            listOf("content://images/3", "content://video/2", "content://images/1"),
            states[2].items.map(MediaItem::localContentUri),
        )
        assertNull(states[2].progress)
        assertEquals(LocalMediaIndexProgress(3, 3), states[2].processed)
        assertEquals(states[2].items, store.items)
    }

    @Test
    fun `mapping uses taken modified added date priority and drops unusable rows`() = runBlocking {
        val store = InMemoryLocalMediaProjectionStore()
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                flowOf(
                    LocalMediaBatch(
                        metadata = listOf(
                            metadata("content://images/1", taken = 300_000, modified = 200, added = 100),
                            metadata("content://video/2", modified = 250, added = 150, video = true),
                            metadata("content://images/3", added = 175),
                            metadata("content://images/no-date"),
                        ),
                        progress = LocalMediaIndexProgress(indexedCount = 4, totalCount = 4),
                    ),
                )
            },
            projectionStore = store,
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
        )

        val finalState = source.updates(emptyFlow()).take(2).toList().last()

        assertEquals(LocalMediaIndexProgress(4, 4), finalState.processed)
        assertEquals(listOf(300L, 250L, 175L), finalState.items.map { it.takenAtEpochSeconds })
        assertEquals("fc04c0511168c77b574e1114c979c5b8", finalState.items[0].auid)
        assertEquals("93f49276c1fbb6e6f65519f19343f9ea", finalState.items[0].buid)
        assertEquals(listOf(false, true, false), finalState.items.map { it.isVideo })
        assertEquals(2L, finalState.items[1].videoDurationSeconds)
        assertEquals(
            MediaAssetRef.LocalContent(
                contentUri = "content://video/2",
                modifiedAtEpochSeconds = 250,
                sizeBytes = 1_000,
            ),
            finalState.items[1].assetRef,
        )
    }

    @Test
    fun `resolved capture time does not replace raw DATE_TAKEN in AUID`() = runBlocking {
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                flowOf(
                    LocalMediaBatch(
                        metadata = listOf(
                            metadata(
                                uri = "content://images/1",
                                taken = 1_000,
                                captureEpochSeconds = 200,
                            ),
                        ),
                        progress = LocalMediaIndexProgress(indexedCount = 1, totalCount = 1),
                    ),
                )
            },
            projectionStore = InMemoryLocalMediaProjectionStore(),
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
        )

        val item = source.updates(emptyFlow()).take(2).toList().last().items.single()

        assertEquals(200L, item.takenAtEpochSeconds)
        assertEquals("33d6548e48d4318ceb0e3916a79afc84", item.auid)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `burst of MediaStore changes publishes one reconciled projection after debounce`() = runTest {
        val changes = Channel<Unit>(Channel.UNLIMITED)
        var scanNumber = 0
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                scanNumber += 1
                flowOf(
                    LocalMediaBatch(
                        metadata = listOf(metadata("content://images/scan-$scanNumber", taken = scanNumber * 1_000L)),
                        progress = LocalMediaIndexProgress(indexedCount = 1, totalCount = 1),
                    ),
                )
            },
            projectionStore = InMemoryLocalMediaProjectionStore(),
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver(changes::receiveAsFlow),
            computationDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            changeDebounce = DEBOUNCE,
        )
        source.updates(emptyFlow()).test {
            assertTrue(awaitItem().items.isEmpty()) // Cached projection.
            assertEquals("scan-1", awaitItem().items.single().displayName)

            // Each change comes before the previous one's quiet period ends.
            repeat(3) {
                changes.send(Unit)
                advanceTimeBy(DEBOUNCE / 2)
            }
            runCurrent()
            assertEquals(1, scanNumber)
            expectNoEvents()
            advanceTimeBy(DEBOUNCE)
            runCurrent()

            assertEquals(2, scanNumber)
            assertEquals("scan-2", awaitItem().items.single().displayName)
            expectNoEvents()
            // test cancels the ongoing observer subscription when this block ends.
        }
    }

    @Test
    fun `unchanged 20000 item rescan keeps one published list across 100 batches`() = runBlocking {
        var rows = List(20_000) { metadata("content://images/$it", taken = (it + 1) * 1_000L) }
        val store = InMemoryLocalMediaProjectionStore()
        val registry = CountingMediaIdentityRegistry()
        fun source() = LocalMediaSource(
            reader = LocalMediaReader {
                flow {
                    rows.chunked(200).forEachIndexed { index, batch ->
                        emit(LocalMediaBatch(batch, LocalMediaIndexProgress((index + 1) * 200, rows.size)))
                    }
                }
            },
            projectionStore = store,
            identityRegistry = registry,
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
            publicationInterval = Duration.INFINITE,
        )
        val cold = source().updates(emptyFlow()).take(101).toList()
        assertTrue(cold.dropLast(1).all { it.items.isEmpty() })
        assertEquals(20_000, cold.last().items.size)
        val warm = source().updates(emptyFlow()).take(101).toList()
        warm.forEach { assertSame(warm.first().items, it.items) }
        assertNull(warm.last().progress)
        assertEquals(20_000, registry.resolvedCandidateCount)
        rows = rows.dropLast(1) + rows.last().copy(displayName = "renamed.jpg")
        val changed = source().updates(emptyFlow()).take(101).toList()
        assertEquals(20_001, registry.resolvedCandidateCount)
        assertTrue(changed.last().items.any { it.displayName == "renamed.jpg" })
    }

    @Test
    fun `incomplete scan preserves cached rows and does not reconcile deletions`() = runBlocking {
        val cached = localItem("content://images/cached", 100)
        val store = InMemoryLocalMediaProjectionStore(listOf(cached))
        val source = LocalMediaSource(
            reader = LocalMediaReader { emptyFlow() },
            projectionStore = store,
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
        )
        val updates = source.updates(emptyFlow()).take(2).toList()
        assertTrue(updates.last().failure)
        assertEquals(listOf(cached), store.items)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `failed scan recovers on next observer trigger in the same subscription`() = runTest {
        val changes = Channel<Unit>(Channel.UNLIMITED)
        var scans = 0
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                flow {
                    scans++
                    if (scans == 1) error("temporary read failure")
                    emit(LocalMediaBatch(listOf(metadata("content://images/recovered", taken = 1_000)),
                        LocalMediaIndexProgress(1, 1)))
                }
            },
            projectionStore = InMemoryLocalMediaProjectionStore(),
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver(changes::receiveAsFlow),
            computationDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            changeDebounce = 25.milliseconds,
        )
        source.updates(emptyFlow()).test {
            assertTrue(awaitItem().items.isEmpty()) // Cached projection.
            assertTrue(awaitItem().failure)
            changes.send(Unit)
            testScheduler.advanceTimeBy(26)
            testScheduler.runCurrent()
            assertEquals(2, scans)
            val recovered = awaitItem()
            assertTrue(!recovered.failure)
            assertEquals("recovered", recovered.items.single().displayName)
            expectNoEvents()
            // test cancels the ongoing observer subscription when this block ends.
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `access controls publication and regrant starts a new collection`() = runTest {
        var collections = 0
        val access = MutableStateFlow<LocalMediaPermissionMode?>(LocalMediaPermissionMode.Denied)
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                collections++
                flowOf(
                    LocalMediaBatch(
                        metadata = listOf(
                            metadata(
                                if (collections == 1) "content://images/1" else "content://images/2",
                                taken = collections * 1_000L,
                            ),
                        ),
                        progress = LocalMediaIndexProgress(1, 1),
                    ),
                )
            },
            projectionStore = InMemoryLocalMediaProjectionStore(),
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
            computationDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        val states = mutableListOf<LocalMediaIndexState>()
        backgroundScope.launch {
            source.updates(access = access).collect { states += it }
        }
        runCurrent()
        assertEquals(emptyList<MediaItem>(), states.last().items)

        access.value = LocalMediaPermissionMode.Full
        runCurrent()
        assertEquals(listOf("1"), states.last().items.map { it.displayName })

        access.value = LocalMediaPermissionMode.Denied
        runCurrent()
        assertEquals(emptyList<MediaItem>(), states.last().items)

        access.value = LocalMediaPermissionMode.Full
        runCurrent()
        assertEquals(listOf("2"), states.last().items.map { it.displayName })
        assertEquals(2, collections)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `reconcile requests are collected only while full access is active`() = runTest {
        val requests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var collections = 0
        val access = MutableStateFlow<LocalMediaPermissionMode?>(LocalMediaPermissionMode.Denied)
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                collections++
                flowOf(
                    LocalMediaBatch(
                        metadata = emptyList(),
                        progress = LocalMediaIndexProgress(0, 0),
                    ),
                )
            },
            projectionStore = InMemoryLocalMediaProjectionStore(),
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
            computationDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        backgroundScope.launch {
            source.updates(reconcileRequests = requests, access = access).collect { }
        }
        runCurrent()
        requests.tryEmit(Unit)
        runCurrent()
        assertEquals(0, collections)

        access.value = LocalMediaPermissionMode.Full
        runCurrent()
        assertEquals(1, collections)

        requests.tryEmit(Unit)
        runCurrent()
        assertEquals(2, collections)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `revoking access cancels observers and refresh subscriptions before regrant`() = runTest {
        val access = MutableStateFlow<LocalMediaPermissionMode?>(LocalMediaPermissionMode.Full)
        val requests = MutableSharedFlow<Unit>()
        var observers = 0
        var scans = 0
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                scans++
                flowOf(LocalMediaBatch(emptyList(), LocalMediaIndexProgress(0, 0)))
            },
            projectionStore = InMemoryLocalMediaProjectionStore(),
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver {
                flow {
                    observers++
                    try { kotlinx.coroutines.awaitCancellation() } finally { observers-- }
                }
            },
            computationDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        val job = backgroundScope.launch { source.updates(requests, access).collect {} }
        runCurrent()
        repeat(3) {
            assertEquals(1, observers)
            assertEquals(1, requests.subscriptionCount.value)
            access.value = LocalMediaPermissionMode.Denied
            runCurrent()
            assertEquals(0, observers)
            assertEquals(0, requests.subscriptionCount.value)
            val before = scans
            requests.emit(Unit)
            runCurrent()
            assertEquals(before, scans)
            access.value = LocalMediaPermissionMode.Full
            runCurrent()
        }
        job.cancelAndJoin()
        assertEquals(0, observers)
        assertEquals(0, requests.subscriptionCount.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `cache read failure does not terminate local updates and fresh scan recovers`() = runTest {
        val requests = MutableSharedFlow<Unit>()
        val store = InMemoryLocalMediaProjectionStore()
        var scans = 0
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                scans++
                flowOf(LocalMediaBatch(listOf(metadata("content://images/$scans", taken = 1000)), LocalMediaIndexProgress(1, 1)))
            },
            projectionStore = object : LocalMediaProjectionStore by store {
                override suspend fun loadLocalMediaProjection(): List<MediaItem> = error("cache unavailable")
            },
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
            computationDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        source.updates(requests).test {
            assertTrue(awaitItem().items.isEmpty()) // Cache failure falls back to an empty projection.
            assertEquals(listOf("1"), awaitItem().items.map { it.displayName })
            requests.emit(Unit)
            assertEquals(listOf("2"), awaitItem().items.map { it.displayName })
            runCurrent()
            expectNoEvents()
            // test cancels the ongoing refresh subscription when this block ends.
        }
    }

    @Test
    fun `retries scan automatically when MediaStore volumes change mid-scan`() = runBlocking {
        var attempts = 0
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                flow {
                    attempts += 1
                    if (attempts == 1) throw MediaStoreChangedDuringScanException()
                    emit(
                        LocalMediaBatch(
                            metadata = listOf(metadata("content://images/1", taken = 300_000)),
                            progress = LocalMediaIndexProgress(1, 1),
                        ),
                    )
                }
            },
            projectionStore = InMemoryLocalMediaProjectionStore(),
            identityRegistry = InMemoryMediaIdentityRegistry(),
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
        )

        val states = source.updates().take(2).toList()

        assertEquals(2, attempts)
        assertEquals(false, states.last().failure)
        assertEquals(listOf("content://images/1"), states.last().items.map(MediaItem::localContentUri))
    }

    @Test
    fun `conflicted local duplicate re-resolves once the first duplicate disappears`() = runBlocking {
        val requests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val first = metadata("content://images/1", taken = 300_000).copy(displayName = "dup.jpg")
        val second = metadata("content://images/2", taken = 300_000).copy(displayName = "dup.jpg")
        var currentRows = listOf(first, second)
        val identities = InMemoryMediaIdentityRegistry()
        val store = InMemoryLocalMediaProjectionStore()
        val source = LocalMediaSource(
            reader = LocalMediaReader {
                flowOf(
                    LocalMediaBatch(
                        metadata = currentRows,
                        progress = LocalMediaIndexProgress(currentRows.size, currentRows.size),
                    ),
                )
            },
            projectionStore = store,
            identityRegistry = identities,
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
        )
        source.updates(reconcileRequests = requests).test {
            awaitItem() // Initial cached state.
            val initial = awaitItem().items
            assertEquals(2, initial.size)
            val secondId = initial.single { it.localContentUri() == second.contentUri }.mediaId

            // Remove the first duplicate and rescan: the second duplicate had unchanged metadata,
            // so it must still re-resolve and claim the alias now that the conflict cleared.
            identities.forget(listOf(MediaSourceIdentity.Local(first.contentUri)))
            currentRows = listOf(second)
            requests.tryEmit(Unit)
            val afterRemoval = awaitItem().items
            assertEquals(listOf(second.contentUri), afterRemoval.map(MediaItem::localContentUri))

            val remote = MediaSourceIdentity.Remote(99)
            val resolved = identities.resolve(
                listOf(
                    com.syrok0010.nextgallery.core.media.mediaIdentityCandidate(
                        remote,
                        afterRemoval.single().auid,
                        afterRemoval.single().buid,
                    ),
                ),
            )
            assertEquals(secondId, resolved.mediaIds.getValue(remote))
            cancelAndIgnoreRemainingEvents()
        }
    }

    private class InMemoryLocalMediaProjectionStore(
        initialItems: List<MediaItem> = emptyList(),
    ) : LocalMediaProjectionStore {
        var items = initialItems

        override suspend fun loadLocalMediaProjection(): List<MediaItem> = items

        override suspend fun saveLocalMediaBatch(items: List<MediaItem>) {
            val updates = items.associateBy(MediaItem::localContentUri)
            this.items = (this.items.filterNot { it.localContentUri() in updates } + items)
                .sortedByDescending { it.takenAtEpochSeconds }
        }

        override suspend fun removeLocalCopies(contentUris: Set<String>) {
            items = items.filterNot { it.localContentUri() in contentUris }
        }

        override suspend fun finishLocalMediaReconciliation(contentUris: Set<String>) {
            items = items.filter { it.localContentUri() in contentUris }
        }
    }

    private class CountingMediaIdentityRegistry : MediaIdentityRegistry {
        private val delegate = InMemoryMediaIdentityRegistry()
        var resolvedCandidateCount = 0

        override suspend fun resolve(candidates: List<MediaIdentityCandidate>): MediaIdentityResolution {
            resolvedCandidateCount += candidates.size
            return delegate.resolve(candidates)
        }

        override suspend fun forget(sources: Collection<MediaSourceIdentity>) {
            delegate.forget(sources)
        }

        override suspend fun link(
            existing: MediaSourceIdentity,
            linked: MediaSourceIdentity,
        ) = delegate.link(existing, linked)
    }

    private fun metadata(
        uri: String,
        taken: Long? = null,
        modified: Long? = null,
        added: Long? = null,
        video: Boolean = false,
        captureEpochSeconds: Long? = null,
    ) = LocalMediaMetadata(
        contentUri = uri,
        displayName = uri.substringAfterLast('/'),
        mimeType = if (video) "video/mp4" else "image/jpeg",
        width = 100,
        height = 200,
        sizeBytes = 1_000,
        dateTakenMillis = taken,
        captureEpochSeconds = captureEpochSeconds,
        dateModifiedSeconds = modified,
        dateAddedSeconds = added,
        durationMillis = if (video) 2_500 else null,
        isVideo = video,
    )

    private fun localItem(uri: String, timestamp: Long) = MediaItem(
        mediaId = MediaId("stable:$uri"),
        dayId = Math.floorDiv(timestamp, 86_400L).toInt(),
        displayName = uri.substringAfterLast('/'),
        mimeType = "image/jpeg",
        width = 100,
        height = 200,
        etag = null,
        livePhotoId = null,
        auid = null,
        buid = null,
        sharedBy = null,
        takenAtEpochSeconds = timestamp,
        isVideo = false,
        videoDurationSeconds = null,
        isFavorite = false,
        isHidden = false,
        assetRef = MediaAssetRef.LocalContent(uri, timestamp, 1),
    )

    private companion object {
        val DEBOUNCE = 1_000.milliseconds
    }
}

private fun MediaItem.localContentUri(): String =
    (assetRef as MediaAssetRef.LocalContent).contentUri
