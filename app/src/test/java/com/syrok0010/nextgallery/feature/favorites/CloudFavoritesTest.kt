package com.syrok0010.nextgallery.feature.favorites

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CloudFavoritesTest {
    private val published = mutableMapOf<Long, Boolean>()
    private val cached = mutableMapOf<Long, Boolean>()

    private fun favorites(writer: FavoriteWriter) =
        CloudFavorites(
            writer,
            publish = { ids, value -> published.putAll(ids.associateWith { value }) },
            cache = { ids, value -> cached.putAll(ids.associateWith { value }) },
        )

    @Test fun onlyConfirmedFilesReachLibraryAndCache() =
        runTest {
            val started = CompletableDeferred<Unit>()
            val reply = CompletableDeferred<Unit>()
            val favorites = favorites { id, favorite ->
                assertTrue(favorite)
                started.complete(Unit)
                reply.await()
                if (id == 2L) throw IOException()
            }
            val result = async { favorites.set(setOf(1L, 2L), true) }
            started.await()
            assertTrue(published.isEmpty())
            assertTrue(cached.isEmpty())
            reply.complete(Unit)
            assertFalse(result.await())
            assertEquals(mapOf(1L to true), published)
            assertEquals(published, cached)
        }

    @Test fun failedRemovalLeavesLibraryAndCacheUntouched() =
        runTest {
            val favorites = favorites { _, _ -> throw IOException() }
            assertFalse(favorites.set(setOf(1L), false))
            assertTrue(published.isEmpty())
            assertTrue(cached.isEmpty())
        }

    @Test fun cancellationDoesNotReportSuccessOrPublishAnUnconfirmedWrite() =
        runTest {
            val started = CompletableDeferred<Unit>()
            val favorites = favorites { _, _ ->
                started.complete(Unit)
                awaitCancellation()
            }
            val result = async { favorites.set(setOf(1L), true) }
            started.await()
            result.cancelAndJoin()
            assertTrue(published.isEmpty())
            assertTrue(cached.isEmpty())
        }

    @Test fun cacheOutageDoesNotUndoConfirmedRemoval() =
        runTest {
            val favorites = CloudFavorites(
                writer = { _, _ -> },
                publish = { ids, value -> published.putAll(ids.associateWith { value }) },
                cache = { _, _ -> throw IOException() },
            )
            assertTrue(favorites.set(setOf(1L), false))
            assertEquals(mapOf(1L to false), published)
        }
}
