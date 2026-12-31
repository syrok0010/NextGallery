package com.syrok0010.nextgallery.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaAlias
import com.syrok0010.nextgallery.core.media.MediaAliasKind
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.feature.library.MediaLibraryProjection
import com.syrok0010.nextgallery.feature.library.local.LocalMediaBatch
import com.syrok0010.nextgallery.feature.library.local.LocalMediaChangeObserver
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexProgress
import com.syrok0010.nextgallery.feature.library.local.LocalMediaMetadata
import com.syrok0010.nextgallery.feature.library.local.LocalMediaProjectionRepository
import com.syrok0010.nextgallery.feature.library.local.LocalMediaReader
import com.syrok0010.nextgallery.feature.library.local.LocalMediaSource
import com.syrok0010.nextgallery.feature.library.projectMediaLibrary
import com.syrok0010.nextgallery.feature.timeline.MemoriesConfig
import com.syrok0010.nextgallery.feature.timeline.TimelineDay
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshotAssembler
import com.syrok0010.nextgallery.feature.timeline.persistence.TimelineCacheRepository
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMediaIdentityRegistryTest {
    private lateinit var context: Context
    private lateinit var database: NextGalleryDatabase
    private lateinit var registry: RoomMediaIdentityRegistry
    private lateinit var cacheRepository: TimelineCacheRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE_NAME)
        openDatabase()
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun localContentUriKeepsMediaIdAcrossRegistryInstances() = runBlocking {
        val local = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val first = registry.resolveId(local)

        database.close()
        openDatabase(mediaIdFactory = { error("Existing local identity must not generate a new MediaId") })

        assertEquals(first, registry.resolveId(local))
    }

    @Test
    fun localDuplicatesKeepDistinctIdsAndExactCloudLinkAcrossBatchesAndReopen() = runBlocking {
        database.close()
        openDatabase(mediaIdFactory = MediaId::generate)
        val aliases = setOf(MediaAlias(MediaAliasKind.Auid, "shared-auid"), MediaAlias(MediaAliasKind.Buid, "shared-buid"))
        val first = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val second = MediaSourceIdentity(MediaSourceKind.Local, OTHER_CONTENT_URI)
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val firstCandidate = MediaIdentityCandidate(first, aliases = aliases)
        val secondCandidate = MediaIdentityCandidate(second, aliases = aliases)
        val firstId = registry.resolve(listOf(firstCandidate)).mediaIds.getValue(first)
        val secondId = registry.resolve(listOf(secondCandidate)).mediaIds.getValue(second)
        assertNotEquals(firstId, secondId)
        assertTrue(registry.link(second, remote))

        val firstItem = localMediaItem(firstId)
        val secondItem = localMediaItem(secondId).copy(
            assetRef = (firstItem.assetRef as MediaAssetRef.LocalContent).copy(contentUri = OTHER_CONTENT_URI),
        )
        LocalMediaProjectionRepository(database).saveLocalMediaBatch(listOf(firstItem, secondItem))
        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(secondId)))

        database.close()
        openDatabase(mediaIdFactory = { error("Persisted identities must remain stable") })
        val reindexed = registry.resolve(listOf(secondCandidate, firstCandidate)).mediaIds
        assertEquals(firstId, reindexed.getValue(first))
        assertEquals(secondId, reindexed.getValue(second))
        val locals = LocalMediaProjectionRepository(database).loadLocalMediaProjection()
        val cloud = requireNotNull(cacheRepository.loadTimelineSnapshot(credentials)).items
        val library = projectMediaLibrary(locals, cloud)
        assertEquals(2, library.timelineItems().size)
        assertEquals(firstItem.assetRef, library.timelineItems().single { it.mediaId == firstId }.assetRef)
        assertEquals(secondItem.assetRef, (library.timelineItems().single { it.mediaId == secondId }.assetRef as MediaAssetRef.LocalFirst).local)
    }

    @Test
    fun oldMergedLocalIdentitiesAreResetBeforeUnchangedFilesAreIndexed() = runBlocking {
        val sharedId = MediaId("old-merged-id")
        val first = localMediaItem(sharedId)
        val second = first.copy(
            assetRef = (first.assetRef as MediaAssetRef.LocalContent).copy(contentUri = OTHER_CONTENT_URI),
        )
        database.mediaIdentityDao().insert(
            listOf(MediaIdentityEntity(MediaIdentity(sharedId, LOCAL_CONTENT_URI, FILE_ID), localAuid = "shared-auid", remoteAuid = "shared-auid")),
        )
        LocalMediaProjectionRepository(database).saveLocalMediaBatch(listOf(first, second))
        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(sharedId)))
        // Build the legacy identity table: version 17 stored one row per source copy and
        // could retain a MediaId shared by several local URIs. Other cache tables are unchanged.
        database.openHelper.writableDatabase.apply {
            execSQL("DROP TABLE media_identities")
            execSQL("CREATE TABLE media_identifiers (source TEXT NOT NULL, sourceKey TEXT NOT NULL, mediaId TEXT NOT NULL, auid TEXT, buid TEXT, PRIMARY KEY(source, sourceKey))")
            listOf(LOCAL_CONTENT_URI, OTHER_CONTENT_URI).forEach { uri ->
                execSQL("INSERT INTO media_identifiers VALUES ('Local', ?, ?, 'shared-auid', NULL)", arrayOf(uri, sharedId.value))
            }
            execSQL("INSERT INTO media_identifiers VALUES ('Memories', ?, ?, 'shared-auid', NULL)", arrayOf(FILE_ID.toString(), sharedId.value))
            version = 17
        }
        database.close()
        openDatabase(mediaIdFactory = MediaId::generate)

        assertTrue(LocalMediaProjectionRepository(database).loadLocalMediaProjection().isEmpty())
        assertNull(cacheRepository.loadTimelineSnapshot(credentials))
        assertTrue(database.mediaIdentityDao().byMediaIds(listOf(sharedId.value)).isEmpty())

        val source = LocalMediaSource(
            reader = LocalMediaReader {
                flowOf(LocalMediaBatch(listOf(LOCAL_CONTENT_URI, OTHER_CONTENT_URI).map { uri ->
                    LocalMediaMetadata(
                        contentUri = uri,
                        displayName = first.displayName,
                        mimeType = first.mimeType,
                        width = first.width,
                        height = first.height,
                        sizeBytes = 1,
                            dateTakenMillis = requireNotNull(first.takenAtEpochSeconds) * 1_000,
                        dateModifiedSeconds = first.takenAtEpochSeconds,
                        dateAddedSeconds = first.takenAtEpochSeconds,
                        durationMillis = null,
                        isVideo = false,
                    )
                }, LocalMediaIndexProgress(2, 2)))
            },
            projectionStore = LocalMediaProjectionRepository(database),
            identityRegistry = registry,
            changeObserver = LocalMediaChangeObserver { emptyFlow() },
        )
        val items = source.updates().take(2).toList().last().items
        assertEquals(2, items.size)
        assertEquals(1, items.map { it.auid }.toSet().size)
        assertEquals(2, items.map { it.mediaId }.toSet().size)
        assertTrue(items.none { it.mediaId == sharedId })
        assertEquals(2, projectMediaLibrary(items, emptyList()).timeline.size)
    }

    @Test
    fun sourceIdentityIsStableAndScopedBySource() = runBlocking {
        database.close()
        val generatedIds = listOf(MediaId("remote-id"), MediaId("local-id")).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, "42")
        val local = MediaSourceIdentity(MediaSourceKind.Local, "42")

        val first = registry.resolveIds(listOf(remote, local))

        database.close()
        openDatabase(mediaIdFactory = { error("Existing identities must not generate new MediaIds") })

        assertEquals(first, registry.resolveIds(listOf(remote, local)))
        assertEquals(2, first.values.toSet().size)
    }

    @Test
    fun remoteMediaIdSurvivesDatabaseReopenAndNetworkRefresh() = runBlocking {
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val firstMediaId = registry.resolveId(remote)
        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(firstMediaId)))

        database.close()
        openDatabase(mediaIdFactory = { error("Existing identity must not generate a new MediaId") })

        val refreshedMediaId = registry.resolveId(remote)

        assertEquals(MediaId("first-persistent-id"), firstMediaId)
        assertEquals(firstMediaId, refreshedMediaId)

        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(refreshedMediaId)))

        assertEquals(
            MediaId("first-persistent-id"),
            cacheRepository.loadTimelineSnapshot(credentials)?.items?.single()?.mediaId,
        )
    }

    @Test
    fun sourceProjectionsReadReassignedMediaIdFromIdentityStorage() = runBlocking {
        val sharedAlias = MediaAlias(MediaAliasKind.Auid, "shared-auid")
        val remoteSource = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val remoteId = registry.resolve(
            listOf(
                MediaIdentityCandidate(
                    source = remoteSource,
                    publishedMediaId = MediaId("remote-id"),
                    aliases = setOf(sharedAlias),
                ),
            ),
        ).mediaIds.getValue(remoteSource)
        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(remoteId)))
        database.close()
        openDatabase()
        val cached = requireNotNull(cacheRepository.loadTimelineSnapshot(credentials)).items.single()
        assertEquals(remoteId, cached.mediaId)

        val local = localMediaItem(MediaId("local-id"))
        val localSource = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        registry.resolve(
            listOf(
                MediaIdentityCandidate(
                    source = localSource,
                    publishedMediaId = local.mediaId,
                    aliases = setOf(sharedAlias),
                ),
            ),
        )
        val localRepository = LocalMediaProjectionRepository(database)
        localRepository.saveLocalMediaBatch(listOf(local))
        val projected = MediaLibraryProjection.project(
            listOf(local), mapOf(FILE_ID to cached), listOf(FILE_ID), registry.bindings.value,
        )
        val joined = projected.timelineItems().single()
        assertEquals(local.mediaId, joined.mediaId)
        assertEquals(local.localCopy, joined.localCopy)
        assertEquals(FILE_ID, joined.remoteFileId)
        assertEquals(
            MediaIdentity(local.mediaId, LOCAL_CONTENT_URI, FILE_ID),
            database.mediaIdentityDao().find(localSource)?.identity,
        )
        assertTrue(projected.findByRemoteFileId(FILE_ID)?.assetRef is MediaAssetRef.LocalFirst)
        assertNull(projected.byId[remoteId])

        assertEquals(
            MediaId("local-id"),
            cacheRepository.loadTimelineSnapshot(credentials)?.items?.single()?.mediaId,
        )
        assertEquals(MediaId("local-id"), localRepository.loadLocalMediaProjection().single().mediaId)
    }

    @Test
    fun serverDuplicatesWithOneAliasJoinPhoneFileOnlyOnce() = runBlocking {
        val generatedIds = listOf("local-id", "first-id", "second-id").map(::MediaId).iterator()
        val alias = MediaAlias(MediaAliasKind.Auid, "shared-auid")
        val local = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val first = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val second = MediaSourceIdentity(MediaSourceKind.Memories, (FILE_ID + 1).toString())

        database.close()
        openDatabase(mediaIdFactory = generatedIds::next)
        val resolved = registry.resolve(
            listOf(
                MediaIdentityCandidate(local, aliases = setOf(alias)),
                MediaIdentityCandidate(first, aliases = setOf(alias)),
                MediaIdentityCandidate(second, aliases = setOf(alias)),
            ),
        ).mediaIds

        assertEquals(MediaId("local-id"), resolved.getValue(local))
        assertEquals(MediaId("local-id"), resolved.getValue(first))
        assertEquals(MediaId("second-id"), resolved.getValue(second))
    }

    @Test
    fun unloadedExactLinkStillReservesThePhoneCopyAfterRestart() = runBlocking {
        val alias = MediaAlias(MediaAliasKind.Auid, "shared-auid")
        val phone = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val linked = MediaSourceIdentity(MediaSourceKind.Memories, "7")
        val other = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val phoneId = registry.resolve(listOf(MediaIdentityCandidate(phone, aliases = setOf(alias))))
            .mediaIds.getValue(phone)
        assertTrue(registry.link(phone, linked))
        LocalMediaProjectionRepository(database).saveLocalMediaBatch(listOf(localMediaItem(phoneId)))
        database.close()
        openDatabase(mediaIdFactory = MediaId::generate)

        val local = LocalMediaProjectionRepository(database).loadLocalMediaProjection()
        val remoteId = registry.resolve(listOf(MediaIdentityCandidate(other, aliases = setOf(alias))))
            .mediaIds.getValue(other)
        val remote = mediaItem(remoteId).copy(auid = alias.value)
        val library = MediaLibraryProjection.project(
            local, mapOf(FILE_ID to remote), listOf(FILE_ID), registry.bindings.value,
        )
        assertEquals(2, library.timelineItems().size)
        assertNull(library.byId.getValue(phoneId).remoteFileId)
        assertEquals(remote, library.findByRemoteFileId(FILE_ID))
    }

    @Test
    fun dayRefreshUsesCommittedLinkBeforeTheLibraryCollectsIt() = runBlocking {
        database.close()
        openDatabase(mediaIdFactory = MediaId::generate)
        val phone = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val local = localMediaItem(registry.resolveId(phone))
        val cloud = mediaItem(registry.resolveId(remote))
        val store = MediaLibraryStore(registry.bindings)
        store.replaceLocal(listOf(local))
        store.refreshTimeline(snapshot(cloud))
        val before = store.current
        assertEquals(2, before.timeline.size)

        // The metadata response wins the race with the collector of the committed link.
        assertTrue(registry.link(phone, remote))
        val updated = cloud.copy(etag = "new", isFavorite = true)
        store.loadDays(listOf(updated), setOf(DAY_ID))

        val after = store.current
        val merged = after.timelineItems().single()
        assertEquals(local.mediaId, merged.mediaId)
        assertEquals(local.localCopy, merged.localCopy)
        assertEquals(updated.etag, merged.etag)
        assertTrue(merged.isFavorite)
        assertEquals(merged, after.findByRemoteFileId(FILE_ID))
        assertNull(after.byId[cloud.mediaId])
        assertEquals(cloud, before.findByRemoteFileId(FILE_ID))
        assertEquals(local, before.byId[local.mediaId])
    }

    @Test
    fun linkedServerFileKeepsLocalMediaIdAcrossReopenAndCache() = runBlocking {
        database.close()
        val generatedIds = listOf(MediaId("local-id"), MediaId("remote-id")).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val local = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val localId = registry.resolveId(local)
        val earlyRemoteId = registry.resolveId(remote)
        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(earlyRemoteId)))

        assertEquals(true, registry.link(existing = local, linked = remote))
        assertEquals(true, registry.link(existing = local, linked = remote))

        assertEquals(MediaId("remote-id"), earlyRemoteId)
        assertEquals(
            localId,
            cacheRepository.loadTimelineSnapshot(credentials)?.items?.single()?.mediaId,
        )
        database.close()
        openDatabase(mediaIdFactory = { error("Linked identities must not generate new MediaIds") })
        assertEquals(localId, registry.resolveId(remote))
        assertEquals(localId, registry.resolveId(local))
    }

    @Test
    fun linkDoesNotReplaceExistingServerCopy() = runBlocking {
        database.close()
        val generatedIds = listOf("local-id", "early-remote-id", "first-copy-id").map(::MediaId).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val local = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val first = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val second = MediaSourceIdentity(MediaSourceKind.Memories, (FILE_ID + 1).toString())
        val serverAlias = MediaAlias(MediaAliasKind.Auid, "server-auid")
        val localId = registry.resolveId(local)
        registry.resolve(listOf(MediaIdentityCandidate(source = second, aliases = setOf(serverAlias))))

        assertEquals(true, registry.link(existing = local, linked = first))
        assertEquals(false, registry.link(existing = local, linked = second))

        val resolved = registry.resolve(
            listOf(
                MediaIdentityCandidate(source = second, aliases = setOf(serverAlias)),
                MediaIdentityCandidate(source = first, aliases = emptySet()),
            ),
        ).mediaIds
        assertEquals(MediaId("early-remote-id"), resolved.getValue(second))
        assertEquals(localId, resolved.getValue(first))
    }

    @Test
    fun linkedServerCopyStaysWithThePhoneFileWhenItsAliasesComeBack() = runBlocking {
        database.close()
        val generatedIds = listOf("local-id", "early-remote-id").map(::MediaId).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val local = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val serverAliases = setOf(
            MediaAlias(MediaAliasKind.Auid, "server-auid"),
            MediaAlias(MediaAliasKind.Buid, "server-buid"),
        )
        val localId = registry.resolveId(local)
        val earlyRemote = registry.resolve(listOf(MediaIdentityCandidate(remote, aliases = serverAliases)))

        assertEquals(true, registry.link(existing = local, linked = remote))

        val earlyCopy = mediaItem(earlyRemote.mediaIds.getValue(remote))
        assertEquals(localId, registry.bindings.value.current(earlyCopy)?.mediaId)
        assertEquals(MediaId("early-remote-id"), earlyRemote.mediaIds.getValue(remote))
        assertEquals(
            localId,
            registry
                .resolve(listOf(MediaIdentityCandidate(remote, aliases = serverAliases)))
                .mediaIds
                .getValue(remote),
        )
    }

    @Test
    fun linkDoesNotTakeAServerCopyFromAnotherPhoneFile() = runBlocking {
        database.close()
        val generatedIds = listOf("other-local-id", "local-id").map(::MediaId).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val other = MediaSourceIdentity(MediaSourceKind.Local, OTHER_CONTENT_URI)
        val local = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val otherId = registry.resolveId(other)
        assertEquals(true, registry.link(existing = other, linked = remote))
        val localId = registry.resolveId(local)

        assertEquals(false, registry.link(existing = local, linked = remote))

        assertEquals(MediaId("local-id"), localId)
        assertEquals(otherId, registry.resolveId(remote))
        assertEquals(localId, registry.resolveId(local))
    }

    @Test
    fun forgottenServerCopyLetsTheFileLinkAgain() = runBlocking {
        database.close()
        val generatedIds = listOf("local-id", "restored-id").map(::MediaId).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val local = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val deleted = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val reuploaded = MediaSourceIdentity(MediaSourceKind.Memories, (FILE_ID + 1).toString())
        val localId = registry.resolveId(local)
        assertEquals(true, registry.link(existing = local, linked = deleted))

        // The app moved the server copy to the trash, and the phone file is uploaded again.
        registry.forget(listOf(deleted))

        assertEquals(true, registry.link(existing = local, linked = reuploaded))
        assertEquals(localId, registry.resolveId(local))
        assertEquals(localId, registry.resolveId(reuploaded))
        assertEquals(MediaId("restored-id"), registry.resolveId(deleted))
    }


    @Test
    fun downloadAndForgetUpdateCopiesHeldAcrossSubscriptions() = runBlocking {
        database.close()
        openDatabase(mediaIdFactory = MediaId::generate)
        val phone = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())
        val original = localMediaItem(registry.resolveId(phone))
        val cloudId = registry.resolveId(remote)
        val before = registry.bindings.value
        assertTrue(registry.link(remote, phone))
        assertEquals(cloudId, registry.bindings.value.current(original)?.mediaId)
        assertEquals(original, before.current(original))
        registry.forget(listOf(phone))
        assertNull(registry.bindings.value.current(original))
        val restored = registry.resolveId(phone)
        assertNotEquals(cloudId, restored)
        assertEquals(restored, registry.bindings.value.current(original)?.mediaId)
    }

    @Test
    fun unknownExistingSourceIsNotLinked() = runBlocking {
        val local = MediaSourceIdentity(MediaSourceKind.Local, LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, FILE_ID.toString())

        assertEquals(false, registry.link(existing = local, linked = remote))
        assertEquals(MediaId("first-persistent-id"), registry.resolveId(remote))
    }

    private fun openDatabase(
        mediaIdFactory: () -> MediaId = { MediaId("first-persistent-id") },
    ) {
        database = Room.databaseBuilder(
            context,
            NextGalleryDatabase::class.java,
            DATABASE_NAME,
        ).fallbackToDestructiveMigration(true).build()
        registry = RoomMediaIdentityRegistry(database, mediaIdFactory)
        cacheRepository = TimelineCacheRepository(
            database = database,
            identityRegistry = registry,
        )
    }

    private suspend fun RoomMediaIdentityRegistry.resolveId(source: MediaSourceIdentity): MediaId =
        resolveIds(listOf(source)).getValue(source)

    private suspend fun RoomMediaIdentityRegistry.resolveIds(
        sources: List<MediaSourceIdentity>,
    ): Map<MediaSourceIdentity, MediaId> = resolve(
        sources.map { source -> MediaIdentityCandidate(source = source, aliases = emptySet()) },
    ).mediaIds

    private fun snapshot(item: MediaItem) = TimelineSnapshotAssembler.assemble(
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
        days = listOf(TimelineDay(dayId = DAY_ID, count = 1)),
        mediaItems = listOf(item),
        loadedDayIds = setOf(DAY_ID),
    )

    private fun mediaItem(mediaId: MediaId) = MediaItem(
        mediaId = mediaId,
        dayId = DAY_ID,
        displayName = "IMG_0042.jpg",
        mimeType = "image/jpeg",
        width = 4032,
        height = 3024,
        etag = "etag-42",
        livePhotoId = null,
        auid = "auid-42",
        buid = "buid-42",
        sharedBy = null,
        takenAtEpochSeconds = 1_717_100_000L,
        isVideo = false,
        videoDurationSeconds = null,
        isFavorite = false,
        isHidden = false,
        assetRef = MediaAssetRef.MemoriesFile(photoFileId = FILE_ID),
    )

    private fun localMediaItem(mediaId: MediaId) = mediaItem(mediaId).copy(
        auid = "shared-auid",
        assetRef = MediaAssetRef.LocalContent(
            contentUri = LOCAL_CONTENT_URI,
            modifiedAtEpochSeconds = 1_717_100_000L,
            sizeBytes = 1,
        ),
    )

    private companion object {
        const val LOCAL_CONTENT_URI = "content://media/external/images/media/42"
        const val OTHER_CONTENT_URI = "content://media/external/images/media/43"
        const val DATABASE_NAME = "room-media-identity-registry-test.db"
        const val DAY_ID = 19_870
        const val FILE_ID = 42L

        val credentials = AccountCredentials(
            serverUrl = "https://cloud.example.test",
            loginName = "test-user",
            appPassword = "test-password",
            userId = "test-user",
        )
    }
}
