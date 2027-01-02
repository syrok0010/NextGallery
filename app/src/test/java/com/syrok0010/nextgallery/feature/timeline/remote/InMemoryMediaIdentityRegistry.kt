package com.syrok0010.nextgallery.feature.timeline.remote

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaIdentityChange
import com.syrok0010.nextgallery.core.media.MediaIdentityChangeListener
import com.syrok0010.nextgallery.core.media.MediaIdentityRecord
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaIdentityResolution
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.reconcileMediaIdentities
import java.util.concurrent.CopyOnWriteArrayList

class InMemoryMediaIdentityRegistry(
    private val mediaIdFactory: () -> MediaId = MediaId::generate,
) : MediaIdentityRegistry {
    private val records = mutableMapOf<MediaId, MediaIdentityRecord>()
    private val listeners = CopyOnWriteArrayList<MediaIdentityChangeListener>()

    override fun addChangeListener(listener: MediaIdentityChangeListener): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    override suspend fun resolve(
        candidates: List<MediaIdentityCandidate>,
    ): MediaIdentityResolution {
        val result = reconcileMediaIdentities(candidates, records.values, mediaIdFactory)
        records.clear()
        records.putAll(result.records)
        return result.resolution
    }

    override suspend fun findMediaIds(
        sources: Collection<MediaSourceIdentity>,
    ): Map<MediaSourceIdentity, MediaId> =
        buildMap {
            for (source in sources) {
                find(source)?.let { put(source, it.mediaId) }
            }
        }

    override suspend fun link(
        existing: MediaSourceIdentity,
        linked: MediaSourceIdentity,
    ): Boolean {
        val previous = find(linked)
        val joined = find(existing)?.link(linked, previous) ?: return false
        if (previous != null) records.remove(previous.mediaId)
        records[joined.mediaId] = joined
        if (previous?.mediaId != joined.mediaId) {
            listeners.forEach {
                it.onIdentityChanged(
                    MediaIdentityChange.Linked(linked, joined.mediaId),
                )
            }
        }
        return true
    }

    private fun find(source: MediaSourceIdentity) =
        records.values.firstOrNull { source in it.identity }

    override suspend fun forget(sources: Collection<MediaSourceIdentity>) {
        if (sources.isEmpty()) return
        for (source in sources) {
            val row = find(source) ?: continue
            if (row.identity.sources().size == 1) {
                records.remove(row.mediaId)
            } else {
                records[row.mediaId] = when (source) {
                    is MediaSourceIdentity.Local -> row.copy(
                        identity = row.identity.copy(localUri = null),
                        localAliases = emptySet(),
                    )

                    is MediaSourceIdentity.Remote -> row.copy(
                        identity = row.identity.copy(fileId = null),
                        remoteAliases = emptySet(),
                    )
                }
            }
        }
        val forgotten = MediaIdentityChange.Forgotten(sources.toSet())
        listeners.forEach { it.onIdentityChanged(forgotten) }
    }

    override suspend fun retireLocalAliases(presentUris: Set<String>) {
        for ((id, row) in records.toMap()) {
            val uri = row.identity.localUri
            if (uri != null && uri !in presentUris && row.localAliases.isNotEmpty()) {
                records[id] = row.copy(localAliases = emptySet())
            }
        }
    }

    override suspend fun retireRemoteAliases(staleFileIds: Collection<Long>) {
        val stale = staleFileIds.toSet()
        for ((id, row) in records.toMap()) {
            val fileId = row.identity.fileId
            if (fileId != null && fileId in stale && row.remoteAliases.isNotEmpty()) {
                records[id] = row.copy(remoteAliases = emptySet())
            }
        }
    }
}
