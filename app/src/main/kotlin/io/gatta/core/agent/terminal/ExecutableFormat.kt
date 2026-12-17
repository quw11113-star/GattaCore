package io.gatta.core.agent.terminal

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal enum class ExecutableFormat { STATIC_ELF, ANDROID_BIONIC, GLIBC, OTHER_DYNAMIC, INVALID }

/** Reads ELF64 program headers without spawning readelf/file. */
internal object ExecutableFormatProbe {
    private const val PT_INTERP = 3L
    private const val MAX_PROGRAM_HEADERS = 4096
    private const val MAX_INTERPRETER_BYTES = 4096

    fun detect(file: File): ExecutableFormat = runCatching {
        RandomAccessFile(file, "r").use { input ->
            require(input.length() >= 64)
            val header = ByteArray(64)
            input.readFully(header)
            require(header[0] == 0x7f.toByte() && header[1] == 'E'.code.toByte() &&
                header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte())
            require(header[4].toInt() == 2 && header[5].toInt() == 1) // ELF64, little endian
            val h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            require(h.getShort(18).toInt() == 183) // AArch64
            val phoff = h.getLong(32)
            val entsize = h.getShort(54).toInt() and 0xffff
            val count = h.getShort(56).toInt() and 0xffff
            require(phoff >= 0 && entsize >= 56 && count <= MAX_PROGRAM_HEADERS)
            for (i in 0 until count) {
                val offset = phoff + i.toLong() * entsize
                require(offset >= 0 && offset + 56 <= input.length())
                input.seek(offset)
                val ph = ByteArray(56)
                input.readFully(ph)
                val p = ByteBuffer.wrap(ph).order(ByteOrder.LITTLE_ENDIAN)
                if (p.getInt(0).toLong() and 0xffffffffL != PT_INTERP) continue
                val fileOffset = p.getLong(8)
                val size = p.getLong(32)
                require(fileOffset >= 0 && size in 1..MAX_INTERPRETER_BYTES.toLong() && fileOffset + size <= input.length())
                val raw = ByteArray(size.toInt())
                input.seek(fileOffset)
                input.readFully(raw)
                val interpreter = raw.toString(Charsets.UTF_8).trimEnd('\u0000')
                return@use when {
                    interpreter == "/system/bin/linker64" -> ExecutableFormat.ANDROID_BIONIC
                    interpreter.contains("ld-linux") || interpreter.contains("ld-2.") -> ExecutableFormat.GLIBC
                    else -> ExecutableFormat.OTHER_DYNAMIC
                }
            }
            ExecutableFormat.STATIC_ELF
        }
    }.getOrDefault(ExecutableFormat.INVALID)
}
