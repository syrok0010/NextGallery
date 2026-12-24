package com.syrok0010.nextgallery.core.media

import kotlinx.coroutines.flow.StateFlow

enum class MediaAliasKind {
    Auid,
    Buid,
}

data class MediaAlias(
    val kind: MediaAliasKind,
    val value: String,
)

data class MediaIdentityConflict(
    val source: MediaSourceIdentity,
    val aliases: Set<MediaAlias>,
    val conflictingMediaIds: Set<MediaId>,
)

data class MediaIdentityCandidate(
    val source: MediaSourceIdentity,
    val publishedMediaId: MediaId? = null,
    val aliases: Set<MediaAlias>,
)

fun mediaIdentityCandidate(
    source: MediaSourceIdentity,
    publishedMediaId: MediaId? = null,
    auid: String?,
    buid: String?,
) = MediaIdentityCandidate(
    source = source,
    publishedMediaId = publishedMediaId,
    aliases = buildSet {
        auid?.takeIf(String::isNotBlank)?.let { add(MediaAlias(MediaAliasKind.Auid, it)) }
        buid?.takeIf(String::isNotBlank)?.let { add(MediaAlias(MediaAliasKind.Buid, it)) }
    },
)

data class MediaIdentityResolution(
    val mediaIds: Map<MediaSourceIdentity, MediaId>,
    val conflicts: List<MediaIdentityConflict>,
)

interface MediaIdentityRegistry {
    /** Current assignments for copies already returned by resolve or read from the cache. */
    val bindings: StateFlow<MediaIdentityBindings>

    suspend fun resolve(candidates: List<MediaIdentityCandidate>): MediaIdentityResolution

    /**
     * Drops copies that no longer exist, such as cloud files the app moved to the trash, with
     * their links and conflicts. The objects keep their other copies.
     */
    suspend fun forget(sources: Collection<MediaSourceIdentity>)

    /**
     * Records [linked] as the copy of the media already known as [existing] in [linked]'s source,
     * for example the server file just uploaded from a phone file. This exact link outranks
     * aliases. An object [linked] had alone may be merged, but an existing link is never replaced.
     * Returns true for an existing identical link and false when the link would
     * replace another source identity.
     */
    suspend fun link(
        existing: MediaSourceIdentity,
        linked: MediaSourceIdentity,
    ): Boolean
}

data class MediaIdentityReassignment(
    val from: MediaId,
    val to: MediaId,
    val sources: Set<MediaSourceIdentity>,
)

data class MediaIdentityReconciliation(
    val resolution: MediaIdentityResolution,
    val sourceMediaIds: Map<MediaSourceIdentity, MediaId>,
    val aliasMediaIds: Map<MediaAlias, MediaId>,
    val reassignments: List<MediaIdentityReassignment>,
)

/**
 * An alias joins a copy to an object only while that object has no other copy from the same
 * source: two local URIs or server files with one AUID stay two objects and are reported as a
 * conflict. [initialMediaSources] lists known copies of objects the aliases may point to.
 */
