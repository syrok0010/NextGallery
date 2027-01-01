package com.syrok0010.nextgallery.app.ui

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
    @Test fun restartedCheckIgnoresOldReportsAndKeepsItsKeyForDeletion() = runTest {
        val deletion = PhoneDeletion(backgroundScope) { _, _, _ -> error("Unexpected deletion") }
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
