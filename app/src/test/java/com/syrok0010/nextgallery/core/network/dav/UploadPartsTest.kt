package com.syrok0010.nextgallery.core.network.dav

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class UploadPartsTest {
    private val phone = "0123456789".toByteArray()
    private val target = DavFilePath.of("anna", "/Photos", "a.jpg")

    @Test fun `a new upload sends every part and assembles them without overwriting`() =
        runBlocking {
            Uploads().use { uploads ->
                assertEquals(WriteFileResult.Written(5), uploads.create())

                assertEquals(listOf("PROPFIND", "MKCOL", "PUT 1", "PUT 2", "PUT 3", "MOVE .file"), uploads.calls())
                assertArrayEquals(phone, uploads.created)
                val move = uploads.server.requests.last()
                assertEquals("F", move.headers["overwrite"])
                assertEquals("10", move.headers["oc-total-length"])
                assertTrue(move.headers.getValue("destination").endsWith("/remote.php/dav/files/anna/Photos/a.jpg"))
                val writes = uploads.server.requests.filter { it.method in setOf("MKCOL", "PUT", "MOVE") }
                assertTrue(writes.all { it.headers["destination"] == move.headers["destination"] })
                assertNull(writes.first().headers["oc-total-length"])
                assertTrue(writes.filter { it.method == "PUT" }.all { it.headers["oc-total-length"] == "10" })
                assertTrue(writes.dropLast(1).all { it.headers["overwrite"] == null && it.headers["if"] == null })
            }
        }

    @Test fun `an interrupted upload sends only the missing parts`() =
        runBlocking {
            Uploads().use { uploads ->
                uploads.parts = mutableMapOf(1 to "0123".toByteArray(), 2 to "4567".toByteArray())

                uploads.create()

                assertEquals(listOf("PROPFIND", "PUT 3", "MOVE .file"), uploads.calls())
                assertArrayEquals(phone, uploads.created)
            }
        }

    @Test fun `a resumed upload with every part stored reports them sent before the server joins them`() =
        runBlocking {
            Uploads().use { uploads ->
                uploads.parts = mutableMapOf(
                    1 to "0123".toByteArray(),
                    2 to "4567".toByteArray(),
                    3 to "89".toByteArray(),
                )
                var callsWhenSent: List<String>? = null

                val checks = mutableListOf<List<String>>()
                val source = object : UploadSource {
                    override fun open() = error("no part is sent again")
                    override fun checkUnchanged() {
                        checks += uploads.calls()
                    }
                }
                uploads.create(source = source) { sent, total ->
                    assertEquals(phone.size.toLong(), total)
                    assertEquals(total, sent)
                    callsWhenSent = uploads.calls()
                }

                assertEquals(listOf("PROPFIND"), callsWhenSent)
                assertEquals(listOf(listOf("PROPFIND")), checks)
                assertEquals(listOf("PROPFIND", "MOVE .file"), uploads.calls())
            }
        }

    @Test fun `parts of another size are dropped and the upload starts over`() =
        runBlocking {
            Uploads().use { uploads ->
                uploads.parts = mutableMapOf(1 to "01234".toByteArray())

                uploads.create()

                assertEquals(
                    listOf("PROPFIND", "DELETE", "MKCOL", "PUT 1", "PUT 2", "PUT 3", "MOVE .file"),
                    uploads.calls(),
                )
                assertArrayEquals(phone, uploads.created)
            }
        }

    @Test fun `an upload whose state the server lost is dropped and the next attempt starts over`() =
        runBlocking {
            Uploads().use { uploads ->
                // Object storage: the folder stays, but parts are refused with 412.
                uploads.beforePut = { number -> if (number == 2) uploads.lost = true }

                assertThrows(IOException::class.java) { runBlocking { uploads.create() } }
                assertEquals(listOf("PROPFIND", "MKCOL", "PUT 1", "PUT 2", "DELETE"), uploads.calls())

                uploads.beforePut = {}
                uploads.server.requests.clear()
                uploads.create()

                assertEquals(
                    listOf("PROPFIND", "MKCOL", "PUT 1", "PUT 2", "PUT 3", "MOVE .file"),
                    uploads.calls(),
                )
                assertArrayEquals(phone, uploads.created)
            }
        }

    @Test fun `a taken name drops the parts it was sent for`() =
        runBlocking {
            Uploads().use { uploads ->
                uploads.taken = true

                assertEquals(WriteFileResult.Conflict, uploads.create())

                assertEquals("DELETE", uploads.calls().last())
                assertNull(uploads.parts)
            }
        }

    @Test fun `cleanup failure after a taken name still reports Conflict`() =
        runBlocking {
            Uploads().use { uploads ->
                uploads.taken = true
                uploads.failDelete = true

                assertEquals(WriteFileResult.Conflict, uploads.create())
                assertEquals("DELETE", uploads.calls().last())
            }
        }

    @Test fun `assembling parts sends X-OC-Mtime on MOVE only for valid timestamps`() =
        runBlocking {
            Uploads().use { uploads ->
                assertEquals(WriteFileResult.Written(5), uploads.create(modifiedAtEpochSeconds = 1_750_000_000L))
                val move = uploads.server.requests.last { it.method == "MOVE" }
                assertEquals("1750000000", move.headers["x-oc-mtime"])
                val nonMove = uploads.server.requests.filter { it.method != "MOVE" }
                assertTrue(nonMove.all { it.headers["x-oc-mtime"] == null })

                uploads.server.requests.clear()
                assertEquals(WriteFileResult.Written(5), uploads.create(modifiedAtEpochSeconds = 86_400L))
                assertNull(uploads.server.requests.last { it.method == "MOVE" }.headers["x-oc-mtime"])
            }
        }

    @Test fun replacementRejectsAnUnexpectedCollectionOrInvalidCondition() = runBlocking {
        for (etag in listOf("version", "invalid]etag")) {
            DavFixtureServer { request ->
                if (request.method == "GET") {
                    capabilities()
                } else if (request.method == "PROPFIND") {
                    DavResponseStub(404)
                } else {
                    DavResponseStub(405)
                }
            }.use { server ->
                val failure = runCatching {
                    server.uploader.upload(
                        DavUpload("job", target, phone.size.toLong(), null, UploadMode.Replace(etag)),
                        source = original,
                    ) { _, _ -> }
                }.exceptionOrNull()
                assertTrue(if (etag == "version") failure is IOException else failure is IllegalArgumentException)
                val expected = if (etag == "version") listOf("GET", "PROPFIND", "MKCOL") else listOf("GET")
                assertEquals(expected, server.requests.map { it.method })
            }
        }
    }

    private fun capabilities() =
        DavResponseStub(200, body = """{"ocs":{"data":{"capabilities":{"files":{"chunked_upload":{"max_size":4}}}}}}""")

    private val original = object : UploadSource {
        override fun open(): InputStream = phone.inputStream()
        override fun checkUnchanged() = Unit
    }

    private suspend fun Uploads.create(
        modifiedAtEpochSeconds: Long? = null,
        source: UploadSource = original,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ) = server.uploader.upload(
        upload = DavUpload("job", target, phone.size.toLong(), modifiedAtEpochSeconds),
        source = source,
        onProgress = onProgress,
    )

    /** `uploads/anna/job` of a server that assembles the parts in order on `MOVE .file`. */
    private inner class Uploads : AutoCloseable {
        /** Stored parts; null while the upload does not exist. */
        @Volatile var parts: MutableMap<Int, ByteArray>? = null
        var created: ByteArray? = null
        var taken = false
        var lost = false
        var failDelete = false
        var beforePut: (Int) -> Unit = {}
        val server = DavFixtureServer(::respond)
        private val lock = Any()

        fun calls(): List<String> =
            server.requests.filter { "/uploads/" in it.target }.map { request ->
                val child = request.target.substringAfter("/uploads/anna/job").trim('/')
                if (child.isEmpty()) request.method else "${request.method} $child"
            }

        private fun respond(request: DavRequest): DavResponseStub = synchronized(lock) {
            val child = request.target.substringAfter("/uploads/anna/job").trim('/')
            when (request.method) {
                "GET" -> capabilities()

                "PROPFIND" -> {
                    parts?.let { DavResponseStub(207, body = listing(it)) } ?: DavResponseStub(404)
                }

                "MKCOL" -> {
                    if (parts == null) parts = ConcurrentHashMap()
                    DavResponseStub(201)
                }

                "PUT" -> {
                    val number = child.toInt()
                    beforePut(number)
                    when {
                        lost -> DavResponseStub(412)
                        else -> parts?.let {
                            it[number] = request.body
                            DavResponseStub(201)
                        } ?: DavResponseStub(404)
                    }
                }

                "MOVE" -> {
                    val stored = parts ?: return@synchronized DavResponseStub(404)
                    if (taken) return@synchronized DavResponseStub(412)
                    created = stored.toSortedMap().values.fold(ByteArray(0)) { all, part -> all + part }
                    parts = null
                    DavResponseStub(201, mapOf("OC-FileId" to "00000005ocinstance"))
                }

                "DELETE" -> {
                    if (failDelete) return@synchronized DavResponseStub(503)
                    parts = null
                    lost = false
                    DavResponseStub(204)
                }

                else -> DavResponseStub(405)
            }
        }

        private fun listing(parts: Map<Int, ByteArray>) =
            """
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/remote.php/dav/uploads/anna/job/</d:href>
                <d:propstat><d:prop><d:getcontentlength/></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat>
              </d:response>
              <d:response><d:href>/remote.php/dav/uploads/anna/job/.file</d:href>
                <d:propstat><d:prop><d:getcontentlength>${parts.values.sumOf { it.size }}</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
            """.trimIndent() +
                parts.entries.joinToString("") { (number, bytes) ->
                    """
                    <d:response><d:href>/remote.php/dav/uploads/anna/job/$number</d:href>
                      <d:propstat><d:prop><d:getcontentlength>${bytes.size}</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
                    </d:response>
                    """.trimIndent()
                } + "</d:multistatus>"

        override fun close() = server.close()
    }
}
