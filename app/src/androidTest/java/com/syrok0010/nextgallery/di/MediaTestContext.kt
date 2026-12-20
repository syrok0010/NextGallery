package com.syrok0010.nextgallery.di

import com.syrok0010.nextgallery.app.library.MediaLibraryStore
import com.syrok0010.nextgallery.feature.library.MediaLibraryIndex
import com.syrok0010.nextgallery.feature.download.DownloadJobState
import com.syrok0010.nextgallery.feature.download.MediaDownloadSource
import com.syrok0010.nextgallery.feature.download.DownloadJobEntity
import com.syrok0010.nextgallery.feature.download.downloadActivity
import com.syrok0010.nextgallery.core.media.TransferProgress
import com.syrok0010.nextgallery.feature.library.local.LocalMediaPermissionCoordinator
import android.content.ContextWrapper
import android.content.pm.PackageManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.feature.images.MediaImageRequestFactory
import com.syrok0010.nextgallery.feature.viewer.VideoFramesFactory
import com.syrok0010.nextgallery.feature.viewer.ViewerDetailsLoader
import com.syrok0010.nextgallery.feature.viewer.ViewerMediaDetails
import com.syrok0010.nextgallery.feature.viewer.playback.VideoPlayerFactory
import kotlinx.serialization.json.Json
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module

internal class FakeMediaDownloadSource(
    jobs: List<DownloadJobEntity> = emptyList(),
    progress: TransferProgress? = null,
) : MediaDownloadSource {
    override val entries = MutableStateFlow(jobs)
    override val activity = MutableStateFlow(downloadActivity(jobs, emptySet(), progress))
    val cancellations = mutableListOf<String>()
    var cancelledAll = 0
        private set
    val retries = mutableListOf<String>()

    override fun cancel(id: String) = Job().apply {
        cancellations.add(id)
        complete()
    }

    override fun cancelAll() = Job().apply {
        cancelledAll++
        complete()
    }

    override fun retry(id: String) = Job().apply {
        retries.add(id)
        complete()
    }

    override fun clearFinished() = Job().apply {
        entries.value = entries.value.filter { it.active || it.state == DownloadJobState.Failed }
        complete()
    }
}

/** Leaf UI tests need media adapters, without starting production indexers or background work. */
@Composable
internal fun MediaTestContext(downloads: MediaDownloadSource = remember { FakeMediaDownloadSource() }, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val application = remember(context, downloads) {
        koinApplication {
            modules(module {
                single<MediaDownloadSource> { downloads }
                single<MediaLibraryIndex> { MediaLibraryStore() }
                single {
                    val granted = object : ContextWrapper(context) {
                        override fun checkPermission(permission: String, pid: Int, uid: Int) =
                            PackageManager.PERMISSION_GRANTED
                    }
                    LocalMediaPermissionCoordinator(granted).apply { refresh() }
                }
                single { AccountCredentials("http://127.0.0.1:9", "fixture", "unused", "fixture") }
                single { VideoPlayerFactory(NextcloudTransport(Json), get()) }
                single { VideoFramesFactory(context, get()) }
                single { ViewerDetailsLoader { ViewerMediaDetails() } }
                single { MediaImageRequestFactory(context, get()) }
                single { ImageLoader.Builder(context).build() }
            })
        }
    }
    DisposableEffect(application) {
        onDispose {
            application.koin.get<ImageLoader>().shutdown()
            application.close()
        }
    }
    KoinIsolatedContext(application, content = content)
}
