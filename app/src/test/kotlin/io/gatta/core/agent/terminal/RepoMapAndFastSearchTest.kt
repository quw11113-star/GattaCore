package io.gatta.core.agent.terminal

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepoMapAndFastSearchTest {

    @Test
    fun `repo_map indexes top-level symbols and skips build and hidden directories`() {
        val root = Files.createTempDirectory("gatta-repo-map-test").toFile()
        try {
            File(root, "src/core").mkdirs()
            File(root, "src/core/Engine.kt").writeText(
                """
                package demo.core
                internal class RefactorEngine {
                    suspend fun runWave() {}
                }
                interface WaveHook
                """.trimIndent(),
            )
            File(root, "src/web").mkdirs()
            File(root, "src/web/app.ts").writeText(
                """
                export interface UserProfile { id: string }
                export async function loadProfile() {}
                """.trimIndent(),
            )
            // 应被跳过的构建产物和隐藏目录
            File(root, "build/generated").mkdirs()
            File(root, "build/generated/Noise.kt").writeText("class ShouldNotAppear")
            File(root, ".git").mkdirs()
            File(root, ".git/Config.kt").writeText("class HiddenNoise")

            val backend = LocalFileToolBackend(root)
            val raw = FileToolDispatcher.execute(
                backend,
                "repo_map",
                JSONObject().put("path", ".").put("max_files", 50).put("max_depth", 6),
            )
            val json = JSONObject(raw)
            assertTrue(json.getBoolean("ok"))
            assertEquals("repo_map", json.getString("tool"))
            assertEquals(2, json.getInt("files_indexed"))
            val map = json.getString("map")
            assertTrue(map.contains("src/core/Engine.kt"))
            assertTrue(map.contains("class RefactorEngine"))
            assertTrue(map.contains("interface WaveHook"))
            assertTrue(map.contains("src/web/app.ts"))
            assertTrue(map.contains("interface UserProfile"))
            assertFalse(map.contains("ShouldNotAppear"))
            assertFalse(map.contains("HiddenNoise"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `fastGrep finds matches via native engine or cleanly falls back to Kotlin scanner`() {
        val root = Files.createTempDirectory("gatta-fast-grep-test").toFile()
        try {
            File(root, "pkg").mkdirs()
            File(root, "pkg/Alpha.kt").writeText("val marker = \"NEEDLE_VALUE\"\n")
            File(root, "pkg/Beta.kt").writeText("val other = 123\n")

            val backend = LocalFileToolBackend(root)
            val raw = FileToolDispatcher.execute(
                backend,
                "grep_files",
                JSONObject()
                    .put("path", ".")
                    .put("query", "NEEDLE_VALUE")
                    .put("fast", true),
            )
            val json = JSONObject(raw)
            assertTrue(json.getBoolean("ok"))
            assertEquals(1, json.getInt("count"))
            val match = json.getJSONArray("matches").getJSONObject(0)
            assertEquals("pkg/Alpha.kt", match.getString("relative_path"))
            assertEquals(1L, match.getLong("line"))
            assertTrue(match.getString("text").contains("NEEDLE_VALUE"))
        } finally {
            root.deleteRecursively()
        }
    }
}
