package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.network.NextcloudFixture
import com.syrok0010.nextgallery.core.network.Recorded
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.session.CredentialsStore
import com.syrok0010.nextgallery.core.session.SessionStore
import com.syrok0010.nextgallery.feature.library.projectMediaLibrary
import com.syrok0010.nextgallery.feature.library.seed
import com.syrok0010.nextgallery.feature.timeline.remote.InMemoryMediaIdentityRegistry
import com.syrok0010.nextgallery.feature.timeline.remote.MemoriesFiles
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDeletionTest {
    @Test fun `each local duplicate prepares only its own URI after library projection`() = runBlocking {
        val duplicates = listOf(item("first", local(1)), item("second", local(2)))
            .map { it.copy(auid = "same", buid = "same") }
        val index = MediaLibraryStore()
        index.seed(projectMediaLibrary(duplicates, emptyList()).timelineItems())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repository = MediaDeletionRepository(
                SessionStore(FixedCredentials(AccountCredentials("https://cloud.example", "anna", "password", "anna"))).requireCredentials(),
                index,
                CloudTrash { _, _ -> error("No cloud deletion expected") },
                InMemoryMediaIdentityRegistry(),
                { it },
                scope,
                RecordingUpdates(),
            )
            for ((position, duplicate) in duplicates.withIndex()) {
                val preparation = requireNotNull(repository.prepare(listOf(duplicate.mediaId)))
                assertEquals(DeletionPlan(phoneOnly = 1, cloudOnly = 0, merged = 0), preparation.plan)
                assertEquals(
                    listOf(localTarget(position + 1, duplicate.mediaId.value)),
                    preparation.confirm(DeletionScope.Everywhere, cloudAllowed = true),
                )
            }
            assertEquals(2, repository.prepare(duplicates.map { it.mediaId })?.plan?.phoneOnly)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `plan splits copies and scope only narrows objects with both copies`() {
        val preparation = checkNotNull(
            DeletionPreparation.of(
                listOf(
                    item("phone", local(1)),
                    item("cloud", MediaAssetRef.MemoriesFile(10)),
                    item("both", MediaAssetRef.LocalFirst(local(2), MediaAssetRef.MemoriesFile(20))),
                    item("video", local(3), isVideo = true),
                ),
            ),
        )
        assertEquals(DeletionPlan(phoneOnly = 2, cloudOnly = 1, merged = 1), preparation.plan)
        val photo = localTarget(1, "phone")
        val cloud = cloudTarget(10, "cloud")
        val both = DeletionTarget(MediaIdentity(MediaId("both"), phone(2).uri, 20), DeletionScope.Everywhere, isVideo = false)
        val video = localTarget(3, "video").copy(isVideo = true)
        val everywhere = preparation.confirm(DeletionScope.Everywhere, cloudAllowed = true)
        assertEquals(listOf(photo, cloud, both, video), everywhere)
        assertEquals(
            listOf(
                "content://media/external/images/media/1",
                "content://media/external/images/media/2",
                "content://media/external/video/media/3",
            ),
            everywhere.requestUris,
        )
        assertEquals(listOf(10L, 20L), everywhere.cloudDeleteIds)
        assertTrue(everywhere.none { it.requiresVerification })

        val keepCloud = both.copy(scope = DeletionScope.PhoneOnly)
        val phoneOnly = preparation.confirm(DeletionScope.PhoneOnly, cloudAllowed = true)
        assertEquals(listOf(photo, cloud, keepCloud, video), phoneOnly)
        assertEquals(listOf(10L), phoneOnly.cloudDeleteIds)
        assertEquals(listOf(keepCloud), phoneOnly.filter { it.requiresVerification })

        val cloudOnly = preparation.confirm(DeletionScope.CloudOnly, cloudAllowed = true)
        assertEquals(listOf(photo, cloud, both.copy(scope = DeletionScope.CloudOnly), video), cloudOnly)
        assertEquals(listOf("content://media/external/images/media/1", "content://media/external/video/media/3"), cloudOnly.requestUris)
        assertEquals(listOf(10L, 20L), cloudOnly.cloudDeleteIds)

        val offline = preparation.confirm(DeletionScope.Everywhere, cloudAllowed = false)
        assertEquals(listOf(photo, keepCloud, video), offline)
        assertTrue(offline.cloudDeleteIds.isEmpty())
        assertEquals(listOf(keepCloud), offline.filter { it.requiresVerification })
        assertEquals(listOf(photo, video), preparation.confirm(DeletionScope.CloudOnly, cloudAllowed = false))
    }

    @Test fun `files URIs are rewritten to typed collections, other URIs are kept`() {
        assertEquals(
            "content://media/external_primary/video/media/7",
            mediaStoreItemUri("content://media/external_primary/file/7", isVideo = true),
        )
        assertEquals(
            "content://media/external/images/media/7",
            mediaStoreItemUri("content://media/external/images/media/7", isVideo = false),
        )
        assertEquals(
            "content://other/file/7",
            mediaStoreItemUri("content://other/file/7", isVideo = false),
        )
    }

    @Test fun `repository skips objects gone from the library and keeps the prepared copies stable`() = runBlocking {
        NextcloudFixture(::server).use { fixture ->
            val index = MediaLibraryStore()
            index.seed(listOf(item("both", MediaAssetRef.LocalFirst(local(2), MediaAssetRef.MemoriesFile(20)))))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDeletionRepository(
                    SessionStore(FixedCredentials(fixture.credentials)).requireCredentials(),
                    index,
                    MemoriesCloudTrash(fixture.dav, MemoriesFiles(fixture.memories)),
                    InMemoryMediaIdentityRegistry(),
                    { it },
                    scope,
                    RecordingUpdates(),
                )
                val preparation = repository.prepare(listOf(MediaId("both"), MediaId("gone")))
                assertEquals(DeletionPlan(phoneOnly = 0, cloudOnly = 0, merged = 1), preparation?.plan)

                index.clear()

                assertEquals(
                    listOf(DeletionTarget(MediaIdentity(MediaId("both"), phone(2).uri, 20), DeletionScope.Everywhere, isVideo = false)),
                    preparation?.confirm(DeletionScope.Everywhere, cloudAllowed = true),
                )
                assertEquals(null, repository.prepare(listOf(MediaId("both"))))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun `deleter sends DAV DELETE to the uid path of each server file`() = runBlocking {
        NextcloudFixture(::server).use { fixture ->
            val trash = MemoriesCloudTrash(fixture.dav, MemoriesFiles(fixture.memories))
            assertEquals(
                listOf(true, true, false, false),
                listOf(1L, 2L, 3L, 4L).map { trash.trash(fixture.credentials, it) },
            )
            val deletes = fixture.requests.filter { it.method == "DELETE" }.map { it.decodedTarget }.sorted()
            assertEquals(
                listOf(
                    "/remote.php/dav/files/anna/Photos/Поход 1.jpg",
                    "/remote.php/dav/files/anna/Photos/Поход 2.jpg",
                    "/remote.php/dav/files/anna/Photos/Поход 3.jpg",
                ),
                deletes,
            )
            val pinned = fixture.requests.single { it.method == "DELETE" && it.decodedTarget.endsWith("Поход 1.jpg") }
            assertEquals("\"etag-1\"", pinned.headers["if-match"])
        }
    }

    @Test fun `a file replaced at the same path is not deleted`() = runBlocking {
        NextcloudFixture { request ->
            when {
                request.target.startsWith("/apps/memories/api/image/info/") ->
                    200 to """{"filename":"/Photos/a.jpg","basename":"a.jpg","etag":"old"}"""
                request.method == "DELETE" && request.headers["if-match"] == "\"old\"" -> 412 to ""
                else -> 204 to ""
            }
        }.use { fixture ->
            assertEquals(
                false,
                MemoriesCloudTrash(fixture.dav, MemoriesFiles(fixture.memories)).trash(fixture.credentials, 1),
            )
        }
    }

    @Test fun `repository reports phone and cloud results for queued requests`() = runBlocking {
        NextcloudFixture(::server).use { fixture ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val sessions = SessionStore(FixedCredentials(fixture.credentials))
                val repository = MediaDeletionRepository(
                    sessions.requireCredentials(),
                    MediaLibraryStore(),
                    CloudTrash { _, fileId -> fileId != 3L },
                    InMemoryMediaIdentityRegistry(),
                    { it.drop(1) },
                    scope,
                    RecordingUpdates(),
                )
                repository.delete(listOf(localTarget(8), localTarget(9), cloudTarget(1), cloudTarget(3)))
                // Queued behind the first; its result adds to the one not shown yet.
                repository.delete(listOf(cloudTarget(2)))
                withTimeout(5_000) { repository.state.first { it.running == null } }
                assertEquals(
                    DeletionResult(
                        phoneTrashed = 1,
                        cloud = CloudDeleteResult(deleted = 2, failed = 1),
                        phoneFailed = 1,
                    ),
                    repository.state.value.unseen,
                )
                assertEquals("progress ends with the queue", null, repository.state.value.running)
                repository.consume()
                assertEquals(null, repository.state.value.unseen)
                repository.delete(listOf(cloudTarget(1)))
                assertEquals(
                    DeletionResult(phoneTrashed = 0, cloud = CloudDeleteResult(deleted = 1, failed = 0)),
                    withTimeout(5_000) { repository.state.map { it.unseen }.filterNotNull().first() },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun `a deleted copy is no longer linked to the other copy`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val identities = InMemoryMediaIdentityRegistry()
            val cloudDeleted = phoneCopyLinkedTo(identities, 1)
            val cloudFailed = phoneCopyLinkedTo(identities, 3)
            phoneCopyLinkedTo(identities, 5)
            phoneCopyLinkedTo(identities, 7)
            val repository = MediaDeletionRepository(
                SessionStore(
                    FixedCredentials(AccountCredentials("https://cloud.example", "anna", "password", "anna")),
                ).requireCredentials(),
                MediaLibraryStore(),
                CloudTrash { _, fileId -> fileId != 3L },
                identities,
                // Phone copy 7 did not move to the trash.
                { uris -> uris.filterNot { it.endsWith("/7") } },
                scope,
                RecordingUpdates(),
            )
            repository.delete(listOf(cloudTarget(1), cloudTarget(3)))
            repository.delete(listOf(localTarget(5), localTarget(7)))
            withTimeout(5_000) { repository.state.first { it.running == null } }

            // The phone file uploaded again links to the new copy; a copy still on the server stays.
            assertEquals(true, identities.link(cloudDeleted, memories(11)))
            assertEquals(false, identities.link(cloudFailed, memories(13)))
            // The same for a cloud copy whose phone copy went to the trash.
            assertEquals(true, identities.link(memories(5), phone(15)))
            assertEquals(false, identities.link(memories(7), phone(17)))
        } finally {
            scope.cancel()
        }
    }

    private suspend fun phoneCopyLinkedTo(
        identities: InMemoryMediaIdentityRegistry,
        id: Long,
    ): MediaSourceIdentity {
        val phone = phone(id)
        identities.resolve(listOf(MediaIdentityCandidate(source = phone, aliases = emptySet())))
        assertEquals(true, identities.link(phone, memories(id)))
        return phone
    }

    private fun phone(id: Long) = MediaSourceIdentity.Local("content://media/external/file/$id")

    private fun memories(fileId: Long) = MediaSourceIdentity.Remote(fileId)

    private fun localTarget(id: Int, name: String = "phone-$id") =
        DeletionTarget(MediaIdentity(MediaId(name), phone(id.toLong()).uri), DeletionScope.PhoneOnly, isVideo = false)

    private fun cloudTarget(id: Long, name: String = "m$id") =
        DeletionTarget(MediaIdentity(MediaId(name), fileId = id), DeletionScope.CloudOnly, isVideo = false)

    @Test fun `progress marks queued media ids until the queue is done`() = runBlocking {
        val release = CountDownLatch(1)
        NextcloudFixture { request ->
            release.await()
            server(request)
        }.use { fixture ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repository = MediaDeletionRepository(
                    SessionStore(FixedCredentials(fixture.credentials)).requireCredentials(),
                    MediaLibraryStore(),
                    CloudTrash { _, fileId ->
                        release.await()
                        fileId != 3L
                    },
                    InMemoryMediaIdentityRegistry(),
                    { it },
                    scope,
                    RecordingUpdates(),
                )
                repository.delete(listOf(cloudTarget(1), cloudTarget(3)))
                repository.delete(
                    listOf(DeletionTarget(MediaIdentity(MediaId("m2"), phone(8).uri, 2), DeletionScope.Everywhere, isVideo = false)),
                )
                assertEquals(
                    DeletionProgress(
                        queued = listOf(MediaId("m1"), MediaId("m3"), MediaId("m2")),
                        total = 3,
                        processed = 0,
                        requests = 2,
                    ),
                    repository.state.value.running,
                )
                release.countDown()
                withTimeout(5_000) { repository.state.first { it.running == null } }
                assertEquals(
                    DeletionResult(phoneTrashed = 1, cloud = CloudDeleteResult(deleted = 2, failed = 1)),
                    repository.state.value.unseen,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun `a file named again by a queued deletion stays marked until that one ends too`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val gates = listOf(CountDownLatch(1), CountDownLatch(1))
        try {
            val calls = AtomicInteger()
            val repository = MediaDeletionRepository(
                SessionStore(FixedCredentials(AccountCredentials("https://cloud.example", "anna", "password", "anna"))).requireCredentials(),
                MediaLibraryStore(),
                // Each request waits for its own gate, so the second is queued while the first runs.
                CloudTrash { _, _ ->
                    gates[calls.getAndIncrement()].await()
                    true
                },
                InMemoryMediaIdentityRegistry(),
                { it },
                scope,
                RecordingUpdates(),
            )

            repository.delete(listOf(cloudTarget(1)))
            repository.delete(listOf(cloudTarget(1)))
            gates[0].countDown()
            withTimeout(5_000) { repository.state.first { it.running?.requests == 1 } }

            assertEquals(setOf(MediaId("m1")), repository.state.value.running?.mediaIds)
            gates[1].countDown()
            withTimeout(5_000) { repository.state.first { it.running == null } }
            assertEquals(null, repository.state.value.running)
        } finally {
            gates.forEach { it.countDown() }
            scope.cancel()
        }
    }

    @Test fun `a phone-only deletion counts as running and marks its tile until the trash is checked`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val checked = CountDownLatch(1)
        try {
            val repository = MediaDeletionRepository(
                SessionStore(FixedCredentials(AccountCredentials("https://cloud.example", "anna", "password", "anna"))).requireCredentials(),
                MediaLibraryStore(),
                CloudTrash { _, _ -> error("no cloud copy to delete") },
                InMemoryMediaIdentityRegistry(),
                { uris ->
                    checked.await()
                    uris
                },
                scope,
                RecordingUpdates(),
            )

            repository.delete(
                listOf(localTarget(5)),
            )

            // A running operation keeps logout, which ends the process, disabled.
            val shown = withTimeout(5_000) { repository.operations.first { it.isNotEmpty() } }.single()
            assertTrue(shown.running)
            assertEquals("delete_progress_phone", resourceName(shown.title))
            assertEquals(listOf(MediaId("phone-5")), shown.media.map { it.mediaId })
            checked.countDown()
            withTimeout(5_000) { repository.state.first { it.running == null } }
            assertEquals(null, repository.state.value.running)
        } finally {
            checked.countDown()
            scope.cancel()
        }
    }

    @Test fun `permanent local deletion delegates confirmed sources to the local updater`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val updates = RecordingUpdates()
            val repository = MediaDeletionRepository(
                SessionStore(FixedCredentials(AccountCredentials("https://cloud.example", "anna", "password", "anna"))).requireCredentials(),
                MediaLibraryStore(),
                CloudTrash { _, _ -> error("no cloud copy to delete") },
                InMemoryMediaIdentityRegistry(),
                { error("permanent deletion does not check the trash") },
                scope,
                updates,
            )

            repository.deleteLocalCopies(listOf(localTarget(5)))
            val result = withTimeout(5_000) {
                repository.state.map { it.unseen }.filterNotNull().first()
            }
            assertEquals(1, result.phoneTrashed)
            assertEquals(setOf(phone(5).uri), updates.local)
            withTimeout(5_000) { repository.state.first { it.running == null } }
            assertEquals(null, repository.state.value.running)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `an unreadable phone trash check counts the confirmed copies as trashed`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val updates = RecordingUpdates()
            val repository = MediaDeletionRepository(
                SessionStore(FixedCredentials(AccountCredentials("https://cloud.example", "anna", "password", "anna"))).requireCredentials(),
                MediaLibraryStore(),
                CloudTrash { _, _ -> true },
                InMemoryMediaIdentityRegistry(),
                { error("MediaStore did not answer") },
                scope,
                updates,
            )

            repository.delete(
                listOf(localTarget(5), localTarget(7), cloudTarget(1)),
            )

            // The user confirmed the system dialog, so the phone half is not reported as failed.
            assertEquals(
                DeletionResult(phoneTrashed = 2, cloud = CloudDeleteResult(deleted = 1, failed = 0), phoneFailed = 0),
                withTimeout(5_000) { repository.state.map { it.unseen }.filterNotNull().first() },
            )
            assertEquals(emptySet<String>(), updates.local)
            assertEquals(1, updates.refreshes)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `only confirmed cloud deletions leave the library`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val updates = RecordingUpdates()
            val repository = MediaDeletionRepository(
                SessionStore(FixedCredentials(AccountCredentials("https://cloud.example", "anna", "password", "anna"))).requireCredentials(),
                MediaLibraryStore(),
                CloudTrash { _, fileId -> fileId == 1L },
                InMemoryMediaIdentityRegistry(),
                { it },
                scope,
                updates,
            )

            repository.delete(listOf(cloudTarget(1), cloudTarget(2)))

            withTimeout(5_000) { repository.state.first { it.running == null } }
            assertEquals(setOf(1L), updates.remote)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `cloud deletion batches identity forget once after remote updates`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val events = mutableListOf<String>()
            val delegate = InMemoryMediaIdentityRegistry()
            val trackingIdentities = object : com.syrok0010.nextgallery.core.media.MediaIdentityRegistry by delegate {
                override suspend fun forget(sources: Collection<MediaSourceIdentity>) {
                    events += "forget:${sources.size}"
                    delegate.forget(sources)
                }
            }
            val updates = object : DeletionUpdates {
                override suspend fun removeLocalCopies(uris: Set<String>) = Unit
                override suspend fun removeRemoteCopies(fileIds: Set<Long>) {
                    events += "removeRemote:${fileIds.sorted()}"
                }
                override fun refreshLocal() = Unit
            }
            val repository = MediaDeletionRepository(
                SessionStore(
                    FixedCredentials(AccountCredentials("https://cloud.example", "anna", "password", "anna")),
                ).requireCredentials(),
                MediaLibraryStore(),
                CloudTrash { _, fileId -> fileId != 3L },
                trackingIdentities,
                { it },
                scope,
                updates,
            )

            repository.delete(listOf(cloudTarget(1), cloudTarget(2), cloudTarget(3), cloudTarget(4)))

            withTimeout(5_000) { repository.state.first { it.running == null } }
            assertEquals(listOf("removeRemote:[1, 2, 4]", "forget:3"), events)
        } finally {
            scope.cancel()
        }
    }


    private fun resourceName(text: com.syrok0010.nextgallery.core.ui.UiText): String {
        val id = (text as com.syrok0010.nextgallery.core.ui.UiText.Resource).id
        return com.syrok0010.nextgallery.R.string::class.java.fields
            .single { it.getInt(null) == id }
            .name
    }

    private fun server(request: Recorded) =
        when {
            request.target.startsWith("/apps/memories/api/image/info/") -> {
                val id = request.target.substringAfterLast('/').toLong()
                if (id == 4L) {
                    500 to ""
                } else {
                    200 to """{"filename":"/Photos/Поход $id.jpg","basename":"Поход $id.jpg","etag":"etag-$id"}"""
                }
            }
            request.method == "DELETE" && request.decodedTarget.endsWith("Поход 2.jpg") -> 404 to ""
            request.method == "DELETE" && request.decodedTarget.endsWith("Поход 3.jpg") -> 423 to ""
            request.method == "DELETE" -> 204 to ""
            else -> 404 to ""
        }

    private class FixedCredentials(private val credentials: AccountCredentials?) : CredentialsStore {
        override fun load() = credentials
        override fun save(credentials: AccountCredentials) = Unit
    }

    private fun local(id: Long) = MediaAssetRef.LocalContent("content://media/external/file/$id", 1, 1)

    private fun item(id: String, asset: MediaAssetRef, isVideo: Boolean = false) =
        MediaItem(
            mediaId = MediaId(id),
            dayId = 1,
            displayName = "$id.jpg",
            mimeType = "image/jpeg",
            width = null,
            height = null,
            etag = null,
            livePhotoId = null,
            auid = null,
            buid = null,
            sharedBy = null,
            takenAtEpochSeconds = 1,
            isVideo = isVideo,
            videoDurationSeconds = null,
            isFavorite = false,
            isHidden = false,
            assetRef = asset,
        )
}

private class RecordingUpdates : DeletionUpdates {
    val local = mutableSetOf<String>()
    val remote = mutableSetOf<Long>()
    var refreshes = 0
    override suspend fun removeLocalCopies(uris: Set<String>) { local += uris }
    override suspend fun removeRemoteCopies(fileIds: Set<Long>) { remote += fileIds }
    override fun refreshLocal() { refreshes++ }
}
