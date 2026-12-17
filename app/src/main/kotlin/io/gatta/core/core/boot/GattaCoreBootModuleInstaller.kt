package io.gatta.core.core.boot

import android.content.Context
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.device.RootAccess
import io.gatta.core.core.AndroidAgentLogger
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface BootModuleInstallResult {
    data class Installed(val version: String) : BootModuleInstallResult
    data object RootRequired : BootModuleInstallResult
    data class Failed(val code: String) : BootModuleInstallResult
}

/** Installs the APK-bundled Magisk payload without network or repository access. */
internal object GattaCoreBootModuleInstaller {
    private const val ASSET_ROOT = "gatta-core-magisk"
    private const val DESTINATION = "/data/adb/modules/gatta-core"

    suspend fun installOrUpgrade(context: Context): BootModuleInstallResult = withContext(Dispatchers.IO) {
        if (!RootAccess.isGranted) return@withContext BootModuleInstallResult.RootRequired
        val staging = File(context.cacheDir, "gatta-core-magisk-stage")
        try {
            staging.deleteRecursively()
            copyAssetTree(context, ASSET_ROOT, staging)
            verifyPayload(staging)
            val version = File(staging, "module.version").readText().trim()
            require(version.matches(Regex("[0-9]{1,10}"))) { "invalid module version" }
            val source = shellQuote(staging.canonicalPath)
            val command = """
                set -eu
                DEST='$DESTINATION'
                STAGE='${DESTINATION}.stage'
                OLD='${DESTINATION}.old'
                rm -rf "${'$'}STAGE" "${'$'}OLD"
                mkdir -p "${'$'}STAGE"
                cp -a $source/. "${'$'}STAGE"/
                chmod 0755 "${'$'}STAGE/service.sh" "${'$'}STAGE/bootstrap.sh" "${'$'}STAGE/watchdog.sh"
                chmod 0644 "${'$'}STAGE/module.prop" "${'$'}STAGE/module.version" "${'$'}STAGE/payload.sha256"
                rm -f "${'$'}STAGE/disable" "${'$'}STAGE/remove"
                if [ -d "${'$'}DEST" ]; then mv "${'$'}DEST" "${'$'}OLD"; fi
                if mv "${'$'}STAGE" "${'$'}DEST"; then
                    rm -rf "${'$'}OLD"
                else
                    rm -rf "${'$'}STAGE"
                    [ ! -d "${'$'}OLD" ] || mv "${'$'}OLD" "${'$'}DEST"
                    exit 1
                fi
                sh "${'$'}DEST/service.sh"
            """.trimIndent()
            val result = BoundedRootCommandExecutor(AndroidAgentLogger).use {
                it.execute(command, timeoutMillis = 30_000L, maxOutputBytes = 8 * 1024)
            }
            if (result.ok) BootModuleInstallResult.Installed(version)
            else BootModuleInstallResult.Failed(result.errorCode.ifBlank { "INSTALL_FAILED" })
        } catch (error: Exception) {
            AndroidAgentLogger.warn("Gatta Core boot module install failed: type=${error.javaClass.simpleName}")
            BootModuleInstallResult.Failed("PAYLOAD_INVALID")
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun copyAssetTree(context: Context, assetPath: String, output: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            output.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input -> output.outputStream().use(input::copyTo) }
            return
        }
        output.mkdirs()
        children.forEach { child -> copyAssetTree(context, "$assetPath/$child", File(output, child)) }
    }

    private fun verifyPayload(root: File) {
        val manifest = File(root, "payload.sha256")
        require(manifest.isFile)
        val expected = manifest.readLines().filter(String::isNotBlank).associate { line ->
            val parts = line.split(Regex("\\s+"), limit = 2)
            require(parts.size == 2 && parts[0].matches(Regex("[0-9a-f]{64}")))
            val path = parts[1].removePrefix("*").removePrefix("./")
            require(path.isNotBlank() && !path.startsWith("/") && ".." !in path.split('/'))
            path to parts[0]
        }
        val actualFiles = root.walkTopDown()
            .filter { it.isFile && it != manifest }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .toSet()
        require(actualFiles == expected.keys)
        expected.forEach { (path, digest) -> require(sha256(File(root, path)) == digest) }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}