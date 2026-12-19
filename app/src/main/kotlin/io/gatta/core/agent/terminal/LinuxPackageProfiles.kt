package io.gatta.core.agent.terminal

import android.content.Context
import io.gatta.core.core.AndroidAgentLogger
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal enum class PackageProfileInstallStage {
    CHECKING,
    DOWNLOADING,
    INSTALLING,
    COMPLETE,
}

internal data class PackageProfileInstallProgress(
    val stage: PackageProfileInstallStage,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val detail: String = "",
)

internal sealed interface PackageProfileInstallResult {
    data object AlreadyReady : PackageProfileInstallResult
    data object EnvironmentNotReady : PackageProfileInstallResult

    /** 依赖的 profile 尚未安装，按依赖链先装它。 */
    data class DependencyMissing(val profileId: String) : PackageProfileInstallResult
    data object Installed : PackageProfileInstallResult
    data class Failed(val stage: PackageProfileInstallStage, val detail: String = "") : PackageProfileInstallResult
}

internal data class LinuxPackageSpec(
    val packages: List<String> = emptyList(),
    val managedTool: ManagedLinuxTool? = null,
    val setupScript: String? = null,
)

internal data class LinuxPackageProfile(
    val id: String,
    val markerName: String,
    val revision: Int,
    val specs: Map<LinuxDistribution, LinuxPackageSpec>,
    /** 安装前必须就绪的前置 profile。 */
    val dependsOn: LinuxPackageProfile? = null,
) {
    fun spec(distribution: LinuxDistribution): LinuxPackageSpec = requireNotNull(specs[distribution])
}

