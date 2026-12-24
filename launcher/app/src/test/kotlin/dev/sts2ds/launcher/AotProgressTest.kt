package dev.sts2ds.launcher

import dev.sts2ds.launcher.AotProgress.Llvm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AotProgressTest {
    @Test
    fun firstBuildUsesThorTimings() {
        assertEquals(938L, Llvm.BITCODE.estimate(0) { 0 }.secondsLeft)
        assertEquals(623L, Llvm.OPTIMIZE.estimate(300) { 0 }.secondsLeft)
        assertEquals(5L, Llvm.LINK.estimate(0) { 0 }.secondsLeft)
    }

    @Test
    fun measuredDurationsReplaceDefaultsAndCompletedStagesDropOut() {
        val times = listOf(10L, 600L, 380L, 10L)
        val half = Llvm.OPTIMIZE.estimate(490) { times[it.ordinal] }
        assertEquals(0.5f, half.fraction, 0.001f)
        assertEquals(500L, half.secondsLeft)
        assertEquals(390L, Llvm.ARM64.estimate(0) { times[it.ordinal] }.secondsLeft)
    }

    @Test
    fun slowStagesDoNotShowCompletionOrNegativeTime() {
        var previous = 0f
        for (step in Llvm.entries) {
            val start = step.estimate(0) { 0 }
            val late = step.estimate(10_000) { 0 }
            assertTrue(start.fraction >= previous)
            assertTrue(late.fraction in start.fraction..0.99f)
            assertNull(late.secondsLeft)
            previous = late.fraction
        }
    }
}
