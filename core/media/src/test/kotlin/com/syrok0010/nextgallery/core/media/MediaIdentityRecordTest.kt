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
                MediaIdentityCandidate(phone, aliases = setOf(buid)),
                MediaIdentityCandidate(cloud, aliases = setOf(auid)),
            ),
            listOf(remote),
        ) { localId }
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

    @Test fun `a rejected alias cannot make matching depend on page boundaries`() {
        val b = MediaAlias(MediaAliasKind.Buid, "B")
        val c = MediaAlias(MediaAliasKind.Buid, "C")
        val secondId = MediaId("second")
        val stored = listOf(
            local.copy(localAliases = setOf(b)),
            MediaIdentityRecord(MediaIdentity(secondId, localUri = "content://media/2"), localAliases = setOf(c)),
            remote.copy(remoteAliases = setOf(auid)),
        )
        val update = MediaIdentityCandidate(cloud, aliases = setOf(auid, b))
        val next = MediaIdentityCandidate(cloud.copy(sourceKey = "43"), aliases = setOf(auid, c))
        fun resolve(batch: List<MediaIdentityCandidate>, rows: Collection<MediaIdentityRecord>) =
            reconcileMediaIdentities(batch, rows) { MediaId("unexpected") }

        val firstPage = resolve(listOf(update), stored)
        assertTrue(firstPage.records.getValue(remoteId).remoteAliases.isEmpty())
        val separate = resolve(listOf(next), firstPage.records.values)
        assertEquals(secondId, separate.resolution.mediaIds[next.source])
        for (page in listOf(listOf(update, next), listOf(next, update))) {
            val together = resolve(page, stored)
            assertEquals(secondId, together.resolution.mediaIds[next.source])
            assertEquals(separate.records, together.records)
            assertEquals(firstPage.resolution.conflicts, together.resolution.conflicts)
        }
    }

    @Test fun `rejecting one side preserves aliases still reported by the other copy`() {
        val paired = requireNotNull(local.link(cloud, remote.copy(remoteAliases = setOf(auid))))
        val other = MediaIdentityRecord(MediaIdentity(remoteId, fileId = 43), remoteAliases = setOf(buid))
        val update = MediaIdentityCandidate(cloud, aliases = setOf(auid, buid))
        val next = MediaIdentityCandidate(phone.copy(sourceKey = "content://media/2"), aliases = setOf(auid))
        val result = reconcileMediaIdentities(listOf(update, next), listOf(paired, other)) { MediaId("new") }
        assertEquals(paired.copy(remoteAliases = emptySet()), result.records[localId])
        assertEquals(setOf(localId), result.resolution.conflicts.getValue(next.source).conflictingMediaIds)
    }

    @Test fun `an existing copy publishes its new alias before a discovery regardless of source order`() {
        val update = MediaIdentityCandidate(cloud, setOf(auid))
        val discovery = MediaIdentityCandidate(phone, setOf(auid))
        for (page in listOf(listOf(discovery, update), listOf(update, discovery))) {
            val result = reconcileMediaIdentities(page, listOf(remote)) { error("Expected an existing ID") }
            assertEquals(remoteId, result.resolution.mediaIds.getValue(phone))
            assertEquals(setOf(auid), result.records.getValue(remoteId).remoteAliases)
        }
    }

    @Test fun `two known copies exchanging aliases keep their exact IDs in either order`() {
        val first = MediaIdentityCandidate(phone, setOf(buid))
        val second = MediaIdentityCandidate(cloud, setOf(auid))
        for (page in listOf(listOf(first, second), listOf(second, first))) {
            val result = reconcileMediaIdentities(page, listOf(local, remote)) { error("Known copies") }
            assertTrue(result.resolution.conflicts.isEmpty())
            assertEquals(local.copy(localAliases = setOf(buid)), result.records[localId])
            assertEquals(remote.copy(remoteAliases = setOf(auid)), result.records[remoteId])
        }
    }

    @Test fun `two owners of an alias are ambiguous in either order`() {
        val other = remote.copy(identity = MediaIdentity(MediaId("other"), fileId = 43))
        val discovery = MediaIdentityCandidate(phone, setOf(buid))
        for (rows in listOf(listOf(remote, other), listOf(other, remote))) {
            val result = reconcileMediaIdentities(listOf(discovery), rows) { localId }
            assertEquals(localId, result.resolution.mediaIds.getValue(phone))
            assertEquals(setOf(remoteId, other.mediaId), result.resolution.conflicts.getValue(phone).conflictingMediaIds)
        }
    }
}
