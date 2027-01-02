package com.syrok0010.nextgallery.di

import android.content.Context
import android.provider.MediaStore
import coil3.ImageLoader
import com.syrok0010.nextgallery.app.library.LocalIndexingOperations
import com.syrok0010.nextgallery.app.library.MediaLibraryCoordinator
import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.app.library.TimelineProjectionStore
import com.syrok0010.nextgallery.app.library.replacementUpload
import com.syrok0010.nextgallery.app.ui.Operations
import com.syrok0010.nextgallery.core.database.NextGalleryDatabase
import com.syrok0010.nextgallery.core.database.RoomMediaIdentityRegistry
import com.syrok0010.nextgallery.core.media.MediaIdentityRegistry
import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.network.capabilities.NextcloudCapabilitiesClient
import com.syrok0010.nextgallery.core.network.dav.DavUploader
import com.syrok0010.nextgallery.core.network.dav.FilesDavClient
import com.syrok0010.nextgallery.core.network.dav.PhotosAlbumsDavClient
import com.syrok0010.nextgallery.core.network.dav.UploadsDavClient
import com.syrok0010.nextgallery.core.network.memories.MemoriesApiClient
import com.syrok0010.nextgallery.core.operation.OperationStatusSource
import com.syrok0010.nextgallery.core.phone.MediaStoreFiles
import com.syrok0010.nextgallery.core.phone.PhoneFiles
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.session.AuthenticatedSession
import com.syrok0010.nextgallery.feature.albums.AlbumContentsViewModel
import com.syrok0010.nextgallery.feature.albums.AlbumLocation
import com.syrok0010.nextgallery.feature.albums.AlbumUploadFollowUp
import com.syrok0010.nextgallery.feature.albums.Albums
import com.syrok0010.nextgallery.feature.albums.AlbumsViewModel
import com.syrok0010.nextgallery.feature.albums.MemoriesAlbums
import com.syrok0010.nextgallery.feature.albums.RemoteAlbums
import com.syrok0010.nextgallery.feature.deletion.AndroidPhoneTrash
import com.syrok0010.nextgallery.feature.deletion.CloudTrash
import com.syrok0010.nextgallery.feature.deletion.MediaDeletionRepository
import com.syrok0010.nextgallery.feature.deletion.MemoriesCloudTrash
import com.syrok0010.nextgallery.feature.deletion.NextcloudTrashBin
import com.syrok0010.nextgallery.feature.deletion.PhoneCopyVerification
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletion
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletionMode
import com.syrok0010.nextgallery.feature.deletion.VerifyPhoneCopies
import com.syrok0010.nextgallery.feature.download.AndroidPhoneMediaSaver
import com.syrok0010.nextgallery.feature.download.DownloadJobDao
import com.syrok0010.nextgallery.feature.download.DownloadQueueDatabase
import com.syrok0010.nextgallery.feature.download.DownloadWorker
import com.syrok0010.nextgallery.feature.download.MediaDownloadRepository
import com.syrok0010.nextgallery.feature.download.MediaDownloadSource
import com.syrok0010.nextgallery.feature.download.PhoneMediaSaver
import com.syrok0010.nextgallery.feature.images.DEFAULT_THUMBNAIL_SIZE
import com.syrok0010.nextgallery.feature.images.LocalThumbnailPrewarmer
import com.syrok0010.nextgallery.feature.images.LocalThumbnailRequest
import com.syrok0010.nextgallery.feature.images.LocalThumbnailSizes
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import com.syrok0010.nextgallery.feature.images.RemoteImageRepository
import com.syrok0010.nextgallery.feature.images.ThumbnailBatchLoader
import com.syrok0010.nextgallery.feature.images.ThumbnailDiskCache
import com.syrok0010.nextgallery.feature.images.ThumbnailRequest
import com.syrok0010.nextgallery.feature.images.createNextGalleryImageLoader
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.library.local.AndroidMediaStoreChangeObserver
import com.syrok0010.nextgallery.feature.library.local.AndroidMediaStoreReader
import com.syrok0010.nextgallery.feature.library.local.LocalMediaChangeObserver
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionMode
import com.syrok0010.nextgallery.feature.library.local.LocalMediaProjectionRepository
import com.syrok0010.nextgallery.feature.library.local.LocalMediaProjectionStore
import com.syrok0010.nextgallery.feature.library.local.LocalMediaReader
import com.syrok0010.nextgallery.feature.library.local.LocalMediaSource
import com.syrok0010.nextgallery.feature.timeline.CloudCatalog
import com.syrok0010.nextgallery.feature.timeline.persistence.TimelineCacheRepository
import com.syrok0010.nextgallery.feature.timeline.remote.MemoriesFiles
import com.syrok0010.nextgallery.feature.timeline.remote.MemoriesRepository
import com.syrok0010.nextgallery.feature.upload.UploadFollowUps
import com.syrok0010.nextgallery.feature.upload.UploadJournal
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import com.syrok0010.nextgallery.feature.upload.UploadQueueDatabase
import com.syrok0010.nextgallery.feature.upload.UploadTransfer
import com.syrok0010.nextgallery.feature.upload.UploadWorker
import com.syrok0010.nextgallery.feature.upload.UploadedCopiesFollowUp
import com.syrok0010.nextgallery.feature.upload.VerifyUpload
import com.syrok0010.nextgallery.feature.upload.snapshot
import com.syrok0010.nextgallery.feature.viewer.VideoFramesFactory
import com.syrok0010.nextgallery.feature.viewer.ViewerDetailsLoader
import com.syrok0010.nextgallery.feature.viewer.ViewerMediaDetailsRepository
import com.syrok0010.nextgallery.feature.viewer.playback.VideoPlayerFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.dsl.onClose
import org.koin.plugin.module.dsl.create
import org.koin.plugin.module.dsl.scoped

