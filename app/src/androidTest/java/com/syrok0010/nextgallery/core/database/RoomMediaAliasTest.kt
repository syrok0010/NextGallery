package com.syrok0010.nextgallery.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.syrok0010.nextgallery.core.media.MediaAlias
import com.syrok0010.nextgallery.core.media.MediaAliasKind
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMediaAliasTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: NextGalleryDatabase
    private lateinit var registry: RoomMediaIdentityRegistry
    private val remote = MediaSourceIdentity.Remote(42)
    private val local = MediaSourceIdentity.Local("content://media/1")
    private val oldAuid = MediaAlias(MediaAliasKind.Auid, "old-auid")
    private val newAuid = MediaAlias(MediaAliasKind.Auid, "new-auid")
    private val oldBuid = MediaAlias(MediaAliasKind.Buid, "old-buid")
    private val newBuid = MediaAlias(MediaAliasKind.Buid, "new-buid")

    @Before
    fun setUp() {
        context.deleteDatabase(DATABASE_NAME)
        openDatabase()
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun conflictKeysKeepLocalAndRemoteCopiesDistinctAcrossReopenAndCleanup() = runBlocking {
        val phone = MediaSourceIdentity.Local(Long.MAX_VALUE.toString())
        val cloud = MediaSourceIdentity.Remote(Long.MAX_VALUE)
        resolve(local, oldAuid)
        resolve(remote, oldBuid)
        val phoneId = resolve(phone, oldAuid)
        val cloudId = resolve(cloud, oldBuid)
        assertNotEquals(phoneId, cloudId)

        database.close()
        openDatabase()
        assertEquals(setOf(phone, cloud), registry.conflicts().map { it.source }.toSet())
        assertEquals(cloudId, database.mediaIdentityDao().find(cloud)?.identity?.mediaId)
        assertEquals(phoneId, resolve(phone))
        assertEquals(cloud, registry.conflicts().single().source)
        registry.forget(listOf(cloud))
        assertTrue(registry.conflicts().isEmpty())
        assertEquals(phoneId, database.mediaIdentityDao().find(phone)?.identity?.mediaId)
    }

    @Test
    fun remoteAuidChangesKeepExactIdentityAndReplaceMatchingAlias() =
        runBlocking {
            val remoteId = resolve(remote, oldAuid)
            assertEquals(remoteId, resolve(remote, newAuid))
            assertNotEquals(remoteId, resolve(local, oldAuid))
            assertEquals(remoteId, resolve(remote, newAuid))

            val freshLocal = local.copy(uri = "content://media/2")
            val matchedId = resolve(freshLocal, newAuid)
            assertEquals(matchedId, resolve(remote, newAuid))
            assertTrue(registry.conflicts().isEmpty())
        }

    @Test
    fun localBuidChangesKeepExactIdentityAndReplaceMatchingAlias() =
        runBlocking {
            val localId = resolve(local, oldBuid)
            assertEquals(localId, resolve(local, newBuid))
            assertNotEquals(localId, resolve(remote, oldBuid))
            assertEquals(localId, resolve(remote.copy(fileId = 43), newBuid))
        }

    @Test
    fun obsoleteAliasesAreRemovedBeforeMatchingOtherCandidatesInSameBatch() =
        runBlocking {
            val remoteId = resolve(remote, oldAuid)
            val result = registry.resolve(
                listOf(
                    candidate(local, oldAuid),
                    candidate(remote, newAuid),
                ),
            )
            assertEquals(remoteId, result.mediaIds.getValue(remote))
            assertNotEquals(remoteId, result.mediaIds.getValue(local))
        }

    @Test
    fun rejectedAliasDoesNotBlockAnotherMatchInTheSamePageOrAfterReopen() =
        runBlocking {
            val second = local.copy(uri = "content://media/2")
            val next = remote.copy(fileId = 43)
            val firstId = resolve(local, oldBuid)
            val secondId = resolve(second, newBuid)
            val existingId = resolve(remote, oldAuid)
            val page =
                listOf(candidate(next, oldAuid, newBuid), candidate(remote, oldAuid, oldBuid))
            val resolved = registry.resolve(page)
            assertEquals(existingId, resolved.mediaIds[remote])
            assertEquals(secondId, resolved.mediaIds[next])
            assertEquals(
                setOf(firstId, existingId),
                registry.conflicts().single().conflictingMediaIds,
            )

            database.close()
            openDatabase()
            assertEquals(
                secondId,
                database.mediaIdentityDao().byAuid(listOf(oldAuid.value)).single().identity.mediaId,
            )
            assertEquals(resolved.mediaIds, registry.resolve(page.reversed()).mediaIds)
        }

    @Test
    fun conflictingKnownCopiesDoNotChangeTheNextMatchAfterReopen() = runBlocking {
        val first = remote.copy(fileId = 41)
        val third = remote.copy(fileId = 43)
        val other = local.copy(uri = "content://media/2")
        fun auid(value: String) = MediaAlias(MediaAliasKind.Auid, value)
        fun buid(value: String) = MediaAlias(MediaAliasKind.Buid, value)
        resolve(local, auid("C"), buid("Y"))
        val otherId = resolve(other, auid("Z"), buid("D"))
        val firstId = resolve(first, auid("A"), buid("F"))
        resolve(remote, auid("X"), buid("B"))
        val page = listOf(
            candidate(first, auid("A"), buid("B")),
            candidate(remote, auid("C"), buid("B")),
            candidate(third, auid("A"), buid("D")),
        )
        val result = registry.resolve(page)
        assertEquals(setOf(firstId, otherId), result.conflicts.getValue(third).conflictingMediaIds)
        assertNotEquals(otherId, result.mediaIds[third])
        database.close()
        openDatabase()
        assertEquals(result.mediaIds, registry.resolve(page.reversed()).mediaIds)
        assertEquals(firstId, database.mediaIdentityDao().byAuid(listOf("A")).single().identity.mediaId)
    }

    @Test
    fun linkedCopiesRetainSharedAliasUntilBothCopiesStopObservingIt() =
        runBlocking {
            val localId = resolve(local, oldAuid, oldBuid)
            assertTrue(registry.link(local, remote))
            assertEquals(localId, resolve(remote, oldAuid, oldBuid))

            assertEquals(localId, resolve(remote, newAuid, newBuid))
            assertEquals(
                listOf(
                    local.uri,
                ),
                database.mediaIdentityDao().byAuid(listOf(oldAuid.value)).map {
                    it.identity.localUri
                },
            )
            assertEquals(
                listOf(
                    local.uri,
                ),
                database.mediaIdentityDao().byBuid(listOf(oldBuid.value)).map {
                    it.identity.localUri
                },
            )
            assertEquals(localId, resolve(local, newAuid, newBuid))
            assertTrue(
                database.mediaIdentityDao().byAuid(listOf(oldAuid.value)).isEmpty(),
            )
            assertTrue(
                database.mediaIdentityDao().byBuid(listOf(oldBuid.value)).isEmpty(),
            )

            assertNotEquals(
                localId,
                resolve(local.copy(uri = "content://media/3"), oldAuid, oldBuid),
            )
            assertEquals(localId, resolve(remote, newAuid, newBuid))
        }

    @Test
    fun emptyObservationsRetireBothAliasesWithoutBreakingExplicitLink() =
        runBlocking {
            val localId = resolve(local)
            assertTrue(registry.link(local, remote))
            resolve(remote, oldAuid, oldBuid)
            assertEquals(localId, resolve(remote))
            assertNotEquals(
                localId,
                resolve(local.copy(uri = "content://media/2"), oldAuid, oldBuid),
            )
            assertEquals(localId, resolve(local))
        }

    @Test
    fun exactLinkSurvivesConflictWhileObsoleteAliasesAreRetired() =
        runBlocking {
            val localId = resolve(local)
            assertTrue(registry.link(local, remote))
            resolve(remote, oldAuid)
            val otherLocal = local.copy(uri = "content://media/2")
            val otherId = resolve(otherLocal, newAuid)

            assertEquals(localId, resolve(remote, newAuid))
            assertEquals(setOf(localId, otherId), registry.conflicts().single().conflictingMediaIds)
            assertNotEquals(localId, resolve(local.copy(uri = "content://media/3"), oldAuid))
            assertEquals(localId, resolve(local))
            assertEquals(localId, resolve(remote, newAuid))
        }

    @Test
    fun replacingAliasesSurvivesReopenAndRepeatedIndexingIsIdempotent() =
        runBlocking {
            val localId = resolve(local)
            assertTrue(registry.link(local, remote))
            resolve(remote, oldAuid, oldBuid)
            resolve(remote, newAuid, newBuid)
            database.close()
            openDatabase()

            repeat(3) {
                assertEquals(localId, resolve(remote, newAuid, newBuid))
            }
            database.close()
            openDatabase()
            assertNotEquals(
                localId,
                resolve(local.copy(uri = "content://media/2"), oldAuid, oldBuid),
            )
            assertEquals(
                listOf(
                    remote.fileId,
                ),
                database.mediaIdentityDao().byAuid(listOf(newAuid.value)).map {
                    it.identity.fileId
                },
            )
            assertEquals(
                listOf(
                    remote.fileId,
                ),
                database.mediaIdentityDao().byBuid(listOf(newBuid.value)).map {
                    it.identity.fileId
                },
            )
            assertEquals(localId, resolve(local))
            assertEquals(localId, resolve(remote, newAuid, newBuid))
            assertTrue(registry.conflicts().isEmpty())
        }

    @Test
    fun aliasesOfAlreadyIndexedRemoteCopyFollowExplicitLinkAndCanBeRetired() =
        runBlocking {
            val remoteId = resolve(remote, oldAuid, oldBuid)
            val localId = resolve(local)
            assertNotEquals(remoteId, localId)

            assertTrue(registry.link(local, remote))
            assertEquals(
                listOf(
                    localId.value,
                ),
                database.mediaIdentityDao().byAuid(listOf(oldAuid.value)).map {
                    it.identity.mediaId.value
                },
            )
            assertEquals(
                listOf(
                    localId.value,
                ),
                database.mediaIdentityDao().byBuid(listOf(oldBuid.value)).map {
                    it.identity.mediaId.value
                },
            )
            resolve(remote, newAuid, newBuid)

            assertTrue(
                database.mediaIdentityDao().byAuid(listOf(oldAuid.value)).isEmpty(),
            )
            assertTrue(
                database.mediaIdentityDao().byBuid(listOf(oldBuid.value)).isEmpty(),
            )
            assertNotEquals(
                localId,
                resolve(local.copy(uri = "content://media/3"), oldAuid, oldBuid),
            )
            assertEquals(localId, resolve(remote, newAuid, newBuid))
        }

    private fun openDatabase() {
        database = Room
            .databaseBuilder(
                context,
                NextGalleryDatabase::class.java,
                DATABASE_NAME,
            ).build()
        registry = RoomMediaIdentityRegistry(database)
    }

    private fun candidate(source: MediaSourceIdentity, vararg aliases: MediaAlias) =
        MediaIdentityCandidate(source, aliases = aliases.toSet())

    private suspend fun resolve(source: MediaSourceIdentity, vararg aliases: MediaAlias): MediaId =
        registry.resolve(listOf(candidate(source, *aliases))).mediaIds.getValue(source)

    private companion object {
        const val DATABASE_NAME = "room-media-alias-test.db"
    }
}
