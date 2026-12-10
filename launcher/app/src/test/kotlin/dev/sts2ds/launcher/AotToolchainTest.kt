package dev.sts2ds.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AotToolchainTest {
    @Test
    fun packedLibraryMapsToSoname() {
        assertEquals("libc++.so.1", AotToolchain.sonameOf("libaotlib-libc++.so.1.so"))
        assertEquals("libbfd-2.43.1.so", AotToolchain.sonameOf("libaotlib-libbfd-2.43.1.so.so"))
    }

    @Test
    fun toolsAndOtherLibrariesAreNotLinked() {
        assertNull(AotToolchain.sonameOf("libaotcross.so"))
        assertNull(AotToolchain.sonameOf("libmonosgen-2.0.so"))
        assertNull(AotToolchain.sonameOf("libaotlib-.so"))
    }
}
