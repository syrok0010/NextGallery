package com.syrok0010.nextgallery.core.media

/** The registry keeps matching hints per copy. They are not part of an exact MediaIdentity. */
data class MediaIdentityRecord(
    val identity: MediaIdentity,
    val localAliases: Set<MediaAlias> = emptySet(),
    val remoteAliases: Set<MediaAlias> = emptySet(),
) {
    val mediaId get() = identity.mediaId

    fun aliasesFor(source: MediaSourceIdentity): Set<MediaAlias> =
        when (source) {
            is MediaSourceIdentity.Local -> localAliases
            is MediaSourceIdentity.Remote -> remoteAliases
        }

    /** Keep this object's ID. Only a standalone copy may leave its previous object. */
    fun link(linked: MediaSourceIdentity, previous: MediaIdentityRecord?): MediaIdentityRecord? {
        if (linked in identity) return this
        if (!identity.canAttach(linked)) return null
        if (previous != null && previous.identity.sources().singleOrNull() != linked) return null
        return recordCopy(mediaId, linked, previous?.aliasesFor(linked).orEmpty(), this)
    }
}

/** Update only the reporting side, preserving the other copy and its observations. */
internal fun recordCopy(
    id: MediaId,
    source: MediaSourceIdentity,
    aliases: Set<MediaAlias>,
    current: MediaIdentityRecord?,
): MediaIdentityRecord {
    val identity = current?.identity
    check(identity == null || source in identity || identity.canAttach(source)) {
        "Multiple copies from one source"
    }
    return when (source) {
        is MediaSourceIdentity.Local -> MediaIdentityRecord(
            MediaIdentity(id, source.uri, identity?.fileId),
            localAliases = aliases,
            remoteAliases = current?.remoteAliases.orEmpty(),
        )

        is MediaSourceIdentity.Remote -> MediaIdentityRecord(
            MediaIdentity(id, identity?.localUri, source.fileId),
            localAliases = current?.localAliases.orEmpty(),
            remoteAliases = aliases,
        )
    }
}
