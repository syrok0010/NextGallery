package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.network.dav.DavFixtureServer
import com.syrok0010.nextgallery.core.network.dav.DavResponseStub
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneCopyVerificationTest {
    private val photos = linkedMapOf("first" to 42L, "second" to 43L)
    private var modified = false
    private var second = "abc"
    private val phone = object : PhoneFiles {
        override fun version(uri: String) =
            PhoneVersion(3, 10, if (modified && uri == "first") 2 else 1)

        override fun open(uri: String) = (if (uri == "first") "abc" else second).byteInputStream()
    }

    @Test fun matchingBatchNeedsNoDownloadAndChecksBothFiles() =
        runBlocking {
            server().use {
                val progress = mutableListOf<Int>()
                assertNull(VerifyPhoneCopies(it.client, phone).check(photos, progress::add))
                assertEquals(listOf(1, 2), progress)
                assertEquals(2, it.requests.count { r -> r.method == "PATCH" })
                assertFalse(it.requests.any { r -> r.method == "GET" || r.method == "DELETE" })
            }
        }

    @Test fun secondMismatchStopsTheBatch() =
        runBlocking {
            second = "abd"
            server().use {
                assertEquals(
                    BlockedDeletion(2, VerificationFailure.Different),
                    VerifyPhoneCopies(it.client, phone).check(photos) {},
                )
            }
        }

    @Test fun noPermissionForRecalculationBlocksEvenWhenStoredDigestMatches() =
        runBlocking {
            server(patchCode = 403).use {
                assertEquals(
                    BlockedDeletion(1, VerificationFailure.Unavailable),
                    VerifyPhoneCopies(it.client, phone).check(photos) {},
                )
                assertEquals(
                    listOf("SEARCH", "PROPFIND", "OPTIONS", "PATCH"),
                    it.requests.map { r -> r.method },
                )
            }
        }

    @Test fun samePathWithAnotherIdCannotAuthorizeRemoval() =
        runBlocking {
            server(replaceFirst = true).use {
                assertEquals(
                    BlockedDeletion(1, VerificationFailure.Changed),
                    VerifyPhoneCopies(it.client, phone).check(photos) {},
                )
                assertEquals(listOf("SEARCH", "PROPFIND"), it.requests.map { r -> r.method })
            }
        }

    @Test fun earlierCopiesMustStillMatchWhenLastFileFinishes() =
        runBlocking {
            for (local in listOf(true, false)) {
                modified = false
                server(changeCloud = !local).use {
                    val blocked = VerifyPhoneCopies(it.client, phone).check(photos) { index ->
                        if (index == 2 && local) modified = true
                    }
                    assertEquals(BlockedDeletion(1, VerificationFailure.Changed), blocked)
                }
            }
        }

    private fun server(
        patchCode: Int = 204,
        replaceFirst: Boolean = false,
        changeCloud: Boolean = false,
    ): DavFixtureServer {
        var current = 41
        return DavFixtureServer { request ->
            when (request.method) {
                "SEARCH" -> DavResponseStub(207, body = props(++current, "v1"))

                "PROPFIND" -> {
                    val id = request.target.substringAfterLast('/').toInt()
                    val changed = changeCloud && id == 42 && current == 43
                    DavResponseStub(
                        207,
                        body = props(if (replaceFirst) 99 else id, if (changed) "v2" else "v1"),
                    )
                }

                "OPTIONS" -> DavResponseStub(200, mapOf("DAV" to "nextcloud-checksum-update"))

                "PATCH" -> DavResponseStub(patchCode, mapOf("OC-Checksum" to "SHA256:$SHA"))

                else -> DavResponseStub(405)
            }
        }
    }

    private fun props(id: Int, etag: String) =
        """
        <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
          <d:response><d:href>/remote.php/dav/files/anna/Photos/$id</d:href><d:propstat><d:prop>
            <oc:fileid>$id</oc:fileid><d:getcontentlength>3</d:getcontentlength>
            <d:getetag>"$etag"</d:getetag><oc:checksums><oc:checksum>SHA256:$SHA</oc:checksum></oc:checksums>
          </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        </d:multistatus>
        """.trimIndent()

    private companion object {
        const val SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
