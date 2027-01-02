package com.syrok0010.nextgallery.feature.deletion

import kotlinx.coroutines.flow.StateFlow
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.MediaSourceIdentity
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.operation.OperationMediaActivity
import com.syrok0010.nextgallery.core.operation.OperationState
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.operation.OperationSummary
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.ui.UiText
import com.syrok0010.nextgallery.core.ui.uiText
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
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
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable

/** Which copies of objects that exist both on the phone and in the cloud go to the trash. */
internal enum class DeletionScope { Everywhere, PhoneOnly, CloudOnly }

/** [identity] keeps the original copies. [scope] says what to remove for this item. */
@Serializable
internal data class DeletionTarget(
    val identity: MediaIdentity,
    val scope: DeletionScope,
    val isVideo: Boolean,
) {
    init {
        require(scope == DeletionScope.CloudOnly || identity.localUri != null)
        require(scope == DeletionScope.PhoneOnly || identity.fileId != null)
    }

    val phoneSource: String? get() = identity.localUri.takeUnless { scope == DeletionScope.CloudOnly }
    val requestUri: String? get() = phoneSource?.let { mediaStoreItemUri(it, isVideo) }
    val cloudDeleteId: Long? get() = identity.fileId.takeUnless { scope == DeletionScope.PhoneOnly }
}

