package com.syrok0010.nextgallery.feature.timeline.remote

import com.syrok0010.nextgallery.core.media.MediaAlias
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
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
    private val identities = mutableMapOf<MediaId, MediaIdentity>()
    private val aliasMediaIds = mutableMapOf<MediaAlias, MediaId>()

    override suspend fun resolve(
        candidates: List<MediaIdentityCandidate>,
    ): MediaIdentityResolution {
        val reconciliation = reconcileMediaIdentities(
            candidates = candidates,
            initialIdentities = identities.values,
            initialAliasMediaIds = aliasMediaIds,
            mediaIdFactory = mediaIdFactory,
        )
        bindings.value = bindings.value.resolved(reconciliation)
        identities.clear()
        identities.putAll(reconciliation.identities)
        aliasMediaIds.clear()
        aliasMediaIds.putAll(reconciliation.aliasMediaIds)
        return reconciliation.resolution
    }

    override suspend fun link(
        existing: MediaSourceIdentity,
        linked: MediaSourceIdentity,
    ): Boolean {
        val row = find(existing) ?: return false
        val occupied = row.source(linked.source)
        if (occupied != null) return occupied == linked
        val previous = find(linked)
        if (previous != null) {
            if (previous.sources().size > 1) return false
            identities.remove(previous.mediaId)
            aliasMediaIds.replaceAll { _, id -> if (id == previous.mediaId) row.mediaId else id }
        }
        identities[row.mediaId] = when (linked.source) {
            MediaSourceKind.Local -> row.copy(localUri = linked.sourceKey)
            MediaSourceKind.Memories -> row.copy(fileId = linked.sourceKey.toLong())
        }
        bindings.value = bindings.value.linked(linked, row.mediaId)
        return true
    }

    private fun find(source: MediaSourceIdentity) =
        identities.values.firstOrNull { it.source(source.source) == source }

    override suspend fun forget(sources: Collection<MediaSourceIdentity>) {
        for (source in sources) {
            val row = find(source) ?: continue
            if (row.sources().size == 1) {
                identities.remove(row.mediaId)
                aliasMediaIds.values.removeAll { it == row.mediaId }
            } else {
                identities[row.mediaId] = when (source.source) {
                    MediaSourceKind.Local -> row.copy(localUri = null)
                    MediaSourceKind.Memories -> row.copy(fileId = null)
                }
            }
        }
        bindings.value = bindings.value.forgotten(sources)
    }
}
