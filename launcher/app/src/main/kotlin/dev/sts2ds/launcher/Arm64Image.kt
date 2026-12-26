// Arm64Image — CoreCLR on ARM64 refuses a DLL marked x64, even one that is all
// IL, as the game's sts2.dll and Steamworks.NET.dll are. This changes that
// mark on a copy; Mono never checks it.
//
// Ported from Sts2MobileLauncher's CoreClrGameImage (MIT), with its checks:
// anything signed or holding native code is left alone.

package dev.sts2ds.launcher

import java.nio.ByteBuffer
import java.nio.ByteOrder

object Arm64Image {
    private const val DOS_MAGIC: Short = 0x5a4d
    private const val PE_OFFSET = 60
    private const val PE_MAGIC = 0x4550
    private const val MACHINE_AMD64 = 0x8664.toShort()
    private const val MACHINE_ARM64 = 0xaa64.toShort()
    private const val FLAG_DLL = 0x2000
    private const val PE32_PLUS: Short = 0x20b
    private const val OPTIONAL_HEADER_SIZE: Short = 240
    private const val DIRECTORY_COUNT = 16
    private const val SECTION_SIZE = 40
    private const val MAX_SECTIONS = 96
    private const val CLI_HEADER_SIZE = 72
    private const val CLI_IL_ONLY = 1

    // Offsets from the PE signature.
    private const val MACHINE = 4
    private const val SECTION_COUNT = 6
    private const val OPTIONAL_SIZE = 20
    private const val CHARACTERISTICS = 22
    private const val OPTIONAL_MAGIC = 24
    private const val ENTRY_POINT = 40
    private const val DIRECTORIES = 132
    private const val CERTIFICATE = 168
    private const val CLI_ADDRESS = 248
    private const val CLI_SIZE = 252
    private const val SECTIONS = 264

    // Offsets in a section header.
    private const val SECTION_ADDRESS = 12
    private const val SECTION_RAW_SIZE = 16
    private const val SECTION_RAW_OFFSET = 20

    // Offsets in the CLI header.
    private const val CLI_FLAGS = 16
    private const val CLI_ENTRY_POINT = 20
    private const val CLI_STRONG_NAME = 32
    private const val CLI_NATIVE_HEADER = 64

    /** Marks [image] ARM64 in place; false, and unchanged, when it is not a plain x64 IL DLL. */
    fun adapt(image: ByteArray): Boolean {
        val b = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN)
        if (image.size < PE_OFFSET + 4 || b.getShort(0) != DOS_MAGIC) {
            return false
        }
        val pe = b.getInt(PE_OFFSET)
        if (pe <= PE_OFFSET || pe > image.size - SECTIONS || !isPlainDll(b, pe)) {
            return false
        }
        val cli = cliHeader(b, pe) ?: return false
        if (!isPlainIl(b, cli)) {
            return false
        }
        b.putShort(pe + MACHINE, MACHINE_ARM64)
        return true
    }

    private fun isPlainDll(b: ByteBuffer, pe: Int): Boolean =
        b.getInt(pe) == PE_MAGIC &&
            b.getShort(pe + MACHINE) == MACHINE_AMD64 &&
            b.getShort(pe + OPTIONAL_SIZE) == OPTIONAL_HEADER_SIZE &&
            b.getShort(pe + CHARACTERISTICS).toInt() and FLAG_DLL != 0 &&
            b.getShort(pe + OPTIONAL_MAGIC) == PE32_PLUS &&
            b.getInt(pe + ENTRY_POINT) == 0 &&
            b.getInt(pe + DIRECTORIES) == DIRECTORY_COUNT &&
            b.getLong(pe + CERTIFICATE) == 0L &&
            b.getInt(pe + CLI_SIZE) >= CLI_HEADER_SIZE

    /** The CLI header's place in the file: its address, through the section holding it. */
    private fun cliHeader(b: ByteBuffer, pe: Int): Int? {
        val address = unsigned(b, pe + CLI_ADDRESS)
        val count = b.getShort(pe + SECTION_COUNT).toInt() and 0xffff
        if (count > MAX_SECTIONS || pe + SECTIONS + count * SECTION_SIZE > b.capacity()) {
            return null
        }
        for (i in 0 until count) {
            val section = pe + SECTIONS + i * SECTION_SIZE
            val delta = address - unsigned(b, section + SECTION_ADDRESS)
            if (delta < 0 || delta + CLI_HEADER_SIZE > unsigned(b, section + SECTION_RAW_SIZE)) {
                continue
            }
            val offset = unsigned(b, section + SECTION_RAW_OFFSET) + delta
            return if (offset + CLI_HEADER_SIZE <= b.capacity()) offset.toInt() else null
        }
        return null
    }

    private fun isPlainIl(b: ByteBuffer, cli: Int): Boolean =
        b.getInt(cli) == CLI_HEADER_SIZE &&
            b.getInt(cli + CLI_FLAGS) == CLI_IL_ONLY &&
            b.getInt(cli + CLI_ENTRY_POINT) == 0 &&
            b.getLong(cli + CLI_STRONG_NAME) == 0L &&
            b.getLong(cli + CLI_NATIVE_HEADER) == 0L

    private fun unsigned(b: ByteBuffer, at: Int): Long = b.getInt(at).toLong() and 0xffffffffL
}
