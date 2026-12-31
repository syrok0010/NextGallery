package com.syrok0010.nextgallery.core.media

import kotlinx.coroutines.flow.StateFlow

enum class MediaAliasKind {
    Auid,
    Buid,
}

data class MediaAlias(val kind: MediaAliasKind, val value: String)

data class MediaIdentityConflict(
    val source: MediaSourceIdentity,
    val aliases: Set<MediaAlias>,
    val conflictingMediaIds: Set<MediaId>,
)

data class MediaIdentityCandidate(val source: MediaSourceIdentity, val aliases: Set<MediaAlias>)

fun mediaIdentityCandidate(source: MediaSourceIdentity, auid: String?, buid: String?) =
    MediaIdentityCandidate(
        source = source,
        aliases = mediaAliases(auid, buid),
    )

fun mediaAliases(auid: String?, buid: String?): Set<MediaAlias> =
    buildSet {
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
    suspend fun link(existing: MediaSourceIdentity, linked: MediaSourceIdentity): Boolean
}

data class MediaIdentityReconciliation(
    val resolution: MediaIdentityResolution,
    val records: Map<MediaId, MediaIdentityRecord>,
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
): MediaIdentityReconciliation = IdentityBatch(initialRecords, mediaIdFactory).resolve(candidates)

private class IdentityBatch(
    initial: Collection<MediaIdentityRecord>,
    private val mediaIdFactory: () -> MediaId,
) {
    private val records = initial.associateByTo(mutableMapOf()) { it.mediaId }
    private val ids = mutableMapOf<MediaSourceIdentity, MediaId>()
    private val conflicts = mutableMapOf<MediaSourceIdentity, MediaIdentityConflict>()

    // Both sides can report the same alias. Retiring one must leave the other indexed.
    private val owners = mutableMapOf<MediaAlias, MutableSet<MediaSourceIdentity>>()

    fun resolve(candidates: List<MediaIdentityCandidate>): MediaIdentityReconciliation {
        val observations = candidates.associate { it.source to it.aliases }
        for (record in records.values) {
            for (source in record.identity.sources()) {
                ids[source] = record.mediaId
                val stored = record.aliases(source.source)
                val current = observations[source]
                if (current == null || current == stored) {
                    for (alias in stored) index(source, alias)
                }
            }
        }

        val (known, discovered) = candidates.partition { it.source in ids }
        refreshKnown(known)
        discovered.forEach(::reconcile)
        val resolved = observations.keys.associateWith(ids::getValue)
        return MediaIdentityReconciliation(MediaIdentityResolution(resolved, conflicts), records)
    }

    private fun refreshKnown(known: List<MediaIdentityCandidate>) {
        // Changes that clash with stable observations cannot veto another update.
        val eligible = known.filter { candidate ->
            val id = ids.getValue(candidate.source)
            matches(candidate).all { it == id }
        }
        for (candidate in eligible) {
            for (alias in candidate.aliases) index(candidate.source, alias)
        }

        // Decide all conflicts against the same snapshot before withdrawing any claims.
        for (candidate in known) {
            val id = ids.getValue(candidate.source)
            val matches = matches(candidate)
            if (matches.any { it != id }) {
                conflicts[candidate.source] = MediaIdentityConflict(
                    candidate.source,
                    candidate.aliases,
                    matches + id,
                )
            }
        }
        for (candidate in known) {
            assign(candidate, ids.getValue(candidate.source))
        }
    }

    private fun matches(candidate: MediaIdentityCandidate): Set<MediaId> =
        buildSet {
            for (alias in candidate.aliases) {
                for (owner in owners[alias].orEmpty()) add(ids.getValue(owner))
            }
        }

    private fun reconcile(candidate: MediaIdentityCandidate) {
        val source = candidate.source
        val known = ids[source]
        val matches = matches(candidate)
        val matched = matches.singleOrNull()
        when {
            known != null -> {
                val conflict = if (matches.any { it != known }) matches + known else emptySet()
                assign(candidate, known, conflict)
            }

            matched != null && records.getValue(matched).identity.source(source.source) == null ->
                assign(candidate, matched)

            else -> assign(candidate, mediaIdFactory(), matches)
        }
    }

    private fun assign(
        candidate: MediaIdentityCandidate,
        id: MediaId,
        conflict: Set<MediaId> = emptySet(),
    ) {
        val source = candidate.source
        if (conflict.isNotEmpty()) {
            conflicts[source] = MediaIdentityConflict(source, candidate.aliases, conflict)
        }
        val aliases = if (source in conflicts) emptySet() else candidate.aliases
        val previous = records[id]
        if (source in conflicts) {
            for (alias in candidate.aliases) owners[alias]?.remove(source)
        }
        for (alias in previous?.aliases(source.source).orEmpty()) {
            if (alias !in aliases) owners[alias]?.remove(source)
        }
        records[id] = recordCopy(id, source, aliases, previous)
        ids[source] = id
        for (alias in aliases) index(source, alias)
    }

    private fun index(source: MediaSourceIdentity, alias: MediaAlias) {
        owners.getOrPut(alias) { HashSet(2) }.add(source)
    }
}
