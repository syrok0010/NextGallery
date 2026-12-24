package com.syrok0010.nextgallery.feature.albums

import app.cash.turbine.test
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.core.network.NextcloudFixture
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.PhotosAlbumsDavClient
import com.syrok0010.nextgallery.core.network.memories.MemoriesApiClient
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.feature.timeline.remote.InMemoryMediaIdentityRegistry
import java.net.URLDecoder
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException

class MemoriesAlbumContentsTest {
    @Test fun `all batches carry encoded cluster filter and use media identity`() = runBlocking {
        Fixture().use { fixture ->
            val batches = fixture.load()
            // Two server files with one AUID stay two objects.
            val photos = batches.flatMap { it.items }
            assertEquals(3, photos.size)
            assertEquals(setOf(1L, 2L, 3L), photos.map { it.remoteFileId }.toSet())
            assertEquals(3, photos.map { it.mediaId }.toSet().size)
            assertEquals(3, batches.last().total)
            assertEquals(2, fixture.requests.size)
            fixture.requests.forEach { request ->
                assertTrue(URLDecoder.decode(request.target, "UTF-8").contains("albums=anna/Лето & море"))
                assertEquals(Credentials.basic("fixture", "password"), request.headers["authorization"])
            }
            assertTrue(fixture.requests.last().target.contains("/days/20?"))
        }
    }

    @Test fun `a later page cannot replay old metadata over a newer observation from another album`() = runBlocking {
        Fixture().use { fixture ->
            val (first, next) = fixture.load()
            val photo = first.items.single()
            val otherAlbum = photo.copy(etag = "new")
            val library = MediaLibraryStore()
            library.observeAlbum(first.items)
            library.observeAlbum(listOf(otherAlbum))
            library.observeAlbum(next.items)
            assertEquals(otherAlbum, library.findByRemoteFileId(1L))
            assertEquals(setOf(1L, 2L, 3L), library.current.byFileId.keys)
        }
    }

    @Test fun `failed day request propagates failure after initial progress`() = runBlocking {
        Fixture(fail = true).use { fixture ->
            fixture.contents().test {
                // The day index is shown before the request for the remaining photos fails.
                val shown = awaitItem()
                assertEquals(listOf(1L), shown.items.map { it.remoteFileId })
                assertEquals(3, shown.total)
                val error = awaitError()
                assertTrue(error is HttpException)
                assertEquals(503, (error as HttpException).code())
            }
        }
    }
    private class Fixture(fail: Boolean = false) : AutoCloseable {
        private val server = NextcloudFixture { request ->
            if (request.target.contains("/days?")) {
                200 to """[{"dayid":21,"count":1,"detail":[{"fileid":1,"dayid":21,"epoch":1716768000,"size":2048}]},{"dayid":20,"count":2,"detail":[]}]"""
            } else {
                val day = """[{"fileid":2,"dayid":20,"epoch":1716768000,"size":2048},{"fileid":3,"dayid":20,"epoch":1716768000,"isvideo":1}]"""
                (if (fail) 503 else 200) to day
            }
        }
        val requests get() = server.requests
        private val credentials =
            AccountCredentials("${server.origin}/nextcloud", "fixture", "password", "fixture")

        fun contents() = MemoriesAlbums(
            credentials,
            MemoriesApiClient(server.transport) { credentials },
            PhotosAlbumsDavClient(server.transport) { credentials },
            FilesDavClient(server.transport) { credentials },
            InMemoryMediaIdentityRegistry(),
        ).loadContents(AlbumLocation.Remote("anna/Лето & море"))

        suspend fun load() = contents().toList()

        override fun close() {
            server.close()
        }
    }
}
