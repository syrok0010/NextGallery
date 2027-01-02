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
import com.syrok0010.nextgallery.core.media.MediaIdentityChange
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.feature.library.MediaLibraryProjection
import com.syrok0010.nextgallery.feature.library.local.LocalMediaProjectionRepository
import com.syrok0010.nextgallery.feature.library.projectMediaLibrary
import com.syrok0010.nextgallery.feature.timeline.MemoriesConfig
import com.syrok0010.nextgallery.feature.timeline.TimelineDay
import com.syrok0010.nextgallery.feature.timeline.TimelineSnapshotAssembler
import com.syrok0010.nextgallery.feature.timeline.persistence.TimelineCacheRepository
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
    private lateinit var identityDatabase: MediaIdentityDatabase
    private lateinit var registry: RoomMediaIdentityRegistry
    private lateinit var cacheRepository: TimelineCacheRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE_NAME)
        context.deleteDatabase(IDENTITY_DATABASE_NAME)
        openDatabase()
    }

    @After
    fun tearDown() {
        closeDatabases()
        context.deleteDatabase(DATABASE_NAME)
        context.deleteDatabase(IDENTITY_DATABASE_NAME)
    }

    @Test
    fun localContentUriKeepsMediaIdAcrossRegistryInstances() = runBlocking {
        val local = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val first = registry.resolveId(local)

        closeDatabases()
        openDatabase(mediaIdFactory = { error("Existing local identity must not generate a new MediaId") })

        assertEquals(first, registry.resolveId(local))
    }

    @Test
    fun localDuplicatesKeepDistinctIdsAndExactCloudLinkAcrossBatchesAndReopen() = runBlocking {
        closeDatabases()
        openDatabase(mediaIdFactory = MediaId::generate)
        val aliases = setOf(
            MediaAlias(MediaAliasKind.Auid, "shared-auid"),
            MediaAlias(MediaAliasKind.Buid, "shared-buid"),
        )
        val first = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val second = MediaSourceIdentity.Local(OTHER_CONTENT_URI)
        val remote = MediaSourceIdentity.Remote(FILE_ID)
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
        LocalMediaProjectionRepository(database, registry).saveLocalMediaBatch(listOf(firstItem, secondItem))
        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(secondId)))

        closeDatabases()
        openDatabase(mediaIdFactory = { error("Persisted identities must remain stable") })
        val reindexed = registry.resolve(listOf(secondCandidate, firstCandidate)).mediaIds
        assertEquals(firstId, reindexed.getValue(first))
        assertEquals(secondId, reindexed.getValue(second))
        val locals = LocalMediaProjectionRepository(database, registry).loadLocalMediaProjection()
        val cloud = requireNotNull(cacheRepository.loadTimelineSnapshot(credentials)).items
        val library = projectMediaLibrary(locals, cloud)
        assertEquals(2, library.timelineItems().size)
        assertEquals(firstItem.assetRef, library.timelineItems().single { it.mediaId == firstId }.assetRef)
        assertEquals(
            secondItem.assetRef,
            (library.timelineItems().single { it.mediaId == secondId }.assetRef as MediaAssetRef.LocalFirst).local,
        )
    }

    @Test
    fun cacheDatabaseRebuildPreservesExactIdentitiesAndLinks() = runBlocking {
        closeDatabases()
        openDatabase(mediaIdFactory = MediaId::generate)
        val local = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity.Remote(FILE_ID)
        val id = registry.resolveId(local)
        assertTrue(registry.link(local, remote))

        LocalMediaProjectionRepository(database, registry).saveLocalMediaBatch(listOf(localMediaItem(id)))
        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(id)))

        // Simulate a destructive schema reset of the cache database: projections are wiped,
        // while the durable identity store retains exact IDs and links for active transfers.
        database.openHelper.writableDatabase.version = 1
        closeDatabases()
        openDatabase(mediaIdFactory = { error("Cache rebuild must not lose exact identities") })

        assertTrue(LocalMediaProjectionRepository(database, registry).loadLocalMediaProjection().isEmpty())
        assertNull(cacheRepository.loadTimelineSnapshot(credentials))
        assertEquals(
            MediaIdentity(id, LOCAL_CONTENT_URI, FILE_ID),
            identityDatabase.mediaIdentityDao().find(local)?.toIdentity(),
        )
        assertEquals(id, registry.resolveId(local))
        assertEquals(id, registry.resolveId(remote))
    }

    @Test
    fun sourceIdentityIsStableAndScopedBySource() = runBlocking {
        closeDatabases()
        val generatedIds = listOf(MediaId("remote-id"), MediaId("local-id")).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val remote = MediaSourceIdentity.Remote(42)
        val local = MediaSourceIdentity.Local("42")

        val first = registry.resolveIds(listOf(remote, local))

        closeDatabases()
        openDatabase(mediaIdFactory = { error("Existing identities must not generate new MediaIds") })

        assertEquals(first, registry.resolveIds(listOf(remote, local)))
        assertEquals(2, first.values.toSet().size)
    }

    @Test
    fun remoteMediaIdSurvivesDatabaseReopenAndNetworkRefresh() = runBlocking {
        val remote = MediaSourceIdentity.Remote(FILE_ID)
        val firstMediaId = registry.resolveId(remote)
        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(firstMediaId)))

        closeDatabases()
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
    fun bothProjectionsKeepCloudIdAfterPhoneScanAndReopen() = runBlocking {
        val sharedAlias = MediaAlias(MediaAliasKind.Auid, "shared-auid")
        val remoteSource = MediaSourceIdentity.Remote(FILE_ID)
        val remoteId = registry.resolve(
            listOf(
                MediaIdentityCandidate(
                    source = remoteSource,
                    aliases = setOf(sharedAlias),
                ),
            ),
        ).mediaIds.getValue(remoteSource)
        cacheRepository.saveTimelineSnapshot(credentials, snapshot(mediaItem(remoteId)))
        closeDatabases()
        openDatabase { error("The phone scan must keep the stored cloud ID") }
        val cached = requireNotNull(cacheRepository.loadTimelineSnapshot(credentials)).items.single()
        assertEquals(remoteId, cached.mediaId)

        val localSource = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val resolved = registry.resolve(listOf(MediaIdentityCandidate(localSource, setOf(sharedAlias))))
        val local = localMediaItem(resolved.mediaIds.getValue(localSource))
        assertEquals(remoteId, local.mediaId)
        val localRepository = LocalMediaProjectionRepository(database, registry)
        localRepository.saveLocalMediaBatch(listOf(local))
        val projected = MediaLibraryProjection.project(
            listOf(local),
            mapOf(FILE_ID to cached),
            listOf(FILE_ID),
        )
        val joined = projected.timelineItems().single()
        assertEquals(local.mediaId, joined.mediaId)
        assertEquals(local.localCopy, joined.localCopy)
        assertEquals(FILE_ID, joined.remoteFileId)
        assertEquals(
            MediaIdentity(local.mediaId, LOCAL_CONTENT_URI, FILE_ID),
            identityDatabase.mediaIdentityDao().find(localSource)?.toIdentity(),
        )
        assertTrue(projected.findByRemoteFileId(FILE_ID)?.assetRef is MediaAssetRef.LocalFirst)
        assertEquals(joined, projected.byId[remoteId])

        assertEquals(
            remoteId,
            cacheRepository.loadTimelineSnapshot(credentials)?.items?.single()?.mediaId,
        )
        assertEquals(remoteId, localRepository.loadLocalMediaProjection().single().mediaId)
    }

    @Test
    fun serverDuplicatesWithOneAliasJoinPhoneFileOnlyOnce() = runBlocking {
        val generatedIds = listOf("local-id", "second-id").map(::MediaId).iterator()
        val alias = MediaAlias(MediaAliasKind.Auid, "shared-auid")
        val local = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val first = MediaSourceIdentity.Remote(FILE_ID)
        val second = MediaSourceIdentity.Remote(FILE_ID + 1)

        closeDatabases()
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
        val phone = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val linked = MediaSourceIdentity.Remote(7)
        val other = MediaSourceIdentity.Remote(FILE_ID)
        val phoneId = registry.resolve(listOf(MediaIdentityCandidate(phone, aliases = setOf(alias))))
            .mediaIds.getValue(phone)
        assertTrue(registry.link(phone, linked))
        LocalMediaProjectionRepository(database, registry).saveLocalMediaBatch(listOf(localMediaItem(phoneId)))
        closeDatabases()
        openDatabase(mediaIdFactory = MediaId::generate)

        val local = LocalMediaProjectionRepository(database, registry).loadLocalMediaProjection()
        val remoteId = registry.resolve(listOf(MediaIdentityCandidate(other, aliases = setOf(alias))))
            .mediaIds.getValue(other)
        val remote = mediaItem(remoteId).copy(auid = alias.value)
        val library = MediaLibraryProjection.project(
            local,
            mapOf(FILE_ID to remote),
            listOf(FILE_ID),
        )
        assertEquals(2, library.timelineItems().size)
        assertNull(library.byId.getValue(phoneId).remoteFileId)
        assertEquals(remote, library.findByRemoteFileId(FILE_ID))
    }

    @Test
    fun dayRefreshUsesCommittedLinkBeforeTheLibraryCollectsIt() = runBlocking {
        closeDatabases()
        openDatabase(mediaIdFactory = MediaId::generate)
        val phone = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity.Remote(FILE_ID)
        val local = localMediaItem(registry.resolveId(phone))
        val cloud = mediaItem(registry.resolveId(remote))
        val store = MediaLibraryStore(registry)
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
        closeDatabases()
        val generatedIds = listOf(MediaId("local-id"), MediaId("remote-id")).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val local = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity.Remote(FILE_ID)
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
        closeDatabases()
        openDatabase(mediaIdFactory = { error("Linked identities must not generate new MediaIds") })
        assertEquals(localId, registry.resolveId(remote))
        assertEquals(localId, registry.resolveId(local))
    }

    @Test
    fun linkDoesNotReplaceExistingServerCopy() = runBlocking {
        closeDatabases()
        val generatedIds = listOf("local-id", "early-remote-id", "first-copy-id").map(::MediaId).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val local = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val first = MediaSourceIdentity.Remote(FILE_ID)
        val second = MediaSourceIdentity.Remote(FILE_ID + 1)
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
        closeDatabases()
        val generatedIds = listOf("local-id", "early-remote-id").map(::MediaId).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val local = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity.Remote(FILE_ID)
        val serverAliases = setOf(
            MediaAlias(MediaAliasKind.Auid, "server-auid"),
            MediaAlias(MediaAliasKind.Buid, "server-buid"),
        )
        val localId = registry.resolveId(local)
        val earlyRemote = registry.resolve(listOf(MediaIdentityCandidate(remote, aliases = serverAliases)))

        assertEquals(true, registry.link(existing = local, linked = remote))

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
        closeDatabases()
        val generatedIds = listOf("other-local-id", "local-id").map(::MediaId).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val other = MediaSourceIdentity.Local(OTHER_CONTENT_URI)
        val local = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity.Remote(FILE_ID)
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
        closeDatabases()
        val generatedIds = listOf("local-id", "restored-id").map(::MediaId).iterator()
        openDatabase(mediaIdFactory = generatedIds::next)
        val local = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val deleted = MediaSourceIdentity.Remote(FILE_ID)
        val reuploaded = MediaSourceIdentity.Remote(FILE_ID + 1)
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
        closeDatabases()
        openDatabase(mediaIdFactory = MediaId::generate)
        val phone = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity.Remote(FILE_ID)
        val original = localMediaItem(registry.resolveId(phone))
        val cloudId = registry.resolveId(remote)
        val events = mutableListOf<MediaIdentityChange>()
        val unsubscribe = registry.addChangeListener { events += it }
        try {
            assertTrue(registry.link(remote, phone))
            assertEquals(
                listOf(MediaIdentityChange.Linked(phone, cloudId)),
                events,
            )
            assertEquals(cloudId, registry.resolveId(phone))
            registry.forget(listOf(phone))
            assertEquals(
                MediaIdentityChange.Forgotten(setOf(phone)),
                events.last(),
            )
            val restored = registry.resolveId(phone)
            assertNotEquals(cloudId, restored)
            assertNotEquals(original.mediaId, restored)
        } finally {
            unsubscribe()
        }
    }

    @Test
    fun unknownExistingSourceIsNotLinked() = runBlocking {
        val local = MediaSourceIdentity.Local(LOCAL_CONTENT_URI)
        val remote = MediaSourceIdentity.Remote(FILE_ID)

        assertEquals(false, registry.link(existing = local, linked = remote))
        assertEquals(MediaId("first-persistent-id"), registry.resolveId(remote))
    }

    private fun closeDatabases() {
        database.close()
        identityDatabase.close()
    }

    private fun openDatabase(
        mediaIdFactory: () -> MediaId = { MediaId("first-persistent-id") },
    ) {
        database = Room.databaseBuilder(
            context,
            NextGalleryDatabase::class.java,
            DATABASE_NAME,
        ).fallbackToDestructiveMigration(true).build()
        identityDatabase = Room.databaseBuilder(
            context,
            MediaIdentityDatabase::class.java,
            IDENTITY_DATABASE_NAME,
        ).fallbackToDestructiveMigration(true).build()
        registry = RoomMediaIdentityRegistry(identityDatabase, mediaIdFactory)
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
        const val IDENTITY_DATABASE_NAME = "room-media-identity-registry-identities-test.db"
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
