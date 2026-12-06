package com.syrok0010.nextgallery.feature.images

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.Image
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Scale
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.session.AccountCredentials
import org.koin.compose.koinInject

internal enum class MediaImagePurpose {
    LargeTimelineThumbnail,
    TimelineThumbnail,
    CompactTimelineThumbnail,
    DenseTimelineThumbnail,
    DetailPreview,
    Original,
}

internal data class MediaImageRequestPlan(
    val primary: ImageRequest,
    val fallback: ImageRequest? = null,
    val preview: ImageRequest? = null,
)

internal class MediaImageRequestFactory(
    private val context: Context,
    private val credentials: AccountCredentials,
    private val memoryCache: () -> MemoryCache? = { null },
    private val thumbnailSizes: LocalThumbnailSizes = LocalThumbnailSizes.forContext(context),
) {
    @Composable
    fun rememberPlan(item: MediaItem, purpose: MediaImagePurpose): MediaImageRequestPlan =
        remember(
            context,
            item.assetRef,
            item.isVideo,
            item.etag,
            item.indexedAtEpochSeconds,
            purpose,
            credentials,
            thumbnailSizes,
        ) {
            mediaImageRequestPlan(
                context = context,
                item = item,
                credentials = credentials,
                purpose = purpose,
                thumbnailSizes = thumbnailSizes,
                memoryCache = memoryCache(),
            )
        }

    fun localThumbnailRequest(local: MediaAssetRef.LocalContent): ImageRequest =
        localRequest(
            context = context,
            assetRef = local,
            purpose = MediaImagePurpose.TimelineThumbnail,
            thumbnailSizes = thumbnailSizes,
            memoryCache = memoryCache(),
        )

    fun localThumbnailPrefetchRequest(item: MediaItem, purpose: MediaImagePurpose): ImageRequest? {
        val local = item.localCopy ?: return null
        val memoryKey = localMemoryCacheKey(local, purpose)
        if (memoryCache()?.get(MemoryCache.Key(memoryKey)) != null) return null
        return localRequest(
            context = context,
            assetRef = local,
            purpose = purpose,
            thumbnailSizes = thumbnailSizes,
            isVideo = item.isVideo,
            priority = LocalRequestPriority.Prefetch,
        )
    }

    fun localDiskWarmupRequest(item: MediaItem): ImageRequest? {
        val local = item.localCopy ?: return null
        return localRequest(
            context = context,
            assetRef = local,
            purpose = MediaImagePurpose.TimelineThumbnail,
            thumbnailSizes = thumbnailSizes,
            isVideo = item.isVideo,
            priority = LocalRequestPriority.Prefetch,
            memoryCachePolicy = CachePolicy.DISABLED,
        )
    }
}

@Composable
internal fun MediaAssetImage(
    item: MediaItem,
    purpose: MediaImagePurpose,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    imageLoader: ImageLoader = koinInject(),
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    val context = LocalContext.current
    val plan = requestFactory.rememberPlan(item, purpose)
    val request = rememberFallbackImageRequest(context, plan)

    val preview = plan.preview
    if (preview == null) {
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale,
            imageLoader = imageLoader,
        )
    } else {
        Box(modifier = modifier) {
            AsyncImage(
                model = preview,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                imageLoader = imageLoader,
            )
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                imageLoader = imageLoader,
            )
        }
    }
}

/** A phone copy known without its media item, e.g. a queued upload; shares the grid tile cache. */
@Composable
internal fun LocalThumbnail(
    local: MediaAssetRef.LocalContent,
    modifier: Modifier = Modifier,
    imageLoader: ImageLoader = koinInject(),
    requestFactory: MediaImageRequestFactory = koinInject(),
) {
    AsyncImage(
        imageLoader = imageLoader,
        model = remember(requestFactory, local) { requestFactory.localThumbnailRequest(local) },
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Crop,
    )
}

@Composable
internal fun rememberFallbackImageRequest(
    context: Context,
    plan: MediaImageRequestPlan,
    onSuccess: ((Image) -> Unit)? = null,
    onError: (() -> Unit)? = null,
): ImageRequest {
    if (plan.fallback == null && onSuccess == null && onError == null) {
        return plan.primary
    }
    var useFallback by remember(plan) { mutableStateOf(false) }
    val currentOnSuccess by rememberUpdatedState(onSuccess)
    val currentOnError by rememberUpdatedState(onError)
    val activeRequest = if (useFallback) plan.fallback ?: plan.primary else plan.primary
    return remember(activeRequest, plan.fallback) {
        activeRequest
            .newBuilder(context)
            .listener(
                onSuccess = { _, result -> currentOnSuccess?.invoke(result.image) },
                onError = { _, _ ->
                    currentOnError?.invoke()
                    if (!useFallback && plan.fallback != null) useFallback = true
                },
            ).build()
    }
}

