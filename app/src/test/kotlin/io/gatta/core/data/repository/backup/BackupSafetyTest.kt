package io.gatta.core.data.repository.backup

import android.content.Context
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSafetyTest {
    @Test
    fun `safe paths accept nested files and reject traversal or control characters`() {
        assertEquals("section/sub/file.json", BackupFiles.requireSafeRelativePath("section/sub/file.json"))
        listOf(
            "../secret",
            "section/../secret",
            "/absolute",
            "C:drive/file",
            "section\\file",
            "section\u0000file",
            "section\nfile",
            "section//file",
        ).forEach { path ->
            assertFails { BackupFiles.requireSafeRelativePath(path) }
        }
    }

    @Test
    fun `registry orders dependencies deterministically and rejects cycles`() {
        val registry = BackupSectionRegistry()
        assertTrue(registry.register(FakeSection("z.child", setOf("a.parent"))))
        assertTrue(registry.register(FakeSection("a.parent")))
        assertFalse(registry.register(FakeSection("a.parent")))
        assertEquals(listOf("a.parent", "z.child"), registry.ordered().map { it.id })

        val cyclic = BackupSectionRegistry()
        cyclic.register(FakeSection("a", setOf("b")))
        cyclic.register(FakeSection("b", setOf("a")))
        assertFails { cyclic.ordered() }
    }

    @Test
    fun `unknown optional sections may be skipped while required ones block import`() {
        val safe = ImportPlan(
            legacy = false,
            items = listOf(
                ImportPlanItem("known", ImportDisposition.RESTORE, "ok"),
                ImportPlanItem("future.optional", ImportDisposition.SKIP, "unknown optional"),
                ImportPlanItem("provider.metadata", ImportDisposition.RELOGIN_REQUIRED, "login"),
            ),
        )
        assertTrue(safe.canCommit)
        assertFalse(
            safe.copy(items = safe.items + ImportPlanItem("future.required", ImportDisposition.INCOMPATIBLE, "unknown required")).canCommit,
        )
        assertFalse(
            safe.copy(items = safe.items + ImportPlanItem("unsafe", ImportDisposition.CONFLICT, "conflict")).canCommit,
        )
    }

    private fun assertFails(block: () -> Unit) {
        var failed = false
        try { block() } catch (_: IllegalArgumentException) { failed = true }
        assertTrue(failed)
    }

    private class FakeSection(
        override val id: String,
        override val dependencies: Set<String> = emptySet(),
    ) : BackupSectionProvider {
        override val schemaVersion = 1
        override suspend fun estimateBytes(context: Context) = 0L
        override suspend fun export(export: BackupExportContext, targetDirectory: File) = Unit
        override suspend fun validate(context: Context, sourceDirectory: File, manifest: BackupSectionManifest) = Unit
        override suspend fun prepareImport(
            context: Context,
            sourceDirectory: File,
            manifest: BackupSectionManifest,
        ): PreparedBackupSection = error("not used")
    }
}
