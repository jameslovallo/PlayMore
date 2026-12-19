package com.jameslovallo.updates.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActionProgressTest {

    @Test
    fun dividesCurrentActionTimeByPreviousActionTime() {
        assertEquals(0.5f, actionProgressFraction(nowMillis = 1_500L, startedAtMillis = 1_000L, previousDurationMillis = 1_000L)!!, 0.001f)
        assertEquals(0f, actionProgressFraction(nowMillis = 900L, startedAtMillis = 1_000L, previousDurationMillis = 1_000L)!!, 0.001f)
        assertEquals(1f, actionProgressFraction(nowMillis = 3_000L, startedAtMillis = 1_000L, previousDurationMillis = 1_000L)!!, 0.001f)
    }

    @Test
    fun returnsNullWithoutAUsablePreviousTime() {
        assertNull(actionProgressFraction(nowMillis = 1_500L, startedAtMillis = null, previousDurationMillis = 1_000L))
        assertNull(actionProgressFraction(nowMillis = 1_500L, startedAtMillis = 1_000L, previousDurationMillis = null))
        assertNull(actionProgressFraction(nowMillis = 1_500L, startedAtMillis = 1_000L, previousDurationMillis = 0L))
    }
}
