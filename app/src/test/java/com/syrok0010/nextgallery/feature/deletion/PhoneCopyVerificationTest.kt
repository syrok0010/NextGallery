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
    private fun assertChecked(result: VerificationResult, accepted: List<DeletionTarget>, rejected: List<DeletionTarget>, reason: CopyProblem) {
        result as Completed
        assertEquals(accepted, result.targets)
        assertEquals(rejected, result.issues.map { it.target })
        assertEquals(List(rejected.size) { reason }, result.issues.map { it.problem })
    }
    private var modified = false
    private var second = "abc"
    private val redactedReads = mutableListOf<String>()
    private var redacted: String? = null
    private val phone = object : PhoneFiles {
        override fun originalLength(uri: String): Long = 3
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
            assertEquals(batch, (VerifyPhoneCopies(it.client, phone).verify(batch, progress::add) as Completed).targets)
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
            assertEquals(hundred, (VerifyPhoneCopies(it.client, phone).verify(hundred) {} as Completed).targets)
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
            assertChecked(result, targets(photos - "second"), listOf(batch[1]), CopyProblem.Redacted)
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
                assertChecked(result, targets(photos - "second"), listOf(batch[1]), CopyProblem.Different)
            }
        }
    }

    @Test fun unreadableOriginalNeverFallsBackToTheRedactedCopy() = runBlocking {
        second = "ab"
        redacted = "abc"
        server().use {
            val result = VerifyPhoneCopies(it.client, phone).verify(batch) {}
            assertChecked(result, targets(photos - "second"), listOf(batch[1]), CopyProblem.Unreadable)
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
            assertChecked(result, emptyList(), batch, CopyProblem.Different)
            assertEquals(listOf("SEARCH"), it.requests.map { r -> r.method })
            assertEquals(emptyList<String>(), redactedReads)
        }
    }

    @Test fun videoMismatchDoesNotReadTheFileTwice() = runBlocking {
        second = "abd"
        val video = batch[1].copy(isVideo = true)
        server().use {
            val result = VerifyPhoneCopies(it.client, phone).verify(listOf(video)) {}
            assertChecked(result, emptyList(), listOf(video), CopyProblem.Different)
            assertEquals(emptyList<String>(), redactedReads)
        }
    }

    @Test fun perFileDenialOrReplacementDoesNotBlockLaterFiles() = runBlocking {
        for (status in listOf(403, 404, 412)) {
            server(secondPatch = status).use {
                assertChecked(VerifyPhoneCopies(it.client, phone).verify(batch) {}, targets(photos - "second"), listOf(batch[1]), CopyProblem.Unverified)
            }
        }
    }

    @Test fun failedFinalSearchOrServerOutageDoesNotAuthorizeEarlierMatches() = runBlocking {
        server(failLast = true).use { assertEquals(Unavailable, VerifyPhoneCopies(it.client, phone).verify(batch) {}) }
        for (status in listOf(408, 503)) {
            server(secondPatch = status).use {
                assertEquals("HTTP $status", Unavailable, VerifyPhoneCopies(it.client, phone).verify(batch) {})
                // OkHttp may retry 408 once on the same file, but the third file is never hashed.
                assertEquals(
                    "HTTP $status",
                    listOf("42", "43"),
                    it.requests.filter { r -> r.method == "PATCH" }.map { r -> r.target.substringAfterLast('/') }.distinct(),
                )
                assertEquals(1, it.requests.count { r -> r.method == "SEARCH" })
            }
        }
    }

    @Test fun finalSearchExcludesChangedOrMissingFilesAndLocalGenerationIsCheckedLast() = runBlocking {
        server(after = listOf(43L, 42L), changeCloud = true).use {
            assertChecked(VerifyPhoneCopies(it.client, phone).verify(batch) {}, targets(mapOf("second" to 43L)), listOf(batch[0], batch[2]), CopyProblem.Unverified)
        }
        server().use {
            val matches = VerifyPhoneCopies(it.client, phone).verify(batch) { index -> if (index == 3) modified = true }
            assertChecked(matches, targets(photos - "first"), listOf(batch[0]), CopyProblem.Unverified)
        }
    }

    @Test fun missingAmbiguousAndUnrequestedIdsNeverAuthorizeAPatch() = runBlocking {
        server(before = listOf(99L, 43L, 43L)).use {
            assertChecked(VerifyPhoneCopies(it.client, phone).verify(batch) {}, targets(emptyMap()), batch, CopyProblem.Unverified)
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
            assertChecked(VerifyPhoneCopies(it.client, phone).verify(mixed) {}, unpaired, batch, CopyProblem.Unverified)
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
            assertEquals(CopyProblem.Different, result.issues.single().problem)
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

    @Test fun resumingUsesOneFreshSearchAndRejectsChangedPhoneVersions() = runBlocking {
        server().use {
            val verify = VerifyPhoneCopies(it.client, phone)
            val result = verify.verify(batch) {} as Completed
            modified = true
            val resumed = verify.verify(batch, result.verified) { error("Repeated hashing") } as Completed
            assertEquals(batch.drop(1), resumed.targets)
            assertEquals(listOf("SEARCH", "PATCH", "PATCH", "PATCH", "SEARCH", "SEARCH"), it.requests.map { r -> r.method })
        }
    }

    @Test fun resumingReportsCumulativeProgressAndDropsRemovedVerifiedTargets() = runBlocking {
        server().use {
            val verify = VerifyPhoneCopies(it.client, phone)
            val firstOnly = verify.verify(listOf(batch[0], batch[1])) {} as Completed
            val progress = mutableListOf<Int>()
            // Exclude batch[0] while passing the earlier verified map; only batch[2] needs hashing.
            val resumed = verify.verify(listOf(batch[1], batch[2]), firstOnly.verified, progress::add) as Completed
            assertEquals(listOf(2), progress)
            assertEquals(listOf(batch[1], batch[2]), resumed.targets)
            assertEquals(setOf(batch[1], batch[2]), resumed.verified.keys)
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
