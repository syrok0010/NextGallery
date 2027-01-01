package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneDeletionTest {
    private val confirmed = mutableListOf<List<DeletionTarget>>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After fun close() {
        scope.cancel()
    }
    private val cloud =
        DeletionTarget(
            MediaIdentity(MediaId("cloud"), fileId = 42),
            DeletionScope.CloudOnly,
            isVideo = false,
        )

    private fun phone(id: Int) =
        DeletionTarget(
            MediaIdentity(MediaId("local-$id"), localUri = "content://media/external/file/$id"),
            DeletionScope.PhoneOnly,
            isVideo = false,
        )

    private fun deletion(restored: PendingDeletion? = null) =
        PhoneDeletion(
            scope,
            { error("Unexpected replacement") },
        ) { _, targets, _ -> confirmed.add(targets) }.apply {
            if (restored != null) restore(restored)
        }

    @Test fun cloudOnlyBypassesAccessAndMediaStore() {
        val deletion = deletion()
        deletion.start(listOf(cloud)) { error("No local copies") }
        assertEquals(listOf(listOf(cloud)), confirmed)
        assertNull(deletion.state.value)
    }

    @Test fun cloudOnlyTargetsKeepTheirOrderWithoutUsingPhoneSlots() {
        val deletion = deletion()
        val photos = List(MAX_MEDIASTORE_REQUEST, ::phone)
        val first = photos.take(1) + cloud + photos.drop(1)
        val last = listOf(phone(MAX_MEDIASTORE_REQUEST))
        deletion.start(first + last) { false }
        deletion.requestDeletion(checkNotNull(deletion.state.value)) { assertEquals(first, it) }
        deletion.onDeletionResult(true)
        deletion.requestDeletion(checkNotNull(deletion.state.value)) { assertEquals(last, it) }
        deletion.onDeletionResult(true)
        assertEquals(first + last, confirmed.flatten())
        assertNull(deletion.state.value)
    }

    @Test fun cloudOnlyTailStaysInTheLastFullBatch() {
        val deletion = deletion()
        val targets = List(MAX_MEDIASTORE_REQUEST, ::phone) + cloud
        deletion.start(targets) { false }
        deletion.requestDeletion(checkNotNull(deletion.state.value)) { assertEquals(targets, it) }
        deletion.onDeletionResult(true)
        assertEquals(targets, confirmed.single())
        assertNull(deletion.state.value)
    }

    @Test fun settingsAndSystemRequestResumeWithoutRepeatingOrReplacingTheSelection() {
        val targets = listOf(phone(1), cloud)
        val deletion = deletion()
        deletion.start(targets) { true }
        assertEquals(DeletionStep.OfferAccess, deletion.state.value?.step)
        deletion.start(listOf(cloud)) { error("Already running") }
        deletion.openSettings()
        assertEquals(DeletionStep.WaitingForSettings, deletion.state.value?.step)
        deletion.onDeletionResult(true)
        assertEquals(0, confirmed.size)
        deletion.continueAfterAccess()
        val request = checkNotNull(deletion.state.value)
        assertEquals(DeletionStep.RequestDeletion, request.step)
        deletion.requestDeletion(request) { assertEquals(targets, it) }
        deletion.requestDeletion(request) { error("Duplicate launch") }
        val saved = Json.encodeToString(checkNotNull(deletion.state.value))
        val restored = deletion(restored = Json.decodeFromString<PendingDeletion>(saved))
        assertEquals(DeletionStep.WaitingForDeletion, restored.state.value?.step)
        restored.onDeletionResult(true)
        restored.onDeletionResult(true)
        assertEquals(listOf(targets), confirmed)
        assertNull(restored.state.value)
    }

    @Test fun cancellingTheSecondBatchKeepsOnlyTheFirstConfirmation() {
        val deletion = deletion()
        val targets = List(2 * MAX_MEDIASTORE_REQUEST + 1, ::phone)
        deletion.start(targets) { true }
        deletion.continueAfterAccess()
        deletion.requestDeletion(checkNotNull(deletion.state.value)) {
            assertEquals(MAX_MEDIASTORE_REQUEST, it.size)
        }
        deletion.onDeletionResult(true)
        deletion.requestDeletion(checkNotNull(deletion.state.value)) {
            assertEquals(targets.drop(MAX_MEDIASTORE_REQUEST).dropLast(1), it)
        }
        deletion.onDeletionResult(false)
        assertEquals(targets.take(MAX_MEDIASTORE_REQUEST), confirmed.single())
        assertNull(deletion.state.value)
    }

    private fun paired(id: Int) =
        phone(id).let {
            it.copy(identity = it.identity.copy(fileId = id.toLong()))
        }

    @Test fun excludedCopyCannotReturnThroughALateResultOrAnAndroidConfirmation() {
        val deletion = deletion()
        val files = listOf(paired(1), paired(2), paired(3))
        deletion.start(files) { false }
        val original = checkNotNull(deletion.state.value)
        original.report(CopyCheck.Checking(files[1]))
        deletion.exclude(original, files[1])
        deletion.onVerificationResult(original, VerificationResult.Completed(files))
        val current = checkNotNull(deletion.state.value)
        assertEquals(DeletionStep.Verify, current.step)
        assertEquals(listOf(files.first(), files.last()), current.current)
        deletion.onVerificationResult(current, VerificationResult.Completed(current.current))
        deletion.requestDeletion(
            checkNotNull(deletion.state.value),
        ) { assertEquals(current.current, it) }
        deletion.onDeletionResult(true)
        assertEquals(current.current, confirmed.single())
    }

    @Test fun reportsFromAPreviousBatchCannotChangeTheRestartedVerification() {
        val deletion = deletion()
        val files = listOf(paired(1), paired(2))
        deletion.start(files) { false }
        val original = checkNotNull(deletion.state.value)
        val issue = CopyIssue(files.first(), CopyProblem.Different)
        original.report(CopyCheck.Failed(issue))
        deletion.skip(issue)
        original.report(CopyCheck.Checking(files.last()))
        val active = checkNotNull(deletion.state.value)
        assertEquals(files.takeLast(1), active.current)
        assertEquals(emptyMap<DeletionTarget, CopyCheck>(), active.checks.value)
        assertNull(deletion.operations.value.single().progress)
        deletion.cancel()
        assertNull(deletion.state.value)
    }

    @Test fun verificationAfterSettingsOnlyLaunchesTheAcceptedCopies() {
        val deletion = deletion()
        val accepted = listOf(paired(1), cloud)
        deletion.start(accepted + paired(2)) { true }
        deletion.openSettings()
        deletion.continueAfterAccess()
        val batch = checkNotNull(deletion.state.value)
        assertEquals(DeletionStep.Verify, batch.step)
        deletion.onVerificationResult(
            batch,
            VerificationResult.Completed(
                accepted,
                listOf(CopyIssue(batch.current.last(), CopyProblem.Redacted)),
            ),
        )
        val checked = checkNotNull(deletion.state.value)
        assertEquals(DeletionStep.RequestDeletion, checked.step)
        deletion.requestDeletion(checked) { assertEquals(accepted, it) }
        assertEquals(0, confirmed.size)
        deletion.onDeletionResult(true)
        assertEquals(accepted, confirmed.single())
        assertEquals(CopyProblem.Redacted, deletion.issues.value.single().problem)
        assertNull(deletion.state.value)
    }

    @Test fun restoredVerificationIsRepeatedOnlyIfAndroidHasNotBeenAskedYet() {
        val targets = listOf(paired(1))
        val deletion = deletion()
        deletion.start(targets) { false }
        val checked = VerificationResult.Completed(targets)
        deletion.onVerificationResult(checkNotNull(deletion.state.value), checked)
        val ready = checkNotNull(deletion.state.value)
        val beforeLaunch = deletion(restored = ready)
        assertEquals(DeletionStep.Verify, beforeLaunch.state.value?.step)
        deletion.requestDeletion(ready) {}
        val afterLaunch = deletion(restored = checkNotNull(deletion.state.value))
        assertEquals(DeletionStep.WaitingForDeletion, afterLaunch.state.value?.step)
        afterLaunch.onDeletionResult(true)
        assertEquals(targets, confirmed.single())
    }

    @Test fun skippedPhoneCopiesStillAllowCloudOnlyTargetsWithoutAndroid() {
        val deletion = deletion()
        deletion.start(listOf(paired(1), cloud)) { false }
        val batch = checkNotNull(deletion.state.value)
        deletion.onVerificationResult(
            batch,
            VerificationResult.Completed(
                listOf(cloud),
                listOf(CopyIssue(paired(1), CopyProblem.Unverified)),
            ),
        )
        assertEquals(listOf(cloud), confirmed.single())
        assertEquals(CopyProblem.Unverified, deletion.issues.value.single().problem)
        assertNull(deletion.state.value)
    }

    @Test fun aLateResultOfACancelledCheckCannotAuthorizeTheSameSelectionAgain() {
        val deletion = deletion()
        val targets = listOf(paired(1))
        deletion.start(targets) { false }
        val cancelled = checkNotNull(deletion.state.value)
        deletion.cancel()
        deletion.start(targets) { false }
        deletion.onVerificationResult(cancelled, VerificationResult.Completed(targets))
        assertEquals(DeletionStep.Verify, deletion.state.value?.step)
        assertEquals(0, confirmed.size)
        deletion.onVerificationResult(
            checkNotNull(deletion.state.value),
            VerificationResult.Unavailable,
        )
        assertEquals(CopyProblem.Offline, deletion.issues.value.last().problem)
        assertNull(deletion.state.value)
    }

    @Test fun approvalAfterNavigationRequiresFreshVerificationAndCannotLaunchAfterLeaving() {
        val deletion = deletion()
        val targets = listOf(paired(1))
        deletion.start(targets) { false }
        repeat(3) { index ->
            val batch = checkNotNull(deletion.state.value)
            assertEquals(DeletionStep.Verify, batch.step)
            deletion.onVerificationResult(batch, VerificationResult.Completed(targets))
            if (index == 1) deletion.leaveOperations()
            deletion.requestDeletion(checkNotNull(deletion.state.value), canManage = false) {
                assertEquals(2, index)
            }
            if (index < 2) {
                assertEquals(DeletionStep.AwaitConfirmation, deletion.state.value?.step)
                deletion.continueDeletion()
            }
        }
        assertEquals(DeletionStep.WaitingForDeletion, deletion.state.value?.step)
        deletion.onDeletionResult(true)
        assertEquals(targets, confirmed.single())
    }

    @Test fun skippingLastPairDoesNotAllowASurprisePromptForTheUnpairedRemainder() {
        val deletion = deletion()
        val pair = paired(1)
        val local = phone(2)
        deletion.start(listOf(pair, local)) { false }
        deletion.onVerificationResult(
            checkNotNull(deletion.state.value),
            VerificationResult.Completed(
                listOf(local),
                listOf(CopyIssue(pair, CopyProblem.Unverified)),
            ),
        )
        deletion.requestDeletion(checkNotNull(deletion.state.value), canManage = false) {
            error("Unexpected launch")
        }
        assertEquals(DeletionStep.AwaitConfirmation, deletion.state.value?.step)
        deletion.continueDeletion()
        deletion.requestDeletion(checkNotNull(deletion.state.value), canManage = false) {
            assertEquals(listOf(local), it)
        }
        deletion.onDeletionResult(true)
        assertEquals(listOf(local), confirmed.single())
        deletion.consumeAll()
        assertEquals(pair, deletion.issues.value.single().target)
        deletion.skipAll()
        assertEquals(emptyList<CopyIssue>(), deletion.issues.value)
    }

    @Test fun backgroundCompletionWaitsEvenWithAccess() {
        val deletion = deletion()
        val targets = listOf(paired(1))
        deletion.start(targets) { false }
        deletion.onVerificationResult(
            checkNotNull(deletion.state.value),
            VerificationResult.Completed(targets),
        )
        deletion.requestDeletion(checkNotNull(deletion.state.value), foreground = false) {
            error("Background launch")
        }
        assertEquals(DeletionStep.AwaitConfirmation, deletion.state.value?.step)
        deletion.cancel()
        assertNull(deletion.state.value)
    }

    @Test fun skippedPhoneBatchConfirmsOnlyTheCloudTargetsBeforeVerifyingTheNextBatch() {
        val deletion = deletion()
        val first = List(MAX_MEDIASTORE_REQUEST) { paired(it + 1) } + cloud
        val last = paired(MAX_MEDIASTORE_REQUEST + 1)
        deletion.start(first + last) { false }
        val batch = checkNotNull(deletion.state.value)
        assertEquals(first, batch.current)
        deletion.onVerificationResult(
            batch,
            VerificationResult.Completed(
                listOf(cloud),
                first.dropLast(1).map {
                    CopyIssue(it, CopyProblem.Unverified)
                },
            ),
        )
        assertEquals(listOf(cloud), confirmed.single())
        val next = checkNotNull(deletion.state.value)
        assertEquals(DeletionStep.Verify, next.step)
        assertEquals(listOf(last), next.current)
        deletion.onVerificationResult(next, VerificationResult.Unavailable)
        assertNull(deletion.state.value)
        assertEquals(listOf(cloud), confirmed.single())
        assertEquals(CopyProblem.Offline, deletion.issues.value.last().problem)
    }
}
