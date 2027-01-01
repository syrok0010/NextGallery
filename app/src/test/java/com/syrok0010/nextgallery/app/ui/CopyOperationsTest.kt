package com.syrok0010.nextgallery.app.ui

import com.syrok0010.nextgallery.core.network.dav.DavFile
import com.syrok0010.nextgallery.core.network.dav.DavFilePath
import com.syrok0010.nextgallery.core.network.dav.DavFileProperties
import com.syrok0010.nextgallery.core.phone.PhoneVersion
import com.syrok0010.nextgallery.feature.deletion.CopyVersion
import com.syrok0010.nextgallery.feature.deletion.VerificationResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.syrok0010.nextgallery.core.media.MediaId
import com.syrok0010.nextgallery.core.media.MediaIdentity
import com.syrok0010.nextgallery.feature.deletion.CopyCheck
import com.syrok0010.nextgallery.feature.deletion.CopyIssue
import com.syrok0010.nextgallery.feature.deletion.CopyProblem
import com.syrok0010.nextgallery.feature.deletion.DeletionItem
import com.syrok0010.nextgallery.feature.deletion.DeletionScope
import com.syrok0010.nextgallery.feature.deletion.DeletionTarget
import com.syrok0010.nextgallery.feature.deletion.PhoneDeletion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CopyOperationsTest {
    @Test fun replacementIsEnabledOnlyAfterTheBatchEnds() = runTest {
        val deletion = PhoneDeletion(backgroundScope, { error("Unexpected replacement") }) { _, _, _ -> error("Unexpected deletion") }
        val target = DeletionTarget(
            MediaIdentity(MediaId("lake"), "content://media/external/file/1", 1L),
            DeletionScope.PhoneOnly, isVideo = false,
        )
        val cloud = DavFile(DavFilePath.of("test", "Photos/Lake.jpg"), DavFileProperties(1, 20, "v1"))
        val issue = CopyIssue(target, CopyProblem.Different, CopyVersion(PhoneVersion(20, 1, 1), cloud))
        var rows = emptyList<CopyOperation>()
        deletion.copyOperations(flowOf(emptyMap())).onEach { rows = it }.launchIn(backgroundScope)
        deletion.start(listOf(target)) { false }
        val current = checkNotNull(deletion.state.value)
        current.report(CopyCheck.Failed(issue))
        runCurrent()
        assertFalse((rows.single() as CopyOperation.Problem).replacementEnabled)

        deletion.onVerificationResult(current, VerificationResult.Completed(emptyList(), listOf(issue)))
        runCurrent()
        assertTrue((rows.single() as CopyOperation.Problem).replacementEnabled)
    }

    @Test fun restartedCheckIgnoresOldReportsAndKeepsItsKeyForDeletion() = runTest {
        val deletion = PhoneDeletion(backgroundScope, { error("Unexpected replacement") }) { _, _, _ -> error("Unexpected deletion") }
        val target = DeletionTarget(
            MediaIdentity(MediaId("lake"), "content://media/external/file/1", 1L),
            DeletionScope.PhoneOnly, isVideo = false,
        )
        var rows = emptyList<CopyOperation>()
        deletion.copyOperations(flowOf(emptyMap())).onEach { rows = it }.launchIn(backgroundScope)
        deletion.start(listOf(target)) { false }
        runCurrent()
        val previous = checkNotNull(deletion.state.value)
        val oldKey = rows.single().key

        deletion.cancel()
        deletion.start(listOf(target)) { false }
        runCurrent()
        val current = checkNotNull(deletion.state.value)
        val file = rows.single() as CopyOperation.File
        assertNotEquals(oldKey, file.key)
        assertEquals(DeletionOperation(current.requestId, DeletionItem(target, "Lake.jpg")).key, file.key)

        val failure = CopyCheck.Failed(CopyIssue(target, CopyProblem.Different))
        previous.report(failure)
        runCurrent()
        assertEquals(file, rows.single())
        current.report(failure)
        runCurrent()
        assertEquals(failure.issue, (rows.single() as CopyOperation.Problem).issue)
    }
}
