package io.gatta.core.agent.terminal

import java.io.File
import org.json.JSONObject

internal data class ExecutableRunResult(val exitCode: Int, val stdout: String, val stderr: String, val route: String)

/** One cached ELF probe and route policy for app-native binaries and Linux rootfs binaries. */
internal class UnifiedExecutableRunner(
    private val appFilesDir: File,
    private val nativeLibraryDir: File?,
    private val executionContext: TerminalExecutionContext,
    private val rootAvailable: () -> Boolean,
    private val runShell: (String, String?, Long, TerminalEnvironment, String) -> ExecutableRunResult,
) {
    fun inspect(path: String): JSONObject {
        val target = resolve(path) ?: return error("NOT_FOUND", "路径不在应用私有目录或所选 Linux rootfs 中")
        val format = TerminalRuntime.executableFormat(target.file)
        return JSONObject().put("ok", format != ExecutableFormat.INVALID)
            .put("path", target.file.absolutePath).put("format", format.name.lowercase())
            .put("route", target.route).put("size", target.file.length())
            .put("executable", target.file.canExecute())
    }

    fun run(path: String, args: List<String>, cwd: String?, timeoutSeconds: Long): ExecutableRunResult {
        val target = resolve(path) ?: return failed("NOT_FOUND", "路径不在应用私有目录或所选 Linux rootfs 中")
        if (!target.file.isFile || !target.file.canRead()) return failed("NOT_EXECUTABLE", "目标不是可读文件")
        if (args.size > MAX_ARGS || args.sumOf(String::length) > MAX_ARGUMENT_CHARS) {
            return failed("INVALID_ARGUMENT", "参数数量或总长度超限")
        }
        val format = TerminalRuntime.executableFormat(target.file)
        if (format == ExecutableFormat.INVALID) return failed("INVALID_ELF", "文件不是受支持的 AArch64 ELF")
        val command = buildString {
            append("exec ").append(shellQuote(target.commandPath))
            args.forEach { append(' ').append(shellQuote(it)) }
        }
        val timeout = timeoutSeconds.coerceIn(1, MAX_TIMEOUT_SECONDS)
        if (target.inLinuxRootfs) {
            if (!executionContext.linuxReady) return failed("LINUX_ENVIRONMENT_NOT_READY", "当前 Linux rootfs 尚未就绪")
            val backend = executionContext.linuxBackend
            if (backend == LinuxExecutionBackend.CHROOT && !rootAvailable()) {
                return failed("ROOT_REQUIRED", "chroot 执行需要 Root；请选择 PRoot 或使用 Android 原生 ELF")
            }
            return runShell(command, cwd ?: executionContext.linuxWorkspacePath, timeout,
                executionContext.linuxEnvironment, executionContext.linuxIdentity)
                .copy(route = backend.wireName)
        }
        return when (format) {
            ExecutableFormat.ANDROID_BIONIC -> runShell(command, cwd, timeout, TerminalEnvironment.ANDROID, nativeIdentity())
                .copy(route = "android-bionic")
            ExecutableFormat.STATIC_ELF -> runShell(command, cwd, timeout, TerminalEnvironment.ANDROID, nativeIdentity())
                .copy(route = "static-elf")
            ExecutableFormat.GLIBC, ExecutableFormat.OTHER_DYNAMIC -> failed(
                "LINUX_ROOTFS_REQUIRED", "此动态 ELF 应安装到 Linux rootfs 后运行；应用私有 bin 仅接受 bionic 或静态 ELF",
            )
            ExecutableFormat.INVALID -> failed("INVALID_ELF", "文件不是受支持的 AArch64 ELF")
        }
    }

    private data class Target(val file: File, val commandPath: String, val route: String, val inLinuxRootfs: Boolean)

    private fun resolve(path: String): Target? {
        if (path.isBlank() || path.length > MAX_PATH_CHARS || '\u0000' in path) return null
        val supplied = File(path)
        val filesRoot = appFilesDir.canonicalFile
        val nativeRoot = nativeLibraryDir?.canonicalFile
        val rootfs = executionContext.linuxRootfsPath?.let(::File)?.canonicalFile
        val appCandidate = (if (supplied.isAbsolute) supplied else File(filesRoot, "bin/$path")).canonicalFile
        val appPath = appCandidate.toPath()
        if (appPath.startsWith(filesRoot.toPath()) || (nativeRoot != null && appPath.startsWith(nativeRoot.toPath()))) {
            return Target(appCandidate, appCandidate.absolutePath, "android", false)
        }
        if (rootfs != null) {
            val candidate = when {
                supplied.isAbsolute && supplied.toPath().startsWith(rootfs.toPath()) -> supplied.canonicalFile
                path.startsWith("/") -> File(rootfs, path.removePrefix("/")).canonicalFile
                else -> File(rootfs, path).canonicalFile
            }
            if (candidate.toPath().startsWith(rootfs.toPath())) {
                val guestPath = "/" + rootfs.toPath().relativize(candidate.toPath()).toString().replace(File.separatorChar, '/')
                return Target(candidate, guestPath, "linux", true)
            }
        }
        return null
    }

    private fun error(code: String, message: String) = JSONObject().put("ok", false).put("code", code).put("message", message)
    private fun failed(code: String, message: String) = ExecutableRunResult(127, "", "$code: $message", "none")

    /** Android 10+ 禁止应用自身域 exec 私有目录里的文件（SELinux neverallow），必须借更高身份。 */
    private fun nativeIdentity(): String = if (rootAvailable()) "root" else "user"

    private companion object {
        const val MAX_ARGS = 128
        const val MAX_ARGUMENT_CHARS = 32_768
        const val MAX_PATH_CHARS = 4096
        const val MAX_TIMEOUT_SECONDS = 180L
    }
}
