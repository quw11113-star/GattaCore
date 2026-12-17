package io.gatta.core.data

import android.content.Context
import io.gatta.core.data.repository.AppConfigSnapshotRepository
import io.gatta.core.data.repository.ConfigBlob
import io.gatta.core.data.repository.PrefEntrySnapshot
import io.gatta.core.data.repository.PrefFileSnapshot
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppConfigSnapshotRepositoryTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `prefs round trip keeps every value type and drops stale keys`() {
        val prefs = context.getSharedPreferences("gatta_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("b", true)
            .putInt("i", 42)
            .putLong("l", 900L)
            .putFloat("f", 1.5f)
            .putString("s", "hello")
            .putStringSet("ss", setOf("x", "y"))
            .apply()

        val exported = AppConfigSnapshotRepository.exportPrefs(context)
        // 白名单里每个文件都要有快照，不能因为空就漏
        assertEquals(AppConfigSnapshotRepository.PREF_FILES.size, exported.size)

        // 破坏现场：改值 + 塞一个脏键
        prefs.edit().clear().putString("s", "changed").putString("dirty", "leftover").apply()
        assertTrue(prefs.all.containsKey("dirty"))

        AppConfigSnapshotRepository.restorePrefs(context, exported)

        val restored = context.getSharedPreferences("gatta_prefs", Context.MODE_PRIVATE)
        assertEquals(true, restored.getBoolean("b", false))
        assertEquals(42, restored.getInt("i", 0))
        assertEquals(900L, restored.getLong("l", 0L))
        assertEquals(1.5f, restored.getFloat("f", 0f), 0.0001f)
        assertEquals("hello", restored.getString("s", null))
        assertEquals(setOf("x", "y"), restored.getStringSet("ss", emptySet()))
        assertFalse("重置后脏键必须消失", restored.contains("dirty"))
    }

    @Test
    fun `secret prefs are skipped only when secrets excluded`() {
        context.getSharedPreferences("gatta_mcp_secrets", Context.MODE_PRIVATE)
            .edit().putString("credentials", "TOPSECRET").apply()

        val withoutSecrets = AppConfigSnapshotRepository.exportPrefs(context, includeSecrets = false)
        assertTrue(
            "不含密钥导出不能带 gatta_mcp_secrets",
            withoutSecrets.none { it.name == "gatta_mcp_secrets" },
        )

        val withSecrets = AppConfigSnapshotRepository.exportPrefs(context, includeSecrets = true)
        assertTrue(withSecrets.any { it.name == "gatta_mcp_secrets" })
    }

    @Test
    fun `config file blob round trip`() {
        val file = File(context.filesDir, "probe-rules.json")
        file.parentFile?.mkdirs()
        file.writeText("{\"rule\":1}")

        val exported = AppConfigSnapshotRepository.exportFiles(context)
        assertTrue(exported.any { it.path == "probe-rules.json" })

        file.writeText("corrupted")
        AppConfigSnapshotRepository.restoreFiles(context, exported)

        assertEquals("{\"rule\":1}", file.readText())
    }

    @Test
    fun `datastore blob round trip`() {
        val dir = File(context.filesDir, "datastore")
        dir.mkdirs()
        val settings = File(dir, "gatta_settings.preferences_pb")
        settings.writeBytes(byteArrayOf(1, 2, 3, 4))

        val exported = AppConfigSnapshotRepository.exportDatastore(context)
        assertTrue(exported.any { it.path == "gatta_settings.preferences_pb" })

        settings.writeBytes(byteArrayOf(9, 9, 9))
        AppConfigSnapshotRepository.restoreDatastore(context, exported)

        assertTrue(settings.readBytes().contentEquals(byteArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun `whitelists stay internally consistent`() {
        assertTrue(AppConfigSnapshotRepository.SECRET_PREF_FILES.all { it in AppConfigSnapshotRepository.PREF_FILES })
        assertTrue(AppConfigSnapshotRepository.SECRET_DATASTORE_FILES.all { it in AppConfigSnapshotRepository.DATASTORE_FILES })
        assertEquals(18, AppConfigSnapshotRepository.PREF_FILES.size)
        assertEquals(3, AppConfigSnapshotRepository.DATASTORE_FILES.size)
        assertEquals(5, AppConfigSnapshotRepository.CONFIG_FILES.size)
    }

    @Test
    fun `document fields survive json round trip`() {
        val snapshot = listOf(
            PrefFileSnapshot(
                name = "gatta_prefs",
                entries = listOf(
                    PrefEntrySnapshot("b", "boolean", "true"),
                    PrefEntrySnapshot("ss", "stringSet", "[\"x\",\"y\"]"),
                ),
            ),
        )
        val encoded = json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(PrefFileSnapshot.serializer()),
            snapshot,
        )
        val decoded = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(PrefFileSnapshot.serializer()),
            encoded,
        )
        assertEquals(snapshot, decoded)

        val blob = ConfigBlob("gatta_settings.preferences_pb", "AQIDBA==")
        val blobJson = json.encodeToString(ConfigBlob.serializer(), blob)
        assertEquals(blob, json.decodeFromString(ConfigBlob.serializer(), blobJson))
    }
}
