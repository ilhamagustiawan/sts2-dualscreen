package dev.sts2ds.launcher

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Arm64ImageTest {
    private val pe = 0x80
    private val section = pe + 264
    private val raw = 0x200

    /** The headers of an x64 IL DLL, its CLI header at the start of one section. */
    private fun image(change: (ByteBuffer) -> Unit = {}): ByteArray {
        val bytes = ByteArray(0x400)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0, 0x5a4d).putInt(60, pe)
        b.putInt(pe, 0x4550).putShort(pe + 4, 0x8664.toShort()).putShort(pe + 6, 1)
        b.putShort(pe + 20, 240).putShort(pe + 22, 0x2022).putShort(pe + 24, 0x20b)
        b.putInt(pe + 132, 16).putInt(pe + 248, 0x2000).putInt(pe + 252, 72)
        b.putInt(section + 12, 0x2000).putInt(section + 16, 0x100).putInt(section + 20, raw)
        b.putInt(raw, 72).putInt(raw + 16, 1)
        change(b)
        return bytes
    }

    private fun assertUntouched(image: ByteArray) {
        val before = image.copyOf()
        assertFalse(Arm64Image.adapt(image))
        assertArrayEquals(before, image)
    }

    @Test
    fun onlyTheMachineFieldChanges() {
        val image = image()
        assertTrue(Arm64Image.adapt(image))
        assertArrayEquals(image { it.putShort(pe + 4, 0xaa64.toShort()) }, image)
    }

    @Test
    fun signedOrNativeImagesAreLeftAlone() {
        assertUntouched(image { it.putInt(pe + 40, 0x1000) })   // native entry point
        assertUntouched(image { it.putInt(pe + 168, 0x300) })   // Authenticode
        assertUntouched(image { it.putInt(raw + 16, 0) })       // mixed-mode code
        assertUntouched(image { it.putInt(raw + 36, 128) })     // strong name
        assertUntouched(image { it.putInt(raw + 64, 0x2100) })  // precompiled code
    }

    @Test
    fun otherFilesAreLeftAlone() {
        assertUntouched(ByteArray(0))
        assertUntouched(ByteArray(0x400))
        assertUntouched(image { it.putShort(pe + 4, 0xaa64.toShort()) })
        assertUntouched(image { it.putInt(60, Int.MAX_VALUE) })
        assertUntouched(image { it.putInt(pe + 248, 0x9000) })
        assertUntouched(image().copyOf(pe + 100))
    }
}
