package com.syrok0010.nextgallery.feature.timeline.remote

import com.syrok0010.nextgallery.core.media.MediaAlias
import com.syrok0010.nextgallery.core.media.MediaId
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
    private val sourceMediaIds = mutableMapOf<MediaSourceIdentity, MediaId>()
    private val aliasMediaIds = mutableMapOf<MediaAlias, MediaId>()

    override suspend fun resolve(
        candidates: List<MediaIdentityCandidate>,
    ): MediaIdentityResolution {
        val reconciliation = reconcileMediaIdentities(
            candidates = candidates,
            initialSourceMediaIds = sourceMediaIds,
            initialAliasMediaIds = aliasMediaIds,
            initialLocalMediaIds = sourceMediaIds
                .filterKeys { it.source == MediaSourceKind.Local }
                .values
                .toSet(),
            mediaIdFactory = mediaIdFactory,
        )
        bindings.value = bindings.value.resolved(reconciliation)
        sourceMediaIds.clear()
        sourceMediaIds.putAll(reconciliation.sourceMediaIds)
        aliasMediaIds.clear()
        aliasMediaIds.putAll(reconciliation.aliasMediaIds)
        return reconciliation.resolution
    }

    override suspend fun link(
        existing: MediaSourceIdentity,
        linked: MediaSourceIdentity,
    ): Boolean {
        val mediaId = sourceMediaIds[existing] ?: return false
        val previous = sourceMediaIds[linked]
        if (previous == mediaId) return true
        if (sourceMediaIds.any { (source, sourceMediaId) ->
                source.source == linked.source && sourceMediaId == mediaId
            }
        ) {
            return false
        }
        if (previous != null && previous != mediaId) {
            val previousSources = sourceMediaIds.filterValues { it == previous }.keys
            if (previousSources.any { it != linked }) {
                return false
            }
            sourceMediaIds.replaceAll { _, value -> if (value == previous) mediaId else value }
            aliasMediaIds.replaceAll { _, value -> if (value == previous) mediaId else value }
        }
        bindings.value = bindings.value.linked(linked, mediaId)
        sourceMediaIds[linked] = mediaId
        return true
    }

    override suspend fun forget(sources: Collection<MediaSourceIdentity>) {
        val forgotten = sources.toSet()
        remove { it in forgotten }
        bindings.value = bindings.value.forgotten(sources)
    }

    private fun remove(predicate: (MediaSourceIdentity) -> Boolean) {
        val removedMediaIds = sourceMediaIds
            .filterKeys(predicate)
            .values
            .toSet()
        sourceMediaIds.keys.removeAll(predicate)
        val retainedMediaIds = sourceMediaIds.values.toSet()
        aliasMediaIds.entries.removeAll { (_, mediaId) ->
            mediaId in removedMediaIds && mediaId !in retainedMediaIds
        }
    }
}
