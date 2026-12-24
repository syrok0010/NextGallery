package com.syrok0010.nextgallery.core.media

/**
 * Source copies carry the assignment from resolve or a cache join. Only changes since then
 * need to be replayed. A forgotten copy stays absent until its source is indexed again.
 */
class MediaIdentityBindings private constructor(
    private val changes: Map<MediaSourceIdentity, MediaId?>,
) {
    constructor() : this(emptyMap())

    fun current(copy: MediaItem): MediaItem? {
        if (changes.isEmpty()) return copy
        val source = when (val asset = copy.assetRef) {
            is MediaAssetRef.LocalContent -> MediaSourceIdentity(
                MediaSourceKind.Local,
                asset.contentUri,
            )

            is MediaAssetRef.MemoriesFile -> MediaSourceIdentity(
                MediaSourceKind.Memories,
                asset.photoFileId.toString(),
            )

            is MediaAssetRef.LocalFirst -> error("Expected a source copy")
        }
        if (source !in changes) return copy
        val id = changes[source] ?: return null
        return if (id == copy.mediaId) copy else copy.copy(mediaId = id)
    }

    fun resolved(result: MediaIdentityReconciliation): MediaIdentityBindings {
        val updated = buildMap {
            for ((_, id, sources) in result.reassignments) {
                for (source in sources) put(source, id)
            }
            // A previously forgotten source can reappear with a new assignment.
            for ((source, id) in result.resolution.mediaIds) {
                if (source in changes && changes[source] != id) put(source, id)
            }
        }
        return if (updated.isEmpty()) this else MediaIdentityBindings(changes + updated)
    }

    fun linked(source: MediaSourceIdentity, id: MediaId): MediaIdentityBindings =
        if (changes[source] == id) this else MediaIdentityBindings(changes + (source to id))

    fun forgotten(sources: Collection<MediaSourceIdentity>): MediaIdentityBindings =
        MediaIdentityBindings(changes + sources.associateWith { null })
}
