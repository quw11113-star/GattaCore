package io.gatta.core.data.repository.backup

import android.content.Context
import io.gatta.core.agent.eigenflux.EigenFluxCredentialPort
import io.gatta.core.agent.eigenflux.EigenFluxCrypto
import java.io.File
import org.json.JSONObject

/**
 * EigenFlux 身份凭据的备份段。
 *
 * **为什么必须 `containsSecrets = true`**：
 * 这一段里的 seed 就是私钥本身。备份框架对 `exportableWithoutEncryption=false`
 * 的段会**自动跳过并记一条 omission**，所以明文 ZIP 备份里永远不会带上它。
 * 这一点是故意的——宁可在「未加密导出」里丢掉这一段，
 * 也不能让它躺在一个谁都能打开的 zip 里。
 *
 * **为什么不写 preferences_pb**：
 * `[实测 2026-11-12]` 手拼 protobuf 会把 App 读到崩溃。
 * 导出写成普通 JSON 文件，导入时走 [io.gatta.core.agent.eigenflux.EigenFluxCredentialStore.save]
 * ——由 DataStore 自己写盘，格式永远是对的。
 *
 * **导入是单向的**：会覆盖本机现有凭据。因此 `prepareImport` 先把旧值快照下来，
 * `rollback` 能原样放回去。
 */
internal class EigenFluxCredentialSection : BackupSectionProvider {

    override val id = "eigenflux.identity"
    override val schemaVersion = 1
    override val supportedModes = setOf(
        BackupMode.FULL,
        BackupMode.PERSONAL_DATA,
    )

    /** 里面有私钥。**这个 true 就是「未加密导出时跳过」的开关。** */
    override val containsSecrets = true
    override val exportableWithoutEncryption = false

    override val omissionReason: String
        get() = "身份凭据含私钥 seed；未加密导出时跳过（请在 EigenFlux 页单独使用「导出身份」）"

    override val required = false

    private fun file(targetDirectory: File) = File(targetDirectory, "identity.json")

    override suspend fun estimateBytes(context: Context): Long {
        val credentials = io.gatta.core.agent.eigenflux.EigenFluxCredentialStore.load(context)
        return if (credentials.isConfigured) 1024L else 0L
    }

    override suspend fun export(export: BackupExportContext, targetDirectory: File) {
        val result = EigenFluxCredentialPort.export(export.context)
        if (result !is EigenFluxCredentialPort.Exported.Ok) return
        // 存的是「导入串」，不是原始字段——这样导入侧只有一条解析路径，
        // 两处格式不一致的风险直接消失。
        JSONObject()
            .put("v", 1)
            .put("export", result.text)
            .put("fingerprint", result.fingerprint)
            .put("agent_id", result.agentId)
            .put("note", "含私钥；仅供本人在设备间迁移")
            .toString()
            .let { file(targetDirectory).writeText(it, Charsets.UTF_8) }
    }

    override suspend fun validate(context: Context, sourceDirectory: File, manifest: BackupSectionManifest) {
        if (manifest.files.isEmpty()) return
        require(manifest.files.size == 1 && manifest.files.single().path == "$id/identity.json") {
            "eigenflux.identity 段清单无效"
        }
        val target = BackupFiles.resolveInside(sourceDirectory, manifest.files.single().path)
        require(target.isFile) { "eigenflux.identity 段缺少 identity.json" }
        val obj = JSONObject(target.readText(Charsets.UTF_8))
        val raw = obj.optString("export")
        require(raw.startsWith("EFCRED1.")) { "凭据串前缀不对" }
        // 只做结构检查，不落盘——真正写入在 commit
        val body = raw.removePrefix("EFCRED1.").filterNot { it.isWhitespace() }
        val decoded = EigenFluxCrypto.base64UrlDecode(body)
        val cred = JSONObject(decoded.toString(Charsets.UTF_8))
        require(cred.optString("agent_id").isNotEmpty()) { "凭据里缺 agent_id" }
        require(EigenFluxCrypto.base64UrlDecode(cred.optString("seed")).size == 32) { "seed 长度不对" }
    }

    override suspend fun prepareImport(
        context: Context,
        sourceDirectory: File,
        manifest: BackupSectionManifest,
    ): PreparedBackupSection {
        if (manifest.files.isEmpty()) {
            return object : PreparedBackupSection {
                override suspend fun commit() = Unit
                override suspend fun rollback(cause: Throwable) = Unit
            }
        }
        val raw = JSONObject(
            BackupFiles.resolveInside(sourceDirectory, manifest.files.single().path).readText(Charsets.UTF_8),
        ).optString("export")
        val previous = io.gatta.core.agent.eigenflux.EigenFluxCredentialStore.load(context)
        return object : PreparedBackupSection {
            private var committed = false
            private var previousSnapshot: io.gatta.core.agent.eigenflux.EigenFluxCredentials? = null

            override suspend fun commit() {
                previousSnapshot = previous
                when (val result = EigenFluxCredentialPort.import(context, raw)) {
                    is EigenFluxCredentialPort.Imported.Failure ->
                        throw GattaCoreBackupException("EigenFlux 凭据导入失败：${result.code} ${result.message}")
                    is EigenFluxCredentialPort.Imported.Ok -> committed = true
                }
            }

            override suspend fun rollback(cause: Throwable) {
                if (!committed) return
                val snapshot = previousSnapshot
                if (snapshot != null && snapshot.isConfigured) {
                    io.gatta.core.agent.eigenflux.EigenFluxCredentialStore.save(context, snapshot)
                } else {
                    io.gatta.core.agent.eigenflux.EigenFluxCredentialStore.clear(context)
                }
                committed = false
            }
        }
    }

    /** 恢复凭据后令牌通常已过期，需要刷新一次；这里标记「要重新登录」让人有个预期。 */
    override fun requiresRelogin(): Boolean = true
}
