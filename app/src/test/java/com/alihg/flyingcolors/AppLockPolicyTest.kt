package com.alihg.flyingcolors

import com.alihg.flyingcolors.AppLockPolicy.GRACE_MS
import com.alihg.flyingcolors.AppLockPolicy.shouldLockOnReturn
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockPolicyTest {
    @Test fun neverLocksWhenDisabled() {
        assertFalse(shouldLockOnReturn(enabled = false, backgroundedAtMs = 0, nowMs = 10 * GRACE_MS))
    }

    @Test fun noBackgroundTimeMeansNoRelock() {
        // e.g. first start (handled separately) or returning from the unlock prompt itself
        assertFalse(shouldLockOnReturn(enabled = true, backgroundedAtMs = null, nowMs = 1_000))
    }

    @Test fun shortTripAwayStaysUnlocked() {
        assertFalse(shouldLockOnReturn(enabled = true, backgroundedAtMs = 1_000, nowMs = 1_000 + GRACE_MS - 1))
    }

    @Test fun locksAfterGracePeriod() {
        assertTrue(shouldLockOnReturn(enabled = true, backgroundedAtMs = 1_000, nowMs = 1_000 + GRACE_MS))
    }

    @Test fun locksIfClockWentBackwards() {
        assertTrue(shouldLockOnReturn(enabled = true, backgroundedAtMs = 5_000, nowMs = 1_000))
    }
}
