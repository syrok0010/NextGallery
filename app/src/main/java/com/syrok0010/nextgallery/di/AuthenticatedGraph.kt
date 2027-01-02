package com.syrok0010.nextgallery.di

import com.syrok0010.nextgallery.app.library.MediaLibraryCoordinator
import com.syrok0010.nextgallery.core.session.AccountCredentials
import com.syrok0010.nextgallery.core.session.AuthenticatedSession
import com.syrok0010.nextgallery.core.session.SessionStore
import com.syrok0010.nextgallery.core.session.SessionUiState
import com.syrok0010.nextgallery.feature.upload.UploadQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.core.scope.Scope

/** Process-owned graph: leaving the UI must not stop uploads or indexing. */
internal class AuthenticatedGraph(private val koin: Koin) : AutoCloseable {
    @Volatile private var current: Scope? = null

    @Volatile private var libraryStarted = false

    val isLibraryStarted: Boolean get() = libraryStarted

    @Synchronized
    fun start(credentials: AccountCredentials, startLibrary: Boolean = true) {
        current?.let { existing ->
            check(
                existing.get<AuthenticatedSession>().credentials == credentials,
            ) { "Authenticated graph is already running" }
            if (startLibrary) startLibraryLocked(existing)
            return
        }
        val session = AuthenticatedSession(credentials)
        val scope = koin.createScope<AuthenticatedSession>("authenticated", session)
        try {
            scope.get<UploadQueue>()
            if (startLibrary) startLibraryLocked(scope)
            current = scope
        } catch (error: Throwable) {
            libraryStarted = false
            scope.close()
            throw error
        }
    }

    @Synchronized
    fun startIfSignedIn(sessions: SessionStore, startLibrary: Boolean = true): Scope? {
        val signedIn = sessions.session.value as? SessionUiState.SignedIn ?: return null
        start(signedIn.credentials, startLibrary = startLibrary)
        return current
    }

    @Synchronized
    fun ensureLibraryStarted() {
        val scope = current ?: return
        startLibraryLocked(scope)
    }

    private fun startLibraryLocked(scope: Scope) {
        if (libraryStarted) return
        val coordinator = scope.get<MediaLibraryCoordinator>()
        scope.get<CoroutineScope>().launch { coordinator.run() }
        libraryStarted = true
    }

    @Synchronized
    fun requireScope(): Scope = checkNotNull(current) { "Authenticated graph has not started" }

    @Synchronized
    override fun close() {
        libraryStarted = false
        current?.takeUnless { it.closed }?.close()
        current = null
    }
}
