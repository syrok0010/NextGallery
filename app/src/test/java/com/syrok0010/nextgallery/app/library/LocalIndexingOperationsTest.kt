package com.syrok0010.nextgallery.app.library

import com.syrok0010.nextgallery.feature.library.LocalLibraryStatus
import com.syrok0010.nextgallery.feature.library.local.LocalMediaIndexProgress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalIndexingOperationsTest {
    private val scan = LocalLibraryStatus(hasAccess = true, loading = true)
    private val status = MutableStateFlow(scan)

    @Test fun `progress does not restart the delay and losing access hides the indicator`() =
        runTest {
            val operations = LocalIndexingOperations(status, backgroundScope).operations
            advanceTimeBy(400)
            status.value = scan.copy(progress = LocalMediaIndexProgress(25, 100))
            advanceTimeBy(200)
            assertTrue(operations.value.isEmpty())
            runCurrent()
            assertEquals(0.25f, operations.value.single().progress)
            status.value = LocalLibraryStatus()
            runCurrent()
            assertTrue(operations.value.isEmpty())
        }

    @Test fun `short scans cancel the timer and initial indexing is visible immediately`() =
        runTest {
            val operations = LocalIndexingOperations(status, backgroundScope).operations
            advanceTimeBy(300)
            status.value = scan.copy(loading = false)
            advanceTimeBy(100)
            status.value = scan
            advanceTimeBy(300)
            assertTrue(operations.value.isEmpty())
            status.value = scan.copy(initial = true)
            runCurrent()
            assertFalse(operations.value.single().blocksLogout)
            status.value = scan.copy(loading = false)
            runCurrent()
            assertTrue(operations.value.isEmpty())
        }
}
