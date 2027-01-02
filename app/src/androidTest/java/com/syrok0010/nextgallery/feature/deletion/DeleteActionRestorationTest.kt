package com.syrok0010.nextgallery.feature.deletion

import kotlinx.coroutines.flow.flowOf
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.app.ui.OperationStatus
import com.syrok0010.nextgallery.app.ui.CopyOperationCard
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.items
import com.syrok0010.nextgallery.app.ui.copyOperations
import com.syrok0010.nextgallery.app.ui.rememberDeleteAction
import com.syrok0010.nextgallery.app.ui.rememberOperationStatus
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.core.network.dav.DavFile
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.DavFileProperties
import com.syrok0010.nextgallery.core.phone.MediaStoreFiles
import com.syrok0010.nextgallery.core.operation.OperationKind
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import com.syrok0010.nextgallery.feature.collection.MediaSelection
import com.syrok0010.nextgallery.feature.collection.rememberMediaSelection
import com.syrok0010.nextgallery.string
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module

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
            lateinit var delete: (List<DeletionTarget>) -> Unit
            lateinit var status: OperationStatus
            val confirmed = mutableListOf<List<DeletionTarget>>()
            restoration.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    val currentSelection = rememberMediaSelection()
                    val action = rememberDeleteAction(currentSelection, testHost(confirmed))
                    val operations = rememberOperationStatus(sources = emptyList())
                    SideEffect {
                        selection = currentSelection
                        delete = action
                        status = operations
                    }
                }
            }
            val targets = singleTarget("disposable", uri.toString(), 135L, DeletionScope.Everywhere)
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
            val confirmed = mutableListOf<List<DeletionTarget>>()
            val registry = TrashRegistry()
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = registry
            }
            val restoration = StateRestorationTester(rule)
            lateinit var delete: (List<DeletionTarget>) -> Unit
            lateinit var selection: MediaSelection
            restoration.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    val currentSelection = rememberMediaSelection()
                    val action = rememberDeleteAction(currentSelection, testHost(confirmed))
                    SideEffect {
                        delete = action
                        selection = currentSelection
                    }
                }
            }
            val targets = singleTarget("original-selection", uri.toString(), 42L, DeletionScope.Everywhere)
            rule.runOnIdle {
                selection.select(MediaId("original-selection"))
                delete(targets)
                // A second click cannot replace the original confirmed scope or targets.
                delete(singleTarget("other", null, 99L, DeletionScope.CloudOnly))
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
        val confirmed = mutableListOf<List<DeletionTarget>>()
        val selection = MediaSelection().apply { select(MediaId("cloud")) }
        lateinit var delete: (List<DeletionTarget>) -> Unit
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                val action = rememberDeleteAction(selection, testHost(confirmed))
                SideEffect { delete = action }
            }
        }
        val targets = singleTarget("cloud", null, 42L, DeletionScope.CloudOnly)
        rule.runOnIdle { delete(targets) }
        rule.runOnIdle {
            assertEquals(listOf(targets), confirmed)
            assertFalse(selection.active)
            assertTrue(registry.requests.isEmpty())
        }
    }

    @Test fun cancellingSecondTrashRequestKeepsOnlyTheUnconfirmedSelectionAfterRestore() {
        setMediaAccess(true)
        val registry = TrashRegistry()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val confirmed = mutableListOf<List<DeletionTarget>>()
        lateinit var delete: (List<DeletionTarget>) -> Unit
        lateinit var selection: MediaSelection
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                val current = rememberMediaSelection()
                val action = rememberDeleteAction(current, testHost(confirmed))
                SideEffect {
                    selection = current
                    delete = action
                }
            }
        }
        val photos = phoneTargets(MAX_MEDIASTORE_REQUEST + 1)
        val first = photos.dropLast(1) + singleTarget("cloud", null, 77, DeletionScope.CloudOnly)
        val targets = first + photos.last()
        rule.runOnIdle {
            selection.replace(targets.mediaIds.toSet())
            delete(targets)
        }
        rule.runOnIdle {
            registry.dispatchResult(registry.requests.single(), Activity.RESULT_OK, null)
        }
        restoration.emulateSavedInstanceStateRestore()
        rule.runOnIdle {
            assertEquals(2, registry.requests.size)
            registry.dispatchResult(registry.requests.last(), Activity.RESULT_CANCELED, null)
        }
        rule.runOnIdle {
            assertEquals(first, confirmed.single())
            assertEquals(2, registry.requests.size)
            assertTrue(selection.active)
            assertEquals(setOf(photos.last().identity.mediaId), selection.selectedIds)
        }
    }

    @Test fun permanentCleanupRestoresTheRemainderAfterSystemConfirmation() {
        setMediaAccess(true)
        val registry = TrashRegistry()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val confirmed = mutableListOf<List<DeletionTarget>>()
        lateinit var delete: (List<DeletionTarget>) -> Unit
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                val action = rememberPhoneDeletionAction(PhoneDeletionMode.Permanent, testHost(confirmed)) {}
                SideEffect { delete = action }
            }
        }
        val photos = phoneTargets(MAX_MEDIASTORE_REQUEST + 1)
        rule.runOnIdle { delete(photos) }
        restoration.emulateSavedInstanceStateRestore()
        rule.runOnIdle {
            registry.dispatchResult(registry.requests.single(), Activity.RESULT_OK, null)
        }
        rule.runOnIdle {
            assertEquals(listOf(photos.take(MAX_MEDIASTORE_REQUEST)), confirmed)
            assertEquals(2, registry.requests.size)
            registry.dispatchResult(registry.requests.last(), Activity.RESULT_OK, null)
            assertEquals(photos, confirmed.flatten())
        }
    }

    private fun phoneTargets(count: Int) = List(count) { index ->
        val identity = MediaIdentity(MediaId("local-$index"), "content://media/external/file/${index + 1}")
        DeletionTarget(identity, DeletionScope.PhoneOnly, isVideo = index % 2 == 0)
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
            requireNotNull(resolver.openFileDescriptor(uri, "rw")).use {
                val exif = ExifInterface(it.fileDescriptor)
                exif.setLatLong(1.0, 2.0)
                exif.saveAttributes()
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val files = MediaStoreFiles(resolver)
            val version = checkNotNull(files.version(uri.toString()))
            assertTrue(version.size > 0)
            val original = files.openOriginal(uri.toString()).use { it.readBytes() }
            val redacted = files.openRedacted(uri.toString()).use { it.readBytes() }
            assertEquals(version.size, original.size.toLong())
            assertTrue(ExifInterface(original.inputStream()).latLong != null)
            assertFalse(original.contentEquals(redacted))
            assertTrue(files.openOriginal(uri.toString()).use { it.readBytes() }.contentEquals(original))
            assertEquals(version, files.version(uri.toString()))
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Composable
    private fun testHost(confirmed: MutableList<List<DeletionTarget>>): PhoneDeletion {
        val scope = rememberCoroutineScope()
        val deletion = remember {
            PhoneDeletion(scope, { error("Unexpected replacement") }) { _, targets, _ -> confirmed.add(targets) }
        }
        PhoneDeletionHost(deletion)
        return deletion
    }

    @Test fun leaveGalleryAndSkipRedactedCopy() = resolveMismatch(replace = false)

    @Test fun leaveGalleryAndReplaceOnlyAfterExplicitConfirmation() = resolveMismatch(replace = true)

    private fun resolveMismatch(replace: Boolean) {
        setMediaAccess(true)
        val targets = singleTarget("photo", "content://media/external/file/20", 20L, DeletionScope.PhoneOnly)
        val cloud = DavFile(DavFilePath.of("test", "Photos/example.jpg"), DavFileProperties(20, 20, "v1"))
        val issue = CopyIssue(targets.single(), CopyProblem.Redacted, CopyVersion(PhoneVersion(20, 1, 1), cloud))
        val gate = CompletableDeferred<Unit>()
        val verification = PhoneCopyVerification { _, _, progress ->
            progress(CopyCheck.Checking(targets.single()))
            gate.await()
            VerificationResult.Completed(emptyList(), listOf(issue))
        }
        val app = koinApplication { modules(module { single<PhoneCopyVerification> { verification } }) }
        val gallery = mutableStateOf(true)
        val sent = mutableListOf<CopyIssue>()
        lateinit var delete: (List<DeletionTarget>) -> Unit
        try {
            rule.setContent {
                KoinIsolatedContext(app) {
                    val scope = rememberCoroutineScope()
                    val deletion = remember { PhoneDeletion(scope, { sent.add(it) }) { _, _, _ -> error("Never remove the phone original") } }
                    PhoneDeletionHost(deletion)
                    if (gallery.value) {
                        val action = rememberDeleteAction(rememberMediaSelection(), deletion)
                        SideEffect { delete = action }
                    } else {
                        val rows by remember(deletion) { deletion.copyOperations(flowOf(emptyMap())) }.collectAsState(emptyList())
                        LazyColumn { items(rows, key = { it.key }) { CopyOperationCard(it, deletion, Modifier) } }
                    }
                }
            }
            rule.runOnIdle { delete(targets) }
            rule.onNodeWithText(string(R.string.delete_verifying)).assertDoesNotExist()
            rule.runOnIdle { gallery.value = false }
            rule.onNodeWithText(string(R.string.delete_verifying)).assertExists()
            gate.complete(Unit)
            rule.onNodeWithText("example.jpg").assertExists()
            rule.onNodeWithText(string(R.string.delete_verification_redacted)).assertExists()
            rule.onNodeWithText(string(R.string.copy_replace)).performClick()
            rule.onNodeWithText(string(R.string.copy_replace_title)).assertExists()
            rule.runOnIdle { assertTrue(sent.isEmpty()) }
            if (replace) {
                rule.onAllNodesWithText(string(R.string.copy_replace)).onLast().performClick()
            } else {
                rule.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
                rule.onNodeWithText(string(R.string.copy_skip)).performClick()
            }
            rule.onNodeWithText("example.jpg").assertDoesNotExist()
            rule.runOnIdle { assertEquals(if (replace) listOf(issue) else emptyList(), sent) }
        } finally {
            app.close()
        }
    }

    @Test fun noMatchesSkipTheSystemRequest() = checkVerification(matches = false)

    @Test fun serverFailureSkipsTheSystemRequest() = checkVerification(matches = null)

    @Test fun cancellingVerificationNeverLaunchesTheSystemRequest() = checkVerification(matches = true, cancel = true)

    @Test fun onlyVerifiedTargetsSurviveSystemConfirmationAndRecreation() = checkVerification(matches = true)

    @Test fun recreationDuringVerificationRestartsItWithoutLaunchingTwice() =
        checkVerification(matches = true, recreateDuringCheck = true)

    private fun checkVerification(matches: Boolean?, cancel: Boolean = false, recreateDuringCheck: Boolean = false) {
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
        val selected = uri.toString().replace("/images/media/", "/file/")
        val other = "content://media/external/images/media/999999999"
        val accepted = singleTarget("ok", selected, 42, DeletionScope.PhoneOnly)
        val skipped = singleTarget("skip", other, 43, DeletionScope.PhoneOnly)
        val targets = accepted + skipped
        var checks = 0
        val check = PhoneCopyVerification { batch, _, progress ->
            checks++
            assertEquals(targets, batch)
            progress(CopyCheck.Checking(batch.last()))
            gate.await()
            when (matches) {
                true -> VerificationResult.Completed(accepted, listOf(CopyIssue(skipped.single(), CopyProblem.Unverified)))
                false -> VerificationResult.Completed(emptyList(), batch.map { CopyIssue(it, CopyProblem.Unverified) })
                null -> VerificationResult.Unavailable
            }
        }
        val app = koinApplication { modules(module { single<PhoneCopyVerification> { check } }) }
        try {
            val confirmed = mutableListOf<List<DeletionTarget>>()
            lateinit var selection: MediaSelection
            lateinit var delete: (List<DeletionTarget>) -> Unit
            val restoration = StateRestorationTester(rule)
            restoration.setContent {
                KoinIsolatedContext(app) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        val currentSelection = rememberMediaSelection()
                        val deletion = testHost(confirmed)
                        val action = rememberDeleteAction(currentSelection, deletion)
                        val rows by remember(deletion) { deletion.copyOperations(flowOf(emptyMap())) }.collectAsState(emptyList())
                        LazyColumn { items(rows, key = { it.key }) { CopyOperationCard(it, deletion, Modifier) } }
                        SideEffect {
                            selection = currentSelection
                            delete = action
                        }
                    }
                }
            }
            val selectedIds = setOf(MediaId("ok"), MediaId("skip"))
            rule.runOnIdle {
                selection.replace(selectedIds)
                delete(targets)
            }
            rule.onNodeWithText(string(R.string.delete_verifying)).assertExists()
            if (recreateDuringCheck) restoration.emulateSavedInstanceStateRestore()
            rule.onNodeWithText("skip").assertExists()
            assertTrue(registry.requests.isEmpty())
            if (cancel) rule.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
            gate.complete(Unit)
            rule.waitForIdle()
            restoration.emulateSavedInstanceStateRestore()
            rule.runOnIdle {
                assertEquals(if (recreateDuringCheck) 2 else 1, checks)
                assertTrue(confirmed.isEmpty())
                assertEquals(selectedIds, selection.selectedIds)
                if (cancel || matches != true) {
                    assertTrue(registry.requests.isEmpty())
                } else {
                    registry.dispatchResult(registry.requests.single(), Activity.RESULT_OK, null)
                    assertEquals(listOf(accepted), confirmed)
                    assertTrue(selection.active)
                    assertEquals(setOf(MediaId("skip")), selection.selectedIds)
                }
            }
        } finally {
            app.close()
            resolver.delete(uri, null, null)
        }
    }

    @Test fun permanentCleanupContinuesPastAnEmptyBatch() = checkCleanup(offline = false)

    @Test fun permanentCleanupStopsOnServerFailure() = checkCleanup(offline = true)

    private fun checkCleanup(offline: Boolean) {
        setMediaAccess(true)
        val registry = TrashRegistry()
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val targets = phoneTargets(2 * MAX_MEDIASTORE_REQUEST + 1).mapIndexed { index, target ->
            target.copy(identity = target.identity.copy(fileId = index.toLong() + 1))
        }
        val batches = targets.chunked(MAX_MEDIASTORE_REQUEST)
        val checked = mutableListOf<List<DeletionTarget>>()
        val verification = PhoneCopyVerification { batch, _, _ ->
            checked.add(batch)
            when {
                checked.size != 2 -> VerificationResult.Completed(batch.take(1), batch.drop(1).map { CopyIssue(it, CopyProblem.Unverified) })
                offline -> VerificationResult.Unavailable
                else -> VerificationResult.Completed(emptyList(), batch.map { CopyIssue(it, CopyProblem.Redacted) })
            }
        }
        val app = koinApplication { modules(module { single<PhoneCopyVerification> { verification } }) }
        try {
            val confirmed = mutableListOf<List<DeletionTarget>>()
            lateinit var delete: (List<DeletionTarget>) -> Unit
            val restoration = StateRestorationTester(rule)
            restoration.setContent {
                KoinIsolatedContext(app) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        val action = rememberPhoneDeletionAction(PhoneDeletionMode.Permanent, testHost(confirmed)) {}
                        SideEffect { delete = action }
                    }
                }
            }
            rule.runOnIdle { delete(targets) }
            restoration.emulateSavedInstanceStateRestore()
            rule.runOnIdle {
                assertEquals(batches.take(1), checked)
                registry.dispatchResult(registry.requests.single(), Activity.RESULT_OK, null)
            }
            rule.runOnIdle {
                assertEquals(listOf(targets.first()), confirmed.single())
                if (offline) {
                    assertEquals(batches.take(2), checked)
                    assertEquals(1, registry.requests.size)
                } else {
                    assertEquals(batches, checked)
                    assertEquals(2, registry.requests.size)
                    registry.dispatchResult(registry.requests.last(), Activity.RESULT_OK, null)
                    assertEquals(listOf(targets.first(), targets.last()), confirmed.flatten())
                }
            }
        } finally {
            app.close()
        }
    }

    private fun singleTarget(id: String, uri: String?, fileId: Long, scope: DeletionScope) =
        listOf(DeletionTarget(MediaIdentity(MediaId(id), uri, fileId), scope, isVideo = false))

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
