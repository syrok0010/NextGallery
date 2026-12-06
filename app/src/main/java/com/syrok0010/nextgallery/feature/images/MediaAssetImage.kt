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
import coil3.request.ImageRequest
import coil3.size.Scale
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.media.localCopy
import com.syrok0010.nextgallery.core.session.AccountCredentials
import org.koin.compose.koinInject

internal enum class MediaImagePurpose {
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
) {
    @Composable
    fun rememberPlan(
        item: MediaItem,
        purpose: MediaImagePurpose,
        memoryCache: MemoryCache? = null,
    ): MediaImageRequestPlan =
        remember(
            context,
            item.assetRef,
            item.isVideo,
            item.mimeType,
            item.etag,
            item.indexedAtEpochSeconds,
            purpose,
            credentials,
        ) {
            mediaImageRequestPlan(
                context = context,
                item = item,
                credentials = credentials,
                purpose = purpose,
                memoryCache = memoryCache,
            )
        }

    fun localThumbnailPrefetchRequest(item: MediaItem, purpose: MediaImagePurpose): ImageRequest? {
        val local = item.localCopy ?: return null
        return localRequest(
            context = context,
            assetRef = local,
            purpose = purpose,
            isVideo = item.isVideo,
            mimeType = item.mimeType,
            priority = LocalRequestPriority.Prefetch,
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
    val plan = requestFactory.rememberPlan(item, purpose, imageLoader.memoryCache)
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
) {
    val context = LocalContext.current
    AsyncImage(
        imageLoader = imageLoader,
        model = remember(context, local) {
            localRequest(context, local, MediaImagePurpose.TimelineThumbnail)
        },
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

private fun mediaImageRequestPlan(
    context: Context,
    item: MediaItem,
    credentials: AccountCredentials?,
    purpose: MediaImagePurpose,
    memoryCache: MemoryCache?,
): MediaImageRequestPlan =
    when (val assetRef = item.assetRef) {
        is MediaAssetRef.MemoriesFile -> remoteRequestPlan(
            context,
            item,
            assetRef,
            requireNotNull(credentials) { "Remote media requires an authenticated session" },
            purpose,
            memoryCache,
        )

        is MediaAssetRef.LocalContent -> MediaImageRequestPlan(
            primary = localRequest(
                context = context,
                assetRef = assetRef,
                purpose = purpose,
                isVideo = item.isVideo,
                mimeType = item.mimeType,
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
                memoryCache,
            )
            MediaImageRequestPlan(
                primary = localRequest(
                    context = context,
                    assetRef = assetRef.local,
                    purpose = purpose,
                    isVideo = item.isVideo,
                    mimeType = item.mimeType,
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
    memoryCache: MemoryCache?,
): MediaImageRequestPlan {
    val urls = MemoriesAssetUrlFactory.urlsFor(assetRef, credentials.serverUrl)
    return when (purpose) {
        MediaImagePurpose.TimelineThumbnail,
        MediaImagePurpose.CompactTimelineThumbnail,
        MediaImagePurpose.DenseTimelineThumbnail,
        -> {
            val req = thumbnailRequest(
                credentials,
                assetRef.photoFileId,
                item.etag,
                indexedAtEpochSeconds = item.indexedAtEpochSeconds,
            )
            val fullKey = req.key.coilMemoryCacheKey()
            val compactKey = "$fullKey:compact"
            val denseKey = "$fullKey:dense"
            val (memoryKey, sizePx, placeholderCandidates) = when (purpose) {
                MediaImagePurpose.TimelineThumbnail -> Triple(
                    fullKey,
                    DEFAULT_THUMBNAIL_SIZE,
                    listOf(compactKey, denseKey),
                )

                MediaImagePurpose.CompactTimelineThumbnail -> Triple(
                    compactKey,
                    COMPACT_THUMBNAIL_SIZE,
                    listOf(fullKey, denseKey),
                )

                MediaImagePurpose.DenseTimelineThumbnail -> Triple(
                    denseKey,
                    DENSE_THUMBNAIL_SIZE,
                    listOf(compactKey, fullKey),
                )
            }
            val placeholderKey = firstCachedKey(memoryCache, placeholderCandidates)
            MediaImageRequestPlan(
                primary = ImageRequest
                    .Builder(context)
                    .data(req)
                    .memoryCacheKey(memoryKey)
                    .placeholderMemoryCacheKey(placeholderKey)
                    .size(sizePx, sizePx)
                    .scale(Scale.FILL)
                    .build(),
            )
        }

        MediaImagePurpose.DetailPreview -> MediaImageRequestPlan(
            primary = authenticatedImageRequest(context, urls.detailPreviewUrl, credentials),
            preview = ImageRequest
                .Builder(context)
                .data(
                    thumbnailRequest(
                        credentials,
                        assetRef.photoFileId,
                        item.etag,
                        indexedAtEpochSeconds = item.indexedAtEpochSeconds,
                    ),
                ).build(),
        )

        MediaImagePurpose.Original -> MediaImageRequestPlan(
            primary = authenticatedImageRequest(context, urls.originalUrl, credentials),
        )
    }
}

internal fun localMemoryCacheKey(
    assetRef: MediaAssetRef.LocalContent,
    purpose: MediaImagePurpose,
): String = "${assetRef.coilCacheKey()}:$purpose"

private fun localRequest(
    context: Context,
    assetRef: MediaAssetRef.LocalContent,
    purpose: MediaImagePurpose,
    isVideo: Boolean? = null,
    mimeType: String? = null,
    memoryCache: MemoryCache? = null,
    priority: LocalRequestPriority = LocalRequestPriority.Visible,
): ImageRequest {
    val cacheKey = assetRef.coilCacheKey()
    val isThumbnail =
        purpose == MediaImagePurpose.TimelineThumbnail ||
            purpose == MediaImagePurpose.CompactTimelineThumbnail ||
            purpose == MediaImagePurpose.DenseTimelineThumbnail
    return ImageRequest
        .Builder(context)
        .data(
            if (isThumbnail) {
                LocalThumbnailRequest(
                    contentUri = assetRef.contentUri,
                    cacheKey = cacheKey,
                    isVideo = isVideo,
                    mimeType = mimeType,
                )
            } else {
                assetRef.contentUri
            },
        ).memoryCacheKey("$cacheKey:$purpose")
        .diskCacheKey("$cacheKey:$purpose")
        .apply {
            if (priority != LocalRequestPriority.Visible) {
                extras[LocalRequestPriorityKey] = priority
            }
            when (purpose) {
                MediaImagePurpose.TimelineThumbnail -> {
                    // Canonical square thumbnail shared by 2/3/4-col grids, filmstrip and uploads.
                    size(
                        LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE,
                        LocalThumbnailDiskCache.CANONICAL_LOCAL_THUMBNAIL_SIZE,
                    )
                    scale(Scale.FILL)
                    placeholderMemoryCacheKey(
                        firstCachedKey(
                            memoryCache,
                            listOf(
                                "$cacheKey:${MediaImagePurpose.CompactTimelineThumbnail}",
                                "$cacheKey:${MediaImagePurpose.DenseTimelineThumbnail}",
                            ),
                        ),
                    )
                }

                MediaImagePurpose.CompactTimelineThumbnail -> {
                    // Medium thumbnail (192x192) for 7-col months grid (~72 KB in RGB_565).
                    size(COMPACT_THUMBNAIL_SIZE, COMPACT_THUMBNAIL_SIZE)
                    scale(Scale.FILL)
                    placeholderMemoryCacheKey(
                        firstCachedKey(
                            memoryCache,
                            listOf(
                                "$cacheKey:${MediaImagePurpose.TimelineThumbnail}",
                                "$cacheKey:${MediaImagePurpose.DenseTimelineThumbnail}",
                            ),
                        ),
                    )
                }

                MediaImagePurpose.DenseTimelineThumbnail -> {
                    // Compact thumbnail (128x128) for 12-col grids (~32 KB in RGB_565).
                    size(DENSE_THUMBNAIL_SIZE, DENSE_THUMBNAIL_SIZE)
                    scale(Scale.FILL)
                    placeholderMemoryCacheKey(
                        firstCachedKey(
                            memoryCache,
                            listOf(
                                "$cacheKey:${MediaImagePurpose.CompactTimelineThumbnail}",
                                "$cacheKey:${MediaImagePurpose.TimelineThumbnail}",
                            ),
                        ),
                    )
                }

                MediaImagePurpose.DetailPreview,
                MediaImagePurpose.Original,
                -> {
                    placeholderMemoryCacheKey(
                        firstCachedKey(
                            memoryCache,
                            listOf(
                                "$cacheKey:${MediaImagePurpose.TimelineThumbnail}",
                                "$cacheKey:${MediaImagePurpose.CompactTimelineThumbnail}",
                                "$cacheKey:${MediaImagePurpose.DenseTimelineThumbnail}",
                            ),
                        ),
                    )
                }
            }
        }.build()
}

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

private const val COMPACT_THUMBNAIL_SIZE = 192
private const val DENSE_THUMBNAIL_SIZE = 128
