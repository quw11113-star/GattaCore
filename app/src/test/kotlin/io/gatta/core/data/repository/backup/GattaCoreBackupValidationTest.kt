package io.gatta.core.data.repository.backup

import android.app.Application
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GattaCoreBackupValidationTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    @Test
    fun `empty backup gives actionable error`() {
        var message: String? = null
        try {
            runBlocking {
                GattaCoreBackupRepository.inspect(context, ByteArrayInputStream(byteArrayOf()))
            }
        } catch (failure: GattaCoreBackupException) {
            message = failure.message
        }
        assertEquals("备份文件为空，请重新导出", message)
    }

    @Test
    fun `unknown optional section is validated then safely skipped`() = runBlocking {
        val data = "future".toByteArray()
        val section = BackupSectionManifest(
            id = "future.optional",
            schemaVersion = 1,
            required = false,
            sensitive = false,
            files = listOf(BackupFileManifest("future.optional/data.txt", data.size.toLong(), sha256(data))),
        )
        val plan = GattaCoreBackupRepository.inspect(context, archive(listOf(section), mapOf(section.files.single().path to data)))
        assertTrue(plan.canCommit)
        assertEquals(ImportDisposition.SKIP, plan.items.single().disposition)
    }

    @Test
    fun `hash mismatch is rejected even for an unknown optional section`() {
        val data = "tampered".toByteArray()
        val section = BackupSectionManifest(
            id = "future.optional",
            schemaVersion = 1,
            required = false,
            sensitive = false,
            files = listOf(BackupFileManifest("future.optional/data.txt", data.size.toLong(), "0".repeat(64))),
        )
        assertFails {
            runBlocking {
                GattaCoreBackupRepository.inspect(context, archive(listOf(section), mapOf(section.files.single().path to data)))
            }
        }
    }

    @Test
    fun `payload not declared by manifest is rejected`() {
        assertFails {
            runBlocking {
                GattaCoreBackupRepository.inspect(
                    context,
                    archive(emptyList(), mapOf("unexpected/data.txt" to "x".toByteArray())),
                )
            }
        }
    }


    @Test
    fun `duplicate manifest paths are rejected`() {
        val data = "same".toByteArray()
        val path = "future.optional/data.txt"
        val sectionA = BackupSectionManifest(
            id = "future.a",
            schemaVersion = 1,
            required = false,
            sensitive = false,
            files = listOf(BackupFileManifest(path, data.size.toLong(), sha256(data))),
        )
        val sectionB = BackupSectionManifest(
            id = "future.b",
            schemaVersion = 1,
            required = false,
            sensitive = false,
            files = listOf(BackupFileManifest(path, data.size.toLong(), sha256(data))),
        )
        assertFails {
            runBlocking {
                GattaCoreBackupRepository.inspect(context, archive(listOf(sectionA, sectionB), mapOf(path to data)))
            }
        }
    }

    @Test
    fun `bounded input rejects an entry after its byte limit`() {
        val input = CountingLimitedInput(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)), 3, longArrayOf(0))
        assertFails { input.readBytes() }
    }

    @Test
    fun `zip traversal entry is rejected before extraction`() {
        val bytes = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("../escape"))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }.toByteArray()
        assertFails {
            runBlocking { GattaCoreBackupRepository.inspect(context, ByteArrayInputStream(bytes)) }
        }
    }

    private fun archive(
        sections: List<BackupSectionManifest>,
        payloads: Map<String, ByteArray>,
    ): ByteArrayInputStream {
        val manifest = BackupManifest(
            coreApi = 1,
            appVersion = "test",
            createdAt = 1L,
            mode = BackupMode.FULL,
            sections = sections,
        )
        val bytes = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(json.encodeToString(BackupManifest.serializer(), manifest).toByteArray())
                zip.closeEntry()
                payloads.forEach { (path, data) ->
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        return ByteArrayInputStream(bytes)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun assertFails(block: () -> Unit) {
        var failed = false
        try { block() } catch (_: IllegalArgumentException) { failed = true }
        assertTrue("operation must be rejected", failed)
    }
}
