package com.syrok0010.nextgallery.feature.deletion

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.string
import com.syrok0010.nextgallery.app.ui.OperationStatus
import com.syrok0010.nextgallery.app.ui.rememberOperationStatus
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.feature.collection.MediaSelection
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import kotlinx.coroutines.CompletableDeferred
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class DeleteActionRestorationTest {
    @get:Rule val rule = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val preferences get() = context.getSharedPreferences(MEDIA_MANAGEMENT_PREFERENCES, Context.MODE_PRIVATE)

    @Before fun resetAccess() {
        setMediaAccess(false)
        preferences.edit().clear().commit()
    }

    @After fun resetPermissionState() {
        setMediaAccessMode("default")
        preferences.edit().clear().commit()
    }

    private fun setMediaAccess(granted: Boolean) {
        setMediaAccessMode(if (granted) "allow" else "ignore")
        assertEquals(granted, MediaStore.canManageMedia(context))
    }

    private fun setMediaAccessMode(mode: String) {
        // Permission setup belongs to the isolated instrumentation package, never preview/debug.
        check(context.packageName.endsWith(".automation"))
        val descriptor = instrumentation.uiAutomation.executeShellCommand(
            "cmd appops set --uid ${context.packageName} MANAGE_MEDIA $mode",
        )
        val output = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        check(output.isBlank()) { output }
    }

    @Test fun confirmedResultClearsRestoredSelection() = checkRestoredResult(Activity.RESULT_OK)

    @Test fun cancelledResultKeepsRestoredSelection() =
        checkRestoredResult(
            Activity.RESULT_CANCELED,
        )

    private fun checkRestoredResult(resultCode: Int) {
        setMediaAccess(true)
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val uri = requireNotNull(
            resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "delete-restoration.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ngs135-test/")
                },
            ),
        )
        try {
            val registry = TrashRegistry()
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = registry
            }
            val restoration = StateRestorationTester(rule)
            lateinit var selection: MediaSelection
            lateinit var delete: (DeletionTargets) -> Unit
            lateinit var status: OperationStatus
            val confirmed = mutableListOf<DeletionTargets>()
            restoration.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    val currentSelection = rememberMediaSelection()
                    val action = rememberDeleteAction(confirmed::add, currentSelection::clear)
                    val operations = rememberOperationStatus(sources = emptyList())
                    SideEffect {
                        selection = currentSelection
                        delete = action
                        status = operations
                    }
                }
            }
            val targets = DeletionTargets(listOf(uri.toString()), listOf(135L))
            lateinit var original: MediaSelection
            rule.runOnIdle {
                original = selection
                original.select(MediaId("disposable"))
                delete(targets)
            }
            // A pending system confirmation is not a running operation and does not block logout.
            rule.runOnIdle {
                assertEquals(1, registry.requests.size)
                assertTrue(registry.contracts.single() is ActivityResultContracts.StartIntentSenderForResult)
                assertFalse(status.running)
                assertTrue(confirmed.isEmpty())
                assertTrue(status.tryLogout {})
            }
            restoration.emulateSavedInstanceStateRestore()
            rule.runOnIdle {
                assertFalse(status.running)
                assertNotSame(original, selection)
                assertTrue(selection.active)
                registry.dispatchResult(registry.requests.single(), resultCode, null)
            }
            rule.runOnIdle {
                if (resultCode == Activity.RESULT_OK) {
                    assertEquals(listOf(targets), confirmed)
                    assertFalse(selection.active)
                    assertTrue(selection.selectedIds.isEmpty())
                } else {
                    assertTrue(confirmed.isEmpty())
                    assertTrue(selection.active)
                    assertEquals(setOf(MediaId("disposable")), selection.selectedIds)
                }
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun grantedAccessAfterSettingsContinuesRestoredDeletionOnce() =
        checkAccessReturn(granted = true, trashResult = Activity.RESULT_OK)

    @Test fun deniedAccessStillContinuesAndDoesNotAskAgain() =
        checkAccessReturn(granted = false, trashResult = Activity.RESULT_OK)

    @Test fun cancelledTrashAfterDeniedAccessKeepsSelection() =
        checkAccessReturn(granted = false, trashResult = Activity.RESULT_CANCELED)

    @Test fun decliningSettingsContinuesDeletionAndDoesNotAskAgain() =
        checkAccessReturn(granted = false, trashResult = Activity.RESULT_OK, openSettings = false)

    private fun checkAccessReturn(granted: Boolean, trashResult: Int, openSettings: Boolean = true) {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "manage-media-restoration.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ngs-manage-media-test/")
            },
        ))
        try {
            var starts = 0
            val confirmed = mutableListOf<DeletionTargets>()
            val registry = TrashRegistry()
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = registry
            }
            val restoration = StateRestorationTester(rule)
            lateinit var delete: (DeletionTargets) -> Unit
            lateinit var selection: MediaSelection
            restoration.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    val currentSelection = rememberMediaSelection()
                    val action = rememberDeleteAction(
                        onConfirmed = confirmed::add,
                        onStarted = {
                            starts++
                            currentSelection.clear()
                        },
                    )
                    SideEffect {
                        delete = action
                        selection = currentSelection
                    }
                }
            }
            val targets = DeletionTargets(
                contentUris = listOf(uri.toString()),
                fileIds = listOf(42L),
                phoneSources = mapOf(uri.toString() to "original-source"),
                mediaIds = listOf("original-selection"),
            )
            rule.runOnIdle {
                selection.select(MediaId("original-selection"))
                delete(targets)
                // A second click cannot replace the original confirmed scope or targets.
                delete(DeletionTargets(emptyList(), listOf(99L)))
            }
            rule.onNodeWithText(string(R.string.delete_media_access_message)).assertExists()
            rule.runOnIdle {
                assertTrue(registry.requests.isEmpty())
                assertTrue(confirmed.isEmpty())
            }
            // The explanation and the original targets survive before opening Settings too.
            restoration.emulateSavedInstanceStateRestore()
            val choice = if (openSettings) R.string.delete_media_access_settings else R.string.delete_media_access_continue
            rule.onNodeWithText(string(choice)).performClick()
            if (openSettings) {
                rule.runOnIdle {
                    assertEquals(1, registry.requests.size)
                    val intent = registry.inputs.single() as Intent
                    assertEquals(Settings.ACTION_REQUEST_MANAGE_MEDIA, intent.action)
                    assertEquals("package:${context.packageName}", intent.dataString)
                    assertTrue(preferences.getBoolean(MEDIA_MANAGEMENT_OFFERED, false))
                    assertTrue(confirmed.isEmpty())
                    assertEquals(0, starts)
                }
                restoration.emulateSavedInstanceStateRestore()
                setMediaAccess(granted)
                rule.runOnIdle {
                    assertEquals(1, registry.requests.size)
                    // Settings returns no grant result: deliberately use the opposite result code.
                    registry.dispatchResult(
                        registry.requests.first(),
                        if (granted) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                        null,
                    )
                }
            }
            val trashRequests = if (openSettings) 2 else 1
            rule.runOnIdle {
                assertEquals(trashRequests, registry.requests.size)
                assertTrue(registry.contracts.last() is ActivityResultContracts.StartIntentSenderForResult)
                assertTrue(confirmed.isEmpty())
                assertTrue(selection.active)
            }
            restoration.emulateSavedInstanceStateRestore()
            rule.runOnIdle {
                assertEquals(trashRequests, registry.requests.size)
                registry.dispatchResult(registry.requests.last(), trashResult, null)
            }
            rule.runOnIdle {
                val expected = if (trashResult == Activity.RESULT_OK) listOf(targets) else emptyList()
                assertEquals(expected, confirmed)
                assertEquals(if (trashResult == Activity.RESULT_OK) 1 else 0, starts)
                assertEquals(trashResult != Activity.RESULT_OK, selection.active)
            }
            restoration.emulateSavedInstanceStateRestore()
            rule.runOnIdle {
                assertEquals(trashRequests, registry.requests.size)
                delete(targets)
            }
            rule.runOnIdle {
                assertEquals(trashRequests + 1, registry.requests.size)
                assertTrue(registry.contracts.last() is ActivityResultContracts.StartIntentSenderForResult)
                registry.dispatchResult(registry.requests.last(), Activity.RESULT_CANCELED, null)
            }
        } finally {
            resolver.delete(uri, null, null)
            preferences.edit().clear().commit()
        }
    }

    @Test fun cloudOnlyDeletionDoesNotRequestAccess() {
        val registry = TrashRegistry()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val confirmed = mutableListOf<DeletionTargets>()
        var starts = 0
        lateinit var delete: (DeletionTargets) -> Unit
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                val action = rememberDeleteAction(confirmed::add, { starts++ })
                SideEffect { delete = action }
            }
        }
        val targets = DeletionTargets(emptyList(), listOf(42L))
        rule.runOnIdle { delete(targets) }
        rule.runOnIdle {
            assertEquals(listOf(targets), confirmed)
            assertEquals(1, starts)
            assertTrue(registry.requests.isEmpty())
        }
    }

    @Test fun verificationReadsThePublishedPhotoAndItsGeneration() {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "verify-photo.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            },
        ))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { stream ->
                val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream))
                bitmap.recycle()
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val files = MediaStoreFiles(resolver)
            val version = files.version(uri.toString())
            assertTrue(version.size > 0)
            assertEquals(version.size, files.open(uri.toString()).use { it.readBytes().size.toLong() })
            assertEquals(version, files.version(uri.toString()))
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun failedVerificationKeepsTheWholeBatchOutOfMediaStore() {
        checkVerification(VerificationFailure.Different)
    }

    @Test fun unavailableVerificationKeepsTheWholeBatchOutOfMediaStore() {
        checkVerification(VerificationFailure.Unavailable)
    }

    @Test fun cancellingVerificationNeverLaunchesTheSystemRequest() {
        checkVerification(null, cancel = true)
    }

    @Test fun matchingCopiesLaunchExactlyOneSystemRequestAfterVerification() {
        checkVerification(null)
    }

    private fun checkVerification(failure: VerificationFailure?, cancel: Boolean = false) {
        setMediaAccess(true)
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "verify-delete.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            },
        ))
        val registry = TrashRegistry()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val gate = CompletableDeferred<Unit>()
        val backups = mapOf(uri.toString() to 42L)
        var checks = 0
        val check = PhoneCopyVerification { copies, progress ->
            checks++
            assertEquals(backups, copies)
            progress(1)
            gate.await()
            failure?.let { BlockedDeletion(1, it) }
        }
        val app = koinApplication { modules(module { single<PhoneCopyVerification> { check } }) }
        try {
            val confirmed = mutableListOf<DeletionTargets>()
            var starts = 0
            lateinit var delete: (DeletionTargets) -> Unit
            val restoration = StateRestorationTester(rule)
            restoration.setContent {
                KoinIsolatedContext(app) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        val action = rememberDeleteAction(confirmed::add, { starts++ })
                        SideEffect { delete = action }
                    }
                }
            }
            val targets = DeletionTargets(listOf(uri.toString()), emptyList(), backups = backups)
            rule.runOnIdle { delete(targets) }
            rule.onNodeWithText(string(R.string.delete_verifying)).assertExists()
            assertTrue(registry.requests.isEmpty())
            if (cancel) rule.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
            gate.complete(Unit)
            rule.waitForIdle()
            if (failure != null) {
                val reason = if (failure == VerificationFailure.Different) {
                    R.string.delete_verification_different
                } else {
                    R.string.delete_verification_unavailable
                }
                rule.onNodeWithText(context.getString(reason, 1, 1)).assertExists()
                restoration.emulateSavedInstanceStateRestore()
                rule.onNodeWithText(context.getString(reason, 1, 1)).assertExists()
                assertEquals(1, checks)
            }
            rule.runOnIdle {
                assertTrue(confirmed.isEmpty())
                assertEquals(0, starts)
                if (cancel || failure != null) {
                    assertTrue(registry.requests.isEmpty())
                } else {
                    registry.dispatchResult(registry.requests.single(), Activity.RESULT_OK, null)
                    assertEquals(listOf(targets), confirmed)
                    assertEquals(1, starts)
                }
            }
        } finally {
            app.close()
            resolver.delete(uri, null, null)
        }
    }

    @Test fun permanentCleanupStopsBeforeTheFirstUnverifiedBatch() {
        setMediaAccess(true)
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "verify-cleanup.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            },
        ))
        val registry = TrashRegistry()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val checked = mutableListOf<Long>()
        val verification = PhoneCopyVerification { copies, _ ->
            val id = copies.values.single()
            checked.add(id)
            if (id == 2L) BlockedDeletion(1, VerificationFailure.Different) else null
        }
        val app = koinApplication { modules(module { single<PhoneCopyVerification> { verification } }) }
        try {
            val confirmed = mutableListOf<DeletionTargets>()
            lateinit var delete: (List<DeletionTargets>) -> Unit
            rule.setContent {
                KoinIsolatedContext(app) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        val action = rememberPhoneDeletionAction(PhoneDeletionMode.Permanent, confirmed::add, {})
                        SideEffect { delete = action }
                    }
                }
            }
            val requests = (1L..3L).map { id ->
                val source = if (id == 1L) uri.toString() else "content://media/external/images/media/$id"
                DeletionTargets(listOf(source), emptyList(), backups = mapOf(source to id))
            }
            rule.runOnIdle { delete(requests) }
            rule.runOnIdle {
                assertEquals(listOf(1L), checked)
                registry.dispatchResult(registry.requests.single(), Activity.RESULT_OK, null)
            }
            rule.onNodeWithText(string(R.string.delete_verification_blocked)).assertExists()
            rule.onNodeWithText(context.getString(android.R.string.ok)).performClick()
            rule.runOnIdle {
                assertEquals(listOf(1L, 2L), checked)
                assertEquals(listOf(requests.first()), confirmed)
                assertEquals(1, registry.requests.size)
            }
        } finally {
            app.close()
            resolver.delete(uri, null, null)
        }
    }

    private class TrashRegistry : ActivityResultRegistry() {
        val requests = mutableListOf<Int>()
        val contracts = mutableListOf<ActivityResultContract<*, *>>()
        val inputs = mutableListOf<Any?>()

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            requests += requestCode
            contracts += contract
            inputs += input
        }
    }
}
