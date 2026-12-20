package com.syrok0010.nextgallery.feature.favorites

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.network.memories.MemoriesPhotoDto
import com.syrok0010.nextgallery.feature.library.CanonicalMediaLibrary
import com.syrok0010.nextgallery.feature.library.FavoriteChanges
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.toMemoriesMediaItem
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CloudFavoritesTest {
    private val library = MediaLibraryIndex()
    private val cached = mutableMapOf<Long, Boolean>()
    private val changes = FavoriteChanges(library) { cached.putAll(it) }
    private val cloud = MemoriesPhotoDto(1, 10).toMemoriesMediaItem(MediaId("cloud"))
    private val phone = MediaAssetRef.LocalContent("content://phone", null, 1)
    private val local = cloud.copy(mediaId = MediaId("local"), assetRef = phone)
    private val merged = cloud.copy(
        mediaId = MediaId("merged"),
        assetRef = MediaAssetRef.LocalFirst(phone, MediaAssetRef.MemoriesFile(2)),
    )
    private val items = listOf(cloud, local, merged)

    @Test fun `optimistic batch skips phone and duplicates and only rolls back failed files`() =
        runTest {
            library.publish(items)
            val reply = CompletableDeferred<Unit>()
            val sent = mutableListOf<Long>()
            val writer = FavoriteWriter { id, favorite ->
                assertTrue(favorite)
                sent.add(id)
                reply.await()
                if (id == 2L) throw IOException()
            }
            val favorites = CloudFavorites(library, changes, writer, backgroundScope)
            assertFalse(favorites.set(listOf(local), true))
            assertTrue(favorites.set(items + merged, true))
            runCurrent()
            assertFalse(favorites.set(items, false))
            assertEquals(setOf(1L, 2L), favorites.pending.value)
            assertEquals(mapOf(1L to true, 2L to true), cached)
            library.publish(items)
            val projected = library.applyIndexedCopies(CanonicalMediaLibrary(items))
            assertEquals(listOf(true, false, true), projected.items.map { it.isFavorite })
            reply.complete(Unit)
            runCurrent()
            assertEquals(listOf(1L, 2L), sent.sorted())
            assertTrue(favorites.failed.value)
            assertTrue(favorites.pending.value.isEmpty())
            assertEquals(mapOf(1L to true, 2L to false), cached)
            assertEquals(merged, library[merged.mediaId])
            assertEquals(cloud.copy(isFavorite = true), library[cloud.mediaId])
            assertEquals(local, library[local.mediaId])
        }

    @Test fun `album copy enriches a local slot and losing the copy removes its star`() {
        library.publish(listOf(local))
        val observed = cloud.copy(mediaId = local.mediaId, isFavorite = true)
        library.observeRemote(listOf(observed))
        val timeline = CanonicalMediaLibrary(listOf(local))
        val enriched = library.applyIndexedCopies(timeline).items.single()
        assertTrue(enriched.isFavorite)
        assertEquals(1L, enriched.remoteFileId)
        library.publish(listOf(enriched))
        library.forgetRemote(setOf(1))
        assertEquals(local, library[local.mediaId])
    }

    @Test fun `late reads cannot undo a write but a later album refresh can`() =
        runTest {
            library.observeRemote(listOf(cloud))
            val before = changes.revision
            changes.start(setOf(1), true)
            val during = changes.revision
            changes.finish(setOf(1), setOf(1), true)
            changes.reconcile(before, listOf(cloud)) { assertTrue(it.single().isFavorite) }
            assertTrue(changes.fromAlbum(during, listOf(cloud)).single().isFavorite)
            assertEquals(true, cached[1])
            assertFalse(changes.fromAlbum(changes.revision, listOf(cloud)).single().isFavorite)
            assertEquals(false, cached[1])
            assertEquals(cloud, library[cloud.mediaId])
        }

    @Test fun `failed removal restores previous value even after a stale response`() =
        runTest {
            val marked = cloud.copy(isFavorite = true)
            library.publish(listOf(marked))
            val failed = FavoriteWriter { _, value ->
                assertFalse(value)
                throw IOException()
            }
            val favorites = CloudFavorites(library, changes, failed, backgroundScope)
            val before = changes.revision
            assertTrue(favorites.set(listOf(marked), false))
            runCurrent()
            assertTrue(changes.fromAlbum(before, listOf(cloud)).single().isFavorite)
            assertEquals(true, cached[1])
            assertEquals(marked, library[marked.mediaId])
            assertTrue(favorites.failed.value)
        }

    @Test fun `cache outage does not undo a successful write or create a missing copy`() =
        runTest {
            library.publish(listOf(cloud))
            val unavailable = FavoriteChanges(library) { throw IOException() }
            val favorites =
                CloudFavorites(library, unavailable, FavoriteWriter { _, _ -> }, backgroundScope)
            assertTrue(favorites.set(listOf(cloud), true))
            runCurrent()
            assertFalse(favorites.failed.value)
            assertEquals(true, library[cloud.mediaId]?.isFavorite)
            library.forgetRemote(setOf(1))
            assertNull(library[cloud.mediaId])
            assertFalse(favorites.set(listOf(cloud), false))
        }
}
