package com.syrok0010.nextgallery.feature.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RetryAfterTest {
    @Test fun `delta seconds are converted and capped`() {
        assertEquals(30_000L, RetryAfter.parse("30", nowMillis = 0L))
        assertEquals(RetryAfter.MAX_DELAY_MILLIS, RetryAfter.parse("3600", nowMillis = 0L))
    }

    @Test fun `http date is measured from the current time`() {
        assertEquals(
            10_000L,
            RetryAfter.parse("Thu, 01 Jan 1970 00:00:10 GMT", nowMillis = 0L),
        )
    }

    @Test fun `invalid and negative values are ignored`() {
        assertNull(RetryAfter.parse("-1", nowMillis = 0L))
        assertNull(RetryAfter.parse("later", nowMillis = 0L))
    }
}
