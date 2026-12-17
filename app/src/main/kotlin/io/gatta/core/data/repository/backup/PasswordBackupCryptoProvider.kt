package io.gatta.core.data.repository.backup

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Device-independent authenticated backup encryption using a user-supplied password. */
internal class PasswordBackupCryptoProvider(password: CharArray) : BackupCryptoProvider, AutoCloseable {
    override val id: String = "password-aes256-gcm-v1"
    private val password = password.copyOf()
    private val random = SecureRandom()

    init {
        require(this.password.size >= MIN_PASSWORD_CHARS) { "Backup password is too short" }
    }

    override fun encrypt(input: File, output: File) {
        require(input.isFile && input.canRead()) { "Backup input is unavailable" }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val key = deriveKey(salt, KDF_ITERATIONS)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            updateAAD(HEADER_AAD)
        }
        atomicOutput(output) { temporary ->
            DataOutputStream(BufferedOutputStream(temporary.outputStream())).use { header ->
                header.write(MAGIC)
                header.writeByte(FORMAT_VERSION)
                header.writeInt(KDF_ITERATIONS)
                header.writeByte(salt.size)
                header.writeByte(iv.size)
                header.write(salt)
                header.write(iv)
                CipherOutputStream(header, cipher).use { encrypted ->
                    input.inputStream().buffered().use { source -> source.copyTo(encrypted) }
                }
            }
        }
    }

    override fun decrypt(input: File, output: File) {
        require(input.isFile && input.canRead()) { "Encrypted backup is unavailable" }
        val source = DataInputStream(BufferedInputStream(input.inputStream()))
        source.use { header ->
            val magic = ByteArray(MAGIC.size).also(header::readFully)
            require(magic.contentEquals(MAGIC)) { "Unsupported encrypted backup format" }
            require(header.readUnsignedByte() == FORMAT_VERSION) { "Unsupported encrypted backup version" }
            val iterations = header.readInt()
            require(iterations in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS) { "Invalid backup KDF parameters" }
            val saltSize = header.readUnsignedByte()
            val ivSize = header.readUnsignedByte()
            require(saltSize == SALT_BYTES && ivSize == IV_BYTES) { "Invalid encrypted backup header" }
            val salt = ByteArray(saltSize).also(header::readFully)
            val iv = ByteArray(ivSize).also(header::readFully)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, deriveKey(salt, iterations), GCMParameterSpec(TAG_BITS, iv))
                updateAAD(HEADER_AAD)
            }
            // Authentication completes before the temporary plaintext is atomically published.
            atomicOutput(output) { temporary ->
                CipherInputStream(header, cipher).use { decrypted ->
                    temporary.outputStream().buffered().use { target -> decrypted.copyTo(target) }
                }
            }
        }
    }

    override fun close() {
        password.fill('\u0000')
    }

    private fun deriveKey(salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun atomicOutput(output: File, write: (File) -> Unit) {
        val directory = output.absoluteFile.parentFile ?: error("Backup output has no parent")
        directory.mkdirs()
        val temporary = File(directory, output.name + ".tmp")
        val previous = File(directory, output.name + ".old")
        temporary.delete()
        previous.delete()
        try {
            write(temporary)
            if (output.exists() && !output.renameTo(previous)) error("Cannot stage previous backup output")
            if (!temporary.renameTo(output)) {
                if (previous.exists()) previous.renameTo(output)
                error("Cannot publish backup output")
            }
            previous.delete()
        } catch (failure: Throwable) {
            temporary.delete()
            if (!output.exists() && previous.exists()) previous.renameTo(output)
            throw failure
        }
    }

    private companion object {
        val MAGIC = byteArrayOf(0x43, 0x43, 0x42, 0x45, 0x4E, 0x43, 0x31, 0x00)
        val HEADER_AAD = "gatta-core-backup-encryption-v1".toByteArray(Charsets.UTF_8)
        const val FORMAT_VERSION = 1
        const val MIN_PASSWORD_CHARS = 8
        const val SALT_BYTES = 16
        const val IV_BYTES = 12
        const val KEY_BITS = 256
        const val TAG_BITS = 128
        const val KDF_ITERATIONS = 210_000
        const val MIN_KDF_ITERATIONS = 100_000
        const val MAX_KDF_ITERATIONS = 1_000_000
        const val KDF = "PBKDF2WithHmacSHA256"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
