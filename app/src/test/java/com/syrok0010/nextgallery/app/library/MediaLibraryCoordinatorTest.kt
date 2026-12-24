package com.syrok0010.nextgallery.app.library

import app.cash.turbine.test
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.mediaIdentityCandidate
import com.syrok0010.nextgallery.core.network.NextcloudFixture
import com.syrok0010.nextgallery.core.network.dav.PhotosAlbumsDavClient
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.session.CredentialsStore
import com.syrok0010.nextgallery.core.session.SessionStore
import com.syrok0010.nextgallery.feature.albums.AlbumContentsBatch
import com.syrok0010.nextgallery.feature.albums.AlbumLocation
import com.syrok0010.nextgallery.feature.albums.MemoriesAlbums
import com.syrok0010.nextgallery.feature.albums.albums
import com.syrok0010.nextgallery.feature.collection.toViewerSequence
import com.syrok0010.nextgallery.feature.deletion.CloudTrash
import com.syrok0010.nextgallery.feature.deletion.DeletionPreparation
import com.syrok0010.nextgallery.feature.deletion.DeletionScope
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.library.local.LocalMediaBatch
import com.syrok0010.nextgallery.feature.library.local.LocalMediaChangeObserver
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexProgress
import com.syrok0010.nextgallery.feature.library.local.LocalMediaMetadata
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.library.local.LocalMediaProjectionStore
import com.syrok0010.nextgallery.feature.library.local.LocalMediaReader
import com.syrok0010.nextgallery.feature.library.local.LocalMediaSource
import com.syrok0010.nextgallery.feature.timeline.CloudCatalog
import com.syrok0010.nextgallery.feature.timeline.MemoriesConfig
import com.syrok0010.nextgallery.feature.timeline.RemoteTimelineSource
import com.syrok0010.nextgallery.feature.timeline.TimelineDay
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshot
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshotAssembler
import com.syrok0010.nextgallery.feature.timeline.remote.InMemoryMediaIdentityRegistry
import com.syrok0010.nextgallery.feature.upload.UploadedCopiesFollowUp
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MediaLibraryCoordinatorTest {
    private val sessions = SessionStore(NoStoredCredentials)
    private val remote = Remote()
    private val reads = AtomicInteger()
    @Volatile private var localReadGate: CompletableDeferred<Unit>? = null

    @Volatile private var phoneFiles = listOf(phoneFile(PHONE_FILE))
    private val phoneIds = ArrayDeque(listOf(PHONE_FILE, LATER_PHONE_FILE))
    private val permissions =
        MutableStateFlow<LocalMediaPermissionMode?>(LocalMediaPermissionMode.Full)
    private val identities = InMemoryMediaIdentityRegistry { MediaId(phoneIds.removeFirst()) }
    private val index = MediaLibraryStore(identities.bindings)
    private val projection = InMemoryProjection()
    private lateinit var cloud: CloudCatalog
    private lateinit var coordinator: MediaLibraryCoordinator
    private fun createCoordinator() = MediaLibraryCoordinator(
        store = index,
        cloud = cloud,
        localMedia = LocalMediaSource(
            reader = LocalMediaReader {
                flow {
                    reads.incrementAndGet()
                    localReadGate?.await()
                    val files = phoneFiles
                    emit(LocalMediaBatch(files, LocalMediaIndexProgress(files.size, files.size)))
                }
            },
            projectionStore = projection,
            identityRegistry = identities,
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
        ),
        permissions = permissions,
        updateAlbums = {},
    )

    @Test fun indexAndTimelineReadTheSamePublicationEvenWhenOnlyTheAlbumChanges() = running {
        waitFor { shown() == setOf(PHONE_FILE, CLOUD_PHOTO) }
        index.changes.test {
            val before = awaitItem()
            val outside = cloudItem("cloud:8")
            index.observeAlbum(listOf(outside))
            val after = awaitItem()
            val publication = index.state.value
            assertTrue(after === publication.library)
            assertTrue(before.timeline === after.timeline)
            assertTrue(index.findByRemoteFileId(8L) === after.byId.getValue(outside.mediaId))
            val timeline = TimelineSnapshotProjection.project(publication.timeline, after)
            assertFalse(outside.mediaId in requireNotNull(timeline).slots.toViewerSequence())
        }
    }

    @Test fun signingInJoinsPhoneFilesAndTheAccountsCloud() =
        running {
            waitFor { shown() == setOf(PHONE_FILE, CLOUD_PHOTO) }
            assertEquals(shown(), index.current.byId.keys.map(MediaId::value).toSet())
        }

    @Test fun withoutPhoneAccessOnlyCloudPhotosAreShown() =
        running {
            permissions.value = LocalMediaPermissionMode.Denied
            waitFor { shown() == setOf(CLOUD_PHOTO) }

            permissions.value = LocalMediaPermissionMode.Full
            waitFor { shown() == setOf(PHONE_FILE, CLOUD_PHOTO) }
        }

    @Test fun refreshReloadsTheCloudAndRescansThePhone() =
        running {
            waitFor { shown() == setOf(PHONE_FILE, CLOUD_PHOTO) }

            phoneFiles = listOf(phoneFile(PHONE_FILE), phoneFile(LATER_PHONE_FILE))
            remote.photo = cloudItem(LATER_CLOUD_PHOTO)
            coordinator.refreshAll()

            waitFor { shown() == setOf(PHONE_FILE, LATER_PHONE_FILE, LATER_CLOUD_PHOTO) }
            assertEquals(shown(), index.current.byId.keys.map(MediaId::value).toSet())
        }

    @Test fun remoteDeletionSurvivesOfflineRefreshAndLocalPublication() = running {
        waitFor { shown() == setOf(PHONE_FILE, CLOUD_PHOTO) }
        remote.offline = true
        coordinator.removeRemoteCopies(setOf(1L))
        waitFor { shown() == setOf(PHONE_FILE) && remote.initialLoads.get() == 2 }
        assertEquals(1, reads.get())
        assertTrue(index.state.value.timeline!!.days.isEmpty())
        phoneFiles = phoneFiles + phoneFile(LATER_PHONE_FILE)
        coordinator.refreshLocal()
        waitFor { LATER_PHONE_FILE in shown() }
        assertEquals(setOf(PHONE_FILE, LATER_PHONE_FILE), shown())
        assertEquals(null, index.findByRemoteFileId(1L))
    }

    @Test fun albumObservationsEnrichLocalSlotsWithoutInsertingAlbumOnlyFiles() = running {
        waitFor { PHONE_FILE in shown() && CLOUD_PHOTO in shown() }
        val original = index.current.timelineItems().single { it.mediaId == MediaId(PHONE_FILE) }
        val matched = cloudItem("cloud:7").copy(mediaId = MediaId(PHONE_FILE))
        val outside = cloudItem("cloud:8")
        index.observeAlbum(listOf(matched, outside))
        waitFor { index.current.timelineItems().any { it.remoteFileId == 7L } }
        assertEquals(setOf(PHONE_FILE, CLOUD_PHOTO), shown())
        assertEquals(outside, index[outside.mediaId])
        val slot = index.current.timelineItems().single { it.mediaId == original.mediaId }
        assertEquals(original.dayId, slot.dayId)
        assertEquals(original.takenAtEpochSeconds, slot.takenAtEpochSeconds)
        assertEquals(index[original.mediaId]?.assetRef, slot.assetRef)
    }

    @Test fun albumOnlyDeletionAndLocalReindexCannotBringBackTheCloudCopy() = running {
        waitFor { PHONE_FILE in shown() && CLOUD_PHOTO in shown() }
        val matched = cloudItem("cloud:7").copy(mediaId = MediaId(PHONE_FILE))
        val outside = cloudItem("cloud:8")
        index.observeAlbum(listOf(matched, outside))
        waitFor { index[outside.mediaId] != null && index[matched.mediaId]?.remoteFileId == 7L }
        remote.offline = true
        coordinator.removeRemoteCopies(setOf(7L, 8L))
        waitFor { index[outside.mediaId] == null && index[matched.mediaId]?.remoteFileId == null }
        phoneFiles = phoneFiles + phoneFile(LATER_PHONE_FILE)
        coordinator.refreshLocal()
        waitFor { LATER_PHONE_FILE in shown() }
        assertEquals(null, index[outside.mediaId])
        assertTrue(index[matched.mediaId]?.assetRef is MediaAssetRef.LocalContent)
        assertEquals(null, index.current.timelineItems().single { it.mediaId == matched.mediaId }.remoteFileId)
    }

    @Test fun albumCopyGetsItsSlotOnlyFromMemoriesAndKeepsMetadataWhenDayLeavesTimeline() = running {
        waitFor { PHONE_FILE in shown() && CLOUD_PHOTO in shown() }
        val observed = cloudItem("cloud:8")
        val slots = index.current.timeline
        index.observeAlbum(listOf(observed))
        waitFor { index[observed.mediaId] == observed }
        assertTrue(slots === index.current.timeline)
        assertEquals(setOf(PHONE_FILE, CLOUD_PHOTO), shown())
        val indexed = observed.copy(displayName = "from-timeline.jpg")
        remote.photo = indexed
        coordinator.refreshRemote()
        waitFor { observed.mediaId.value in shown() }
        assertEquals(indexed, index[observed.mediaId])
        assertEquals(1, index.current.timelineItems().count { it.remoteFileId == 8L })
        index.observeAlbum(listOf(observed.copy(displayName = "older-album-page.jpg")))
        remote.photo = cloudItem(CLOUD_PHOTO)
        coordinator.refreshRemote()
        waitFor { CLOUD_PHOTO in shown() }
        assertEquals(indexed, index[observed.mediaId])
        assertEquals(setOf(PHONE_FILE, CLOUD_PHOTO), shown())
    }

    @Test fun uploadReceiptAddsCopyWithoutAddingSlotsOrReadingDevice() = running {
        waitFor { PHONE_FILE in shown() && CLOUD_PHOTO in shown() }
        val id = MediaId(PHONE_FILE)
        index.recordUpload(PHONE_FILE, 42L)
        waitFor { index.current.timelineItems().any { it.mediaId == id && it.remoteFileId == 42L } }
        assertEquals(42L, index[id]?.remoteFileId)
        assertEquals(setOf(PHONE_FILE, CLOUD_PHOTO), shown())
        assertEquals(1, reads.get())
        remote.offline = true
        coordinator.removeRemoteCopies(setOf(42L))
        waitFor { index.current.timelineItems().any { it.mediaId == id && it.remoteFileId == null } }
        assertTrue(index[id]?.assetRef is MediaAssetRef.LocalContent)
    }

    @Test fun phoneTrashRefreshesTimelineAndReleasesViewerWithoutObserver() =
        checkPhoneTrashRefresh(blockRescan = false)

    @Test fun successfulPhoneTrashMustLeaveTimelineAndViewerBeforeRescanCompletes() =
        checkPhoneTrashRefresh(blockRescan = true)

    @Test fun failedPhoneTrashKeepsTimelineAndViewerWhileRescanIsBlocked() =
        checkPhoneTrashRefresh(blockRescan = true, trashSucceeds = false)

    @Test fun phoneTrashKeepsCloudCopyAndViewerWhileRescanIsBlocked() =
        checkPhoneTrashRefresh(blockRescan = true, cloudCopyRemains = true)

    @Test fun completeRescanRetiresExclusionSoRestoredPhoneFileCanReturn() =
        checkPhoneTrashRefresh(blockRescan = true, verifyRestore = true)

    @Test fun restoreBeforeNextScanDoesNotHideTheSameUriForever() = running {
        waitFor { PHONE_FILE in shown() }
        coordinator.removeLocalCopies(setOf(PHONE_FILE))
        waitFor { PHONE_FILE !in shown() }
        // Android has already restored the row when the next scan starts.
        coordinator.refreshLocal()
        waitFor { PHONE_FILE in shown() }
    }

    @Test fun scanStartedBeforeTrashCannotBringBackTheDeletedCopy() = running {
        waitFor { PHONE_FILE in shown() }
        val gate = CompletableDeferred<Unit>()
        localReadGate = gate
        coordinator.refreshLocal()
        waitFor { reads.get() == 2 }
        coordinator.removeLocalCopies(setOf(PHONE_FILE))
        waitFor { PHONE_FILE !in shown() }
        phoneFiles = phoneFiles + phoneFile(LATER_PHONE_FILE)
        gate.complete(Unit)
        waitFor { LATER_PHONE_FILE in shown() }
        assertFalse(PHONE_FILE in shown())
    }

    @Test fun nonInitialReindexWaitsBeforePublishingOperation() = running {
        waitFor { PHONE_FILE in shown() && !index.localStatus.value.loading }
        assertTrue(index.operations.value.isEmpty())

        // A long-running non-initial scan stays hidden until the delay elapses, then clears.
        index.publishLocalStatus(
            com.syrok0010.nextgallery.feature.library.LocalLibraryStatus(
                hasAccess = true,
                loading = true,
                initial = false,
            ),
        )
        assertTrue(index.operations.value.isEmpty())
        waitFor { index.operations.value.isNotEmpty() }
        index.publishLocalStatus(
            com.syrok0010.nextgallery.feature.library.LocalLibraryStatus(
                hasAccess = true,
                loading = false,
            ),
        )
        waitFor { index.operations.value.isEmpty() }
    }

    private fun checkPhoneTrashRefresh(
        blockRescan: Boolean,
        trashSucceeds: Boolean = true,
        cloudCopyRemains: Boolean = false,
        verifyRestore: Boolean = false,
    ) {
        if (cloudCopyRemains) remote.photo = cloudItem(CLOUD_PHOTO).copy(mediaId = MediaId(PHONE_FILE))
        running {
            val initialIds = if (cloudCopyRemains) setOf(PHONE_FILE) else setOf(PHONE_FILE, CLOUD_PHOTO)
            waitFor { shown() == initialIds }
            val deleted = MediaId(PHONE_FILE)
            val initial = index.state.value
            val initialTimeline = requireNotNull(TimelineSnapshotProjection.project(initial.timeline, initial.library))
            assertTrue(deleted in initialTimeline.slots.toViewerSequence())
            val deletionScope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val deletion = MediaDeletionRepository(
                    account,
                    index,
                    CloudTrash { _, _ -> error("Phone-only deletion") },
                    identities,
                    phoneTrash = { uris ->
                        if (trashSucceeds) phoneFiles = emptyList()
                        if (trashSucceeds) uris else emptyList()
                    },
                    scope = deletionScope,
                    updates = coordinator,
                )
                val targets = requireNotNull(deletion.prepare(listOf(deleted)))
                    .confirm(DeletionScope.PhoneOnly, cloudAllowed = true)
                if (blockRescan) {
                    localReadGate = CompletableDeferred()
                    coordinator.refreshLocal()
                    waitFor { reads.get() == 2 }
                }
                deletion.delete(targets)
                waitFor { deletion.state.value.unseen != null }
                assertEquals(if (trashSucceeds) 1 else 0, deletion.state.value.unseen?.phoneTrashed)
                assertEquals(if (trashSucceeds) 0 else 1, deletion.state.value.unseen?.phoneFailed)
                val expectedIds = when {
                    !trashSucceeds -> initialIds
                    cloudCopyRemains -> setOf(PHONE_FILE)
                    else -> setOf(CLOUD_PHOTO)
                }
                waitFor { shown() == expectedIds }
                assertEquals(1, remote.initialLoads.get())
                assertEquals(if (blockRescan) 2 else 1, reads.get())
                assertEquals(!trashSucceeds, projection.loadLocalMediaProjection().isNotEmpty())
                if (blockRescan) {
                    assertFalse(requireNotNull(localReadGate).isCompleted)
                    // A cloud refresh must not reintroduce a copy still present in an old local snapshot.
                    remote.photo = remote.photo.copy(displayName = "updated-cloud.jpg")
                    coordinator.refreshRemote()
                    waitFor { index.current.timelineItems().any { it.displayName == "updated-cloud.jpg" } }
                }
                val current = index.state.value
                val timeline = requireNotNull(TimelineSnapshotProjection.project(current.timeline, current.library))
                val remains = !trashSucceeds || cloudCopyRemains
                assertEquals(remains, timeline.items.any { it.mediaId == deleted })
                assertEquals(remains, deleted in index.current.byId)
                assertEquals(remains, deleted in timeline.slots.toViewerSequence())
                if (trashSucceeds && cloudCopyRemains) {
                    assertEquals(MediaAssetRef.MemoriesFile(1), index[deleted]?.assetRef)
                }
                if (verifyRestore) {
                    requireNotNull(localReadGate).complete(Unit)
                    coordinator.refreshLocal()
                    // Starting another scan proves the blocked reconciliation has finished.
                    waitFor { reads.get() >= 3 }
                    // Restoring the same MediaStore URI after a completed scan must undo the exclusion.
                    val previousReads = reads.get()
                    phoneFiles = listOf(phoneFile(PHONE_FILE))
                    coordinator.refreshLocal()
                    waitFor {
                        reads.get() > previousReads && index.current.timelineItems().any {
                            (it.assetRef as? MediaAssetRef.LocalContent)?.contentUri == PHONE_FILE
                        }
                    }
                }
            } finally {
                deletionScope.cancel()
            }
        }
    }

    @Test fun remoteRefreshKeepsTheOpenedPhotoUntilItsDayIsRevalidated() = running {
        val day = 19_699
        val photo = cloudItem("cloud:800").copy(dayId = day, takenAtEpochSeconds = day * 86_400L)
        remote.pendingDayId = day
        remote.dayItems = listOf(photo)
        coordinator.refreshRemote()
        coordinator.requestDays(listOf(day))
        waitFor { photo.mediaId in index.current.byId }
        val observations = launch(start = CoroutineStart.UNDISPATCHED) {
            index.state.collect { publication ->
                val timeline = requireNotNull(TimelineSnapshotProjection.project(publication.timeline, publication.library))
                assertTrue(photo.mediaId in timeline.slots.toViewerSequence())
            }
        }
        val release = CompletableDeferred<Unit>()
        remote.dayLoadGate = release
        remote.dayItems = listOf(photo.copy(displayName = "updated.jpg"))
        coordinator.refreshRemote()
        waitFor { day in index.state.value.loadingDayIds }
        assertTrue(photo.mediaId in index.current.byId)
        release.complete(Unit)
        waitFor { index.current.timelineItems().any { it.displayName == "updated.jpg" } }
        observations.cancelAndJoin()
    }

    @Test fun concurrentMetadataWritesSurviveReprojectionAndRemovingOneCopy() = runBlocking {
        val phone = cloudItem("cloud:1").copy(
            mediaId = MediaId(PHONE_FILE),
            displayName = "phone.jpg",
            dayId = 19_699,
            etag = null,
            assetRef = MediaAssetRef.LocalContent(PHONE_FILE, 1, 1),
        )
        val first = cloudItem("cloud:1").copy(mediaId = phone.mediaId)
        val second = cloudItem("cloud:2")
        index.replaceLocal(listOf(phone))
        index.observeAlbum(listOf(first, second))
        val before = index.current
        coroutineScope {
            launch(Dispatchers.Default) { index.updateMetadata(1L) { it.copy(isFavorite = true) } }
            launch(Dispatchers.Default) { index.updateMetadata(1L) { it.copy(etag = "new") } }
            launch(Dispatchers.Default) { index.updateMetadata(2L) { it.copy(isFavorite = true) } }
        }
        assertSame(before.structure, index.current.structure)
        assertEquals(second, before.findByRemoteFileId(2L))
        assertFalse(requireNotNull(before.byId[phone.mediaId]).isFavorite)
        val joined = requireNotNull(index[phone.mediaId])
        assertTrue(joined.isFavorite)
        assertEquals("new", joined.etag)
        assertTrue(joined.assetRef is MediaAssetRef.LocalFirst)
        assertEquals(second.copy(isFavorite = true), index[second.mediaId])

        index.replaceLocal(emptyList())
        assertEquals(first.copy(isFavorite = true, etag = "new"), index[phone.mediaId])
        index.replaceLocal(listOf(phone))
        assertEquals(joined, index[phone.mediaId])
        index.removeCloudFiles(setOf(1L))
        assertEquals(phone, index[phone.mediaId])
        assertEquals(null, index.findByRemoteFileId(1L))
        assertEquals(second.copy(isFavorite = true), index[second.mediaId])
    }

    @Test fun loadedDayAndSourceRecordsBecomeVisibleTogether() = runBlocking {
        val file = cloudItem("cloud:1")
        val initial = TimelineSnapshotAssembler.assemble(config, listOf(TimelineDay(file.dayId, 1)))
        index.refreshTimeline(initial)
        index.state.test {
            val empty = awaitItem()
            assertTrue(empty.library.byId.isEmpty())
            index.loadDays(listOf(file), setOf(file.dayId), empty.library)
            val loaded = awaitItem()
            assertEquals(listOf(1L), loaded.timeline?.fileIds)
            assertEquals(file, loaded.library.findByRemoteFileId(1L))
            assertEquals(listOf(file), loaded.library.timelineItems())
            index.removeCloudFiles(setOf(1L))
            val removed = awaitItem()
            assertTrue(requireNotNull(removed.timeline).fileIds.isEmpty())
            assertTrue(removed.library.byId.isEmpty())
            expectNoEvents()
        }
    }

    @Test fun metadataReachesEveryCollectionWithoutChangingItsStructure() {
        val id = MediaId(PHONE_FILE)
        phoneFiles = listOf(phoneFile(PHONE_FILE).copy(volumeName = "external_primary", relativePath = "DCIM/"))
        remote.photo = remote.photo.copy(mediaId = id)
        running {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                withTimeout(5_000) {
                    index.changes.first { it.byId[id]?.assetRef is MediaAssetRef.LocalFirst && !index.localStatus.value.loading }
                    val timeline = TimelineProjectionStore(index, scope).state
                    val slots = timeline.first { it.slots.isNotEmpty() }.slots
                    val viewer = slots.toViewerSequence()
                    NextcloudFixture { error("unexpected network call") }.use { server ->
                        val albums = server.albums(scope, index, files = index, contents = {
                            flowOf(AlbumContentsBatch(listOf(remote.photo), 1))
                        })
                        val folders = albums.catalog.first { it.local.items.isNotEmpty() }.local.items
                        val folder = albums.observeContents(AlbumLocation.Folder("external_primary", "DCIM/")).stateIn(scope)
                        val album = albums.observeContents(AlbumLocation.Remote("anna/photos")).stateIn(scope)
                        val folderSlots = folder.first { !it.loading && it.loaded == 1 }.slots
                        val albumSlots = album.first { !it.loading && it.loaded == 1 }.slots
                        val before = index.current
                        val old = requireNotNull(before.byId[id])
                        index.observe(id).test {
                            assertEquals(old, awaitItem())
                            index.updateMetadata(1L) { it.copy(isFavorite = true) }
                            assertEquals(old.copy(isFavorite = true), awaitItem())
                            index.updateMetadata(1L) { it.copy(etag = "new") }
                            val updated = old.copy(isFavorite = true, etag = "new")
                            assertEquals(updated, awaitItem())
                            assertSame(before.structure, index.current.structure)
                            assertSame(before.byFileId, index.current.byFileId)
                            assertEquals(old, before.findByRemoteFileId(1L))
                            assertSame(slots, timeline.value.slots)
                            assertSame(folders, albums.catalog.value.local.items)
                            assertSame(folderSlots, folder.value.slots)
                            assertSame(albumSlots, album.value.slots)
                            for (collection in listOf(slots, folderSlots, albumSlots)) {
                                assertEquals(updated, index[requireNotNull(collection.single().mediaId)])
                            }
                            assertEquals(updated, index[viewer.ids.single()])
                        }
                    }
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun loadingDaysStatusChangeReusesProjectedLibraryWithoutRecomputing() =
        running {
            waitFor { shown() == setOf(PHONE_FILE, CLOUD_PHOTO) }
            val release = CompletableDeferred<Unit>()
            remote.pendingDayId = 19_699
            remote.dayLoadGate = release
            coordinator.refreshAll()
            waitFor {
                index.state.value.timeline?.days?.any {
                    it.dayId == 19_699
                } == true
            }
            val before = index.current

            coordinator.requestDays(listOf(19_699))
            waitFor { 19_699 in index.state.value.loadingDayIds }
            assertTrue(
                "loadingDayIds update should reuse the existing CanonicalMediaLibrary instance",
                index.current === before,
            )

            release.complete(Unit)
            waitFor { 19_699 !in index.state.value.loadingDayIds }
        }

    private suspend fun ingest(file: MediaItem): MediaItem {
        val key = MediaSourceIdentity(MediaSourceKind.Memories, file.remoteFileId.toString())
        val result = identities.resolve(listOf(mediaIdentityCandidate(key, null, file.auid, file.buid)))
        return file.copy(mediaId = result.mediaIds.getValue(key))
    }

    @Test fun uploadLinksAnAlreadyObservedFileWithoutReplacingItsMetadata() = running {
        waitFor { PHONE_FILE in shown() && CLOUD_PHOTO in shown() }
        val server = ingest(cloudItem("cloud:8"))
        index.observeAlbum(listOf(server))
        waitFor { index.findByRemoteFileId(8L) != null }
        val receipt = UploadedCopiesFollowUp(identities, index::recordUpload)
        assertTrue(receipt.link(PHONE_FILE, 8L))
        assertEquals(MediaId(PHONE_FILE), ingest(server).mediaId)
        waitFor { index[MediaId(PHONE_FILE)]?.remoteFileId == 8L }
        val linked = requireNotNull(index.findByRemoteFileId(8L))
        assertEquals(MediaId(PHONE_FILE), linked.mediaId)
        assertEquals(server.displayName, linked.displayName)
        assertEquals(server.etag, linked.etag)
        assertEquals(null, index[server.mediaId])
    }

    @Test fun exactUploadOutsideTimelineWinsOverAliasWhenPreparingDeletion() = running {
        waitFor { PHONE_FILE in shown() && CLOUD_PHOTO in shown() }
        val receipt = UploadedCopiesFollowUp(identities, index::recordUpload)
        assertTrue(receipt.link(PHONE_FILE, 7L))
        val id = MediaId(PHONE_FILE)
        waitFor { index[id]?.remoteFileId == 7L }
        val local = requireNotNull(index[id])
        val other = ingest(cloudItem("cloud:8").copy(auid = requireNotNull(local.auid), buid = null))
        assertTrue(other.mediaId != id)
        remote.photo = other
        coordinator.refreshRemote()
        waitFor { index.findByRemoteFileId(8L) != null }
        val selected = requireNotNull(index[id])
        val target = requireNotNull(DeletionPreparation.of(listOf(selected)))
            .confirm(DeletionScope.Everywhere, true)
        assertEquals(listOf(7L), target.fileIds)
        assertEquals(setOf(7L, 8L), index.current.byFileId.keys)
        assertEquals(other, index.findByRemoteFileId(8L))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun openAlbumFollowsPhoneScanWithoutReadingItsContentsAgain() {
        val gate = CompletableDeferred<Unit>()
        localReadGate = gate
        phoneIds.addFirst("cloud:8")
        running {
            val albumScope = CoroutineScope(coroutineContext + SupervisorJob())
            val epoch = requireNotNull(phoneFiles.single().dateTakenMillis) / 1000
            NextcloudFixture {
                200 to """[{"dayid":19700,"count":1,"detail":[{"fileid":8,"dayid":19700,"epoch":$epoch,"size":1}]}]"""
            }.use { server ->
                val adapter = MemoriesAlbums(
                    server.credentials,
                    server.memories,
                    PhotosAlbumsDavClient(server.transport) { server.credentials },
                    server.dav,
                    identities,
                )
                val albums = server.albums(albumScope, index, files = index, contents = adapter::loadContents)
                try {
                    albums.observeContents(AlbumLocation.Remote("anna/photos"))
                        .filter { !it.loading }
                        .map { requireNotNull(it.slots.single().mediaId) }
                        .flatMapLatest { index.observe(it) }
                        .filterNotNull()
                        .distinctUntilChanged()
                        .test {
                            val original = awaitItem()
                            assertEquals(MediaId("cloud:8"), original.mediaId)
                            gate.complete(Unit)
                            // The registry commits before the scanner publishes the phone batch.
                            val reassigned = awaitItem()
                            assertEquals(MediaId(PHONE_FILE), reassigned.mediaId)
                            val joined = if (reassigned.assetRef is MediaAssetRef.LocalFirst) reassigned else awaitItem()
                            assertEquals(MediaId(PHONE_FILE), joined.mediaId)
                            assertTrue(joined.assetRef is MediaAssetRef.LocalFirst)
                            assertEquals(joined, index.findByRemoteFileId(8L))
                            assertEquals(null, index[original.mediaId])
                            permissions.value = LocalMediaPermissionMode.Denied
                            val cloudOnly = awaitItem()
                            assertEquals(original.copy(mediaId = joined.mediaId), cloudOnly)
                            assertEquals(1, server.requests.size)
                        }
                } finally {
                    albumScope.cancel()
                }
            }
        }
    }

    @Test fun downloadLinkAndForgetUpdateAlreadyPublishedCopiesWithoutReindexing() = running {
        waitFor { PHONE_FILE in shown() && CLOUD_PHOTO in shown() }
        val server = ingest(cloudItem("cloud:8"))
        index.observeAlbum(listOf(server))
        waitFor { index[server.mediaId] == server }
        val remoteKey = MediaSourceIdentity(MediaSourceKind.Memories, "8")
        val localKey = MediaSourceIdentity(MediaSourceKind.Local, PHONE_FILE)
        assertTrue(identities.link(remoteKey, localKey))
        waitFor { index[server.mediaId]?.assetRef is MediaAssetRef.LocalFirst }
        assertEquals(null, index[MediaId(PHONE_FILE)])
        identities.forget(listOf(localKey))
        waitFor { index[server.mediaId] == server }
        assertEquals(null, index[MediaId(PHONE_FILE)])
        assertEquals(1, reads.get())
    }

    private fun running(block: suspend CoroutineScope.() -> Unit) =
        runBlocking {
            val job: Job = launch(start = CoroutineStart.UNDISPATCHED) {
                cloud = CloudCatalog(account, remote, this, index)
                coordinator = createCoordinator()
                coordinator.run()
            }
            try {
                block()
            } finally {
                job.cancelAndJoin()
            }
        }

    private fun shown(): Set<String> = index.state.value.ids()

    private fun MediaLibraryState.ids(): Set<String> =
        library.timeline.mapTo(mutableSetOf()) {
            it.mediaId.value
        }

    private suspend fun waitFor(condition: () -> Boolean) {
        val met = withTimeoutOrNull(5_000) { while (!condition()) delay(10) }
        if (met == null) fail("Library shows ${shown()}, index holds ${index.current.byId.keys}")
    }

    private inner class Remote : RemoteTimelineSource {
        val initialLoads = AtomicInteger()
        var offline = false

        @Volatile var photo = cloudItem(CLOUD_PHOTO)

        @Volatile var dayItems = emptyList<MediaItem>()
        @Volatile var pendingDayId: Int? = null

        @Volatile var dayLoadGate: CompletableDeferred<Unit>? = null

        override suspend fun loadCachedTimeline(
            credentials: AccountCredentials,
        ): TimelineSnapshot? = null

        override suspend fun loadInitialTimeline(
            credentials: AccountCredentials,
        ): TimelineSnapshot {
            initialLoads.incrementAndGet()
            check(!offline)
            val photo = this.photo
            val extra = pendingDayId?.let { listOf(TimelineDay(it, 1)) }.orEmpty()
            return TimelineSnapshotAssembler.assemble(
                config = config,
                days = listOf(TimelineDay(photo.dayId, 1)) + extra,
                mediaItems = listOf(photo),
                loadedDayIds = setOf(photo.dayId),
            )
        }

        override suspend fun loadTimelineDays(
            credentials: AccountCredentials,
            dayIds: List<Int>,
        ): List<MediaItem> {
            dayLoadGate?.await()
            return dayItems
        }
    }

    private class InMemoryProjection : LocalMediaProjectionStore {
        @Volatile private var items = emptyList<MediaItem>()

        override suspend fun loadLocalMediaProjection(): List<MediaItem> = items

        override suspend fun saveLocalMediaBatch(items: List<MediaItem>) {
            val uris = items.mapTo(mutableSetOf()) { it.contentUri() }
            this.items = this.items.filterNot { it.contentUri() in uris } + items
        }

        override suspend fun removeLocalCopies(contentUris: Set<String>) {
            items = items.filterNot { it.contentUri() in contentUris }
        }

        override suspend fun finishLocalMediaReconciliation(contentUris: Set<String>) {
            items = items.filter { it.contentUri() in contentUris }
        }

        private fun MediaItem.contentUri() = (assetRef as MediaAssetRef.LocalContent).contentUri
    }

    private object NoStoredCredentials : CredentialsStore {
        override fun load(): AccountCredentials? = null
        override fun save(credentials: AccountCredentials) = Unit
    }

    private companion object {
        const val PHONE_FILE = "content://media/external/images/media/1"
        const val LATER_PHONE_FILE = "content://media/external/images/media/2"
        const val CLOUD_PHOTO = "cloud:1"
        const val LATER_CLOUD_PHOTO = "cloud:2"
        const val SETTLE_MS = 300L

        val account = AccountCredentials("https://cloud.example.test", "user", "password", "user")

        /** Phone files differ in time so the registry never takes them for one photo (AUID is time + size). */
        fun phoneFile(contentUri: String) =
            LocalMediaMetadata(
                contentUri = contentUri,
                displayName = "${contentUri.substringAfterLast('/')}.jpg",
                mimeType = "image/jpeg",
                width = 100,
                height = 100,
                sizeBytes = 1,
                dateTakenMillis = 1_700_000_000_000 +
                    contentUri
                        .substringAfterLast(
                            '/',
                        ).toLong() *
                    1_000,
                captureEpochSeconds = null,
                dateModifiedSeconds = null,
                dateAddedSeconds = null,
                durationMillis = null,
                isVideo = false,
            )

        val config = MemoriesConfig("11.1.4", "/Photos", false, false, false, false, false, false)

        fun cloudItem(id: String) =
            MediaItem(
                mediaId = MediaId(id),
                dayId = 19_700,
                displayName = "$id.jpg",
                mimeType = "image/jpeg",
                width = 100,
                height = 100,
                etag = "etag",
                livePhotoId = null,
                auid = "auid-$id",
                buid = "buid-$id",
                sharedBy = null,
                takenAtEpochSeconds = 19_700 * 86_400L,
                isVideo = false,
                videoDurationSeconds = null,
                isFavorite = false,
                isHidden = false,
                assetRef = MediaAssetRef.MemoriesFile(id.substringAfter(':').toLong()),
            )
    }
}
