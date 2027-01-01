package com.syrok0010.nextgallery.feature.deletion

import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneDeletionTest {
    private val confirmed = mutableListOf<List<DeletionTarget>>()
    private val notices = mutableListOf<DeletionNotice>()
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
        PhoneDeletion(restored, onNotice = notices::add, onConfirmed = confirmed::add)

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
                listOf(CopyIssue(paired(2), CopyProblem.Redacted)),
            ),
        )
        val checked = checkNotNull(deletion.state.value)
        assertEquals(DeletionStep.RequestDeletion, checked.step)
        deletion.requestDeletion(checked) { assertEquals(accepted, it) }
        assertEquals(0, confirmed.size)
        deletion.onDeletionResult(true)
        assertEquals(accepted, confirmed.single())
        assertEquals(listOf(DeletionNotice.Skipped(SkippedCopies(1, redacted = 1))), notices)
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
        assertEquals(listOf(DeletionNotice.Skipped(SkippedCopies(1))), notices)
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
        assertEquals(listOf(DeletionNotice.VerificationUnavailable), notices)
        assertNull(deletion.state.value)
    }

    @Test fun reportsAllSkippedCopiesOnceEvenAfterRestoringTheSystemRequest() {
        val targets = List(MAX_MEDIASTORE_REQUEST + 1) { paired(it + 1) }
        val deletion = deletion()
        deletion.start(targets) { false }
        val first = checkNotNull(deletion.state.value)
        val accepted = first.current.drop(1)
        deletion.onVerificationResult(
            first,
            VerificationResult.Completed(
                accepted,
                listOf(CopyIssue(first.current.first(), CopyProblem.Redacted)),
            ),
        )
        deletion.requestDeletion(checkNotNull(deletion.state.value)) {}
        val saved = Json.encodeToString(checkNotNull(deletion.state.value))
        val restored =
            deletion(Json.decodeFromString<PendingDeletion>(saved))
        restored.onDeletionResult(true)
        assertEquals(0, notices.size)
        val last = checkNotNull(restored.state.value)
        assertEquals(targets.takeLast(1), last.current)
        restored.onVerificationResult(
            last,
            VerificationResult.Completed(
                emptyList(),
                listOf(CopyIssue(last.current.single(), CopyProblem.Unverified)),
            ),
        )
        assertEquals(accepted, confirmed.single())
        assertEquals(listOf(DeletionNotice.Skipped(SkippedCopies(2, redacted = 1))), notices)
        assertNull(restored.state.value)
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
        assertEquals(listOf(DeletionNotice.VerificationUnavailable), notices)
    }
}
