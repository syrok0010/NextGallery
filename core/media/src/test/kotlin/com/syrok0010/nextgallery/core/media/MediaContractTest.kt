package com.syrok0010.nextgallery.core.media

import org.junit.Assert.*
import org.junit.Test

class MediaContractTest {
    @Test fun `different local URIs with one alias keep distinct identities`() {
        val first = MediaSourceIdentity(MediaSourceKind.Local, "content://media/1")
        val second = MediaSourceIdentity(MediaSourceKind.Local, "content://media/2")
        val alias = MediaAlias(MediaAliasKind.Auid, "same")
        val result = reconcileMediaIdentities(
            candidates = listOf(
                MediaIdentityCandidate(first, MediaId("first"), setOf(alias)),
                MediaIdentityCandidate(second, MediaId("second"), setOf(alias)),
            ),
            initialRecords = emptyList(),
            mediaIdFactory = { error("published IDs are present") },
        )

        assertEquals(MediaId("first"), result.resolution.mediaIds[first])
        assertEquals(MediaId("second"), result.resolution.mediaIds[second])
    }

    @Test fun `local URI does not join another local file stored in a previous batch`() {
        val first = MediaSourceIdentity(MediaSourceKind.Local, "content://media/1")
        val second = MediaSourceIdentity(MediaSourceKind.Local, "content://media/2")
        val shared = MediaId("shared")
        val alias = MediaAlias(MediaAliasKind.Auid, "same")
        val result = reconcileMediaIdentities(
            candidates = listOf(MediaIdentityCandidate(second, MediaId("separate"), setOf(alias))),
            initialRecords = listOf(
                MediaIdentityRecord(
                    MediaIdentity(shared, localUri = first.sourceKey),
                    localAliases = setOf(alias),
                ),
            ),
            mediaIdFactory = { error("published ID is present") },
        )

        assertEquals(MediaId("separate"), result.resolution.mediaIds[second])
        assertTrue(result.reassignments.isEmpty())
    }

    @Test fun `local identity takes precedence when matching a previously remote alias`() {
        val remote = MediaSourceIdentity(MediaSourceKind.Memories, "42")
        val local = MediaSourceIdentity(MediaSourceKind.Local, "content://media/1")
        val alias = MediaAlias(MediaAliasKind.Auid, "same")
        val old = MediaId("remote")
        val result = reconcileMediaIdentities(
            candidates = listOf(MediaIdentityCandidate(local, MediaId("local"), setOf(alias))),
            initialRecords = listOf(
                MediaIdentityRecord(MediaIdentity(old, fileId = 42), remoteAliases = setOf(alias)),
            ),
            mediaIdFactory = { error("published ID is present") },
        )
        assertEquals(MediaId("local"), result.resolution.mediaIds[local])
        assertEquals(
            listOf(MediaIdentity(MediaId("local"), local.sourceKey, 42)),
            result.records.values.map { it.identity },
        )
        assertEquals(
            MediaIdentityReassignment(old, MediaId("local"), setOf(remote)),
            result.reassignments.single(),
        )
    }

    @Test fun `moving a remote copy also reserves its other alias for the same object`() {
        val auid = MediaAlias(MediaAliasKind.Auid, "time")
        val buid = MediaAlias(MediaAliasKind.Buid, "name")
        val old = MediaId("remote")
        val first = MediaSourceIdentity(MediaSourceKind.Local, "content://media/1")
        val second = MediaSourceIdentity(MediaSourceKind.Local, "content://media/2")
        val id = MediaId("first")
        val result = reconcileMediaIdentities(
            candidates = listOf(
                MediaIdentityCandidate(first, id, setOf(auid)),
                MediaIdentityCandidate(second, MediaId("second"), setOf(buid)),
            ),
            initialRecords = listOf(
                MediaIdentityRecord(
                    MediaIdentity(old, fileId = 42),
                    remoteAliases = setOf(auid, buid),
                ),
            ),
            mediaIdFactory = { error("published IDs are present") },
        )
        assertEquals(MediaIdentity(id, first.sourceKey, 42), result.records.getValue(id).identity)
        assertEquals(setOf(auid, buid), result.records.getValue(id).remoteAliases)
        assertEquals(second, result.resolution.conflicts.keys.single())
        assertFalse(old in result.records)
    }

    @Test fun `different local URIs remain separate without aliases or with only equal BUID`() {
        val first = MediaSourceIdentity(MediaSourceKind.Local, "content://media/1")
        val second = MediaSourceIdentity(MediaSourceKind.Local, "content://media/2")
        for (aliases in listOf(emptySet(), setOf(MediaAlias(MediaAliasKind.Buid, "same")))) {
            val result = reconcileMediaIdentities(
                candidates = listOf(
                    MediaIdentityCandidate(first, MediaId("first"), aliases),
                    MediaIdentityCandidate(second, MediaId("second"), aliases),
                ),
                initialRecords = emptyList(),
                mediaIdFactory = { error("published IDs are present") },
            )
            assertEquals(MediaId("first"), result.resolution.mediaIds[first])
            assertEquals(MediaId("second"), result.resolution.mediaIds[second])
        }
    }

