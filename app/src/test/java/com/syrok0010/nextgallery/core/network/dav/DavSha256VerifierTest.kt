package com.syrok0010.nextgallery.core.network.dav

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DavSha256VerifierTest {
    private val path = DavFilePath.of("anna", "/Photos", "a.jpg")
    private val version = DavFileProperties(3, 42, "v1", SHA)
    private val local = LocalFileContent(3) { "abc".byteInputStream() }

    @Test fun onlyConfirmedVersionsCanBeReused() = runBlocking {
        server().use {
            val verifier = DavSha256Verifier()
            assertEquals(ContentMatch.Same, verifier.compare(it.client, path, version, local))
            val other = LocalFileContent(3) { "abd".byteInputStream() }
            assertEquals(ContentMatch.Different, verifier.compare(it.client, path, version, other))
            assertEquals(listOf("OPTIONS", "PATCH", "PROPFIND", "PROPFIND"), it.requests.map { r -> r.method })
        }
    }

    @Test fun replacementOrLostChecksumCannotProveEquality() = runBlocking {
        for (replacement in listOf(version.copy(fileId = 43), version.copy(etag = "v2"))) {
            server(replacement).use {
                assertEquals(ContentMatch.Changed, DavSha256Verifier().compare(it.client, path, version, local))
            }
        }
        server(version.copy(sha256 = null)).use {
            assertEquals(ContentMatch.Unavailable, DavSha256Verifier().compare(it.client, path, version, local))
        }
    }

    @Test fun noExtensionCannotAuthenticateAnUploadedDigest() = runBlocking {
        DavFixtureServer { DavResponseStub(200) }.use {
            assertEquals(ContentMatch.Unavailable, DavSha256Verifier().compare(it.client, path, version, local))
            assertEquals(listOf("OPTIONS"), it.requests.map { r -> r.method })
        }
    }

    @Test fun incompleteOrLongerLocalReadIsRejected() {
        for (size in listOf(2L, 4L)) {
            assertThrows(LocalLengthChanged::class.java) {
                runBlocking { LocalFileContent(size) { "abc".byteInputStream() }.sha256() }
            }
        }
    }

    private fun server(current: DavFileProperties = version) = DavFixtureServer { request ->
        when (request.method) {
            "OPTIONS" -> DavResponseStub(200, mapOf("DAV" to "nextcloud-checksum-update"))
            "PATCH" -> DavResponseStub(204, mapOf("OC-Checksum" to "SHA256:$SHA"))
            "PROPFIND" -> DavResponseStub(
                207,
                body = """
                    <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
                      <d:response><d:propstat><d:prop>
                        <d:getcontentlength>3</d:getcontentlength>
                        <d:getetag>"${current.etag}"</d:getetag>
                        <oc:fileid>${current.fileId}</oc:fileid>
                        <oc:checksums><oc:checksum>SHA256:${current.sha256}</oc:checksum></oc:checksums>
                      </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                    </d:multistatus>
                """.trimIndent(),
            )
            else -> DavResponseStub(405)
        }
    }

    private companion object {
        const val SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
