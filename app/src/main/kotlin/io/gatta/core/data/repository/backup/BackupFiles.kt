package io.gatta.core.data.repository.backup

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.security.MessageDigest

internal object BackupFiles {
    fun requireSafeRelativePath(path: String): String {
        require(path.isNotBlank() && path.length <= BackupLimits.MAX_PATH_LENGTH)
        require(!path.startsWith('/') && !path.startsWith('\\'))
        require(!path.contains('\\'))
        require(path.none { it == '\u0000' || it.code < 32 })
        val parts = path.split('/')
        require(parts.none { it.isBlank() || it == "." || it == ".." })
        require(!parts.first().contains(':'))
        return parts.joinToString("/")
    }

    fun resolveInside(root: File, relative: String): File {
        val safe = requireSafeRelativePath(relative)
        val canonicalRoot = root.canonicalFile
        val candidate = File(canonicalRoot, safe).canonicalFile
        require(candidate.path.startsWith(canonicalRoot.path + File.separator)) { "Path escapes backup root" }
        return candidate
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun copyBounded(source: File, target: File, maxBytes: Long = BackupLimits.MAX_ENTRY_BYTES): Long {
        require(source.isFile && !java.nio.file.Files.isSymbolicLink(source.toPath()))
        target.parentFile?.mkdirs()
        var total = 0L
        FileInputStream(source).use { input ->
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= maxBytes) { "Backup entry exceeds size limit" }
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
        }
        return total
    }

    fun deleteQuietly(file: File) { if (file.exists()) file.deleteRecursively() }
}

internal class CountingLimitedInput(
    input: java.io.InputStream,
    private val perEntryLimit: Long,
    private val totalCounter: LongArray,
) : FilterInputStream(input) {
    private var entryBytes = 0L
    override fun read(): Int = super.read().also { if (it >= 0) count(1) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        super.read(buffer, offset, length).also { if (it > 0) count(it.toLong()) }
    private fun count(value: Long) {
        entryBytes += value
        totalCounter[0] += value
        require(entryBytes <= perEntryLimit) { "ZIP entry exceeds size limit" }
        require(totalCounter[0] <= BackupLimits.MAX_TOTAL_BYTES) { "Backup exceeds total size limit" }
    }
}
