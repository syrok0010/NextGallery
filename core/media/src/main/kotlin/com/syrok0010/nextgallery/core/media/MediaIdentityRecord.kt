package com.syrok0010.nextgallery.core.media

/** The registry keeps matching hints per copy. They are not part of an exact MediaIdentity. */
data class MediaIdentityRecord(
    val identity: MediaIdentity,
    val localAliases: Set<MediaAlias> = emptySet(),
    val remoteAliases: Set<MediaAlias> = emptySet(),
) {
    val mediaId get() = identity.mediaId

    fun aliases(kind: MediaSourceKind): Set<MediaAlias> =
        when (kind) {
            MediaSourceKind.Local -> localAliases
            MediaSourceKind.Memories -> remoteAliases
        }

    /** Keep this object's ID. Only a standalone copy may leave its previous object. */
    fun link(linked: MediaSourceIdentity, previous: MediaIdentityRecord?): MediaIdentityRecord? {
        val occupied = identity.source(linked.source)
        if (occupied != null) return takeIf { occupied == linked }
        if (previous != null && previous.identity.sources().singleOrNull() != linked) return null
        return recordCopy(mediaId, linked, previous?.aliases(linked.source).orEmpty(), this)
    }
}

/** Update only the reporting side, preserving the other copy and its observations. */
internal fun recordCopy(
    id: MediaId,
    source: MediaSourceIdentity,
    aliases: Set<MediaAlias>,
    current: MediaIdentityRecord?,
): MediaIdentityRecord {
    val existing = current?.identity?.source(source.source)
    check(existing == null || existing == source) { "Multiple copies from one source" }
    return when (source.source) {
        MediaSourceKind.Local -> MediaIdentityRecord(
            MediaIdentity(id, source.sourceKey, current?.identity?.fileId),
            localAliases = aliases,
            remoteAliases = current?.remoteAliases.orEmpty(),
        )

        MediaSourceKind.Memories -> MediaIdentityRecord(
            MediaIdentity(id, current?.identity?.localUri, source.sourceKey.toLong()),
            localAliases = current?.localAliases.orEmpty(),
            remoteAliases = aliases,
        )
    }
}
