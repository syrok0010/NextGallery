package com.syrok0010.nextgallery.feature.timeline.remote

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaIdentityRecord
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaIdentityResolution
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.reconcileMediaIdentities
import kotlinx.coroutines.flow.MutableStateFlow

class InMemoryMediaIdentityRegistry(
    private val mediaIdFactory: () -> MediaId = MediaId::generate,
) : MediaIdentityRegistry {
    override val bindings = MutableStateFlow(MediaIdentityBindings())
    private val records = mutableMapOf<MediaId, MediaIdentityRecord>()

    override suspend fun resolve(
        candidates: List<MediaIdentityCandidate>,
    ): MediaIdentityResolution {
        val result = reconcileMediaIdentities(candidates, records.values, mediaIdFactory)
        records.clear()
        records.putAll(result.records)
        bindings.value = bindings.value.resolved(result.resolution)
        return result.resolution
    }

    override suspend fun link(
        existing: MediaSourceIdentity,
        linked: MediaSourceIdentity,
    ): Boolean {
        val previous = find(linked)
        val joined = find(existing)?.link(linked, previous) ?: return false
        if (previous != null) records.remove(previous.mediaId)
        records[joined.mediaId] = joined
        bindings.value = bindings.value.linked(linked, joined.mediaId)
        return true
    }

    private fun find(source: MediaSourceIdentity) =
        records.values.firstOrNull { it.identity.source(source.source) == source }

    override suspend fun forget(sources: Collection<MediaSourceIdentity>) {
        for (source in sources) {
            val row = find(source) ?: continue
            if (row.identity.sources().size == 1) {
                records.remove(row.mediaId)
            } else {
                records[row.mediaId] = when (source.source) {
                    MediaSourceKind.Local -> row.copy(
                        identity = row.identity.copy(localUri = null),
                        localAliases = emptySet(),
                    )

                    MediaSourceKind.Memories -> row.copy(
                        identity = row.identity.copy(fileId = null),
                        remoteAliases = emptySet(),
                    )
                }
            }
        }
        bindings.value = bindings.value.forgotten(sources)
    }
}
