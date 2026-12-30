package com.syrok0010.nextgallery.core.media

import org.junit.Assert.*
import org.junit.Test

class MediaIdentityRecordTest {
    private val phone = MediaSourceIdentity(MediaSourceKind.Local, "content://media/1")
    private val cloud = MediaSourceIdentity(MediaSourceKind.Memories, "42")
    private val localId = MediaId("local")
    private val remoteId = MediaId("cloud")
    private val auid = MediaAlias(MediaAliasKind.Auid, "time")
    private val buid = MediaAlias(MediaAliasKind.Buid, "name")
    private val local = MediaIdentityRecord(
        MediaIdentity(localId, localUri = phone.sourceKey),
        localAliases = setOf(auid),
    )
    private val remote = MediaIdentityRecord(
        MediaIdentity(remoteId, fileId = 42),
        remoteAliases = setOf(buid),
    )

    @Test fun `upload and download preserve the chosen id and aliases of each side`() {
        val pair =
            MediaIdentityRecord(
                MediaIdentity(localId, phone.sourceKey, 42),
                setOf(auid),
                setOf(buid),
            )
        assertEquals(pair, local.link(cloud, remote))
        assertEquals(
            pair.copy(identity = pair.identity.copy(mediaId = remoteId)),
            remote.link(phone, local),
        )
        assertEquals(pair, pair.link(cloud, pair))
        assertEquals(pair, pair.link(phone, pair))
    }

    @Test fun `exact link never takes a copy from another pair or replaces an occupied side`() {
        val other = phone.copy(sourceKey = "content://media/2")
        val pair = requireNotNull(remote.link(other, null))
        assertNull(local.link(cloud, pair))
        assertNull(pair.link(phone, local))
        assertNull(pair.link(cloud.copy(sourceKey = "43"), null))
    }

    @Test fun `retired aliases cannot match even an earlier candidate in the batch`() {
        val result = reconcileMediaIdentities(
            listOf(
                MediaIdentityCandidate(phone, localId, setOf(buid)),
                MediaIdentityCandidate(cloud, aliases = setOf(auid)),
            ),
            listOf(remote),
        ) { error("IDs are already known") }
        assertEquals(setOf(localId, remoteId), result.records.keys)
        assertEquals(setOf(auid), result.records.getValue(remoteId).remoteAliases)
    }

    @Test fun `a conflicting observation clears only the reporting side`() {
        val pair = requireNotNull(local.link(cloud, remote))
        val other = MediaIdentityRecord(
            MediaIdentity(MediaId("other"), localUri = "content://media/2"),
            localAliases = setOf(MediaAlias(MediaAliasKind.Auid, "conflict")),
        )
        val result = reconcileMediaIdentities(
            listOf(MediaIdentityCandidate(cloud, aliases = other.localAliases)),
            listOf(pair, other),
        ) { error("Exact match must win") }
        assertEquals(cloud, result.resolution.conflicts.keys.single())
        assertEquals(pair.copy(remoteAliases = emptySet()), result.records[localId])
        assertEquals(other, result.records[other.mediaId])
    }

    @Test fun `a repeat observation cannot restore aliases during a conflicting batch`() {
        val result = reconcileMediaIdentities(
            listOf(
                MediaIdentityCandidate(phone, aliases = setOf(buid)),
                MediaIdentityCandidate(phone, aliases = setOf(auid)),
            ),
            listOf(local, remote),
        ) { error("Exact match must win") }
        assertEquals(setOf(buid), result.resolution.conflicts.getValue(phone).aliases)
        assertTrue(result.records.getValue(localId).localAliases.isEmpty())
    }
}
