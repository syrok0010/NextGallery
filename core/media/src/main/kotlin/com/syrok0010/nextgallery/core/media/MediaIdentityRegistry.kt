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
    aliases = mediaAliases(auid, buid),
)

fun mediaAliases(auid: String?, buid: String?): Set<MediaAlias> = buildSet {
    auid?.takeIf(String::isNotBlank)?.let { add(MediaAlias(MediaAliasKind.Auid, it)) }
    buid?.takeIf(String::isNotBlank)?.let { add(MediaAlias(MediaAliasKind.Buid, it)) }
}

data class MediaIdentityResolution(
    val mediaIds: Map<MediaSourceIdentity, MediaId>,
    val conflicts: Map<MediaSourceIdentity, MediaIdentityConflict>,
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
    val records: Map<MediaId, MediaIdentityRecord>,
    val reassignments: List<MediaIdentityReassignment>,
)

/**
 * An alias joins a copy to an object only while that object has no other copy from the same
 * source: two local URIs or server files with one AUID stay two objects and are reported as a
 * conflict. The input includes both copies even when only one is being indexed.
 */
fun reconcileMediaIdentities(
    candidates: List<MediaIdentityCandidate>,
    initialRecords: Collection<MediaIdentityRecord>,
    mediaIdFactory: () -> MediaId,
): MediaIdentityReconciliation {
    val records = initialRecords.associateByTo(mutableMapOf()) { it.mediaId }
    val sourceMediaIds = mutableMapOf<MediaSourceIdentity, MediaId>()
    val aliasMediaIds = mutableMapOf<MediaAlias, MediaId>()
    val observations = candidates.associate { it.source to it.aliases }
    for (record in initialRecords) {
        for (source in record.identity.sources()) {
            sourceMediaIds[source] = record.mediaId
            // Retire outdated hints before matching any candidate in the batch.
            val current = observations[source]
            for (alias in record.aliases(source.source)) {
                if (current == null || alias in current) aliasMediaIds[alias] = record.mediaId
            }
        }
    }

    val conflicts = mutableMapOf<MediaSourceIdentity, MediaIdentityConflict>()
    val resolved = mutableMapOf<MediaSourceIdentity, MediaId>()
    val reassignments = mutableListOf<MediaIdentityReassignment>()

    fun assign(candidate: MediaIdentityCandidate, id: MediaId, conflict: Set<MediaId> = emptySet()) {
        val source = candidate.source
        if (conflict.isNotEmpty()) {
            conflicts[source] = MediaIdentityConflict(source, candidate.aliases, conflict)
        }
        val aliases = if (source in conflicts) emptySet() else candidate.aliases
        records[id] = recordCopy(id, source, aliases, records[id])
        resolved[source] = id
        sourceMediaIds[source] = id
        for (alias in aliases) aliasMediaIds[alias] = id
    }

    fun reconcile(candidate: MediaIdentityCandidate) {
        val knownSourceMediaId = sourceMediaIds[candidate.source]
        val publishedMediaId = knownSourceMediaId
            ?: candidate.publishedMediaId
            ?: mediaIdFactory()
        val matchedMediaIds = candidate.aliases.mapNotNull(aliasMediaIds::get).toSet()

        // A persisted source identity is an exact link. A stale or colliding alias
        // must never move that source to another MediaId.
        if (knownSourceMediaId != null) {
            val conflict = if (matchedMediaIds.any { it != knownSourceMediaId }) {
                matchedMediaIds + knownSourceMediaId
            } else {
                emptySet()
            }
            assign(candidate, knownSourceMediaId, conflict)
            return
        }

        val occupied = matchedMediaIds.any { records[it]?.identity?.source(candidate.source.source) != null }
        if (matchedMediaIds.size > 1 || occupied) {
            val separateId = if (publishedMediaId in matchedMediaIds) mediaIdFactory() else publishedMediaId
            assign(candidate, separateId, matchedMediaIds)
            return
        }

        val matchedMediaId = matchedMediaIds.singleOrNull()
        val mediaId = if (
            candidate.source.source == MediaSourceKind.Local &&
            matchedMediaId != null &&
            matchedMediaId != publishedMediaId
        ) {
            // The local copy keeps its published ID. Only the matching remote copy moves.
            val remote = records.remove(matchedMediaId) ?: error("Alias without a media object")
            check(publishedMediaId !in records) { "Cannot replace an existing media object" }
            records[publishedMediaId] = remote.copy(identity = remote.identity.copy(mediaId = publishedMediaId))
            val moved = remote.identity.sources().toSet()
            for (source in moved) sourceMediaIds[source] = publishedMediaId
            for (alias in remote.remoteAliases) {
                if (aliasMediaIds[alias] == matchedMediaId) aliasMediaIds[alias] = publishedMediaId
            }
            reassignments += MediaIdentityReassignment(matchedMediaId, publishedMediaId, moved)
            publishedMediaId
        } else {
            matchedMediaId ?: publishedMediaId
        }
        assign(candidate, mediaId)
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
        records = records,
        reassignments = reassignments,
    )
}
