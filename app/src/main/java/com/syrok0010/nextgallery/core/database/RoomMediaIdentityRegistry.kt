package com.syrok0010.nextgallery.core.database

import androidx.room.withTransaction
import com.syrok0010.nextgallery.core.media.MediaAlias
import com.syrok0010.nextgallery.core.media.MediaAliasKind
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.core.media.MediaIdentityBindings
import com.syrok0010.nextgallery.core.media.MediaIdentityCandidate
import com.syrok0010.nextgallery.core.media.MediaIdentityConflict
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaIdentityResolution
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.reconcileMediaIdentities
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class RoomMediaIdentityRegistry(
    private val database: NextGalleryDatabase,
    private val mediaIdFactory: () -> MediaId = MediaId::generate,
) : MediaIdentityRegistry {
    private val dao = database.mediaIdentityDao()
    private val writes = Mutex()
    private val mutableBindings = MutableStateFlow(MediaIdentityBindings())
    override val bindings = mutableBindings.asStateFlow()

    // Keep commits and publications in the same order, including cancellation after a commit.
    private suspend fun <T> commit(
        write: suspend (MediaIdentityBindings) -> Pair<T, MediaIdentityBindings>,
    ): T =
        writes.withLock {
            withContext(NonCancellable) {
                val (result, next) = database.withTransaction { write(bindings.value) }
                mutableBindings.value = next
                result
            }
        }

    override suspend fun resolve(
        candidates: List<MediaIdentityCandidate>,
    ): MediaIdentityResolution {
        if (candidates.isEmpty()) return MediaIdentityResolution(emptyMap(), emptyList())

        return commit { current ->
            val rows = lookup(candidates)
            val observations = candidates.associate { it.source to it.aliases }
            val sources = mutableMapOf<MediaSourceIdentity, MediaId>()
            val aliases = mutableMapOf<MediaSourceIdentity, Set<MediaAlias>>()
            val owners = mutableMapOf<MediaAlias, MediaId>()
            for (row in rows) {
                val id = row.identity.mediaId
                for (source in row.identity.sources()) {
                    sources[source] = id
                    val stored = row.aliases(source.source)
                    aliases[source] = stored
                    // Ignore retired aliases only on the side indexed in this batch.
                    val observed = observations[source]
                    for (alias in stored) {
                        if (observed == null || alias in observed) owners[alias] = id
                    }
                }
            }
            val reconciliation = reconcileMediaIdentities(
                candidates = candidates,
                initialSourceMediaIds = sources,
                initialAliasMediaIds = owners,
                initialLocalMediaIds = rows.mapNotNullTo(mutableSetOf()) { row ->
                    row.identity.mediaId.takeIf { row.identity.localUri != null }
                },
                mediaIdFactory = mediaIdFactory,
            )
            val resolution = reconciliation.resolution
            val conflicts = resolution.conflicts.associateBy { it.source }
            for ((source, observed) in observations) {
                aliases[source] = if (source in conflicts) emptySet() else observed
            }
            persist(rows, reconciliation.sourceMediaIds, aliases)
            forEachChunk(observations.keys - conflicts.keys, dao::deleteConflicts)
            if (conflicts.isNotEmpty()) dao.upsertConflicts(conflicts.values.map { it.toEntity() })
            resolution to current.resolved(reconciliation)
        }
    }

    private suspend fun persist(
        rows: List<MediaIdentityEntity>,
        assignments: Map<MediaSourceIdentity, MediaId>,
        aliases: Map<MediaSourceIdentity, Set<MediaAlias>>,
    ) {
        val previous = rows.associateBy { it.identity.mediaId }
        val grouped = assignments.entries.groupBy({ it.value }, { it.key })
        val next = grouped.mapValues { (id, sources) ->
            val local = sources.singleOrNull { it.source == MediaSourceKind.Local }
            val remote = sources.singleOrNull { it.source == MediaSourceKind.Memories }
            check(
                sources.size == listOfNotNull(local, remote).size,
            ) { "Multiple copies from one source" }
            val phone = aliases[local].orEmpty()
            val cloud = aliases[remote].orEmpty()
            MediaIdentityEntity(
                identity = MediaIdentity(id, local?.sourceKey, remote?.sourceKey?.toLong()),
                localAuid = phone.valueOf(MediaAliasKind.Auid),
                localBuid = phone.valueOf(MediaAliasKind.Buid),
                remoteAuid = cloud.valueOf(MediaAliasKind.Auid),
                remoteBuid = cloud.valueOf(MediaAliasKind.Buid),
            )
        }
        // Release moved keys before inserting or updating the surviving row in this transaction.
        (previous.keys - next.keys)
            .map { it.value }
            .chunked(
                QUERY_CHUNK_SIZE,
            ).forEach { dao.delete(it) }
        val changed = next.filter { (id, row) -> previous[id] != row }
        val (updates, inserts) = changed.values.partition { it.identity.mediaId in previous }
        if (updates.isNotEmpty()) dao.update(updates)
        if (inserts.isNotEmpty()) dao.insert(inserts)
    }

    private suspend fun lookup(
        candidates: List<MediaIdentityCandidate>,
    ): List<MediaIdentityEntity> {
        val exact = candidates.groupBy { it.source.source }.flatMap { (kind, copies) ->
            copies
                .map { it.source.sourceKey }
                .distinct()
                .chunked(
                    QUERY_CHUNK_SIZE,
                ).flatMap { keys ->
                    when (kind) {
                        MediaSourceKind.Local -> dao.byLocalUris(keys)
                        MediaSourceKind.Memories -> dao.byFileIds(keys.map(String::toLong))
                    }
                }
        }
        val aliased = candidates
            .flatMapTo(mutableSetOf()) { it.aliases }
            .groupBy { it.kind }
            .flatMap { (kind, aliases) ->
                aliases.map { it.value }.chunked(QUERY_CHUNK_SIZE).flatMap { values ->
                    when (kind) {
                        MediaAliasKind.Auid -> dao.byAuid(values)
                        MediaAliasKind.Buid -> dao.byBuid(values)
                    }
                }
            }
        return (exact + aliased).distinctBy { it.identity.mediaId }
    }

    private suspend fun forEachChunk(
        sources: Collection<MediaSourceIdentity>,
        action: suspend (MediaSourceKind, List<String>) -> Unit,
    ) {
        sources.groupBy({ it.source }, { it.sourceKey }).forEach { (kind, keys) ->
            keys.distinct().chunked(QUERY_CHUNK_SIZE).forEach { action(kind, it) }
        }
    }

    override suspend fun forget(sources: Collection<MediaSourceIdentity>) {
        if (sources.isEmpty()) return
        commit { current ->
            forEachChunk(sources) { kind, keys ->
                when (kind) {
                    MediaSourceKind.Local -> {
                        dao.deleteLocalOnly(keys)
                        dao.detachLocal(keys)
                    }

                    MediaSourceKind.Memories -> {
                        val ids = keys.map(String::toLong)
                        database.memoriesTimelineDao().deleteFiles(ids)
                        dao.deleteRemoteOnly(ids)
                        dao.detachRemote(ids)
                    }
                }
                dao.deleteConflicts(kind, keys)
            }
            Unit to current.forgotten(sources)
        }
    }

    override suspend fun link(
        existing: MediaSourceIdentity,
        linked: MediaSourceIdentity,
    ): Boolean =
        commit { current ->
            val row = dao.find(existing) ?: return@commit false to current
            val occupied = row.identity.sources().find { it.source == linked.source }
            if (occupied != null && occupied != linked) return@commit false to current
            if (occupied == null) {
                // A file indexed between PUT and the follow-up can have its own standalone row.
                val previous = dao.find(linked)
                if (previous != null) {
                    if (previous.identity.sources().size != 1) return@commit false to current
                    dao.delete(listOf(previous.identity.mediaId.value))
                }
                val joined = when (linked.source) {
                    MediaSourceKind.Local -> row.copy(
                        identity = row.identity.copy(localUri = linked.sourceKey),
                        localAuid = previous?.localAuid,
                        localBuid = previous?.localBuid,
                    )

                    MediaSourceKind.Memories -> row.copy(
                        identity = row.identity.copy(fileId = linked.sourceKey.toLong()),
                        remoteAuid = previous?.remoteAuid,
                        remoteBuid = previous?.remoteBuid,
                    )
                }
                dao.update(listOf(joined))
            }
            dao.deleteConflicts(linked.source, listOf(linked.sourceKey))
            true to current.linked(linked, row.identity.mediaId)
        }

    suspend fun conflicts(): List<MediaIdentityConflict> =
        dao.conflicts().map { entity ->
            MediaIdentityConflict(
                source = MediaSourceIdentity(entity.source, entity.sourceKey),
                aliases = buildSet {
                    entity.auid?.let { add(MediaAlias(MediaAliasKind.Auid, it)) }
                    entity.buid?.let { add(MediaAlias(MediaAliasKind.Buid, it)) }
                },
                conflictingMediaIds = entity.conflictingMediaIds
                    .split(
                        CONFLICT_SEPARATOR,
                    ).filter(String::isNotBlank)
                    .mapTo(mutableSetOf(), ::MediaId),
            )
        }

    private fun MediaIdentityConflict.toEntity() =
        MediaIdentityConflictEntity(
            source = source.source,
            sourceKey = source.sourceKey,
            auid = aliases.valueOf(MediaAliasKind.Auid),
            buid = aliases.valueOf(MediaAliasKind.Buid),
            conflictingMediaIds = conflictingMediaIds
                .map {
                    it.value
                }.sorted()
                .joinToString(CONFLICT_SEPARATOR),
        )

    private companion object {
        // An alias query binds every value twice, once for each side of the identity row.
        const val QUERY_CHUNK_SIZE = 400
        const val CONFLICT_SEPARATOR = "\n"
    }
}

private fun MediaIdentity.sources(): List<MediaSourceIdentity> =
    listOfNotNull(
        localUri?.let { MediaSourceIdentity(MediaSourceKind.Local, it) },
        fileId?.let { MediaSourceIdentity(MediaSourceKind.Memories, it.toString()) },
    )

internal fun MediaIdentityEntity.aliases(source: MediaSourceKind): Set<MediaAlias> =
    buildSet {
        val auid = if (source == MediaSourceKind.Local) localAuid else remoteAuid
        val buid = if (source == MediaSourceKind.Local) localBuid else remoteBuid
        auid?.let { add(MediaAlias(MediaAliasKind.Auid, it)) }
        buid?.let { add(MediaAlias(MediaAliasKind.Buid, it)) }
    }

private fun Set<MediaAlias>.valueOf(kind: MediaAliasKind): String? =
    firstOrNull {
        it.kind == kind
    }?.value
