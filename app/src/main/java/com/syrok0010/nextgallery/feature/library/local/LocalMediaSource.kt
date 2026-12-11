package com.syrok0010.nextgallery.feature.library.local

import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaAliases
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MemoriesMediaIdentity
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.mediaIdentityCandidate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

@Serializable
data class LocalMediaMetadata(
    val contentUri: String,
    val displayName: String,
    val mimeType: String?,
    val width: Int?,
    val height: Int?,
    val sizeBytes: Long,
    val dateTakenMillis: Long?,
    val captureEpochSeconds: Long? = null,
    val captureDayId: Int? = null,
    val imageUniqueId: String? = null,
    val dateModifiedSeconds: Long?,
    val dateAddedSeconds: Long?,
    val durationMillis: Long?,
    val isVideo: Boolean,
    val generationModified: Long? = null,
    val volumeName: String? = null,
    val relativePath: String? = null,
)

data class LocalMediaBatch(
    val metadata: List<LocalMediaMetadata>,
    val progress: LocalMediaIndexProgress,
    val unavailableContentUris: Set<String> = emptySet(),
)

data class LocalMediaIndexProgress(
    val indexedCount: Int,
    val totalCount: Int,
)

/** Progress-only updates retain the same immutable items instance. */
data class LocalMediaIndexState(
    val items: List<MediaItem>,
    val progress: LocalMediaIndexProgress?,
    val failure: Boolean = false,
    val processed: LocalMediaIndexProgress? = progress,
    val initial: Boolean = false,
    val hasAccess: Boolean = true,
)

fun interface LocalMediaReader {
    fun readBatches(batchSize: Int): Flow<LocalMediaBatch>
}

fun interface LocalMediaChangeObserver {
    fun changes(): Flow<Unit>
}

interface LocalMediaProjectionStore {
    suspend fun loadLocalMediaProjection(): List<MediaItem>
    suspend fun saveLocalMediaBatch(items: List<MediaItem>)
    suspend fun removeLocalCopies(contentUris: Set<String>)
    suspend fun finishLocalMediaReconciliation(contentUris: Set<String>)
}

