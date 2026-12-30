package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.DavFixtureServer
import com.syrok0010.nextgallery.core.network.dav.DavHttpException
import com.syrok0010.nextgallery.core.network.dav.DavRequest
import com.syrok0010.nextgallery.core.network.dav.DavResponseStub
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test

class UploadPlacementTest {
    private val phone = "phone bytes".toByteArray()
    private val path = DavFilePath.of("anna", "/Photos", "a.jpg")

    @Test fun `free name is checked and created once`() =
        runBlocking {
            Cloud().use { cloud ->
                val uploaded = cloud.place { error("No comparison needed") }

                assertEquals(UploadedFile(SELECTION, path, created = true, fileId = 1), uploaded)
                assertEquals(listOf("PROPFIND a.jpg", "PUT a.jpg"), cloud.calls())
                assertArrayEquals(phone, cloud.files.getValue("a.jpg").bytes)
            }
        }

    @Test fun `identical file under the name is linked without sending it again`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile(phone, id = 295)

                val uploaded = cloud.place()

                assertEquals(UploadedFile(SELECTION, path, created = false, fileId = 295), uploaded)
                assertEquals(HASH_CHECK, cloud.calls())
            }
        }

    @Test fun `different size moves to the next name without downloading`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile("another photo".toByteArray(), id = 7)

                val uploaded = cloud.place { error("Known size mismatch") }

                assertEquals(neighbour("a (2).jpg"), uploaded?.path)
                assertTrue(uploaded!!.created)
                assertEquals(
                    listOf("PROPFIND a.jpg", "PROPFIND a (2).jpg", "PUT a (2).jpg"),
                    cloud.calls(),
                )
                assertEquals(7L, cloud.files.getValue("a.jpg").id)
            }
        }

    @Test fun `same size with other bytes is a different file`() =
        runBlocking {
            Cloud().use { cloud ->
                // Even a full SHA-256 from a client PUT may name different bytes.
                cloud.files["a.jpg"] = StoredFile("phone bytez".toByteArray(), id = 7).apply {
                    checksum = phone.checksum()
                }

                val uploaded = cloud.place()

                assertEquals(neighbour("a (2).jpg"), uploaded?.path)
                assertEquals(
                    HASH_CHECK + listOf("PROPFIND a (2).jpg", "PUT a (2).jpg"),
                    cloud.calls(),
                )
            }
        }

    @Test fun `every comparison recalculates the digest even for an unchanged candidate`() =
        runBlocking {
            Cloud().use { cloud ->
                val first = StoredFile(phone, id = 7).apply { checksum = phone.checksum() }
                cloud.files["a.jpg"] = first
                assertEquals(7L, cloud.place()?.fileId)
                assertEquals(HASH_CHECK, cloud.calls())
                assertEquals(7L, cloud.place()?.fileId)
                assertEquals(HASH_CHECK + HASH_CHECK, cloud.calls())

                // A stale checksum carried onto another version is not evidence.
                cloud.files["a.jpg"] = StoredFile("phone bytez".toByteArray(), id = 7).apply {
                    checksum = first.checksum
                }
                assertEquals(neighbour("a (2).jpg"), cloud.place()?.path)
                assertEquals(
                    HASH_CHECK +
                        HASH_CHECK +
                        HASH_CHECK +
                        listOf(
                            "PROPFIND a (2).jpg",
                            "PUT a (2).jpg",
                        ),
                    cloud.calls(),
                )
            }
        }

    @Test fun `stale If-Match on PATCH retries the same name before deciding`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile("phone bytez".toByteArray(), id = 7)
                cloud.beforePatch = { name -> cloud.files[name] = StoredFile(phone, id = 7) }

                assertEquals(UploadedFile(SELECTION, path, false, 7), cloud.place())
                assertEquals(HASH_CHECK.dropLast(1) + HASH_CHECK, cloud.calls())
            }
        }

    @Test fun `file id can change during local hashing even with the same etag and checksum`() =
        runBlocking {
            Cloud().use { cloud ->
                val original = StoredFile(phone, id = 7)
                cloud.files["a.jpg"] = original
                var opens = 0
                val result = cloud.place {
                    opens++
                    cloud.files["a.jpg"] = StoredFile(phone, id = 9, etag = original.etag).apply {
                        checksum = original.checksum
                    }
                    phone.inputStream()
                }

                assertEquals(UploadedFile(SELECTION, path, false, 9), result)
                assertEquals(HASH_CHECK + HASH_CHECK, cloud.calls())
                assertEquals(2, opens)
            }
        }

    @Test fun `new bytes under the same id after PATCH invalidate a matching digest`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile(phone, id = 7)
                cloud.afterPatch = { name ->
                    cloud.files[name] = StoredFile("phone bytez".toByteArray(), id = 7)
                }
                val result = cloud.place()
                assertEquals(neighbour("a (2).jpg"), result?.path)
                assertEquals(
                    HASH_CHECK + HASH_CHECK + listOf("PROPFIND a (2).jpg", "PUT a (2).jpg"),
                    cloud.calls(),
                )
            }
        }

    @Test fun `denied or unusable recalculation falls back to a pinned GET`() =
        runBlocking {
            for (response in listOf(
                DavResponseStub(403),
                DavResponseStub(405),
                DavResponseStub(501),
                DavResponseStub(504),
                DavResponseStub(204),
                DavResponseStub(204, mapOf("OC-Checksum" to "SHA256:bad")),
            )) {
                Cloud().use { cloud ->
                    cloud.patchResponse = response
                    cloud.files["a.jpg"] = StoredFile(phone, id = 7)
                    assertEquals(UploadedFile(SELECTION, path, false, 7), cloud.place())
                    assertEquals(GET_CHECK, cloud.calls())
                }
            }
        }

    @Test fun `unsupported server cannot link different bytes by a client supplied checksum`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.patchResponse = DavResponseStub(405)
                cloud.files["a.jpg"] = StoredFile("phone bytez".toByteArray(), id = 7).apply {
                    checksum = phone.checksum()
                }

                assertEquals(neighbour("a (2).jpg"), cloud.place()?.path)
                assertEquals(
                    GET_CHECK + listOf("PROPFIND a (2).jpg", "PUT a (2).jpg"),
                    cloud.calls(),
                )
            }
        }

    @Test fun `a checksum outside a successful recalculation cannot link different bytes`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile("phone bytez".toByteArray(), id = 7)
                cloud.patchResponse = DavResponseStub(403, mapOf("OC-Checksum" to phone.checksum()))
                assertEquals(neighbour("a (2).jpg"), cloud.place()?.path)
                assertEquals(
                    GET_CHECK + listOf("PROPFIND a (2).jpg", "PUT a (2).jpg"),
                    cloud.calls(),
                )
            }
        }

    @Test fun `server outage during PATCH does not start a download or a second upload`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile(phone, id = 7)
                cloud.patchResponse = DavResponseStub(503)
                val error = runCatching { cloud.place() }.exceptionOrNull()
                assertEquals(503, (error as DavHttpException).code)
                assertEquals(HASH_CHECK.dropLast(1), cloud.calls())
            }
        }

    @Test fun `a failed fallback GET neither links nor creates a neighbour`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.patchResponse = DavResponseStub(405)
                cloud.files["a.jpg"] = StoredFile(phone, id = 7)
                cloud.getResponse = DavResponseStub(503, body = phone)

                val error = runCatching { cloud.place() }.exceptionOrNull()
                assertEquals(503, (error as DavHttpException).code)
                assertEquals(GET_CHECK.dropLast(1), cloud.calls())
            }
        }

    @Test fun `an unidentifiable version fails before reading either file`() =
        runBlocking {
            for (file in listOf(StoredFile(phone, id = 0), StoredFile(phone, id = 7, etag = ""))) {
                Cloud().use { cloud ->
                    cloud.files["a.jpg"] = file
                    val error = runCatching {
                        cloud.place {
                            error(
                                "Unpinned comparison",
                            )
                        }
                    }.exceptionOrNull()
                    assertEquals(UploadProblem.Unexpected, (error as UploadException).problem)
                    assertEquals(listOf("PROPFIND a.jpg"), cloud.calls())
                }
            }
        }

    @Test fun `a different id while streaming the fallback invalidates a matching GET`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.patchResponse = DavResponseStub(405)
                val original = StoredFile(phone, id = 7)
                cloud.files["a.jpg"] = original

                cloud.beforeGet = { name ->
                    cloud.files[name] = StoredFile(phone, id = 9, etag = original.etag)
                }
                val result = cloud.place()

                assertEquals(UploadedFile(SELECTION, path, false, 9), result)
                assertEquals(GET_CHECK + GET_CHECK, cloud.calls())
            }
        }

    @Test fun `short local read fails instead of moving on to another name`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile(phone, id = 7)
                val error = runCatching {
                    cloud.place {
                        phone
                            .copyOf(
                                5,
                            ).inputStream()
                    }
                }.exceptionOrNull()
                assertEquals(UploadProblem.Source, (error as UploadException).problem)
                assertEquals(listOf("PROPFIND a.jpg"), cloud.calls())
            }
        }

    @Test fun `cancelling the local digest closes the stream before another read or request`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile(phone, id = 7)
                var reads = 0
                var closed = false
                val worker = launch {
                    cloud.place {
                        object : ByteArrayInputStream(phone) {
                            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                                reads++
                                cancel()
                                return super.read(buffer, offset, 1)
                            }

                            override fun close() {
                                closed = true
                            }
                        }
                    }
                }
                worker.join()
                assertTrue(worker.isCancelled)
                assertTrue(closed)
                assertEquals(1, reads)
                assertEquals(listOf("PROPFIND a.jpg"), cloud.calls())
            }
        }

    @Test fun `an earlier copy under a neighbour name is found again`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile("another photo".toByteArray(), id = 7)
                cloud.files["a (2).jpg"] = StoredFile(phone, id = 8)

                val uploaded = cloud.place()

                assertEquals(
                    UploadedFile(SELECTION, neighbour("a (2).jpg"), created = false, fileId = 8),
                    uploaded,
                )
                assertFalse(cloud.calls().any { it.startsWith("PUT") })
            }
        }

    @Test fun `file replaced before the download is checked again`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile("phone bytez".toByteArray(), id = 7)
                cloud.patchResponse = DavResponseStub(405)
                // The property set describes the old version; the download then sees a new ETag.
                cloud.beforeGet = { name ->
                    if (name == "a.jpg" && cloud.files.getValue(name).id == 7L) {
                        cloud.files[name] = StoredFile(phone, id = 9)
                    }
                }

                val uploaded = cloud.place()

                assertEquals(UploadedFile(SELECTION, path, created = false, fileId = 9), uploaded)
                assertEquals(
                    GET_CHECK.dropLast(1) + GET_CHECK,
                    cloud.calls(),
                )
            }
        }

    @Test fun `name taken between the check and PUT is compared`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.beforePut = { name ->
                    if (name == "a.jpg") cloud.files[name] = StoredFile(phone, id = 11)
                }

                val uploaded = cloud.place()

                assertEquals(UploadedFile(SELECTION, path, created = false, fileId = 11), uploaded)
                assertEquals(
                    listOf("PROPFIND a.jpg", "PUT a.jpg") + HASH_CHECK,
                    cloud.calls(),
                )
            }
        }

    @Test fun `no free name leaves the file out`() =
        runBlocking {
            Cloud().use { cloud ->
                cloud.files["a.jpg"] = StoredFile("x".toByteArray(), id = 1)
                (2..100).forEach {
                    cloud.files["a ($it).jpg"] = StoredFile(
                        "x".toByteArray(),
                        id = it.toLong(),
                    )
                }

                assertNull(cloud.place())
                assertFalse(cloud.calls().any { it.startsWith("PUT") })
            }
        }

    @Test fun `neighbour names keep the extension`() {
        assertEquals("IMG_1 (2).jpg", neighbourName("IMG_1.jpg", 2))
        assertEquals("archive.tar (3).gz", neighbourName("archive.tar.gz", 3))
        assertEquals(".nomedia (2)", neighbourName(".nomedia", 2))
        assertEquals("README (2)", neighbourName("README", 2))
    }

    @Test fun `bytes compare to the end of both streams`() =
        runBlocking {
            val large = ByteArray(200_000) { it.toByte() }
            assertTrue(sameBytes(large.inputStream(), large.copyOf().inputStream()))
            assertFalse(sameBytes(large.inputStream(), large.copyOf(199_999).inputStream()))
            assertFalse(
                sameBytes(
                    large.inputStream(),
                    large.copyOf().also { it[150_000] = 0 }.inputStream(),
                ),
            )
            assertTrue(sameBytes(ByteArray(0).inputStream(), ByteArray(0).inputStream()))
        }

    private fun neighbour(name: String) = DavFilePath.of("anna", "/Photos", name)

    private suspend fun Cloud.place(
        open: () -> InputStream = { phone.inputStream() },
    ): UploadedFile? =
        placeUpload(
            dav = server.client,
            path = path,
            selection = SELECTION,
            length = phone.size.toLong(),
            create = { server.client.createFile(it, phone.toRequestBody()) },
            openLocal = open,
        )

    private class StoredFile(
        val bytes: ByteArray,
        val id: Long,
        val etag: String = "etag-$id-${bytes.contentHashCode()}",
    ) {
        var checksum: String? = null
    }

    /** A DAV folder with conditional writes and reads. */
    private class Cloud : AutoCloseable {
        val files = ConcurrentHashMap<String, StoredFile>()
        private val nextId = AtomicLong(1)
        var getResponse: DavResponseStub? = null
        var patchResponse: DavResponseStub? = null
        var beforePatch: (String) -> Unit = {}
        var afterPatch: (String) -> Unit = {}
        var beforeGet: (String) -> Unit = {}
        var beforePut: (String) -> Unit = {}
        val server = DavFixtureServer(::respond)

        fun calls(): List<String> = server.requests.map { "${it.method} ${it.name()}" }

        private fun respond(request: DavRequest): DavResponseStub {
            val name = request.name()
            return when (request.method) {
                "PROPFIND" -> files[name]?.let { file ->
                    DavResponseStub(207, body = multistatus(file))
                } ?: DavResponseStub(404)

                "PUT" -> {
                    beforePut(name)
                    if (files.containsKey(name)) {
                        DavResponseStub(412)
                    } else {
                        val id = nextId.getAndIncrement()
                        files[name] = StoredFile(request.body, id)
                        DavResponseStub(201, mapOf("OC-FileId" to "%08docinstance".format(id)))
                    }
                }

                "PATCH" -> {
                    beforePatch(name)
                    patchResponse?.let { return it }
                    val file = files[name] ?: return DavResponseStub(404)
                    if (request.headers["if-match"] != "\"${file.etag}\"") {
                        return DavResponseStub(412)
                    }
                    val digest = file.bytes.checksum()
                    file.checksum = digest
                    afterPatch(name)
                    DavResponseStub(204, mapOf("OC-Checksum" to digest))
                }

                "GET" -> {
                    beforeGet(name)
                    getResponse?.let { return it }
                    val file = files[name]
                    when {
                        file == null -> DavResponseStub(404)
                        request.headers["if-match"] != "\"${file.etag}\"" -> DavResponseStub(412)
                        else -> DavResponseStub(200, body = file.bytes)
                    }
                }

                else -> DavResponseStub(405)
            }
        }

        private fun multistatus(file: StoredFile): String {
            val checksum = file.checksum?.let { "<oc:checksum>$it</oc:checksum>" }.orEmpty()
            return """
                <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
                  <d:response><d:propstat><d:prop>
                    <d:getcontentlength>${file.bytes.size}</d:getcontentlength>
                    <d:getetag>&quot;${file.etag}&quot;</d:getetag>
                    <oc:fileid>${file.id}</oc:fileid>
                    <oc:checksums>$checksum</oc:checksums>
                  </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                </d:multistatus>
            """.trimIndent()
        }

        override fun close() = server.close()

        private fun DavRequest.name() =
            URLDecoder.decode(target.substringAfterLast('/'), Charsets.UTF_8.name())
    }

    private companion object {
        fun ByteArray.checksum() = "SHA256:" + toByteString().sha256().hex()
        val HASH_CHECK = listOf("PROPFIND a.jpg", "PATCH a.jpg", "PROPFIND a.jpg")
        val GET_CHECK = listOf("PROPFIND a.jpg", "PATCH a.jpg", "GET a.jpg", "PROPFIND a.jpg")
        val SELECTION =
            UploadSelection(
                MediaAssetRef.LocalContent("content://media/1", 1, 1),
                "a.jpg",
                "image/jpeg",
            )
    }
}
