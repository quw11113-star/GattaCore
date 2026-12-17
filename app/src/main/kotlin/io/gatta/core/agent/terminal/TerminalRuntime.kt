package io.gatta.core.agent.terminal

import android.content.Context
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.agent.device.RootAccess
import io.gatta.core.agent.runtime.AgentExecutionService
import java.io.File

internal enum class LinuxExecutionBackend(val wireName: String) {
    CHROOT("chroot"),

    /** 不使用 Linux rootfs：直接运行 Android 原生与静态 ELF 二进制。 */
    NATIVE("native"),
    PROOT("proot"),
}

/** App 进程的终端运行条件；读取能力不会触发 su 授权。 */
internal object TerminalRuntime {
    const val ROOT_WORKSPACE_PATH = "/data/local/tmp/gatta"
    const val LINUX_WORKSPACE_PATH = "/workspace"

    @Volatile private var appContext: Context? = null
    private var backgroundJobs: BackgroundTerminalJobs? = null
    private val executableFormatCache = java.util.concurrent.ConcurrentHashMap<String, ExecutableFormatCacheEntry>()
    private data class ExecutableFormatCacheEntry(val modifiedAt: Long, val size: Long, val format: ExecutableFormat)

    private var sharedDetachedSupervisor: DetachedTaskSupervisor? = null

    /** 全进程唯一的分离任务监督者：避免 terminal 与文件工具各建一份、并发写同一份记录文件。 */
    @Synchronized
    fun detachedSupervisor(context: Context): DetachedTaskSupervisor {
        val app = context.applicationContext
        return sharedDetachedSupervisor ?: DetachedTaskSupervisor(
            logger = AndroidAgentLogger,
            recordsFile = DetachedTaskSupervisor.defaultRecordsFile(app),
            linuxRootfsPathProvider = { env ->
                val dist = env.linuxDistribution
                    ?: io.gatta.core.data.repository.LinuxEnvironmentSettingsRepository.current(app)
                io.gatta.core.agent.terminal.LinuxEnvironmentPaths.rootfsDir(app, dist).absolutePath
            },
            linuxSharedMountsProvider = { SharedFolderMounts.current() },
            rootAvailable = { rootAvailable },
        ).also { sharedDetachedSupervisor = it }
    }

    @Synchronized
    fun backgroundJobs(context: Context): BackgroundTerminalJobs {
        val app = context.applicationContext
        return backgroundJobs ?: BackgroundTerminalJobs(
            supervisor = detachedSupervisor(app),
            logger = AndroidAgentLogger,
            acquireLease = { onStop -> AgentExecutionService.acquire(app, "terminal-background-commands", onStop = onStop) },
            releaseLease = { AgentExecutionService.release("terminal-background-commands") },
            onCompleted = { BackgroundCommandNotification.show(app, it) },
            completionNotificationsEnabled = { app.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled() },
        ).also { backgroundJobs = it }
    }

    fun acquireUserTask(id: String, onStop: () -> Unit): Boolean =
        appContext?.let { AgentExecutionService.acquire(it, id, onStop = onStop) } ?: true

    fun releaseUserTask(id: String) {
        if (appContext != null) AgentExecutionService.release(id)
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
        File(userWorkspacePath).mkdirs()
    }

    val rootAvailable: Boolean get() = RootAccess.isGranted
    val publicStorageGranted: Boolean get() = appContext != null && android.os.Environment.isExternalStorageManager()
    val appFilesDir: File? get() = appContext?.filesDir
    val nativeLibraryDir: File? get() = appContext?.applicationInfo?.nativeLibraryDir?.let(::File)
    val userWorkspacePath: String get() = appContext?.let {
        TerminalPrivateStorage.workspace(it.filesDir).absolutePath
    } ?: File(System.getProperty("java.io.tmpdir"), "gatta-terminal-workspace").absolutePath
    val temporaryDirectory: File get() = appContext?.let { File(it.cacheDir, "terminal/proot") }
        ?: File(System.getProperty("java.io.tmpdir"), "gatta-proot")

    fun defaultIdentity(environment: TerminalEnvironment, rootfsPath: String? = null): String = when {
        environment.isLinux -> when (LinuxEnvironmentPaths.backendOf(rootfsPath)) {
            LinuxExecutionBackend.PROOT, LinuxExecutionBackend.NATIVE -> "user"
            LinuxExecutionBackend.CHROOT -> "root"
        }
        rootAvailable -> "root"
        else -> "user"
    }

    fun workspace(identity: String): String =
        if (identity == "root") ROOT_WORKSPACE_PATH else userWorkspacePath

    fun nativeExecutable(name: String): File? = nativeLibraryDir?.let { File(it, name) }
        ?.takeIf { it.isFile && it.canExecute() }

    fun executableFormat(file: File): ExecutableFormat =
        executableFormatCache[file.absolutePath]?.takeIf { file.lastModified() == it.modifiedAt && file.length() == it.size }
            ?.format ?: ExecutableFormatProbe.detect(file).also { format ->
                executableFormatCache[file.absolutePath] = ExecutableFormatCacheEntry(file.lastModified(), file.length(), format)
            }

}
