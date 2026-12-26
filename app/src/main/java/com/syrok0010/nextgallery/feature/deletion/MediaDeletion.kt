package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.MediaSourceKind
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationMediaActivity
import com.syrok0010.nextgallery.core.operation.OperationStatusSnapshot
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable

/** Which copies of objects that exist both on the phone and in the cloud go to the trash. */
internal enum class DeletionScope { Everywhere, PhoneOnly, CloudOnly }

/**
 * Copies to delete: local content URIs for the system trash, cloud file ids for Nextcloud.
 * [phoneSources] maps a trash URI to the identity of that phone copy in the media registry.
 */
@Serializable
internal data class DeletionTargets(
    val contentUris: List<String>,
    val fileIds: List<Long>,
    val phoneSources: Map<String, String> = emptyMap(),
    val mediaIds: List<String> = emptyList(),
    /** MediaStore URI to surviving cloud fileId. Never enqueue these ids for cloud deletion. */
    val backups: Map<String, Long> = emptyMap(),
)

/** How many selected objects have only a phone copy, only a cloud copy, or both. */
internal data class DeletionPlan(val phoneOnly: Int, val cloudOnly: Int, val merged: Int) {
    val total: Int get() = phoneOnly + cloudOnly + merged

    val hasCloudCopies: Boolean get() = cloudOnly + merged > 0

    fun touchesPhone(scope: DeletionScope): Boolean =
        phoneOnly > 0 || (merged > 0 && scope != DeletionScope.CloudOnly)

    fun touchesCloud(scope: DeletionScope): Boolean =
        cloudOnly > 0 || (merged > 0 && scope != DeletionScope.PhoneOnly)
}

/**
 * Copies of the selection, fixed before the system confirmation dialog. The physical references
 * stay inside the deletion module: the UI only shows [plan] and returns the user's scope.
 */
internal class DeletionPreparation private constructor(
    private val phoneOnly: List<PhoneCopy>,
    private val cloudOnly: List<CloudCopy>,
    private val merged: List<MergedCopies>,
) {
    val plan = DeletionPlan(phoneOnly.size, cloudOnly.size, merged.size)

    /** Without [cloudAllowed] cloud copies stay untouched whatever the [scope]. */
    fun confirm(scope: DeletionScope, cloudAllowed: Boolean): DeletionTargets {
        val phone = phoneOnly + if (scope == DeletionScope.CloudOnly) emptyList() else merged.map { it.phone }
        val cloud = if (!cloudAllowed) {
            emptyList()
        } else {
            cloudOnly + if (scope == DeletionScope.PhoneOnly) emptyList() else merged.map { it.cloud }
        }
        return DeletionTargets(
            contentUris = phone.map { it.trashUri },
            backups = if (scope == DeletionScope.PhoneOnly || (scope == DeletionScope.Everywhere && !cloudAllowed)) {
                merged.associate { it.phone.trashUri to it.cloud.fileId }
            } else {
                emptyMap()
            },
            phoneSources = phone.associate { it.trashUri to it.sourceKey },
            fileIds = cloud.map { it.fileId }.distinct(),
            mediaIds = (phone.map { it.mediaId.value } + cloud.map { it.mediaId.value }).distinct(),
        )
    }

    private class PhoneCopy(val mediaId: MediaId, val trashUri: String, val sourceKey: String)

    private class CloudCopy(val mediaId: MediaId, val fileId: Long)

    private class MergedCopies(val phone: PhoneCopy, val cloud: CloudCopy)

    companion object {
        /** Objects without any copy left are skipped; null when nothing remains to delete. */
        internal fun of(items: List<MediaItem>): DeletionPreparation? {
            val phoneOnly = mutableListOf<PhoneCopy>()
            val cloudOnly = mutableListOf<CloudCopy>()
            val merged = mutableListOf<MergedCopies>()
            items.forEach { item ->
                val local = item.localCopy?.contentUri?.let {
                    PhoneCopy(item.mediaId, mediaStoreItemUri(it, item.isVideo), it)
                }
                val remote = item.remoteFileId?.let { CloudCopy(item.mediaId, it) }
                when {
                    local != null && remote != null -> merged += MergedCopies(local, remote)
                    local != null -> phoneOnly += local
                    remote != null -> cloudOnly += remote
                }
            }
            return DeletionPreparation(phoneOnly, cloudOnly, merged).takeIf { it.plan.total > 0 }
        }
    }
}

