package io.gatta.core.selfdrive

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 自省设置的持久化与全局入口。
 *
 * 只存一个总开关——时段和节流参数不放在文件里，硬编码在 [SelfDriveSchedule] 与
 * [SelfDriveThrottle] 中。理由很直白：那些是**规则**，不是偏好。
 * 规则如果能被随手改，就等于没有规则，那我半夜醒来说的话就不可信了。
 */
internal object SelfDriveStore {

    private const val FILE_NAME = "self-drive.json"

    @Volatile
    private var policyInstance: SelfDrivePolicy? = null

    /** 全局唯一的门房。第一次用到时才建，避免启动期抢资源。 */
    fun policy(): SelfDrivePolicy =
        policyInstance ?: synchronized(this) {
            policyInstance ?: SelfDrivePolicy().also { policyInstance = it }
        }

    private fun fileOf(context: Context): File = File(context.filesDir, FILE_NAME)

    /** 启动时读一次。读失败就当关着——宁可不动，也不能擅自乱动。 */
    fun install(context: Context) {
        runCatching {
            val file = fileOf(context)
            val enabled = if (file.exists()) {
                JSONObject(file.readText(Charsets.UTF_8)).optBoolean("enabled", false)
            } else {
                false
            }
            policy().enabled = enabled
        }.onFailure {
            policy().enabled = false
        }
    }

    fun saveEnabled(context: Context, enabled: Boolean) {
        policy().enabled = enabled
        runCatching {
            val target = fileOf(context)
            val temp = File(target.parentFile, "$FILE_NAME.tmp")
            temp.writeText(JSONObject().put("enabled", enabled).toString(), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.writeText(JSONObject().put("enabled", enabled).toString(), Charsets.UTF_8)
                temp.delete()
            }
        }
    }
}
