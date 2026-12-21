package io.gatta.core.agent.refactor

import io.gatta.core.agent.model.PinnedWorkingState
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONObject

/**
 * 异步重型重构任务的崩溃安全持久化存储。
 *
 * 每次状态跃迁通过临时文件 + 原子替换落盘，确保进程被杀、切后台或断网重启后，
 * 都能从最近一个已完成波次无缝续跑，不丢蓝图与工作记忆。
 */
internal class RefactorStateStore(
    private val stateDir: File,
) {
    internal data class PersistedRefactorState(
        val blueprint: RefactorBlueprint,
        val pinnedState: PinnedWorkingState,
        val updatedAtMs: Long,
    )

    fun save(
        blueprint: RefactorBlueprint,
        pinnedState: PinnedWorkingState,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        stateDir.mkdirs()
        val payload = JSONObject()
            .put("version", 1)
            .put("updated_at_ms", nowMs)
            .put("blueprint", blueprint.toJson())
            .put("pinned_state", pinnedState.toJson())
            .toString(2)
        val target = fileFor(blueprint.taskId)
        val tmp = File(stateDir, "${target.name}.tmp")
        tmp.writeText(payload, Charsets.UTF_8)
        runCatching {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun load(taskId: String): PersistedRefactorState? {
        val target = fileFor(taskId)
        if (!target.isFile) return null
        return runCatching {
            val root = JSONObject(target.readText(Charsets.UTF_8))
            val blueprint = RefactorBlueprint.fromJson(root.getJSONObject("blueprint"))
            val pinned = root.optJSONObject("pinned_state")?.let(PinnedWorkingState::fromJson) ?: PinnedWorkingState(blueprint.goal)
            PersistedRefactorState(
                blueprint = blueprint,
                pinnedState = pinned,
                updatedAtMs = root.optLong("updated_at_ms", 0L),
            )
        }.getOrNull()
    }

    fun listTaskIds(): List<String> {
        if (!stateDir.isDirectory) return emptyList()
        return stateDir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.map { it.name.removeSuffix(".json") }
            ?.sorted()
            ?.toList()
            ?: emptyList()
    }

    fun delete(taskId: String): Boolean = fileFor(taskId).delete()

    private fun fileFor(taskId: String): File {
        val safe = taskId.trim().lowercase().replace(Regex("[^a-z0-9._-]"), "-").take(64).ifEmpty { "task" }
        return File(stateDir, "$safe.json")
    }
}