@OptIn(FlowPreview::class)
class LocalMediaSource(
    private val reader: LocalMediaReader,
    private val projectionStore: LocalMediaProjectionStore,
    private val identityRegistry: MediaIdentityRegistry,
    private val changeObserver: LocalMediaChangeObserver,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val changeDebounce: Duration = DEFAULT_CHANGE_DEBOUNCE,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val publicationInterval: Duration = 250.milliseconds,
) {
    // Serialize projection writes with trash, never with the MediaStore read itself.
    private val writes = Mutex()
    private var active: Catalog? = null

    internal suspend fun copiesTrashed(uris: Set<String>) = withContext(computationDispatcher) {
        if (uris.isEmpty()) return@withContext
        writes.withLock {
            active?.remove(uris)
            projectionStore.removeLocalCopies(uris)
        }
    }

    /**
     * Publishes local media while [access] is [LocalMediaPermissionMode.Full].
     * Any other mode (including null) publishes an empty index and stops MediaStore work.
     */
    fun updates(
        reconcileRequests: Flow<Unit> = emptyFlow(),
        access: Flow<LocalMediaPermissionMode?> = flowOf(LocalMediaPermissionMode.Full),
    ): Flow<LocalMediaIndexState> = channelFlow {
        access.distinctUntilChanged().collectLatest { mode ->
            if (mode != LocalMediaPermissionMode.Full) {
                send(LocalMediaIndexState(items = emptyList(), progress = null, hasAccess = false))
                return@collectLatest
            }

            val catalog = Catalog(channel)
            try {
                writes.withLock {
                    check(active == null) { "Local indexing already running" }
                    catalog.loadCache()
                    active = catalog
                }
                catalog.run(reconcileRequests)
            } finally {
                withContext(NonCancellable) {
                    writes.withLock { if (active === catalog) active = null }
                }
            }
        }
    }.flowOn(computationDispatcher)

    /** One full-access interval. Cache, trash and scan batches publish through the same writer. */
    private inner class Catalog(private val output: SendChannel<LocalMediaIndexState>) {
        private val removed = mutableSetOf<String>()
        private var published = LocalMediaIndexState(emptyList(), progress = null)
        private var initialScan = false

        private suspend fun publish(state: LocalMediaIndexState) {
            published = state
            output.send(state)
        }

        suspend fun loadCache() {
            val cached = runCatching { projectionStore.loadLocalMediaProjection() }.getOrDefault(emptyList())
            initialScan = cached.isEmpty()
            publish(LocalMediaIndexState(cached, progress = null, initial = initialScan))
        }

        suspend fun remove(uris: Set<String>) {
            removed.addAll(uris)
            publish(published.copy(items = published.items.filterNot { it.localContentUri() in uris }))
        }

        private suspend fun publishFailure() = writes.withLock {
            publish(LocalMediaIndexState(published.items, progress = null, failure = true))
        }

        suspend fun run(reconcileRequests: Flow<Unit>) = coroutineScope {
            val reconcileTriggers = Channel<Unit>(Channel.CONFLATED)
            launch(start = CoroutineStart.UNDISPATCHED) {
                changeObserver.changes().debounce(changeDebounce).collect {
                    reconcileTriggers.trySend(Unit)
                }
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                reconcileRequests.collect {
                    reconcileTriggers.trySend(Unit)
                }
            }
            var volumeRetries = 0
            reconcileTriggers.trySend(Unit)
            for (ignored in reconcileTriggers) {
                try {
                    reconcile()
                    volumeRetries = 0
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: MediaStoreChangedDuringScanException) {
                    if (volumeRetries < MAX_VOLUME_RETRIES) {
                        volumeRetries += 1
                        reconcileTriggers.trySend(Unit)
                    } else {
                        volumeRetries = 0
                        publishFailure()
                    }
                } catch (_: Exception) {
                    volumeRetries = 0
                    publishFailure()
                }
            }
        }

        private suspend fun reconcile() {
            // A new query can see files restored from trash. An old cursor cannot undo a deletion.
            val itemsByUri = writes.withLock {
                removed.clear()
                published.items.associateByTo(linkedMapOf()) { it.localContentUri() }
            }
            val seenUris = mutableSetOf<String>()
            var dirty = false
            var lastPublication = TimeSource.Monotonic.markNow()
            var completed = false

            reader.readBatches(batchSize).collect { batch ->
                writes.withLock {
                    check(!completed) { "MediaStore emitted data after completion" }
                    val metadata = if (removed.isEmpty()) batch.metadata else {
                        removed.forEach(itemsByUri::remove)
                        batch.metadata.filterNot { it.contentUri in removed }
                    }
                    val mappedItems = mapMetadata(metadata, itemsByUri)
                    val changedItems = mappedItems.filter { itemsByUri[it.localContentUri()] != it }
                    projectionStore.saveLocalMediaBatch(changedItems)
                    // A row without usable timeline metadata still proves the source exists.
                    seenUris.addAll(metadata.map { it.contentUri })
                    mappedItems.forEach { item ->
                        val uri = item.localContentUri()
                        itemsByUri[uri] = item
                    }
                    dirty = dirty || changedItems.isNotEmpty()
                    completed = batch.progress.indexedCount >= batch.progress.totalCount
                    if (completed) {
                        seenUris.addAll(batch.unavailableContentUris)
                        seenUris.removeAll(removed)
                        projectionStore.finishLocalMediaReconciliation(seenUris)
                        dirty = itemsByUri.keys.retainAll(seenUris) || dirty
                    }
                    if (dirty && (completed || lastPublication.elapsedNow() >= publicationInterval)) {
                        published = published.copy(items = itemsByUri.values.toList().sortedForTimeline())
                        dirty = false
                        lastPublication = TimeSource.Monotonic.markNow()
                    }
                    val scanningInitial = initialScan
                    if (completed) initialScan = false
                    publish(
                        LocalMediaIndexState(
                            published.items,
                            if (completed) null else batch.progress,
                            processed = batch.progress,
                            initial = !completed && scanningInitial,
                        ),
                    )
                }
            }
            check(completed) { "MediaStore scan ended without a complete result" }
        }
    }

    private suspend fun mapMetadata(
        metadata: List<LocalMediaMetadata>,
        existingItems: Map<String, MediaItem>,
    ): List<MediaItem> {
        val drafts = metadata.mapNotNull { item ->
            val timestamp = item.timelineEpochSeconds() ?: return@mapNotNull null
            val aliases = MemoriesMediaIdentity.calculate(
                baseName = item.displayName,
                sizeBytes = item.sizeBytes,
                dateTakenMillis = item.dateTakenMillis ?: 0,
                imageUniqueId = item.imageUniqueId,
            )
            LocalMediaDraft(item, timestamp, aliases, item.captureDayId ?: localMediaDayId(timestamp))
        }
        val unchangedItems = drafts.mapNotNull { draft ->
            existingItems[draft.metadata.contentUri]?.takeIf { existing ->
                draft.toMediaItem(existing.mediaId) == existing
            }
        }.associateBy { it.localContentUri() }
        val candidates = drafts.filterNot { it.metadata.contentUri in unchangedItems }.map { draft ->
            mediaIdentityCandidate(
                source = draft.metadata.sourceIdentity(),
                auid = draft.aliases.auid,
                buid = draft.aliases.buid,
            )
        }
        val resolution = identityRegistry.resolve(candidates)
        return drafts.map { draft ->
            unchangedItems[draft.metadata.contentUri]
                ?: draft.toMediaItem(resolution.mediaIds.getValue(draft.metadata.sourceIdentity()))
        }
    }

    private fun LocalMediaDraft.toMediaItem(mediaId: MediaId): MediaItem = LocalMediaProjectionItem(
        mediaId = mediaId,
        contentUri = metadata.contentUri,
        displayName = metadata.displayName,
        mimeType = metadata.mimeType,
        width = metadata.width,
        height = metadata.height,
        takenAtEpochSeconds = timelineEpochSeconds,
        dayId = dayId,
        modifiedAtEpochSeconds = metadata.dateModifiedSeconds,
        sizeBytes = metadata.sizeBytes,
        isVideo = metadata.isVideo,
        videoDurationSeconds = metadata.durationMillis?.takeIf { it > 0 }?.div(1_000),
        auid = aliases.auid,
        buid = aliases.buid,
        volumeName = metadata.volumeName,
        relativePath = metadata.relativePath,
    ).toMediaItem()

    private fun LocalMediaMetadata.timelineEpochSeconds(): Long? =
        captureEpochSeconds
            ?: dateTakenMillis?.takeIf { it > 0 }?.div(1_000)
            ?: dateModifiedSeconds?.takeIf { it > 0 }
            ?: dateAddedSeconds?.takeIf { it > 0 }

    private fun List<MediaItem>.sortedForTimeline(): List<MediaItem> =
        sortedWith(compareByDescending<MediaItem> { it.takenAtEpochSeconds }.thenByDescending { it.mediaId.value })

    private fun MediaItem.localContentUri(): String =
        (assetRef as MediaAssetRef.LocalContent).contentUri

    private fun LocalMediaMetadata.sourceIdentity() = MediaSourceIdentity(
        source = MediaSourceKind.Local,
        sourceKey = contentUri,
    )

    private companion object {
        const val DEFAULT_BATCH_SIZE = 200
        const val MAX_VOLUME_RETRIES = 3
        val DEFAULT_CHANGE_DEBOUNCE = 500.milliseconds
    }
}

private data class LocalMediaDraft(
    val metadata: LocalMediaMetadata,
    val timelineEpochSeconds: Long,
    val aliases: MediaAliases,
    val dayId: Int,
)
