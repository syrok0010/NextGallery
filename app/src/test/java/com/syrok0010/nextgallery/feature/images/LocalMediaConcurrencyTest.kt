package com.syrok0010.nextgallery.feature.images

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalMediaConcurrencyTest {
    @Test
    fun `prefetch is capped so visible requests keep immediate headroom`() =
        runTest {
            val concurrency = LocalMediaConcurrency(maxPermits = 4, prefetchPermits = 2)
            val releasePrefetch = CompletableDeferred<Unit>()
            var enteredPrefetch = 0

            val prefetchJobs = List(4) {
                launch {
                    concurrency.withColdPermit(LocalRequestPriority.Prefetch) {
                        enteredPrefetch++
                        releasePrefetch.await()
                    }
                }
            }
            runCurrent()

            assertEquals(2, enteredPrefetch)
            assertEquals(2, concurrency.availableColdPermits)

            // Visible requests can still immediately acquire the remaining permits.
            val visibleResult = async {
                concurrency.withColdPermit(LocalRequestPriority.Visible) { "ok" }
            }
            runCurrent()
            assertTrue(visibleResult.isCompleted)
            assertEquals("ok", visibleResult.await())

            releasePrefetch.complete(Unit)
            prefetchJobs.forEach { it.join() }
            assertEquals(4, enteredPrefetch)
            assertEquals(4, concurrency.availableColdPermits)
        }

    @Test
    fun `cancelling queued request releases no extra permits and never enters block`() =
        runTest {
            val concurrency = LocalMediaConcurrency(maxPermits = 1, prefetchPermits = 1)
            val releaseFirst = CompletableDeferred<Unit>()
            var secondEntered = false

            val first = launch {
                concurrency.withColdPermit(LocalRequestPriority.Visible) {
                    releaseFirst.await()
                }
            }
            runCurrent()

            val second = launch {
                concurrency.withColdPermit(LocalRequestPriority.Visible) {
                    secondEntered = true
                }
            }
            runCurrent()
            second.cancel()
            runCurrent()

            releaseFirst.complete(Unit)
            first.join()
            second.join()

            assertFalse(secondEntered)
            assertEquals(1, concurrency.availableColdPermits)
        }
}
