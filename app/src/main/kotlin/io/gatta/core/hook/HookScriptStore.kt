package io.gatta.core.hook

import android.content.Context
import io.gatta.core.core.AndroidAgentLogger
import java.io.File

/**
 * 脚本的落盘位置与读写。
 *
 * 用普通 JSON 文件而不是 SharedPreferences：脚本是要能整份导出、贴给别人、
 * 再用编辑器改的，塞进键值对里既看不清也不好备份。
 *
 * 写入走「临时文件 + rename」：写到一半被杀，坏的是临时文件，原脚本还在。
 */
internal object HookScriptStore {

    private const val FILE_NAME = "hook-scripts.json"

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun list(context: Context): List<HookScript> {
        val target = file(context)
        if (!target.exists()) {
            val seeded = seed()
            save(context, seeded)
            return seeded
        }
        val raw = runCatching { target.readText() }.getOrNull() ?: return emptyList()
        return HookScriptCodec.decodeList(raw) ?: emptyList()
    }

    fun save(context: Context, scripts: List<HookScript>): Boolean = runCatching {
        val target = file(context)
        val temporary = File(target.parentFile, "$FILE_NAME.tmp")
        temporary.writeText(HookScriptCodec.encodeList(scripts))
        if (!temporary.renameTo(target)) {
            target.writeText(temporary.readText())
            temporary.delete()
        }
        true
    }.onFailure {
        AndroidAgentLogger.warn("hook scripts save failed: ${it.javaClass.simpleName}")
    }.getOrDefault(false)

    fun setEnabled(context: Context, id: String, enabled: Boolean): Boolean {
        val scripts = list(context).map { if (it.id == id) it.copy(enabled = enabled) else it }
        return save(context, scripts)
    }

    /**
     * 出厂示例：全部默认关闭。
     *
     * 宁可让你先看见形状、自己决定开不开，也不要在你不知情的时候改你的参数。
     */
    fun seed(): List<HookScript> = listOf(
        HookScript(
            id = "seed-guard-rm",
            name = "拦截删除根目录的终端命令",
            description = "条件：工具是 terminal，且 command 里出现 rm -rf /。命中即阻断，不执行。",
            point = HookPoint.TOOL_ARGUMENTS,
            enabled = false,
            priority = 10,
            conditions = listOf(
                HookCondition("name", HookOperator.EQUALS, "terminal"),
                HookCondition("arguments.command", HookOperator.CONTAINS, "rm -rf /"),
            ),
            actions = listOf(
                HookAction(HookActionType.BLOCK, note = "这条命令被 hook 脚本拦下了，先确认再说"),
            ),
        ),
        HookScript(
            id = "seed-tag",
            name = "给终端调用打标记",
            description = "演示 append：在参数里加一个 note 字段，用来确认脚本真的跑了。",
            point = HookPoint.TOOL_ARGUMENTS,
            enabled = false,
            priority = 100,
            conditions = listOf(HookCondition("name", HookOperator.EQUALS, "terminal")),
            actions = listOf(
                HookAction(HookActionType.APPEND, path = "note", value = "gatta-hook"),
            ),
        ),
    )
}