internal val List<DeletionTarget>.mediaIds: List<MediaId> get() = map { it.identity.mediaId }
internal val List<DeletionTarget>.phoneCount: Int get() = count { it.phoneSource != null }
internal val List<DeletionTarget>.requestUris: List<String> get() = mapNotNull(DeletionTarget::requestUri)
internal val List<DeletionTarget>.cloudDeleteIds: List<Long> get() = mapNotNull(DeletionTarget::cloudDeleteId).distinct()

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
    private val items: List<MediaItem>,
) {
    val plan = DeletionPlan(
        phoneOnly = items.count { it.remoteFileId == null },
        cloudOnly = items.count { it.localCopy == null },
        merged = items.count { it.localCopy != null && it.remoteFileId != null },
    )

    /** Only paired copies follow the scope selected in the dialog. */
    fun confirm(scope: DeletionScope, cloudAllowed: Boolean): List<DeletionTarget> =
        items.mapNotNull { item ->
            val identity = MediaIdentity(item.mediaId, item.localCopy?.contentUri, item.remoteFileId)
            val requested = when {
                identity.fileId == null -> DeletionScope.PhoneOnly
                identity.localUri == null -> DeletionScope.CloudOnly
                else -> scope
            }
            val effective = when {
                cloudAllowed -> requested
                requested == DeletionScope.CloudOnly -> return@mapNotNull null
                else -> DeletionScope.PhoneOnly
            }
            DeletionTarget(identity, effective, item.isVideo)
        }

    companion object {
        internal fun of(items: List<MediaItem>): DeletionPreparation? =
            items.takeIf { it.isNotEmpty() }?.let(::DeletionPreparation)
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

internal enum class DeletionStage { Waiting, Deleting, Done, Failed }

internal data class DeletionItem(
    val target: DeletionTarget,
    val name: String,
    val stage: DeletionStage = DeletionStage.Waiting,
    val dismissed: Boolean = false,
)

internal data class DeletionJob(
    val id: String,
    val items: List<DeletionItem>,
    val finished: Boolean = false,
)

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
    val jobs: List<DeletionJob> = emptyList(),
    val unseen: DeletionResult? = null,
) {
    val pending get() = jobs.filterNot { it.finished }
}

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

/** The operations screen can dismiss results, but cannot start a deletion. */
internal interface DeletionHistory {
    val state: StateFlow<DeletionState>
    fun clearFinished()
    fun dismissFailure(id: String, mediaId: MediaId)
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
) : OperationStatusSource, DeletionHistory {
    private val mutableState = MutableStateFlow(DeletionState())
    override val state = mutableState.asStateFlow()
    override val operations = state
        .map(::deletionOperationSummaries)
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

    fun delete(targets: List<DeletionTarget>, id: String = UUID.randomUUID().toString()) {
        enqueue(id, targets, permanent = false)
    }

    fun deleteLocalCopies(targets: List<DeletionTarget>, id: String = UUID.randomUUID().toString()) =
        enqueue(id, targets.filter { it.phoneSource != null }, permanent = true)

    private fun enqueue(id: String, targets: List<DeletionTarget>, permanent: Boolean) {
        if (targets.isEmpty()) return
        val catalog = library.current.byId
        val job = DeletionJob(id, targets.map {
            DeletionItem(it, catalog[it.identity.mediaId]?.displayName ?: it.identity.mediaId.value)
        })
        mutableState.update { it.copy(jobs = it.jobs + job) }
        // Join the mutex in submission order, then yield before any I/O on the caller's thread.
        scope.launch(operationParent, start = CoroutineStart.UNDISPATCHED) {
            deletionMutex.withLock {
                yield()
                updateItems(id) { item ->
                    if (item.target.phoneSource != null) item.copy(stage = DeletionStage.Deleting) else item
                }
                val removed = if (permanent) forgetLocal(targets) else applyPhoneTrash(targets)
                fun phoneFailed(target: DeletionTarget) = target.phoneSource?.let { it !in removed } == true
                updateItems(id) { item ->
                    when {
                        !permanent && item.target.cloudDeleteId != null -> item.copy(stage = DeletionStage.Waiting)
                        phoneFailed(item.target) -> item.copy(stage = DeletionStage.Failed)
                        else -> item.copy(stage = DeletionStage.Done)
                    }
                }
                val files = if (permanent) emptyList() else targets.cloudDeleteIds
                val deleted = deleteCloud(files) { fileId, stage ->
                    updateItems(id) { item ->
                        when {
                            item.target.cloudDeleteId != fileId -> item
                            stage == DeletionStage.Done && phoneFailed(item.target) -> item.copy(stage = DeletionStage.Failed)
                            else -> item.copy(stage = stage)
                        }
                    }
                }
                if (deleted.isNotEmpty()) updates.removeRemoteCopies(deleted)
                val failed = targets.count(::phoneFailed)
                val result = DeletionResult(targets.phoneCount - failed, CloudDeleteResult(deleted.size, files.size - deleted.size), failed)
                mutableState.update { state ->
                    state.copy(
                        jobs = state.jobs.mapNotNull { job ->
                            when {
                                job.id != id -> job
                                job.items.all { it.dismissed } -> null
                                else -> job.copy(finished = true)
                            }
                        },
                        unseen = state.unseen?.plus(result) ?: result,
                    )
                }
            }
        }
    }

    private fun updateItems(id: String, change: (DeletionItem) -> DeletionItem) {
        mutableState.update { state ->
            state.copy(jobs = state.jobs.map { job ->
                if (job.id == id) job.copy(items = job.items.map(change)) else job
            })
        }
    }

    override fun clearFinished() = dismiss { _, item -> item.stage == DeletionStage.Done }

    override fun dismissFailure(id: String, mediaId: MediaId) = dismiss { job, item ->
        job.id == id && item.target.identity.mediaId == mediaId && item.stage == DeletionStage.Failed
    }

    // Keep active jobs intact until their totals and tile markers have been published.
    private fun dismiss(matches: (DeletionJob, DeletionItem) -> Boolean) {
        mutableState.update { state ->
            state.copy(jobs = state.jobs.mapNotNull { job ->
                val items = job.items.map { if (matches(job, it)) it.copy(dismissed = true) else it }
                if (job.finished && items.all { it.dismissed }) null else job.copy(items = items)
            })
        }
    }

    private suspend fun forgetLocal(targets: List<DeletionTarget>): Set<String> {
        val sources = targets.mapNotNullTo(mutableSetOf(), DeletionTarget::phoneSource)
        return try {
            updates.removeLocalCopies(sources)
            identities.forget(sources.map(MediaSourceIdentity::Local))
            sources
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            updates.refreshLocal()
            emptySet()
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


    private suspend fun applyPhoneTrash(targets: List<DeletionTarget>): Set<String> {
        val uris = targets.requestUris
        if (uris.isEmpty()) return emptySet()
        val trashed = try {
            phoneTrash.findTrashedUris(uris).toSet()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Preserve the system confirmation result, but never hide unverified URIs.
            updates.refreshLocal()
            return targets.mapNotNull(DeletionTarget::phoneSource).toSet()
        }
        if (trashed.isEmpty()) return emptySet()
        val sources = targets.mapNotNullTo(mutableSetOf()) { target ->
            target.phoneSource?.takeIf { target.requestUri in trashed }
        }
        try {
            updates.removeLocalCopies(sources)
            identities.forget(sources.map(MediaSourceIdentity::Local))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A cache write failure cannot change the confirmed count of a partial deletion.
            updates.refreshLocal()
        }
        return sources
    }

    private suspend fun deleteCloud(
        fileIds: List<Long>,
        report: (Long, DeletionStage) -> Unit,
    ): Set<Long> = coroutineScope {
        val permits = Semaphore(PARALLEL_CLOUD_DELETES)
        fileIds.map { fileId ->
            async {
                permits.withPermit {
                    report(fileId, DeletionStage.Deleting)
                    val deleted = try {
                        cloud.trash(credentials, fileId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    if (deleted) identities.forget(listOf(MediaSourceIdentity.Remote(fileId)))
                    report(fileId, if (deleted) DeletionStage.Done else DeletionStage.Failed)
                    fileId.takeIf { deleted }
                }
            }
        }.awaitAll().filterNotNull().toSet()
    }

    private companion object {
        const val PARALLEL_CLOUD_DELETES = 4
    }
}

private fun deletionOperationSummaries(state: DeletionState): List<OperationSummary> = buildList {
    val items = state.pending.flatMap { it.items }
    if (items.isNotEmpty()) {
        val cloud = items.filter { it.target.cloudDeleteId != null }
        val processed = cloud.count { it.stage == DeletionStage.Done || it.stage == DeletionStage.Failed }
        add(
            OperationSummary(
                kind = OperationKind.Delete,
                title = if (cloud.isEmpty()) uiText(R.string.delete_progress_phone)
                    else uiText(R.string.delete_progress, processed, cloud.size),
                state = OperationState.Active,
                progress = if (cloud.isEmpty()) null else processed.toFloat() / cloud.size,
                media = items.map { OperationMediaActivity(it.target.identity.mediaId) }.distinct(),
            ),
        )
    }
    state.unseen?.let {
        val lines = mediaDeletionMessage(it)
        if (lines.isNotEmpty()) {
            add(
                OperationSummary(
                    kind = OperationKind.Delete,
                    title = com.syrok0010.nextgallery.core.ui.uiText(
                        if (it.failed) R.string.delete_done_with_errors else R.string.delete_done,
                    ),
                    details = lines,
                    state = if (it.failed) OperationState.Attention else OperationState.Done,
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
