package com.syrok0010.nextgallery.feature.images

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import coil3.request.ImageRequest
import coil3.size.Scale
import com.syrok0010.nextgallery.core.media.MediaAssetRef
import com.syrok0010.nextgallery.core.media.MediaItem
import com.syrok0010.nextgallery.core.session.AccountCredentials
import org.koin.compose.koinInject

internal enum class MediaImagePurpose {
    TimelineThumbnail,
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
    fun rememberPlan(item: MediaItem, purpose: MediaImagePurpose): MediaImageRequestPlan =
        remember(context, item, purpose, credentials) {
            mediaImageRequestPlan(
                context = context,
                item = item,
                credentials = credentials,
                purpose = purpose,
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

    Box(modifier = modifier) {
        plan.preview?.let { preview ->
            AsyncImage(
                model = preview,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                imageLoader = imageLoader,
            )
        }
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
            imageLoader = imageLoader,
        )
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
    onSuccess: (Image) -> Unit = {},
    onError: () -> Unit = {},
): ImageRequest {
    var useFallback by remember(plan) { mutableStateOf(false) }
    val currentOnSuccess by rememberUpdatedState(onSuccess)
    val currentOnError by rememberUpdatedState(onError)
    val activeRequest = if (useFallback) plan.fallback ?: plan.primary else plan.primary
    return remember(activeRequest, plan.fallback) {
        activeRequest
            .newBuilder(context)
            .listener(
                onSuccess = { _, result -> currentOnSuccess(result.image) },
                onError = { _, _ ->
                    currentOnError()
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
): MediaImageRequestPlan =
    when (val assetRef = item.assetRef) {
        is MediaAssetRef.MemoriesFile -> remoteRequestPlan(
            context,
            item,
            assetRef,
            requireNotNull(credentials) { "Remote media requires an authenticated session" },
            purpose,
        )

        is MediaAssetRef.LocalContent -> MediaImageRequestPlan(
            primary = localRequest(context, assetRef, purpose),
        )

        is MediaAssetRef.LocalFirst -> {
            val remote = remoteRequestPlan(
                context,
                item,
                assetRef.remote,
                requireNotNull(credentials) { "Remote fallback requires an authenticated session" },
                purpose,
            )
            MediaImageRequestPlan(
                primary = localRequest(context, assetRef.local, purpose),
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
): MediaImageRequestPlan {
    val urls = MemoriesAssetUrlFactory.urlsFor(assetRef, credentials.serverUrl)
    return when (purpose) {
        MediaImagePurpose.TimelineThumbnail -> {
            val req = thumbnailRequest(
                credentials,
                assetRef.photoFileId,
                item.etag,
                indexedAtEpochSeconds = item.indexedAtEpochSeconds,
            )
            val fullKey = req.key.coilMemoryCacheKey()
            MediaImageRequestPlan(
                primary = ImageRequest
                    .Builder(context)
                    .data(req)
                    .memoryCacheKey(fullKey)
                    .placeholderMemoryCacheKey("$fullKey:dense")
                    .size(DEFAULT_THUMBNAIL_SIZE, DEFAULT_THUMBNAIL_SIZE)
                    .scale(Scale.FILL)
                    .build(),
            )
        }

        MediaImagePurpose.DenseTimelineThumbnail -> {
            val req = thumbnailRequest(
                credentials,
                assetRef.photoFileId,
                item.etag,
                indexedAtEpochSeconds = item.indexedAtEpochSeconds,
            )
            val fullKey = req.key.coilMemoryCacheKey()
            MediaImageRequestPlan(
                primary = ImageRequest
                    .Builder(context)
                    .data(req)
                    .memoryCacheKey("$fullKey:dense")
                    .placeholderMemoryCacheKey(fullKey)
                    .size(DENSE_THUMBNAIL_SIZE, DENSE_THUMBNAIL_SIZE)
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

private fun localRequest(
    context: Context,
    assetRef: MediaAssetRef.LocalContent,
    purpose: MediaImagePurpose,
): ImageRequest {
    val cacheKey = assetRef.coilCacheKey()
    val isThumbnail =
        purpose == MediaImagePurpose.TimelineThumbnail ||
            purpose == MediaImagePurpose.DenseTimelineThumbnail
    return ImageRequest
        .Builder(context)
        .data(
            if (isThumbnail) {
                LocalThumbnailRequest(
                    contentUri = assetRef.contentUri,
                    cacheKey = cacheKey,
                )
            } else {
                assetRef.contentUri
            },
        ).memoryCacheKey("$cacheKey:$purpose")
        .diskCacheKey("$cacheKey:$purpose")
        .apply {
            when (purpose) {
                MediaImagePurpose.TimelineThumbnail -> {
                    // One crop geometry for the thumbnail shared by grid, filmstrip and uploads.
                    size(DEFAULT_THUMBNAIL_SIZE, DEFAULT_THUMBNAIL_SIZE)
                    scale(Scale.FILL)
                    placeholderMemoryCacheKey(
                        "$cacheKey:${MediaImagePurpose.DenseTimelineThumbnail}",
                    )
                }

                MediaImagePurpose.DenseTimelineThumbnail -> {
                    // 16x smaller bitmap (128x128) for 15/20-col grids so hundreds of tiles fit
                    // in Coil's memory cache without evicting visible months.
                    size(DENSE_THUMBNAIL_SIZE, DENSE_THUMBNAIL_SIZE)
                    scale(Scale.FILL)
                    placeholderMemoryCacheKey("$cacheKey:${MediaImagePurpose.TimelineThumbnail}")
                }

                MediaImagePurpose.DetailPreview,
                MediaImagePurpose.Original,
                -> {
                    placeholderMemoryCacheKey("$cacheKey:${MediaImagePurpose.TimelineThumbnail}")
                }
            }
        }.build()
}

private const val DENSE_THUMBNAIL_SIZE = 128