fun reconcileMediaIdentities(
    candidates: List<MediaIdentityCandidate>,
    initialSourceMediaIds: Map<MediaSourceIdentity, MediaId>,
    initialAliasMediaIds: Map<MediaAlias, MediaId>,
    initialLocalMediaIds: Set<MediaId>,
    mediaIdFactory: () -> MediaId,
    initialMediaSources: Map<MediaId, Set<MediaSourceIdentity>> = emptyMap(),
): MediaIdentityReconciliation {
    val sourceMediaIds = initialSourceMediaIds.toMutableMap()
    val aliasMediaIds = initialAliasMediaIds.toMutableMap()
    val localMediaIds = initialLocalMediaIds.toMutableSet()
    val mediaSources = mutableMapOf<MediaId, MutableSet<MediaSourceIdentity>>()
    initialMediaSources.forEach { (mediaId, sources) -> mediaSources.getOrPut(mediaId, ::mutableSetOf) += sources }
    initialSourceMediaIds.forEach { (source, mediaId) -> mediaSources.getOrPut(mediaId, ::mutableSetOf) += source }
    fun assign(source: MediaSourceIdentity, mediaId: MediaId) {
        sourceMediaIds[source]?.let { previous -> mediaSources[previous]?.remove(source) }
        sourceMediaIds[source] = mediaId
        mediaSources.getOrPut(mediaId, ::mutableSetOf) += source
    }
    val conflicts = mutableListOf<MediaIdentityConflict>()
    val resolved = mutableMapOf<MediaSourceIdentity, MediaId>()
    val reassignments = mutableListOf<MediaIdentityReassignment>()

    fun reconcile(candidate: MediaIdentityCandidate) {
        val knownSourceMediaId = sourceMediaIds[candidate.source]
        val publishedMediaId = knownSourceMediaId
            ?: candidate.publishedMediaId
            ?: mediaIdFactory()
        val matchedMediaIds = candidate.aliases.mapNotNull(aliasMediaIds::get).toSet()

        // A persisted source identity is an exact link. A stale or colliding alias
        // must never move that source to another MediaId.
        if (knownSourceMediaId != null) {
            val conflictingMediaIds = matchedMediaIds - knownSourceMediaId
            if (conflictingMediaIds.isNotEmpty()) {
                conflicts += MediaIdentityConflict(
                    source = candidate.source,
                    aliases = candidate.aliases,
                    conflictingMediaIds = conflictingMediaIds + knownSourceMediaId,
                )
                assign(candidate.source, knownSourceMediaId)
                resolved[candidate.source] = knownSourceMediaId
                return
            }
            assign(candidate.source, knownSourceMediaId)
            candidate.aliases.forEach { alias -> aliasMediaIds[alias] = knownSourceMediaId }
            if (candidate.source.source == MediaSourceKind.Local) localMediaIds += knownSourceMediaId
            resolved[candidate.source] = knownSourceMediaId
            return
        }

        val occupied = matchedMediaIds.any { mediaId ->
            mediaSources[mediaId].orEmpty().any {
                it != candidate.source && it.source == candidate.source.source
            }
        }
        if (matchedMediaIds.size > 1 || occupied) {
            conflicts += MediaIdentityConflict(
                source = candidate.source,
                aliases = candidate.aliases,
                conflictingMediaIds = matchedMediaIds,
            )
            val separateMediaId = if (publishedMediaId in matchedMediaIds) mediaIdFactory() else publishedMediaId
            assign(candidate.source, separateMediaId)
            resolved[candidate.source] = separateMediaId
            return
        }

        val matchedMediaId = matchedMediaIds.singleOrNull()
        val mediaId = if (
            candidate.source.source == MediaSourceKind.Local &&
            matchedMediaId != null &&
            matchedMediaId !in localMediaIds
        ) {
            sourceMediaIds.replaceAll { _, value -> if (value == matchedMediaId) publishedMediaId else value }
            val moved = mediaSources.remove(matchedMediaId).orEmpty()
            mediaSources.getOrPut(publishedMediaId, ::mutableSetOf) += moved
            aliasMediaIds.replaceAll { _, value -> if (value == matchedMediaId) publishedMediaId else value }
            reassignments += MediaIdentityReassignment(matchedMediaId, publishedMediaId, moved)
            publishedMediaId
        } else {
            matchedMediaId ?: publishedMediaId
        }
        assign(candidate.source, mediaId)
        candidate.aliases.forEach { alias -> aliasMediaIds[alias] = mediaId }
        if (candidate.source.source == MediaSourceKind.Local) localMediaIds += mediaId
        resolved[candidate.source] = mediaId
    }

    // Copies already joined to an object keep it before other copies may claim it by alias.
    val (localCandidates, otherCandidates) = candidates.partition { it.source.source == MediaSourceKind.Local }
    localCandidates.forEach(::reconcile)
    val (joined, unjoined) = otherCandidates.partition { candidate ->
        (sourceMediaIds[candidate.source] ?: candidate.publishedMediaId) in
            candidate.aliases.mapNotNull(aliasMediaIds::get)
    }
    (joined + unjoined).forEach(::reconcile)

    return MediaIdentityReconciliation(
        resolution = MediaIdentityResolution(resolved, conflicts),
        sourceMediaIds = sourceMediaIds,
        aliasMediaIds = aliasMediaIds,
        reassignments = reassignments,
    )
}
