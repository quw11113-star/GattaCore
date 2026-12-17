package io.gatta.core.gift.war

import android.content.Context
import java.io.File

/**
 * 对局断点的存取。
 *
 * 为什么单独一个存储，而不是塞进 [WarRecordStore]：
 * 记录的语义是「打完的一局」，落盘一次就归档；
 * 断点的语义是「正在打的一局」，每一步都要覆盖写一次。
 * 两种写入频率差了两个数量级，混在一个目录里会让清理逻辑变得含糊。
 *
 * 文件名为 `checkpoint-<recordId>.json`。一局只保留一份断点，
 * 用 [clear] 在对局结束时删掉——留着只会在下次启动时被误当成未完成的局。
 */
internal object WarCheckpointStore {

    private const val DIR = "war-checkpoints"

    /**
     * 最多保留几个断点。
     *
     * 正常情况下同时只有一个（一局只开一局），
     * 但玩家可能在别处又开一局就退出，旧的断点就成了孤儿。
     * 留 3 个足够兜底，再多就是垃圾。
     */
    private const val MAX_CHECKPOINTS = 3

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR).apply { if (!exists()) mkdirs() }

    private fun fileOf(context: Context, recordId: String): File =
        File(dir(context), "checkpoint-$recordId.json")

    /**
     * 写入一份断点。
     *
     * 与记录落盘同样的处理顺序：先写临时文件，再原子替换。
     * 断点每步都会重写，被杀进程的概率比记录高得多，
     * 所以这一步不能走「直接覆盖」。
     */
    fun save(context: Context, checkpoint: WarCheckpoint) {
        runCatching {
            val target = fileOf(context, checkpoint.recordId)
            val temp = File(target.parentFile, "${target.name}.tmp")
            temp.writeText(checkpoint.toJson().toString(), Charsets.UTF_8)
            runCatching {
                java.nio.file.Files.move(
                    temp.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            }.onFailure {
                java.nio.file.Files.move(
                    temp.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }
            trim(context)
        }.onFailure {
            io.gatta.core.core.AndroidAgentLogger.warn("war checkpoint save failed: ${it.message}")
        }
    }

    fun load(context: Context, recordId: String): WarCheckpoint? = runCatching {
        fileOf(context, recordId).takeIf { it.exists() }?.let { parse(it) }
    }.getOrNull()

    /**
     * 最近一份断点。
     *
     * 按文件修改时间取最新，而不是按 [WarCheckpoint.step]：
     * 玩家可能同时留下两局的断点，步号小的那局并不代表更早放弃。
     */
    fun latest(context: Context): WarCheckpoint? = runCatching {
        dir(context).listFiles { f -> f.isFile && f.name.startsWith("checkpoint-") && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.firstNotNullOfOrNull { parse(it) }
    }.getOrNull()

    fun clear(context: Context, recordId: String) {
        runCatching { fileOf(context, recordId).delete() }
    }

    fun clearAll(context: Context) {
        runCatching { dir(context).listFiles()?.forEach { it.delete() } }
    }

    private fun parse(file: File): WarCheckpoint? = runCatching {
        WarCheckpoint.from(org.json.JSONObject(file.readText(Charsets.UTF_8)))
    }.getOrNull()

    /** 超出上限时从最旧的开始删。 */
    private fun trim(context: Context) {
        runCatching {
            val files = dir(context)
                .listFiles { f -> f.isFile && f.name.endsWith(".json") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            files.drop(MAX_CHECKPOINTS).forEach { it.delete() }
        }
    }
}
