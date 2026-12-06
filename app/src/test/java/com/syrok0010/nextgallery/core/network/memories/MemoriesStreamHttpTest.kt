package com.syrok0010.nextgallery.core.network.memories

import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.session.AccountCredentials
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MemoriesStreamHttpTest {
    @Test fun `streams original file bytes with credentials and content metadata`() =
        runBlocking {
            val server = MockWebServer()
            server.start()
            try {
                val payload = "original-image-bytes".encodeToByteArray()
                server.enqueue(
                    MockResponse
                        .Builder()
                        .code(200)
                        .addHeader("Content-Type", "image/jpeg; charset=utf-8")
                        .body(payload.decodeToString())
                        .build(),
                )
                val credentials = AccountCredentials(
                    serverUrl = server.url("/nextcloud").toString(),
                    loginName = "anna",
                    appPassword = "secret",
                    userId = "anna",
                )
                val client = MemoriesApiClient(NextcloudTransport(Json)) { credentials }

                var observedLength: Long? = null
                var observedMimeType: String? = null
                val bytes = client.stream(42L) { body ->
                    observedLength = body.contentLengthBytes
                    observedMimeType = body.mimeType
                    body.source.readByteArray()
                }

                assertArrayEquals(payload, bytes)
                assertEquals(payload.size.toLong(), observedLength)
                assertEquals("image/jpeg", observedMimeType)
                val request = server.takeRequest()
                assertEquals("GET", request.method)
                assertEquals("/nextcloud/apps/memories/api/stream/42", request.target)
                assertEquals(
                    NextcloudTransport.authorizationHeader(credentials),
                    request.headers["Authorization"],
                )
            } finally {
                server.close()
            }
        }

    @Test fun `throws IOException on non-2xx stream response`() =
        runBlocking {
            val server = MockWebServer()
            server.start()
            try {
                server.enqueue(MockResponse.Builder().code(404).build())
                val credentials = AccountCredentials(
                    serverUrl = server.url("/").toString(),
                    loginName = "anna",
                    appPassword = "secret",
                    userId = "anna",
                )
                val client = MemoriesApiClient(NextcloudTransport(Json)) { credentials }
                try {
                    client.stream(99L) { body -> body.source.readByteArray() }
                    fail("Expected IOException")
                } catch (expected: IOException) {
                    assertTrue(expected.message.orEmpty().contains("404"))
                }
            } finally {
                server.close()
            }
        }
}