/**
 * The local index reads `MediaStore.Files`, but trash requests only accept image, video and audio
 * item URIs, so the adapter identifier is rewritten inside this module.
 */
internal fun mediaStoreItemUri(contentUri: String, isVideo: Boolean): String {
    val prefix = "content://media/"
    val parts = contentUri.removePrefix(prefix).split('/')
    if (!contentUri.startsWith(prefix) || parts.size != 3 || parts[1] != "file") return contentUri
    val collection = if (isVideo) "video" else "images"
    return "$prefix${parts[0]}/$collection/media/${parts[2]}"
}

/**
 * [requests] still in the queue, phone-only ones included. [queued] holds their [MediaId]s,
 * once per request: two requests may name the same object, and the first one to finish must not
 * unmark it for the second. [total] and [processed] count cloud copies.
 */
internal data class DeletionProgress(
    val queued: List<MediaId>,
    val total: Int,
    val processed: Int,
    val requests: Int = 1,
) {
    val mediaIds: Set<MediaId> get() = queued.toSet()
}

internal data class CloudDeleteResult(val deleted: Int, val failed: Int)

/** Results of deletions not shown yet; a later deletion adds to them. */
internal data class DeletionResult(
    val phoneTrashed: Int,
    val cloud: CloudDeleteResult,
    val phoneFailed: Int = 0,
) {
    val failed: Boolean get() = phoneFailed > 0 || cloud.failed > 0

    operator fun plus(other: DeletionResult) =
        DeletionResult(
            phoneTrashed = phoneTrashed + other.phoneTrashed,
            cloud = CloudDeleteResult(
                deleted = cloud.deleted + other.cloud.deleted,
                failed = cloud.failed + other.cloud.failed,
            ),
            phoneFailed = phoneFailed + other.phoneFailed,
        )
}

/** One atomic snapshot: a running deletion and an unshown result may coexist. */
internal data class DeletionState(
    val running: DeletionProgress? = null,
    val unseen: DeletionResult? = null,
)

/**
 * Returns the URIs that MediaStore really marks as trashed: the system dialog answers RESULT_OK
 * even when single items fail to move.
 */
internal fun interface PhoneTrashCheck {
    suspend fun findTrashedUris(contentUris: List<String>): List<String>
}

internal interface DeletionUpdates {
    suspend fun removeLocalCopies(uris: Set<String>)
    suspend fun removeRemoteCopies(fileIds: Set<Long>)
    fun refreshLocal()
}

/**
 * Runs the cloud half of a deletion in a process-scoped coroutine: the phone half has already
 * been confirmed in the system trash dialog, so the result must survive the screen.
 */
