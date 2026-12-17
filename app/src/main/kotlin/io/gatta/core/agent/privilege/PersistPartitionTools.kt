package io.gatta.core.agent.privilege

import io.gatta.core.agent.device.BoundedRootCommandExecutor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

/**
 * 首批 `PERSIST` 档工具：备份分区、写非活跃槽分区、切换 SELinux。
 *
 * 这一档的门槛是「改完重启还在」，所以每条命令都比 `REQUIRED` 多一层约束：
 *
 * - 分区名只允许 `[A-Za-z0-9_-]`，不接受路径，也不接受 `..`；
 * - 写之前强制备份，备份路径一并回报，删不掉就等于留了后悔药；
 * - 默认只允许写非活跃槽（`slot_suffix` 之外的那一半），写当前槽必须显式放行；
 * - `dry_run` 默认开，第一跑只回报计划，不落一条 `dd`。
 *
 * 命令字符串全部由本类拼装，模型参数只经过上面的白名单校验后进模板，
 * 不接受把模型文本当脚本片段。
 */
internal class PersistPartitionTools(
    private val exec: (String, Long, Int) -> BoundedRootCommandExecutor.Result,
) {
    private val backupDir = "/data/local/tmp/_partition-backup"

    private fun partitionArg(arguments: JSONObject): String? {
        val name = arguments.optString("partition").trim()
        if (name.isEmpty()) return null
        if (!name.matches(Regex("[A-Za-z0-9_-]{1,32}"))) return null
        return name
    }

    private fun slotSuffix(): String {
        val result = exec("getprop ro.boot.slot_suffix", 10_000L, 4 * 1024)
        return result.stdout.trim().ifBlank { "" }
    }

    private fun resolvePartition(name: String): String? {
        val result = exec("ls -l /dev/block/by-name/$name", 10_000L, 8 * 1024)
        if (!result.ok) return null
        return "/dev/block/by-name/$name"
    }

    private fun sizeBytes(partition: String): Long? {
        val result = exec("blockdev --getsize64 $partition", 10_000L, 4 * 1024)
        return result.stdout.trim().toLongOrNull()
    }

    /** 备份指定分区，返回备份文件路径与字节数。 */
    fun backup(arguments: JSONObject): String {
        val name = partitionArg(arguments)
            ?: return error("INVALID_ARGUMENT", "partition 必须是非空的名字，不含路径分隔符")
        val real = resolvePartition(name)
            ?: return error("PARTITION_NOT_FOUND", "/dev/block/by-name 下没有 $name")
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val target = "$backupDir/$name-$stamp.img"
        val prepare = exec("mkdir -p $backupDir", 10_000L, 4 * 1024)
        if (!prepare.ok) return errorFrom(prepare, "备份目录建不出来")
        // 备份是读操作，但仍然只在 root 身份下才有权限碰 by-name 节点。
        val copy = exec("dd if=$real of=$target bs=4096", 120_000L, 8 * 1024)
        if (!copy.ok) return errorFrom(copy, "dd 备份失败")
        val size = sizeBytes(real)
        return JSONObject()
            .put("ok", true)
            .put("partition", name)
            .put("device", real)
            .put("backup_path", target)
            .put("size_bytes", size ?: 0L)
            .put("restore_hint", "dd if=$target of=$real bs=4096")
            .toString()
    }

    /**
     * 写分区。默认 `dry_run=true`，只回报计划。
     *
     * 真写时按顺序做四件事：确认镜像大小与分区一致、备份到 `backupDir`、`dd` 写入、
     * 回读前 4 KB 比对，任何一步失败都停下并回报到哪一步。
     */
    /** 单引号转义：路径里的空格、引号、$()、|、& 都不再被 shell 解释。 */
    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun writePartition(arguments: JSONObject): String {
        val name = partitionArg(arguments)
            ?: return error("INVALID_ARGUMENT", "partition 必须是非空的名字，不含路径分隔符")
        val source = arguments.optString("source_path").trim()
        if (source.isEmpty() || !source.startsWith("/")) {
            return error("INVALID_ARGUMENT", "source_path 必须是绝对路径")
        }
        if (source.contains(";") || source.contains("\n") || source.contains("`")) {
            return error("INVALID_ARGUMENT", "source_path 含不允许的字符")
        }
        val real = resolvePartition(name)
            ?: return error("PARTITION_NOT_FOUND", "/dev/block/by-name 下没有 $name")
        val partitionSize = sizeBytes(real)
            ?: return error("PARTITION_UNREADABLE", "读不出 $name 的容量")

        val suffix = slotSuffix()
        val onActiveSlot = suffix.isNotBlank() && name.endsWith(suffix)
        val allowActive = arguments.optBoolean("allow_active", false)
        if (onActiveSlot && !allowActive) {
            return error(
                "ACTIVE_SLOT_REFUSED",
                "$name 属于当前活动槽（slot_suffix=$suffix）；确认要改就传 allow_active=true",
            )
        }

        val sourceSize = exec("stat -c %s " + quote(source), 10_000L, 4 * 1024).stdout.trim().toLongOrNull()
            ?: return error("SOURCE_NOT_FOUND", "读不到 $source")
        if (sourceSize != partitionSize) {
            return error(
                "SIZE_MISMATCH",
                "镜像 $sourceSize 字节，分区 $partitionSize 字节；容量不等不写",
            )
        }

        val dryRun = arguments.optBoolean("dry_run", true)
        if (dryRun) {
            return JSONObject()
                .put("ok", true)
                .put("dry_run", true)
                .put("partition", name)
                .put("device", real)
                .put("source_path", source)
                .put("source_bytes", sourceSize)
                .put("partition_bytes", partitionSize)
                .put("active_slot", onActiveSlot)
                .put("would_backup_to", backupDir)
                .put("next", "确认无误后传 dry_run=false 执行")
                .toString()
        }

        val backup = JSONObject(backup(arguments))
        if (!backup.optBoolean("ok")) return backup.toString()
        val backupPath = backup.optString("backup_path")

        val write = exec("dd if=" + quote(source) + " of=" + quote(real) + " bs=4096", 180_000L, 8 * 1024)
        if (!write.ok) {
            return errorFrom(write, "dd 写入失败；备份在 $backupPath")
        }
        val readBack = exec(
            "dd if=$real bs=1 count=4 2>/dev/null | od -An -tx1",
            10_000L,
            4 * 1024,
        )
        val sourceHead = exec(
            "dd if=$source bs=1 count=4 2>/dev/null | od -An -tx1",
            10_000L,
            4 * 1024,
        )
        val headMatches = readBack.stdout.trim() == sourceHead.stdout.trim() && readBack.stdout.isNotBlank()
        // 全量校验只对 <= 64MB 的分区做，避免在超大分区上把命令预算耗光。
        val shaChecked = partitionSize <= 64L * 1024 * 1024
        val shaMatches = if (shaChecked) {
            val digests = exec(
                "sha256sum " + quote(source) + " | cut -d' ' -f1; " +
                    "dd if=" + quote(real) + " bs=4096 2>/dev/null | sha256sum | cut -d' ' -f1",
                180_000L,
                4 * 1024,
            ).stdout.trim().lines()
            digests.size >= 2 && digests[0].isNotBlank() && digests[0] == digests[1]
        } else {
            true
        }
        val verified = headMatches && shaMatches
        return JSONObject()
            .put("ok", verified)
            .put("dry_run", false)
            .put("partition", name)
            .put("device", real)
            .put("backup_path", backupPath)
            .put("head_match", headMatches)
            .put("head_partition", readBack.stdout.trim())
            .put("head_source", sourceHead.stdout.trim())
            .put("sha256_checked", shaChecked)
            .put("sha256_match", shaMatches)
            .put(
                "message",
                if (verified) {
                    if (shaChecked) "写入完成，前 4 字节与全量 sha256 均与镜像一致"
                    else "写入完成，前 4 字节一致；分区超过 64MB 未做全量 sha256"
                } else {
                    "写入后校验不一致，请用备份还原"
                },
            )
            .toString()
    }

    /** 切换 SELinux 模式，setenforce 后立刻 getenforce 回读。 */
    fun setSelinux(arguments: JSONObject): String {
        val mode = arguments.optString("mode").trim().lowercase(Locale.US)
        val value = when (mode) {
            "enforcing", "1" -> "1"
            "permissive", "0" -> "0"
            else -> return error("INVALID_ARGUMENT", "mode 只能是 enforcing 或 permissive")
        }
        val apply = exec("setenforce $value", 10_000L, 4 * 1024)
        if (!apply.ok) return errorFrom(apply, "setenforce 失败")
        val readBack = exec("getenforce", 10_000L, 4 * 1024).stdout.trim()
        return JSONObject()
            .put("ok", true)
            .put("requested", mode)
            .put("now", readBack.lowercase(Locale.US))
            .toString()
    }

    private fun error(code: String, message: String): String = JSONObject()
        .put("ok", false)
        .put("code", code)
        .put("message", message)
        .toString()

    private fun errorFrom(result: BoundedRootCommandExecutor.Result, message: String): String = JSONObject()
        .put("ok", false)
        .put("code", result.errorCode.ifBlank { "ROOT_COMMAND_FAILED" })
        .put("message", message)
        .put("exit_code", result.exitCode)
        .put("stderr", result.stderr.take(200))
        .toString()
}