internal fun mediaImageRequestPlan(
    context: Context,
    item: MediaItem,
    credentials: AccountCredentials?,
    purpose: MediaImagePurpose,
    thumbnailSizes: LocalThumbnailSizes,
    memoryCache: MemoryCache?,
): MediaImageRequestPlan =
    when (val assetRef = item.assetRef) {
        is MediaAssetRef.MemoriesFile -> remoteRequestPlan(
            context,
            item,
            assetRef,
            requireNotNull(credentials) { "Remote media requires an authenticated session" },
            purpose,
            thumbnailSizes,
            memoryCache,
        )

        is MediaAssetRef.LocalContent -> MediaImageRequestPlan(
            primary = localRequest(
                context = context,
                assetRef = assetRef,
                purpose = purpose,
                thumbnailSizes = thumbnailSizes,
                isVideo = item.isVideo,
                memoryCache = memoryCache,
            ),
        )

        is MediaAssetRef.LocalFirst -> {
            val remote = remoteRequestPlan(
                context,
                item,
                assetRef.remote,
                requireNotNull(credentials) { "Remote fallback requires an authenticated session" },
                purpose,
                thumbnailSizes,
                memoryCache,
            )
            MediaImageRequestPlan(
                primary = localRequest(
                    context = context,
                    assetRef = assetRef.local,
                    purpose = purpose,
                    thumbnailSizes = thumbnailSizes,
                    isVideo = item.isVideo,
                    memoryCache = memoryCache,
                ),
                fallback = remote.primary,
            )
        }
    }

private fun remoteRequestPlan(
    context: Context,
    item: MediaItem,
    assetRef: MediaAssetRef.MemoriesFile,
    credentials: AccountCredentials,
    purpose: MediaImagePurpose,
    thumbnailSizes: LocalThumbnailSizes,
    memoryCache: MemoryCache?,
): MediaImageRequestPlan {
    val urls = MemoriesAssetUrlFactory.urlsFor(assetRef, credentials.serverUrl)
    val canonicalReq = canonicalRemoteThumbnailRequest(
        credentials = credentials,
        fileId = assetRef.photoFileId,
        etag = item.etag,
        sourceWidth = item.width,
        sourceHeight = item.height,
        indexedAtEpochSeconds = item.indexedAtEpochSeconds,
    )
    val canonicalKey = canonicalReq.key.coilMemoryCacheKey()
    return when (purpose) {
        MediaImagePurpose.LargeTimelineThumbnail,
        MediaImagePurpose.TimelineThumbnail,
        MediaImagePurpose.CompactTimelineThumbnail,
        MediaImagePurpose.DenseTimelineThumbnail,
        -> {
            val memoryKey = remoteMemoryKey(canonicalKey, purpose)
            val sizePx = requireNotNull(thumbnailSizes.sizeFor(purpose))
            val placeholderCandidates = purpose
                .placeholderFallbacks()
                .map { remoteMemoryKey(canonicalKey, it) }
                .distinct()
                .filter { it != memoryKey }
            val placeholderKey = firstCachedKey(memoryCache, placeholderCandidates)
            val useLargePreview =
                purpose == MediaImagePurpose.LargeTimelineThumbnail &&
                    sizePx > REMOTE_DISK_CACHE_MAX_TILE_PX
            if (useLargePreview) {
                MediaImageRequestPlan(
                    primary = authenticatedImageRequest(
                        context,
                        urls.largeThumbnailUrl,
                        credentials,
                    ) {
                        memoryCacheKey(memoryKey)
                        placeholderMemoryCacheKey(placeholderKey)
                        diskCachePolicy(CachePolicy.DISABLED)
                        size(sizePx, sizePx)
                        scale(Scale.FILL)
                    },
                    preview = ImageRequest
                        .Builder(context)
                        .data(canonicalReq)
                        .memoryCacheKey(
                            remoteMemoryKey(canonicalKey, MediaImagePurpose.TimelineThumbnail),
                        ).diskCachePolicy(CachePolicy.READ_ONLY)
                        .size(thumbnailSizes.canonicalPx, thumbnailSizes.canonicalPx)
                        .scale(Scale.FILL)
                        .build(),
                )
            } else {
                MediaImageRequestPlan(
                    primary = ImageRequest
                        .Builder(context)
                        .data(canonicalReq)
                        .memoryCacheKey(memoryKey)
                        .placeholderMemoryCacheKey(placeholderKey)
                        .size(sizePx, sizePx)
                        .scale(Scale.FILL)
                        .build(),
                )
            }
        }

        MediaImagePurpose.DetailPreview -> MediaImageRequestPlan(
            primary = authenticatedImageRequest(context, urls.detailPreviewUrl, credentials),
            preview = ImageRequest
                .Builder(context)
                .data(canonicalReq)
                .memoryCacheKey(remoteMemoryKey(canonicalKey, MediaImagePurpose.TimelineThumbnail))
                .size(thumbnailSizes.canonicalPx, thumbnailSizes.canonicalPx)
                .scale(Scale.FILL)
                .build(),
        )

        MediaImagePurpose.Original -> MediaImageRequestPlan(
            primary = authenticatedImageRequest(context, urls.originalUrl, credentials) {
                placeholderMemoryCacheKey(
                    firstCachedKey(
                        memoryCache,
                        purpose.placeholderFallbacks().map { remoteMemoryKey(canonicalKey, it) },
                    ),
                )
            },
        )
    }
}