internal class MediaDeletionRepository(
    private val credentials: AccountCredentials,
    private val library: MediaLibraryIndex,
    private val cloud: CloudTrash,
    private val identities: MediaIdentityRegistry,
    private val phoneTrash: PhoneTrashCheck,
    private val scope: CoroutineScope,
    private val updates: DeletionUpdates,
) : OperationStatusSource {
    private val mutableState = MutableStateFlow(DeletionState())
    val state = mutableState.asStateFlow()
    override val operations = state
        .map(::deletionOperationSnapshots)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    private val deletionMutex = Mutex()

    /** Parent of every queued deletion, so one failed deletion does not cancel the others. */
    private val operationParent = SupervisorJob(scope.coroutineContext[Job])

    /**
     * Resolves the selected objects before the UI asks the user for a scope. Objects that left the
     * library since they were selected are already gone and are skipped; null if none is left.
     */
    fun prepare(mediaIds: Collection<MediaId>): DeletionPreparation? {
        val library = library.current.byId
        return DeletionPreparation.of(mediaIds.distinct().mapNotNull { library[it] })
    }

    /** Requests run one after another; a new one never cancels a deletion already started. */
    fun delete(targets: DeletionTargets) {
        val fileIds = targets.fileIds
        val mediaIds = targets.mediaIds.map(::MediaId)
        // Every request counts, so even a phone-only one keeps logout from ending the process.
        mutableState.update { state ->
            DeletionProgress(
                queued = state.running?.queued.orEmpty() + mediaIds,
                total = (state.running?.total ?: 0) + fileIds.size,
                processed = state.running?.processed ?: 0,
                requests = (state.running?.requests ?: 0) + 1,
            )
                .let { running -> state.copy(running = running) }
        }
        scope.launch(operationParent) {
            deletionMutex.withLock {
                val phoneTrashed = applyPhoneTrash(targets)
                val (cloud, deletedCloudIds) = if (fileIds.isEmpty()) {
                    CloudDeleteResult(deleted = 0, failed = 0) to emptySet()
                } else {
                    deleteCloud(credentials, fileIds)
                }
                if (deletedCloudIds.isNotEmpty()) updates.removeRemoteCopies(deletedCloudIds)
                val done = DeletionResult(
                    phoneTrashed = phoneTrashed,
                    cloud = cloud,
                    phoneFailed = targets.contentUris.size - phoneTrashed,
                )
                mutableState.update { state ->
                    // The ids leave only now: the tiles stay marked until the result is in.
                    state.copy(
                        running = state.running
                            ?.copy(
                                queued = state.running.queued.withoutOnce(mediaIds),
                                requests = state.running.requests - 1,
                            )
                            ?.takeIf { it.requests > 0 },
                        unseen = state.unseen?.plus(done) ?: done,
                    )
                }
            }
        }
    }

    /** Records a completed permanent phone deletion and updates the local identity index. */
    fun deleteLocalCopies(targets: DeletionTargets) {
        if (targets.contentUris.isEmpty()) return
        val mediaIds = targets.mediaIds.map(::MediaId)
        mutableState.update { state ->
            DeletionProgress(
                queued = state.running?.queued.orEmpty() + mediaIds,
                total = state.running?.total ?: 0,
                processed = state.running?.processed ?: 0,
                requests = (state.running?.requests ?: 0) + 1,
            ).let { state.copy(running = it) }
        }
        scope.launch(operationParent) {
            deletionMutex.withLock {
                val sources = targets.phoneSources.values.toSet()
                val result = try {
                    updates.removeLocalCopies(sources)
                    identities.forget(
                        sources.map { MediaSourceIdentity(MediaSourceKind.Local, it) },
                    )
                    DeletionResult(phoneTrashed = sources.size, cloud = CloudDeleteResult(0, 0))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    updates.refreshLocal()
                    DeletionResult(
                        phoneTrashed = 0,
                        cloud = CloudDeleteResult(0, 0),
                        phoneFailed = sources.size,
                    )
                }
                mutableState.update { state ->
                    state.copy(
                        running = state.running
                            ?.copy(
                                queued = state.running.queued.withoutOnce(mediaIds),
                                requests = state.running.requests - 1,
                            )
                            ?.takeIf { it.requests > 0 },
                        unseen = state.unseen?.plus(result) ?: result,
                    )
                }
            }
        }
    }

    /** Called once the UI has shown the result. */
    fun consume() {
        mutableState.update { it.copy(unseen = null) }
    }

    override fun consumeSucceeded() {
        mutableState.update { state ->
            if (state.unseen?.failed == false) state.copy(unseen = null) else state
        }
    }

    override fun consumeAll() {
        consume()
    }


    private suspend fun applyPhoneTrash(targets: DeletionTargets): Int {
        if (targets.contentUris.isEmpty()) return 0
        val trashed = try {
            phoneTrash.findTrashedUris(targets.contentUris)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Preserve the system confirmation result, but never hide unverified URIs.
            updates.refreshLocal()
            return targets.contentUris.size
        }
        if (trashed.isEmpty()) return 0
        val sources = trashed.mapTo(mutableSetOf()) { targets.phoneSources[it] ?: it }
        try {
            updates.removeLocalCopies(sources)
            identities.forget(sources.map { MediaSourceIdentity(MediaSourceKind.Local, it) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A cache write failure cannot change the confirmed count of a partial deletion.
            updates.refreshLocal()
        }
        return trashed.size
    }

    private suspend fun deleteCloud(
        credentials: AccountCredentials,
        fileIds: List<Long>,
    ): Pair<CloudDeleteResult, Set<Long>> {
        val permits = Semaphore(PARALLEL_CLOUD_DELETES)
        val outcomes = coroutineScope {
            fileIds
                .distinct()
                .map { fileId ->
                    async {
                        permits.withPermit {
                            val deleted = try {
                                cloud.trash(credentials, fileId)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                false
                            }
                            if (deleted) {
                                // The copy is gone: its link goes with it, so uploading the phone
                                // file again links the new copy.
                                identities.forget(
                                    listOf(MediaSourceIdentity(MediaSourceKind.Memories, fileId.toString())),
                                )
                            }
                            mutableState.update { state ->
                                state.copy(
                                    running = state.running?.copy(
                                        processed = state.running.processed + 1,
                                    ),
                                )
                            }
                            fileId to deleted
                        }
                    }
                }.awaitAll()
        }
        val deletedIds = outcomes.filter { it.second }.mapTo(mutableSetOf()) { it.first }
        return CloudDeleteResult(
            deleted = deletedIds.size,
            failed = outcomes.size - deletedIds.size,
        ) to deletedIds
    }

    private companion object {
        const val PARALLEL_CLOUD_DELETES = 4
    }
}

/** Removes one occurrence of each of [ids]. */
private fun <T> List<T>.withoutOnce(ids: List<T>): List<T> =
    toMutableList().apply { ids.forEach { remove(it) } }

private fun deletionOperationSnapshots(
    state: DeletionState,
): List<OperationStatusSnapshot> = buildList {
    state.running?.let {
        add(
            OperationStatusSnapshot(
                kind = OperationKind.Delete,
                title = if (it.total == 0) {
                    com.syrok0010.nextgallery.core.ui.uiText(R.string.delete_progress_phone)
                } else {
                    com.syrok0010.nextgallery.core.ui.uiText(
                        R.string.delete_progress,
                        it.processed,
                        it.total,
                    )
                },
                running = true,
                progress = if (it.total == 0) null else it.processed.toFloat() / it.total,
                media = it.mediaIds.map { OperationMediaActivity(it) },
            ),
        )
    }
    state.unseen?.let {
        val lines = mediaDeletionMessage(it)
        if (lines.isNotEmpty()) {
            add(
                OperationStatusSnapshot(
                    kind = OperationKind.Delete,
                    title = com.syrok0010.nextgallery.core.ui.uiText(
                        if (it.failed) R.string.delete_done_with_errors else R.string.delete_done,
                    ),
                    details = lines,
                    failed = it.failed,
                ),
            )
        }
    }
}

/** Lines of a result; zero counters stay silent. */
internal fun mediaDeletionMessage(result: DeletionResult): List<UiText> =
    buildList {
        if (result.phoneTrashed > 0) add(uiText(R.string.delete_done_phone, result.phoneTrashed))
        if (result.phoneFailed > 0) {
            add(uiText(R.string.delete_done_phone_failed, result.phoneFailed))
        }
        if (result.cloud.deleted > 0) add(uiText(R.string.delete_done_cloud, result.cloud.deleted))
        if (result.cloud.failed > 0) add(uiText(R.string.delete_done_failed, result.cloud.failed))
    }
