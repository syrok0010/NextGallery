package com.syrok0010.nextgallery.core.network.dav

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FavoritePropertyTest {
    private val file = DavFilePath.of("anna", "/Photos/a b.jpg")
    private val href = "/remote.php/dav/files/anna/Photos/a%20b.jpg"

    @Test fun `set and clear verify the exact file and accept an empty favorite property`() = runBlocking {
        DavFixtureServer { request ->
            if (request.method == "PROPFIND") response("<oc:fileid>42</oc:fileid>")
            else response("<oc:favorite/>")
        }.use { server ->
            for (value in listOf(true, false)) {
                server.client.setFavorite(file, 42, "abc", value)
                val (find, patch) = server.requests.takeLast(2)
                assertEquals("PROPFIND", find.method)
                assertEquals("0", find.headers["depth"])
                assertEquals(href, find.target)
                assertEquals("PROPPATCH", patch.method)
                assertEquals(href, patch.target)
                assertEquals("\"abc\"", patch.headers["if-match"])
                val xml = patch.body.decodeToString()
                assertTrue(xml, xml.contains(">${if (value) 1 else 0}</oc:favorite>"))
                assertTrue(xml, xml.contains("xmlns:oc=\"http://owncloud.org/ns\""))
            }
        }
    }

    @Test fun `wrong id or href and redirects stop before writing`() = runBlocking {
        for (reply in listOf(response("<oc:fileid>99</oc:fileid>"),
            response("<oc:fileid>42</oc:fileid>", path = "/elsewhere"),
            DavResponseStub(307, mapOf("Location" to "/other")))) {
            DavFixtureServer { reply }.use { server ->
                val error = runCatching { server.client.setFavorite(file, 42, "abc", true) }.exceptionOrNull()
                assertTrue(error is IOException)
                assertEquals(1, server.requests.size)
            }
        }
    }

    @Test fun `HTTP success alone cannot confirm a property update`() = runBlocking {
        for (reply in listOf(
            DavResponseStub(200), DavResponseStub(412), DavResponseStub(307, mapOf("Location" to "/other")),
            response("<oc:favorite/>", code = 403),
            response("<oc:favorite/>", path = "https://other.invalid$href"),
            response("<d:favorite/>"), response("<oc:fileid/>"),
            response("<oc:favorite/>", prefix = "<!DOCTYPE multistatus>"),
        )) {
            DavFixtureServer { request ->
                if (request.method == "PROPFIND") response("<oc:fileid>42</oc:fileid>") else reply
            }.use { server ->
                val error = runCatching { server.client.setFavorite(file, 42, "abc", true) }.exceptionOrNull()
                assertTrue(error is IOException)
                assertEquals(2, server.requests.size)
            }
        }
    }

    private fun response(prop: String, path: String = href, code: Int = 200, prefix: String = "") =
        DavResponseStub(207, body = """
            ${prefix}<d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
              <d:response><d:href>$path</d:href><d:propstat>
                <d:prop>$prop</d:prop><d:status>HTTP/1.1 $code</d:status>
              </d:propstat></d:response>
            </d:multistatus>
        """.trimIndent())
}