internal fun authenticatedModule() =
    module {
        scope<AuthenticatedSession> {
            scoped<AuthenticatedSession> { checkNotNull(getSource<AuthenticatedSession>()) }
            scoped<AccountCredentials> { get<AuthenticatedSession>().credentials }
            scoped { NextGalleryDatabase.create(get()) } onClose { it?.close() }
            scoped { UploadQueueDatabase.open(get()) } onClose { it?.close() }
            scoped<UploadJournal>()
            scoped { DownloadQueueDatabase.open(get()) } onClose { it?.close() }
            scoped<DownloadJobDao> { get<DownloadQueueDatabase>().jobs() }
            scoped<RoomMediaIdentityRegistry>() bind MediaIdentityRegistry::class
            scoped<TimelineCacheRepository>()
            scoped<LocalMediaProjectionRepository>() bind LocalMediaProjectionStore::class
            scoped {
                CoroutineScope(
                    SupervisorJob() + Dispatchers.Main.immediate,
                )
            } onClose { it?.cancel() }
            scoped { create(::memoriesClient) }
            scoped { create(::albumsClient) }
            scoped { create(::filesClient) }
            scoped<UploadsDavClient>()
            // Folder and chunk size are cached for one worker pass.
            factory { DavUploader(get(), get(), get()) }
            factory { UploadTransfer(get(), get(), get(), get(), get()) }
            scoped<ViewerDetailsLoader> {
                ViewerMediaDetailsRepository(
                    get<Context>().contentResolver,
                    get<MemoriesApiClient>(),
                )
            }
            scoped { create(::capabilitiesClient) }
            scoped<MemoriesAlbums>() bind RemoteAlbums::class
            scoped<LocalMediaPermissionCoordinator>()
            scoped<MemoriesFiles>()
            scoped {
                CloudCatalog(
                    get(),
                    get<MemoriesRepository>(),
                    get(),
                    get<MediaLibraryStore>(),
                )
            }
            scoped<PhoneFiles> { MediaStoreFiles(get<Context>().contentResolver) }
            scoped {
                Albums(
                    credentials = get(),
                    remote = get(),
                    files = get<MediaLibraryStore>(),
                    library = get(),
                    scope = get(),
                    enqueueUploads = { ids, album -> get<UploadQueue>().submit(ids, album) },
                    refreshLocal = { get<MediaLibraryCoordinator>().refreshLocal() },
                )
            }
            scoped { create(::uploadQueue) }
            scoped<MemoriesCloudTrash>() bind CloudTrash::class
            scoped<NextcloudTrashBin>()
            scoped<PhoneCopyVerification> {
                VerifyPhoneCopies(get(), get())
            }
            scoped {
                val repository = get<MediaDeletionRepository>()
                val uploads = get<UploadQueue>()
                PhoneDeletion(
                    get(),
                    { uploads.submitReplacement(it.replacementUpload()) },
                ) { mode, targets, id ->
                    when (mode) {
                        PhoneDeletionMode.Trash -> repository.delete(targets, id)
                        PhoneDeletionMode.Permanent -> repository.deleteLocalCopies(targets, id)
                    }
                }
            }
            scoped<OperationStatusSource>(named<PhoneDeletion>()) { get<PhoneDeletion>() }
            scoped { create(::mediaDeletion) }
            scoped<PhoneMediaSaver> { AndroidPhoneMediaSaver(get<Context>().contentResolver) }
            scoped { create(::mediaDownload) } bind MediaDownloadSource::class
            scoped<OperationStatusSource>(named<UploadQueue>()) { get<UploadQueue>() }
            scoped<OperationStatusSource>(named<MediaDownloadRepository>()) {
                get<MediaDownloadRepository>()
            }
            scoped<OperationStatusSource>(named<Albums>()) { get<Albums>() }
            scoped<OperationStatusSource>(
                named<MediaDeletionRepository>(),
            ) { get<MediaDeletionRepository>() }
            scoped {
                MediaLibraryStore(
                    get<MediaIdentityRegistry>().bindings,
                )
            } bind MediaLibraryIndex::class
            scoped { LocalIndexingOperations(get<MediaLibraryIndex>().localStatus, get()) }
            scoped<OperationStatusSource>(
                named<LocalIndexingOperations>(),
            ) { get<LocalIndexingOperations>() }
            scoped {
                val albums = get<Albums>()
                Operations(
                    uploads = get(),
                    downloads = get(),
                    deletions = get<MediaDeletionRepository>(),
                    verification = get(),
                    library = get(),
                    permissions = get(),
                    indexing = get<LocalIndexingOperations>().visible,
                    additions = albums.additions,
                    removals = albums.removals,
                )
            }
            scoped<TimelineProjectionStore>()
            scoped { create(::libraryCoordinator) }
            scoped<LocalMediaReader> { create(::mediaReader) }
            scoped<LocalMediaChangeObserver> {
                AndroidMediaStoreChangeObserver(get<Context>().contentResolver)
            }
            scoped<LocalMediaSource>()
            scoped {
                RemoteImageRepository(
                    memories = get(),
                    diskCache = get(named<ThumbnailRequest>()),
                )
            }
            scoped<MemoriesRepository>()
            viewModel { AlbumsViewModel(get()) }
            viewModel { (location: AlbumLocation) -> AlbumContentsViewModel(location, get()) }
            scoped(named<ThumbnailBatchLoader>()) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO)
            } onClose { it?.cancel() }
            scoped {
                ThumbnailBatchLoader(
                    loadBatch = get<RemoteImageRepository>()::ensureThumbnails,
                    get(named<ThumbnailBatchLoader>()),
                )
            }
            scoped<VideoPlayerFactory>()
            scoped<VideoFramesFactory>()
            scoped { LocalThumbnailSizes.forContext(get()) }
            scoped {
                MediaImageRequestFactory(
                    context = get(),
                    credentials = get(),
                    memoryCache = { get<ImageLoader>().memoryCache },
                    thumbnailSizes = get(),
                )
            }
            scoped(named<LocalThumbnailRequest>()) {
                ThumbnailDiskCache(
                    directory = File(
                        get<Context>().cacheDir,
                        ThumbnailDiskCache.LOCAL_DIRECTORY_NAME,
                    ),
                    canonicalSizePx = get<LocalThumbnailSizes>().canonicalPx,
                    maxSizeBytes = ThumbnailDiskCache.DEFAULT_LOCAL_MAX_SIZE_BYTES,
                )
            }
            scoped(named<ThumbnailRequest>()) {
                ThumbnailDiskCache(
                    directory = File(
                        get<Context>().cacheDir,
                        ThumbnailDiskCache.REMOTE_DIRECTORY_NAME,
                    ),
                    canonicalSizePx = DEFAULT_THUMBNAIL_SIZE,
                    maxSizeBytes = ThumbnailDiskCache.DEFAULT_REMOTE_MAX_SIZE_BYTES,
                )
            }
            scoped<ImageLoader> {
                createNextGalleryImageLoader(
                    context = get(),
                    ensureAvailable = get<ThumbnailBatchLoader>()::ensureAvailable,
                    remoteDiskCache = get(named<ThumbnailRequest>()),
                    localDiskCache = get(named<LocalThumbnailRequest>()),
                )
            } onClose { it?.shutdown() }
            scoped {
                LocalThumbnailPrewarmer(
                    diskCache = get(named<LocalThumbnailRequest>()),
                    requestFactory = get(),
                    imageLoader = get(),
                )
            }
        }
    }