private fun localMemoryCacheKey(
    assetRef: MediaAssetRef.LocalContent,
    purpose: MediaImagePurpose,
): String = "${assetRef.coilCacheKey()}:$purpose"

private fun localRequest(
    context: Context,
    assetRef: MediaAssetRef.LocalContent,
    purpose: MediaImagePurpose,
    thumbnailSizes: LocalThumbnailSizes,
    isVideo: Boolean? = null,
    memoryCache: MemoryCache? = null,
    priority: LocalRequestPriority = LocalRequestPriority.Visible,
    memoryCachePolicy: CachePolicy = CachePolicy.ENABLED,
): ImageRequest {
    val cacheKey = assetRef.coilCacheKey()
    val memoryKey = "$cacheKey:$purpose"
    val sizePx = thumbnailSizes.sizeFor(purpose)
    return ImageRequest
        .Builder(context)
        .data(
            if (sizePx != null) {
                LocalThumbnailRequest(
                    contentUri = assetRef.contentUri,
                    cacheKey = cacheKey,
                    isVideo = isVideo,
                )
            } else {
                assetRef.contentUri
            },
        ).memoryCacheKey(memoryKey)
        .memoryCachePolicy(memoryCachePolicy)
        .diskCacheKey(memoryKey)
        .apply {
            if (priority == LocalRequestPriority.Visible) {
                placeholderMemoryCacheKey(
                    firstCachedKey(
                        memoryCache,
                        purpose.placeholderFallbacks().map { "$cacheKey:$it" },
                    ),
                )
            } else {
                extras[LocalRequestPriorityKey] = priority
            }
            if (sizePx != null) {
                size(sizePx, sizePx)
                scale(Scale.FILL)
            }
        }.build()
}

private fun LocalThumbnailSizes.sizeFor(purpose: MediaImagePurpose): Int? =
    when (purpose) {
        MediaImagePurpose.LargeTimelineThumbnail -> largePx

        MediaImagePurpose.TimelineThumbnail -> canonicalPx

        MediaImagePurpose.CompactTimelineThumbnail -> compactPx

        MediaImagePurpose.DenseTimelineThumbnail -> densePx

        MediaImagePurpose.DetailPreview,
        MediaImagePurpose.Original,
        -> null
    }

private fun MediaImagePurpose.placeholderFallbacks(): List<MediaImagePurpose> =
    when (this) {
        MediaImagePurpose.LargeTimelineThumbnail -> listOf(
            MediaImagePurpose.TimelineThumbnail,
            MediaImagePurpose.CompactTimelineThumbnail,
            MediaImagePurpose.DenseTimelineThumbnail,
        )

        MediaImagePurpose.TimelineThumbnail -> listOf(
            MediaImagePurpose.LargeTimelineThumbnail,
            MediaImagePurpose.CompactTimelineThumbnail,
            MediaImagePurpose.DenseTimelineThumbnail,
        )

        MediaImagePurpose.CompactTimelineThumbnail -> listOf(
            MediaImagePurpose.TimelineThumbnail,
            MediaImagePurpose.DenseTimelineThumbnail,
            MediaImagePurpose.LargeTimelineThumbnail,
        )

        MediaImagePurpose.DenseTimelineThumbnail -> listOf(
            MediaImagePurpose.CompactTimelineThumbnail,
            MediaImagePurpose.TimelineThumbnail,
            MediaImagePurpose.LargeTimelineThumbnail,
        )

        MediaImagePurpose.DetailPreview,
        MediaImagePurpose.Original,
        -> listOf(
            MediaImagePurpose.LargeTimelineThumbnail,
            MediaImagePurpose.TimelineThumbnail,
            MediaImagePurpose.CompactTimelineThumbnail,
            MediaImagePurpose.DenseTimelineThumbnail,
        )
    }

private fun remoteMemoryKey(baseKey: String, purpose: MediaImagePurpose): String =
    "$baseKey:$purpose"

private fun firstCachedKey(memoryCache: MemoryCache?, candidates: List<String>): String {
    if (memoryCache != null) {
        for (candidate in candidates) {
            if (memoryCache[MemoryCache.Key(candidate)] != null) {
                return candidate
            }
        }
    }
    return candidates.first()
}
