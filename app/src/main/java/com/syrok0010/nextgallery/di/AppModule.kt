package com.syrok0010.nextgallery.di

import android.content.Intent
import com.syrok0010.nextgallery.AppLinks
import com.syrok0010.nextgallery.MainActivity
import com.syrok0010.nextgallery.app.ui.AppDataEraser
import com.syrok0010.nextgallery.app.ui.SessionViewModel
import com.syrok0010.nextgallery.app.ui.SystemAppDataEraser
import com.syrok0010.nextgallery.core.network.NextcloudTransport
import com.syrok0010.nextgallery.core.network.auth.NextcloudAuthClient
import com.syrok0010.nextgallery.core.session.CredentialsStore
import com.syrok0010.nextgallery.core.session.KeystoreCredentialsStore
import com.syrok0010.nextgallery.core.session.SessionStore
import com.syrok0010.nextgallery.core.transfer.TransferNotificationIntent
import com.syrok0010.nextgallery.feature.auth.LoginGateway
import com.syrok0010.nextgallery.feature.auth.LoginViewModel
import com.syrok0010.nextgallery.feature.auth.NextcloudLoginRepository
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import com.syrok0010.nextgallery.router.routerModule
import kotlinx.serialization.json.Json
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.dsl.onClose
import org.koin.plugin.module.dsl.create
import org.koin.plugin.module.dsl.single
import org.koin.plugin.module.dsl.viewModel

private fun bootstrapModule() =
    module {
        single {
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
                explicitNulls = false
            }
        }
        single<NextcloudTransport>()
        single<NextcloudAuthClient>()
        single<NextcloudLoginRepository>() bind LoginGateway::class
        single<KeystoreCredentialsStore>() bind CredentialsStore::class
        single { AuthenticatedGraph(getKoin()) } onClose { it?.close() }
        single {
            TransferNotificationIntent { context ->
                Intent(Intent.ACTION_VIEW, AppLinks.Transfers, context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
        single { create(::sessionStore) }
        single<SystemAppDataEraser>() bind AppDataEraser::class
        viewModel { create(::sessionViewModel) }
        viewModel<LoginViewModel>()
    }

private fun sessionStore(store: CredentialsStore, graph: AuthenticatedGraph) =
    SessionStore(store) { graph.start(it) }

private fun sessionViewModel(
    store: SessionStore,
    graph: AuthenticatedGraph,
    eraser: AppDataEraser,
) = SessionViewModel(store) { graph.requireScope().get<UploadQueue>().logout(eraser::erase) }

fun appModule() =
    module {
        includes(bootstrapModule(), authenticatedModule(), workerModule(), routerModule())
    }