private fun memoriesClient(transport: NextcloudTransport, credentials: AccountCredentials) =
    MemoriesApiClient(transport) {
        credentials
    }
private fun albumsClient(transport: NextcloudTransport, credentials: AccountCredentials) =
    PhotosAlbumsDavClient(transport) { credentials }
private fun filesClient(transport: NextcloudTransport, credentials: AccountCredentials) =
    FilesDavClient(transport) { credentials }
private fun capabilitiesClient(transport: NextcloudTransport, credentials: AccountCredentials) =
    NextcloudCapabilitiesClient(transport) { credentials }
private fun uploadQueue(
    credentials: AccountCredentials,
    library: MediaLibraryStore,
    scope: CoroutineScope,
    journal: UploadJournal,
    source: PhoneFiles,
    dav: FilesDavClient,
    uploads: UploadsDavClient,
    identities: MediaIdentityRegistry,
    albums: Albums,
    context: Context,
    coordinator: MediaLibraryCoordinator,
): UploadQueue =
    UploadQueue(
        credentials,
        library,
        scope,
        journal,
        source::snapshot,
        UploadFollowUps(
            UploadedCopiesFollowUp(identities, library::recordUpload),
            AlbumUploadFollowUp(albums),
            VerifyUpload(dav, source),
        ),
        refreshLibrary = { scope.launch { coordinator.refreshRemote() } },
        schedule = { UploadWorker.schedule(context) },
        restart = { UploadWorker.schedule(context, now = true) },
        discardParts = uploads::cancel,
    )