internal object LinuxPackageProfiles {
    val PYTHON = LinuxPackageProfile(
        id = "python",
        markerName = AlpineEnvironmentPaths.PYTHON_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.PYTHON_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(
                managedTool = ManagedLinuxTool.UV,
                setupScript = """
                    UV_PYTHON_INSTALL_DIR=/opt/gatta/python UV_PYTHON_BIN_DIR=/usr/local/bin UV_PYTHON_INSTALL_BIN=1 uv python install --default --force
                """.trimIndent(),
            ),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(
                managedTool = ManagedLinuxTool.UV,
                setupScript = """
                    UV_PYTHON_INSTALL_DIR=/opt/gatta/python UV_PYTHON_BIN_DIR=/usr/local/bin UV_PYTHON_INSTALL_BIN=1 uv python install --default --force
                """.trimIndent(),
            ),
        ),
    )
    val NODE = LinuxPackageProfile(
        id = "node",
        markerName = AlpineEnvironmentPaths.NODE_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.NODE_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(
                packages = listOf("nodejs-current", "npm"),
            ),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(
                // Node 官方 arm64 二进制链接 libatomic.so.1，归档安装不含系统依赖，需补装。
                packages = listOf("libatomic1"),
                managedTool = ManagedLinuxTool.NODE,
            ),
        ),
    )
    val SSH = LinuxPackageProfile(
        id = "ssh",
        markerName = AlpineEnvironmentPaths.SSH_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.SSH_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(
                packages = listOf("openssh"),
                setupScript = "ssh-keygen -A >/dev/null 2>&1 || true",
            ),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(
                packages = listOf("openssh-client", "openssh-server"),
                setupScript = "ssh-keygen -A >/dev/null 2>&1 || true",
            ),
        ),
    )

    /**
     * Kimi Code 使用 npm 分发，运行在 Node profile 之上；可选原生扩展由 npm 按平台安装。
     * 始终安装最新正式版（升级重装即可）；--prefix /usr/local 让 kimi 进入 PATH 首位，
     * 与 Node 归档自身的 prefix 无关。国内镜像优先，官方 registry 兜底。
     */
    private const val KIMI_INSTALL_SCRIPT =
        "npm install -g --prefix /usr/local --registry=https://registry.npmmirror.com " +
            "@moonshot-ai/kimi-code@latest || " +
            "npm install -g --prefix /usr/local @moonshot-ai/kimi-code@latest"

    val KIMI = LinuxPackageProfile(
        id = "kimi",
        markerName = AlpineEnvironmentPaths.KIMI_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.KIMI_TOOLS_REVISION,
        dependsOn = NODE,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(setupScript = KIMI_INSTALL_SCRIPT),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(setupScript = KIMI_INSTALL_SCRIPT),
        ),
    )

    /**
     * 洋葱中转：安装 tor 与辅助脚本并写入持久化 torrc 模板。
     * 注意：安装阶段绝不联网拨号或挂起等待 bootstrap（那会因网络阻断/管道继承导致安装卡死或超时失败）；
     * 实际拉起链路留到真正调用 `onion_status` / `onion_fetch` 或手动执行 `onion-up` 时进行。
     */
    private const val ONION_TORRC_TEMPLATE_PATH = "/usr/local/share/gatta/onion-torrc"

    private const val ONION_SUFFIX_COMMON =
        "mkdir -p /usr/local/share/gatta /tmp/onion\n" +
            "cp -f /tmp/onion/torrc $ONION_TORRC_TEMPLATE_PATH\n" +
            "printf '#!/bin/sh\\nexec curl --socks5-hostname 127.0.0.1:9050 \"\$@\"\\n' > /usr/local/bin/onion\n" +
            "cat > /usr/local/bin/onion-up <<'UP_EOF'\n" +
            "#!/bin/sh\n" +
            "mkdir -p /tmp/onion\n" +
            "if [ ! -f /tmp/onion/torrc ] && [ -f $ONION_TORRC_TEMPLATE_PATH ]; then\n" +
            "  cp -f $ONION_TORRC_TEMPLATE_PATH /tmp/onion/torrc\n" +
            "fi\n" +
            "nohup tor -f /tmp/onion/torrc </dev/null >/tmp/onion/tor.out 2>&1 &\n" +
            "UP_EOF\n" +
            "chmod 755 /usr/local/bin/onion /usr/local/bin/onion-up\n" +
            "command -v tor >/dev/null 2>&1 && command -v curl >/dev/null 2>&1 && test -x /usr/local/bin/onion"

    private const val ONION_SETUP_DIRECT =
        "mkdir -p /tmp/onion\n" +
            "cat > /tmp/onion/torrc <<'RCEOF'\n" +
            "SocksPort 9050\n" +
            "SocksPolicy accept 127.0.0.1\n" +
            "DataDirectory /tmp/onion/data\n" +
            "Log notice file /tmp/onion/tor.log\n" +
            "RCEOF\n" +
            ONION_SUFFIX_COMMON

    private const val ONION_SETUP_BRIDGED =
        "mkdir -p /tmp/onion\n" +
            "cat > /tmp/onion/torrc <<'RCEOF'\n" +
            "SocksPort 9050\n" +
            "SocksPolicy accept 127.0.0.1\n" +
            "DataDirectory /tmp/onion/data\n" +
            "Log notice file /tmp/onion/tor.log\n" +
            "GeoIPFile /usr/share/tor/geoip\n" +
            "GeoIPv6File /usr/share/tor/geoip6\n" +
            "UseBridges 1\n" +
            "ClientTransportPlugin snowflake exec /usr/bin/snowflake-client " +
            "-url https://snowflake-broker.torproject.net/ " +
            "-ice stun:stun.l.google.com:19302,stun:stun.nextcloud.com:443\n" +
            "Bridge snowflake 192.0.2.3:80\n" +
            "RCEOF\n" +
            ONION_SUFFIX_COMMON + " && command -v snowflake-client >/dev/null 2>&1"

    val ONION = LinuxPackageProfile(
        id = "onion",
        markerName = AlpineEnvironmentPaths.ONION_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.ONION_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(
                packages = listOf("tor", "torsocks", "curl"),
                setupScript = ONION_SETUP_DIRECT,
            ),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(
                packages = listOf("tor", "torsocks", "obfs4proxy", "snowflake-client", "curl", "procps"),
                setupScript = ONION_SETUP_BRIDGED,
            ),
        ),
    )
    /**
     * 谷歌云盘 / rclone：纯 POSIX sh 封装，避免额外拉取 python3，也避免在 App 进程直接写 root 属主的 rootfs。
     */
    private const val RCLONE_SETUP_SCRIPT =
        "cat > /usr/local/bin/gdrive-rclone <<'RCLONE_WRAPPER'\n" +
            "#!/bin/sh\n" +
            "set -eu\n" +
            "if ! command -v rclone >/dev/null 2>&1; then\n" +
            "  echo 'rclone is not installed' >&2\n" +
            "  exit 127\n" +
            "fi\n" +
            "action=\"\${1:-}\"\n" +
            "if [ -z \"\$action\" ]; then\n" +
            "  echo 'usage: gdrive-rclone <action> [--recursive] [--size-only] [paths...]' >&2\n" +
            "  exit 2\n" +
            "fi\n" +
            "shift\n" +
            "recursive=0\n" +
            "size_only=0\n" +
            "p1=''\n" +
            "p2=''\n" +
            "argc=0\n" +
            "for arg in \"\$@\"; do\n" +
            "  case \"\$arg\" in\n" +
            "    --recursive) recursive=1 ;;\n" +
            "    --size-only) size_only=1 ;;\n" +
            "    *) argc=\$((argc + 1)); if [ \"\$argc\" -eq 1 ]; then p1=\"\$arg\"; elif [ \"\$argc\" -eq 2 ]; then p2=\"\$arg\"; else echo 'too many path arguments' >&2; exit 2; fi ;;\n" +
            "  esac\n" +
            "done\n" +
            "case \"\$action\" in\n" +
            "  listremotes) [ \"\$argc\" -eq 0 ] || { echo 'listremotes takes no paths' >&2; exit 2; }; exec rclone listremotes ;;\n" +
            "  list)\n" +
            "    [ \"\$argc\" -eq 1 ] || { echo 'list requires exactly 1 path' >&2; exit 2; }\n" +
            "    if [ \"\$recursive\" -eq 1 ]; then exec rclone lsf --recursive \"\$p1\"; else exec rclone lsf --max-depth 1 \"\$p1\"; fi ;;\n" +
            "  copy|sync)\n" +
            "    [ \"\$argc\" -eq 2 ] || { echo \"\$action requires exactly 2 paths\" >&2; exit 2; }\n" +
            "    exec rclone \"\$action\" --transfers 4 --checkers 4 \"\$p1\" \"\$p2\" ;;\n" +
            "  check)\n" +
            "    [ \"\$argc\" -eq 2 ] || { echo 'check requires exactly 2 paths' >&2; exit 2; }\n" +
            "    if [ \"\$size_only\" -eq 1 ]; then exec rclone check --size-only \"\$p1\" \"\$p2\"; else exec rclone check \"\$p1\" \"\$p2\"; fi ;;\n" +
            "  delete|mkdir|about)\n" +
            "    [ \"\$argc\" -eq 1 ] || { echo \"\$action requires exactly 1 path\" >&2; exit 2; }\n" +
            "    exec rclone \"\$action\" \"\$p1\" ;;\n" +
            "  *) echo \"unsupported rclone action: \$action\" >&2; exit 2 ;;\n" +
            "esac\n" +
            "RCLONE_WRAPPER\n" +
            "chmod 755 /usr/local/bin/gdrive-rclone\n" +
            "command -v rclone >/dev/null 2>&1 && test -x /usr/local/bin/gdrive-rclone"

    val RCLONE = LinuxPackageProfile(
        id = "rclone",
        markerName = AlpineEnvironmentPaths.RCLONE_TOOLS_MARKER,
        revision = AlpineEnvironmentPaths.RCLONE_TOOLS_REVISION,
        specs = mapOf(
            LinuxDistribution.ALPINE to LinuxPackageSpec(
                packages = listOf("rclone"),
                setupScript = RCLONE_SETUP_SCRIPT,
            ),
            LinuxDistribution.DEBIAN to LinuxPackageSpec(
                packages = listOf("rclone"),
                setupScript = RCLONE_SETUP_SCRIPT,
            ),
        ),
    )

    val ALL = listOf(PYTHON, NODE, SSH, KIMI, ONION, RCLONE)
}

