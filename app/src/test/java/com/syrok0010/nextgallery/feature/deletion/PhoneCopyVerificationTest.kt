package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.core.network.dav.DavFixtureServer
import com.syrok0010.nextgallery.core.network.dav.DavResponseStub
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import com.syrok0010.nextgallery.feature.deletion.VerificationResult.Completed
import com.syrok0010.nextgallery.feature.deletion.VerificationResult.Unavailable
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneCopyVerificationTest {
    private val photos = linkedMapOf("first" to 42L, "second" to 43L, "third" to 44L)
    private fun targets(files: Map<String, Long>) =
        files.map { (uri, id) ->
            DeletionTarget(MediaIdentity(MediaId("media-$uri"), uri, id), DeletionScope.PhoneOnly, isVideo = false)
        }

    private val local = DeletionTarget(MediaIdentity(MediaId("local-only"), "local"), DeletionScope.PhoneOnly, isVideo = false)

    private val batch = targets(photos)
    private var modified = false
    private var second = "abc"
    private val redactedReads = mutableListOf<String>()
    private var redacted: String? = null
    private val phone = object : PhoneFiles {
        override fun originalLength(uri: String): Long = error("Verification uses the queried size")
        override fun version(uri: String) = PhoneVersion(3, 10, if (modified && uri == "first") 2 else 1)

        override fun openOriginal(uri: String) = (if (uri == "second") second else "abc").byteInputStream()

        override fun openRedacted(uri: String): InputStream {
            redactedReads += uri
            return redacted?.byteInputStream() ?: throw IOException("No redacted URI")
        }
    }

    @Test fun partialVersionCannotAuthorizeDeletion() = runBlocking {
        val partial = object : PhoneFiles by phone {
            override fun version(uri: String) = PhoneVersion(3, 10, null)
        }
        server().use {
            val result = VerifyPhoneCopies(it.client, partial).verify(batch) {} as Completed
            assertEquals(emptyList<DeletionTarget>(), result.targets)
            assertEquals(listOf("SEARCH"), it.requests.map { request -> request.method })
        }
    }

    @Test fun onlyTwoSearchesAndOneConditionalPatchPerFile() = runBlocking {
        server().use {
            val progress = mutableListOf<Int>()
            assertEquals(Completed(batch), VerifyPhoneCopies(it.client, phone).verify(batch, progress::add))
            assertEquals(listOf(1, 2, 3), progress)
            assertEquals(listOf("SEARCH", "PATCH", "PATCH", "PATCH", "SEARCH"), it.requests.map { r -> r.method })
            assertEquals(listOf("42", "43", "44"), it.requests.filter { r -> r.method == "PATCH" }.map { r -> r.target.substringAfterLast('/') })
            assertEquals("\"v1\"", it.requests[1].headers["if-match"])
        }
    }

    @Test fun aHundredMatchingPhotosUseExactly102Requests() = runBlocking {
        val ids = (1L..100L).toList()
        val hundred = targets(ids.associateBy { "photo-$it" })
        server(before = ids, after = ids.reversed()).use {
            assertEquals(Completed(hundred), VerifyPhoneCopies(it.client, phone).verify(hundred) {})
            assertEquals(102, it.requests.size)
            assertEquals(2, it.requests.count { r -> r.method == "SEARCH" })
            assertEquals(100, it.requests.count { r -> r.method == "PATCH" })
        }
    }

    @Test fun redactedMatchExplainsTheMismatchWithoutAllowingDeletionOrAnotherRequest() = runBlocking {
        second = "abd"
        redacted = "abc"
        server().use {
            val result = VerifyPhoneCopies(it.client, phone).verify(batch) {}
            assertEquals(Completed(targets(photos - "second"), SkippedCopies(1, redacted = 1)), result)
            assertEquals(listOf("second"), redactedReads)
            assertEquals(listOf("SEARCH", "PATCH", "PATCH", "PATCH", "SEARCH"), it.requests.map { r -> r.method })
        }
    }

    @Test fun differentOrUnsupportedRedactedCopyStillKeepsTheOriginal() = runBlocking {
        second = "abd"
        for (alternate in listOf("xyz", null)) {
            redacted = alternate
            server().use {
                val result = VerifyPhoneCopies(it.client, phone).verify(batch) {}
                assertEquals(Completed(targets(photos - "second"), SkippedCopies(1, different = 1)), result)
            }
        }
    }

    @Test fun unreadableOriginalNeverFallsBackToTheRedactedCopy() = runBlocking {
        second = "ab"
        redacted = "abc"
        server().use {
            val result = VerifyPhoneCopies(it.client, phone).verify(batch) {}
            assertEquals(Completed(targets(photos - "second"), SkippedCopies(1, unreadable = 1)), result)
            assertEquals(emptyList<String>(), redactedReads)
            assertEquals(2, it.requests.count { r -> r.method == "PATCH" })
        }
    }

    @Test fun differentSizeSkipsBothLocalStreamsAndPatch() = runBlocking {
        val larger = object : PhoneFiles by phone {
            override fun version(uri: String) = PhoneVersion(4, 10, 1)
            override fun openOriginal(uri: String): InputStream = error("Different sizes")
        }
        server().use {
            val result = VerifyPhoneCopies(it.client, larger).verify(batch) {}
            assertEquals(Completed(emptyList(), SkippedCopies(3, different = 3)), result)
            assertEquals(listOf("SEARCH"), it.requests.map { r -> r.method })
            assertEquals(emptyList<String>(), redactedReads)
        }
    }

    @Test fun videoMismatchDoesNotReadTheFileTwice() = runBlocking {
        second = "abd"
        val video = batch[1].copy(isVideo = true)
        server().use {
            val result = VerifyPhoneCopies(it.client, phone).verify(listOf(video)) {}
            assertEquals(Completed(emptyList(), SkippedCopies(1, different = 1)), result)
            assertEquals(emptyList<String>(), redactedReads)
        }
    }

    @Test fun perFileDenialOrReplacementDoesNotBlockLaterFiles() = runBlocking {
        for (status in listOf(403, 404, 412)) {
            server(secondPatch = status).use {
                assertEquals(Completed(targets(photos - "second"), SkippedCopies(1)), VerifyPhoneCopies(it.client, phone).verify(batch) {})
            }
        }
    }

    @Test fun failedFinalSearchOrServerOutageDoesNotAuthorizeEarlierMatches() = runBlocking {
        server(failLast = true).use { assertEquals(Unavailable, VerifyPhoneCopies(it.client, phone).verify(batch) {}) }
        server(secondPatch = 503).use {
            assertEquals(Unavailable, VerifyPhoneCopies(it.client, phone).verify(batch) {})
            assertEquals(listOf("SEARCH", "PATCH", "PATCH"), it.requests.map { r -> r.method })
        }
    }

    @Test fun finalSearchExcludesChangedOrMissingFilesAndLocalGenerationIsCheckedLast() = runBlocking {
        server(after = listOf(43L, 42L), changeCloud = true).use {
            assertEquals(Completed(targets(mapOf("second" to 43L)), SkippedCopies(2)), VerifyPhoneCopies(it.client, phone).verify(batch) {})
        }
        server().use {
            val matches = VerifyPhoneCopies(it.client, phone).verify(batch) { index -> if (index == 3) modified = true }
            assertEquals(Completed(targets(photos - "first"), SkippedCopies(1)), matches)
        }
    }

    @Test fun missingAmbiguousAndUnrequestedIdsNeverAuthorizeAPatch() = runBlocking {
        server(before = listOf(99L, 43L, 43L)).use {
            assertEquals(Completed(targets(emptyMap()), SkippedCopies(3)), VerifyPhoneCopies(it.client, phone).verify(batch) {})
            assertEquals(listOf("SEARCH"), it.requests.map { r -> r.method })
        }
    }

    @Test fun skippedCopiesLeaveUnpairedPhoneAndCloudTargetsIntact() = runBlocking {
        val unpaired = listOf(
                local,
                DeletionTarget(MediaIdentity(MediaId("cloud-only"), fileId = 70), DeletionScope.CloudOnly, isVideo = false),
        )
        val mixed = batch + unpaired
        server(before = emptyList()).use {
            assertEquals(Completed(unpaired, SkippedCopies(3)), VerifyPhoneCopies(it.client, phone).verify(mixed) {})
            assertEquals(listOf("SEARCH"), it.requests.map { r -> r.method })
        }
    }

    @Test fun aSkippedFileLeavesBothKindsOfDeletionInSelectionOrder() = runBlocking {
        val video = DeletionTarget(
            MediaIdentity(MediaId("video"), "content://media/external/file/4", 42),
            DeletionScope.PhoneOnly,
            isVideo = true,
        )
        val cloud = DeletionTarget(MediaIdentity(MediaId("cloud"), fileId = 70), DeletionScope.CloudOnly, isVideo = false)
        val mixed = listOf(cloud, batch[1], video, local)
        second = "abd"
        server().use {
            val result = VerifyPhoneCopies(it.client, phone).verify(mixed) {} as Completed
            assertEquals(SkippedCopies(1, different = 1), result.skipped)
            assertEquals(listOf(cloud, video, local), result.targets)
            assertEquals(listOf("content://media/external/video/media/4", "local"), result.targets.requestUris)
            assertEquals(listOf(70L), result.targets.cloudDeleteIds)
            assertEquals(listOf(MediaId("cloud"), MediaId("video"), MediaId("local-only")), result.targets.mediaIds)
        }
    }

    @Test fun noBackupsRequireNoDavOrLocalReads() = runBlocking {
        val localBatch = listOf(local)
        server().use {
            val result = VerifyPhoneCopies(it.client, phone).verify(localBatch) { error("Unexpected progress") }
            assertEquals(Completed(localBatch), result)
            assertEquals(0, it.requests.size)
        }
    }

    private fun server(
        before: List<Long> = photos.values.reversed(),
        after: List<Long> = photos.values.toList(),
        secondPatch: Int = 204,
        changeCloud: Boolean = false,
        failLast: Boolean = false,
    ): DavFixtureServer {
        var searches = 0
        return DavFixtureServer { request ->
            when (request.method) {
                "SEARCH" -> {
                    val last = ++searches == 2
                    if (last && failLast) DavResponseStub(503) else {
                        val ids = if (last) after else before
                        val rows = ids.joinToString("") { id ->
                            val etag = if (changeCloud && last && id == 42L) "v2" else "v1"
                            """<d:response><d:href>/remote.php/dav/files/anna/Photos/$id</d:href>
                            <d:propstat><d:prop><oc:fileid>$id</oc:fileid><d:getcontentlength>3</d:getcontentlength>
                            <d:getetag>"$etag"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
                        }
                        DavResponseStub(207, body = """<d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">$rows</d:multistatus>""")
                    }
                }
                "PATCH" -> DavResponseStub(
                    if (request.target.endsWith("/43")) secondPatch else 204,
                    mapOf("OC-Checksum" to "SHA256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
                )
                else -> DavResponseStub(405)
            }
        }
    }
}