private fun mediaDeletion(
    credentials: AccountCredentials,
    library: MediaLibraryIndex,
    trash: CloudTrash,
    identities: MediaIdentityRegistry,
    context: Context,
    scope: CoroutineScope,
    coordinator: MediaLibraryCoordinator,
) = MediaDeletionRepository(
    credentials,
    library,
    trash,
    identities,
    AndroidPhoneTrash(context.contentResolver),
    scope,
    coordinator,
)
private fun mediaDownload(
    library: MediaLibraryIndex,
    store: DownloadJobDao,
    permissions: LocalMediaPermissionCoordinator,
    memories: MemoriesApiClient,
    saver: PhoneMediaSaver,
    identities: MediaIdentityRegistry,
    scope: CoroutineScope,
    context: Context,
    coordinator: MediaLibraryCoordinator,
) = MediaDownloadRepository(
    library = library,
    store = store,
    hasAccess = { permissions.currentMode() == LocalMediaPermissionMode.Full },
    streamRemote = memories::stream,
    saver = saver,
    identities = identities,
    scope = scope,
    onDownloaded = coordinator::refreshLocal,
    schedule = { DownloadWorker.schedule(context) },
)
private fun libraryCoordinator(
    library: MediaLibraryStore,
    cloud: CloudCatalog,
    local: LocalMediaSource,
    permissions: LocalMediaPermissionCoordinator,
    albums: Albums,
) = MediaLibraryCoordinator(
    library,
    cloud,
    local,
    permissions.mode,
    albums::removeRemoteCopies,
)
private fun mediaReader(
    context: Context,
    db: NextGalleryDatabase,
    permissions: LocalMediaPermissionCoordinator,
) = AndroidMediaStoreReader(context.contentResolver, db.localMediaMetadataDao(), volumeVersions = {
    check(permissions.currentMode() == LocalMediaPermissionMode.Full) {
        "Full media permission required"
    }
    MediaStore
        .getExternalVolumeNames(
            context,
        ).associateWith { volume -> checkNotNull(MediaStore.getVersion(context, volume)) }
        .also {
            check(it.isNotEmpty()) { "No mounted media volumes" }
        }
})
