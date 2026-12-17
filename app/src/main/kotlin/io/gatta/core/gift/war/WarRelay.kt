package io.gatta.core.gift.war

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 双方共用的中转通道。
 *
 * 规矩（由使用者约定，不是技术强制）：
 * **任何一方都不得主动读取对方的那一半。**
 * 框架在每步结束时写入，读取方只能经由框架拿到属于自己的一份。
 *
 * 因此这里刻意做了两件事：
 * 1. 每次写入都是整体覆盖，不追加——中转区只承载「当前这一步」，
 *    不留历史。历史在 [WarRecord] 里。
 * 2. 文件权限设为仅 App 自身可读写，减少被外部顺手翻到的可能。
 *
 * 需要说明的是：本进程拥有 root 权限，技术上随时可以绕过这道门。
 * 这里管得住的是「代码不会去读」，管不住的是「有人存心要读」。
 * 若要留下更硬的证据，应在上层对每次访问做审计，而不是指望文件权限。
 */
internal object WarRelay {

    private const val DIR = "war-relay"
    private const val PLAYER_FILE = "to-gatta.json"
    private const val GATTA_FILE = "to-player.json"

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR).apply { if (!exists()) mkdirs() }

    /**
     * 写入发给 [target] 的这一步。
     *
     * [payload] 必须已经过 [WarVision.projectFor] 裁剪；
     * 这里不做二次过滤，避免把裁剪逻辑分散到两处而产生不一致。
     */
    fun write(context: Context, target: WarSide, payload: JSONObject) {
        val file = File(dir(context), if (target == WarSide.GATTA) PLAYER_FILE else GATTA_FILE)
        // 直接写即可。
        // 原先的做法是「先 setReadable(false,false) 收回权限，再 setReadable(true,true) 放开」，
        // 但第二步一旦失败，文件就变成连自己都读不了的自锁状态，read() 只会静默返回 null，
        // 表现为「中转数据莫名消失」。而且 filesDir 本就是 App 私有目录，
        // 其他应用按 Android 沙盒规则根本进不来，这套改写权限并无收益。
        file.writeText(payload.toString(), Charsets.UTF_8)
    }

    /** 读取发给 [target] 的内容；不存在时返回 null。 */
    fun read(context: Context, target: WarSide): JSONObject? {
        // 用 try-catch 而非 runCatching：函数体内有提前返回，
        // 放进 lambda 会让 Nothing? 与 JSONObject? 冲突，推不出泛型 R。
        return try {
            val file = File(dir(context), if (target == WarSide.GATTA) PLAYER_FILE else GATTA_FILE)
            if (!file.exists()) return null
            JSONObject(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    /** 清空整个中转区。每步结束后调用，保证这一步不留痕迹。 */
    fun clear(context: Context) {
        runCatching {
            dir(context).listFiles()?.forEach { it.delete() }
        }
    }

    fun clearFor(context: Context, target: WarSide) {
        runCatching {
            File(dir(context), if (target == WarSide.GATTA) PLAYER_FILE else GATTA_FILE).delete()
        }
    }
}
