package com.syrok0010.nextgallery.core.network.dav

import java.io.ByteArrayInputStream
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CompareSha256Test {
    private val path = DavFilePath.of("anna", "/Photos", "a.jpg")
    private val version = DavFileProperties(3, 42, "v1")
    private suspend fun FilesDavClient.compare() =
        compareSha256(path, version, 3) { "abc".byteInputStream() }

    @Test fun everyComparisonRecalculatesBothDigestsEvenForTheSameVersion() = runBlocking {
        server().use {
            var bytes = "abc"
            val open = { bytes.byteInputStream() }
            assertEquals(ContentMatch.Same, it.client.compareSha256(path, version, 3, open))
            bytes = "abd"
            assertEquals(ContentMatch.Different, it.client.compareSha256(path, version, 3, open))
            assertEquals(listOf("PATCH", "PATCH"), it.requests.map { r -> r.method })
        }
    }

    @Test fun missingDigestCannotAuthorizeDeletion() = runBlocking {
        DavFixtureServer { DavResponseStub(200) }.use {
            assertEquals(ContentMatch.Unavailable, it.client.compare())
            assertEquals(listOf("PATCH"), it.requests.map { r -> r.method })
        }
    }

    @Test fun cancellationClosesTheInputBeforeAnotherReadOrRequest() = runBlocking {
        server().use { fixture ->
            var reads = 0
            var closed = false
            val job = launch {
                fixture.client.compareSha256(path, version, 3) {
                    object : ByteArrayInputStream("abc".toByteArray()) {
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
            job.join()
            assertTrue(job.isCancelled)
            assertTrue(closed)
            assertEquals(1, reads)
            assertTrue(fixture.requests.isEmpty())
        }
    }

    @Test fun incompleteOrLongerLocalReadIsRejected() {
        for (size in listOf(2L, 4L)) {
            server().use { fixture ->
                assertThrows(LocalReadFailure::class.java) {
                    runBlocking {
                        fixture.client.compareSha256(path, version.copy(size = size), size) { "abc".byteInputStream() }
                    }
                }
            }
        }
    }

    private fun server() = DavFixtureServer {
        DavResponseStub(204, mapOf("OC-Checksum" to "SHA256:$SHA"))
    }

    private companion object {
        const val SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