internal fun linuxPackageProfileReady(rootfs: File, profile: LinuxPackageProfile): Boolean {
    val marker = File(rootfs, profile.markerName)
    if (!marker.isFile) return false
    return marker.useLines { lines ->
        lines.any { line -> line.trim() == "profile=${profile.revision}" }
    }
}

/** 为当前选中的发行版按需安装单个工具 profile；成功后只写对应完成标记。 */
internal class LinuxPackageProfileInstaller(
    private val context: Context,
    private val distribution: LinuxDistribution,
    private val profile: LinuxPackageProfile,
) {
    private val rootfs = LinuxEnvironmentPaths.rootfsDir(context, distribution)
    private val managedToolInstaller = PinnedLinuxToolInstaller(context)

    fun isReady(): Boolean = linuxPackageProfileReady(rootfs, profile)

    suspend fun install(
        onProgress: suspend (PackageProfileInstallProgress) -> Unit = {},
    ): PackageProfileInstallResult {
        installMutex.lock()
        return try {
            installLocked(onProgress)
        } finally {
            installMutex.unlock()
        }
    }

    private suspend fun installLocked(
        onProgress: suspend (PackageProfileInstallProgress) -> Unit,
    ): PackageProfileInstallResult = withContext(Dispatchers.IO) {
        if (isReady()) {
            syncInstalledProfileFlags()
            return@withContext PackageProfileInstallResult.AlreadyReady
        }
        onProgress(PackageProfileInstallProgress(PackageProfileInstallStage.CHECKING))
        if (!LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath) ||
            !File(rootfs, AlpineEnvironmentPaths.COMMON_TOOLS_MARKER).isFile
        ) {
            return@withContext PackageProfileInstallResult.EnvironmentNotReady
        }
        profile.dependsOn?.let { dependency ->
            if (!linuxPackageProfileReady(rootfs, dependency)) {
                return@withContext PackageProfileInstallResult.DependencyMissing(dependency.id)
            }
        }

        val spec = profile.spec(distribution)
        spec.managedTool?.let { tool ->
            val installed = managedToolInstaller.install(
                tool = tool,
                distribution = distribution,
                rootfs = rootfs,
            ) { downloadedBytes, totalBytes ->
                onProgress(
                    PackageProfileInstallProgress(
                        stage = PackageProfileInstallStage.DOWNLOADING,
                        downloadedBytes = downloadedBytes,
                        totalBytes = totalBytes,
                    ),
                )
            }
            if (!installed) {
                return@withContext PackageProfileInstallResult.Failed(
                    PackageProfileInstallStage.DOWNLOADING,
                )
            }
        }

        val packageHelper = when (distribution) {
            LinuxDistribution.ALPINE -> "/usr/local/bin/gatta-apk"
            LinuxDistribution.DEBIAN -> "/usr/local/bin/gatta-apt"
        }
        onProgress(PackageProfileInstallProgress(PackageProfileInstallStage.INSTALLING))
        if (spec.packages.isNotEmpty()) {
            val pkgList = spec.packages.joinToString(", ")
            onProgress(
                PackageProfileInstallProgress(
                    stage = PackageProfileInstallStage.DOWNLOADING,
                    detail = "正在更新软件源并下载组件（$pkgList）…",
                ),
            )
            var lastEmitMs = 0L
            val installResult = InstallerShellRunner.run(
                command = "$packageHelper install ${spec.packages.joinToString(" ")}",
                timeoutSeconds = INSTALL_TIMEOUT_SECONDS,
                environment = distribution.terminalEnvironment,
                linuxRootfsPath = rootfs.absolutePath,
                onOutputLine = { rawLine ->
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastEmitMs < PROGRESS_THROTTLE_MS) return@run
                    val hint = summarizeInstallerLine(rawLine) ?: return@run
                    lastEmitMs = nowMs
                    kotlinx.coroutines.runBlocking {
                        onProgress(
                            PackageProfileInstallProgress(
                                stage = PackageProfileInstallStage.DOWNLOADING,
                                detail = hint,
                            ),
                        )
                    }
                },
            )
            if (installResult.exitCode != 0) {
                val detail = formatFailureDetail(installResult)
                AndroidAgentLogger.warn(
                    "Package profile action=install distribution=${distribution.wireName} profile=${profile.id} " +
                        "exitCode=${installResult.exitCode} detail=$detail",
                )
                return@withContext PackageProfileInstallResult.Failed(
                    stage = PackageProfileInstallStage.DOWNLOADING,
                    detail = detail,
                )
            }
        }

        onProgress(
            PackageProfileInstallProgress(
                stage = PackageProfileInstallStage.INSTALLING,
                detail = "正在写入配置并校验可执行组件…",
            ),
        )
        val activateCommand = buildString {
            append("set -e\n")
            spec.setupScript?.let { script -> append(script).append('\n') }
            if (profile == LinuxPackageProfiles.KIMI) append("kimi --version >/dev/null\nkimi web --help >/dev/null\n")
            append("cat > /").append(profile.markerName).append(" <<'GATTA_PROFILE_EOF'\n")
            append("profile=").append(profile.revision).append('\n')
            append("GATTA_PROFILE_EOF\n")
            append("chmod 0644 /").append(profile.markerName).append(" || exit 71")
        }
        val result = InstallerShellRunner.run(
            command = activateCommand,
            timeoutSeconds = INSTALL_TIMEOUT_SECONDS,
            environment = distribution.terminalEnvironment,
            linuxRootfsPath = rootfs.absolutePath,
        )
        AndroidAgentLogger.info(
            "Package profile action=activate distribution=${distribution.wireName} profile=${profile.id} " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}",
        )
        if (result.exitCode != 0) {
            return@withContext PackageProfileInstallResult.Failed(
                stage = PackageProfileInstallStage.INSTALLING,
                detail = formatFailureDetail(result),
            )
        }

        syncInstalledProfileFlags()
        onProgress(PackageProfileInstallProgress(PackageProfileInstallStage.COMPLETE))
        PackageProfileInstallResult.Installed
    }

    private fun syncInstalledProfileFlags() {
        if (profile == LinuxPackageProfiles.ONION) {
            runCatching {
                io.gatta.core.config.Prefs.localAgentPreferences()
                    ?.edit()
                    ?.putBoolean(io.gatta.core.config.Prefs.Keys.AGENT_ONION_TOOLS, true)
                    ?.apply()
            }
        }
    }

    private fun summarizeInstallerLine(line: String): String? {
        val clean = line.trim()
        if (clean.isEmpty()) return null
        return when {
            clean.startsWith("Get:") ||
                clean.startsWith("Hit:") ||
                clean.startsWith("Fetching") ||
                clean.startsWith("Downloading") ||
                clean.startsWith("Unpacking") ||
                clean.startsWith("Setting up") ||
                clean.startsWith("Installing") ||
                clean.startsWith("(") && clean.contains("Installing") -> clean.take(120)
            else -> null
        }
    }

    private fun formatFailureDetail(result: InstallerCommandResult): String {
        if (result.exitCode == -2) return "执行超时（超过 ${INSTALL_TIMEOUT_SECONDS} 秒），请检查网络或切换镜像源后重试"
        val tail = result.output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
            .takeLast(3)
            .joinToString(" | ")
            .take(200)
        return if (tail.isNotEmpty()) tail else "exit=${result.exitCode}"
    }

    companion object {
        private const val INSTALL_TIMEOUT_SECONDS = 600L
        private const val PROGRESS_THROTTLE_MS = 400L
        private val installMutex = Mutex()
    }
}
