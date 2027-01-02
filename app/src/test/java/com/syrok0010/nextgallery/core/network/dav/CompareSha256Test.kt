package com.syrok0010.nextgallery.core.network.dav

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompareSha256Test {
    private val path = DavFilePath.of("anna", "/Photos", "a.jpg")
    private val file = DavFile(path, DavFileProperties(3, 42, "v1"))
    private suspend fun FilesDavClient.compare() =
        compareSha256(file, 3) { "abc".byteInputStream() }

    @Test fun everyComparisonRecalculatesBothDigestsEvenForTheSameVersion() =
        runBlocking {
            server().use {
                var bytes = "abc"
                val open = { bytes.byteInputStream() }
                assertEquals(ContentMatch.Same, it.client.compareSha256(file, 3, openLocal = open))
                bytes = "abd"
                assertTrue(
                    it.client.compareSha256(
                        file,
                        3,
                        openLocal = open,
                    ) is ContentMatch.DifferentDigest,
                )
                assertEquals(listOf("PATCH", "PATCH"), it.requests.map { r -> r.method })
            }
        }

    @Test fun missingDigestCannotAuthorizeDeletion() =
        runBlocking {
            DavFixtureServer { DavResponseStub(200) }.use {
                assertEquals(ContentMatch.Unavailable, it.client.compare())
                assertEquals(listOf("PATCH"), it.requests.map { r -> r.method })
            }
        }

    @Test fun cancellationClosesTheInputBeforeAnotherReadOrRequest() =
        runBlocking {
            server().use { fixture ->
                var reads = 0
                var closed = false
                val job = launch {
                    fixture.client.compareSha256(file, 3) {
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

    @Test fun incompleteOrLongerLocalReadIsRejected() =
        runBlocking {
            server().use { fixture ->
                for (bytes in listOf("ab", "abcd")) {
                    val result = fixture.client.compareSha256(file, 3) { bytes.byteInputStream() }
                    assertEquals(ContentMatch.LocalReadFailed, result)
                }
                assertTrue(fixture.requests.isEmpty())
            }
        }

    @Test fun unreadableSourceIsDistinctFromMissingServerDigest() =
        runBlocking {
            server().use { fixture ->
                for (failure in listOf(IOException(), SecurityException())) {
                    val result = fixture.client.compareSha256(file, 3) { throw failure }
                    assertEquals(ContentMatch.LocalReadFailed, result)
                }
                assertTrue(fixture.requests.isEmpty())
            }
        }

    @Test fun largeFilesHashLocallyAndOnServerConcurrentlyAfterOpen() =
        runBlocking {
            val patchArrived = CountDownLatch(1)
            val localStarted = CountDownLatch(1)
            DavFixtureServer {
                patchArrived.countDown()
                assertTrue(
                    "local read must start concurrently with PATCH",
                    localStarted.await(5, TimeUnit.SECONDS),
                )
                DavResponseStub(204, mapOf("OC-Checksum" to "SHA256:$SHA"))
            }.use { fixture ->
                val result = fixture.client.compareSha256(
                    file,
                    length = 3,
                    openLocal = {
                        object : ByteArrayInputStream("abc".toByteArray()) {
                            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                                localStarted.countDown()
                                assertTrue(
                                    "PATCH must arrive concurrently with local read",
                                    patchArrived.await(5, TimeUnit.SECONDS),
                                )
                                return super.read(buffer, offset, length)
                            }
                        }
                    },
                    parallelThreshold = 3,
                )
                assertEquals(ContentMatch.Same, result)
            }
        }

    @Test fun bytesCompareToTheEndAndReportLocalReadFailures() =
        runBlocking {
            val large = ByteArray(200_000) { it.toByte() }
            assertEquals(true, sameBytes(large.inputStream(), large.copyOf().inputStream()))
            assertEquals(false, sameBytes(large.inputStream(), large.copyOf(199_999).inputStream()))
            assertEquals(
                false,
                sameBytes(
                    large.inputStream(),
                    large.copyOf().also { it[150_000] = 0 }.inputStream(),
                ),
            )
            assertEquals(true, sameBytes(ByteArray(0).inputStream(), ByteArray(0).inputStream()))
            val failingLocal = object : InputStream() {
                override fun read(): Int = throw IOException("gone")
            }
            assertNull(sameBytes(failingLocal, "abc".byteInputStream()))
        }

    private fun server() =
        DavFixtureServer {
            DavResponseStub(204, mapOf("OC-Checksum" to "SHA256:$SHA"))
        }

    private companion object {
        const val SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