    @Test fun `two server files with one alias stay separate objects`() {
        val first = MediaSourceIdentity(MediaSourceKind.Memories, "42")
        val second = MediaSourceIdentity(MediaSourceKind.Memories, "43")
        val alias = MediaAlias(MediaAliasKind.Auid, "same")
        val result = reconcileMediaIdentities(
            candidates = listOf(
                MediaIdentityCandidate(first, MediaId("first"), setOf(alias)),
                MediaIdentityCandidate(second, MediaId("second"), setOf(alias)),
            ),
            initialRecords = emptyList(),
            mediaIdFactory = { error("published ID is present") },
        )
        assertEquals(MediaId("first"), result.resolution.mediaIds[first])
        assertEquals(MediaId("second"), result.resolution.mediaIds[second])
        assertEquals(setOf(second), result.resolution.conflicts.keys)
        assertEquals(setOf(alias), result.records.getValue(MediaId("first")).remoteAliases)
        assertTrue(result.records.getValue(MediaId("second")).remoteAliases.isEmpty())
    }

    @Test fun `alias does not join an object whose server copy is known only by id`() {
        val local = MediaSourceIdentity(MediaSourceKind.Local, "content://media/1")
        val linked = MediaSourceIdentity(MediaSourceKind.Memories, "42")
        val other = MediaSourceIdentity(MediaSourceKind.Memories, "43")
        val alias = MediaAlias(MediaAliasKind.Auid, "same")
        val shared = MediaId("shared")
        val result = reconcileMediaIdentities(
            candidates = listOf(MediaIdentityCandidate(other, MediaId("other"), setOf(alias))),
            initialRecords = listOf(
                MediaIdentityRecord(
                    MediaIdentity(shared, local.sourceKey, linked.sourceKey.toLong()),
                    localAliases = setOf(alias),
                ),
            ),
            mediaIdFactory = { error("published ID is present") },
        )
        assertEquals(MediaId("other"), result.resolution.mediaIds[other])
        assertEquals(setOf(alias), result.records.getValue(shared).localAliases)
    }

    @Test fun `persisted source identity outranks a stale alias`() {
        val source = MediaSourceIdentity(MediaSourceKind.Memories, "42")
        val alias = MediaAlias(MediaAliasKind.Auid, "same")
        val exact = MediaId("exact")
        val stale = MediaId("stale")

        val result = reconcileMediaIdentities(
            candidates = listOf(
                MediaIdentityCandidate(
                    source = source,
                    publishedMediaId = MediaId("new-published-id"),
                    aliases = setOf(alias),
                ),
            ),
            initialRecords = listOf(
                MediaIdentityRecord(MediaIdentity(exact, fileId = 42)),
                MediaIdentityRecord(
                    MediaIdentity(stale, localUri = "old"),
                    localAliases = setOf(alias),
                ),
            ),
            mediaIdFactory = { error("Persisted source identity must not generate an ID") },
        )

        assertEquals(exact, result.resolution.mediaIds[source])
        assertEquals(
            source,
            result.records.getValue(exact).identity.source(MediaSourceKind.Memories),
        )
        assertEquals(setOf(alias), result.records.getValue(stale).localAliases)
        assertTrue(result.records.getValue(exact).remoteAliases.isEmpty())
        assertEquals(
            setOf(exact, stale),
            result.resolution.conflicts.getValue(source).conflictingMediaIds,
        )
    }

    @Test fun `derived identity and day stay consistent through copy`() {
        val item = item(MediaAssetRef.MemoriesFile(42))
        val updated = item.copy(dayId = 20_001, assetRef = MediaAssetRef.MemoriesFile(43))
        assertEquals(20_001L, updated.day.toEpochDay())
        assertEquals(43L, updated.remoteFileId)
    }

    @Test fun `identity follows the copies present in this item`() {
        val local = MediaAssetRef.LocalContent("content://media/1", 1, 1)
        val remote = MediaAssetRef.MemoriesFile(42)
        val both = item(MediaAssetRef.LocalFirst(local, remote))
        val id = both.mediaId
        assertEquals(MediaIdentity(id, local.contentUri, 42), both.identity)
        assertEquals(
            MediaIdentity(id, localUri = local.contentUri),
            both.copy(assetRef = local).identity,
        )
        assertEquals(MediaIdentity(id, fileId = 42), both.copy(assetRef = remote).identity)
        assertThrows(IllegalArgumentException::class.java) { MediaIdentity(id) }
    }

    @Test fun `unified output is rejected by source projection boundaries`() {
        val item =
            item(
                MediaAssetRef.LocalFirst(
                    MediaAssetRef.LocalContent("content://media/1", 1, 1),
                    MediaAssetRef.MemoriesFile(42),
                ),
            )
        assertThrows(IllegalArgumentException::class.java) { LocalMediaProjection(listOf(item)) }
        assertThrows(IllegalArgumentException::class.java) { RemoteMediaProjection(listOf(item)) }
    }

    @Test fun `source projection owns its validated list`() {
        val items = mutableListOf(item(MediaAssetRef.MemoriesFile(42)))
        val projection = RemoteMediaProjection(items)
        items.clear()
        assertEquals(1, projection.items.size)
        assertThrows(UnsupportedOperationException::class.java) {
            (projection.items as MutableList).clear()
        }
    }

    private fun item(asset: MediaAssetRef) =
        MediaItem(
            MediaId("one"), 20_000, "one.jpg", "image/jpeg", 10, 10,
            null, null, null, null, null, 1, false, null, false, false, asset,
        )
}
