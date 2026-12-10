package dev.sts2ds.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadRateTest {

    private val mb = 1L shl 20

    @Test
    fun unknownUntilTwoSeconds() {
        val rate = DownloadRate()
        rate.add(0, 0, 0f)
        rate.add(1_000, 10 * mb, 0.1f)
        assertEquals(0L, rate.bytesPerSec)
        assertEquals(-1L, rate.secondsLeft)
    }

    @Test
    fun steadySpeedAndTimeLeft() {
        // 10 MB and 1% a second: 90 s left at 10%.
        val rate = DownloadRate()
        for (s in 0..10) {
            rate.add(s * 1_000L, s * 10 * mb, s * 0.01f)
        }
        assertEquals(10 * mb, rate.bytesPerSec)
        assertEquals(90L, rate.secondsLeft)
    }

    @Test
    fun followsTheLastTenSeconds() {
        // 20 s at 1 MB/s, then 10 s at 5 MB/s: only the fast part counts.
        val rate = DownloadRate()
        var bytes = 0L
        for (s in 0..30) {
            rate.add(s * 1_000L, bytes, s / 100f)
            bytes += if (s < 20) mb else 5 * mb
        }
        assertEquals(5 * mb, rate.bytesPerSec)
    }

    @Test
    fun stalledHasNoTimeLeft() {
        val rate = DownloadRate()
        rate.add(0, 10 * mb, 0.5f)
        rate.add(5_000, 10 * mb, 0.5f)
        assertEquals(0L, rate.bytesPerSec)
        assertEquals(-1L, rate.secondsLeft)
    }

    @Test
    fun durations() {
        assertEquals("45 s", formatDuration(45))
        assertEquals("3 min", formatDuration(200))
        assertEquals("2 h", formatDuration(7_200))
        assertEquals("1 h 5 min", formatDuration(3_900))
    }

    @Test
    fun summary() {
        assertEquals("42.0% · 1.00 GB", downloadSummary(0.42f, 1L shl 30, 0, -1))
        assertEquals("42.0% · 1.00 GB · 18 MB/s · 3 min left", downloadSummary(0.42f, 1L shl 30, 18 * mb, 180))
        assertEquals("1.00 GB · 18 MB/s", downloadDetail(1L shl 30, 18 * mb, -1))
    }
}
