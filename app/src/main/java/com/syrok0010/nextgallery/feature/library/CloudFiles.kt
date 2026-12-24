package com.syrok0010.nextgallery.feature.library

import com.syrok0010.nextgallery.core.media.MediaItem
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentHashSetOf
import kotlinx.collections.immutable.toPersistentHashMap

/** A new structure starts a new set of metadata edits. StateFlow can skip intermediate edits. */
internal class CloudFiles private constructor(
    val byFileId: PersistentMap<Long, MediaItem>,
    private val structure: Any,
    private val edited: PersistentSet<Long>,
    private val parent: Any?,
    private val latest: Set<Long>,
) {
    constructor(files: Map<Long, MediaItem>) : this(
        files.toPersistentHashMap(),
        Any(),
        persistentHashSetOf(),
        null,
        emptySet(),
    )

    private val version = Any()

    fun changesSince(previous: CloudFiles): Set<Long>? =
        when {
            this === previous -> emptySet()
            structure !== previous.structure -> null
            parent === previous.version -> latest
            else -> edited
        }

    fun without(ids: Set<Long>): CloudFiles {
        val remaining = byFileId.builder()
        ids.forEach(remaining::remove)
        return CloudFiles(remaining.build())
    }

    fun observe(incoming: Map<Long, MediaItem>): CloudFiles {
        if (incoming.isEmpty()) return this
        val updated = byFileId.builder()
        val changed = mutableSetOf<Long>()
        var structural = false
        for ((id, item) in incoming) {
            val old = byFileId[id]
            if (old == item) continue
            updated[id] = item
            changed += id
            // All other changes may affect identity, grouping or order.
            val metadataOnly = old?.copy(isFavorite = item.isFavorite, etag = item.etag)
            if (metadataOnly != item) structural = true
        }
        if (changed.isEmpty()) return this
        if (structural) return CloudFiles(updated.build())
        return CloudFiles(updated.build(), structure, edited.addAll(changed), version, changed)
    }
}
