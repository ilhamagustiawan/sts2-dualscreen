package dev.sts2ds.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MonoGcTest {
    @Test
    fun parallelCollectorNeedsFourCores() {
        assertEquals("major=marksweep-conc-par,minor=simple-par", MonoGc.params(cores = 4, enabled = true, current = null))
        assertNull(MonoGc.params(cores = 3, enabled = true, current = null))
    }

    @Test
    fun valuesFromElsewhereAreKept() {
        val custom = "nursery-size=64m"
        assertEquals(custom, MonoGc.params(cores = 8, enabled = true, current = custom))
        assertEquals(custom, MonoGc.params(cores = 8, enabled = false, current = custom))
    }

    @Test
    fun turningItOffDropsOurOwnValue() {
        val ours = MonoGc.params(cores = 8, enabled = true, current = null)
        assertNull(MonoGc.params(cores = 8, enabled = false, current = ours))
    }
}
