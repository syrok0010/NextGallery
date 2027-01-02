package com.syrok0010.nextgallery.feature.upload

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.network.dav.DavFile
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.DavFileProperties
import com.syrok0010.nextgallery.core.network.dav.DavFixtureServer
import com.syrok0010.nextgallery.core.network.dav.DavHttpException
import com.syrok0010.nextgallery.core.network.dav.DavResponseStub
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import java.io.FileNotFoundException
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifyUploadTest {
    private val path = DavFilePath.of("anna", "/Photos", "a.jpg")
    private val bytes = "abc".toByteArray()
    private val remote = DavFile(path, DavFileProperties(size = 3, fileId = 42, etag = "v1"))

    private fun selection(stamp: PhoneVersion? = PhoneVersion(3, 10, 1)) =
        UploadSelection(
            MediaAssetRef.LocalContent("content://media/external/images/media/1", 10, 3),
            "a.jpg",
            "image/jpeg",
            stamp = stamp,
        )

    private fun phone(
        version: () -> PhoneVersion? = { PhoneVersion(3, 10, 1) },
        originalLength: () -> Long = { 3L },
        openOriginal: () -> InputStream = { bytes.inputStream() },
    ) = object : PhoneFiles {
        override fun version(uri: String) = version()
        override fun originalLength(uri: String) = originalLength()
        override fun openOriginal(uri: String) = openOriginal()
        override fun openRedacted(uri: String): InputStream = error("Unused")
    }

    @Test fun `unsupported or timed-out PATCH falls back to pinned GET`() = runBlocking {
        for (patchCode in listOf(405, 504)) {
            DavFixtureServer { request ->
                when (request.method) {
                    "PATCH" -> DavResponseStub(patchCode)
                    "GET" -> DavResponseStub(200, body = bytes)
                    "PROPFIND" -> DavResponseStub(207, body = PROPFIND_BODY)
                    else -> DavResponseStub(405)
                }
            }.use { fixture ->
                assertTrue(
                    "HTTP $patchCode",
                    matchesUpload(fixture.client, phone(), selection(), remote),
                )
                assertEquals(
                    listOf("PATCH", "GET", "PROPFIND"),
                    fixture.requests.map { it.method },
                )
            }
        }
    }

    @Test fun `server busy or timed-out PATCH throws temporary DavHttpException`() = runBlocking {
        for (patchCode in listOf(408, 429, 503)) {
            DavFixtureServer { DavResponseStub(patchCode) }.use { fixture ->
                val error = runCatching {
                    matchesUpload(fixture.client, phone(), selection(), remote)
                }.exceptionOrNull() as DavHttpException
                assertEquals(patchCode, error.code)
                assertTrue("HTTP $patchCode must be temporary", error.temporary)
            }
        }
    }

    @Test fun `verification uses originalLength even when MediaStore size is unknown or stale`() =
        runBlocking {
            val staleStamp = PhoneVersion(size = -1L, modified = 10, generation = 1)
            DavFixtureServer { request ->
                when (request.method) {
                    "PATCH" -> DavResponseStub(204, mapOf("OC-Checksum" to "SHA256:$SHA"))
                    "PROPFIND" -> DavResponseStub(207, body = PROPFIND_BODY)
                    else -> DavResponseStub(405)
                }
            }.use { fixture ->
                assertTrue(
                    matchesUpload(
                        fixture.client,
                        phone(version = { staleStamp }, originalLength = { 3L }),
                        selection(stamp = staleStamp),
                        remote,
                    ),
                )
            }
        }

    @Test fun `local file disappearance fails verification instead of looking like a temporary network error`() =
        runBlocking {
            DavFixtureServer { DavResponseStub(500) }.use { fixture ->
                assertFalse(
                    matchesUpload(
                        fixture.client,
                        phone(version = { throw FileNotFoundException("gone") }),
                        selection(),
                        remote,
                    ),
                )
                assertFalse(
                    matchesUpload(
                        fixture.client,
                        phone(openOriginal = { throw FileNotFoundException("gone") }),
                        selection(),
                        remote,
                    ),
                )
                assertTrue(fixture.requests.isEmpty())
            }
        }

    private companion object {
        const val SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val PROPFIND_BODY = """
            <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
              <d:response><d:href>/remote.php/dav/files/anna/Photos/a.jpg</d:href><d:propstat><d:prop>
                <d:getcontentlength>3</d:getcontentlength>
                <d:getetag>"v1"</d:getetag><oc:fileid>42</oc:fileid>
              </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            </d:multistatus>
        """.trimIndent()
    }
}
